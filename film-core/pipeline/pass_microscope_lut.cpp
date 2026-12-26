#include "film_pipeline_impl.h"

#include <lens_profiles.h>

#include <algorithm>
#include <cmath>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

namespace agx {

float pushPullLayerGammaStopsCpu(int layerIdx, float p, bool isMono, bool isSlide) {
    if (isMono || std::abs(p) <= 1e-5f) {
        return p;
    }
    const float spread = isSlide ? 0.10f : 0.22f;
    const float scale = (layerIdx == 0) ? (1.0f + spread) : ((layerIdx == 2) ? (1.0f - spread) : 1.0f);
    return p * scale;
}

float pushPullLayerFogProbCpu(int layerIdx, float baseFogProb, float p, bool isMono, bool isSlide) {
    if (p <= 0.0f) {
        return std::clamp(baseFogProb, 0.0f, 0.25f);
    }
    float fogMult = std::exp2(0.45f * p);
    if (!isMono && !isSlide) {
        const float t = std::clamp(p * 0.5f, 0.0f, 1.0f);
        const float layerScale = (layerIdx == 0) ? 0.70f : ((layerIdx == 1) ? 1.32f : 1.12f);
        fogMult *= (1.0f + (layerScale - 1.0f) * t);
    }
    return std::clamp(baseFogProb * fogMult, 0.0f, 0.25f);
}

float nuttingToOpticalDensityCpu(
    float nuttingSum, float dMin, float layerDMax, float couplerSat,
    float pushPullStops, float fogFloor) {
    constexpr float kLog10E = 0.4342944819f;
    const float sat = std::max(couplerSat, 0.5f);
    const float dOptRaw = kLog10E * sat * std::max(nuttingSum, 0.0f);
    const float satNorm = 1.0f / std::max(1.0f - std::exp(-kLog10E * sat), 1e-4f);
    float dEffFrac = (1.0f - std::exp(-dOptRaw)) * satNorm;
    if (std::abs(pushPullStops) > 1e-5f) {
        const float gammaScale = std::clamp(1.0f + 0.14f * pushPullStops, 0.66f, 1.54f);
        const float fFloor = std::clamp(fogFloor, 0.0f, 0.35f);
        const float net = std::clamp((dEffFrac - fFloor) / std::max(1.0f - fFloor, 1e-4f), 0.0f, 1.0f);
        const float a = std::pow(std::max(net, 1e-6f), gammaScale);
        const float b = std::pow(std::max(1.0f - net, 1e-6f), gammaScale);
        const float shaped = a / std::max(a + b, 1e-6f);
        const float dMaxGain = std::clamp(1.0f + 0.06f * pushPullStops, 0.85f, 1.22f);
        dEffFrac = fFloor + (1.0f - fFloor) * shaped * dMaxGain;
    }
    return dMin + layerDMax * dEffFrac;
}

MicroscopeSlabResult FilmPipeline::sampleMicroscopeSlab(
    const DarkroomParams& params,
    float centerU,
    float centerV,
    float patchWidthUm,
    float patchHeightUm) {

    MicroscopeSlabResult res{};
    res.centerU = std::clamp(centerU, 0.0f, 1.0f);
    res.centerV = std::clamp(centerV, 0.0f, 1.0f);
    res.patchWidthUm = std::clamp(patchWidthUm, 10.0f, 300.0f);
    res.patchHeightUm = std::clamp(patchHeightUm, 10.0f, 300.0f);

    const uint64_t myGen = impl_->renderGeneration.load(std::memory_order_acquire);
    std::lock_guard<std::mutex> lock(impl_->stateMutex);
    if (!impl_->initialized) {
        res.error = "FilmPipeline is not initialized";
        return res;
    }
    if (!impl_->hasNegative) {
        res.error = "No negative loaded; call loadNegative() first";
        return res;
    }
    if (impl_->renderGeneration.load(std::memory_order_acquire) != myGen) {
        res.error = "Microscope sample cancelled";
        return res;
    }

    const uint32_t fullW = impl_->activeWidth > 0 ? impl_->activeWidth : impl_->activeMeta.width;
    const uint32_t fullH = impl_->activeHeight > 0 ? impl_->activeHeight : impl_->activeMeta.height;

    DarkroomParams slabParams = params;
    if (slabParams.renderScale == RenderScale::ROI_TILE_1TO1) {
        slabParams.renderScale = RenderScale::PROXY_2MP;
    }
    const PreparedGeometry geom = computeGeometry(fullW, fullH, slabParams);

    FilmStockUBO stockData = impl_->resolveStockUbo(slabParams.stock);
    const size_t stockIdx = static_cast<size_t>(slabParams.stock);
    const uint32_t dynCrystalsPerLayer =
        (stockIdx < static_cast<size_t>(StockId::COUNT) && impl_->hasOverride[stockIdx])
            ? static_cast<uint32_t>(std::round(stockData.mcCrystalParams[0]))
            : computeDynamicCrystalsPerLayer(slabParams.stock, fullW, fullH);
    stockData.mcCrystalParams[0] = static_cast<float>(dynCrystalsPerLayer);
    stockData.labChemistry[0] = std::clamp(slabParams.pushPullStops, -2.0f, 3.0f);
    stockData.labChemistry[1] = std::clamp(slabParams.bleachBypass, 0.0f, 1.0f);
    stockData.labChemistry[2] = std::clamp(slabParams.blackPoint, -0.5f, 1.0f);
    stockData.labChemistry[3] = 0.0f;
    std::memcpy(impl_->stockUbo.mapped, &stockData, sizeof(FilmStockUBO));
    impl_->flushBuffer(impl_->stockUbo);

    impl_->cancelRequested.store(false, std::memory_order_release);

    // Prepare Pass 1 + Downsample + Pass 2 only when cache misses (dragging crosshair = < 2 ms!)
    if (!impl_->pass2CacheKey.matches(slabParams) ||
        impl_->workWidth != geom.reqW || impl_->workHeight != geom.reqH ||
        impl_->pass2OutImg.view == VK_NULL_HANDLE) {
        if (!impl_->ensureWorkingResources(geom.reqW, geom.reqH, geom.reqW, geom.reqH, false, &res.error)) {
            return res;
        }
        if (!impl_->ensurePass2TempImage(&res.error)) {
            return res;
        }
        impl_->pass3CacheKey = Pass3CacheKey{};
        const float stockNativeK = stockData.stockMeta[0];
        if (!impl_->pass1CacheKey.matches(slabParams.wbMode, stockNativeK, slabParams.tempShiftK, slabParams.tintShift)) {
            float p1Ms = 0.0f;
            if (!impl_->runPass1(slabParams.wbMode, stockNativeK, slabParams.tempShiftK, slabParams.tintShift,
                                 GpuPriority::FOREGROUND_DARKROOM, p1Ms, &res.error)) {
                return res;
            }
        }
        const bool slabLensEnabled =
            (slabParams.lensProfileId != 0u &&
             slabParams.lensProfileId < static_cast<uint32_t>(LensProfileId::Count));
        if (slabLensEnabled) {
            float lensMs = 0.0f;
            if (!impl_->runPass1_5Optics(geom, slabParams, GpuPriority::FOREGROUND_DARKROOM, lensMs, &res.error)) {
                return res;
            }
        }

        DownsamplePushConstants dsPc{};
        dsPc.fullWidth = fullW;
        dsPc.fullHeight = fullH;
        dsPc.dstWidth = geom.reqW;
        dsPc.dstHeight = geom.reqH;
        dsPc.mode = geom.downsampleMode;
        dsPc.roiX = geom.roiX;
        dsPc.roiY = geom.roiY;
        dsPc.exposureScale = std::pow(2.0f, slabParams.exposureEv);
        dsPc.cropOriginX = geom.cropOriginX;
        dsPc.cropOriginY = geom.cropOriginY;
        dsPc.cropWidth = geom.cropW;
        dsPc.cropHeight = geom.cropH;

        const bool slabDateActive =
            (slabParams.dateStampMode == static_cast<uint32_t>(DateStampMode::CAPTURE_DATE) ||
             slabParams.dateStampMode == static_cast<uint32_t>(DateStampMode::RETRO_CUSTOM_YEAR));
        const DateStampPushConstants slabDatePc = buildDateStampPushConstants(geom, slabParams);

        HalationPushConstants hPc{};
        hPc.width = geom.reqW;
        hPc.height = geom.reqH;
        hPc.passStage = 0u;
        hPc.effectiveShortEdge = geom.effectiveShortEdge;
        hPc.userStrength = slabParams.halationStrength;
        HalationPushConstants vPc = hPc;
        vPc.passStage = 1u;

        float prepMs = 0.0f;
        if (!impl_->submitTimedCommands(
                GpuPriority::FOREGROUND_DARKROOM,
                [&](VkCommandBuffer cb) {
                    const uint32_t gx = divCeil(geom.reqW, 16u);
                    const uint32_t gy = divCeil(geom.reqH, 16u);

                    VkImageMemoryBarrier b0{};
                    b0.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
                    b0.srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
                    b0.dstAccessMask = VK_ACCESS_SHADER_READ_BIT;
                    b0.oldLayout = VK_IMAGE_LAYOUT_GENERAL;
                    b0.newLayout = VK_IMAGE_LAYOUT_GENERAL;
                    b0.srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
                    b0.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
                    b0.image = impl_->pass1WorkImg.image;
                    b0.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};

                    if (!slabLensEnabled) {
                        impl_->vk.vkCmdBindPipeline(cb, VK_PIPELINE_BIND_POINT_COMPUTE, impl_->downsamplePipe);
                        impl_->vk.vkCmdBindDescriptorSets(
                            cb, VK_PIPELINE_BIND_POINT_COMPUTE, impl_->downsamplePl,
                            0, 1, &impl_->downsampleDs, 0, nullptr);
                        impl_->vk.vkCmdPushConstants(
                            cb, impl_->downsamplePl, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(dsPc), &dsPc);
                        impl_->vk.vkCmdDispatch(cb, gx, gy, 1u);

                        impl_->vk.vkCmdPipelineBarrier(
                            cb, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                            0, 0, nullptr, 0, nullptr, 1, &b0);
                    }

                    if (slabDateActive) {
                        impl_->vk.vkCmdBindPipeline(cb, VK_PIPELINE_BIND_POINT_COMPUTE, impl_->dateStampPipe);
                        impl_->vk.vkCmdBindDescriptorSets(
                            cb, VK_PIPELINE_BIND_POINT_COMPUTE, impl_->dateStampPl,
                            0, 1, &impl_->dateStampDs, 0, nullptr);
                        impl_->vk.vkCmdPushConstants(
                            cb, impl_->dateStampPl, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(slabDatePc), &slabDatePc);
                        impl_->vk.vkCmdDispatch(cb, gx, gy, 1u);

                        impl_->vk.vkCmdPipelineBarrier(
                            cb, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                            0, 0, nullptr, 0, nullptr, 1, &b0);
                    }

                    impl_->vk.vkCmdBindPipeline(cb, VK_PIPELINE_BIND_POINT_COMPUTE, impl_->halationPipe);
                    impl_->vk.vkCmdBindDescriptorSets(
                        cb, VK_PIPELINE_BIND_POINT_COMPUTE, impl_->halationPl,
                        0, 1, &impl_->halationHDs, 0, nullptr);
                    impl_->vk.vkCmdPushConstants(
                        cb, impl_->halationPl, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(hPc), &hPc);
                    impl_->vk.vkCmdDispatch(cb, gx, gy, 1u);

                    VkImageMemoryBarrier b1 = b0;
                    b1.image = impl_->pass2TempImg.image;
                    impl_->vk.vkCmdPipelineBarrier(
                        cb, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                        0, 0, nullptr, 0, nullptr, 1, &b1);

                    impl_->vk.vkCmdBindDescriptorSets(
                        cb, VK_PIPELINE_BIND_POINT_COMPUTE, impl_->halationPl,
                        0, 1, &impl_->halationVDs, 0, nullptr);
                    impl_->vk.vkCmdPushConstants(
                        cb, impl_->halationPl, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(vPc), &vPc);
                    impl_->vk.vkCmdDispatch(cb, gx, gy, 1u);

                    VkImageMemoryBarrier b2 = b0;
                    b2.image = impl_->pass2OutImg.image;
                    impl_->vk.vkCmdPipelineBarrier(
                        cb, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                        0, 0, nullptr, 0, nullptr, 1, &b2);
                },
                prepMs,
                &res.error)) {
            return res;
        }
        impl_->pass2CacheKey.setFrom(slabParams);
        impl_->pass2CropW = geom.cropW;
        impl_->pass2CropH = geom.cropH;
    }

    // Zero atomic stats buffer
    MicroscopeStatsGpu zeroStats{};
    std::memcpy(impl_->microscopeStatsBuf.mapped, &zeroStats, sizeof(zeroStats));
    impl_->flushBuffer(impl_->microscopeStatsBuf);

    // Physical 35mm micron cell coordinates matching emulsion_montecarlo.comp 1:1
    const uint32_t activeCropW = (impl_->pass2CropW > 0u) ? impl_->pass2CropW : geom.cropW;
    const uint32_t activeCropH = (impl_->pass2CropH > 0u) ? impl_->pass2CropH : geom.cropH;
    const uint32_t sensorShort = std::min(fullW, fullH);
    const float refShort = static_cast<float>(std::max(sensorShort, std::min(activeCropW, activeCropH)));
    const float cellSizeUm = 24000.0f / std::max(refShort, 1.0f);
    const float filmWUm = static_cast<float>(activeCropW) * cellSizeUm;
    const float filmHUm = static_cast<float>(activeCropH) * cellSizeUm;
    const float originUmX = std::clamp(
        res.centerU * filmWUm - 0.5f * res.patchWidthUm,
        0.0f, std::max(filmWUm - res.patchWidthUm, 0.0f));
    const float originUmY = std::clamp(
        res.centerV * filmHUm - 0.5f * res.patchHeightUm,
        0.0f, std::max(filmHUm - res.patchHeightUm, 0.0f));

    const int32_t cellX0 = std::max<int32_t>(0, static_cast<int32_t>(std::floor(originUmX / cellSizeUm)));
    const int32_t cellY0 = std::max<int32_t>(0, static_cast<int32_t>(std::floor(originUmY / cellSizeUm)));
    const int32_t cellX1 = std::min<int32_t>(
        static_cast<int32_t>(activeCropW) - 1,
        static_cast<int32_t>(std::floor((originUmX + res.patchWidthUm) / cellSizeUm)));
    const int32_t cellY1 = std::min<int32_t>(
        static_cast<int32_t>(activeCropH) - 1,
        static_cast<int32_t>(std::floor((originUmY + res.patchHeightUm) / cellSizeUm)));
    const uint32_t cellsX = static_cast<uint32_t>(std::max<int32_t>(1, cellX1 - cellX0 + 1));
    const uint32_t cellsY = static_cast<uint32_t>(std::max<int32_t>(1, cellY1 - cellY0 + 1));

    const float baseCrystals = std::clamp(stockData.mcCrystalParams[0], 24.0f, 1536.0f);
    const float gSlider = std::clamp(slabParams.grainStrength, 0.35f, 2.5f);
    const uint32_t totalCrystalsPerLayer = static_cast<uint32_t>(
        std::clamp(static_cast<int>(std::round(baseCrystals / (gSlider * gSlider))), 24, 2048));
    const bool isMono = stockData.stockMeta[1] > 0.5f;
    const uint32_t layerCount = isMono ? 1u : 3u;
    const uint32_t totalPerCell = totalCrystalsPerLayer * layerCount;

    const double patchAreaCells =
        (static_cast<double>(res.patchWidthUm) / cellSizeUm) *
        (static_cast<double>(res.patchHeightUm) / cellSizeUm);
    const double estPhysical = patchAreaCells * static_cast<double>(totalPerCell);
    const uint32_t crystalStride = std::max<uint32_t>(
        1u, static_cast<uint32_t>(std::ceil(estPhysical / 20000.0)));

    MicroscopePushConstants mPc{};
    mPc.workWidth = impl_->workWidth;
    mPc.workHeight = impl_->workHeight;
    mPc.fullWidth = activeCropW;
    mPc.fullHeight = activeCropH;
    mPc.centerU = res.centerU;
    mPc.centerV = res.centerV;
    mPc.patchWidthUm = res.patchWidthUm;
    mPc.patchHeightUm = res.patchHeightUm;
    mPc.cellX0 = cellX0;
    mPc.cellY0 = cellY0;
    mPc.cellsX = cellsX;
    mPc.cellsY = cellsY;
    mPc.userGrainStrength = slabParams.grainStrength;
    mPc.mcSeed = slabParams.mcSeed;
    mPc.crystalStride = crystalStride;
    mPc.maxCrystals = kMaxMicroscopeCrystals;
    mPc.sensorShortEdge = sensorShort;

    const uint32_t gx = divCeil(totalPerCell, 64u);
    const uint32_t gy = cellsX * cellsY;

    if (!impl_->submitTimedCommands(
            GpuPriority::FOREGROUND_DARKROOM,
            [&](VkCommandBuffer cb) {
                impl_->vk.vkCmdBindPipeline(cb, VK_PIPELINE_BIND_POINT_COMPUTE, impl_->microscopePipe);
                impl_->vk.vkCmdBindDescriptorSets(
                    cb, VK_PIPELINE_BIND_POINT_COMPUTE, impl_->microscopePl,
                    0, 1, &impl_->microscopeDs, 0, nullptr);
                impl_->vk.vkCmdPushConstants(
                    cb, impl_->microscopePl, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(mPc), &mPc);
                impl_->vk.vkCmdDispatch(cb, gx, gy, 1u);

                VkMemoryBarrier hostBarrier{};
                hostBarrier.sType = VK_STRUCTURE_TYPE_MEMORY_BARRIER;
                hostBarrier.srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
                hostBarrier.dstAccessMask = VK_ACCESS_HOST_READ_BIT;
                impl_->vk.vkCmdPipelineBarrier(
                    cb, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_HOST_BIT,
                    0, 1, &hostBarrier, 0, nullptr, 0, nullptr);
            },
            res.gpuDurationMs,
            &res.error)) {
        return res;
    }

    impl_->invalidateBuffer(impl_->microscopeStatsBuf);
    impl_->invalidateBuffer(impl_->microscopeCrystalBuf);

    MicroscopeStatsGpu stats{};
    std::memcpy(&stats, impl_->microscopeStatsBuf.mapped, sizeof(stats));

    const uint32_t emitted = std::min(stats.emittedCount, kMaxMicroscopeCrystals);
    res.totalCrystals = emitted;
    res.exposedCount = stats.exposedCount;
    res.physicalTotalCrystals = stats.physicalTotalCount;
    res.crystals.resize(emitted);
    if (emitted > 0u) {
        std::memcpy(res.crystals.data(), impl_->microscopeCrystalBuf.mapped,
                    static_cast<size_t>(emitted) * sizeof(MicroscopeCrystal));
    }

    const double samplesPerLayer = isMono
        ? std::max<double>(stats.densitySampleCount, 1.0)
        : std::max<double>(static_cast<double>(stats.densitySampleCount) / 3.0, 1.0);
    const float nRawC = static_cast<float>((static_cast<double>(stats.fixedDensitySumC) / 1000.0) / samplesPerLayer);
    const float nRawM = static_cast<float>((static_cast<double>(stats.fixedDensitySumM) / 1000.0) / samplesPerLayer);
    const float nRawY = static_cast<float>((static_cast<double>(stats.fixedDensitySumY) / 1000.0) / samplesPerLayer);
    const float exh = stockData.mcStrataRadius[3];
    const float pushP = stockData.labChemistry[0];
    const bool isSlide = stockData.stockMeta[2] > 0.5f;
    constexpr float kLog10ECpu = 0.4342944819f;
    const float satCpu = std::max(exh, 0.5f);
    const float satNormCpu = 1.0f / std::max(1.0f - std::exp(-kLog10ECpu * satCpu), 1e-4f);
    const float fogR = pushPullLayerFogProbCpu(0, stockData.mcStrataWeights[3], pushP, isMono, isSlide);
    const float fogG = pushPullLayerFogProbCpu(1, stockData.mcStrataWeights[3], pushP, isMono, isSlide);
    const float fogB = pushPullLayerFogProbCpu(2, stockData.mcStrataWeights[3], pushP, isMono, isSlide);
    const float fogFloorR = isSlide ? 0.0f : ((1.0f - std::exp(-kLog10ECpu * satCpu * fogR)) * satNormCpu);
    const float fogFloorG = isSlide ? 0.0f : ((1.0f - std::exp(-kLog10ECpu * satCpu * fogG)) * satNormCpu);
    const float fogFloorB = isSlide ? 0.0f : ((1.0f - std::exp(-kLog10ECpu * satCpu * fogB)) * satNormCpu);
    const float pGamR = pushPullLayerGammaStopsCpu(0, pushP, isMono, isSlide);
    const float pGamG = pushPullLayerGammaStopsCpu(1, pushP, isMono, isSlide);
    const float pGamB = pushPullLayerGammaStopsCpu(2, pushP, isMono, isSlide);
    res.meanDensityC = nuttingToOpticalDensityCpu(nRawC, stockData.hdDMin[0], stockData.mcLayerDMax[0], exh, pGamR, fogFloorR);
    res.meanDensityM = nuttingToOpticalDensityCpu(nRawM, stockData.hdDMin[1], stockData.mcLayerDMax[1], exh, pGamG, fogFloorG);
    res.meanDensityY = nuttingToOpticalDensityCpu(nRawY, stockData.hdDMin[2], stockData.mcLayerDMax[2], exh, pGamB, fogFloorB);
    res.ok = true;
    return res;
}


Lut3DData FilmPipeline::bakeViewfinderLut3D(StockId stock, float exposureEv) {
    Lut3DData out{};
    out.size = 33u;

    std::lock_guard<std::mutex> lock(impl_->lutMutex);
    if (!impl_->initialized) {
        return out;
    }

    FilmStockUBO stockData{};
    {
        std::lock_guard<std::mutex> stateLock(impl_->stateMutex);
        stockData = impl_->resolveStockUbo(stock);
    }
    std::memcpy(impl_->lutStockUbo.mapped, &stockData, sizeof(FilmStockUBO));
    impl_->flushBuffer(impl_->lutStockUbo);

    std::atomic<bool> noCancel{false};
    vk::ScopedQueueSlice slice(impl_->scheduler, GpuPriority::FOREGROUND_DARKROOM, noCancel);
    if (!slice.acquired()) {
        return out;
    }

    const auto wallStart = std::chrono::steady_clock::now();

    impl_->vk.vkResetFences(impl_->device, 1, &impl_->lutFence);
    impl_->vk.vkResetCommandBuffer(impl_->lutCmdBuf, 0);

    VkCommandBufferBeginInfo bi{};
    bi.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO;
    bi.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
    impl_->vk.vkBeginCommandBuffer(impl_->lutCmdBuf, &bi);

    if (impl_->timestampsSupported && impl_->lutQueryPool != VK_NULL_HANDLE) {
        impl_->vk.vkCmdResetQueryPool(impl_->lutCmdBuf, impl_->lutQueryPool, 0, 2);
        impl_->vk.vkCmdWriteTimestamp(
            impl_->lutCmdBuf, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, impl_->lutQueryPool, 0);
    }

    impl_->vk.vkCmdBindPipeline(impl_->lutCmdBuf, VK_PIPELINE_BIND_POINT_COMPUTE, impl_->lutPipe);
    impl_->vk.vkCmdBindDescriptorSets(
        impl_->lutCmdBuf, VK_PIPELINE_BIND_POINT_COMPUTE, impl_->lutPl,
        0, 1, &impl_->lutDs, 0, nullptr);

    BakeLutPushConstants pc{};
    pc.lutSize = 33u;
    pc.exposureScale = std::pow(2.0f, exposureEv);
    impl_->vk.vkCmdPushConstants(
        impl_->lutCmdBuf, impl_->lutPl, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(pc), &pc);

    const uint32_t groups = divCeil(33u, 4u);
    impl_->vk.vkCmdDispatch(impl_->lutCmdBuf, groups, groups, groups);

    VkMemoryBarrier hostBarrier{};
    hostBarrier.sType = VK_STRUCTURE_TYPE_MEMORY_BARRIER;
    hostBarrier.srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
    hostBarrier.dstAccessMask = VK_ACCESS_HOST_READ_BIT;
    impl_->vk.vkCmdPipelineBarrier(
        impl_->lutCmdBuf, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_HOST_BIT,
        0, 1, &hostBarrier, 0, nullptr, 0, nullptr);

    if (impl_->timestampsSupported && impl_->lutQueryPool != VK_NULL_HANDLE) {
        impl_->vk.vkCmdWriteTimestamp(
            impl_->lutCmdBuf, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, impl_->lutQueryPool, 1);
    }

    impl_->vk.vkEndCommandBuffer(impl_->lutCmdBuf);

    VkSubmitInfo si{};
    si.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO;
    si.commandBufferCount = 1;
    si.pCommandBuffers = &impl_->lutCmdBuf;
    if (impl_->vk.vkQueueSubmit(impl_->computeQueue, 1, &si, impl_->lutFence) != VK_SUCCESS) {
        return out;
    }
    if (impl_->vk.vkWaitForFences(impl_->device, 1, &impl_->lutFence, VK_TRUE, 5'000'000'000ULL) != VK_SUCCESS) {
        if (impl_->vk.vkQueueWaitIdle) {
            impl_->vk.vkQueueWaitIdle(impl_->computeQueue);
        }
        return out;
    }

    const auto wallEnd = std::chrono::steady_clock::now();
    out.gpuDurationMs = std::chrono::duration<float, std::milli>(wallEnd - wallStart).count();

    if (impl_->timestampsSupported && impl_->lutQueryPool != VK_NULL_HANDLE && impl_->timestampPeriodNs > 0.0f) {
        uint64_t ts[2] = {0, 0};
        if (impl_->vk.vkGetQueryPoolResults(
                impl_->device, impl_->lutQueryPool, 0, 2, sizeof(ts), ts, sizeof(uint64_t),
                VK_QUERY_RESULT_64_BIT | VK_QUERY_RESULT_WAIT_BIT) == VK_SUCCESS && ts[1] >= ts[0]) {
            out.gpuDurationMs = static_cast<float>(ts[1] - ts[0]) * impl_->timestampPeriodNs * 1e-6f;
        }
    }

    impl_->invalidateBuffer(impl_->lutOutBuf);
    constexpr size_t kLutBytes = 33u * 33u * 33u * 4u;
    out.rgba8.resize(kLutBytes);
    std::memcpy(out.rgba8.data(), impl_->lutOutBuf.mapped, kLutBytes);
    return out;
}


} // namespace agx
