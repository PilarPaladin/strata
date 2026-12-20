#include <agx/dng_loader.h>
#include <agx/film_pipeline.h>
#include <lens_profiles.h>

#include "gpu_scheduler.h"
#include "tile_scheduler.h"
#include "vk_loader.h"

// Embedded SPIR-V bytecode headers generated at CMake build time via glslc
#include "spv_bake_lut3d.h"
#include "spv_demosaic.h"
#include "spv_dir_diffusion.h"
#include "spv_downsample.h"
#include "spv_emulsion_hybrid.h"
#include "spv_emulsion_montecarlo.h"
#include "spv_halation.h"
#include "spv_lens_core.h"
#include "spv_lens_ghosts.h"
#include "spv_lens_glare_mip.h"
#include "spv_microscope_sample.h"
#include "spv_output_transform.h"

#include <algorithm>
#include <array>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

namespace agx {

namespace {

uint32_t divCeil(uint32_t a, uint32_t b) {
    return (a + b - 1u) / b;
}

// Must match GainMapDesc in demosaic.comp (std430, 64 bytes)
struct alignas(16) GpuGainMapDesc {
    uint32_t bounds[4];      // top, left, bottom, right
    uint32_t layoutInfo[4];  // plane, planes, rowPitch, colPitch
    uint32_t gridInfo[4];    // mapPointsV, mapPointsH, mapPlanes, dataOffset
    float spacing[4];        // mapSpacingV, mapSpacingH, mapOriginV, mapOriginH
};
static_assert(sizeof(GpuGainMapDesc) == 64, "GpuGainMapDesc size mismatch");

// Must match Pass1ParamsUBO in demosaic.comp (std140, 160 bytes)
struct alignas(16) Pass1ParamsUboData {
    uint32_t dims[4];          // rawW, rawH, isLinearRaw, cfaPattern
    uint32_t metaInfo[4];      // gainMapCount, orientation, outW (activeW), outH (activeH)
    uint32_t activeOrigin[4];  // activeLeft, activeTop, activeRight, activeBottom
    float asShotNeutral[4];    // camera AsShotNeutral.rgb, clipThreshold (0.992)
    float blackLevel[4];
    float whiteLevel[4];
    float tempWbGains[4];
    float camToAcesRow0[4];
    float camToAcesRow1[4];
    float camToAcesRow2[4];
};
static_assert(sizeof(Pass1ParamsUboData) == 160, "Pass1ParamsUboData size mismatch");

struct DownsamplePushConstants {
    uint32_t fullWidth = 0;
    uint32_t fullHeight = 0;
    uint32_t dstWidth = 0;
    uint32_t dstHeight = 0;
    uint32_t mode = 0;
    uint32_t roiX = 0;
    uint32_t roiY = 0;
    float exposureScale = 1.0f;
    uint32_t cropOriginX = 0;
    uint32_t cropOriginY = 0;
    uint32_t cropWidth = 0;
    uint32_t cropHeight = 0;
};
static_assert(sizeof(DownsamplePushConstants) == 48, "DownsamplePushConstants size mismatch");

struct MicroscopePushConstants {
    uint32_t workWidth = 0;
    uint32_t workHeight = 0;
    uint32_t fullWidth = 0;
    uint32_t fullHeight = 0;
    float centerU = 0.5f;
    float centerV = 0.5f;
    float patchWidthUm = 60.0f;
    float patchHeightUm = 60.0f;
    int32_t cellX0 = 0;
    int32_t cellY0 = 0;
    uint32_t cellsX = 0;
    uint32_t cellsY = 0;
    float userGrainStrength = 1.0f;
    uint32_t mcSeed = 1337u;
    uint32_t crystalStride = 1u;
    uint32_t maxCrystals = 24576u;
    uint32_t sensorShortEdge = 0u;
};
static_assert(sizeof(MicroscopePushConstants) == 68, "MicroscopePushConstants size mismatch");

struct MicroscopeStatsGpu {
    uint32_t emittedCount = 0;
    uint32_t exposedCount = 0;
    uint32_t physicalTotalCount = 0;
    uint32_t fixedDensitySumC = 0;
    uint32_t fixedDensitySumM = 0;
    uint32_t fixedDensitySumY = 0;
    uint32_t densitySampleCount = 0;
    uint32_t pad0 = 0;
};
static_assert(sizeof(MicroscopeStatsGpu) == 32, "MicroscopeStatsGpu size mismatch");

constexpr uint32_t kMaxMicroscopeCrystals = 24576u;

// Must match LensOpticsBlock (std140) in lens_core.comp, lens_glare_mip.comp, lens_ghosts.comp (624 bytes)
struct alignas(16) LensOpticsUboData {
    float ap1ToLmsRow0[4];
    float ap1ToLmsRow1[4];
    float ap1ToLmsRow2[4];
    float lmsToAp1Row0[4];
    float lmsToAp1Row1[4];
    float lmsToAp1Row2[4];
    float distortionLut[8];
    float vignettingLut[8];
    float comaTanSigmaLut[8];
    float comaSagSigmaLut[8];
    float comaTanSkewLut[8];
    float lcaLmsLut[8][4];
    float glareWeights03[4];
    float glareWeights4Meta[4];
    float ghostMeta[4];
    float ghostGeom[6][4];
    float ghostTint[6][4];
};
static_assert(sizeof(LensOpticsUboData) == 624, "LensOpticsUboData size mismatch");

struct LensCorePushConstants {
    uint32_t fullWidth = 0;
    uint32_t fullHeight = 0;
    uint32_t dstWidth = 0;
    uint32_t dstHeight = 0;
    uint32_t cropOriginX = 0;
    uint32_t cropOriginY = 0;
    uint32_t cropWidth = 0;
    uint32_t cropHeight = 0;
    uint32_t roiX = 0;
    uint32_t roiY = 0;
    uint32_t isRoiMode = 0;
    float exposureScale = 1.0f;
    float glareUvMinX = 0.0f;
    float glareUvMinY = 0.0f;
    float glareUvSpanX = 1.0f;
    float glareUvSpanY = 1.0f;
    float totalGlareW = 0.0f;
    float autoFitScale = 1.0f;
};
static_assert(sizeof(LensCorePushConstants) == 72, "LensCorePushConstants size mismatch");

struct LensGlarePushConstants {
    uint32_t srcWidth = 0;
    uint32_t srcHeight = 0;
    uint32_t dstWidth = 0;
    uint32_t dstHeight = 0;
    uint32_t stage = 0;
    float param0 = 0.0f;
    float param1 = 0.0f;
    float param2 = 0.0f;
    float param3 = 0.0f;
    float exposureScale = 1.0f;
    float cropCenterX = 0.0f;
    float cropCenterY = 0.0f;
    float invHalfDiag = 0.0f;
    float saFrac = 0.0f;
};
static_assert(sizeof(LensGlarePushConstants) == 56, "LensGlarePushConstants size mismatch");

struct LensGhostPushConstants {
    uint32_t fullWidth = 0;
    uint32_t fullHeight = 0;
    uint32_t dstWidth = 0;
    uint32_t dstHeight = 0;
    uint32_t cropOriginX = 0;
    uint32_t cropOriginY = 0;
    uint32_t cropWidth = 0;
    uint32_t cropHeight = 0;
    uint32_t roiX = 0;
    uint32_t roiY = 0;
    uint32_t isRoiMode = 0;
    uint32_t stage = 0;
    float overscanOriginX = 0.0f;
    float overscanOriginY = 0.0f;
    float overscanSpanX = 0.0f;
    float overscanSpanY = 0.0f;
    float exposureScale = 1.0f;
    float ghostThreshold = 1.55f;
};
static_assert(sizeof(LensGhostPushConstants) == 72, "LensGhostPushConstants size mismatch");

constexpr uint32_t kLensGhostGridW = 96u;
constexpr uint32_t kLensGhostGridH = 72u;
constexpr VkDeviceSize kLensEmitterGridBytes = static_cast<VkDeviceSize>(kLensGhostGridW) * kLensGhostGridH * 32u;
constexpr VkDeviceSize kLensTopEmitterBytes = 16u + 32u * 32u;

LensOpticsUboData buildLensOpticsUbo(uint32_t lensProfileId, float opticalStopF, float& outTotalGlareW) {
    LensOpticsUboData ubo{};
    const LensProfile& prof = getLensProfile(lensProfileId);
    const OpticalStopParams stop = interpolateOpticalStop(prof, opticalStopF);

    for (int i = 0; i < 3; ++i) {
        ubo.ap1ToLmsRow0[i] = optics::kAp1ToLmsRowMajor[0 + i];
        ubo.ap1ToLmsRow1[i] = optics::kAp1ToLmsRowMajor[3 + i];
        ubo.ap1ToLmsRow2[i] = optics::kAp1ToLmsRowMajor[6 + i];
        ubo.lmsToAp1Row0[i] = optics::kLmsToAp1RowMajor[0 + i];
        ubo.lmsToAp1Row1[i] = optics::kLmsToAp1RowMajor[3 + i];
        ubo.lmsToAp1Row2[i] = optics::kLmsToAp1RowMajor[6 + i];
    }

    for (uint32_t i = 0; i < optics::kNumRadialSamples; ++i) {
        ubo.distortionLut[i] = prof.distortionLut[i];
        ubo.vignettingLut[i] = stop.vignetting[i];
        ubo.comaTanSigmaLut[i] = stop.comaTangentialSigma[i];
        ubo.comaSagSigmaLut[i] = stop.comaSagittalSigma[i];
        ubo.comaTanSkewLut[i] = stop.comaTangentialSkew[i];
        ubo.lcaLmsLut[i][0] = prof.lcaLmsLut[i][0];
        ubo.lcaLmsLut[i][1] = prof.lcaLmsLut[i][1];
        ubo.lcaLmsLut[i][2] = prof.lcaLmsLut[i][2];
        ubo.lcaLmsLut[i][3] = 0.0f;
    }

    float totalGlare = 0.0f;
    for (int i = 0; i < 4; ++i) {
        ubo.glareWeights03[i] = stop.glareMipWeights[i];
        totalGlare += stop.glareMipWeights[i];
    }
    ubo.glareWeights4Meta[0] = stop.glareMipWeights[4];
    totalGlare += stop.glareMipWeights[4];
    totalGlare = std::clamp(totalGlare, 0.0f, 0.45f);
    ubo.glareWeights4Meta[1] = totalGlare;
    ubo.glareWeights4Meta[2] = stop.sphericalGlowStrength;
    ubo.glareWeights4Meta[3] = stop.veilingGlare;
    outTotalGlareW = totalGlare;

    ubo.ghostMeta[0] = static_cast<float>(std::min(prof.ghostCount, optics::kNumGhostPaths));
    ubo.ghostMeta[1] = static_cast<float>(prof.irisBlades);
    ubo.ghostMeta[2] = stop.ghostRadiusScale;
    ubo.ghostMeta[3] = 0.0f;

    for (uint32_t i = 0; i < optics::kNumGhostPaths; ++i) {
        const LensGhostPath& gp = prof.ghosts[i];
        ubo.ghostGeom[i][0] = gp.axisScale;
        ubo.ghostGeom[i][1] = gp.blurRadius;
        ubo.ghostGeom[i][2] = gp.intensity;
        ubo.ghostGeom[i][3] = gp.catsEyeClip;
        ubo.ghostTint[i][0] = gp.tintAP1[0];
        ubo.ghostTint[i][1] = gp.tintAP1[1];
        ubo.ghostTint[i][2] = gp.tintAP1[2];
        ubo.ghostTint[i][3] = 0.0f;
    }
    return ubo;
}

struct HalationPushConstants {
    uint32_t width = 0;
    uint32_t height = 0;
    uint32_t passStage = 0;
    float effectiveShortEdge = 1000.0f;
    float userStrength = 1.0f;
};

struct HybridPushConstants {
    uint32_t width = 0;
    uint32_t height = 0;
    uint32_t roiOriginX = 0;
    uint32_t roiOriginY = 0;
    float effectiveShortEdge = 1000.0f;
    float userGrainStrength = 1.0f;
    uint32_t seed = 1337u;
};

struct DirDiffusionPushConstants {
    uint32_t width = 0;
    uint32_t height = 0;
    uint32_t passStage = 0;
    float effectiveShortEdge = 1000.0f;
};

struct BakeLutPushConstants {
    uint32_t lutSize = 33u;
    float exposureScale = 1.0f;
};

struct GpuBuffer {
    VkBuffer buffer = VK_NULL_HANDLE;
    VkDeviceMemory memory = VK_NULL_HANDLE;
    VkDeviceSize size = 0;
    void* mapped = nullptr;
    bool hostCoherent = true;
};

struct GpuImage {
    VkImage image = VK_NULL_HANDLE;
    VkDeviceMemory memory = VK_NULL_HANDLE;
    VkImageView view = VK_NULL_HANDLE;
    uint32_t width = 0;
    uint32_t height = 0;
};

struct Pass1CacheKey {
    bool valid = false;
    WbMode wbMode = WbMode::ASSISTED_STOCK_NATIVE;
    float stockNativeKelvin = 5500.0f;
    float tempShiftK = 0.0f;
    float tintShift = 0.0f;

    bool matches(WbMode m, float nativeK, float tShift, float tint) const {
        return valid && wbMode == m &&
               std::abs(stockNativeKelvin - nativeK) < 1e-2f &&
               std::abs(tempShiftK - tShift) < 1e-2f &&
               std::abs(tintShift - tint) < 1e-4f;
    }
};

struct Pass2CacheKey {
    bool valid = false;
    StockId stock = StockId::PORTRA_400;
    WbMode wbMode = WbMode::ASSISTED_STOCK_NATIVE;
    RenderScale renderScale = RenderScale::PROXY_2MP;
    uint32_t roiX = 0;
    uint32_t roiY = 0;
    uint32_t roiW = 0;
    uint32_t roiH = 0;
    float exposureEv = 0.0f;
    float halationStrength = 1.0f;
    float tempShiftK = 0.0f;
    float tintShift = 0.0f;
    uint32_t lensProfileId = 0;
    float opticalStopF = 2.0f;
    float cropFactor = 1.0f;
    uint32_t aspectRatioMode = 0;

    bool matches(const DarkroomParams& p) const {
        return valid &&
               stock == p.stock &&
               wbMode == p.wbMode &&
               renderScale == p.renderScale &&
               roiX == p.roi.x && roiY == p.roi.y &&
               roiW == p.roi.width && roiH == p.roi.height &&
               std::abs(exposureEv - p.exposureEv) < 1e-4f &&
               std::abs(halationStrength - p.halationStrength) < 1e-4f &&
               std::abs(tempShiftK - p.tempShiftK) < 1e-2f &&
               std::abs(tintShift - p.tintShift) < 1e-4f &&
               lensProfileId == p.lensProfileId &&
               std::abs(opticalStopF - p.opticalStopF) < 1e-3f &&
               std::abs(cropFactor - p.cropFactor) < 1e-4f &&
               aspectRatioMode == p.aspectRatioMode;
    }

    void setFrom(const DarkroomParams& p) {
        valid = true;
        stock = p.stock;
        wbMode = p.wbMode;
        renderScale = p.renderScale;
        roiX = p.roi.x;
        roiY = p.roi.y;
        roiW = p.roi.width;
        roiH = p.roi.height;
        exposureEv = p.exposureEv;
        halationStrength = p.halationStrength;
        tempShiftK = p.tempShiftK;
        tintShift = p.tintShift;
        lensProfileId = p.lensProfileId;
        opticalStopF = p.opticalStopF;
        cropFactor = p.cropFactor;
        aspectRatioMode = p.aspectRatioMode;
    }
};

// Caches Pass 3C emulsion density (pass3OutImg) across NEG/POS toggles, enlarger tweaks,
// previewMaxLongEdge changes, and full-res Save (P010 / sRGB JPEG) so Pass 4 runs in ~5-10 ms!
struct Pass3CacheKey {
    bool valid = false;
    uint64_t negativeLoadGen = 0;
    StockId stock = StockId::PORTRA_400;
    WbMode wbMode = WbMode::ASSISTED_STOCK_NATIVE;
    EmulsionMode emulsionMode = EmulsionMode::HYBRID;
    RenderScale renderScale = RenderScale::PROXY_2MP;
    uint32_t roiX = 0;
    uint32_t roiY = 0;
    uint32_t roiW = 0;
    uint32_t roiH = 0;
    float exposureEv = 0.0f;
    float halationStrength = 1.0f;
    float grainStrength = 1.0f;
    float tempShiftK = 0.0f;
    float tintShift = 0.0f;
    uint32_t lensProfileId = 0;
    float opticalStopF = 2.0f;
    float cropFactor = 1.0f;
    uint32_t aspectRatioMode = 0;
    uint32_t mcSeed = 1337u;
    float pushPullStops = 0.0f; // INCLUDED in Pass3CacheKey (physically alters Pass 3 development)
    // bleachBypass intentionally EXCLUDED so scrubbing 0..100% hits Pass 3 cache (~2-4 ms Pass 4!)

    bool matches(uint64_t negGen, const DarkroomParams& p) const {
        return valid &&
               negativeLoadGen == negGen &&
               stock == p.stock &&
               wbMode == p.wbMode &&
               emulsionMode == p.emulsionMode &&
               renderScale == p.renderScale &&
               roiX == p.roi.x && roiY == p.roi.y &&
               roiW == p.roi.width && roiH == p.roi.height &&
               std::abs(exposureEv - p.exposureEv) < 1e-4f &&
               std::abs(halationStrength - p.halationStrength) < 1e-4f &&
               std::abs(grainStrength - p.grainStrength) < 1e-4f &&
               std::abs(tempShiftK - p.tempShiftK) < 1e-2f &&
               std::abs(tintShift - p.tintShift) < 1e-4f &&
               lensProfileId == p.lensProfileId &&
               std::abs(opticalStopF - p.opticalStopF) < 1e-3f &&
               std::abs(cropFactor - p.cropFactor) < 1e-4f &&
               aspectRatioMode == p.aspectRatioMode &&
               mcSeed == p.mcSeed &&
               std::abs(pushPullStops - p.pushPullStops) < 1e-4f;
    }

    void setFrom(uint64_t negGen, const DarkroomParams& p) {
        valid = true;
        negativeLoadGen = negGen;
        stock = p.stock;
        wbMode = p.wbMode;
        emulsionMode = p.emulsionMode;
        renderScale = p.renderScale;
        roiX = p.roi.x;
        roiY = p.roi.y;
        roiW = p.roi.width;
        roiH = p.roi.height;
        exposureEv = p.exposureEv;
        halationStrength = p.halationStrength;
        grainStrength = p.grainStrength;
        tempShiftK = p.tempShiftK;
        tintShift = p.tintShift;
        lensProfileId = p.lensProfileId;
        opticalStopF = p.opticalStopF;
        cropFactor = p.cropFactor;
        aspectRatioMode = p.aspectRatioMode;
        mcSeed = p.mcSeed;
        pushPullStops = p.pushPullStops;
    }
};

struct PreparedGeometry {
    uint32_t fullW = 0;
    uint32_t fullH = 0;
    uint32_t cropOriginX = 0;
    uint32_t cropOriginY = 0;
    uint32_t cropW = 0;
    uint32_t cropH = 0;
    uint32_t reqW = 0;
    uint32_t reqH = 0;
    uint32_t outW = 0;
    uint32_t outH = 0;
    uint32_t roiX = 0;
    uint32_t roiY = 0;
    uint32_t downsampleMode = 1u;
    float effectiveShortEdge = 1000.0f;
};

PreparedGeometry computeGeometry(uint32_t fullW, uint32_t fullH, const DarkroomParams& params) {
    PreparedGeometry g{};
    g.fullW = fullW;
    g.fullH = fullH;

    const uint32_t maxEvenW = std::max(16u, fullW & ~1u);
    const uint32_t maxEvenH = std::max(16u, fullH & ~1u);

    const float cropFactor = std::clamp(params.cropFactor, 1.0f, 4.0f);
    double rawCropW = static_cast<double>(fullW) / cropFactor;
    double rawCropH = static_cast<double>(fullH) / cropFactor;

    // Centered aspect ratio crop (0=Native 4:3, 1=3:2, 2=16:9, 3=1:1), preserving sensor orientation
    const bool landscape = (fullW >= fullH);
    const uint32_t aspectMode = params.aspectRatioMode;
    if (aspectMode == 1u || aspectMode == 2u) {
        const double targetRatio = (aspectMode == 1u) ? (3.0 / 2.0) : (16.0 / 9.0);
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

// Mirrors nuttingToOpticalDensity() in common_ubo.glsl bit-for-bit (including push/pull gamma)
float nuttingToOpticalDensityCpu(
    float nuttingSum, float dMin, float layerDMax, float couplerSat,
    float pushPullStops = 0.0f, float fogFloor = 0.0f) {
    constexpr float kLog10E = 0.4342944819f;
    const float sat = std::max(couplerSat, 0.5f);
    const float dOptRaw = kLog10E * sat * std::max(nuttingSum, 0.0f);
    const float satNorm = 1.0f / std::max(1.0f - std::exp(-kLog10E * sat), 1e-4f);
    float dEffFrac = (1.0f - std::exp(-dOptRaw)) * satNorm;
    if (std::abs(pushPullStops) > 1e-5f) {
        const float gammaScale = std::clamp(1.0f + 0.14f * pushPullStops, 0.72f, 1.48f);
        const float fFloor = std::clamp(fogFloor, 0.0f, 0.35f);
        const float net = std::clamp((dEffFrac - fFloor) / std::max(1.0f - fFloor, 1e-4f), 0.0f, 1.0f);
        const float a = std::pow(std::max(net, 1e-6f), gammaScale);
        const float b = std::pow(std::max(1.0f - net, 1e-6f), gammaScale);
        const float shaped = a / std::max(a + b, 1e-6f);
        const float dMaxGain = std::clamp(1.0f + 0.06f * pushPullStops, 0.88f, 1.18f);
        dEffFrac = fFloor + (1.0f - fFloor) * shaped * dMaxGain;
    }
    return dMin + layerDMax * dEffFrac;
}

} // namespace

struct FilmPipeline::Impl {
    vk::VkDispatch vk{};
    VkInstance instance = VK_NULL_HANDLE;
    VkPhysicalDevice physicalDevice = VK_NULL_HANDLE;
    VkDevice device = VK_NULL_HANDLE;
    uint32_t computeQueueFamily = UINT32_MAX;
    VkQueue computeQueue = VK_NULL_HANDLE;
    VkPhysicalDeviceMemoryProperties memProps{};
    VkPhysicalDeviceLimits deviceLimits{};
    uint32_t subgroupSize = 0; // Queried via VkPhysicalDeviceSubgroupProperties (32 RDNA Xclipse / 64 Adreno)
    bool validationLayerEnabled = false;
    float timestampPeriodNs = 0.0f;
    bool timestampsSupported = false;
    std::string gpuName = "Uninitialized";
    bool initialized = false;

    VkCommandPool cmdPool = VK_NULL_HANDLE;
    VkCommandBuffer cmdBuf = VK_NULL_HANDLE;
    VkCommandBuffer lutCmdBuf = VK_NULL_HANDLE;
    VkFence fence = VK_NULL_HANDLE;
    VkFence lutFence = VK_NULL_HANDLE;
    VkQueryPool queryPool = VK_NULL_HANDLE;
    VkQueryPool lutQueryPool = VK_NULL_HANDLE;
    VkDescriptorPool descPool = VK_NULL_HANDLE;

    // Layouts & Compute Pipelines
    VkDescriptorSetLayout demosaicDsl = VK_NULL_HANDLE;
    VkPipelineLayout demosaicPl = VK_NULL_HANDLE;
    VkPipeline demosaicPipe = VK_NULL_HANDLE;
    VkDescriptorSet demosaicDs = VK_NULL_HANDLE;

    VkDescriptorSetLayout downsampleDsl = VK_NULL_HANDLE;
    VkPipelineLayout downsamplePl = VK_NULL_HANDLE;
    VkPipeline downsamplePipe = VK_NULL_HANDLE;
    VkDescriptorSet downsampleDs = VK_NULL_HANDLE;

    // Pass 1.5A/B/C Patent Lens Optics pipelines, sampler & descriptor sets
    VkSampler linearSampler = VK_NULL_HANDLE;
    VkDescriptorSetLayout lensCoreDsl = VK_NULL_HANDLE;
    VkPipelineLayout lensCorePl = VK_NULL_HANDLE;
    VkPipeline lensCorePipe = VK_NULL_HANDLE;
    VkDescriptorSet lensCoreToWorkDs = VK_NULL_HANDLE;  // writes directly to pass1WorkImg

    VkDescriptorSetLayout lensGlareDsl = VK_NULL_HANDLE;
    VkPipelineLayout lensGlarePl = VK_NULL_HANDLE;
    VkPipeline lensGlarePipe = VK_NULL_HANDLE;
    VkDescriptorSet lensGlareExtractDs = VK_NULL_HANDLE;
    std::array<VkDescriptorSet, 4> lensGlareDownDs{};
    std::array<VkDescriptorSet, 4> lensGlareUpDs{};

    VkDescriptorSetLayout lensGhostsDsl = VK_NULL_HANDLE;
    VkPipelineLayout lensGhostsPl = VK_NULL_HANDLE;
    VkPipeline lensGhostsPipe = VK_NULL_HANDLE;
    VkDescriptorSet lensGhostsDs = VK_NULL_HANDLE;

    VkDescriptorSetLayout halationDsl = VK_NULL_HANDLE;
    VkPipelineLayout halationPl = VK_NULL_HANDLE;
    VkPipeline halationPipe = VK_NULL_HANDLE;
    VkDescriptorSet halationHDs = VK_NULL_HANDLE;
    VkDescriptorSet halationVDs = VK_NULL_HANDLE;

    VkDescriptorSetLayout emulsionDsl = VK_NULL_HANDLE;
    VkPipelineLayout hybridPl = VK_NULL_HANDLE;
    VkPipeline hybridPipe = VK_NULL_HANDLE;
    VkPipelineLayout mcPl = VK_NULL_HANDLE;
    VkPipeline mcPipe = VK_NULL_HANDLE;
    VkDescriptorSet emulsionDs = VK_NULL_HANDLE;
    VkDescriptorSet mcDs = VK_NULL_HANDLE;

    VkDescriptorSetLayout microscopeDsl = VK_NULL_HANDLE;
    VkPipelineLayout microscopePl = VK_NULL_HANDLE;
    VkPipeline microscopePipe = VK_NULL_HANDLE;
    VkDescriptorSet microscopeDs = VK_NULL_HANDLE;

    VkPipelineLayout dirPl = VK_NULL_HANDLE;
    VkPipeline dirPipe = VK_NULL_HANDLE;
    VkDescriptorSet dirHDs = VK_NULL_HANDLE;
    VkDescriptorSet dirVDs = VK_NULL_HANDLE;

    VkDescriptorSetLayout outputDsl = VK_NULL_HANDLE;
    VkPipelineLayout outputPl = VK_NULL_HANDLE;
    VkPipeline outputPipe = VK_NULL_HANDLE;
    VkDescriptorSet outputDs = VK_NULL_HANDLE;
    VkDescriptorSet outputPreviewDs = VK_NULL_HANDLE;

    VkDescriptorSetLayout lutDsl = VK_NULL_HANDLE;
    VkPipelineLayout lutPl = VK_NULL_HANDLE;
    VkPipeline lutPipe = VK_NULL_HANDLE;
    VkDescriptorSet lutDs = VK_NULL_HANDLE;

    // Persistent UBOs, LUT, Lens Optics & Microscope buffers
    GpuBuffer pass1Ubo{};
    GpuBuffer stockUbo{};
    GpuBuffer lensUbo{};
    GpuBuffer lutStockUbo{};
    GpuBuffer lutOutBuf{};
    GpuBuffer lensEmitterGridBuf{};
    GpuBuffer lensTopEmitterBuf{};
    GpuBuffer microscopeStatsBuf{};
    GpuBuffer microscopeCrystalBuf{};

    // Active negative VRAM resources (Pass 1 full-res cache, cropped to ActiveArea)
    bool hasNegative = false;
    uint64_t negativeLoadGen = 0;
    DngMetadata activeMeta{};
    uint32_t activeLeft = 0;
    uint32_t activeTop = 0;
    uint32_t activeWidth = 0;
    uint32_t activeHeight = 0;
    Pass1CacheKey pass1CacheKey{};
    Pass2CacheKey pass2CacheKey{};
    Pass3CacheKey pass3CacheKey{};
    uint64_t pass3CachedTotalCrystals = 0;
    uint64_t pass3CachedEvalCrystals = 0;
    uint32_t pass3CachedCrystalsPerLayer = 0;
    uint32_t pass3CachedSubmitCount = 0;
    float pass3CachedAvgSubmitMs = 0.0f;
    uint32_t pass2CropW = 0;
    uint32_t pass2CropH = 0;
    GpuBuffer rawPixelBuf{};
    GpuBuffer gainMapDescBuf{};
    GpuBuffer gainMapDataBuf{};
    uint32_t gainMapCount = 0;
    GpuImage pass1FullImg{};

    // Reusable working pass images (sized to active proxy/full/ROI resolution)
    uint32_t workWidth = 0;
    uint32_t workHeight = 0;
    GpuImage pass1WorkImg{};
    GpuImage pass2TempImg{};
    GpuImage pass2OutImg{};
    GpuImage pass3AccumImg{};
    GpuImage pass3RawImg{};
    GpuImage pass3OutImg{};

    // Lazy Pass 1.5B Dual-Kawase 5-level glare mip pyramid (only allocated when Lens != Off)
    uint32_t glareBaseW = 0;
    uint32_t glareBaseH = 0;
    std::array<GpuImage, 5> glareMipImg{};
    std::array<GpuImage, 4> glareUpImg{};

    // Reusable output buffers
    GpuBuffer rgbaOutBuf{};
    GpuBuffer p010YOutBuf{};
    GpuBuffer p010UVOutBuf{};

    // Stock UBO overrides for calibration harness
    std::array<bool, static_cast<size_t>(StockId::COUNT)> hasOverride{};
    std::array<FilmStockUBO, static_cast<size_t>(StockId::COUNT)> overrideUbos{};

    // Synchronization & GPU Priority Scheduling
    vk::GpuScheduler scheduler{};
    std::atomic<bool> cancelRequested{false};
    std::atomic<uint64_t> renderGeneration{0};
    std::mutex stateMutex{};
    std::mutex lutMutex{};

    // -------------------------------------------------------------------------
    // Vulkan Resource Helpers
    // -------------------------------------------------------------------------
    uint32_t findMemoryType(uint32_t typeBits, VkMemoryPropertyFlags required,
                            VkMemoryPropertyFlags preferred, bool* outCoherent = nullptr) const {
        // First pass: required + preferred
        for (uint32_t i = 0; i < memProps.memoryTypeCount; ++i) {
            if ((typeBits & (1u << i)) != 0u) {
                const VkMemoryPropertyFlags f = memProps.memoryTypes[i].propertyFlags;
                if ((f & (required | preferred)) == (required | preferred)) {
                    if (outCoherent) *outCoherent = (f & VK_MEMORY_PROPERTY_HOST_COHERENT_BIT) != 0;
                    return i;
                }
            }
        }
        // Fallback: required only
        for (uint32_t i = 0; i < memProps.memoryTypeCount; ++i) {
            if ((typeBits & (1u << i)) != 0u) {
                const VkMemoryPropertyFlags f = memProps.memoryTypes[i].propertyFlags;
                if ((f & required) == required) {
                    if (outCoherent) *outCoherent = (f & VK_MEMORY_PROPERTY_HOST_COHERENT_BIT) != 0;
                    return i;
                }
            }
        }
        return UINT32_MAX;
    }

    void destroyBuffer(GpuBuffer& b) {
        if (!device) return;
        if (b.mapped && b.memory != VK_NULL_HANDLE) {
            vk.vkUnmapMemory(device, b.memory);
        }
        if (b.buffer != VK_NULL_HANDLE) {
            vk.vkDestroyBuffer(device, b.buffer, nullptr);
        }
        if (b.memory != VK_NULL_HANDLE) {
            vk.vkFreeMemory(device, b.memory, nullptr);
        }
        b = GpuBuffer{};
    }

    bool createHostBuffer(VkDeviceSize size, VkBufferUsageFlags usage, GpuBuffer& out, std::string* err) {
        destroyBuffer(out);
        const VkDeviceSize alignAtom = std::max<VkDeviceSize>(
            std::max<VkDeviceSize>(deviceLimits.nonCoherentAtomSize, 16u),
            std::max<VkDeviceSize>(deviceLimits.minStorageBufferOffsetAlignment,
                                   deviceLimits.minUniformBufferOffsetAlignment));
        const VkDeviceSize rawSize = std::max<VkDeviceSize>(size, 64u);
        const VkDeviceSize allocSize = ((rawSize + alignAtom - 1u) / alignAtom) * alignAtom;

        VkBufferCreateInfo bci{};
        bci.sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO;
        bci.size = allocSize;
        bci.usage = usage;
        bci.sharingMode = VK_SHARING_MODE_EXCLUSIVE;

        if (vk.vkCreateBuffer(device, &bci, nullptr, &out.buffer) != VK_SUCCESS) {
            if (err) *err = "vkCreateBuffer failed";
            return false;
        }

        VkMemoryRequirements req{};
        vk.vkGetBufferMemoryRequirements(device, out.buffer, &req);

        bool coherent = false;
        const uint32_t memType = findMemoryType(
            req.memoryTypeBits,
            VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT,
            VK_MEMORY_PROPERTY_HOST_COHERENT_BIT | VK_MEMORY_PROPERTY_HOST_CACHED_BIT,
            &coherent);
        if (memType == UINT32_MAX) {
            destroyBuffer(out);
            if (err) *err = "No suitable host-visible Vulkan memory type found";
            return false;
        }

        VkMemoryAllocateInfo mai{};
        mai.sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO;
        mai.allocationSize = req.size;
        mai.memoryTypeIndex = memType;

        if (vk.vkAllocateMemory(device, &mai, nullptr, &out.memory) != VK_SUCCESS) {
            destroyBuffer(out);
            if (err) *err = "vkAllocateMemory failed for buffer";
            return false;
        }

        if (vk.vkBindBufferMemory(device, out.buffer, out.memory, 0) != VK_SUCCESS) {
            destroyBuffer(out);
            if (err) *err = "vkBindBufferMemory failed";
            return false;
        }

        // Map VK_WHOLE_SIZE so flush/invalidate with VK_WHOLE_SIZE satisfies VUID-VkMappedMemoryRange-size-01390
        // strictly on non-coherent memory heaps (Exynos AMD RDNA Xclipse & desktop GPUs).
        if (vk.vkMapMemory(device, out.memory, 0, VK_WHOLE_SIZE, 0, &out.mapped) != VK_SUCCESS) {
            destroyBuffer(out);
            if (err) *err = "vkMapMemory failed";
            return false;
        }

        out.size = allocSize;
        out.hostCoherent = coherent;
        return true;
    }

    void flushBuffer(const GpuBuffer& b) const {
        if (!b.hostCoherent && b.memory != VK_NULL_HANDLE) {
            VkMappedMemoryRange range{};
            range.sType = VK_STRUCTURE_TYPE_MAPPED_MEMORY_RANGE;
            range.memory = b.memory;
            range.offset = 0;
            range.size = VK_WHOLE_SIZE;
            vk.vkFlushMappedMemoryRanges(device, 1, &range);
        }
    }

    void invalidateBuffer(const GpuBuffer& b) const {
        if (!b.hostCoherent && b.memory != VK_NULL_HANDLE) {
            VkMappedMemoryRange range{};
            range.sType = VK_STRUCTURE_TYPE_MAPPED_MEMORY_RANGE;
            range.memory = b.memory;
            range.offset = 0;
            range.size = VK_WHOLE_SIZE;
            vk.vkInvalidateMappedMemoryRanges(device, 1, &range);
        }
    }

    void destroyImage(GpuImage& img) {
        if (!device) return;
        if (img.view != VK_NULL_HANDLE) {
            vk.vkDestroyImageView(device, img.view, nullptr);
        }
        if (img.image != VK_NULL_HANDLE) {
            vk.vkDestroyImage(device, img.image, nullptr);
        }
        if (img.memory != VK_NULL_HANDLE) {
            vk.vkFreeMemory(device, img.memory, nullptr);
        }
        img = GpuImage{};
    }

    bool createStorageImageRgba16f(uint32_t w, uint32_t h, GpuImage& out, std::string* err,
                                   VkFormat format = VK_FORMAT_R16G16B16A16_SFLOAT) {
        destroyImage(out);

        VkImageCreateInfo ici{};
        ici.sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO;
        ici.imageType = VK_IMAGE_TYPE_2D;
        ici.format = format;
        ici.extent = {w, h, 1u};
        ici.mipLevels = 1;
        ici.arrayLayers = 1;
        ici.samples = VK_SAMPLE_COUNT_1_BIT;
        ici.tiling = VK_IMAGE_TILING_OPTIMAL;
        ici.usage = VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;
        ici.sharingMode = VK_SHARING_MODE_EXCLUSIVE;
        ici.initialLayout = VK_IMAGE_LAYOUT_UNDEFINED;

        if (vk.vkCreateImage(device, &ici, nullptr, &out.image) != VK_SUCCESS) {
            if (err) *err = "vkCreateImage (RGBA16F) failed";
            return false;
        }

        VkMemoryRequirements req{};
        vk.vkGetImageMemoryRequirements(device, out.image, &req);

        uint32_t memType = findMemoryType(
            req.memoryTypeBits,
            VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT,
            VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
        if (memType == UINT32_MAX) {
            memType = findMemoryType(req.memoryTypeBits, 0, 0);
        }
        if (memType == UINT32_MAX) {
            destroyImage(out);
            if (err) *err = "No suitable device memory type for RGBA16F storage image";
            return false;
        }

        VkMemoryAllocateInfo mai{};
        mai.sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO;
        mai.allocationSize = req.size;
        mai.memoryTypeIndex = memType;

        if (vk.vkAllocateMemory(device, &mai, nullptr, &out.memory) != VK_SUCCESS) {
            destroyImage(out);
            if (err) *err = "vkAllocateMemory failed for RGBA16F image";
            return false;
        }

        if (vk.vkBindImageMemory(device, out.image, out.memory, 0) != VK_SUCCESS) {
            destroyImage(out);
            if (err) *err = "vkBindImageMemory failed";
            return false;
        }

        VkImageViewCreateInfo vci{};
        vci.sType = VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO;
        vci.image = out.image;
        vci.viewType = VK_IMAGE_VIEW_TYPE_2D;
        vci.format = format;
        vci.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};

        if (vk.vkCreateImageView(device, &vci, nullptr, &out.view) != VK_SUCCESS) {
            destroyImage(out);
            if (err) *err = "vkCreateImageView failed";
            return false;
        }

        out.width = w;
        out.height = h;
        return true;
    }

    bool transitionImagesToGeneral(const std::vector<VkImage>& images, std::string* err) {
        if (images.empty()) return true;

        std::atomic<bool> noCancel{false};
        vk::ScopedQueueSlice slice(scheduler, GpuPriority::FOREGROUND_DARKROOM, noCancel);
        if (!slice.acquired()) return false;

        vk.vkResetFences(device, 1, &fence);
        vk.vkResetCommandBuffer(cmdBuf, 0);

        VkCommandBufferBeginInfo bi{};
        bi.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO;
        bi.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
        vk.vkBeginCommandBuffer(cmdBuf, &bi);

        std::vector<VkImageMemoryBarrier> barriers(images.size());
        for (size_t i = 0; i < images.size(); ++i) {
            barriers[i].sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
            barriers[i].srcAccessMask = 0;
            barriers[i].dstAccessMask = VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT;
            barriers[i].oldLayout = VK_IMAGE_LAYOUT_UNDEFINED;
            barriers[i].newLayout = VK_IMAGE_LAYOUT_GENERAL;
            barriers[i].srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
            barriers[i].dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
            barriers[i].image = images[i];
            barriers[i].subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
        }

        vk.vkCmdPipelineBarrier(
            cmdBuf,
            VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
            VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
            0, 0, nullptr, 0, nullptr,
            static_cast<uint32_t>(barriers.size()), barriers.data());

        vk.vkEndCommandBuffer(cmdBuf);

        VkSubmitInfo si{};
        si.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO;
        si.commandBufferCount = 1;
        si.pCommandBuffers = &cmdBuf;
        if (vk.vkQueueSubmit(computeQueue, 1, &si, fence) != VK_SUCCESS) {
            if (err) *err = "vkQueueSubmit failed for image layout transition";
            return false;
        }
        if (vk.vkWaitForFences(device, 1, &fence, VK_TRUE, 5'000'000'000ULL) != VK_SUCCESS) {
            if (vk.vkQueueWaitIdle) {
                vk.vkQueueWaitIdle(computeQueue);
            }
            if (err) *err = "vkWaitForFences failed for image layout transition";
            return false;
        }
        return true;
    }

    bool createComputePipeline(
        const char* name,
        const uint32_t* spvCode,
        size_t spvBytes,
        VkDescriptorSetLayout dsl,
        uint32_t pushConstantBytes,
        VkPipelineLayout& outLayout,
        VkPipeline& outPipe,
        std::string* err) {

        VkShaderModuleCreateInfo smci{};
        smci.sType = VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO;
        smci.codeSize = spvBytes;
        smci.pCode = spvCode;

        VkShaderModule shaderModule = VK_NULL_HANDLE;
        const VkResult smr = vk.vkCreateShaderModule(device, &smci, nullptr, &shaderModule);
        if (smr != VK_SUCCESS) {
            if (err) *err = std::string("vkCreateShaderModule failed for ") + name + " (VkResult=" + std::to_string(static_cast<int>(smr)) + ")";
            return false;
        }

        VkPushConstantRange pcr{};
        pcr.stageFlags = VK_SHADER_STAGE_COMPUTE_BIT;
        pcr.offset = 0;
        pcr.size = pushConstantBytes;

        VkPipelineLayoutCreateInfo plci{};
        plci.sType = VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO;
        plci.setLayoutCount = 1;
        plci.pSetLayouts = &dsl;
        plci.pushConstantRangeCount = pushConstantBytes > 0 ? 1u : 0u;
        plci.pPushConstantRanges = pushConstantBytes > 0 ? &pcr : nullptr;

        if (vk.vkCreatePipelineLayout(device, &plci, nullptr, &outLayout) != VK_SUCCESS) {
            vk.vkDestroyShaderModule(device, shaderModule, nullptr);
            if (err) *err = std::string("vkCreatePipelineLayout failed for ") + name;
            return false;
        }

        VkComputePipelineCreateInfo cpci{};
        cpci.sType = VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO;
        cpci.stage.sType = VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO;
        cpci.stage.stage = VK_SHADER_STAGE_COMPUTE_BIT;
        cpci.stage.module = shaderModule;
        cpci.stage.pName = "main";
        cpci.layout = outLayout;

        const VkResult vr = vk.vkCreateComputePipelines(device, VK_NULL_HANDLE, 1, &cpci, nullptr, &outPipe);
        vk.vkDestroyShaderModule(device, shaderModule, nullptr);
        if (vr != VK_SUCCESS) {
            if (err) *err = std::string("vkCreateComputePipelines failed for ") + name + " (VkResult=" + std::to_string(static_cast<int>(vr)) + ")";
            return false;
        }
        return true;
    }

    VkDescriptorSetLayout createDsl(const std::vector<VkDescriptorSetLayoutBinding>& bindings) {
        VkDescriptorSetLayoutCreateInfo ci{};
        ci.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO;
        ci.bindingCount = static_cast<uint32_t>(bindings.size());
        ci.pBindings = bindings.data();
        VkDescriptorSetLayout dsl = VK_NULL_HANDLE;
        if (vk.vkCreateDescriptorSetLayout(device, &ci, nullptr, &dsl) != VK_SUCCESS) {
            return VK_NULL_HANDLE;
        }
        return dsl;
    }

    VkDescriptorSet allocDescSet(VkDescriptorSetLayout dsl) {
        VkDescriptorSetAllocateInfo ai{};
        ai.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO;
        ai.descriptorPool = descPool;
        ai.descriptorSetCount = 1;
        ai.pSetLayouts = &dsl;
        VkDescriptorSet ds = VK_NULL_HANDLE;
        if (vk.vkAllocateDescriptorSets(device, &ai, &ds) != VK_SUCCESS) {
            return VK_NULL_HANDLE;
        }
        return ds;
    }

    // Helper: submit a single command buffer with GPU timestamping (slots 0 & 1)
    bool submitTimedCommands(
        GpuPriority priority,
        const std::function<void(VkCommandBuffer)>& recordFn,
        float& outGpuMs,
        std::string* err) {

        vk::ScopedQueueSlice slice(scheduler, priority, cancelRequested);
        if (!slice.acquired()) {
            return false;
        }

        const auto wallStart = std::chrono::steady_clock::now();

        vk.vkResetFences(device, 1, &fence);
        vk.vkResetCommandBuffer(cmdBuf, 0);

        VkCommandBufferBeginInfo bi{};
        bi.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO;
        bi.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
        if (vk.vkBeginCommandBuffer(cmdBuf, &bi) != VK_SUCCESS) {
            if (err) *err = "vkBeginCommandBuffer failed";
            return false;
        }

        if (timestampsSupported && queryPool != VK_NULL_HANDLE) {
            vk.vkCmdResetQueryPool(cmdBuf, queryPool, 0, 2);
            vk.vkCmdWriteTimestamp(cmdBuf, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, queryPool, 0);
        }

        recordFn(cmdBuf);

        if (timestampsSupported && queryPool != VK_NULL_HANDLE) {
            vk.vkCmdWriteTimestamp(cmdBuf, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, queryPool, 1);
        }

        if (vk.vkEndCommandBuffer(cmdBuf) != VK_SUCCESS) {
            if (err) *err = "vkEndCommandBuffer failed";
            return false;
        }

        VkSubmitInfo si{};
        si.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO;
        si.commandBufferCount = 1;
        si.pCommandBuffers = &cmdBuf;

        if (vk.vkQueueSubmit(computeQueue, 1, &si, fence) != VK_SUCCESS) {
            if (err) *err = "vkQueueSubmit failed";
            return false;
        }
        if (vk.vkWaitForFences(device, 1, &fence, VK_TRUE, 10'000'000'000ULL) != VK_SUCCESS) {
            if (vk.vkQueueWaitIdle) {
                vk.vkQueueWaitIdle(computeQueue);
            }
            if (err) *err = "vkWaitForFences timed out";
            return false;
        }

        const auto wallEnd = std::chrono::steady_clock::now();
        outGpuMs = std::chrono::duration<float, std::milli>(wallEnd - wallStart).count();

        if (timestampsSupported && queryPool != VK_NULL_HANDLE && timestampPeriodNs > 0.0f) {
            uint64_t ts[2] = {0, 0};
            const VkResult qr = vk.vkGetQueryPoolResults(
                device, queryPool, 0, 2, sizeof(ts), ts, sizeof(uint64_t),
                VK_QUERY_RESULT_64_BIT | VK_QUERY_RESULT_WAIT_BIT);
            if (qr == VK_SUCCESS && ts[1] >= ts[0]) {
                outGpuMs = static_cast<float>(ts[1] - ts[0]) * timestampPeriodNs * 1e-6f;
            }
        }
        return true;
    }

    // -------------------------------------------------------------------------
    // Descriptor Set Updates
    // -------------------------------------------------------------------------
    void updateDemosaicDescriptorSet() {
        VkDescriptorBufferInfo rawInfo{rawPixelBuf.buffer, 0, VK_WHOLE_SIZE};
        VkDescriptorBufferInfo gmDescInfo{gainMapDescBuf.buffer, 0, VK_WHOLE_SIZE};
        VkDescriptorBufferInfo gmDataInfo{gainMapDataBuf.buffer, 0, VK_WHOLE_SIZE};
        VkDescriptorImageInfo outImgInfo{VK_NULL_HANDLE, pass1FullImg.view, VK_IMAGE_LAYOUT_GENERAL};
        VkDescriptorBufferInfo uboInfo{pass1Ubo.buffer, 0, sizeof(Pass1ParamsUboData)};

        VkWriteDescriptorSet writes[5]{};
        writes[0] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, demosaicDs, 0, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, nullptr, &rawInfo, nullptr};
        writes[1] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, demosaicDs, 1, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, nullptr, &gmDescInfo, nullptr};
        writes[2] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, demosaicDs, 2, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, nullptr, &gmDataInfo, nullptr};
        writes[3] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, demosaicDs, 3, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &outImgInfo, nullptr, nullptr};
        writes[4] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, demosaicDs, 4, 0, 1, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, nullptr, &uboInfo, nullptr};
        vk.vkUpdateDescriptorSets(device, 5, writes, 0, nullptr);
    }

    void updateHalationDescriptorSets() {
        if (pass1WorkImg.view == VK_NULL_HANDLE || pass2TempImg.view == VK_NULL_HANDLE ||
            pass2OutImg.view == VK_NULL_HANDLE) {
            return;
        }
        VkDescriptorBufferInfo stockInfo{stockUbo.buffer, 0, sizeof(FilmStockUBO)};
        {
            VkDescriptorImageInfo sceneInfo{VK_NULL_HANDLE, pass1WorkImg.view, VK_IMAGE_LAYOUT_GENERAL};
            VkDescriptorImageInfo outInfo{VK_NULL_HANDLE, pass2TempImg.view, VK_IMAGE_LAYOUT_GENERAL};
            VkWriteDescriptorSet w[4]{};
            w[0] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, halationHDs, 0, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &sceneInfo, nullptr, nullptr};
            w[1] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, halationHDs, 1, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &sceneInfo, nullptr, nullptr};
            w[2] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, halationHDs, 2, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &outInfo, nullptr, nullptr};
            w[3] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, halationHDs, 3, 0, 1, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, nullptr, &stockInfo, nullptr};
            vk.vkUpdateDescriptorSets(device, 4, w, 0, nullptr);
        }
        {
            VkDescriptorImageInfo sceneInfo{VK_NULL_HANDLE, pass1WorkImg.view, VK_IMAGE_LAYOUT_GENERAL};
            VkDescriptorImageInfo tmpInfo{VK_NULL_HANDLE, pass2TempImg.view, VK_IMAGE_LAYOUT_GENERAL};
            VkDescriptorImageInfo outInfo{VK_NULL_HANDLE, pass2OutImg.view, VK_IMAGE_LAYOUT_GENERAL};
            VkWriteDescriptorSet w[4]{};
            w[0] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, halationVDs, 0, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &sceneInfo, nullptr, nullptr};
            w[1] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, halationVDs, 1, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &tmpInfo, nullptr, nullptr};
            w[2] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, halationVDs, 2, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &outInfo, nullptr, nullptr};
            w[3] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, halationVDs, 3, 0, 1, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, nullptr, &stockInfo, nullptr};
            vk.vkUpdateDescriptorSets(device, 4, w, 0, nullptr);
        }
    }

    void updateDirDescriptorSets() {
        if (pass3RawImg.view == VK_NULL_HANDLE || pass2TempImg.view == VK_NULL_HANDLE ||
            pass3OutImg.view == VK_NULL_HANDLE) {
            return;
        }
        VkDescriptorBufferInfo stockInfo{stockUbo.buffer, 0, sizeof(FilmStockUBO)};
        {
            VkDescriptorImageInfo rawInfo{VK_NULL_HANDLE, pass3RawImg.view, VK_IMAGE_LAYOUT_GENERAL};
            VkDescriptorImageInfo outInfo{VK_NULL_HANDLE, pass2TempImg.view, VK_IMAGE_LAYOUT_GENERAL};
            VkWriteDescriptorSet w[4]{};
            w[0] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, dirHDs, 0, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &rawInfo, nullptr, nullptr};
            w[1] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, dirHDs, 1, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &rawInfo, nullptr, nullptr};
            w[2] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, dirHDs, 2, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &outInfo, nullptr, nullptr};
            w[3] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, dirHDs, 3, 0, 1, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, nullptr, &stockInfo, nullptr};
            vk.vkUpdateDescriptorSets(device, 4, w, 0, nullptr);
        }
        {
            VkDescriptorImageInfo rawInfo{VK_NULL_HANDLE, pass3RawImg.view, VK_IMAGE_LAYOUT_GENERAL};
            VkDescriptorImageInfo tmpInfo{VK_NULL_HANDLE, pass2TempImg.view, VK_IMAGE_LAYOUT_GENERAL};
            VkDescriptorImageInfo outInfo{VK_NULL_HANDLE, pass3OutImg.view, VK_IMAGE_LAYOUT_GENERAL};
            VkWriteDescriptorSet w[4]{};
            w[0] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, dirVDs, 0, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &rawInfo, nullptr, nullptr};
            w[1] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, dirVDs, 1, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &tmpInfo, nullptr, nullptr};
            w[2] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, dirVDs, 2, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &outInfo, nullptr, nullptr};
            w[3] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, dirVDs, 3, 0, 1, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, nullptr, &stockInfo, nullptr};
            vk.vkUpdateDescriptorSets(device, 4, w, 0, nullptr);
        }
    }

    void updatePass3RawDescriptorSets() {
        if (pass2OutImg.view == VK_NULL_HANDLE || pass3RawImg.view == VK_NULL_HANDLE) {
            return;
        }
        VkDescriptorBufferInfo stockInfo{stockUbo.buffer, 0, sizeof(FilmStockUBO)};
        {
            VkDescriptorImageInfo inInfo{VK_NULL_HANDLE, pass2OutImg.view, VK_IMAGE_LAYOUT_GENERAL};
            VkDescriptorImageInfo outInfo{VK_NULL_HANDLE, pass3RawImg.view, VK_IMAGE_LAYOUT_GENERAL};
            VkWriteDescriptorSet w[3]{};
            w[0] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, emulsionDs, 0, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &inInfo, nullptr, nullptr};
            w[1] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, emulsionDs, 1, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &outInfo, nullptr, nullptr};
            w[2] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, emulsionDs, 2, 0, 1, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, nullptr, &stockInfo, nullptr};
            vk.vkUpdateDescriptorSets(device, 3, w, 0, nullptr);
        }
        updateOutputPreviewDescriptorSet();
        updateDirDescriptorSets();
    }

    void updateMcDescriptorSet() {
        if (pass2OutImg.view == VK_NULL_HANDLE || pass3AccumImg.view == VK_NULL_HANDLE ||
            pass3RawImg.view == VK_NULL_HANDLE) {
            return;
        }
        VkDescriptorBufferInfo stockInfo{stockUbo.buffer, 0, sizeof(FilmStockUBO)};
        VkDescriptorImageInfo inInfo{VK_NULL_HANDLE, pass2OutImg.view, VK_IMAGE_LAYOUT_GENERAL};
        VkDescriptorImageInfo accInfo{VK_NULL_HANDLE, pass3AccumImg.view, VK_IMAGE_LAYOUT_GENERAL};
        VkDescriptorImageInfo outInfo{VK_NULL_HANDLE, pass3RawImg.view, VK_IMAGE_LAYOUT_GENERAL};
        VkWriteDescriptorSet w[4]{};
        w[0] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, mcDs, 0, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &inInfo, nullptr, nullptr};
        w[1] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, mcDs, 1, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &accInfo, nullptr, nullptr};
        w[2] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, mcDs, 2, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &outInfo, nullptr, nullptr};
        w[3] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, mcDs, 3, 0, 1, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, nullptr, &stockInfo, nullptr};
        vk.vkUpdateDescriptorSets(device, 4, w, 0, nullptr);
    }

    void updateOutputPreviewDescriptorSet() {
        if (pass1WorkImg.view == VK_NULL_HANDLE || pass2OutImg.view == VK_NULL_HANDLE ||
            pass3RawImg.view == VK_NULL_HANDLE || rgbaOutBuf.buffer == VK_NULL_HANDLE) {
            return;
        }
        VkDescriptorBufferInfo stockInfo{stockUbo.buffer, 0, sizeof(FilmStockUBO)};
        VkDescriptorImageInfo p1Info{VK_NULL_HANDLE, pass1WorkImg.view, VK_IMAGE_LAYOUT_GENERAL};
        VkDescriptorImageInfo p2Info{VK_NULL_HANDLE, pass2OutImg.view, VK_IMAGE_LAYOUT_GENERAL};
        VkDescriptorImageInfo p3Info{VK_NULL_HANDLE, pass3RawImg.view, VK_IMAGE_LAYOUT_GENERAL};
        VkDescriptorBufferInfo rgbaInfo{rgbaOutBuf.buffer, 0, VK_WHOLE_SIZE};
        VkDescriptorBufferInfo yInfo{p010YOutBuf.buffer, 0, VK_WHOLE_SIZE};
        VkDescriptorBufferInfo uvInfo{p010UVOutBuf.buffer, 0, VK_WHOLE_SIZE};
        VkWriteDescriptorSet w[7]{};
        w[0] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, outputPreviewDs, 0, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &p1Info, nullptr, nullptr};
        w[1] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, outputPreviewDs, 1, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &p2Info, nullptr, nullptr};
        w[2] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, outputPreviewDs, 2, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &p3Info, nullptr, nullptr};
        w[3] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, outputPreviewDs, 3, 0, 1, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, nullptr, &stockInfo, nullptr};
        w[4] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, outputPreviewDs, 4, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, nullptr, &rgbaInfo, nullptr};
        w[5] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, outputPreviewDs, 5, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, nullptr, &yInfo, nullptr};
        w[6] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, outputPreviewDs, 6, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, nullptr, &uvInfo, nullptr};
        vk.vkUpdateDescriptorSets(device, 7, w, 0, nullptr);
    }

    bool ensurePass2TempImage(std::string* err) {
        if (pass2TempImg.view != VK_NULL_HANDLE &&
            pass2TempImg.width == workWidth && pass2TempImg.height == workHeight) {
            return true;
        }
        GpuImage tmp{};
        if (!createStorageImageRgba16f(workWidth, workHeight, tmp, err)) {
            return false;
        }
        if (!transitionImagesToGeneral({tmp.image}, err)) {
            destroyImage(tmp);
            return false;
        }
        destroyImage(pass2TempImg);
        pass2TempImg = tmp;
        updateHalationDescriptorSets();
        updateDirDescriptorSets();
        return true;
    }

    bool ensurePass3RawImage(std::string* err) {
        if (pass3RawImg.view != VK_NULL_HANDLE &&
            pass3RawImg.width == workWidth && pass3RawImg.height == workHeight) {
            return true;
        }
        GpuImage tmp{};
        if (!createStorageImageRgba16f(workWidth, workHeight, tmp, err)) {
            return false;
        }
        if (!transitionImagesToGeneral({tmp.image}, err)) {
            destroyImage(tmp);
            return false;
        }
        destroyImage(pass3RawImg);
        pass3RawImg = tmp;
        updatePass3RawDescriptorSets();
        updateMcDescriptorSet();
        return true;
    }

    bool ensurePass3AccumImage(std::string* err) {
        if (pass3AccumImg.view != VK_NULL_HANDLE &&
            pass3AccumImg.width == workWidth && pass3AccumImg.height == workHeight) {
            return true;
        }
        GpuImage tmp{};
        if (!createStorageImageRgba16f(workWidth, workHeight, tmp, err, VK_FORMAT_R32G32B32A32_SFLOAT)) {
            return false;
        }
        if (!transitionImagesToGeneral({tmp.image}, err)) {
            destroyImage(tmp);
            return false;
        }
        destroyImage(pass3AccumImg);
        pass3AccumImg = tmp;
        updateMcDescriptorSet();
        return true;
    }

    void updateWorkingDescriptorSets() {
        if (pass1FullImg.view == VK_NULL_HANDLE || pass1WorkImg.view == VK_NULL_HANDLE ||
            pass2OutImg.view == VK_NULL_HANDLE || pass3OutImg.view == VK_NULL_HANDLE) {
            return;
        }

        // Downsample: full -> work
        {
            VkDescriptorImageInfo srcInfo{VK_NULL_HANDLE, pass1FullImg.view, VK_IMAGE_LAYOUT_GENERAL};
            VkDescriptorImageInfo dstInfo{VK_NULL_HANDLE, pass1WorkImg.view, VK_IMAGE_LAYOUT_GENERAL};
            VkWriteDescriptorSet w[2]{};
            w[0] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, downsampleDs, 0, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &srcInfo, nullptr, nullptr};
            w[1] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, downsampleDs, 1, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &dstInfo, nullptr, nullptr};
            vk.vkUpdateDescriptorSets(device, 2, w, 0, nullptr);
        }

        VkDescriptorBufferInfo stockInfo{stockUbo.buffer, 0, sizeof(FilmStockUBO)};

        // 3D Grain Microscope Slab Sampler descriptor set: in=pass2Out, stockUbo, statsBuf, crystalBuf
        {
            VkDescriptorImageInfo inInfo{VK_NULL_HANDLE, pass2OutImg.view, VK_IMAGE_LAYOUT_GENERAL};
            VkDescriptorBufferInfo statsInfo{microscopeStatsBuf.buffer, 0, VK_WHOLE_SIZE};
            VkDescriptorBufferInfo crystInfo{microscopeCrystalBuf.buffer, 0, VK_WHOLE_SIZE};
            VkWriteDescriptorSet w[4]{};
            w[0] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, microscopeDs, 0, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &inInfo, nullptr, nullptr};
            w[1] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, microscopeDs, 1, 0, 1, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, nullptr, &stockInfo, nullptr};
            w[2] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, microscopeDs, 2, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, nullptr, &statsInfo, nullptr};
            w[3] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, microscopeDs, 3, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, nullptr, &crystInfo, nullptr};
            vk.vkUpdateDescriptorSets(device, 4, w, 0, nullptr);
        }

        // Pass 4 Final Output descriptor set (reads pass1Work, pass2Out, pass3Out)
        {
            VkDescriptorImageInfo p1Info{VK_NULL_HANDLE, pass1WorkImg.view, VK_IMAGE_LAYOUT_GENERAL};
            VkDescriptorImageInfo p2Info{VK_NULL_HANDLE, pass2OutImg.view, VK_IMAGE_LAYOUT_GENERAL};
            VkDescriptorImageInfo p3Info{VK_NULL_HANDLE, pass3OutImg.view, VK_IMAGE_LAYOUT_GENERAL};
            VkDescriptorBufferInfo rgbaInfo{rgbaOutBuf.buffer, 0, VK_WHOLE_SIZE};
            VkDescriptorBufferInfo yInfo{p010YOutBuf.buffer, 0, VK_WHOLE_SIZE};
            VkDescriptorBufferInfo uvInfo{p010UVOutBuf.buffer, 0, VK_WHOLE_SIZE};
            VkWriteDescriptorSet w[7]{};
            w[0] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, outputDs, 0, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &p1Info, nullptr, nullptr};
            w[1] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, outputDs, 1, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &p2Info, nullptr, nullptr};
            w[2] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, outputDs, 2, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &p3Info, nullptr, nullptr};
            w[3] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, outputDs, 3, 0, 1, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, nullptr, &stockInfo, nullptr};
            w[4] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, outputDs, 4, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, nullptr, &rgbaInfo, nullptr};
            w[5] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, outputDs, 5, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, nullptr, &yInfo, nullptr};
            w[6] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, outputDs, 6, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, nullptr, &uvInfo, nullptr};
            vk.vkUpdateDescriptorSets(device, 7, w, 0, nullptr);
        }

        updateHalationDescriptorSets();
        updatePass3RawDescriptorSets();
        updateMcDescriptorSet();

        if (glareBaseW > 0u && glareBaseH > 0u) {
            updateLensGlareDescriptorSets();
        }
    }

    void updateLensGlareDescriptorSets() {
        if (pass1FullImg.view == VK_NULL_HANDLE || pass1WorkImg.view == VK_NULL_HANDLE ||
            glareMipImg[0].view == VK_NULL_HANDLE || glareUpImg[0].view == VK_NULL_HANDLE) {
            return;
        }
        VkDescriptorBufferInfo lensInfo{lensUbo.buffer, 0, sizeof(LensOpticsUboData)};

        // Pass 1.5A Lens Core descriptor set (sampled uPass1Full + sampled glareUpImg[0] -> pass1WorkImg)
        {
            VkDescriptorImageInfo fullInfo{linearSampler, pass1FullImg.view, VK_IMAGE_LAYOUT_GENERAL};
            VkDescriptorImageInfo workInfo{VK_NULL_HANDLE, pass1WorkImg.view, VK_IMAGE_LAYOUT_GENERAL};
            VkDescriptorImageInfo glareInfo{linearSampler, glareUpImg[0].view, VK_IMAGE_LAYOUT_GENERAL};
            VkWriteDescriptorSet w[4]{};
            w[0] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, lensCoreToWorkDs, 0, 0, 1, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, &fullInfo, nullptr, nullptr};
            w[1] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, lensCoreToWorkDs, 1, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &workInfo, nullptr, nullptr};
            w[2] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, lensCoreToWorkDs, 2, 0, 1, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, nullptr, &lensInfo, nullptr};
            w[3] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, lensCoreToWorkDs, 3, 0, 1, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, &glareInfo, nullptr, nullptr};
            vk.vkUpdateDescriptorSets(device, 4, w, 0, nullptr);
        }

        // Pass 1.5C Lens Ghosts descriptor set (sampled uPass1Full -> composites ghosts into quarter-res glareUpImg[0])
        {
            VkDescriptorImageInfo fullInfo{linearSampler, pass1FullImg.view, VK_IMAGE_LAYOUT_GENERAL};
            VkDescriptorImageInfo glareUpInfo{VK_NULL_HANDLE, glareUpImg[0].view, VK_IMAGE_LAYOUT_GENERAL};
            VkDescriptorBufferInfo gridInfo{lensEmitterGridBuf.buffer, 0, VK_WHOLE_SIZE};
            VkDescriptorBufferInfo topInfo{lensTopEmitterBuf.buffer, 0, VK_WHOLE_SIZE};
            VkWriteDescriptorSet w[5]{};
            w[0] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, lensGhostsDs, 0, 0, 1, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, &fullInfo, nullptr, nullptr};
            w[1] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, lensGhostsDs, 1, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &glareUpInfo, nullptr, nullptr};
            w[2] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, lensGhostsDs, 2, 0, 1, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, nullptr, &lensInfo, nullptr};
            w[3] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, lensGhostsDs, 3, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, nullptr, &gridInfo, nullptr};
            w[4] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, lensGhostsDs, 4, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, nullptr, &topInfo, nullptr};
            vk.vkUpdateDescriptorSets(device, 5, w, 0, nullptr);
        }

        auto bindGlare = [&](VkDescriptorSet ds, VkImageView src0, VkImageView src1, VkImageView dst) {
            VkDescriptorImageInfo s0{linearSampler, src0, VK_IMAGE_LAYOUT_GENERAL};
            VkDescriptorImageInfo s1{VK_NULL_HANDLE, src1, VK_IMAGE_LAYOUT_GENERAL};
            VkDescriptorImageInfo d0{VK_NULL_HANDLE, dst, VK_IMAGE_LAYOUT_GENERAL};
            VkWriteDescriptorSet w[4]{};
            w[0] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, ds, 0, 0, 1, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, &s0, nullptr, nullptr};
            w[1] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, ds, 1, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &s1, nullptr, nullptr};
            w[2] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, ds, 2, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, &d0, nullptr, nullptr};
            w[3] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, ds, 3, 0, 1, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, nullptr, &lensInfo, nullptr};
            vk.vkUpdateDescriptorSets(device, 4, w, 0, nullptr);
        };

        bindGlare(lensGlareExtractDs, pass1FullImg.view, pass1FullImg.view, glareMipImg[0].view);
        for (size_t k = 0; k < 4; ++k) {
            bindGlare(lensGlareDownDs[k], glareMipImg[k].view, glareMipImg[k].view, glareMipImg[k + 1].view);
        }
        bindGlare(lensGlareUpDs[3], glareMipImg[4].view, glareMipImg[3].view, glareUpImg[3].view);
        bindGlare(lensGlareUpDs[2], glareUpImg[3].view, glareMipImg[2].view, glareUpImg[2].view);
        bindGlare(lensGlareUpDs[1], glareUpImg[2].view, glareMipImg[1].view, glareUpImg[1].view);
        bindGlare(lensGlareUpDs[0], glareUpImg[1].view, glareMipImg[0].view, glareUpImg[0].view);
    }

    bool ensureLensGlareResources(uint32_t cropW, uint32_t cropH, std::string* err) {
        // Consistent fixed 480 px long edge across PROXY_2MP, FULL_RES, and ROI_TILE_1TO1
        // so Dual-Kawase spherical glow & veiling glare angular radii match identically!
        constexpr uint32_t kFixedGlareLongEdge = 480u;
        uint32_t baseW = kFixedGlareLongEdge;
        uint32_t baseH = kFixedGlareLongEdge;
        if (cropW >= cropH) {
            baseW = kFixedGlareLongEdge;
            baseH = std::clamp(
                static_cast<uint32_t>(std::round(static_cast<double>(kFixedGlareLongEdge) * cropH / std::max(cropW, 1u))) & ~1u,
                32u, kFixedGlareLongEdge);
        } else {
            baseH = kFixedGlareLongEdge;
            baseW = std::clamp(
                static_cast<uint32_t>(std::round(static_cast<double>(kFixedGlareLongEdge) * cropW / std::max(cropH, 1u))) & ~1u,
                32u, kFixedGlareLongEdge);
        }

        if (glareBaseW == baseW && glareBaseH == baseH && glareMipImg[0].view != VK_NULL_HANDLE) {
            return true;
        }

        // Atomic temporary allocation: swap only after all 9 images create & transition cleanly
        std::array<GpuImage, 5> newMips{};
        std::array<GpuImage, 4> newUps{};
        auto cleanupTemps = [&]() {
            for (auto& img : newMips) destroyImage(img);
            for (auto& img : newUps) destroyImage(img);
        };

        std::vector<VkImage> toTransition;
        uint32_t mw = baseW;
        uint32_t mh = baseH;
        for (size_t k = 0; k < 5; ++k) {
            if (!createStorageImageRgba16f(mw, mh, newMips[k], err)) {
                cleanupTemps();
                return false;
            }
            toTransition.push_back(newMips[k].image);
            if (k < 4) {
                if (!createStorageImageRgba16f(mw, mh, newUps[k], err)) {
                    cleanupTemps();
                    return false;
                }
                toTransition.push_back(newUps[k].image);
            }
            mw = std::max(4u, mw / 2u);
            mh = std::max(4u, mh / 2u);
        }
        if (!transitionImagesToGeneral(toTransition, err)) {
            cleanupTemps();
            return false;
        }
        for (auto& img : glareMipImg) destroyImage(img);
        for (auto& img : glareUpImg) destroyImage(img);
        glareMipImg = newMips;
        glareUpImg = newUps;
        glareBaseW = baseW;
        glareBaseH = baseH;
        updateLensGlareDescriptorSets();
        return true;
    }

    // Runs Pass 1.5A (lens_core) + Pass 1.5B (5-level Dual-Kawase glare) + Pass 1.5C (polygon ghosts)
    // in a single Vulkan command buffer submission with hardware VkQueryPool timing.
    bool runPass1_5Optics(
        const PreparedGeometry& geom,
        const DarkroomParams& params,
        GpuPriority priority,
        float& outPass1_5Ms,
        std::string* err) {

        float totalGlareW = 0.0f;
        const LensProfile& prof = getLensProfile(params.lensProfileId);
        const LensOpticsUboData ubo = buildLensOpticsUbo(params.lensProfileId, params.opticalStopF, totalGlareW);
        std::memcpy(lensUbo.mapped, &ubo, sizeof(ubo));
        flushBuffer(lensUbo);

        const bool runGhosts = (ubo.ghostMeta[0] > 0.5f);

        if (!ensureLensGlareResources(geom.cropW, geom.cropH, err)) {
            return false;
        }

        const float exposureScale = std::pow(2.0f, params.exposureEv);
        const bool isRoi = (params.renderScale == RenderScale::ROI_TILE_1TO1);

        // Compute real 24mm->35mm overscanned boxes clamped cleanly inside uPass1Full
        auto makeOverscanBox = [&](float factor, float& ox, float& oy, float& sx, float& sy) {
            const float cx = static_cast<float>(geom.cropOriginX) + 0.5f * static_cast<float>(geom.cropW);
            const float cy = static_cast<float>(geom.cropOriginY) + 0.5f * static_cast<float>(geom.cropH);
            const float wantW = std::min(static_cast<float>(geom.fullW), static_cast<float>(geom.cropW) * factor);
            const float wantH = std::min(static_cast<float>(geom.fullH), static_cast<float>(geom.cropH) * factor);
            ox = std::clamp(cx - 0.5f * wantW, 0.0f, std::max(0.0f, static_cast<float>(geom.fullW) - wantW));
            oy = std::clamp(cy - 0.5f * wantH, 0.0f, std::max(0.0f, static_cast<float>(geom.fullH) - wantH));
            sx = std::max(wantW, 1.0f);
            sy = std::max(wantH, 1.0f);
        };

        float glareOx = 0.f, glareOy = 0.f, glareSx = 1.f, glareSy = 1.f;
        makeOverscanBox(1.25f, glareOx, glareOy, glareSx, glareSy);

        float ghostOx = 0.f, ghostOy = 0.f, ghostSx = 1.f, ghostSy = 1.f;
        makeOverscanBox(1.35f, ghostOx, ghostOy, ghostSx, ghostSy);

        const float targetOriginX = static_cast<float>(geom.cropOriginX + (isRoi ? geom.roiX : 0u));
        const float targetOriginY = static_cast<float>(geom.cropOriginY + (isRoi ? geom.roiY : 0u));
        const float targetSpanX = static_cast<float>(isRoi ? geom.reqW : geom.cropW);
        const float targetSpanY = static_cast<float>(isRoi ? geom.reqH : geom.cropH);

        LensCorePushConstants corePc{};
        corePc.fullWidth = geom.fullW;
        corePc.fullHeight = geom.fullH;
        corePc.dstWidth = geom.reqW;
        corePc.dstHeight = geom.reqH;
        corePc.cropOriginX = geom.cropOriginX;
        corePc.cropOriginY = geom.cropOriginY;
        corePc.cropWidth = geom.cropW;
        corePc.cropHeight = geom.cropH;
        corePc.roiX = geom.roiX;
        corePc.roiY = geom.roiY;
        corePc.isRoiMode = isRoi ? 1u : 0u;
        corePc.exposureScale = exposureScale;
        corePc.glareUvMinX = (targetOriginX - glareOx) / glareSx;
        corePc.glareUvMinY = (targetOriginY - glareOy) / glareSy;
        corePc.glareUvSpanX = targetSpanX / glareSx;
        corePc.glareUvSpanY = targetSpanY / glareSy;
        corePc.totalGlareW = totalGlareW;
        // When cropFactor ~1.0 (full 24mm sensor), scale radial sampling inward by min(distRatio(1.0), 1.0)
        // so barrel-distorted retrofocus lenses (Super Speed / Nikkor-O) never clamp/smear sensor borders.
        const float clampedCrop = std::clamp(params.cropFactor, 1.0f, 4.0f);
        corePc.autoFitScale = (clampedCrop < 1.04f)
            ? std::min(prof.distortionLut[optics::kNumRadialSamples - 1u], 1.0f)
            : 1.0f;

        const float cropCenterX = static_cast<float>(geom.cropOriginX) + 0.5f * static_cast<float>(geom.cropW);
        const float cropCenterY = static_cast<float>(geom.cropOriginY) + 0.5f * static_cast<float>(geom.cropH);
        const float invHalfDiag = 1.0f / std::max(
            0.5f * std::hypot(static_cast<float>(geom.cropW), static_cast<float>(geom.cropH)), 1.0f);
        const float saFrac = (totalGlareW > 1e-5f)
            ? std::clamp(ubo.glareWeights4Meta[2] / totalGlareW, 0.0f, 1.0f)
            : 0.0f;

        auto imgBarrier = [&](VkCommandBuffer cb, VkImage img) {
            VkImageMemoryBarrier b{};
            b.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
            b.srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
            b.dstAccessMask = VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT;
            b.oldLayout = VK_IMAGE_LAYOUT_GENERAL;
            b.newLayout = VK_IMAGE_LAYOUT_GENERAL;
            b.srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
            b.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
            b.image = img;
            b.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
            vk.vkCmdPipelineBarrier(
                cb, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                0, 0, nullptr, 0, nullptr, 1, &b);
        };

        auto bufBarrier = [&](VkCommandBuffer cb, VkBuffer buf) {
            VkBufferMemoryBarrier bb{};
            bb.sType = VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER;
            bb.srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
            bb.dstAccessMask = VK_ACCESS_SHADER_READ_BIT;
            bb.srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
            bb.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
            bb.buffer = buf;
            bb.offset = 0;
            bb.size = VK_WHOLE_SIZE;
            vk.vkCmdPipelineBarrier(
                cb, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                0, 0, nullptr, 1, &bb, 0, nullptr);
        };

        return submitTimedCommands(
            priority,
            [&](VkCommandBuffer cb) {
                // --- Pass 1.5B: Quarter-Res 5-Level Dual-Kawase Spherical Glow & Veiling Glare Pyramid ---
                vk.vkCmdBindPipeline(cb, VK_PIPELINE_BIND_POINT_COMPUTE, lensGlarePipe);

                // Stage 0: Extract overscanned base -> glareMip[0]
                LensGlarePushConstants gPc{};
                gPc.srcWidth = geom.fullW;
                gPc.srcHeight = geom.fullH;
                gPc.dstWidth = glareMipImg[0].width;
                gPc.dstHeight = glareMipImg[0].height;
                gPc.stage = 0u;
                gPc.param0 = glareOx;
                gPc.param1 = glareOy;
                gPc.param2 = glareSx;
                gPc.param3 = glareSy;
                gPc.exposureScale = exposureScale;
                gPc.cropCenterX = cropCenterX;
                gPc.cropCenterY = cropCenterY;
                gPc.invHalfDiag = invHalfDiag;
                gPc.saFrac = saFrac;
                vk.vkCmdBindDescriptorSets(
                    cb, VK_PIPELINE_BIND_POINT_COMPUTE, lensGlarePl, 0, 1, &lensGlareExtractDs, 0, nullptr);
                vk.vkCmdPushConstants(cb, lensGlarePl, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(gPc), &gPc);
                vk.vkCmdDispatch(cb, divCeil(gPc.dstWidth, 16u), divCeil(gPc.dstHeight, 16u), 1u);
                imgBarrier(cb, glareMipImg[0].image);

                // Stage 1: 4 Dual-Kawase Downsamples (mip[0] -> mip[1..4])
                for (size_t k = 0; k < 4; ++k) {
                    LensGlarePushConstants dPc{};
                    dPc.srcWidth = glareMipImg[k].width;
                    dPc.srcHeight = glareMipImg[k].height;
                    dPc.dstWidth = glareMipImg[k + 1].width;
                    dPc.dstHeight = glareMipImg[k + 1].height;
                    dPc.stage = 1u;
                    vk.vkCmdBindDescriptorSets(
                        cb, VK_PIPELINE_BIND_POINT_COMPUTE, lensGlarePl, 0, 1, &lensGlareDownDs[k], 0, nullptr);
                    vk.vkCmdPushConstants(cb, lensGlarePl, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(dPc), &dPc);
                    vk.vkCmdDispatch(cb, divCeil(dPc.dstWidth, 16u), divCeil(dPc.dstHeight, 16u), 1u);
                    imgBarrier(cb, glareMipImg[k + 1].image);
                }

                // Stage 2: 4 Dual-Kawase Upsamples + Weighted Accumulation (mip[4] -> up[3..0])
                const float w[5] = {
                    ubo.glareWeights03[0], ubo.glareWeights03[1], ubo.glareWeights03[2],
                    ubo.glareWeights03[3], ubo.glareWeights4Meta[0]
                };
                for (int k = 3; k >= 0; --k) {
                    LensGlarePushConstants uPc{};
                    uPc.srcWidth = (k == 3) ? glareMipImg[4].width : glareUpImg[k + 1].width;
                    uPc.srcHeight = (k == 3) ? glareMipImg[4].height : glareUpImg[k + 1].height;
                    uPc.dstWidth = glareUpImg[k].width;
                    uPc.dstHeight = glareUpImg[k].height;
                    uPc.stage = 2u;
                    uPc.param0 = w[k];
                    uPc.param1 = (k == 3) ? w[4] : 1.0f;
                    vk.vkCmdBindDescriptorSets(
                        cb, VK_PIPELINE_BIND_POINT_COMPUTE, lensGlarePl, 0, 1, &lensGlareUpDs[k], 0, nullptr);
                    vk.vkCmdPushConstants(cb, lensGlarePl, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(uPc), &uPc);
                    vk.vkCmdDispatch(cb, divCeil(uPc.dstWidth, 16u), divCeil(uPc.dstHeight, 16u), 1u);
                    imgBarrier(cb, glareUpImg[k].image);
                }

                // --- Pass 1.5C: Overscanned 96x72 Bright-Emitter -> Two-Bounce Polygon Ghosts into glareUpImg[0] ---
                if (runGhosts) {
                    vk.vkCmdBindPipeline(cb, VK_PIPELINE_BIND_POINT_COMPUTE, lensGhostsPipe);
                    vk.vkCmdBindDescriptorSets(
                        cb, VK_PIPELINE_BIND_POINT_COMPUTE, lensGhostsPl, 0, 1, &lensGhostsDs, 0, nullptr);

                    LensGhostPushConstants ghPc{};
                    ghPc.fullWidth = geom.fullW;
                    ghPc.fullHeight = geom.fullH;
                    ghPc.dstWidth = glareUpImg[0].width;
                    ghPc.dstHeight = glareUpImg[0].height;
                    ghPc.cropOriginX = geom.cropOriginX;
                    ghPc.cropOriginY = geom.cropOriginY;
                    ghPc.cropWidth = geom.cropW;
                    ghPc.cropHeight = geom.cropH;
                    ghPc.roiX = geom.roiX;
                    ghPc.roiY = geom.roiY;
                    ghPc.isRoiMode = 0u;
                    ghPc.overscanOriginX = ghostOx;
                    ghPc.overscanOriginY = ghostOy;
                    ghPc.overscanSpanX = ghostSx;
                    ghPc.overscanSpanY = ghostSy;
                    ghPc.exposureScale = exposureScale;
                    ghPc.ghostThreshold = 1.55f;

                    // Stage 0: Extract 96x72 emitter grid from 1.35x overscan
                    ghPc.stage = 0u;
                    vk.vkCmdPushConstants(cb, lensGhostsPl, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(ghPc), &ghPc);
                    vk.vkCmdDispatch(cb, divCeil(kLensGhostGridW, 16u), divCeil(kLensGhostGridH, 16u), 1u);
                    bufBarrier(cb, lensEmitterGridBuf.buffer);

                    // Stage 1: Deterministic 32-zone bright emitter selection
                    ghPc.stage = 1u;
                    vk.vkCmdPushConstants(cb, lensGhostsPl, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(ghPc), &ghPc);
                    vk.vkCmdDispatch(cb, 1u, 1u, 1u);
                    bufBarrier(cb, lensTopEmitterBuf.buffer);

                    // Stage 2: Render polygon aperture ghosts into glareUpImg[0] using glare overscan coords
                    ghPc.stage = 2u;
                    ghPc.overscanOriginX = glareOx;
                    ghPc.overscanOriginY = glareOy;
                    ghPc.overscanSpanX = glareSx;
                    ghPc.overscanSpanY = glareSy;
                    vk.vkCmdPushConstants(cb, lensGhostsPl, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(ghPc), &ghPc);
                    vk.vkCmdDispatch(cb, divCeil(glareUpImg[0].width, 16u), divCeil(glareUpImg[0].height, 16u), 1u);
                    imgBarrier(cb, glareUpImg[0].image);
                }

                // --- Pass 1.5A: Single Full-Res Core Optics + Fused Glare/Ghost Composite -> pass1WorkImg ---
                vk.vkCmdBindPipeline(cb, VK_PIPELINE_BIND_POINT_COMPUTE, lensCorePipe);
                vk.vkCmdBindDescriptorSets(
                    cb, VK_PIPELINE_BIND_POINT_COMPUTE, lensCorePl, 0, 1, &lensCoreToWorkDs, 0, nullptr);
                vk.vkCmdPushConstants(
                    cb, lensCorePl, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(corePc), &corePc);
                vk.vkCmdDispatch(cb, divCeil(geom.reqW, 16u), divCeil(geom.reqH, 16u), 1u);
                imgBarrier(cb, pass1WorkImg.image);
            },
            outPass1_5Ms,
            err);
    }

    bool ensureWorkingResources(
        uint32_t reqW, uint32_t reqH,
        uint32_t outW, uint32_t outH,
        bool needP010, std::string* err) {

        const VkDeviceSize neededRgbaBytes = static_cast<VkDeviceSize>(outW) * outH * 4u;
        const uint32_t strideY = (reqW + 1u) & ~1u;
        const VkDeviceSize neededYBytes = needP010
            ? static_cast<VkDeviceSize>(strideY) * reqH * sizeof(uint16_t)
            : 64u;
        const VkDeviceSize neededUVBytes = needP010
            ? static_cast<VkDeviceSize>(strideY) * ((reqH + 1u) / 2u) * sizeof(uint16_t)
            : 64u;

        bool changed = false;
        if (workWidth != reqW || workHeight != reqH ||
            pass1WorkImg.view == VK_NULL_HANDLE ||
            pass2OutImg.view == VK_NULL_HANDLE ||
            pass3OutImg.view == VK_NULL_HANDLE) {

            // Atomic temporary allocation: swap only when all 3 persistent working images succeed.
            // pass2TempImg, pass3RawImg, and pass3AccumImg (200 MB RGBA32F) are allocated lazily
            // per-pass and released on large FULL_RES frames to cut peak VRAM by ~50%!
            GpuImage newP1Work{}, newP2Out{}, newP3Out{};
            auto cleanupTemps = [&]() {
                destroyImage(newP1Work);
                destroyImage(newP2Out);
                destroyImage(newP3Out);
            };
            if (!createStorageImageRgba16f(reqW, reqH, newP1Work, err) ||
                !createStorageImageRgba16f(reqW, reqH, newP2Out, err) ||
                !createStorageImageRgba16f(reqW, reqH, newP3Out, err)) {
                cleanupTemps();
                return false;
            }
            if (!transitionImagesToGeneral({newP1Work.image, newP2Out.image, newP3Out.image}, err)) {
                cleanupTemps();
                return false;
            }

            destroyImage(pass1WorkImg);
            destroyImage(pass2TempImg);
            destroyImage(pass2OutImg);
            destroyImage(pass3AccumImg);
            destroyImage(pass3RawImg);
            destroyImage(pass3OutImg);

            pass1WorkImg = newP1Work;
            pass2OutImg = newP2Out;
            pass3OutImg = newP3Out;
            workWidth = reqW;
            workHeight = reqH;
            pass2CacheKey = Pass2CacheKey{};
            pass3CacheKey = Pass3CacheKey{};
            changed = true;
        }

        if (rgbaOutBuf.size < neededRgbaBytes || rgbaOutBuf.buffer == VK_NULL_HANDLE) {
            GpuBuffer newBuf{};
            if (!createHostBuffer(neededRgbaBytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, newBuf, err)) {
                return false;
            }
            destroyBuffer(rgbaOutBuf);
            rgbaOutBuf = newBuf;
            changed = true;
        }
        if (p010YOutBuf.size < neededYBytes || p010YOutBuf.buffer == VK_NULL_HANDLE) {
            GpuBuffer newBuf{};
            if (!createHostBuffer(neededYBytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, newBuf, err)) {
                return false;
            }
            destroyBuffer(p010YOutBuf);
            p010YOutBuf = newBuf;
            changed = true;
        }
        if (p010UVOutBuf.size < neededUVBytes || p010UVOutBuf.buffer == VK_NULL_HANDLE) {
            GpuBuffer newBuf{};
            if (!createHostBuffer(neededUVBytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, newBuf, err)) {
                return false;
            }
            destroyBuffer(p010UVOutBuf);
            p010UVOutBuf = newBuf;
            changed = true;
        }

        if (changed) {
            updateWorkingDescriptorSets();
        }
        return true;
    }

    // Dispatches Pass 1 (demosaic + pre-demosaic GainMap + Camera->ACEScg) into pass1FullImg
    bool runPass1(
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

    const FilmStockUBO& resolveStockUbo(StockId id) const {
        const size_t idx = static_cast<size_t>(id);
        if (idx < static_cast<size_t>(StockId::COUNT) && hasOverride[idx]) {
            return overrideUbos[idx];
        }
        return getFilmStockUbo(id);
    }

    FrameOutput renderInternal(
        const DarkroomParams& params,
        GpuPriority priority,
        const std::function<void(const TileProgressEvent&, const uint8_t*)>& onTile,
        const std::function<void(const DevelopmentPassEvent&, const uint8_t*)>& onPass,
        bool useProgressiveBath);

    void cleanup() {
        if (device != VK_NULL_HANDLE && vk.vkDeviceWaitIdle) {
            vk.vkDeviceWaitIdle(device);
        }

        destroyImage(pass1FullImg);
        destroyImage(pass1WorkImg);
        destroyImage(pass2TempImg);
        destroyImage(pass2OutImg);
        destroyImage(pass3AccumImg);
        destroyImage(pass3RawImg);
        destroyImage(pass3OutImg);
        for (auto& img : glareMipImg) destroyImage(img);
        for (auto& img : glareUpImg) destroyImage(img);
        glareBaseW = 0;
        glareBaseH = 0;

        destroyBuffer(rawPixelBuf);
        destroyBuffer(gainMapDescBuf);
        destroyBuffer(gainMapDataBuf);
        destroyBuffer(rgbaOutBuf);
        destroyBuffer(p010YOutBuf);
        destroyBuffer(p010UVOutBuf);
        destroyBuffer(pass1Ubo);
        destroyBuffer(stockUbo);
        destroyBuffer(lensUbo);
        destroyBuffer(lutStockUbo);
        destroyBuffer(lutOutBuf);
        destroyBuffer(lensEmitterGridBuf);
        destroyBuffer(lensTopEmitterBuf);
        destroyBuffer(microscopeStatsBuf);
        destroyBuffer(microscopeCrystalBuf);

        auto destroyPipe = [&](VkPipeline& p, VkPipelineLayout& pl) {
            if (p != VK_NULL_HANDLE) { vk.vkDestroyPipeline(device, p, nullptr); p = VK_NULL_HANDLE; }
            if (pl != VK_NULL_HANDLE) { vk.vkDestroyPipelineLayout(device, pl, nullptr); pl = VK_NULL_HANDLE; }
        };
        auto destroyDsl = [&](VkDescriptorSetLayout& d) {
            if (d != VK_NULL_HANDLE) { vk.vkDestroyDescriptorSetLayout(device, d, nullptr); d = VK_NULL_HANDLE; }
        };

        if (device != VK_NULL_HANDLE) {
            destroyPipe(demosaicPipe, demosaicPl);
            destroyPipe(downsamplePipe, downsamplePl);
            destroyPipe(lensCorePipe, lensCorePl);
            destroyPipe(lensGlarePipe, lensGlarePl);
            destroyPipe(lensGhostsPipe, lensGhostsPl);
            destroyPipe(halationPipe, halationPl);
            destroyPipe(hybridPipe, hybridPl);
            destroyPipe(mcPipe, mcPl);
            destroyPipe(microscopePipe, microscopePl);
            destroyPipe(dirPipe, dirPl);
            destroyPipe(outputPipe, outputPl);
            destroyPipe(lutPipe, lutPl);

            destroyDsl(demosaicDsl);
            destroyDsl(downsampleDsl);
            destroyDsl(lensCoreDsl);
            destroyDsl(lensGlareDsl);
            destroyDsl(lensGhostsDsl);
            destroyDsl(halationDsl);
            destroyDsl(emulsionDsl);
            destroyDsl(microscopeDsl);
            destroyDsl(outputDsl);
            destroyDsl(lutDsl);

            if (linearSampler != VK_NULL_HANDLE) { vk.vkDestroySampler(device, linearSampler, nullptr); linearSampler = VK_NULL_HANDLE; }

            if (descPool != VK_NULL_HANDLE) { vk.vkDestroyDescriptorPool(device, descPool, nullptr); descPool = VK_NULL_HANDLE; }
            if (queryPool != VK_NULL_HANDLE) { vk.vkDestroyQueryPool(device, queryPool, nullptr); queryPool = VK_NULL_HANDLE; }
            if (lutQueryPool != VK_NULL_HANDLE) { vk.vkDestroyQueryPool(device, lutQueryPool, nullptr); lutQueryPool = VK_NULL_HANDLE; }
            if (fence != VK_NULL_HANDLE) { vk.vkDestroyFence(device, fence, nullptr); fence = VK_NULL_HANDLE; }
            if (lutFence != VK_NULL_HANDLE) { vk.vkDestroyFence(device, lutFence, nullptr); lutFence = VK_NULL_HANDLE; }
            if (cmdPool != VK_NULL_HANDLE) { vk.vkDestroyCommandPool(device, cmdPool, nullptr); cmdPool = VK_NULL_HANDLE; }

            vk.vkDestroyDevice(device, nullptr);
            device = VK_NULL_HANDLE;
        }

        if (instance != VK_NULL_HANDLE) {
            vk.vkDestroyInstance(instance, nullptr);
            instance = VK_NULL_HANDLE;
        }

        vk.unload();
        initialized = false;
        hasNegative = false;
        workWidth = 0;
        workHeight = 0;
        pass1CacheKey = Pass1CacheKey{};
        pass2CacheKey = Pass2CacheKey{};
        pass3CacheKey = Pass3CacheKey{};
        pass3CachedTotalCrystals = 0;
        pass3CachedEvalCrystals = 0;
    }
};

FilmPipeline::FilmPipeline() : impl_(std::make_unique<Impl>()) {}

FilmPipeline::~FilmPipeline() {
    shutdown();
}

bool FilmPipeline::initialize(std::string* err) {
    std::scoped_lock lock(impl_->stateMutex, impl_->lutMutex);
    if (impl_->initialized) {
        return true;
    }

    if (!impl_->vk.loadGlobal(err)) {
        return false;
    }

    uint32_t loaderVersion = VK_API_VERSION_1_0;
    if (impl_->vk.vkEnumerateInstanceVersion) {
        impl_->vk.vkEnumerateInstanceVersion(&loaderVersion);
    }

    VkApplicationInfo appInfo{};
    appInfo.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO;
    appInfo.pApplicationName = "Strata";
    appInfo.applicationVersion = VK_MAKE_VERSION(3, 1, 0);
    appInfo.pEngineName = "Strata FilmCore";
    appInfo.engineVersion = VK_MAKE_VERSION(3, 1, 0);
    appInfo.apiVersion = (loaderVersion >= VK_API_VERSION_1_3) ? VK_API_VERSION_1_3 : loaderVersion;

    // Optional VK_LAYER_KHRONOS_validation in debug builds or when STRATA_VK_VALIDATION=1 is set
    std::vector<const char*> enabledLayers;
    const bool wantValidation =
#if !defined(NDEBUG)
        true;
#else
        (std::getenv("STRATA_VK_VALIDATION") != nullptr);
#endif
    if (wantValidation && impl_->vk.vkEnumerateInstanceLayerProperties) {
        uint32_t layerCount = 0;
        if (impl_->vk.vkEnumerateInstanceLayerProperties(&layerCount, nullptr) == VK_SUCCESS && layerCount > 0) {
            std::vector<VkLayerProperties> availLayers(layerCount);
            if (impl_->vk.vkEnumerateInstanceLayerProperties(&layerCount, availLayers.data()) == VK_SUCCESS) {
                for (const auto& lp : availLayers) {
                    if (std::strcmp(lp.layerName, "VK_LAYER_KHRONOS_validation") == 0) {
                        enabledLayers.push_back("VK_LAYER_KHRONOS_validation");
                        impl_->validationLayerEnabled = true;
                        break;
                    }
                }
            }
        }
    }

    VkInstanceCreateInfo ici{};
    ici.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO;
    ici.pApplicationInfo = &appInfo;
    ici.enabledLayerCount = static_cast<uint32_t>(enabledLayers.size());
    ici.ppEnabledLayerNames = enabledLayers.empty() ? nullptr : enabledLayers.data();

    if (impl_->vk.vkCreateInstance(&ici, nullptr, &impl_->instance) != VK_SUCCESS) {
        // Fallback without validation layer if layer initialization failed
        if (!enabledLayers.empty()) {
            ici.enabledLayerCount = 0;
            ici.ppEnabledLayerNames = nullptr;
            impl_->validationLayerEnabled = false;
            if (impl_->vk.vkCreateInstance(&ici, nullptr, &impl_->instance) != VK_SUCCESS) {
                if (err) *err = "vkCreateInstance failed";
                impl_->cleanup();
                return false;
            }
        } else {
            if (err) *err = "vkCreateInstance failed";
            impl_->cleanup();
            return false;
        }
    }

    if (!impl_->vk.loadInstance(impl_->instance, err)) {
        impl_->cleanup();
        return false;
    }

    uint32_t devCount = 0;
    impl_->vk.vkEnumeratePhysicalDevices(impl_->instance, &devCount, nullptr);
    if (devCount == 0) {
        if (err) *err = "No Vulkan physical devices found";
        impl_->cleanup();
        return false;
    }

    std::vector<VkPhysicalDevice> devices(devCount);
    impl_->vk.vkEnumeratePhysicalDevices(impl_->instance, &devCount, devices.data());

    // Select best compute-capable GPU across Adreno, Exynos AMD RDNA Xclipse, and desktop GPUs,
    // validating required storage/sampled image format features and compute workgroup limits.
    int bestScore = -1;
    for (VkPhysicalDevice pd : devices) {
        VkPhysicalDeviceProperties props{};
        impl_->vk.vkGetPhysicalDeviceProperties(pd, &props);

        // Verify compute shader workgroup, shared memory (4096 B in output_transform.comp), and push constant limits
        if (props.limits.maxComputeWorkGroupInvocations < 256u ||
            props.limits.maxComputeWorkGroupSize[0] < 16u ||
            props.limits.maxComputeWorkGroupSize[1] < 16u ||
            props.limits.maxComputeSharedMemorySize < 4096u ||
            props.limits.maxPushConstantsSize < 72u) {
            continue;
        }

        // Verify RGBA16F (storage + sampled + linear filter) and RGBA32F (storage) format features
        VkFormatProperties fp16{};
        VkFormatProperties fp32{};
        impl_->vk.vkGetPhysicalDeviceFormatProperties(pd, VK_FORMAT_R16G16B16A16_SFLOAT, &fp16);
        impl_->vk.vkGetPhysicalDeviceFormatProperties(pd, VK_FORMAT_R32G32B32A32_SFLOAT, &fp32);
        constexpr VkFormatFeatureFlags kReq16f =
            VK_FORMAT_FEATURE_STORAGE_IMAGE_BIT |
            VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT |
            VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT;
        if ((fp16.optimalTilingFeatures & kReq16f) != kReq16f ||
            (fp32.optimalTilingFeatures & VK_FORMAT_FEATURE_STORAGE_IMAGE_BIT) == 0u) {
            continue;
        }

        uint32_t qfCount = 0;
        impl_->vk.vkGetPhysicalDeviceQueueFamilyProperties(pd, &qfCount, nullptr);
        std::vector<VkQueueFamilyProperties> qfProps(qfCount);
        impl_->vk.vkGetPhysicalDeviceQueueFamilyProperties(pd, &qfCount, qfProps.data());

        uint32_t chosenQf = UINT32_MAX;
        for (uint32_t q = 0; q < qfCount; ++q) {
            if ((qfProps[q].queueFlags & VK_QUEUE_COMPUTE_BIT) != 0u) {
                chosenQf = q;
                if ((qfProps[q].queueFlags & VK_QUEUE_GRAPHICS_BIT) != 0u) {
                    break;
                }
            }
        }
        if (chosenQf == UINT32_MAX) {
            continue;
        }

        int score = 10;
        if (props.deviceType == VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU) score = 100;
        else if (props.deviceType == VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU) score = 80;
        else if (props.deviceType == VK_PHYSICAL_DEVICE_TYPE_VIRTUAL_GPU) score = 40;
        else if (props.deviceType == VK_PHYSICAL_DEVICE_TYPE_CPU) score = 20;

        if (score > bestScore) {
            bestScore = score;
            impl_->physicalDevice = pd;
            impl_->computeQueueFamily = chosenQf;
            impl_->gpuName = props.deviceName;
            impl_->deviceLimits = props.limits;
            impl_->timestampPeriodNs = props.limits.timestampPeriod;
            impl_->timestampsSupported = (qfProps[chosenQf].timestampValidBits > 0) &&
                                         (props.limits.timestampPeriod > 0.0f) &&
                                         (props.limits.timestampComputeAndGraphics == VK_TRUE);
        }
    }

    if (impl_->physicalDevice == VK_NULL_HANDLE) {
        if (err) *err = "No compatible Vulkan compute GPU with RGBA16F/RGBA32F storage image support found";
        impl_->cleanup();
        return false;
    }

    // Query subgroup properties (Wave32 on AMD RDNA Xclipse vs Wave64 on Adreno) — all 12 shaders
    // are subgroup-size-independent (zero subgroup ballot/shuffle ops).
    if (impl_->vk.vkGetPhysicalDeviceProperties2) {
        VkPhysicalDeviceSubgroupProperties sgProps{};
        sgProps.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SUBGROUP_PROPERTIES;
        VkPhysicalDeviceProperties2 props2{};
        props2.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROPERTIES_2;
        props2.pNext = &sgProps;
        impl_->vk.vkGetPhysicalDeviceProperties2(impl_->physicalDevice, &props2);
        impl_->subgroupSize = sgProps.subgroupSize;
    }

    impl_->vk.vkGetPhysicalDeviceMemoryProperties(impl_->physicalDevice, &impl_->memProps);

    const float queuePriority = 1.0f;
    VkDeviceQueueCreateInfo qci{};
    qci.sType = VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO;
    qci.queueFamilyIndex = impl_->computeQueueFamily;
    qci.queueCount = 1;
    qci.pQueuePriorities = &queuePriority;

    VkPhysicalDeviceProperties chosenProps{};
    impl_->vk.vkGetPhysicalDeviceProperties(impl_->physicalDevice, &chosenProps);

    VkPhysicalDeviceVulkan13Features vk13Features{};
    vk13Features.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_3_FEATURES;
    bool enableMaintenance4 = false;
    if (chosenProps.apiVersion >= VK_API_VERSION_1_3 && impl_->vk.vkGetPhysicalDeviceFeatures2) {
        VkPhysicalDeviceVulkan13Features queried13{};
        queried13.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_3_FEATURES;
        VkPhysicalDeviceFeatures2 queried2{};
        queried2.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2;
        queried2.pNext = &queried13;
        impl_->vk.vkGetPhysicalDeviceFeatures2(impl_->physicalDevice, &queried2);
        if (queried13.maintenance4 == VK_TRUE) {
            vk13Features.maintenance4 = VK_TRUE;
            enableMaintenance4 = true;
        }
    }

    VkDeviceCreateInfo dci{};
    dci.sType = VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO;
    dci.pNext = enableMaintenance4 ? &vk13Features : nullptr;
    dci.queueCreateInfoCount = 1;
    dci.pQueueCreateInfos = &qci;

    if (impl_->vk.vkCreateDevice(impl_->physicalDevice, &dci, nullptr, &impl_->device) != VK_SUCCESS) {
        if (err) *err = "vkCreateDevice failed";
        impl_->cleanup();
        return false;
    }

    if (!impl_->vk.loadDevice(impl_->device, err)) {
        impl_->cleanup();
        return false;
    }

    impl_->vk.vkGetDeviceQueue(impl_->device, impl_->computeQueueFamily, 0, &impl_->computeQueue);

    // Command pool & command buffers
    VkCommandPoolCreateInfo cpci{};
    cpci.sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO;
    cpci.flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT;
    cpci.queueFamilyIndex = impl_->computeQueueFamily;
    if (impl_->vk.vkCreateCommandPool(impl_->device, &cpci, nullptr, &impl_->cmdPool) != VK_SUCCESS) {
        if (err) *err = "vkCreateCommandPool failed";
        impl_->cleanup();
        return false;
    }

    VkCommandBufferAllocateInfo cbai{};
    cbai.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO;
    cbai.commandPool = impl_->cmdPool;
    cbai.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
    cbai.commandBufferCount = 2;
    VkCommandBuffer cbs[2]{};
    if (impl_->vk.vkAllocateCommandBuffers(impl_->device, &cbai, cbs) != VK_SUCCESS) {
        if (err) *err = "vkAllocateCommandBuffers failed";
        impl_->cleanup();
        return false;
    }
    impl_->cmdBuf = cbs[0];
    impl_->lutCmdBuf = cbs[1];

    VkFenceCreateInfo fci{};
    fci.sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO;
    if (impl_->vk.vkCreateFence(impl_->device, &fci, nullptr, &impl_->fence) != VK_SUCCESS ||
        impl_->vk.vkCreateFence(impl_->device, &fci, nullptr, &impl_->lutFence) != VK_SUCCESS) {
        if (err) *err = "vkCreateFence failed";
        impl_->cleanup();
        return false;
    }

    if (impl_->timestampsSupported) {
        VkQueryPoolCreateInfo qpci{};
        qpci.sType = VK_STRUCTURE_TYPE_QUERY_POOL_CREATE_INFO;
        qpci.queryType = VK_QUERY_TYPE_TIMESTAMP;
        qpci.queryCount = 8;
        if (impl_->vk.vkCreateQueryPool(impl_->device, &qpci, nullptr, &impl_->queryPool) != VK_SUCCESS ||
            impl_->vk.vkCreateQueryPool(impl_->device, &qpci, nullptr, &impl_->lutQueryPool) != VK_SUCCESS) {
            impl_->timestampsSupported = false;
        }
    }

    // Descriptor Pool (ample for Pass 1, 1.5A/B/C, 2, 3A/B/C, Microscope, 4 & LUT3D)
    VkDescriptorPoolSize poolSizes[4]{};
    poolSizes[0] = {VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 64};
    poolSizes[1] = {VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, 128};
    poolSizes[2] = {VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, 48};
    poolSizes[3] = {VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 32};

    VkDescriptorPoolCreateInfo dpci{};
    dpci.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO;
    dpci.maxSets = 64;
    dpci.poolSizeCount = 4;
    dpci.pPoolSizes = poolSizes;
    if (impl_->vk.vkCreateDescriptorPool(impl_->device, &dpci, nullptr, &impl_->descPool) != VK_SUCCESS) {
        if (err) *err = "vkCreateDescriptorPool failed";
        impl_->cleanup();
        return false;
    }

    // Hardware bilinear clamp-to-edge sampler for Pass 1.5 TMU texture cache acceleration
    VkSamplerCreateInfo sci{};
    sci.sType = VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO;
    sci.magFilter = VK_FILTER_LINEAR;
    sci.minFilter = VK_FILTER_LINEAR;
    sci.mipmapMode = VK_SAMPLER_MIPMAP_MODE_NEAREST;
    sci.addressModeU = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
    sci.addressModeV = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
    sci.addressModeW = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
    sci.maxLod = 1.0f;
    if (impl_->vk.vkCreateSampler(impl_->device, &sci, nullptr, &impl_->linearSampler) != VK_SUCCESS) {
        if (err) *err = "vkCreateSampler failed";
        impl_->cleanup();
        return false;
    }

    // Create Descriptor Set Layouts
    impl_->demosaicDsl = impl_->createDsl({
        {0, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {1, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {2, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {3, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,  1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {4, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
    });
    impl_->downsampleDsl = impl_->createDsl({
        {0, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
    });
    impl_->lensCoreDsl = impl_->createDsl({
        {0, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,          1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {2, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER,         1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {3, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
    });
    impl_->lensGlareDsl = impl_->createDsl({
        {0, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,          1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {2, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,          1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {3, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER,         1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
    });
    impl_->lensGhostsDsl = impl_->createDsl({
        {0, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,          1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {2, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER,         1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {3, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,         1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {4, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,         1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
    });
    impl_->halationDsl = impl_->createDsl({
        {0, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,  1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,  1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {2, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,  1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {3, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
    });
    impl_->emulsionDsl = impl_->createDsl({
        {0, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,  1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,  1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {2, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
    });
    impl_->microscopeDsl = impl_->createDsl({
        {0, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,  1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {1, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {2, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {3, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
    });
    impl_->outputDsl = impl_->createDsl({
        {0, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,  1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,  1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {2, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,  1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {3, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {4, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {5, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {6, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
    });
    impl_->lutDsl = impl_->createDsl({
        {0, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {1, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
    });

    if (!impl_->demosaicDsl || !impl_->downsampleDsl || !impl_->lensCoreDsl ||
        !impl_->lensGlareDsl || !impl_->lensGhostsDsl || !impl_->halationDsl ||
        !impl_->emulsionDsl || !impl_->microscopeDsl || !impl_->outputDsl || !impl_->lutDsl) {
        if (err) *err = "Failed to create Vulkan descriptor set layouts";
        impl_->cleanup();
        return false;
    }

    // Create all 12 Vulkan Compute Pipelines from embedded SPIR-V 1.5
    std::string pipeErrors;
    auto makePipe = [&](const char* name, const uint32_t* code, size_t bytes,
                        VkDescriptorSetLayout dsl, uint32_t pcBytes,
                        VkPipelineLayout& pl, VkPipeline& p) {
        std::string pe;
        if (!impl_->createComputePipeline(name, code, bytes, dsl, pcBytes, pl, p, &pe)) {
            if (!pipeErrors.empty()) pipeErrors += "; ";
            pipeErrors += pe;
        }
    };
    makePipe("demosaic", spv::kSpv_demosaic, spv::kSpv_demosaic_size, impl_->demosaicDsl, 0, impl_->demosaicPl, impl_->demosaicPipe);
    makePipe("downsample", spv::kSpv_downsample, spv::kSpv_downsample_size, impl_->downsampleDsl, sizeof(DownsamplePushConstants), impl_->downsamplePl, impl_->downsamplePipe);
    makePipe("lens_core", spv::kSpv_lens_core, spv::kSpv_lens_core_size, impl_->lensCoreDsl, sizeof(LensCorePushConstants), impl_->lensCorePl, impl_->lensCorePipe);
    makePipe("lens_glare_mip", spv::kSpv_lens_glare_mip, spv::kSpv_lens_glare_mip_size, impl_->lensGlareDsl, sizeof(LensGlarePushConstants), impl_->lensGlarePl, impl_->lensGlarePipe);
    makePipe("lens_ghosts", spv::kSpv_lens_ghosts, spv::kSpv_lens_ghosts_size, impl_->lensGhostsDsl, sizeof(LensGhostPushConstants), impl_->lensGhostsPl, impl_->lensGhostsPipe);
    makePipe("halation", spv::kSpv_halation, spv::kSpv_halation_size, impl_->halationDsl, sizeof(HalationPushConstants), impl_->halationPl, impl_->halationPipe);
    makePipe("emulsion_hybrid", spv::kSpv_emulsion_hybrid, spv::kSpv_emulsion_hybrid_size, impl_->emulsionDsl, sizeof(HybridPushConstants), impl_->hybridPl, impl_->hybridPipe);
    makePipe("emulsion_montecarlo", spv::kSpv_emulsion_montecarlo, spv::kSpv_emulsion_montecarlo_size, impl_->halationDsl, sizeof(vk::MonteCarloPushConstants), impl_->mcPl, impl_->mcPipe);
    makePipe("microscope_sample", spv::kSpv_microscope_sample, spv::kSpv_microscope_sample_size, impl_->microscopeDsl, sizeof(MicroscopePushConstants), impl_->microscopePl, impl_->microscopePipe);
    makePipe("dir_diffusion", spv::kSpv_dir_diffusion, spv::kSpv_dir_diffusion_size, impl_->halationDsl, sizeof(DirDiffusionPushConstants), impl_->dirPl, impl_->dirPipe);
    makePipe("output_transform", spv::kSpv_output_transform, spv::kSpv_output_transform_size, impl_->outputDsl, sizeof(vk::OutputPushConstants), impl_->outputPl, impl_->outputPipe);
    makePipe("bake_lut3d", spv::kSpv_bake_lut3d, spv::kSpv_bake_lut3d_size, impl_->lutDsl, sizeof(BakeLutPushConstants), impl_->lutPl, impl_->lutPipe);
    if (!pipeErrors.empty()) {
        if (err) *err = pipeErrors;
        impl_->cleanup();
        return false;
    }

    // Allocate Descriptor Sets
    impl_->demosaicDs = impl_->allocDescSet(impl_->demosaicDsl);
    impl_->downsampleDs = impl_->allocDescSet(impl_->downsampleDsl);
    impl_->lensCoreToWorkDs = impl_->allocDescSet(impl_->lensCoreDsl);
    impl_->lensGlareExtractDs = impl_->allocDescSet(impl_->lensGlareDsl);
    for (size_t k = 0; k < 4; ++k) {
        impl_->lensGlareDownDs[k] = impl_->allocDescSet(impl_->lensGlareDsl);
        impl_->lensGlareUpDs[k] = impl_->allocDescSet(impl_->lensGlareDsl);
    }
    impl_->lensGhostsDs = impl_->allocDescSet(impl_->lensGhostsDsl);
    impl_->halationHDs = impl_->allocDescSet(impl_->halationDsl);
    impl_->halationVDs = impl_->allocDescSet(impl_->halationDsl);
    impl_->emulsionDs = impl_->allocDescSet(impl_->emulsionDsl);
    impl_->mcDs = impl_->allocDescSet(impl_->halationDsl);
    impl_->microscopeDs = impl_->allocDescSet(impl_->microscopeDsl);
    impl_->dirHDs = impl_->allocDescSet(impl_->halationDsl);
    impl_->dirVDs = impl_->allocDescSet(impl_->halationDsl);
    impl_->outputDs = impl_->allocDescSet(impl_->outputDsl);
    impl_->outputPreviewDs = impl_->allocDescSet(impl_->outputDsl);
    impl_->lutDs = impl_->allocDescSet(impl_->lutDsl);

    // Persistent UBOs, 33x33x33 LUT output, Pass 1.5 Ghost buffers & 3D Microscope slab buffers
    constexpr VkDeviceSize kLutBytes = 33u * 33u * 33u * 4u;
    constexpr VkDeviceSize kMicroscopeCrystalBytes =
        static_cast<VkDeviceSize>(kMaxMicroscopeCrystals) * sizeof(MicroscopeCrystal);
    if (!impl_->createHostBuffer(sizeof(Pass1ParamsUboData), VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT, impl_->pass1Ubo, err) ||
        !impl_->createHostBuffer(sizeof(FilmStockUBO), VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT, impl_->stockUbo, err) ||
        !impl_->createHostBuffer(sizeof(LensOpticsUboData), VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT, impl_->lensUbo, err) ||
        !impl_->createHostBuffer(sizeof(FilmStockUBO), VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT, impl_->lutStockUbo, err) ||
        !impl_->createHostBuffer(kLutBytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, impl_->lutOutBuf, err) ||
        !impl_->createHostBuffer(kLensEmitterGridBytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, impl_->lensEmitterGridBuf, err) ||
        !impl_->createHostBuffer(kLensTopEmitterBytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, impl_->lensTopEmitterBuf, err) ||
        !impl_->createHostBuffer(sizeof(MicroscopeStatsGpu), VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, impl_->microscopeStatsBuf, err) ||
        !impl_->createHostBuffer(kMicroscopeCrystalBytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, impl_->microscopeCrystalBuf, err)) {
        impl_->cleanup();
        return false;
    }

    // Bind persistent LUT3D descriptor set once
    {
        VkDescriptorBufferInfo lutUboInfo{impl_->lutStockUbo.buffer, 0, sizeof(FilmStockUBO)};
        VkDescriptorBufferInfo lutOutInfo{impl_->lutOutBuf.buffer, 0, VK_WHOLE_SIZE};
        VkWriteDescriptorSet w[2]{};
        w[0] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, impl_->lutDs, 0, 0, 1, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, nullptr, &lutUboInfo, nullptr};
        w[1] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr, impl_->lutDs, 1, 0, 1, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, nullptr, &lutOutInfo, nullptr};
        impl_->vk.vkUpdateDescriptorSets(impl_->device, 2, w, 0, nullptr);
    }

    impl_->initialized = true;
    return true;
}

void FilmPipeline::shutdown() {
    cancelCurrentRender();
    std::scoped_lock lock(impl_->stateMutex, impl_->lutMutex);
    impl_->cleanup();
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

    const size_t channels = (raw.meta.format == RawPixelFormat::LINEAR_RAW_RGB16) ? 3u : 1u;
    const size_t expectedSamples = static_cast<size_t>(raw.meta.width) * raw.meta.height * channels;
    if (raw.pixels.size() < expectedSamples) {
        if (err) *err = "RawImage pixel buffer smaller than width * height * channels";
        return false;
    }

    // Upload raw 16-bit pixels (padded to 4-byte boundary for uint32 SSBO reads)
    const VkDeviceSize rawBytes = ((expectedSamples * sizeof(uint16_t)) + 3u) & ~static_cast<VkDeviceSize>(3u);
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

    // Determine validated ActiveArea crop per DNG spec (tag 50829)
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
    stockData.labChemistry[2] = 0.0f;
    stockData.labChemistry[3] = 0.0f;
    std::memcpy(impl_->stockUbo.mapped, &stockData, sizeof(FilmStockUBO));
    impl_->flushBuffer(impl_->stockUbo);
    out.telemetry.crystalsPerLayer = dynCrystalsPerLayer;

    bool pass4AlreadyRendered = false;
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
        // Pass 2: Physical Film Halation (Separable H + V Dual-Exponential PSF)
        // ---------------------------------------------------------------------
        if (!impl_->scheduler.yieldIfNeeded(priority, impl_->cancelRequested)) {
            out.telemetry.cancelled = true;
            return out;
        }
        if (!impl_->ensurePass2TempImage(&out.error)) {
            return out;
        }

        {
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
                    roiX, roiY, isRoiMode, params, priority, onTile, nullptr);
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
            pass4AlreadyRendered = tr.progressiveOutputRendered;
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
    if (!pass4AlreadyRendered) {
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
    }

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
    stockData.labChemistry[2] = 0.0f;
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
    const float fogMult = (pushP > 0.0f) ? std::exp2(0.45f * pushP) : 1.0f;
    const float fogProb = std::clamp(stockData.mcStrataWeights[3] * fogMult, 0.0f, 0.25f);
    constexpr float kLog10ECpu = 0.4342944819f;
    const float satCpu = std::max(exh, 0.5f);
    const float satNormCpu = 1.0f / std::max(1.0f - std::exp(-kLog10ECpu * satCpu), 1e-4f);
    const float fogFloorCpu = isSlide ? 0.0f : ((1.0f - std::exp(-kLog10ECpu * satCpu * fogProb)) * satNormCpu);
    res.meanDensityC = nuttingToOpticalDensityCpu(nRawC, stockData.hdDMin[0], stockData.mcLayerDMax[0], exh, pushP, fogFloorCpu);
    res.meanDensityM = nuttingToOpticalDensityCpu(nRawM, stockData.hdDMin[1], stockData.mcLayerDMax[1], exh, pushP, fogFloorCpu);
    res.meanDensityY = nuttingToOpticalDensityCpu(nRawY, stockData.hdDMin[2], stockData.mcLayerDMax[2], exh, pushP, fogFloorCpu);
    res.ok = true;
    return res;
}

void FilmPipeline::cancelCurrentRender() {
    impl_->renderGeneration.fetch_add(1u, std::memory_order_acq_rel);
    impl_->cancelRequested.store(true, std::memory_order_release);
    impl_->scheduler.notifyAll();
}

void FilmPipeline::setForegroundActive(bool active) {
    impl_->scheduler.setForegroundActive(active);
}

Lut3DData FilmPipeline::bakeViewfinderLut3D(StockId stock, float exposureEv) {
    Lut3DData out{};
    out.size = 33u;

    std::lock_guard<std::mutex> lock(impl_->lutMutex);
    if (!impl_->initialized) {
        return out;
    }

    const FilmStockUBO& stockData = impl_->resolveStockUbo(stock);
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

bool FilmPipeline::hasActiveNegative() const {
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
    return impl_->gpuName;
}

} // namespace agx
