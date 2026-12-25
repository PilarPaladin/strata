#pragma once

#include <agx/film_pipeline.h>
#include <agx/stock_types.h>
#include "vk_loader.h"

#include <cmath>
#include <cstdint>

namespace agx {

inline uint32_t divCeil(uint32_t a, uint32_t b) {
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

struct DateStampPushConstants {
    uint32_t workWidth = 0;
    uint32_t workHeight = 0;
    uint32_t cropWidth = 0;
    uint32_t cropHeight = 0;
    float uvOriginX = 0.0f;
    float uvOriginY = 0.0f;
    float uvSpanX = 1.0f;
    float uvSpanY = 1.0f;
    uint32_t dateFormat = 0u;
    uint32_t packedDate = 0u;
    uint32_t rotationQuad = 0u;
    float ledIntensity = 2.35f;
};
static_assert(sizeof(DateStampPushConstants) == 48, "DateStampPushConstants size mismatch");

struct HalationPushConstants {
    uint32_t width = 0;
    uint32_t height = 0;
    uint32_t passStage = 0;
    float effectiveShortEdge = 1000.0f;
    float userStrength = 1.0f;
};
static_assert(sizeof(HalationPushConstants) == 20, "HalationPushConstants size mismatch");

struct HybridPushConstants {
    uint32_t width = 0;
    uint32_t height = 0;
    uint32_t roiOriginX = 0;
    uint32_t roiOriginY = 0;
    float effectiveShortEdge = 1000.0f;
    float userGrainStrength = 1.0f;
    uint32_t seed = 1337u;
};
static_assert(sizeof(HybridPushConstants) == 28, "HybridPushConstants size mismatch");

struct DirDiffusionPushConstants {
    uint32_t width = 0;
    uint32_t height = 0;
    uint32_t passStage = 0;
    float effectiveShortEdge = 1000.0f;
};
static_assert(sizeof(DirDiffusionPushConstants) == 16, "DirDiffusionPushConstants size mismatch");

struct BakeLutPushConstants {
    uint32_t lutSize = 33u;
    float exposureScale = 1.0f;
};
static_assert(sizeof(BakeLutPushConstants) == 8, "BakeLutPushConstants size mismatch");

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
    uint32_t dateStampMode = 0;
    uint32_t dateStampFormat = 0;
    uint32_t dateStampYear = 1998;
    uint32_t dateStampMonth = 1;
    uint32_t dateStampDay = 1;
    uint32_t dateStampRotationDeg = 0;

    bool dateMatches(const DarkroomParams& p) const {
        if (dateStampMode != p.dateStampMode) return false;
        if (dateStampMode == 0u) return true;
        return dateStampFormat == p.dateStampFormat &&
               dateStampYear == p.dateStampYear &&
               dateStampMonth == p.dateStampMonth &&
               dateStampDay == p.dateStampDay &&
               dateStampRotationDeg == p.dateStampRotationDeg;
    }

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
               aspectRatioMode == p.aspectRatioMode &&
               dateMatches(p);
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
        dateStampMode = p.dateStampMode;
        dateStampFormat = p.dateStampFormat;
        dateStampYear = p.dateStampYear;
        dateStampMonth = p.dateStampMonth;
        dateStampDay = p.dateStampDay;
        dateStampRotationDeg = p.dateStampRotationDeg;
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
    uint32_t dateStampMode = 0u; // INCLUDED in Pass3CacheKey (physically exposed before Pass 2 & Pass 3)
    uint32_t dateStampFormat = 0u;
    uint32_t dateStampYear = 1998u;
    uint32_t dateStampMonth = 1u;
    uint32_t dateStampDay = 1u;
    uint32_t dateStampRotationDeg = 0u;
    // bleachBypass & blackPoint intentionally EXCLUDED so scrubbing them hits Pass 3 cache (~2-4 ms Pass 4!)

    bool dateMatches(const DarkroomParams& p) const {
        if (dateStampMode != p.dateStampMode) return false;
        if (dateStampMode == 0u) return true;
        return dateStampFormat == p.dateStampFormat &&
               dateStampYear == p.dateStampYear &&
               dateStampMonth == p.dateStampMonth &&
               dateStampDay == p.dateStampDay &&
               dateStampRotationDeg == p.dateStampRotationDeg;
    }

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
               std::abs(pushPullStops - p.pushPullStops) < 1e-4f &&
               dateMatches(p);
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
        dateStampMode = p.dateStampMode;
        dateStampFormat = p.dateStampFormat;
        dateStampYear = p.dateStampYear;
        dateStampMonth = p.dateStampMonth;
        dateStampDay = p.dateStampDay;
        dateStampRotationDeg = p.dateStampRotationDeg;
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

LensOpticsUboData buildLensOpticsUbo(uint32_t lensProfileId, float opticalStopF, float& outTotalGlareW);
PreparedGeometry computeGeometry(uint32_t fullW, uint32_t fullH, const DarkroomParams& params);
DateStampPushConstants buildDateStampPushConstants(const PreparedGeometry& geom, const DarkroomParams& params);
float nuttingToOpticalDensityCpu(
    float nuttingSum, float dMin, float layerDMax, float couplerSat,
    float pushPullStops = 0.0f, float fogFloor = 0.0f);

} // namespace agx
