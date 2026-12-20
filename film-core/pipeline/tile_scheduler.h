#pragma once

#include "gpu_scheduler.h"
#include "vk_loader.h"

#include <agx/film_pipeline.h>

#include <atomic>
#include <cstdint>
#include <functional>
#include <string>

namespace agx::vk {

// Must match layout(push_constant) in emulsion_montecarlo.comp (72 bytes)
struct MonteCarloPushConstants {
    uint32_t tileOriginX = 0;
    uint32_t tileOriginY = 0;
    uint32_t tileWidth = 0;
    uint32_t tileHeight = 0;
    uint32_t workWidth = 0;
    uint32_t workHeight = 0;
    uint32_t roiOriginX = 0;
    uint32_t roiOriginY = 0;
    uint32_t fullWidth = 0;
    uint32_t fullHeight = 0;
    float userGrainStrength = 1.0f;
    uint32_t mcSeed = 1337u;
    uint32_t layerMask = 7u;      // bit0=Red/C, bit1=Green/M, bit2=Blue/Y
    uint32_t stratumMask = 7u;    // bit0=Fast, bit1=Medium, bit2=Slow
    uint32_t crystalStart = 0u;
    uint32_t crystalEnd = 0xFFFFFFFFu;
    uint32_t accumFlags = 3u;     // bit0=resetAccum, bit1=writeRawDensityOut, bit2=isRoiMode
    uint32_t sensorShortEdge = 0; // uncropped active DNG short edge (anchors 24,000 um physical 35mm pitch)
};
static_assert(sizeof(MonteCarloPushConstants) == 72, "MonteCarloPushConstants size mismatch");

// Must match layout(push_constant) in output_transform.comp (64 bytes)
struct OutputPushConstants {
    uint32_t workWidth = 0;
    uint32_t workHeight = 0;
    uint32_t tileOriginX = 0;
    uint32_t tileOriginY = 0;
    uint32_t tileWidth = 0;
    uint32_t tileHeight = 0;
    uint32_t outputTarget = 0;
    uint32_t xrayStage = 0;
    uint32_t wbMode = 0;
    uint32_t p010StrideY = 0;
    float enlargerC = 0.0f;
    float enlargerM = 0.0f;
    float enlargerY = 0.0f;
    uint32_t applyInlineDir = 0;
    uint32_t dstWidth = 0;
    uint32_t dstHeight = 0;
};
static_assert(sizeof(OutputPushConstants) == 64, "OutputPushConstants size mismatch");

struct TileDispatchContext {
    const VkDispatch* vk = nullptr;
    VkDevice device = VK_NULL_HANDLE;
    VkQueue computeQueue = VK_NULL_HANDLE;
    VkCommandBuffer cmdBuf = VK_NULL_HANDLE;
    VkFence fence = VK_NULL_HANDLE;
    VkQueryPool queryPool = VK_NULL_HANDLE;
    float timestampPeriodNs = 0.0f;
    bool timestampsSupported = false;

    VkPipeline mcPipeline = VK_NULL_HANDLE;
    VkPipelineLayout mcPipelineLayout = VK_NULL_HANDLE;
    VkDescriptorSet mcDescSet = VK_NULL_HANDLE;

    VkPipeline outputPipeline = VK_NULL_HANDLE;
    VkPipelineLayout outputPipelineLayout = VK_NULL_HANDLE;
    VkDescriptorSet outputDescSet = VK_NULL_HANDLE;

    VkImage pass3AccumImage = VK_NULL_HANDLE;
    VkImage pass3RawImage = VK_NULL_HANDLE;
    VkDeviceMemory rgbaOutMemory = VK_NULL_HANDLE;
    const uint8_t* rgbaOutMapped = nullptr;
    bool rgbaOutHostCoherent = true;
    uint32_t previewWidth = 0;
    uint32_t previewHeight = 0;
    uint32_t sensorFullWidth = 0;  // Uncropped active DNG width (for 16B full-frame lattice & physical pitch)
    uint32_t sensorFullHeight = 0; // Uncropped active DNG height

    GpuScheduler* scheduler = nullptr;
    const std::atomic<bool>* cancelFlag = nullptr;
};

struct TileRunResult {
    bool ok = false;
    bool cancelled = false;
    bool progressiveOutputRendered = false;
    uint32_t tilesCompleted = 0;
    uint32_t gpuSubmitCount = 0;
    float avgSubmitMs = 0.0f;
    uint32_t totalDevelopmentPasses = 0;
    uint64_t totalUniqueCrystals = 0;
    uint64_t evaluatedCrystals = 0;
    float totalMcGpuMs = 0.0f;
    float totalOutputGpuMs = 0.0f;
    std::string error;
};

// Executes Pass 3B (1:1 literal 16B-baseline Direct Monte Carlo) with Adaptive GPU Chunking
// targeting 65-85 ms per vkQueueSubmit via VkQueryPool timestamps (warmup chunk on submit #1,
// smoothed scale-up < 55 ms on Adreno 750/830/840 & Xclipse, immediate scale-down > 100 ms):
//  1. executeProgressiveBath(): ~18-20 coupled depth + kinetics full-frame passes (Early Blue/Y
//     Fast -> Mid Tri-Pack Medium -> Late Red/C Slow) for Darkroom live progressive bath UI.
//  2. executeAdaptiveTiles(): hidden TDR-safe 128x128 tile + adaptive crystal-slice chunking
//     for full-res export and legacy tile callback compatibility.
class TileScheduler {
public:
    static constexpr uint32_t kTileSize = 128u;
    static constexpr float kTargetSubmitMs = 75.0f;       // Midpoint of 65-85 ms target window
    static constexpr float kWarmupTargetMs = 45.0f;       // Conservative submit #1 calibration chunk
    static constexpr float kScaleUpThresholdMs = 55.0f;   // Scale UP smoothly when GPU < 55 ms
    static constexpr float kScaleDownThresholdMs = 100.0f;// Scale DOWN immediately when GPU > 100 ms

    static TileRunResult executeProgressiveBath(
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
        const std::function<void(const DevelopmentPassEvent&, const uint8_t*)>& onPass);

    static TileRunResult executeAdaptiveTiles(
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
        const std::function<void(const DevelopmentPassEvent&, const uint8_t*)>& onProgressOnly = nullptr);
};

} // namespace agx::vk
