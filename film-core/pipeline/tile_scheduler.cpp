#include "tile_scheduler.h"

#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <cstring>
#include <vector>

namespace agx::vk {

namespace {

uint32_t divCeil(uint32_t a, uint32_t b) {
    return (a + b - 1u) / b;
}

uint32_t popcountLayerMask(uint32_t mask, bool isMono) {
    if (isMono) return (mask & 7u) ? 1u : 0u;
    uint32_t c = 0u;
    if (mask & 1u) ++c;
    if (mask & 2u) ++c;
    if (mask & 4u) ++c;
    return c;
}

// Mirrors computeStrataCrystalCounts() in common_ubo.glsl exactly
std::array<uint32_t, 3> computeStrataCountsCpu(const FilmStockUBO& stock, float userGrainStrength) {
    const float baseCrystals = std::clamp(stock.mcCrystalParams[0], 24.0f, 1536.0f);
    const float gSlider = std::clamp(userGrainStrength, 0.35f, 2.5f);
    const int totalCrystals = std::clamp(static_cast<int>(std::round(baseCrystals / (gSlider * gSlider))), 24, 2048);

    float w0 = std::max(stock.mcStrataWeights[0], 0.05f);
    float w1 = std::max(stock.mcStrataWeights[1], 0.05f);
    float w2 = std::max(stock.mcStrataWeights[2], 0.05f);
    const float sum = w0 + w1 + w2;
    w0 /= sum;
    w1 /= sum;

    const int nFast = std::max(4, static_cast<int>(std::round(totalCrystals * w0)));
    const int nMed = std::max(4, static_cast<int>(std::round(totalCrystals * w1)));
    const int nSlow = std::max(4, totalCrystals - nFast - nMed);
    return {
        static_cast<uint32_t>(nFast),
        static_cast<uint32_t>(nMed),
        static_cast<uint32_t>(nSlow)
    };
}

// Closed-loop adaptive throughput estimator targeting 65-85 ms/submit across Adreno & Xclipse GPUs:
//   - Submit #1 calibrates immediately from conservative warmup chunk
//   - GPU > 100 ms -> immediate scale-down (thermal throttle / heavy load protection)
//   - GPU < 55 ms  -> smoothed scale-up capped at 1.35x/step (safe headroom ramp on Adreno 830/Xclipse)
//   - 55..100 ms   -> steady exponential tracking inside sweet spot
void updateAdaptiveThroughput(
    double& estCrystalLayerPixelsPerMs,
    bool& hasMeasuredThroughput,
    double workDone,
    float sliceMcMs) {
    if (sliceMcMs <= 0.5f || workDone <= 0.0) {
        return;
    }
    const double measured = std::clamp(workDone / static_cast<double>(sliceMcMs), 5'000.0, 20'000'000.0);
    if (!hasMeasuredThroughput) {
        estCrystalLayerPixelsPerMs = measured;
        hasMeasuredThroughput = true;
    } else if (sliceMcMs > TileScheduler::kScaleDownThresholdMs) {
        // Immediate downward step when approaching TDR or thermal throttle
        estCrystalLayerPixelsPerMs = std::min(estCrystalLayerPixelsPerMs * 0.65, measured * 0.90);
    } else if (sliceMcMs < TileScheduler::kScaleUpThresholdMs) {
        // Smoothed, cap-bounded scale-up on fast GPUs
        const double cappedMeasured = std::min(measured, estCrystalLayerPixelsPerMs * 1.35);
        estCrystalLayerPixelsPerMs = 0.55 * estCrystalLayerPixelsPerMs + 0.45 * cappedMeasured;
    } else {
        estCrystalLayerPixelsPerMs = 0.80 * estCrystalLayerPixelsPerMs + 0.20 * measured;
    }
    estCrystalLayerPixelsPerMs = std::clamp(estCrystalLayerPixelsPerMs, 5'000.0, 20'000'000.0);
}

// Submits a single Pass 3B MC slice (optionally followed by Pass 4 preview), waits on VkFence,
// and returns exact VkQueryPool GPU timings.
bool submitMcSlice(
    const TileDispatchContext& ctx,
    const MonteCarloPushConstants& mcPc,
    bool runPreviewOutput,
    const OutputPushConstants& outPc,
    GpuPriority priority,
    float& outMcMs,
    float& outPreviewMs,
    std::string* err) {

    outMcMs = 0.0f;
    outPreviewMs = 0.0f;

    ScopedQueueSlice queueSlice(*ctx.scheduler, priority, *ctx.cancelFlag);
    if (!queueSlice.acquired()) {
        return false;
    }

    const auto wallStart = std::chrono::steady_clock::now();

    if (ctx.vk->vkResetFences(ctx.device, 1, &ctx.fence) != VK_SUCCESS ||
        ctx.vk->vkResetCommandBuffer(ctx.cmdBuf, 0) != VK_SUCCESS) {
        if (err) *err = "Failed to reset Vulkan fence/cmdBuf during Pass 3B slice";
        return false;
    }

    VkCommandBufferBeginInfo beginInfo{};
    beginInfo.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO;
    beginInfo.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
    if (ctx.vk->vkBeginCommandBuffer(ctx.cmdBuf, &beginInfo) != VK_SUCCESS) {
        if (err) *err = "vkBeginCommandBuffer failed during Pass 3B slice";
        return false;
    }

    if (ctx.timestampsSupported && ctx.queryPool != VK_NULL_HANDLE) {
        ctx.vk->vkCmdResetQueryPool(ctx.cmdBuf, ctx.queryPool, 0, 4);
        ctx.vk->vkCmdWriteTimestamp(ctx.cmdBuf, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, ctx.queryPool, 0);
    }

    ctx.vk->vkCmdBindPipeline(ctx.cmdBuf, VK_PIPELINE_BIND_POINT_COMPUTE, ctx.mcPipeline);
    ctx.vk->vkCmdBindDescriptorSets(
        ctx.cmdBuf, VK_PIPELINE_BIND_POINT_COMPUTE, ctx.mcPipelineLayout,
        0, 1, &ctx.mcDescSet, 0, nullptr);
    ctx.vk->vkCmdPushConstants(
        ctx.cmdBuf, ctx.mcPipelineLayout, VK_SHADER_STAGE_COMPUTE_BIT,
        0, sizeof(MonteCarloPushConstants), &mcPc);
    ctx.vk->vkCmdDispatch(ctx.cmdBuf, divCeil(mcPc.tileWidth, 16u), divCeil(mcPc.tileHeight, 16u), 1u);

    VkImageMemoryBarrier barriers[2]{};
    barriers[0].sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
    barriers[0].srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
    barriers[0].dstAccessMask = VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT;
    barriers[0].oldLayout = VK_IMAGE_LAYOUT_GENERAL;
    barriers[0].newLayout = VK_IMAGE_LAYOUT_GENERAL;
    barriers[0].srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    barriers[0].dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    barriers[0].image = ctx.pass3AccumImage;
    barriers[0].subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};

    const bool wroteRawOut = (mcPc.accumFlags & 2u) != 0u;
    uint32_t barrierCount = 1u;
    if (wroteRawOut && ctx.pass3RawImage != VK_NULL_HANDLE) {
        barriers[1] = barriers[0];
        barriers[1].dstAccessMask = VK_ACCESS_SHADER_READ_BIT;
        barriers[1].image = ctx.pass3RawImage;
        barrierCount = 2u;
    }

    ctx.vk->vkCmdPipelineBarrier(
        ctx.cmdBuf,
        VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
        VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
        0, 0, nullptr, 0, nullptr, barrierCount, barriers);

    if (ctx.timestampsSupported && ctx.queryPool != VK_NULL_HANDLE) {
        ctx.vk->vkCmdWriteTimestamp(ctx.cmdBuf, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, ctx.queryPool, 1);
    }

    if (runPreviewOutput && ctx.outputPipeline != VK_NULL_HANDLE) {
        ctx.vk->vkCmdBindPipeline(ctx.cmdBuf, VK_PIPELINE_BIND_POINT_COMPUTE, ctx.outputPipeline);
        ctx.vk->vkCmdBindDescriptorSets(
            ctx.cmdBuf, VK_PIPELINE_BIND_POINT_COMPUTE, ctx.outputPipelineLayout,
            0, 1, &ctx.outputDescSet, 0, nullptr);
        ctx.vk->vkCmdPushConstants(
            ctx.cmdBuf, ctx.outputPipelineLayout, VK_SHADER_STAGE_COMPUTE_BIT,
            0, sizeof(OutputPushConstants), &outPc);
        const uint32_t dispW = (outPc.dstWidth > 0u && outPc.dstWidth < outPc.workWidth)
            ? outPc.dstWidth : outPc.tileWidth;
        const uint32_t dispH = (outPc.dstHeight > 0u && outPc.dstHeight < outPc.workHeight)
            ? outPc.dstHeight : outPc.tileHeight;
        ctx.vk->vkCmdDispatch(ctx.cmdBuf, divCeil(dispW, 16u), divCeil(dispH, 16u), 1u);

        VkMemoryBarrier hostBarrier{};
        hostBarrier.sType = VK_STRUCTURE_TYPE_MEMORY_BARRIER;
        hostBarrier.srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
        hostBarrier.dstAccessMask = VK_ACCESS_HOST_READ_BIT;
        ctx.vk->vkCmdPipelineBarrier(
            ctx.cmdBuf,
            VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
            VK_PIPELINE_STAGE_HOST_BIT,
            0, 1, &hostBarrier, 0, nullptr, 0, nullptr);

        if (ctx.timestampsSupported && ctx.queryPool != VK_NULL_HANDLE) {
            ctx.vk->vkCmdWriteTimestamp(ctx.cmdBuf, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, ctx.queryPool, 2);
        }
    }

    if (ctx.vk->vkEndCommandBuffer(ctx.cmdBuf) != VK_SUCCESS) {
        if (err) *err = "vkEndCommandBuffer failed during Pass 3B slice";
        return false;
    }

    VkSubmitInfo submitInfo{};
    submitInfo.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO;
    submitInfo.commandBufferCount = 1;
    submitInfo.pCommandBuffers = &ctx.cmdBuf;

    if (ctx.vk->vkQueueSubmit(ctx.computeQueue, 1, &submitInfo, ctx.fence) != VK_SUCCESS) {
        if (err) *err = "vkQueueSubmit failed during Pass 3B slice";
        return false;
    }

    constexpr uint64_t kTimeoutNs = 5'000'000'000ULL;
    if (ctx.vk->vkWaitForFences(ctx.device, 1, &ctx.fence, VK_TRUE, kTimeoutNs) != VK_SUCCESS) {
        if (ctx.vk->vkQueueWaitIdle) {
            ctx.vk->vkQueueWaitIdle(ctx.computeQueue);
        }
        if (err) *err = "vkWaitForFences timed out on Pass 3B slice";
        return false;
    }

    const auto wallEnd = std::chrono::steady_clock::now();
    const float wallMs = std::chrono::duration<float, std::milli>(wallEnd - wallStart).count();

    bool gotGpuTime = false;
    if (ctx.timestampsSupported && ctx.queryPool != VK_NULL_HANDLE && ctx.timestampPeriodNs > 0.0f) {
        uint64_t ts[3] = {0, 0, 0};
        const uint32_t qCount = (runPreviewOutput && ctx.outputPipeline != VK_NULL_HANDLE) ? 3u : 2u;
        if (ctx.vk->vkGetQueryPoolResults(
                ctx.device, ctx.queryPool, 0, qCount,
                sizeof(uint64_t) * qCount, ts, sizeof(uint64_t),
                VK_QUERY_RESULT_64_BIT | VK_QUERY_RESULT_WAIT_BIT) == VK_SUCCESS && ts[1] >= ts[0]) {
            outMcMs = static_cast<float>(ts[1] - ts[0]) * ctx.timestampPeriodNs * 1e-6f;
            if (qCount == 3u && ts[2] >= ts[1]) {
                outPreviewMs = static_cast<float>(ts[2] - ts[1]) * ctx.timestampPeriodNs * 1e-6f;
            }
            gotGpuTime = true;
        }
    }
    if (!gotGpuTime) {
        outMcMs = wallMs;
    }

    if (runPreviewOutput && !ctx.rgbaOutHostCoherent && ctx.rgbaOutMemory != VK_NULL_HANDLE) {
        VkMappedMemoryRange range{};
        range.sType = VK_STRUCTURE_TYPE_MAPPED_MEMORY_RANGE;
        range.memory = ctx.rgbaOutMemory;
        range.offset = 0;
        range.size = VK_WHOLE_SIZE;
        ctx.vk->vkInvalidateMappedMemoryRanges(ctx.device, 1, &range);
    }

    return true;
}

struct BathStageSpec {
    uint32_t layerMask = 7u;
    uint32_t stratumIndex = 0u; // 0=Fast, 1=Medium, 2=Slow
    uint32_t crystalStart = 0u;
    uint32_t crystalEnd = 0u;
    const char* label = "";
};

// Builds an exact disjoint partition of all (layer, stratum, crystalIdx) work ordered by
// real coupled emulsion bath kinetics:
//   Early Bath: Top Blue/Y -> Mid Green/M -> Deep Red/C Fast strata
//   Mid Bath:   Full Tri-Pack Medium strata across all 3 layers simultaneously
//   Late Bath:  Top Blue/Y -> Mid Green/M -> Deep Red/C fine Slow strata
std::vector<BathStageSpec> buildCoupledBathSchedule(
    const std::array<uint32_t, 3>& strataCounts,
    bool isMono) {

    std::vector<BathStageSpec> stages;
    auto pushSplit = [&](uint32_t layerMask, uint32_t stratum, uint32_t total, uint32_t parts, const char* label) {
        if (total == 0u || parts == 0u) return;
        for (uint32_t i = 0; i < parts; ++i) {
            const uint32_t c0 = (total * i) / parts;
            const uint32_t c1 = (total * (i + 1u)) / parts;
            if (c1 > c0) {
                stages.push_back({layerMask, stratum, c0, c1, label});
            }
        }
    };

    const uint32_t nFast = strataCounts[0];
    const uint32_t nMed = strataCounts[1];
    const uint32_t nSlow = strataCounts[2];

    if (isMono) {
        // 18 coupled silver-halide kinetics passes: Fast -> Medium -> Slow
        pushSplit(1u, 0u, nFast, 4u, "Surface Wetting · Fast Silver");
        pushSplit(1u, 1u, nMed, 8u, "Silver Reduction · Medium Strata");
        pushSplit(1u, 2u, nSlow, 6u, "Deep Fine Grains · Slow Strata");
    } else {
        // 20 coupled depth + kinetics full-frame bath passes
        // Early Bath (5 passes): Surface penetration Blue/Y -> Green/M -> Red/C Fast strata
        pushSplit(4u, 0u, nFast, 2u, "Surface Wetting · Blue/Y Fast");
        pushSplit(2u, 0u, nFast, 2u, "Mid Penetration · Green/M Fast");
        pushSplit(1u, 0u, nFast, 1u, "Deep Base · Red/C Fast");

        // Mid Bath (9 passes): Full tri-pack developing simultaneously across Medium strata
        pushSplit(7u, 1u, nMed, 9u, "Full Tri-Pack · Medium Strata");

        // Late Bath (6 passes): Fine Slow strata settling top-to-bottom
        pushSplit(4u, 2u, nSlow, 2u, "Fine Slow Strata · Blue/Y");
        pushSplit(2u, 2u, nSlow, 2u, "Fine Slow Strata · Green/M");
        pushSplit(1u, 2u, nSlow, 2u, "Deep Base · Red/C Slow");
    }
    return stages;
}

} // namespace

TileRunResult TileScheduler::executeProgressiveBath(
    const TileDispatchContext& ctx,
    const FilmStockUBO& stock,
    uint32_t workWidth,
    uint32_t workHeight,
    uint32_t fullWidth,
    uint32_t fullHeight,
    uint32_t roiOriginX,
    uint32_t roiOriginY,
    bool isRoiMode,
    const DarkroomParams& params,
    GpuPriority priority,
    const std::function<void(const DevelopmentPassEvent&, const uint8_t*)>& onPass) {

    TileRunResult result{};
    if (!ctx.vk || ctx.device == VK_NULL_HANDLE || ctx.computeQueue == VK_NULL_HANDLE ||
        ctx.mcPipeline == VK_NULL_HANDLE || !ctx.scheduler || !ctx.cancelFlag) {
        result.error = "Invalid TileDispatchContext";
        return result;
    }

    const bool isMono = stock.stockMeta[1] > 0.5f;
    const auto strataCounts = computeStrataCountsCpu(stock, params.grainStrength);
    const uint64_t totalCrystalsPerLayerCell =
        static_cast<uint64_t>(strataCounts[0]) + strataCounts[1] + strataCounts[2];
    const uint64_t activeLayers = isMono ? 1ULL : 3ULL;
    const uint32_t sensorW = (ctx.sensorFullWidth > 0u) ? ctx.sensorFullWidth : fullWidth;
    const uint32_t sensorH = (ctx.sensorFullHeight > 0u) ? ctx.sensorFullHeight : fullHeight;
    const uint32_t sensorShortEdge = std::min(sensorW, sensorH);

    const uint64_t uniqueCellsFullFrame = static_cast<uint64_t>(sensorW) * sensorH;
    const uint64_t totalUniqueCrystals = uniqueCellsFullFrame * totalCrystalsPerLayerCell * activeLayers;
    const uint64_t evaluatedCrystals =
        static_cast<uint64_t>(workWidth) * workHeight * totalCrystalsPerLayerCell * activeLayers;
    result.totalUniqueCrystals = totalUniqueCrystals;
    result.evaluatedCrystals = evaluatedCrystals;

    const auto stages = buildCoupledBathSchedule(strataCounts, isMono);
    const uint32_t totalStages = static_cast<uint32_t>(stages.size());
    const uint64_t totalWorkUnits = totalCrystalsPerLayerCell * activeLayers;

    // Adaptive 65-85 ms/submit GPU Chunking state:
    // Submit #1 starts with a conservative warmup chunk (~45 ms target at 160M crystal-layer-px/s)
    // and immediately calibrates from real VkQueryPool timestamps across Adreno 740/750/830 & Xclipse!
    double estCrystalLayerPixelsPerMs = 160'000.0;
    bool hasMeasuredThroughput = false;
    const double framePixels = static_cast<double>(workWidth) * workHeight;
    const uint32_t p010StrideY = (workWidth + 1u) & ~1u;
    const uint32_t previewW = (ctx.previewWidth > 0u) ? ctx.previewWidth : workWidth;
    const uint32_t previewH = (ctx.previewHeight > 0u) ? ctx.previewHeight : workHeight;
    const bool emitFramePreview =
        static_cast<bool>(onPass) &&
        ctx.outputPipeline != VK_NULL_HANDLE &&
        ctx.rgbaOutMapped != nullptr;

    uint64_t completedWorkUnits = 0ULL;
    uint32_t totalSubmits = 0u;
    bool isVeryFirstSubmit = true;

    for (uint32_t stageIdx = 0; stageIdx < totalStages; ++stageIdx) {
        const BathStageSpec& st = stages[stageIdx];
        const uint32_t layersInStage = popcountLayerMask(st.layerMask, isMono);
        if (layersInStage == 0u || st.crystalEnd <= st.crystalStart) {
            continue;
        }

        float stageMcMs = 0.0f;
        uint32_t cursor = st.crystalStart;

        while (cursor < st.crystalEnd) {
            if (ctx.cancelFlag->load(std::memory_order_acquire) ||
                !ctx.scheduler->yieldIfNeeded(priority, *ctx.cancelFlag)) {
                result.cancelled = true;
                result.ok = false;
                result.tilesCompleted = totalSubmits;
                result.gpuSubmitCount = totalSubmits;
                result.avgSubmitMs = totalSubmits > 0u ? (result.totalMcGpuMs / static_cast<float>(totalSubmits)) : 0.0f;
                return result;
            }

            // Conservative warmup target (~45 ms) on submit #1, then 65-85 ms sweet spot (75 ms midpoint)
            const double activeTargetMs = hasMeasuredThroughput
                ? static_cast<double>(kTargetSubmitMs)
                : static_cast<double>(kWarmupTargetMs);
            const double targetCrystalLayerPixels = estCrystalLayerPixelsPerMs * activeTargetMs;
            const double crystalsPerSubmitF =
                targetCrystalLayerPixels / std::max(framePixels * static_cast<double>(layersInStage), 1.0);
            uint32_t batchCrystals = static_cast<uint32_t>(std::round(crystalsPerSubmitF));
            batchCrystals = std::clamp(batchCrystals, 1u, 128u);

            // Chunk horizontally into row bands whenever even 1 crystal across the full frame
            // would exceed our 85 ms ceiling (or 55 ms on warmup submit #1), keeping every submit
            // cleanly in 65-85 ms with zero TDR while updating the UI per full-frame bath stage!
            const double estSliceMs =
                (framePixels * static_cast<double>(layersInStage) * static_cast<double>(batchCrystals)) /
                std::max(estCrystalLayerPixelsPerMs, 1000.0);
            const double bandTriggerMs = hasMeasuredThroughput ? 90.0 : 55.0;
            const uint32_t rowBands = (estSliceMs > bandTriggerMs)
                ? std::clamp(static_cast<uint32_t>(std::ceil(estSliceMs / activeTargetMs)), 2u, 32u)
                : 1u;

            const uint32_t cNext = std::min(st.crystalEnd, cursor + batchCrystals);
            const bool isStageLastSlice = (cNext >= st.crystalEnd);
            const bool isFinalStageLastSlice = isStageLastSlice && (stageIdx + 1u == totalStages);

            for (uint32_t band = 0; band < rowBands; ++band) {
                if (ctx.cancelFlag->load(std::memory_order_acquire) ||
                    !ctx.scheduler->yieldIfNeeded(priority, *ctx.cancelFlag)) {
                    result.cancelled = true;
                    result.ok = false;
                    result.tilesCompleted = totalSubmits;
                    result.gpuSubmitCount = totalSubmits;
                    result.avgSubmitMs = totalSubmits > 0u ? (result.totalMcGpuMs / static_cast<float>(totalSubmits)) : 0.0f;
                    return result;
                }

                const uint32_t y0 = (workHeight * band) / rowBands;
                const uint32_t y1 = (workHeight * (band + 1u)) / rowBands;
                const uint32_t bandH = y1 - y0;
                if (bandH == 0u) continue;

                const bool needWriteRawOut = isStageLastSlice && (emitFramePreview || isFinalStageLastSlice);
                const bool runPreviewNow =
                    emitFramePreview && isStageLastSlice && (band + 1u == rowBands);

                MonteCarloPushConstants mcPc{};
                mcPc.tileOriginX = 0u;
                mcPc.tileOriginY = y0;
                mcPc.tileWidth = workWidth;
                mcPc.tileHeight = bandH;
                mcPc.workWidth = workWidth;
                mcPc.workHeight = workHeight;
                mcPc.roiOriginX = roiOriginX;
                mcPc.roiOriginY = roiOriginY;
                mcPc.fullWidth = fullWidth;
                mcPc.fullHeight = fullHeight;
                mcPc.userGrainStrength = params.grainStrength;
                mcPc.mcSeed = params.mcSeed;
                mcPc.layerMask = st.layerMask;
                mcPc.stratumMask = 1u << st.stratumIndex;
                mcPc.crystalStart = cursor;
                mcPc.crystalEnd = cNext;
                mcPc.accumFlags =
                    (isVeryFirstSubmit ? 1u : 0u) |
                    (needWriteRawOut ? 2u : 0u) |
                    (isRoiMode ? 4u : 0u);
                mcPc.sensorShortEdge = sensorShortEdge;

                OutputPushConstants outPc{};
                outPc.workWidth = workWidth;
                outPc.workHeight = workHeight;
                outPc.tileOriginX = 0u;
                outPc.tileOriginY = 0u;
                outPc.tileWidth = workWidth;
                outPc.tileHeight = workHeight;
                outPc.outputTarget = static_cast<uint32_t>(OutputTarget::DISPLAY_RGBA8);
                outPc.xrayStage = static_cast<uint32_t>(params.xrayStage);
                outPc.wbMode = static_cast<uint32_t>(params.wbMode);
                outPc.p010StrideY = p010StrideY;
                outPc.enlargerC = params.enlargerC;
                outPc.enlargerM = params.enlargerM;
                outPc.enlargerY = params.enlargerY;
                outPc.applyInlineDir = 1u;
                outPc.dstWidth = previewW;
                outPc.dstHeight = previewH;

                float sliceMcMs = 0.0f;
                float sliceOutMs = 0.0f;
                if (!submitMcSlice(ctx, mcPc, runPreviewNow, outPc, priority, sliceMcMs, sliceOutMs, &result.error)) {
                    result.cancelled = ctx.cancelFlag->load(std::memory_order_acquire) ||
                                       ctx.scheduler->shouldYieldBackground(priority);
                    result.ok = false;
                    result.tilesCompleted = totalSubmits;
                    result.gpuSubmitCount = totalSubmits;
                    result.avgSubmitMs = totalSubmits > 0u ? (result.totalMcGpuMs / static_cast<float>(totalSubmits)) : 0.0f;
                    return result;
                }

                // Closed-loop VkQueryPool timestamp feedback (65-85 ms target window)
                const double workDone =
                    static_cast<double>(workWidth) * bandH *
                    static_cast<double>(cNext - cursor) *
                    static_cast<double>(layersInStage);
                updateAdaptiveThroughput(estCrystalLayerPixelsPerMs, hasMeasuredThroughput, workDone, sliceMcMs);

                stageMcMs += sliceMcMs;
                result.totalMcGpuMs += sliceMcMs;
                result.totalOutputGpuMs += sliceOutMs;
                ++totalSubmits;
            }

            isVeryFirstSubmit = false;
            completedWorkUnits += static_cast<uint64_t>(cNext - cursor) * layersInStage;
            cursor = cNext;
        }

        if (onPass) {
            const float progress01 = static_cast<float>(
                std::min(1.0, static_cast<double>(completedWorkUnits) / std::max<double>(totalWorkUnits, 1.0)));
            const uint64_t cumCrystals = static_cast<uint64_t>(
                std::round(static_cast<double>(evaluatedCrystals) * progress01));

            DevelopmentPassEvent ev{};
            ev.passIndex = stageIdx + 1u;
            ev.totalPasses = totalStages + 1u; // +1 for final Pass 3C Spatial DIR step
            ev.progress01 = progress01 * 0.96f;
            ev.stageLabel = st.label;
            ev.activeStratum = st.stratumIndex;
            ev.activeLayerMask = st.layerMask;
            ev.gpuMs = stageMcMs;
            ev.cumulativeCrystals = cumCrystals;
            ev.width = previewW;
            ev.height = previewH;
            onPass(ev, emitFramePreview ? ctx.rgbaOutMapped : nullptr);
        }
    }

    result.ok = true;
    result.tilesCompleted = totalSubmits;
    result.gpuSubmitCount = totalSubmits;
    result.avgSubmitMs = totalSubmits > 0u ? (result.totalMcGpuMs / static_cast<float>(totalSubmits)) : 0.0f;
    result.totalDevelopmentPasses = totalStages + 1u; // +1 for final Pass 3C Spatial DIR step
    result.progressiveOutputRendered = false; // Always run full-frame Pass 3C Spatial DIR + final Pass 4
    return result;
}

TileRunResult TileScheduler::executeAdaptiveTiles(
    const TileDispatchContext& ctx,
    const FilmStockUBO& stock,
    uint32_t workWidth,
    uint32_t workHeight,
    uint32_t fullWidth,
    uint32_t fullHeight,
    uint32_t roiOriginX,
    uint32_t roiOriginY,
    bool isRoiMode,
    const DarkroomParams& params,
    GpuPriority priority,
    const std::function<void(const TileProgressEvent&, const uint8_t*)>& onTile,
    const std::function<void(const DevelopmentPassEvent&, const uint8_t*)>& onProgressOnly) {

    TileRunResult result{};
    if (!ctx.vk || ctx.device == VK_NULL_HANDLE || ctx.computeQueue == VK_NULL_HANDLE ||
        ctx.mcPipeline == VK_NULL_HANDLE || !ctx.scheduler || !ctx.cancelFlag) {
        result.error = "Invalid TileDispatchContext";
        return result;
    }

    const bool isMono = stock.stockMeta[1] > 0.5f;
    const auto strataCounts = computeStrataCountsCpu(stock, params.grainStrength);
    const uint32_t maxStratumCount = std::max({strataCounts[0], strataCounts[1], strataCounts[2]});
    const uint64_t totalCrystalsPerLayerCell =
        static_cast<uint64_t>(strataCounts[0]) + strataCounts[1] + strataCounts[2];
    const uint64_t activeLayers = isMono ? 1ULL : 3ULL;
    const uint32_t sensorW = (ctx.sensorFullWidth > 0u) ? ctx.sensorFullWidth : fullWidth;
    const uint32_t sensorH = (ctx.sensorFullHeight > 0u) ? ctx.sensorFullHeight : fullHeight;
    const uint32_t sensorShortEdge = std::min(sensorW, sensorH);

    const uint64_t totalUniqueCrystals =
        static_cast<uint64_t>(sensorW) * sensorH * totalCrystalsPerLayerCell * activeLayers;
    const uint64_t evaluatedCrystals =
        static_cast<uint64_t>(workWidth) * workHeight * totalCrystalsPerLayerCell * activeLayers;
    result.totalUniqueCrystals = totalUniqueCrystals;
    result.evaluatedCrystals = evaluatedCrystals;

    const uint32_t tilesX = divCeil(workWidth, kTileSize);
    const uint32_t tilesY = divCeil(workHeight, kTileSize);
    const uint32_t totalTiles = tilesX * tilesY;
    const uint32_t p010StrideY = (workWidth + 1u) & ~1u;

    const bool runTilePreview =
        static_cast<bool>(onTile) &&
        ctx.outputPipeline != VK_NULL_HANDLE &&
        ctx.rgbaOutMapped != nullptr;

    std::vector<uint8_t> tileRgbaScratch;
    if (runTilePreview) {
        tileRgbaScratch.resize(static_cast<size_t>(kTileSize) * kTileSize * 4u);
    }

    // Adaptive 65-85 ms/submit chunking per 128x128 tile across Adreno & Exynos Xclipse GPUs
    double estCrystalLayerPixelsPerMs = 160'000.0;
    bool hasMeasuredThroughput = false;
    uint32_t completedTiles = 0u;
    uint32_t totalSubmits = 0u;

    for (uint32_t ty = 0; ty < tilesY; ++ty) {
        for (uint32_t tx = 0; tx < tilesX; ++tx) {
            if (ctx.cancelFlag->load(std::memory_order_acquire) ||
                !ctx.scheduler->yieldIfNeeded(priority, *ctx.cancelFlag)) {
                result.cancelled = true;
                result.ok = false;
                result.tilesCompleted = completedTiles;
                result.gpuSubmitCount = totalSubmits;
                result.avgSubmitMs = totalSubmits > 0u ? (result.totalMcGpuMs / static_cast<float>(totalSubmits)) : 0.0f;
                return result;
            }

            const uint32_t tileX = tx * kTileSize;
            const uint32_t tileY = ty * kTileSize;
            const uint32_t tileW = std::min(kTileSize, workWidth - tileX);
            const uint32_t tileH = std::min(kTileSize, workHeight - tileY);
            const double tileWorkTotal =
                static_cast<double>(tileW) * tileH *
                static_cast<double>(totalCrystalsPerLayerCell) *
                static_cast<double>(activeLayers);

            const double activeTargetMs = hasMeasuredThroughput
                ? static_cast<double>(kTargetSubmitMs)
                : static_cast<double>(kWarmupTargetMs);
            const double estFullTileMs = tileWorkTotal / std::max(estCrystalLayerPixelsPerMs, 1000.0);
            const double sliceTriggerMs = hasMeasuredThroughput ? 90.0 : 55.0;
            const uint32_t sliceCount = (estFullTileMs > sliceTriggerMs)
                ? std::clamp(static_cast<uint32_t>(std::ceil(estFullTileMs / activeTargetMs)), 2u, 16u)
                : 1u;

            float tileMcMs = 0.0f;
            float tileOutMs = 0.0f;

            for (uint32_t sl = 0; sl < sliceCount; ++sl) {
                if (ctx.cancelFlag->load(std::memory_order_acquire) ||
                    !ctx.scheduler->yieldIfNeeded(priority, *ctx.cancelFlag)) {
                    result.cancelled = true;
                    result.ok = false;
                    result.tilesCompleted = completedTiles;
                    result.gpuSubmitCount = totalSubmits;
                    result.avgSubmitMs = totalSubmits > 0u ? (result.totalMcGpuMs / static_cast<float>(totalSubmits)) : 0.0f;
                    return result;
                }

                const uint32_t c0 = (maxStratumCount * sl) / sliceCount;
                const uint32_t c1 = (sl + 1u == sliceCount)
                    ? 0x7FFFFFFFu
                    : ((maxStratumCount * (sl + 1u)) / sliceCount);
                const bool isFirst = (sl == 0u);
                const bool isLast = (sl + 1u == sliceCount);

                MonteCarloPushConstants mcPc{};
                mcPc.tileOriginX = tileX;
                mcPc.tileOriginY = tileY;
                mcPc.tileWidth = tileW;
                mcPc.tileHeight = tileH;
                mcPc.workWidth = workWidth;
                mcPc.workHeight = workHeight;
                mcPc.roiOriginX = roiOriginX;
                mcPc.roiOriginY = roiOriginY;
                mcPc.fullWidth = fullWidth;
                mcPc.fullHeight = fullHeight;
                mcPc.userGrainStrength = params.grainStrength;
                mcPc.mcSeed = params.mcSeed;
                mcPc.layerMask = isMono ? 1u : 7u;
                mcPc.stratumMask = 7u;
                mcPc.crystalStart = c0;
                mcPc.crystalEnd = c1;
                mcPc.accumFlags =
                    (isFirst ? 1u : 0u) |
                    (isLast ? 2u : 0u) |
                    (isRoiMode ? 4u : 0u);
                mcPc.sensorShortEdge = sensorShortEdge;

                OutputPushConstants outPc{};
                outPc.workWidth = workWidth;
                outPc.workHeight = workHeight;
                outPc.tileOriginX = tileX;
                outPc.tileOriginY = tileY;
                outPc.tileWidth = tileW;
                outPc.tileHeight = tileH;
                outPc.outputTarget = static_cast<uint32_t>(OutputTarget::DISPLAY_RGBA8);
                outPc.xrayStage = static_cast<uint32_t>(params.xrayStage);
                outPc.wbMode = static_cast<uint32_t>(params.wbMode);
                outPc.p010StrideY = p010StrideY;
                outPc.enlargerC = params.enlargerC;
                outPc.enlargerM = params.enlargerM;
                outPc.enlargerY = params.enlargerY;
                outPc.applyInlineDir = 1u;
                outPc.dstWidth = workWidth;
                outPc.dstHeight = workHeight;

                float sliceMcMs = 0.0f;
                float sliceOutMs = 0.0f;
                if (!submitMcSlice(ctx, mcPc, isLast && runTilePreview, outPc, priority,
                                   sliceMcMs, sliceOutMs, &result.error)) {
                    result.cancelled = ctx.cancelFlag->load(std::memory_order_acquire) ||
                                       ctx.scheduler->shouldYieldBackground(priority);
                    result.ok = false;
                    result.tilesCompleted = completedTiles;
                    result.gpuSubmitCount = totalSubmits;
                    result.avgSubmitMs = totalSubmits > 0u ? (result.totalMcGpuMs / static_cast<float>(totalSubmits)) : 0.0f;
                    return result;
                }

                // Estimate slice work accurately for closed-loop adaptive throughput control
                uint64_t sliceCrystals = 0ULL;
                for (int s = 0; s < 3; ++s) {
                    const uint32_t endS = std::min(strataCounts[s], c1);
                    if (endS > c0) sliceCrystals += (endS - c0);
                }
                const double sliceWork =
                    static_cast<double>(tileW) * tileH *
                    static_cast<double>(sliceCrystals) *
                    static_cast<double>(activeLayers);
                updateAdaptiveThroughput(estCrystalLayerPixelsPerMs, hasMeasuredThroughput, sliceWork, sliceMcMs);

                tileMcMs += sliceMcMs;
                tileOutMs += sliceOutMs;
                ++totalSubmits;
            }

            if (runTilePreview) {
                const size_t rowBytes = static_cast<size_t>(tileW) * 4u;
                for (uint32_t row = 0; row < tileH; ++row) {
                    const size_t srcOffset =
                        (static_cast<size_t>(tileY + row) * workWidth + tileX) * 4u;
                    const size_t dstOffset = static_cast<size_t>(row) * rowBytes;
                    std::memcpy(tileRgbaScratch.data() + dstOffset,
                                ctx.rgbaOutMapped + srcOffset,
                                rowBytes);
                }
            }

            ++completedTiles;
            result.totalMcGpuMs += tileMcMs;
            result.totalOutputGpuMs += tileOutMs;

            if (onTile) {
                TileProgressEvent ev{};
                ev.tileX = tileX;
                ev.tileY = tileY;
                ev.tileW = tileW;
                ev.tileH = tileH;
                ev.completedTiles = completedTiles;
                ev.totalTiles = totalTiles;
                ev.gpuDurationMs = tileMcMs;
                onTile(ev, runTilePreview ? tileRgbaScratch.data() : nullptr);
            }

            // For hidden full-res export progress bar updates (every ~5% without tile-grid canvas spam)
            if (onProgressOnly &&
                (completedTiles == 1u || completedTiles == totalTiles || (completedTiles % 32u) == 0u)) {
                const float frac = static_cast<float>(completedTiles) / static_cast<float>(totalTiles);
                DevelopmentPassEvent ev{};
                ev.passIndex = completedTiles;
                ev.totalPasses = totalTiles + 1u; // +1 for final Pass 3C Spatial DIR step
                ev.progress01 = frac * 0.96f;
                ev.stageLabel = "Full-Res 1:1 Direct Monte Carlo";
                ev.activeStratum = 2u;
                ev.activeLayerMask = isMono ? 1u : 7u;
                ev.gpuMs = tileMcMs;
                ev.cumulativeCrystals = static_cast<uint64_t>(std::round(static_cast<double>(evaluatedCrystals) * frac));
                ev.width = workWidth;
                ev.height = workHeight;
                onProgressOnly(ev, nullptr);
            }
        }
    }

    result.ok = true;
    result.tilesCompleted = completedTiles;
    result.gpuSubmitCount = totalSubmits;
    result.avgSubmitMs = totalSubmits > 0u ? (result.totalMcGpuMs / static_cast<float>(totalSubmits)) : 0.0f;
    result.totalDevelopmentPasses = totalTiles + 1u;
    result.progressiveOutputRendered = false;
    return result;
}

} // namespace agx::vk
