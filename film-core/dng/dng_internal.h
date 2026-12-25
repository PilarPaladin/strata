#pragma once

#include <agx/dng_types.h>

#include <array>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <set>
#include <string>
#include <vector>

namespace agx::dng_internal {

constexpr uint32_t kCompressionUncompressed = 1u;
constexpr uint32_t kCompressionJpegXl = 52546u; // 0xCD42 (DNG 1.7 JPEG-XL)
constexpr uint32_t kPhotometricCfa = 32803u;
constexpr uint32_t kPhotometricLinearRaw = 34892u;

struct TiffReader {
    const uint8_t* data = nullptr;
    size_t size = 0;
    bool littleEndian = true;

    bool inBounds(size_t offset, size_t len) const {
        return offset <= size && len <= (size - offset);
    }

    uint16_t u16(size_t off) const {
        if (!inBounds(off, 2)) return 0;
        if (littleEndian) {
            return static_cast<uint16_t>(data[off] | (static_cast<uint16_t>(data[off + 1]) << 8));
        }
        return static_cast<uint16_t>((static_cast<uint16_t>(data[off]) << 8) | data[off + 1]);
    }

    int16_t i16(size_t off) const {
        return static_cast<int16_t>(u16(off));
    }

    uint32_t u32(size_t off) const {
        if (!inBounds(off, 4)) return 0;
        if (littleEndian) {
            return static_cast<uint32_t>(data[off]) |
                   (static_cast<uint32_t>(data[off + 1]) << 8) |
                   (static_cast<uint32_t>(data[off + 2]) << 16) |
                   (static_cast<uint32_t>(data[off + 3]) << 24);
        }
        return (static_cast<uint32_t>(data[off]) << 24) |
               (static_cast<uint32_t>(data[off + 1]) << 16) |
               (static_cast<uint32_t>(data[off + 2]) << 8) |
               (static_cast<uint32_t>(data[off + 3]));
    }

    int32_t i32(size_t off) const {
        return static_cast<int32_t>(u32(off));
    }

    float f32(size_t off) const {
        const uint32_t bits = u32(off);
        float val = 0.f;
        std::memcpy(&val, &bits, sizeof(float));
        return val;
    }

    double f64(size_t off) const {
        if (!inBounds(off, 8)) return 0.0;
        uint64_t bits = 0;
        if (littleEndian) {
            bits = static_cast<uint64_t>(u32(off)) |
                   (static_cast<uint64_t>(u32(off + 4)) << 32);
        } else {
            bits = (static_cast<uint64_t>(u32(off)) << 32) |
                   static_cast<uint64_t>(u32(off + 4));
        }
        double val = 0.0;
        std::memcpy(&val, &bits, sizeof(double));
        return val;
    }
};

struct ParsedIfd {
    uint32_t newSubfileType = 0;
    bool hasNewSubfileType = false;
    uint32_t width = 0;
    uint32_t height = 0;
    uint32_t bitsPerSample = 0;
    uint32_t compression = 0;
    uint32_t photometric = 0;
    uint32_t samplesPerPixel = 0;
    uint32_t planarConfiguration = 1;
    uint32_t orientation = 0;
    uint32_t rowsPerStrip = 0;
    uint32_t tileWidth = 0;
    uint32_t tileLength = 0;

    std::vector<uint32_t> stripOffsets;
    std::vector<uint32_t> stripByteCounts;
    std::vector<uint32_t> tileOffsets;
    std::vector<uint32_t> tileByteCounts;

    bool hasActiveArea = false;
    std::array<uint32_t, 4> activeArea{0, 0, 0, 0};

    bool hasCfaPattern = false;
    CfaPattern cfaPattern = CfaPattern::RGGB;

    bool hasBlackLevel = false;
    std::vector<double> blackLevelRaw;
    bool hasBlackLevelRepeatDim = false;
    std::array<uint32_t, 2> blackLevelRepeatDim{1u, 1u};

    bool hasLinearizationTable = false;
    std::vector<uint16_t> linearizationTable;

    bool hasWhiteLevel = false;
    std::array<float, 4> whiteLevel{65535.f, 65535.f, 65535.f, 65535.f};

    bool hasAnalogBalance = false;
    std::array<float, 3> analogBalance{1.f, 1.f, 1.f};

    bool hasAsShotNeutral = false;
    std::array<float, 3> asShotNeutral{1.f, 1.f, 1.f};

    bool hasBaselineExposure = false;
    float baselineExposure = 0.f;

    bool hasCalibIllum1 = false;
    uint32_t calibIllum1 = 21;
    bool hasCalibIllum2 = false;
    uint32_t calibIllum2 = 17;

    bool hasColorMatrix1 = false;
    std::array<float, 9> colorMatrix1{1, 0, 0, 0, 1, 0, 0, 0, 1};
    bool hasColorMatrix2 = false;
    std::array<float, 9> colorMatrix2{1, 0, 0, 0, 1, 0, 0, 0, 1};

    bool hasCameraCalib1 = false;
    std::array<float, 9> cameraCalib1{1, 0, 0, 0, 1, 0, 0, 0, 1};
    bool hasCameraCalib2 = false;
    std::array<float, 9> cameraCalib2{1, 0, 0, 0, 1, 0, 0, 0, 1};

    bool hasForwardMatrix1 = false;
    std::array<float, 9> forwardMatrix1{1, 0, 0, 0, 1, 0, 0, 0, 1};
    bool hasForwardMatrix2 = false;
    std::array<float, 9> forwardMatrix2{1, 0, 0, 0, 1, 0, 0, 0, 1};

    bool hasOpcodeList2 = false;
    size_t opcodeList2Offset = 0;
    size_t opcodeList2Size = 0;

    std::string make;
    std::string model;
    std::string software;
    std::string profileName;
    std::string dateTime;

    std::vector<uint32_t> subIfdOffsets;
    uint32_t exifIfdOffset = 0;
};

struct ExifMeta {
    float exposureTimeSec = 0.f;
    uint32_t iso = 0;
    float fNumber = 0.f;
    float focalLengthMm = 0.f;
    std::string dateTimeOriginal;
    std::string dateTimeDigitized;
};

void parseIfdRecursive(const TiffReader& r,
                       uint32_t offset,
                       std::set<uint32_t>& visited,
                       std::vector<ParsedIfd>& outIfds,
                       ExifMeta& outExif);

bool decodeJxlRawImage(const TiffReader& r,
                       const ParsedIfd& rawIfd,
                       const DngMetadata& meta,
                       std::vector<uint16_t>& outPixels,
                       std::string& err);

} // namespace agx::dng_internal
