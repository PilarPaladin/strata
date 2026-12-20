#pragma once

#include <agx/dng_types.h>
#include <agx/stock_types.h>

#include <cstddef>
#include <cstdint>
#include <functional>
#include <memory>
#include <string>
#include <vector>

namespace agx {

struct TileProgressEvent {
    uint32_t tileX = 0;
    uint32_t tileY = 0;
    uint32_t tileW = 0;
    uint32_t tileH = 0;
    uint32_t completedTiles = 0;
    uint32_t totalTiles = 0;
    float gpuDurationMs = 0.0f;
};

struct DevelopmentPassEvent {
    uint32_t passIndex = 0;         // 1..totalPasses
    uint32_t totalPasses = 0;
    float progress01 = 0.0f;        // [0.0 .. 1.0]
    std::string stageLabel;         // e.g. "Blue/Y · Fast", "Tri-Pack · Medium", "Red/C · Slow + DIR"
    uint32_t activeStratum = 0;     // 0=Fast, 1=Medium, 2=Slow, 3=Spatial DIR
    uint32_t activeLayerMask = 7u;  // bit0=Red/C, bit1=Green/M, bit2=Blue/Y
    float gpuMs = 0.0f;
    uint64_t cumulativeCrystals = 0;
    uint32_t width = 0;
    uint32_t height = 0;
};

// Matches std430 layout in film-core/shaders/microscope_sample.comp (32 bytes)
struct alignas(16) MicroscopeCrystal {
    float xUm = 0.0f;          // [0, patchWidthUm]
    float yUm = 0.0f;          // [0, patchHeightUm]
    float zUm = 0.0f;          // Red 0..3 um, Green 4..7 um, Blue 8..11 um
    float radiusUm = 0.0f;     // Physical crystal radius in microns
    uint32_t layerIndex = 0;   // 0=Red/C (0-3um), 1=Green/M (4-7um), 2=Blue/Y (8-11um)
    uint32_t exposedFlag = 0;  // 0=unexposed, 1=exposed, 2=chemical fog
    float dyeOpacity = 0.0f;   // Relative developed dye-cloud opacity [0..1]
    uint32_t stratumIndex = 0; // 0=Fast, 1=Medium, 2=Slow
};
static_assert(sizeof(MicroscopeCrystal) == 32, "MicroscopeCrystal must be 32 bytes for std430");

struct MicroscopeSlabResult {
    bool ok = false;
    std::string error;
    uint32_t totalCrystals = 0;
    uint32_t exposedCount = 0;
    uint64_t physicalTotalCrystals = 0; // Unsubsampled literal crystal count in patch
    float patchWidthUm = 60.0f;
    float patchHeightUm = 60.0f;
    float centerU = 0.5f;
    float centerV = 0.5f;
    float meanDensityC = 0.0f;
    float meanDensityM = 0.0f;
    float meanDensityY = 0.0f;
    float gpuDurationMs = 0.0f;
    std::vector<MicroscopeCrystal> crystals;
};

struct PipelineTelemetry {
    float pass1Ms = 0.0f;
    float pass1_5Ms = 0.0f;
    float pass2Ms = 0.0f;
    float pass3Ms = 0.0f;
    float pass4Ms = 0.0f;
    float totalMs = 0.0f;
    uint32_t tilesCompleted = 0;
    uint32_t gpuSubmitCount = 0;       // Total Pass 3B vkQueueSubmit dispatches (equals tilesCompleted)
    float avgSubmitMs = 0.0f;          // Mean GPU ms per Pass 3B submit (adaptive 65-85 ms target)
    uint32_t crystalsPerLayer = 0;     // Dynamic per-layer crystal budget anchored to 16B 35mm baseline
    uint64_t totalUniqueCrystals = 0;  // Uncropped full-frame physical 35mm lattice crystal population
    uint64_t evaluatedCrystals = 0;    // Honest crystal-layer-pixel evaluations executed by this render
    bool pass3CacheHit = false;        // True when Pass 3C density cache was reused (instant NEG/POS or Save)
    bool cancelled = false;
    std::string gpuName;
};

struct FrameOutput {
    bool ok = false;
    std::string error;
    uint32_t width = 0;
    uint32_t height = 0;
    OutputTarget target = OutputTarget::DISPLAY_RGBA8;
    std::vector<uint8_t> rgba8;
    std::vector<uint8_t> rgb8;
    std::vector<uint16_t> p010Y;
    std::vector<uint16_t> p010UV;
    PipelineTelemetry telemetry;
};

struct Lut3DData {
    uint32_t size = 33;
    std::vector<uint8_t> rgba8;
    float gpuDurationMs = 0.0f;
};

class FilmPipeline {
public:
    FilmPipeline();
    ~FilmPipeline();

    FilmPipeline(const FilmPipeline&) = delete;
    FilmPipeline& operator=(const FilmPipeline&) = delete;

    bool initialize(std::string* err = nullptr);
    void shutdown();
    bool isInitialized() const;

    bool loadNegative(const RawImage& raw, std::string* err = nullptr);

    // Classic render entry point (Hybrid or MC; supports optional tile progress callback)
    FrameOutput render(
        const DarkroomParams& params,
        GpuPriority priority = GpuPriority::FOREGROUND_DARKROOM,
        std::function<void(const TileProgressEvent&, const uint8_t*)> onTile = nullptr);

    // v3.0 Full-frame coupled depth + kinetics progressive bath entry point:
    // Streams full-frame RGBA8 bath previews (Blue/Y Fast -> Tri-Pack Medium -> Red/C Slow + DIR)
    // on proxy/ROI and uses adaptive TDR-safe hidden chunking on 12 MP full-res export.
    FrameOutput renderProgressive(
        const DarkroomParams& params,
        GpuPriority priority = GpuPriority::FOREGROUND_DARKROOM,
        std::function<void(const DevelopmentPassEvent&, const uint8_t*)> onPass = nullptr);

    // v3.0 Interactive 3D Grain Microscope sampler:
    // Evaluates the exact same physical-micron Pass 3B PCG32 + Erlang-4 crystal hash over a
    // ~60x60 um patch of cached Pass 2 Linear ACEScg at normalized (centerU, centerV).
    MicroscopeSlabResult sampleMicroscopeSlab(
        const DarkroomParams& params,
        float centerU,
        float centerV,
        float patchWidthUm = 60.0f,
        float patchHeightUm = 60.0f);

    void cancelCurrentRender();
    void setForegroundActive(bool active);
    // Releases working images, lazy MC accumulator, glare mips & cached negative buffers when idle
    // (keeps Vulkan device/pipelines initialized for instant next load; reclaims ~250+ MB VRAM).
    void releaseIdleWorkingMemory();

    Lut3DData bakeViewfinderLut3D(StockId stock, float exposureEv = 0.0f);

    bool hasActiveNegative() const;
    const DngMetadata& activeMetadata() const;

    // Optional calibration hook for tools/film-cli (--calibrate-stock)
    void setStockUboOverride(StockId stock, const FilmStockUBO* overrideUbo);
    std::string deviceName() const;

private:
    struct Impl;
    std::unique_ptr<Impl> impl_;
};

} // namespace agx
