#include "agx/dng_loader.h"
#include "dng_internal.h"

#include <algorithm>
#include <cmath>
#include <cstdint>

namespace agx {
using namespace dng_internal;

RawImage makeSyntheticBayerTestImage(uint32_t width, uint32_t height) {
    // Enforce even dimensions for clean 2x2 Bayer RGGB alignment
    const uint32_t w = std::max(4u, (width & ~1u));
    const uint32_t h = std::max(4u, (height & ~1u));

    RawImage img;
    DngMetadata& meta = img.meta;
    meta.width = w;
    meta.height = h;
    meta.activeTop = 0;
    meta.activeLeft = 0;
    meta.activeBottom = h;
    meta.activeRight = w;
    meta.orientation = 1;
    meta.compression = kCompressionUncompressed;
    meta.photometric = kPhotometricCfa;
    meta.samplesPerPixel = 1;
    meta.bitsPerSample = 16;
    meta.format = RawPixelFormat::BAYER_CFA_U16;
    meta.cfaPattern = CfaPattern::RGGB;
    meta.blackLevel = {64.f, 64.f, 64.f, 64.f};
    meta.whiteLevel = {16383.f, 16383.f, 16383.f, 16383.f};
    meta.asShotNeutral = {0.5049f, 1.0f, 0.5889f};
    meta.calibrationIlluminant1 = 21; // D65
    meta.calibrationIlluminant2 = 17; // Standard Light A

    // Realistic Galaxy S23+ dual-illuminant calibration matrices
    meta.hasColorMatrix1 = true;
    meta.hasColorMatrix2 = true;
    meta.hasCameraCalibration1 = true;
    meta.hasCameraCalibration2 = true;
    meta.hasForwardMatrix1 = true;
    meta.hasForwardMatrix2 = true;
    meta.colorMatrix1 = {0.793f, -0.2168f, -0.125f, -0.6035f, 1.4941f, 0.0732f, -0.1787f, 0.3379f, 0.4619f};
    meta.colorMatrix2 = {1.6709f, -0.9785f, -0.1201f, -0.4092f, 1.459f, -0.0273f, -0.0254f, 0.1934f, 0.5439f};
    meta.cameraCalibration1 = {0.9893f, 0.f, 0.f, 0.f, 1.f, 0.f, 0.f, 0.f, 0.9736f};
    meta.cameraCalibration2 = {0.9893f, 0.f, 0.f, 0.f, 1.f, 0.f, 0.f, 0.f, 0.9736f};
    meta.forwardMatrix1 = {0.6064f, 0.1729f, 0.1846f, 0.2441f, 0.749f, 0.0068f, 0.0391f, -0.3633f, 1.1494f};
    meta.forwardMatrix2 = {0.4863f, 0.2559f, 0.2217f, 0.1094f, 0.8086f, 0.0811f, -0.0576f, -0.6836f, 1.5664f};

    meta.make = "AgX Synthetic";
    meta.model = "Bayer Calibration Target";
    meta.software = "agx_dng";
    meta.profileName = "Synthetic S23+ Bayer Profile";
    meta.exposureTimeSec = 1.f / 125.f;
    meta.iso = 100;
    meta.fNumber = 1.8f;
    meta.focalLengthMm = 5.4f;

    // Non-identity 5x5 radial lens-shading GainMap (center = 1.0, corners = 1.35)
    GainMap gm;
    gm.top = 0;
    gm.left = 0;
    gm.bottom = h;
    gm.right = w;
    gm.plane = 0;
    gm.planes = 1;
    gm.rowPitch = 1;
    gm.colPitch = 1;
    gm.mapPointsV = 5;
    gm.mapPointsH = 5;
    gm.mapPlanes = 1;
    gm.mapSpacingV = 0.25;
    gm.mapSpacingH = 0.25;
    gm.mapOriginV = 0.0;
    gm.mapOriginH = 0.0;
    gm.gains.resize(25);
    for (uint32_t v = 0; v < 5; ++v) {
        for (uint32_t u = 0; u < 5; ++u) {
            const float dy = (static_cast<float>(v) * 0.25f - 0.5f) * 2.f;
            const float dx = (static_cast<float>(u) * 0.25f - 0.5f) * 2.f;
            const float r2 = std::min(1.f, (dx * dx + dy * dy) * 0.5f);
            gm.gains[v * 5 + u] = 1.0f + 0.35f * r2;
        }
    }
    meta.opcodeList2GainMaps.push_back(gm);

    img.pixels.resize(static_cast<size_t>(w) * h);
    const float black = meta.blackLevel[0];
    const float span = meta.whiteLevel[0] - black;

    for (uint32_t y = 0; y < h; ++y) {
        const float v = static_cast<float>(y) / static_cast<float>(h - 1);
        for (uint32_t x = 0; x < w; ++x) {
            const float u = static_cast<float>(x) / static_cast<float>(w - 1);

            // Base camera-native scene RGB (neutral gray ramp in top half, color patches in bottom half)
            float rLin = 0.18f;
            float gLin = 0.18f;
            float bLin = 0.18f;

            if (v < 0.45f) {
                // 10-stop horizontal exposure wedge
                const float ev = -5.0f + u * 8.0f;
                const float lum = std::clamp(0.18f * std::pow(2.0f, ev), 0.002f, 0.95f);
                rLin = lum * meta.asShotNeutral[0];
                gLin = lum * meta.asShotNeutral[1];
                bLin = lum * meta.asShotNeutral[2];
            } else {
                // 6-column color target (Red, Green, Blue, Cyan, Magenta, Yellow)
                const int patch = std::min(5, static_cast<int>(u * 6.0f));
                constexpr float kPatchRgb[6][3] = {
                    {0.60f, 0.10f, 0.08f},
                    {0.10f, 0.55f, 0.12f},
                    {0.08f, 0.14f, 0.65f},
                    {0.10f, 0.50f, 0.55f},
                    {0.55f, 0.12f, 0.50f},
                    {0.60f, 0.52f, 0.10f}
                };
                rLin = kPatchRgb[patch][0] * meta.asShotNeutral[0];
                gLin = kPatchRgb[patch][1] * meta.asShotNeutral[1];
                bLin = kPatchRgb[patch][2] * meta.asShotNeutral[2];
            }

            // Bright specular highlight disk near upper-right to exercise Pass 2 halation
            const float hdx = (u - 0.78f) * (static_cast<float>(w) / static_cast<float>(h));
            const float hdy = (v - 0.25f);
            if (hdx * hdx + hdy * hdy < 0.0036f) {
                rLin = 0.95f * meta.asShotNeutral[0];
                gLin = 0.95f * meta.asShotNeutral[1];
                bLin = 0.95f * meta.asShotNeutral[2];
            }

            // Apply optical vignetting (inverse of GainMap) so GainMap restores flat illumination
            const float gmGain = evaluateGainMap(gm, y, x, 0);
            const float invVig = (gmGain > 1e-4f) ? (1.0f / gmGain) : 1.0f;

            // Sample RGGB Bayer CFA site
            const uint32_t phase = ((y & 1u) << 1u) | (x & 1u);
            float sample = gLin;
            if (phase == 0u) sample = rLin;      // R
            else if (phase == 3u) sample = bLin; // B

            const float code = black + std::clamp(sample * invVig, 0.0f, 1.0f) * span;
            img.pixels[static_cast<size_t>(y) * w + x] =
                static_cast<uint16_t>(std::clamp(std::lround(code), 0L, 65535L));
        }
    }

    return img;
}

} // namespace agx
