#include "film_pipeline_impl.h"

#include <agx/dng_loader.h>
#include <lens_profiles.h>
#include "tile_scheduler.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstring>
#include <limits>
#include <mutex>
#include <string>
#include <vector>

namespace agx {

PreparedGeometry computeGeometry(uint32_t fullW, uint32_t fullH, const DarkroomParams& params) {
    PreparedGeometry g{};
    g.fullW = fullW;
    g.fullH = fullH;

    const uint32_t maxEvenW = std::max(16u, fullW & ~1u);
    const uint32_t maxEvenH = std::max(16u, fullH & ~1u);

    const float cropFactor = std::clamp(params.cropFactor, 1.0f, 4.0f);
    double rawCropW = static_cast<double>(fullW) / cropFactor;
    double rawCropH = static_cast<double>(fullH) / cropFactor;

    // Centered aspect ratio crop (0=Native 4:3, 1=3:2, 2=16:9, 3=1:1, 4=5:4/4:5), preserving sensor orientation
    const bool landscape = (fullW >= fullH);
    const uint32_t aspectMode = params.aspectRatioMode;
    if (aspectMode == 1u || aspectMode == 2u || aspectMode == 4u) {
        const double targetRatio = (aspectMode == 1u) ? (3.0 / 2.0)
                                 : (aspectMode == 2u) ? (16.0 / 9.0)
                                                      : (5.0 / 4.0);
        if (landscape) {
            const double curRatio = rawCropW / std::max(rawCropH, 1.0);
            if (curRatio > targetRatio) {
                rawCropW = rawCropH * targetRatio;
            } else {
                rawCropH = rawCropW / targetRatio;
            }
        } else {
            const double curRatio = rawCropH / std::max(rawCropW, 1.0);
            if (curRatio > targetRatio) {
                rawCropH = rawCropW * targetRatio;
            } else {
                rawCropW = rawCropH / targetRatio;
            }
        }
    } else if (aspectMode == 3u) {
        const double side = std::min(rawCropW, rawCropH);
        rawCropW = side;
        rawCropH = side;
    }

    // Always round cropW, cropH, cropOrigin to even pixels for P010 4:2:0 & HEVC grid safety
    g.cropW = std::clamp(static_cast<uint32_t>(std::round(rawCropW)) & ~1u, 16u, maxEvenW);
    g.cropH = std::clamp(static_cast<uint32_t>(std::round(rawCropH)) & ~1u, 16u, maxEvenH);
    g.cropOriginX = ((fullW >= g.cropW) ? ((fullW - g.cropW) / 2u) : 0u) & ~1u;
    g.cropOriginY = ((fullH >= g.cropH) ? ((fullH - g.cropH) / 2u) : 0u) & ~1u;

    g.reqW = g.cropW;
    g.reqH = g.cropH;
    g.downsampleMode = 1u; // FULL_RES
    g.effectiveShortEdge = static_cast<float>(std::min(g.cropW, g.cropH));

    if (params.renderScale == RenderScale::PROXY_2MP) {
        g.downsampleMode = 0u;
        constexpr double kTargetPixels = 2'000'000.0;
        const double curPixels = static_cast<double>(g.cropW) * static_cast<double>(g.cropH);
        if (curPixels > kTargetPixels) {
            const double scale = std::sqrt(kTargetPixels / curPixels);
            g.reqW = std::clamp(static_cast<uint32_t>(std::round(g.cropW * scale)) & ~1u, 16u, g.cropW);
            g.reqH = std::clamp(static_cast<uint32_t>(std::round(g.cropH * scale)) & ~1u, 16u, g.cropH);
        }
        g.effectiveShortEdge = static_cast<float>(std::min(g.reqW, g.reqH));
    } else if (params.renderScale == RenderScale::ROI_TILE_1TO1) {
        g.downsampleMode = 2u;
        uint32_t rw = params.roi.width > 0 ? params.roi.width : std::min(1024u, g.cropW);
        uint32_t rh = params.roi.height > 0 ? params.roi.height : std::min(1024u, g.cropH);
        rw = std::clamp(rw & ~1u, 16u, g.cropW);
        rh = std::clamp(rh & ~1u, 16u, g.cropH);
        g.roiX = std::min(params.roi.x, g.cropW - rw) & ~1u;
        g.roiY = std::min(params.roi.y, g.cropH - rh) & ~1u;
        g.reqW = rw;
        g.reqH = rh;
        // ROI is 1:1 full-res sensor scale -> preserve full-frame angular halation/grain size
        g.effectiveShortEdge = static_cast<float>(std::min(g.cropW, g.cropH));
    }

    // Optional lightweight screen-sized preview output for DISPLAY_RGBA8 (e.g. FULL_RES progressive bath)
    g.outW = g.reqW;
    g.outH = g.reqH;
    if (params.outputTarget == OutputTarget::DISPLAY_RGBA8 &&
        params.previewMaxLongEdge >= 64u &&
        std::max(g.reqW, g.reqH) > params.previewMaxLongEdge) {
        const double s = static_cast<double>(params.previewMaxLongEdge) /
                         static_cast<double>(std::max(g.reqW, g.reqH));
        g.outW = std::clamp(static_cast<uint32_t>(std::round(g.reqW * s)) & ~1u, 16u, g.reqW);
        g.outH = std::clamp(static_cast<uint32_t>(std::round(g.reqH * s)) & ~1u, 16u, g.reqH);
    }
    return g;
}

DateStampPushConstants buildDateStampPushConstants(const PreparedGeometry& geom, const DarkroomParams& params) {
    DateStampPushConstants pc{};
    pc.workWidth = geom.reqW;
    pc.workHeight = geom.reqH;
    pc.cropWidth = std::max(geom.cropW, 1u);
    pc.cropHeight = std::max(geom.cropH, 1u);

    if (params.renderScale == RenderScale::ROI_TILE_1TO1) {
        pc.uvOriginX = static_cast<float>(geom.roiX) / static_cast<float>(pc.cropWidth);
        pc.uvOriginY = static_cast<float>(geom.roiY) / static_cast<float>(pc.cropHeight);
        pc.uvSpanX = static_cast<float>(geom.reqW) / static_cast<float>(pc.cropWidth);
        pc.uvSpanY = static_cast<float>(geom.reqH) / static_cast<float>(pc.cropHeight);
    } else {
        pc.uvOriginX = 0.0f;
        pc.uvOriginY = 0.0f;
        pc.uvSpanX = 1.0f;
        pc.uvSpanY = 1.0f;
    }

    pc.dateFormat = (params.dateStampFormat <= 2u) ? params.dateStampFormat : 0u;
    const uint32_t year2 = params.dateStampYear % 100u;
    const uint32_t month = std::clamp(params.dateStampMonth, 1u, 12u);
    const uint32_t day = std::clamp(params.dateStampDay, 1u, 31u);
    pc.packedDate = (year2 & 0xFFu) | ((month & 0xFFu) << 8u) | ((day & 0xFFu) << 16u);
    const uint32_t normDeg = params.dateStampRotationDeg % 360u;
    pc.rotationQuad = ((normDeg + 45u) / 90u) % 4u;
    pc.ledIntensity = 2.35f;
    return pc;
}

bool FilmPipeline::Impl::runPass1(
    WbMode wbMode,
    float stockNativeKelvin,
    float tempShiftK,
    float tintShift,
    GpuPriority priority,
    float& outPass1Ms,
    std::string* err) {

    const bool assisted = (wbMode == WbMode::ASSISTED_STOCK_NATIVE);
    const ColorTransformResult ct = computeCameraToAcescg(
        activeMeta, assisted, stockNativeKelvin, tempShiftK, tintShift);

    Pass1ParamsUboData ubo{};
    ubo.dims[0] = activeMeta.width;
    ubo.dims[1] = activeMeta.height;
    ubo.dims[2] = (activeMeta.format == RawPixelFormat::LINEAR_RAW_RGB16) ? 1u : 0u;
    ubo.dims[3] = static_cast<uint32_t>(activeMeta.cfaPattern);
    ubo.metaInfo[0] = gainMapCount;
    // Preserve raw sensor coordinates so EXIF / HEIC irot orientation applies cleanly once
    ubo.metaInfo[1] = 1u;
    ubo.metaInfo[2] = activeWidth;
    ubo.metaInfo[3] = activeHeight;
    ubo.activeOrigin[0] = activeLeft;
    ubo.activeOrigin[1] = activeTop;
    ubo.activeOrigin[2] = activeLeft + activeWidth;
    ubo.activeOrigin[3] = activeTop + activeHeight;

    const float normG = (activeMeta.asShotNeutral[1] > 1e-4f) ? activeMeta.asShotNeutral[1] : 1.0f;
    ubo.asShotNeutral[0] = (activeMeta.asShotNeutral[0] > 1e-4f ? activeMeta.asShotNeutral[0] : normG) / normG;
    ubo.asShotNeutral[1] = 1.0f;
    ubo.asShotNeutral[2] = (activeMeta.asShotNeutral[2] > 1e-4f ? activeMeta.asShotNeutral[2] : normG) / normG;
    ubo.asShotNeutral[3] = 0.992f;

    for (int i = 0; i < 4; ++i) {
        ubo.blackLevel[i] = activeMeta.blackLevel[i];
        ubo.whiteLevel[i] = std::max(activeMeta.whiteLevel[i], activeMeta.blackLevel[i] + 1.0f);
    }
    ubo.tempWbGains[0] = ct.wbGains[0];
    ubo.tempWbGains[1] = ct.wbGains[1];
    ubo.tempWbGains[2] = ct.wbGains[2];
    ubo.tempWbGains[3] = 1.0f;

    ubo.camToAcesRow0[0] = ct.cameraToAcescg[0];
    ubo.camToAcesRow0[1] = ct.cameraToAcescg[1];
    ubo.camToAcesRow0[2] = ct.cameraToAcescg[2];
    ubo.camToAcesRow0[3] = 0.0f;

    ubo.camToAcesRow1[0] = ct.cameraToAcescg[3];
    ubo.camToAcesRow1[1] = ct.cameraToAcescg[4];
    ubo.camToAcesRow1[2] = ct.cameraToAcescg[5];
    ubo.camToAcesRow1[3] = 0.0f;

    ubo.camToAcesRow2[0] = ct.cameraToAcescg[6];
    ubo.camToAcesRow2[1] = ct.cameraToAcescg[7];
    ubo.camToAcesRow2[2] = ct.cameraToAcescg[8];
    ubo.camToAcesRow2[3] = 0.0f;

    std::memcpy(pass1Ubo.mapped, &ubo, sizeof(ubo));
    flushBuffer(pass1Ubo);

    const uint32_t gx = divCeil(activeWidth, 16u);
    const uint32_t gy = divCeil(activeHeight, 16u);

    const bool ok = submitTimedCommands(
        priority,
        [&](VkCommandBuffer cb) {
            vk.vkCmdBindPipeline(cb, VK_PIPELINE_BIND_POINT_COMPUTE, demosaicPipe);
            vk.vkCmdBindDescriptorSets(
                cb, VK_PIPELINE_BIND_POINT_COMPUTE, demosaicPl, 0, 1, &demosaicDs, 0, nullptr);
            vk.vkCmdDispatch(cb, gx, gy, 1u);

            VkImageMemoryBarrier barrier{};
            barrier.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
            barrier.srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
            barrier.dstAccessMask = VK_ACCESS_SHADER_READ_BIT;
            barrier.oldLayout = VK_IMAGE_LAYOUT_GENERAL;
            barrier.newLayout = VK_IMAGE_LAYOUT_GENERAL;
            barrier.srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
            barrier.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
            barrier.image = pass1FullImg.image;
            barrier.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
            vk.vkCmdPipelineBarrier(
                cb, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                0, 0, nullptr, 0, nullptr, 1, &barrier);
        },
        outPass1Ms,
        err);

    if (ok) {
        pass1CacheKey.valid = true;
        pass1CacheKey.wbMode = wbMode;
        pass1CacheKey.stockNativeKelvin = stockNativeKelvin;
        pass1CacheKey.tempShiftK = tempShiftK;
        pass1CacheKey.tintShift = tintShift;
    }
    return ok;
}

const FilmStockUBO& FilmPipeline::Impl::resolveStockUbo(StockId id) const {
    const size_t idx = static_cast<size_t>(id);
    if (idx < static_cast<size_t>(StockId::COUNT) && hasOverride[idx]) {
        return overrideUbos[idx];
    }
    return getFilmStockUbo(id);
}

void FilmPipeline::releaseIdleWorkingMemory() {
    std::lock_guard<std::mutex> lock(impl_->stateMutex);
    if (!impl_->initialized || impl_->device == VK_NULL_HANDLE) {
        return;
    }
    if (impl_->vk.vkDeviceWaitIdle) {
        impl_->vk.vkDeviceWaitIdle(impl_->device);
    }
    impl_->destroyImage(impl_->pass1FullImg);
    impl_->destroyImage(impl_->pass1WorkImg);
    impl_->destroyImage(impl_->pass2TempImg);
    impl_->destroyImage(impl_->pass2OutImg);
    impl_->destroyImage(impl_->pass3AccumImg);
    impl_->destroyImage(impl_->pass3RawImg);
    impl_->destroyImage(impl_->pass3OutImg);
    for (auto& img : impl_->glareMipImg) impl_->destroyImage(img);
    for (auto& img : impl_->glareUpImg) impl_->destroyImage(img);
    impl_->glareBaseW = 0;
    impl_->glareBaseH = 0;

    impl_->destroyBuffer(impl_->rawPixelBuf);
    impl_->destroyBuffer(impl_->gainMapDescBuf);
    impl_->destroyBuffer(impl_->gainMapDataBuf);
    impl_->destroyBuffer(impl_->rgbaOutBuf);
    impl_->destroyBuffer(impl_->p010YOutBuf);
    impl_->destroyBuffer(impl_->p010UVOutBuf);

    impl_->hasNegative = false;
    impl_->activeWidth = 0;
    impl_->activeHeight = 0;
    impl_->workWidth = 0;
    impl_->workHeight = 0;
    impl_->pass1CacheKey = Pass1CacheKey{};
    impl_->pass2CacheKey = Pass2CacheKey{};
    impl_->pass3CacheKey = Pass3CacheKey{};
    impl_->pass3CachedTotalCrystals = 0;
    impl_->pass3CachedEvalCrystals = 0;
}

bool FilmPipeline::isInitialized() const {
    std::lock_guard<std::mutex> lock(impl_->stateMutex);
    return impl_->initialized;
}

bool FilmPipeline::loadNegative(const RawImage& raw, std::string* err) {
    std::lock_guard<std::mutex> lock(impl_->stateMutex);
    if (!impl_->initialized) {
        if (err) *err = "FilmPipeline is not initialized";
        return false;
    }
    if (raw.meta.width == 0 || raw.meta.height == 0) {
        if (err) *err = "RawImage has zero dimensions";
        return false;
    }

    const uint64_t channels = (raw.meta.format == RawPixelFormat::LINEAR_RAW_RGB16) ? 3u : 1u;
    const uint64_t pixelCount = static_cast<uint64_t>(raw.meta.width) * static_cast<uint64_t>(raw.meta.height);
    const uint64_t expectedSamples64 = pixelCount * channels;
    if (pixelCount == 0 || expectedSamples64 / channels != pixelCount ||
        expectedSamples64 > static_cast<uint64_t>(std::numeric_limits<size_t>::max()) / sizeof(uint16_t)) {
        if (err) *err = "RawImage dimensions overflow sample buffer size";
        return false;
    }
    const size_t expectedSamples = static_cast<size_t>(expectedSamples64);
    if (raw.pixels.size() < expectedSamples) {
        if (err) *err = "RawImage pixel buffer smaller than width * height * channels";
        return false;
    }

    // Determine validated ActiveArea crop per DNG spec (tag 50829) BEFORE GPU allocation
    uint32_t actLeft = raw.meta.activeLeft;
    uint32_t actTop = raw.meta.activeTop;
    uint32_t actRight = raw.meta.activeRight;
    uint32_t actBottom = raw.meta.activeBottom;
    if (actRight <= actLeft || actBottom <= actTop ||
        actRight > raw.meta.width || actBottom > raw.meta.height) {
        actLeft = 0u;
        actTop = 0u;
        actRight = raw.meta.width;
        actBottom = raw.meta.height;
    }
    const uint32_t actW = actRight - actLeft;
    const uint32_t actH = actBottom - actTop;

    // Dynamically validate against runtime VkPhysicalDeviceLimits (zero hardcoded MP caps)
    const uint32_t maxDim2D = impl_->deviceLimits.maxImageDimension2D;
    if (maxDim2D > 0u && (actW > maxDim2D || actH > maxDim2D)) {
        if (err) {
            *err = "DNG dimensions (" + std::to_string(actW) + "x" + std::to_string(actH) +
                   ") exceed GPU maxImageDimension2D (" + std::to_string(maxDim2D) + ")";
        }
        return false;
    }

    const VkDeviceSize rawBytes = ((static_cast<VkDeviceSize>(expectedSamples) * sizeof(uint16_t)) + 3u) &
                                  ~static_cast<VkDeviceSize>(3u);
    const VkDeviceSize maxSsboBytes = static_cast<VkDeviceSize>(impl_->deviceLimits.maxStorageBufferRange);
    if (maxSsboBytes > 0u && rawBytes > maxSsboBytes) {
        if (err) {
            const uint64_t rawMb = (rawBytes + (1024u * 1024u - 1u)) / (1024u * 1024u);
            const uint64_t maxMb = maxSsboBytes / (1024u * 1024u);
            *err = "DNG raw buffer (" + std::to_string(rawMb) + " MB) exceeds GPU maxStorageBufferRange (" +
                   std::to_string(maxMb) + " MB)";
        }
        return false;
    }

    // Invalidate active negative before mutating GPU buffers so partial failures never leave dangling state
    impl_->hasNegative = false;
    impl_->pass1CacheKey = Pass1CacheKey{};
    impl_->pass2CacheKey = Pass2CacheKey{};
    impl_->pass3CacheKey = Pass3CacheKey{};

    // Upload raw 16-bit pixels (padded to 4-byte boundary for uint32 SSBO reads)
    if (!impl_->createHostBuffer(rawBytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, impl_->rawPixelBuf, err)) {
        return false;
    }
    std::memcpy(impl_->rawPixelBuf.mapped, raw.pixels.data(), expectedSamples * sizeof(uint16_t));
    impl_->flushBuffer(impl_->rawPixelBuf);

    // Flatten OpcodeList2 GainMaps into descriptor + float data SSBOs
    std::vector<GpuGainMapDesc> gmDescs;
    std::vector<float> gmValues;
    for (const GainMap& gm : raw.meta.opcodeList2GainMaps) {
        if (gm.gains.empty()) continue;
        GpuGainMapDesc desc{};
        desc.bounds[0] = gm.top;
        desc.bounds[1] = gm.left;
        desc.bounds[2] = gm.bottom > gm.top ? gm.bottom : raw.meta.height;
        desc.bounds[3] = gm.right > gm.left ? gm.right : raw.meta.width;
        desc.layoutInfo[0] = gm.plane;
        desc.layoutInfo[1] = std::max(gm.planes, 1u);
        desc.layoutInfo[2] = std::max(gm.rowPitch, 1u);
        desc.layoutInfo[3] = std::max(gm.colPitch, 1u);
        desc.gridInfo[0] = std::max(gm.mapPointsV, 1u);
        desc.gridInfo[1] = std::max(gm.mapPointsH, 1u);
        desc.gridInfo[2] = std::max(gm.mapPlanes, 1u);
        desc.gridInfo[3] = static_cast<uint32_t>(gmValues.size());
        desc.spacing[0] = static_cast<float>(gm.mapSpacingV);
        desc.spacing[1] = static_cast<float>(gm.mapSpacingH);
        desc.spacing[2] = static_cast<float>(gm.mapOriginV);
        desc.spacing[3] = static_cast<float>(gm.mapOriginH);
        gmDescs.push_back(desc);
        gmValues.insert(gmValues.end(), gm.gains.begin(), gm.gains.end());
    }
    impl_->gainMapCount = static_cast<uint32_t>(gmDescs.size());

    const VkDeviceSize gmDescBytes = std::max<VkDeviceSize>(gmDescs.size() * sizeof(GpuGainMapDesc), 64u);
    const VkDeviceSize gmDataBytes = std::max<VkDeviceSize>(gmValues.size() * sizeof(float), 64u);
    if (!impl_->createHostBuffer(gmDescBytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, impl_->gainMapDescBuf, err) ||
        !impl_->createHostBuffer(gmDataBytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, impl_->gainMapDataBuf, err)) {
        return false;
    }
    if (!gmDescs.empty()) {
        std::memcpy(impl_->gainMapDescBuf.mapped, gmDescs.data(), gmDescs.size() * sizeof(GpuGainMapDesc));
        impl_->flushBuffer(impl_->gainMapDescBuf);
    }
    if (!gmValues.empty()) {
        std::memcpy(impl_->gainMapDataBuf.mapped, gmValues.data(), gmValues.size() * sizeof(float));
        impl_->flushBuffer(impl_->gainMapDataBuf);
    }

    // Create full-resolution RGBA16F Pass 1 VRAM cache image sized to ActiveArea
    if (!impl_->createStorageImageRgba16f(actW, actH, impl_->pass1FullImg, err)) {
        return false;
    }
    if (!impl_->transitionImagesToGeneral({impl_->pass1FullImg.image}, err)) {
        return false;
    }

    impl_->activeMeta = raw.meta;
    impl_->activeLeft = actLeft;
    impl_->activeTop = actTop;
    impl_->activeWidth = actW;
    impl_->activeHeight = actH;
    impl_->hasNegative = true;
    ++impl_->negativeLoadGen;
    impl_->pass1CacheKey = Pass1CacheKey{};
    impl_->pass2CacheKey = Pass2CacheKey{};
    impl_->pass3CacheKey = Pass3CacheKey{};
    impl_->pass3CachedTotalCrystals = 0;
    impl_->pass3CachedEvalCrystals = 0;
    impl_->updateDemosaicDescriptorSet();

    // If working buffers were already allocated, rebind downsample source to the new pass1FullImg
    if (impl_->pass1WorkImg.view != VK_NULL_HANDLE) {
        impl_->updateWorkingDescriptorSets();
    }

    // Warm Pass 1 VRAM cache immediately with default Daylight Assisted WB
    impl_->cancelRequested.store(false, std::memory_order_release);
    float warmPass1Ms = 0.0f;
    if (!impl_->runPass1(WbMode::ASSISTED_STOCK_NATIVE, 5500.0f, 0.0f, 0.0f,
                         GpuPriority::FOREGROUND_DARKROOM, warmPass1Ms, err)) {
        impl_->hasNegative = false;
        return false;
    }

    return true;
}

FrameOutput FilmPipeline::Impl::renderInternal(
    const DarkroomParams& params,
    GpuPriority priority,
    const std::function<void(const TileProgressEvent&, const uint8_t*)>& onTile,
    const std::function<void(const DevelopmentPassEvent&, const uint8_t*)>& onPass,
    bool useProgressiveBath) {

    Impl* impl_ = this;

    FrameOutput out{};
    out.target = params.outputTarget;

    if (impl_->scheduler.shouldYieldBackground(priority)) {
        out.telemetry.cancelled = true;
        return out;
    }

    // Monotonic renderGeneration prevents queued renders from swallowing a newer cancelCurrentRender()
    const uint64_t myGen = impl_->renderGeneration.load(std::memory_order_acquire);

    std::lock_guard<std::mutex> lock(impl_->stateMutex);
    out.telemetry.gpuName = impl_->gpuName;

    if (!impl_->initialized) {
        out.error = "FilmPipeline is not initialized";
        return out;
    }
    if (!impl_->hasNegative) {
        out.error = "No negative loaded; call loadNegative() first";
        return out;
    }

    if (impl_->renderGeneration.load(std::memory_order_acquire) != myGen) {
        out.telemetry.cancelled = true;
        return out;
    }
    impl_->cancelRequested.store(false, std::memory_order_release);
    if (impl_->renderGeneration.load(std::memory_order_acquire) != myGen) {
        impl_->cancelRequested.store(true, std::memory_order_release);
        out.telemetry.cancelled = true;
        return out;
    }

    if (!impl_->scheduler.yieldIfNeeded(priority, impl_->cancelRequested)) {
        out.telemetry.cancelled = true;
        return out;
    }
    const auto isCancelledOrYielded = [&]() {
        return impl_->cancelRequested.load(std::memory_order_acquire) ||
               impl_->renderGeneration.load(std::memory_order_acquire) != myGen ||
               impl_->scheduler.shouldYieldBackground(priority);
    };
    const auto totalStart = std::chrono::steady_clock::now();

    const uint32_t fullW = impl_->activeWidth > 0 ? impl_->activeWidth : impl_->activeMeta.width;
    const uint32_t fullH = impl_->activeHeight > 0 ? impl_->activeHeight : impl_->activeMeta.height;
    const PreparedGeometry geom = computeGeometry(fullW, fullH, params);

    const uint32_t reqW = geom.reqW;
    const uint32_t reqH = geom.reqH;
    const uint32_t outW = geom.outW;
    const uint32_t outH = geom.outH;
    const uint32_t roiX = geom.roiX;
    const uint32_t roiY = geom.roiY;
    const float effectiveShortEdge = geom.effectiveShortEdge;
    const bool isRoiMode = (params.renderScale == RenderScale::ROI_TILE_1TO1);
    const bool largeFrame = (static_cast<uint64_t>(reqW) * reqH > 3'000'000ULL);

    const bool needP010 = (params.outputTarget == OutputTarget::EXPORT_P010_P3);
    if (!impl_->ensureWorkingResources(reqW, reqH, outW, outH, needP010, &out.error)) {
        return out;
    }

    // Upload FilmStockUBO with dynamic resolution-independent 16B full-frame crystal budget
    FilmStockUBO stockData = impl_->resolveStockUbo(params.stock);
    const size_t stockIdx = static_cast<size_t>(params.stock);
    const uint32_t dynCrystalsPerLayer =
        (stockIdx < static_cast<size_t>(StockId::COUNT) && impl_->hasOverride[stockIdx])
            ? static_cast<uint32_t>(std::round(stockData.mcCrystalParams[0]))
            : computeDynamicCrystalsPerLayer(params.stock, fullW, fullH);
    stockData.mcCrystalParams[0] = static_cast<float>(dynCrystalsPerLayer);
    stockData.labChemistry[0] = std::clamp(params.pushPullStops, -2.0f, 3.0f);
    stockData.labChemistry[1] = std::clamp(params.bleachBypass, 0.0f, 1.0f);
    stockData.labChemistry[2] = std::clamp(params.blackPoint, -0.5f, 1.0f);
    stockData.labChemistry[3] = 0.0f;
    std::memcpy(impl_->stockUbo.mapped, &stockData, sizeof(FilmStockUBO));
    impl_->flushBuffer(impl_->stockUbo);
    out.telemetry.crystalsPerLayer = dynCrystalsPerLayer;

    uint32_t progressiveTotalPasses = 1u;
    float dirMs = 0.0f;

    // -------------------------------------------------------------------------
    // Pass 3C Emulsion Cache Check: instant ~5-10 ms Pass 4 for NEG<->POS toggles,
    // Pure Analog CMY enlarger filtration, and full-res Save (P010 / sRGB JPEG)!
    // -------------------------------------------------------------------------
    const bool pass3CacheHit =
        impl_->pass3CacheKey.matches(impl_->negativeLoadGen, params) &&
        impl_->workWidth == reqW && impl_->workHeight == reqH &&
        impl_->pass1WorkImg.view != VK_NULL_HANDLE &&
        impl_->pass2OutImg.view != VK_NULL_HANDLE &&
        impl_->pass3OutImg.view != VK_NULL_HANDLE;

    if (pass3CacheHit) {
        out.telemetry.pass3CacheHit = true;
        out.telemetry.totalUniqueCrystals = impl_->pass3CachedTotalCrystals;
        out.telemetry.evaluatedCrystals = impl_->pass3CachedEvalCrystals;
        out.telemetry.crystalsPerLayer = impl_->pass3CachedCrystalsPerLayer;
        out.telemetry.gpuSubmitCount = impl_->pass3CachedSubmitCount;
        out.telemetry.avgSubmitMs = impl_->pass3CachedAvgSubmitMs;
    } else {
        // Invalidate Pass 3 cache before overwriting working images so cancellation never leaves stale cache
        impl_->pass3CacheKey = Pass3CacheKey{};

        // ---------------------------------------------------------------------
        // Pass 1: Use VRAM cache unless WB mode / stock native Kelvin / Temp / Tint changed
        // ---------------------------------------------------------------------
        const float stockNativeK = stockData.stockMeta[0];
        if (!impl_->pass1CacheKey.matches(params.wbMode, stockNativeK, params.tempShiftK, params.tintShift)) {
            if (!impl_->scheduler.yieldIfNeeded(priority, impl_->cancelRequested)) {
                out.telemetry.cancelled = true;
                return out;
            }
            if (!impl_->runPass1(params.wbMode, stockNativeK, params.tempShiftK, params.tintShift,
                                 priority, out.telemetry.pass1Ms, &out.error)) {
                out.telemetry.cancelled = isCancelledOrYielded();
                return out;
            }
            impl_->pass2CacheKey = Pass2CacheKey{};
        }

        // ---------------------------------------------------------------------
        // Pass 1.5 Patent Lens Optics (when lensProfileId > 0) OR Bit-Exact Bypass Downsample (Lens: Off)
        // ---------------------------------------------------------------------
        if (!impl_->scheduler.yieldIfNeeded(priority, impl_->cancelRequested)) {
            out.telemetry.cancelled = true;
            return out;
        }

        const bool lensEnabled = (params.lensProfileId != 0u &&
                                  params.lensProfileId < static_cast<uint32_t>(LensProfileId::Count));
        if (lensEnabled) {
            if (!impl_->runPass1_5Optics(geom, params, priority, out.telemetry.pass1_5Ms, &out.error)) {
                out.telemetry.cancelled = isCancelledOrYielded();
                return out;
            }
        } else {
            // Strict bit-exact Native (Off) bypass: zero Pass 1.5 overhead, standard downsample.comp
            out.telemetry.pass1_5Ms = 0.0f;
            const float exposureScale = std::pow(2.0f, params.exposureEv);
            float downsampleMs = 0.0f;
            DownsamplePushConstants dsPc{};
            dsPc.fullWidth = fullW;
            dsPc.fullHeight = fullH;
            dsPc.dstWidth = reqW;
            dsPc.dstHeight = reqH;
            dsPc.mode = geom.downsampleMode;
            dsPc.roiX = roiX;
            dsPc.roiY = roiY;
            dsPc.exposureScale = exposureScale;
            dsPc.cropOriginX = geom.cropOriginX;
            dsPc.cropOriginY = geom.cropOriginY;
            dsPc.cropWidth = geom.cropW;
            dsPc.cropHeight = geom.cropH;

            if (!impl_->submitTimedCommands(
                    priority,
                    [&](VkCommandBuffer cb) {
                        impl_->vk.vkCmdBindPipeline(cb, VK_PIPELINE_BIND_POINT_COMPUTE, impl_->downsamplePipe);
                        impl_->vk.vkCmdBindDescriptorSets(
                            cb, VK_PIPELINE_BIND_POINT_COMPUTE, impl_->downsamplePl,
                            0, 1, &impl_->downsampleDs, 0, nullptr);
                        impl_->vk.vkCmdPushConstants(
                            cb, impl_->downsamplePl, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(dsPc), &dsPc);
                        impl_->vk.vkCmdDispatch(cb, divCeil(reqW, 16u), divCeil(reqH, 16u), 1u);

                        VkImageMemoryBarrier barrier{};
                        barrier.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
                        barrier.srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
                        barrier.dstAccessMask = VK_ACCESS_SHADER_READ_BIT;
                        barrier.oldLayout = VK_IMAGE_LAYOUT_GENERAL;
                        barrier.newLayout = VK_IMAGE_LAYOUT_GENERAL;
                        barrier.srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
                        barrier.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
                        barrier.image = impl_->pass1WorkImg.image;
                        barrier.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
                        impl_->vk.vkCmdPipelineBarrier(
                            cb, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                            0, 0, nullptr, 0, nullptr, 1, &barrier);
                    },
                    downsampleMs,
                    &out.error)) {
                out.telemetry.cancelled = isCancelledOrYielded();
                return out;
            }
            out.telemetry.pass1Ms += downsampleMs;
        }

        // ---------------------------------------------------------------------
        // Physical Quartz Date Stamp (optional, pre-Pass 2) + Pass 2: Film Halation
        // Injected in-place on pass1WorkImg (never mutates Pass 1 cached pass1FullImg!)
        // so LED exposure naturally halates in Pass 2 & acquires silver grain in Pass 3.
        // ---------------------------------------------------------------------
        if (!impl_->scheduler.yieldIfNeeded(priority, impl_->cancelRequested)) {
            out.telemetry.cancelled = true;
            return out;
        }
        if (!impl_->ensurePass2TempImage(&out.error)) {
            return out;
        }

        {
            const bool dateStampActive =
                (params.dateStampMode == static_cast<uint32_t>(DateStampMode::CAPTURE_DATE) ||
                 params.dateStampMode == static_cast<uint32_t>(DateStampMode::RETRO_CUSTOM_YEAR));
            const DateStampPushConstants dsStampPc = buildDateStampPushConstants(geom, params);

            HalationPushConstants hPc{};
            hPc.width = reqW;
            hPc.height = reqH;
            hPc.passStage = 0u;
            hPc.effectiveShortEdge = effectiveShortEdge;
            hPc.userStrength = params.halationStrength;

            HalationPushConstants vPc = hPc;
            vPc.passStage = 1u;

            if (!impl_->submitTimedCommands(
                    priority,
                    [&](VkCommandBuffer cb) {
                        const uint32_t gx = divCeil(reqW, 16u);
                        const uint32_t gy = divCeil(reqH, 16u);

                        if (dateStampActive) {
                            impl_->vk.vkCmdBindPipeline(cb, VK_PIPELINE_BIND_POINT_COMPUTE, impl_->dateStampPipe);
                            impl_->vk.vkCmdBindDescriptorSets(
                                cb, VK_PIPELINE_BIND_POINT_COMPUTE, impl_->dateStampPl,
                                0, 1, &impl_->dateStampDs, 0, nullptr);
                            impl_->vk.vkCmdPushConstants(
                                cb, impl_->dateStampPl, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(dsStampPc), &dsStampPc);
                            impl_->vk.vkCmdDispatch(cb, gx, gy, 1u);

                            VkImageMemoryBarrier bDate{};
                            bDate.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
                            bDate.srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
                            bDate.dstAccessMask = VK_ACCESS_SHADER_READ_BIT;
                            bDate.oldLayout = VK_IMAGE_LAYOUT_GENERAL;
                            bDate.newLayout = VK_IMAGE_LAYOUT_GENERAL;
                            bDate.srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
                            bDate.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
                            bDate.image = impl_->pass1WorkImg.image;
                            bDate.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
                            impl_->vk.vkCmdPipelineBarrier(
                                cb, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                                0, 0, nullptr, 0, nullptr, 1, &bDate);
                        }

                        // Stage 0: Highlight extract + Horizontal scatter
                        impl_->vk.vkCmdBindPipeline(cb, VK_PIPELINE_BIND_POINT_COMPUTE, impl_->halationPipe);
                        impl_->vk.vkCmdBindDescriptorSets(
                            cb, VK_PIPELINE_BIND_POINT_COMPUTE, impl_->halationPl,
                            0, 1, &impl_->halationHDs, 0, nullptr);
                        impl_->vk.vkCmdPushConstants(
                            cb, impl_->halationPl, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(hPc), &hPc);
                        impl_->vk.vkCmdDispatch(cb, gx, gy, 1u);

                        VkImageMemoryBarrier b1{};
                        b1.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
                        b1.srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
                        b1.dstAccessMask = VK_ACCESS_SHADER_READ_BIT;
                        b1.oldLayout = VK_IMAGE_LAYOUT_GENERAL;
                        b1.newLayout = VK_IMAGE_LAYOUT_GENERAL;
                        b1.srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
                        b1.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
                        b1.image = impl_->pass2TempImg.image;
                        b1.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
                        impl_->vk.vkCmdPipelineBarrier(
                            cb, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                            0, 0, nullptr, 0, nullptr, 1, &b1);

                        // Stage 1: Vertical scatter + Back-reflection injection
                        impl_->vk.vkCmdBindDescriptorSets(
                            cb, VK_PIPELINE_BIND_POINT_COMPUTE, impl_->halationPl,
                            0, 1, &impl_->halationVDs, 0, nullptr);
                        impl_->vk.vkCmdPushConstants(
                            cb, impl_->halationPl, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(vPc), &vPc);
                        impl_->vk.vkCmdDispatch(cb, gx, gy, 1u);

                        VkImageMemoryBarrier b2 = b1;
                        b2.image = impl_->pass2OutImg.image;
                        impl_->vk.vkCmdPipelineBarrier(
                            cb, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                            0, 0, nullptr, 0, nullptr, 1, &b2);
                    },
                    out.telemetry.pass2Ms,
                    &out.error)) {
                out.telemetry.cancelled = isCancelledOrYielded();
                return out;
            }
            impl_->pass2CacheKey.setFrom(params);
            impl_->pass2CropW = geom.cropW;
            impl_->pass2CropH = geom.cropH;
        }

        // ---------------------------------------------------------------------
        // Pass 3: Film Emulsion (3A Hybrid vs 3B 1:1 Direct Monte Carlo)
        // ---------------------------------------------------------------------
        if (!impl_->scheduler.yieldIfNeeded(priority, impl_->cancelRequested)) {
            out.telemetry.cancelled = true;
            return out;
        }
        if (!impl_->ensurePass3RawImage(&out.error)) {
            return out;
        }

        if (params.emulsionMode == EmulsionMode::MONTE_CARLO) {
            // Reclaim pass2TempImg before allocating 200 MB RGBA32F pass3AccumImg on large frames
            // so pass2TempImg and pass3AccumImg never coexist in VRAM.
            if (largeFrame) {
                impl_->destroyImage(impl_->pass2TempImg);
            }
            if (!impl_->ensurePass3AccumImage(&out.error)) {
                return out;
            }

            vk::TileDispatchContext tileCtx{};
            tileCtx.vk = &impl_->vk;
            tileCtx.device = impl_->device;
            tileCtx.computeQueue = impl_->computeQueue;
            tileCtx.cmdBuf = impl_->cmdBuf;
            tileCtx.fence = impl_->fence;
            tileCtx.queryPool = impl_->queryPool;
            tileCtx.timestampPeriodNs = impl_->timestampPeriodNs;
            tileCtx.timestampsSupported = impl_->timestampsSupported;
            tileCtx.mcPipeline = impl_->mcPipe;
            tileCtx.mcPipelineLayout = impl_->mcPl;
            tileCtx.mcDescSet = impl_->mcDs;
            tileCtx.outputPipeline = impl_->outputPipe;
            tileCtx.outputPipelineLayout = impl_->outputPl;
            tileCtx.outputDescSet = impl_->outputPreviewDs;
            tileCtx.pass3AccumImage = impl_->pass3AccumImg.image;
            tileCtx.pass3RawImage = impl_->pass3RawImg.image;
            tileCtx.rgbaOutMemory = impl_->rgbaOutBuf.memory;
            tileCtx.rgbaOutMapped = static_cast<const uint8_t*>(impl_->rgbaOutBuf.mapped);
            tileCtx.rgbaOutHostCoherent = impl_->rgbaOutBuf.hostCoherent;
            tileCtx.previewWidth = outW;
            tileCtx.previewHeight = outH;
            tileCtx.sensorFullWidth = fullW;
            tileCtx.sensorFullHeight = fullH;
            tileCtx.scheduler = &impl_->scheduler;
            tileCtx.cancelFlag = &impl_->cancelRequested;

            vk::TileRunResult tr{};
            if (useProgressiveBath) {
                // Full-frame coupled bath kinetics for BOTH PROXY_2MP and FULL_RES!
                // Adaptive 65-85 ms/submit rowBands keep every submit TDR-safe across
                // Adreno & Xclipse while streaming lightweight outW x outH previews to onPass.
                tr = vk::TileScheduler::executeProgressiveBath(
                    tileCtx, stockData, reqW, reqH, geom.cropW, geom.cropH,
                    roiX, roiY, isRoiMode, params, priority, onPass);
            } else {
                tr = vk::TileScheduler::executeAdaptiveTiles(
                    tileCtx, stockData, reqW, reqH, geom.cropW, geom.cropH,
                    roiX, roiY, isRoiMode, params, priority, onTile);
            }

            // Immediately reclaim 86-200 MB RGBA32F accumulation buffer right after Pass 3B!
            impl_->destroyImage(impl_->pass3AccumImg);

            progressiveTotalPasses = std::max(tr.totalDevelopmentPasses, 1u);

            out.telemetry.pass3Ms = tr.totalMcGpuMs;
            out.telemetry.pass4Ms = tr.totalOutputGpuMs;
            out.telemetry.tilesCompleted = tr.tilesCompleted;
            out.telemetry.gpuSubmitCount = tr.gpuSubmitCount;
            out.telemetry.avgSubmitMs = tr.avgSubmitMs;
            out.telemetry.totalUniqueCrystals = tr.totalUniqueCrystals;
            out.telemetry.evaluatedCrystals = tr.evaluatedCrystals;
            out.telemetry.cancelled = tr.cancelled;

            if (!tr.ok) {
                out.error = tr.error;
                return out;
            }
        } else {
            HybridPushConstants hybPc{};
            hybPc.width = reqW;
            hybPc.height = reqH;
            hybPc.roiOriginX = roiX;
            hybPc.roiOriginY = roiY;
            hybPc.effectiveShortEdge = effectiveShortEdge;
            hybPc.userGrainStrength = params.grainStrength;
            hybPc.seed = params.mcSeed;

            if (!impl_->submitTimedCommands(
                    priority,
                    [&](VkCommandBuffer cb) {
                        impl_->vk.vkCmdBindPipeline(cb, VK_PIPELINE_BIND_POINT_COMPUTE, impl_->hybridPipe);
                        impl_->vk.vkCmdBindDescriptorSets(
                            cb, VK_PIPELINE_BIND_POINT_COMPUTE, impl_->hybridPl,
                            0, 1, &impl_->emulsionDs, 0, nullptr);
                        impl_->vk.vkCmdPushConstants(
                            cb, impl_->hybridPl, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(hybPc), &hybPc);
                        impl_->vk.vkCmdDispatch(cb, divCeil(reqW, 16u), divCeil(reqH, 16u), 1u);

                        VkImageMemoryBarrier barrier{};
                        barrier.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
                        barrier.srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
                        barrier.dstAccessMask = VK_ACCESS_SHADER_READ_BIT;
                        barrier.oldLayout = VK_IMAGE_LAYOUT_GENERAL;
                        barrier.newLayout = VK_IMAGE_LAYOUT_GENERAL;
                        barrier.srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
                        barrier.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
                        barrier.image = impl_->pass3RawImg.image;
                        barrier.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
                        impl_->vk.vkCmdPipelineBarrier(
                            cb, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                            0, 0, nullptr, 0, nullptr, 1, &barrier);
                    },
                    out.telemetry.pass3Ms,
                    &out.error)) {
                out.telemetry.cancelled = isCancelledOrYielded();
                return out;
            }
            out.telemetry.tilesCompleted = 1u;
            out.telemetry.gpuSubmitCount = 1u;
            out.telemetry.avgSubmitMs = out.telemetry.pass3Ms;
        }

        // ---------------------------------------------------------------------
        // Pass 3C: Spatial DIR Coupler Chemical Diffusion & Mackie-Line Edge Acutance
        // (runs seamlessly over the full working frame after BOTH Pass 3A and Pass 3B)
        // ---------------------------------------------------------------------
        if (!impl_->scheduler.yieldIfNeeded(priority, impl_->cancelRequested)) {
            out.telemetry.cancelled = true;
            return out;
        }
        if (!impl_->ensurePass2TempImage(&out.error)) {
            return out;
        }

        {
            DirDiffusionPushConstants dirHPc{};
            dirHPc.width = reqW;
            dirHPc.height = reqH;
            dirHPc.passStage = 0u;
            dirHPc.effectiveShortEdge = effectiveShortEdge;

            DirDiffusionPushConstants dirVPc = dirHPc;
            dirVPc.passStage = 1u;

            if (!impl_->submitTimedCommands(
                    priority,
                    [&](VkCommandBuffer cb) {
                        const uint32_t gx = divCeil(reqW, 16u);
                        const uint32_t gy = divCeil(reqH, 16u);

                        // Stage 0: Horizontal chemical spread (pass3Raw -> pass2Temp)
                        impl_->vk.vkCmdBindPipeline(cb, VK_PIPELINE_BIND_POINT_COMPUTE, impl_->dirPipe);
                        impl_->vk.vkCmdBindDescriptorSets(
                            cb, VK_PIPELINE_BIND_POINT_COMPUTE, impl_->dirPl,
                            0, 1, &impl_->dirHDs, 0, nullptr);
                        impl_->vk.vkCmdPushConstants(
                            cb, impl_->dirPl, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(dirHPc), &dirHPc);
                        impl_->vk.vkCmdDispatch(cb, gx, gy, 1u);

                        VkImageMemoryBarrier b1{};
                        b1.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
                        b1.srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
                        b1.dstAccessMask = VK_ACCESS_SHADER_READ_BIT;
                        b1.oldLayout = VK_IMAGE_LAYOUT_GENERAL;
                        b1.newLayout = VK_IMAGE_LAYOUT_GENERAL;
                        b1.srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
                        b1.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
                        b1.image = impl_->pass2TempImg.image;
                        b1.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
                        impl_->vk.vkCmdPipelineBarrier(
                            cb, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                            0, 0, nullptr, 0, nullptr, 1, &b1);

                        // Stage 1: Vertical spread + cross-layer DIR + intra-layer Mackie lines (pass3Out)
                        impl_->vk.vkCmdBindDescriptorSets(
                            cb, VK_PIPELINE_BIND_POINT_COMPUTE, impl_->dirPl,
                            0, 1, &impl_->dirVDs, 0, nullptr);
                        impl_->vk.vkCmdPushConstants(
                            cb, impl_->dirPl, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(dirVPc), &dirVPc);
                        impl_->vk.vkCmdDispatch(cb, gx, gy, 1u);

                        VkImageMemoryBarrier b2 = b1;
                        b2.image = impl_->pass3OutImg.image;
                        impl_->vk.vkCmdPipelineBarrier(
                            cb, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                            0, 0, nullptr, 0, nullptr, 1, &b2);
                    },
                    dirMs,
                    &out.error)) {
                out.telemetry.cancelled = isCancelledOrYielded();
                return out;
            }
            out.telemetry.pass3Ms += dirMs;
        }

        // Reclaim transient scratch images on large FULL_RES frames right after Pass 3C caches pass3OutImg
        if (largeFrame) {
            impl_->destroyImage(impl_->pass2TempImg);
            impl_->destroyImage(impl_->pass3RawImg);
        }

        impl_->pass3CacheKey.setFrom(impl_->negativeLoadGen, params);
        impl_->pass3CachedTotalCrystals = out.telemetry.totalUniqueCrystals;
        impl_->pass3CachedEvalCrystals = out.telemetry.evaluatedCrystals;
        impl_->pass3CachedCrystalsPerLayer = out.telemetry.crystalsPerLayer;
        impl_->pass3CachedSubmitCount = out.telemetry.gpuSubmitCount;
        impl_->pass3CachedAvgSubmitMs = out.telemetry.avgSubmitMs;
    }

    // -------------------------------------------------------------------------
    // Pass 4: Print / Scanner Curve, X-Ray Visualizer & Target Output Transform
    // -------------------------------------------------------------------------
    const uint32_t p010StrideY = (reqW + 1u) & ~1u;
    if (!impl_->scheduler.yieldIfNeeded(priority, impl_->cancelRequested)) {
        out.telemetry.cancelled = true;
        return out;
    }

    vk::OutputPushConstants outPc{};
    outPc.workWidth = reqW;
    outPc.workHeight = reqH;
    outPc.tileOriginX = 0u;
    outPc.tileOriginY = 0u;
    outPc.tileWidth = reqW;
    outPc.tileHeight = reqH;
    outPc.outputTarget = static_cast<uint32_t>(params.outputTarget);
    outPc.xrayStage = static_cast<uint32_t>(params.xrayStage);
    outPc.wbMode = static_cast<uint32_t>(params.wbMode);
    outPc.p010StrideY = p010StrideY;
    outPc.enlargerC = params.enlargerC;
    outPc.enlargerM = params.enlargerM;
    outPc.enlargerY = params.enlargerY;
    outPc.applyInlineDir = 0u;
    outPc.dstWidth = outW;
    outPc.dstHeight = outH;

    float pass4Ms = 0.0f;
    if (!impl_->submitTimedCommands(
            priority,
            [&](VkCommandBuffer cb) {
                impl_->vk.vkCmdBindPipeline(cb, VK_PIPELINE_BIND_POINT_COMPUTE, impl_->outputPipe);
                impl_->vk.vkCmdBindDescriptorSets(
                    cb, VK_PIPELINE_BIND_POINT_COMPUTE, impl_->outputPl,
                    0, 1, &impl_->outputDs, 0, nullptr);
                impl_->vk.vkCmdPushConstants(
                    cb, impl_->outputPl, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(outPc), &outPc);
                impl_->vk.vkCmdDispatch(cb, divCeil(outW, 16u), divCeil(outH, 16u), 1u);

                VkMemoryBarrier hostBarrier{};
                hostBarrier.sType = VK_STRUCTURE_TYPE_MEMORY_BARRIER;
                hostBarrier.srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
                hostBarrier.dstAccessMask = VK_ACCESS_HOST_READ_BIT;
                impl_->vk.vkCmdPipelineBarrier(
                    cb, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_HOST_BIT,
                    0, 1, &hostBarrier, 0, nullptr, 0, nullptr);
            },
            pass4Ms,
            &out.error)) {
        out.telemetry.cancelled = isCancelledOrYielded();
        return out;
    }
    out.telemetry.pass4Ms += pass4Ms;

    // -------------------------------------------------------------------------
    // Host Readback into FrameOutput
    // -------------------------------------------------------------------------
    out.width = outW;
    out.height = outH;
    const char* finalStageLabel = pass3CacheHit
        ? "Cached Emulsion · Pass 4"
        : "Spatial DIR · Mackie Acutance";

    if (params.outputTarget == OutputTarget::DISPLAY_RGBA8) {
        impl_->invalidateBuffer(impl_->rgbaOutBuf);
        const size_t totalBytes = static_cast<size_t>(outW) * outH * 4u;
        out.rgba8.resize(totalBytes);
        std::memcpy(out.rgba8.data(), impl_->rgbaOutBuf.mapped, totalBytes);

        if (useProgressiveBath && onPass) {
            DevelopmentPassEvent finalEv{};
            finalEv.passIndex = progressiveTotalPasses;
            finalEv.totalPasses = progressiveTotalPasses;
            finalEv.progress01 = 1.0f;
            finalEv.stageLabel = finalStageLabel;
            finalEv.activeStratum = 3u;
            finalEv.activeLayerMask = (stockData.stockMeta[1] > 0.5f) ? 1u : 7u;
            finalEv.gpuMs = pass3CacheHit ? out.telemetry.pass4Ms : dirMs;
            finalEv.cumulativeCrystals = out.telemetry.evaluatedCrystals;
            finalEv.width = outW;
            finalEv.height = outH;
            onPass(finalEv, out.rgba8.data());
        }
    } else if (params.outputTarget == OutputTarget::EXPORT_SRGB_RGB8) {
        impl_->invalidateBuffer(impl_->rgbaOutBuf);
        const size_t pixelCount = static_cast<size_t>(outW) * outH;
        out.rgb8.resize(pixelCount * 3u);
        const auto* src = static_cast<const uint8_t*>(impl_->rgbaOutBuf.mapped);
        uint8_t* dst = out.rgb8.data();
        for (size_t i = 0; i < pixelCount; ++i) {
            dst[i * 3u + 0u] = src[i * 4u + 0u];
            dst[i * 3u + 1u] = src[i * 4u + 1u];
            dst[i * 3u + 2u] = src[i * 4u + 2u];
        }
        if (useProgressiveBath && onPass) {
            DevelopmentPassEvent finalEv{};
            finalEv.passIndex = progressiveTotalPasses;
            finalEv.totalPasses = progressiveTotalPasses;
            finalEv.progress01 = 1.0f;
            finalEv.stageLabel = finalStageLabel;
            finalEv.activeStratum = 3u;
            finalEv.activeLayerMask = (stockData.stockMeta[1] > 0.5f) ? 1u : 7u;
            finalEv.gpuMs = pass3CacheHit ? out.telemetry.pass4Ms : dirMs;
            finalEv.cumulativeCrystals = out.telemetry.evaluatedCrystals;
            finalEv.width = outW;
            finalEv.height = outH;
            onPass(finalEv, nullptr);
        }
    } else if (params.outputTarget == OutputTarget::EXPORT_P010_P3) {
        impl_->invalidateBuffer(impl_->p010YOutBuf);
        impl_->invalidateBuffer(impl_->p010UVOutBuf);

        const size_t yCount = static_cast<size_t>(p010StrideY) * reqH;
        const size_t uvCount = static_cast<size_t>(p010StrideY) * ((reqH + 1u) / 2u);
        out.p010Y.resize(yCount);
        out.p010UV.resize(uvCount);
        std::memcpy(out.p010Y.data(), impl_->p010YOutBuf.mapped, yCount * sizeof(uint16_t));
        std::memcpy(out.p010UV.data(), impl_->p010UVOutBuf.mapped, uvCount * sizeof(uint16_t));

        if (useProgressiveBath && onPass) {
            DevelopmentPassEvent finalEv{};
            finalEv.passIndex = progressiveTotalPasses;
            finalEv.totalPasses = progressiveTotalPasses;
            finalEv.progress01 = 1.0f;
            finalEv.stageLabel = finalStageLabel;
            finalEv.activeStratum = 3u;
            finalEv.activeLayerMask = (stockData.stockMeta[1] > 0.5f) ? 1u : 7u;
            finalEv.gpuMs = pass3CacheHit ? out.telemetry.pass4Ms : dirMs;
            finalEv.cumulativeCrystals = out.telemetry.evaluatedCrystals;
            finalEv.width = outW;
            finalEv.height = outH;
            onPass(finalEv, nullptr);
        }
    }

    const auto totalEnd = std::chrono::steady_clock::now();
    out.telemetry.totalMs =
        std::chrono::duration<float, std::milli>(totalEnd - totalStart).count();
    out.ok = true;
    return out;
}

FrameOutput FilmPipeline::render(
    const DarkroomParams& params,
    GpuPriority priority,
    std::function<void(const TileProgressEvent&, const uint8_t*)> onTile) {
    return impl_->renderInternal(params, priority, onTile, nullptr, false);
}

FrameOutput FilmPipeline::renderProgressive(
    const DarkroomParams& params,
    GpuPriority priority,
    std::function<void(const DevelopmentPassEvent&, const uint8_t*)> onPass) {
    return impl_->renderInternal(params, priority, nullptr, onPass, true);
}


void FilmPipeline::cancelCurrentRender() {
    impl_->renderGeneration.fetch_add(1u, std::memory_order_acq_rel);
    impl_->cancelRequested.store(true, std::memory_order_release);
    impl_->scheduler.notifyAll();
}

void FilmPipeline::setForegroundActive(bool active) {
    impl_->scheduler.setForegroundActive(active);
}


bool FilmPipeline::hasActiveNegative() const {
    std::lock_guard<std::mutex> lock(impl_->stateMutex);
    return impl_->hasNegative;
}

const DngMetadata& FilmPipeline::activeMetadata() const {
    return impl_->activeMeta;
}

void FilmPipeline::setStockUboOverride(StockId stock, const FilmStockUBO* overrideUbo) {
    const size_t idx = static_cast<size_t>(stock);
    if (idx >= static_cast<size_t>(StockId::COUNT)) return;
    std::lock_guard<std::mutex> lock(impl_->stateMutex);
    if (overrideUbo) {
        impl_->overrideUbos[idx] = *overrideUbo;
        impl_->hasOverride[idx] = true;
    } else {
        impl_->hasOverride[idx] = false;
    }
    impl_->pass3CacheKey = Pass3CacheKey{};
}

std::string FilmPipeline::deviceName() const {
    std::lock_guard<std::mutex> lock(impl_->stateMutex);
    return impl_->gpuName;
}

} // namespace agx
