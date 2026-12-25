#include "dng_internal.h"

#include <algorithm>
#include <array>
#include <cstdint>
#include <set>
#include <string>
#include <vector>

namespace agx::dng_internal {
namespace {

size_t tiffTypeSize(uint16_t type) {
    switch (type) {
        case 1:  // BYTE
        case 2:  // ASCII
        case 6:  // SBYTE
        case 7:  // UNDEFINED
            return 1;
        case 3:  // SHORT
        case 8:  // SSHORT
            return 2;
        case 4:  // LONG
        case 9:  // SLONG
        case 11: // FLOAT
        case 13: // IFD
            return 4;
        case 5:  // RATIONAL
        case 10: // SRATIONAL
        case 12: // DOUBLE
            return 8;
        default:
            return 0;
    }
}

struct TagEntry {
    uint16_t tag = 0;
    uint16_t type = 0;
    uint32_t count = 0;
    size_t dataOffset = 0;
    size_t byteLength = 0;
};

std::vector<double> readNumericArray(const TiffReader& r, const TagEntry& e, size_t maxCount = 64) {
    std::vector<double> out;
    const size_t elemSize = tiffTypeSize(e.type);
    if (elemSize == 0 || e.count == 0) {
        return out;
    }
    const size_t n = std::min<size_t>(e.count, maxCount);
    if (!r.inBounds(e.dataOffset, n * elemSize)) {
        return out;
    }
    out.reserve(n);
    for (size_t i = 0; i < n; ++i) {
        const size_t off = e.dataOffset + i * elemSize;
        switch (e.type) {
            case 1:  out.push_back(static_cast<double>(r.data[off])); break;
            case 6:  out.push_back(static_cast<double>(static_cast<int8_t>(r.data[off]))); break;
            case 3:  out.push_back(static_cast<double>(r.u16(off))); break;
            case 8:  out.push_back(static_cast<double>(r.i16(off))); break;
            case 4:
            case 13: out.push_back(static_cast<double>(r.u32(off))); break;
            case 9:  out.push_back(static_cast<double>(r.i32(off))); break;
            case 5: {
                const uint32_t num = r.u32(off);
                const uint32_t den = r.u32(off + 4);
                out.push_back(den != 0 ? static_cast<double>(num) / static_cast<double>(den) : 0.0);
                break;
            }
            case 10: {
                const int32_t num = r.i32(off);
                const int32_t den = r.i32(off + 4);
                out.push_back(den != 0 ? static_cast<double>(num) / static_cast<double>(den) : 0.0);
                break;
            }
            case 11: out.push_back(static_cast<double>(r.f32(off))); break;
            case 12: out.push_back(r.f64(off)); break;
            default: break;
        }
    }
    return out;
}

std::vector<uint32_t> readU32Array(const TiffReader& r, const TagEntry& e) {
    std::vector<uint32_t> out;
    const size_t elemSize = tiffTypeSize(e.type);
    if (elemSize == 0 || e.count == 0) {
        return out;
    }
    if (!r.inBounds(e.dataOffset, static_cast<size_t>(e.count) * elemSize)) {
        return out;
    }
    out.reserve(e.count);
    for (uint32_t i = 0; i < e.count; ++i) {
        const size_t off = e.dataOffset + static_cast<size_t>(i) * elemSize;
        switch (e.type) {
            case 1:  out.push_back(r.data[off]); break;
            case 3:  out.push_back(r.u16(off)); break;
            case 4:
            case 13: out.push_back(r.u32(off)); break;
            default: break;
        }
    }
    return out;
}

std::string readAsciiString(const TiffReader& r, const TagEntry& e) {
    if (e.count == 0 || !r.inBounds(e.dataOffset, e.count)) {
        return {};
    }
    size_t len = e.count;
    while (len > 0 && r.data[e.dataOffset + len - 1] == '\0') {
        --len;
    }
    return std::string(reinterpret_cast<const char*>(r.data + e.dataOffset), len);
}

CfaPattern decodeCfaPattern4(const uint8_t p[4]) {
    if (p[0] == 0 && p[1] == 1 && p[2] == 1 && p[3] == 2) return CfaPattern::RGGB;
    if (p[0] == 1 && p[1] == 0 && p[2] == 2 && p[3] == 1) return CfaPattern::GRBG;
    if (p[0] == 1 && p[1] == 2 && p[2] == 0 && p[3] == 1) return CfaPattern::GBRG;
    if (p[0] == 2 && p[1] == 1 && p[2] == 1 && p[3] == 0) return CfaPattern::BGGR;
    return CfaPattern::RGGB;
}

bool parseExifIfd(const TiffReader& r, uint32_t offset, ExifMeta& exif) {
    if (offset == 0 || !r.inBounds(offset, 2)) {
        return false;
    }
    const uint16_t count = r.u16(offset);
    if (!r.inBounds(offset + 2, static_cast<size_t>(count) * 12u)) {
        return false;
    }
    for (uint16_t i = 0; i < count; ++i) {
        const size_t entryOff = offset + 2u + static_cast<size_t>(i) * 12u;
        TagEntry e;
        e.tag = r.u16(entryOff);
        e.type = r.u16(entryOff + 2);
        e.count = r.u32(entryOff + 4);
        const size_t elemSize = tiffTypeSize(e.type);
        e.byteLength = static_cast<size_t>(e.count) * elemSize;
        e.dataOffset = (e.byteLength <= 4) ? (entryOff + 8) : static_cast<size_t>(r.u32(entryOff + 8));

        if (e.tag == 33434) { // ExposureTime
            auto v = readNumericArray(r, e, 1);
            if (!v.empty() && v[0] > 0.0) exif.exposureTimeSec = static_cast<float>(v[0]);
        } else if (e.tag == 33437) { // FNumber
            auto v = readNumericArray(r, e, 1);
            if (!v.empty() && v[0] > 0.0) exif.fNumber = static_cast<float>(v[0]);
        } else if (e.tag == 34855) { // ISOSpeedRatings / PhotographicSensitivity
            auto v = readNumericArray(r, e, 1);
            if (!v.empty() && v[0] > 0.0) exif.iso = static_cast<uint32_t>(std::lround(v[0]));
        } else if (e.tag == 36867) { // DateTimeOriginal (0x9003)
            std::string s = readAsciiString(r, e);
            if (!s.empty()) exif.dateTimeOriginal = std::move(s);
        } else if (e.tag == 36868) { // DateTimeDigitized (0x9004)
            std::string s = readAsciiString(r, e);
            if (!s.empty()) exif.dateTimeDigitized = std::move(s);
        } else if (e.tag == 37386) { // FocalLength
            auto v = readNumericArray(r, e, 1);
            if (!v.empty() && v[0] > 0.0) exif.focalLengthMm = static_cast<float>(v[0]);
        }
    }
    return true;
}

} // namespace

void parseIfdRecursive(const TiffReader& r,
                       uint32_t offset,
                       std::set<uint32_t>& visited,
                       std::vector<ParsedIfd>& outIfds,
                       ExifMeta& outExif) {
    if (offset == 0 || visited.count(offset) > 0 || !r.inBounds(offset, 2)) {
        return;
    }
    visited.insert(offset);

    const uint16_t count = r.u16(offset);
    const size_t entriesBytes = static_cast<size_t>(count) * 12u;
    if (!r.inBounds(offset + 2u, entriesBytes + 4u)) {
        return;
    }

    ParsedIfd ifd;
    for (uint16_t i = 0; i < count; ++i) {
        const size_t entryOff = offset + 2u + static_cast<size_t>(i) * 12u;
        TagEntry e;
        e.tag = r.u16(entryOff);
        e.type = r.u16(entryOff + 2);
        e.count = r.u32(entryOff + 4);
        const size_t elemSize = tiffTypeSize(e.type);
        e.byteLength = static_cast<size_t>(e.count) * elemSize;
        e.dataOffset = (e.byteLength <= 4) ? (entryOff + 8) : static_cast<size_t>(r.u32(entryOff + 8));

        auto readMat3 = [&](std::array<float, 9>& dst, bool& flag) {
            auto vals = readNumericArray(r, e, 9);
            if (vals.size() == 9) {
                for (size_t k = 0; k < 9; ++k) {
                    dst[k] = static_cast<float>(vals[k]);
                }
                flag = true;
            }
        };

        switch (e.tag) {
            case 254: { // NewSubfileType
                auto v = readU32Array(r, e);
                if (!v.empty()) { ifd.newSubfileType = v[0]; ifd.hasNewSubfileType = true; }
                break;
            }
            case 256: { // ImageWidth
                auto v = readU32Array(r, e);
                if (!v.empty()) ifd.width = v[0];
                break;
            }
            case 257: { // ImageLength
                auto v = readU32Array(r, e);
                if (!v.empty()) ifd.height = v[0];
                break;
            }
            case 258: { // BitsPerSample
                auto v = readU32Array(r, e);
                if (!v.empty()) ifd.bitsPerSample = v[0];
                break;
            }
            case 259: { // Compression
                auto v = readU32Array(r, e);
                if (!v.empty()) ifd.compression = v[0];
                break;
            }
            case 262: { // PhotometricInterpretation
                auto v = readU32Array(r, e);
                if (!v.empty()) ifd.photometric = v[0];
                break;
            }
            case 271: ifd.make = readAsciiString(r, e); break;
            case 272: ifd.model = readAsciiString(r, e); break;
            case 273: ifd.stripOffsets = readU32Array(r, e); break;
            case 274: { // Orientation
                auto v = readU32Array(r, e);
                if (!v.empty()) ifd.orientation = v[0];
                break;
            }
            case 277: { // SamplesPerPixel
                auto v = readU32Array(r, e);
                if (!v.empty()) ifd.samplesPerPixel = v[0];
                break;
            }
            case 278: { // RowsPerStrip
                auto v = readU32Array(r, e);
                if (!v.empty()) ifd.rowsPerStrip = v[0];
                break;
            }
            case 279: ifd.stripByteCounts = readU32Array(r, e); break;
            case 284: { // PlanarConfiguration
                auto v = readU32Array(r, e);
                if (!v.empty()) ifd.planarConfiguration = v[0];
                break;
            }
            case 305: ifd.software = readAsciiString(r, e); break;
            case 306: ifd.dateTime = readAsciiString(r, e); break;
            case 322: { // TileWidth
                auto v = readU32Array(r, e);
                if (!v.empty()) ifd.tileWidth = v[0];
                break;
            }
            case 323: { // TileLength
                auto v = readU32Array(r, e);
                if (!v.empty()) ifd.tileLength = v[0];
                break;
            }
            case 324: ifd.tileOffsets = readU32Array(r, e); break;
            case 325: ifd.tileByteCounts = readU32Array(r, e); break;
            case 330: ifd.subIfdOffsets = readU32Array(r, e); break;
            case 33422: { // CFAPattern
                if (e.count >= 4 && r.inBounds(e.dataOffset, 4)) {
                    ifd.cfaPattern = decodeCfaPattern4(r.data + e.dataOffset);
                    ifd.hasCfaPattern = true;
                }
                break;
            }
            case 34665: { // ExifIFD
                auto v = readU32Array(r, e);
                if (!v.empty()) ifd.exifIfdOffset = v[0];
                break;
            }
            case 50712: { // LinearizationTable (SHORT LUT)
                auto v = readU32Array(r, e);
                if (!v.empty() && v.size() <= 65536u) {
                    ifd.linearizationTable.resize(v.size());
                    for (size_t k = 0; k < v.size(); ++k) {
                        ifd.linearizationTable[k] = static_cast<uint16_t>(std::min(v[k], 65535u));
                    }
                    ifd.hasLinearizationTable = true;
                }
                break;
            }
            case 50713: { // BlackLevelRepeatDim (SHORT[2]: rows, cols)
                auto v = readU32Array(r, e);
                if (v.size() >= 2 && v[0] >= 1u && v[1] >= 1u) {
                    ifd.blackLevelRepeatDim = {v[0], v[1]};
                    ifd.hasBlackLevelRepeatDim = true;
                }
                break;
            }
            case 50714: { // BlackLevel (resolved after IFD parse using SamplesPerPixel & BlackLevelRepeatDim)
                auto vals = readNumericArray(r, e, 64);
                if (!vals.empty()) {
                    ifd.blackLevelRaw = std::move(vals);
                    ifd.hasBlackLevel = true;
                }
                break;
            }
            case 50717: { // WhiteLevel
                auto vals = readNumericArray(r, e, 16);
                if (!vals.empty()) {
                    ifd.hasWhiteLevel = true;
                    if (vals.size() == 1) {
                        ifd.whiteLevel.fill(static_cast<float>(vals[0]));
                    } else if (vals.size() == 3) {
                        ifd.whiteLevel = {
                            static_cast<float>(vals[0]),
                            static_cast<float>(vals[1]),
                            static_cast<float>(vals[2]),
                            static_cast<float>(vals[1])
                        };
                    } else {
                        for (size_t k = 0; k < 4; ++k) {
                            ifd.whiteLevel[k] = static_cast<float>(vals[k % vals.size()]);
                        }
                    }
                }
                break;
            }
            case 50721: readMat3(ifd.colorMatrix1, ifd.hasColorMatrix1); break;
            case 50722: readMat3(ifd.colorMatrix2, ifd.hasColorMatrix2); break;
            case 50723: readMat3(ifd.cameraCalib1, ifd.hasCameraCalib1); break;
            case 50724: readMat3(ifd.cameraCalib2, ifd.hasCameraCalib2); break;
            case 50727: { // AnalogBalance (RATIONAL[3])
                auto vals = readNumericArray(r, e, 3);
                if (vals.size() == 3 && vals[0] > 1e-5 && vals[1] > 1e-5 && vals[2] > 1e-5) {
                    ifd.analogBalance = {
                        static_cast<float>(vals[0]),
                        static_cast<float>(vals[1]),
                        static_cast<float>(vals[2])
                    };
                    ifd.hasAnalogBalance = true;
                }
                break;
            }
            case 50728: { // AsShotNeutral
                auto vals = readNumericArray(r, e, 3);
                if (vals.size() == 3) {
                    ifd.asShotNeutral = {
                        static_cast<float>(vals[0]),
                        static_cast<float>(vals[1]),
                        static_cast<float>(vals[2])
                    };
                    ifd.hasAsShotNeutral = true;
                }
                break;
            }
            case 50730: { // BaselineExposure (SRATIONAL, EV)
                auto vals = readNumericArray(r, e, 1);
                if (!vals.empty() && std::isfinite(vals[0])) {
                    ifd.baselineExposure = static_cast<float>(vals[0]);
                    ifd.hasBaselineExposure = true;
                }
                break;
            }
            case 50778: { // CalibrationIlluminant1
                auto v = readU32Array(r, e);
                if (!v.empty()) { ifd.calibIllum1 = v[0]; ifd.hasCalibIllum1 = true; }
                break;
            }
            case 50779: { // CalibrationIlluminant2
                auto v = readU32Array(r, e);
                if (!v.empty()) { ifd.calibIllum2 = v[0]; ifd.hasCalibIllum2 = true; }
                break;
            }
            case 50829: { // ActiveArea (top, left, bottom, right)
                auto v = readU32Array(r, e);
                if (v.size() >= 4) {
                    ifd.activeArea = {v[0], v[1], v[2], v[3]};
                    ifd.hasActiveArea = true;
                }
                break;
            }
            case 50936: ifd.profileName = readAsciiString(r, e); break;
            case 50964: readMat3(ifd.forwardMatrix1, ifd.hasForwardMatrix1); break;
            case 50965: readMat3(ifd.forwardMatrix2, ifd.hasForwardMatrix2); break;
            case 51009: { // OpcodeList2 (0xC741)
                if (e.byteLength > 0 && r.inBounds(e.dataOffset, e.byteLength)) {
                    ifd.hasOpcodeList2 = true;
                    ifd.opcodeList2Offset = e.dataOffset;
                    ifd.opcodeList2Size = e.byteLength;
                }
                break;
            }
            default:
                break;
        }
    }

    const uint32_t nextIfdOffset = r.u32(offset + 2u + entriesBytes);
    const std::vector<uint32_t> subIfds = ifd.subIfdOffsets;
    const uint32_t exifOff = ifd.exifIfdOffset;

    outIfds.push_back(std::move(ifd));

    if (exifOff != 0) {
        parseExifIfd(r, exifOff, outExif);
    }
    for (uint32_t subOff : subIfds) {
        parseIfdRecursive(r, subOff, visited, outIfds, outExif);
    }
    if (nextIfdOffset != 0) {
        parseIfdRecursive(r, nextIfdOffset, visited, outIfds, outExif);
    }
}

} // namespace agx::dng_internal
