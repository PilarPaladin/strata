#include "agx/dng_loader.h"

#include <algorithm>
#include <array>
#include <cmath>
#include <cstring>
#include <fstream>
#include <set>
#include <string>
#include <vector>

#if defined(__clang__)
#pragma clang diagnostic push
#pragma clang diagnostic ignored "-Weverything"
#elif defined(__GNUC__)
#pragma GCC diagnostic push
#pragma GCC diagnostic ignored "-Wall"
#pragma GCC diagnostic ignored "-Wextra"
#pragma GCC diagnostic ignored "-Wunused-function"
#pragma GCC diagnostic ignored "-Wunused-parameter"
#pragma GCC diagnostic ignored "-Wsign-compare"
#elif defined(_MSC_VER)
#pragma warning(push, 0)
#endif

#define STB_IMAGE_STATIC
#define STB_IMAGE_IMPLEMENTATION
#define STBI_ONLY_JPEG
#define TINY_DNG_LOADER_IMPLEMENTATION
#include "third_party/tiny_dng_loader.h"

#if defined(__clang__)
#pragma clang diagnostic pop
#elif defined(__GNUC__)
#pragma GCC diagnostic pop
#elif defined(_MSC_VER)
#pragma warning(pop)
#endif

#include "dng_internal.h"

namespace agx {
using namespace dng_internal;

namespace {

bool decodeUncompressedU16Fallback(const TiffReader& r,
                                   const ParsedIfd& rawIfd,
                                   const DngMetadata& meta,
                                   std::vector<uint16_t>& outPixels) {
    if (rawIfd.compression != kCompressionUncompressed || meta.bitsPerSample != 16) {
        return false;
    }
    const size_t channels = meta.samplesPerPixel;
    const size_t totalSamples = static_cast<size_t>(meta.width) * meta.height * channels;
    if (totalSamples == 0 || rawIfd.stripOffsets.empty() ||
        rawIfd.stripOffsets.size() != rawIfd.stripByteCounts.size()) {
        return false;
    }

    outPixels.resize(totalSamples);
    size_t dstIdx = 0;
    for (size_t s = 0; s < rawIfd.stripOffsets.size() && dstIdx < totalSamples; ++s) {
        const size_t off = rawIfd.stripOffsets[s];
        const size_t cnt = rawIfd.stripByteCounts[s];
        if (!r.inBounds(off, cnt)) {
            return false;
        }
        const size_t stripSamples = std::min(cnt / 2u, totalSamples - dstIdx);
        for (size_t k = 0; k < stripSamples; ++k) {
            outPixels[dstIdx++] = r.u16(off + k * 2u);
        }
    }
    return dstIdx == totalSamples;
}

bool decodeWithTinyDng(const uint8_t* data,
                       size_t size,
                       const DngMetadata& meta,
                       std::vector<uint16_t>& outPixels,
                       std::string& err) {
    if (size > static_cast<size_t>(0x7FFFFFFFu)) {
        err = "DNG file exceeds TinyDNG 2GB memory limit";
        return false;
    }

    std::vector<tinydng::FieldInfo> customFields;
    std::vector<tinydng::DNGImage> images;
    std::string warn;
    std::string tdErr;

    bool ok = false;
    try {
        ok = tinydng::LoadDNGFromMemory(
            reinterpret_cast<const char*>(data),
            static_cast<unsigned int>(size),
            customFields,
            &images,
            &warn,
            &tdErr);
    } catch (const std::exception& ex) {
        err = std::string("TinyDNG exception: ") + ex.what();
        return false;
    }

    if (!ok || images.empty()) {
        err = tdErr.empty() ? "TinyDNG failed to decode DNG" : ("TinyDNG: " + tdErr);
        return false;
    }

    // Select the DNGImage matching the primary RAW IFD (width, height, spp) strictly — never
    // copy a mismatched embedded RGB preview IFD into the RAW pixel buffer (P1 #18).
    const tinydng::DNGImage* best = nullptr;
    for (const auto& img : images) {
        if (img.width > 0 && img.height > 0 &&
            static_cast<uint32_t>(img.width) == meta.width &&
            static_cast<uint32_t>(img.height) == meta.height &&
            static_cast<uint32_t>(img.samples_per_pixel) == meta.samplesPerPixel &&
            !img.data.empty()) {
            best = &img;
            break;
        }
    }
    if (!best || best->data.empty()) {
        err = "TinyDNG could not decode primary RAW IFD (" + std::to_string(meta.width) + "x" +
              std::to_string(meta.height) + ", spp=" + std::to_string(meta.samplesPerPixel) + ")";
        return false;
    }

    const size_t expectedSamples =
        static_cast<size_t>(meta.width) * meta.height * meta.samplesPerPixel;
    outPixels.resize(expectedSamples);

    if (best->bits_per_sample == 16 && best->data.size() >= expectedSamples * 2u) {
        std::memcpy(outPixels.data(), best->data.data(), expectedSamples * sizeof(uint16_t));
        return true;
    }
    if (best->bits_per_sample == 8 && best->data.size() >= expectedSamples) {
        for (size_t i = 0; i < expectedSamples; ++i) {
            outPixels[i] = static_cast<uint16_t>(best->data[i]) << 8;
        }
        return true;
    }

    err = "TinyDNG decoded unexpected bit depth (" + std::to_string(best->bits_per_sample) +
          ") or buffer size (" + std::to_string(best->data.size()) + ")";
    return false;
}

} // namespace

DngLoadResult loadDngFromMemory(const uint8_t* data, size_t size) {
    DngLoadResult result;
    if (!data || size < 8) {
        result.error = "DNG buffer is null or smaller than 8-byte TIFF header";
        return result;
    }

    TiffReader reader;
    reader.data = data;
    reader.size = size;
    if (data[0] == 'I' && data[1] == 'I') {
        reader.littleEndian = true;
    } else if (data[0] == 'M' && data[1] == 'M') {
        reader.littleEndian = false;
    } else {
        result.error = "Invalid TIFF byte-order marker (expected II or MM)";
        return result;
    }

    const uint16_t magic = reader.u16(2);
    if (magic != 42u) {
        result.error = "Unsupported TIFF magic number: " + std::to_string(magic);
        return result;
    }

    const uint32_t ifd0Offset = reader.u32(4);
    std::set<uint32_t> visited;
    std::vector<ParsedIfd> ifds;
    ExifMeta exif;
    parseIfdRecursive(reader, ifd0Offset, visited, ifds, exif);

    if (ifds.empty()) {
        result.error = "No valid TIFF IFDs found in DNG";
        return result;
    }

    // Pick the primary RAW IFD: prefer NewSubfileType==0 + CFA/LinearRaw + largest resolution
    size_t bestIdx = 0;
    int64_t bestScore = -1;
    for (size_t i = 0; i < ifds.size(); ++i) {
        const auto& ifd = ifds[i];
        if (ifd.width == 0 || ifd.height == 0) continue;
        int64_t score = static_cast<int64_t>(ifd.width) * static_cast<int64_t>(ifd.height);
        if (ifd.photometric == kPhotometricCfa || ifd.photometric == kPhotometricLinearRaw) {
            score += 100000000000LL;
        }
        if (!ifd.hasNewSubfileType || ifd.newSubfileType == 0) {
            score += 10000000000LL;
        }
        if (ifd.bitsPerSample > 8) {
            score += 1000000000LL;
        }
        if (score > bestScore) {
            bestScore = score;
            bestIdx = i;
        }
    }

    const ParsedIfd& ifd0 = ifds[0];
    const ParsedIfd& rawIfd = ifds[bestIdx];

    DngMetadata& meta = result.image.meta;
    meta.width = rawIfd.width;
    meta.height = rawIfd.height;
    meta.compression = rawIfd.compression != 0 ? rawIfd.compression : kCompressionUncompressed;
    meta.photometric = rawIfd.photometric != 0 ? rawIfd.photometric : kPhotometricCfa;
    meta.samplesPerPixel = rawIfd.samplesPerPixel != 0 ? rawIfd.samplesPerPixel : 1u;
    meta.bitsPerSample = rawIfd.bitsPerSample != 0 ? rawIfd.bitsPerSample : 16u;
    meta.orientation = rawIfd.orientation != 0 ? rawIfd.orientation
                     : (ifd0.orientation != 0 ? ifd0.orientation : 1u);

    // Upfront DNG structure validation (zero hardcoded megapixel caps — P1 #18)
    if (meta.width == 0u || meta.height == 0u) {
        result.error = "DNG primary IFD has zero width or height";
        return result;
    }
    if (meta.samplesPerPixel != 1u && meta.samplesPerPixel != 3u) {
        result.error = "Unsupported DNG SamplesPerPixel: " + std::to_string(meta.samplesPerPixel) +
                       " (expected 1-channel Bayer CFA or 3-channel LinearRaw)";
        return result;
    }
    if (meta.bitsPerSample < 8u || meta.bitsPerSample > 16u) {
        result.error = "Unsupported DNG BitsPerSample: " + std::to_string(meta.bitsPerSample) +
                       " (expected 8..16-bit integer RAW)";
        return result;
    }

    if (meta.photometric == kPhotometricLinearRaw || meta.samplesPerPixel == 3u) {
        meta.format = RawPixelFormat::LINEAR_RAW_RGB16;
        meta.cfaPattern = CfaPattern::NONE;
    } else {
        meta.format = RawPixelFormat::BAYER_CFA_U16;
        meta.cfaPattern = rawIfd.hasCfaPattern ? rawIfd.cfaPattern
                        : (ifd0.hasCfaPattern ? ifd0.cfaPattern : CfaPattern::RGGB);
    }

    auto setActiveAreaValidated = [&](const std::array<uint32_t, 4>& aa) -> bool {
        if (aa[2] > aa[0] && aa[3] > aa[1] && aa[2] <= meta.height && aa[3] <= meta.width) {
            meta.activeTop = aa[0];
            meta.activeLeft = aa[1];
            meta.activeBottom = aa[2];
            meta.activeRight = aa[3];
            return true;
        }
        return false;
    };

    bool activeValid = false;
    if (rawIfd.hasActiveArea) {
        activeValid = setActiveAreaValidated(rawIfd.activeArea);
    }
    if (!activeValid && ifd0.hasActiveArea) {
        activeValid = setActiveAreaValidated(ifd0.activeArea);
    }
    if (!activeValid) {
        meta.activeTop = 0;
        meta.activeLeft = 0;
        meta.activeBottom = meta.height;
        meta.activeRight = meta.width;
    }

    // Resolve BlackLevel using SamplesPerPixel and BlackLevelRepeatDim (tag 50713)
    const ParsedIfd* blIfd = rawIfd.hasBlackLevel ? &rawIfd : (ifd0.hasBlackLevel ? &ifd0 : nullptr);
    if (blIfd && !blIfd->blackLevelRaw.empty()) {
        const auto& vals = blIfd->blackLevelRaw;
        const std::array<uint32_t, 2> repDim =
            blIfd->hasBlackLevelRepeatDim ? blIfd->blackLevelRepeatDim :
            (ifd0.hasBlackLevelRepeatDim ? ifd0.blackLevelRepeatDim : std::array<uint32_t, 2>{1u, 1u});

        if (vals.size() == 1) {
            meta.blackLevel.fill(static_cast<float>(vals[0]));
        } else if (meta.samplesPerPixel == 3u) {
            // LinearRaw (3-plane interleaved per repeat cell: [row][col][plane])
            if (vals.size() % 3u == 0u) {
                const size_t cellCount = vals.size() / 3u;
                double sumPlane[3] = {0.0, 0.0, 0.0};
                for (size_t c = 0; c < cellCount; ++c) {
                    sumPlane[0] += vals[c * 3u + 0u];
                    sumPlane[1] += vals[c * 3u + 1u];
                    sumPlane[2] += vals[c * 3u + 2u];
                }
                const double inv = 1.0 / static_cast<double>(cellCount);
                meta.blackLevel = {
                    static_cast<float>(sumPlane[0] * inv),
                    static_cast<float>(sumPlane[1] * inv),
                    static_cast<float>(sumPlane[2] * inv),
                    static_cast<float>(sumPlane[1] * inv)
                };
            } else {
                meta.blackLevel = {
                    static_cast<float>(vals[0]),
                    static_cast<float>(vals[1 % vals.size()]),
                    static_cast<float>(vals[2 % vals.size()]),
                    static_cast<float>(vals[1 % vals.size()])
                };
            }
        } else {
            // 1-channel Bayer CFA: map repeat pattern onto 2x2 CFA phase quad
            const uint32_t rRows = repDim[0];
            const uint32_t rCols = repDim[1];
            if (rRows >= 2u && rCols >= 2u &&
                vals.size() >= static_cast<size_t>(rRows) * static_cast<size_t>(rCols)) {
                double phaseSum[4] = {0.0, 0.0, 0.0, 0.0};
                uint32_t phaseCnt[4] = {0u, 0u, 0u, 0u};
                for (uint32_t rr = 0; rr < rRows; ++rr) {
                    for (uint32_t cc = 0; cc < rCols; ++cc) {
                        const uint32_t phase = ((rr & 1u) << 1u) | (cc & 1u);
                        phaseSum[phase] += vals[static_cast<size_t>(rr) * rCols + cc];
                        ++phaseCnt[phase];
                    }
                }
                for (size_t k = 0; k < 4; ++k) {
                    meta.blackLevel[k] = phaseCnt[k] > 0
                        ? static_cast<float>(phaseSum[k] / static_cast<double>(phaseCnt[k]))
                        : 0.f;
                }
            } else {
                for (size_t k = 0; k < 4; ++k) {
                    meta.blackLevel[k] = static_cast<float>(vals[k % vals.size()]);
                }
            }
        }
    }

    if (rawIfd.hasWhiteLevel) {
        meta.whiteLevel = rawIfd.whiteLevel;
    } else if (ifd0.hasWhiteLevel) {
        meta.whiteLevel = ifd0.whiteLevel;
    } else if (meta.bitsPerSample > 0 && meta.bitsPerSample <= 16) {
        const float maxVal = static_cast<float>((1u << meta.bitsPerSample) - 1u);
        meta.whiteLevel.fill(maxVal);
    }

    // DNG camera-wide calibration tags usually live in IFD0, with RAW IFD override if present
    auto pickFromRawOrIfd0 = [&](auto getter, auto hasGetter, auto& dst, bool& hasDst) {
        if (hasGetter(rawIfd)) {
            dst = getter(rawIfd);
            hasDst = true;
        } else if (hasGetter(ifd0)) {
            dst = getter(ifd0);
            hasDst = true;
        }
    };

    bool dummy = false;
    pickFromRawOrIfd0([](const ParsedIfd& x) { return x.analogBalance; },
                      [](const ParsedIfd& x) { return x.hasAnalogBalance; },
                      meta.analogBalance, dummy);
    pickFromRawOrIfd0([](const ParsedIfd& x) { return x.asShotNeutral; },
                      [](const ParsedIfd& x) { return x.hasAsShotNeutral; },
                      meta.asShotNeutral, dummy);
    pickFromRawOrIfd0([](const ParsedIfd& x) { return x.baselineExposure; },
                      [](const ParsedIfd& x) { return x.hasBaselineExposure; },
                      meta.baselineExposure, dummy);
    pickFromRawOrIfd0([](const ParsedIfd& x) { return x.calibIllum1; },
                      [](const ParsedIfd& x) { return x.hasCalibIllum1; },
                      meta.calibrationIlluminant1, dummy);
    pickFromRawOrIfd0([](const ParsedIfd& x) { return x.calibIllum2; },
                      [](const ParsedIfd& x) { return x.hasCalibIllum2; },
                      meta.calibrationIlluminant2, dummy);

    pickFromRawOrIfd0([](const ParsedIfd& x) { return x.colorMatrix1; },
                      [](const ParsedIfd& x) { return x.hasColorMatrix1; },
                      meta.colorMatrix1, meta.hasColorMatrix1);
    pickFromRawOrIfd0([](const ParsedIfd& x) { return x.colorMatrix2; },
                      [](const ParsedIfd& x) { return x.hasColorMatrix2; },
                      meta.colorMatrix2, meta.hasColorMatrix2);
    pickFromRawOrIfd0([](const ParsedIfd& x) { return x.cameraCalib1; },
                      [](const ParsedIfd& x) { return x.hasCameraCalib1; },
                      meta.cameraCalibration1, meta.hasCameraCalibration1);
    pickFromRawOrIfd0([](const ParsedIfd& x) { return x.cameraCalib2; },
                      [](const ParsedIfd& x) { return x.hasCameraCalib2; },
                      meta.cameraCalibration2, meta.hasCameraCalibration2);
    pickFromRawOrIfd0([](const ParsedIfd& x) { return x.forwardMatrix1; },
                      [](const ParsedIfd& x) { return x.hasForwardMatrix1; },
                      meta.forwardMatrix1, meta.hasForwardMatrix1);
    pickFromRawOrIfd0([](const ParsedIfd& x) { return x.forwardMatrix2; },
                      [](const ParsedIfd& x) { return x.hasForwardMatrix2; },
                      meta.forwardMatrix2, meta.hasForwardMatrix2);

    meta.make = !rawIfd.make.empty() ? rawIfd.make : ifd0.make;
    meta.model = !rawIfd.model.empty() ? rawIfd.model : ifd0.model;
    meta.software = !rawIfd.software.empty() ? rawIfd.software : ifd0.software;
    meta.profileName = !rawIfd.profileName.empty() ? rawIfd.profileName : ifd0.profileName;
    if (!exif.dateTimeOriginal.empty()) {
        meta.dateTimeOriginal = exif.dateTimeOriginal;
    } else if (!exif.dateTimeDigitized.empty()) {
        meta.dateTimeOriginal = exif.dateTimeDigitized;
    } else if (!rawIfd.dateTime.empty()) {
        meta.dateTimeOriginal = rawIfd.dateTime;
    } else {
        meta.dateTimeOriginal = ifd0.dateTime;
    }

    meta.exposureTimeSec = exif.exposureTimeSec;
    meta.iso = exif.iso;
    meta.fNumber = exif.fNumber;
    meta.focalLengthMm = exif.focalLengthMm;

    // Parse Big-Endian OpcodeList2 GainMaps (tag 0xC741 / 51009)
    const ParsedIfd* opIfd = rawIfd.hasOpcodeList2 ? &rawIfd : (ifd0.hasOpcodeList2 ? &ifd0 : nullptr);
    if (opIfd) {
        std::string opErr;
        if (!parseOpcodeList2GainMaps(data + opIfd->opcodeList2Offset,
                                      opIfd->opcodeList2Size,
                                      meta.opcodeList2GainMaps,
                                      &opErr)) {
            result.error = "OpcodeList2 parse error: " + opErr;
            return result;
        }
    }

    // Dual-format pixel decoder dispatch
    std::string decodeErr;
    if (meta.compression == kCompressionJpegXl) {
        if (!decodeJxlRawImage(reader, rawIfd, meta, result.image.pixels, decodeErr)) {
            result.error = "JPEG-XL DNG decode failed: " + decodeErr;
            return result;
        }
    } else {
        if (!decodeWithTinyDng(data, size, meta, result.image.pixels, decodeErr)) {
            if (!decodeUncompressedU16Fallback(reader, rawIfd, meta, result.image.pixels)) {
                result.error = decodeErr;
                return result;
            }
        }
    }

    // Apply DNG LinearizationTable (tag 50712) cleanly right after decoding pixels
    const ParsedIfd* linIfd = rawIfd.hasLinearizationTable
        ? &rawIfd
        : (ifd0.hasLinearizationTable ? &ifd0 : nullptr);
    if (linIfd && !linIfd->linearizationTable.empty()) {
        const auto& lut = linIfd->linearizationTable;
        const size_t maxIdx = lut.size() - 1u;
        for (uint16_t& px : result.image.pixels) {
            px = lut[std::min<size_t>(px, maxIdx)];
        }
    }

    result.ok = true;
    return result;
}

DngLoadResult loadDngFromFile(const std::string& path) {
    DngLoadResult result;
    std::ifstream ifs(path, std::ios::binary | std::ios::ate);
    if (!ifs) {
        result.error = "Failed to open DNG file: " + path;
        return result;
    }
    const std::streamsize fileSize = ifs.tellg();
    if (fileSize <= 0) {
        result.error = "DNG file is empty: " + path;
        return result;
    }
    ifs.seekg(0, std::ios::beg);

    std::vector<uint8_t> buffer(static_cast<size_t>(fileSize));
    if (!ifs.read(reinterpret_cast<char*>(buffer.data()), fileSize)) {
        result.error = "Failed to read DNG file: " + path;
        return result;
    }

    return loadDngFromMemory(buffer.data(), buffer.size());
}

} // namespace agx
