#pragma once

#include <cstdint>
#include <string>
#include <vector>

namespace agx::android_export {

struct ExifExportMeta {
    std::string make = "Android";
    std::string model = "StrataDevice";
    std::string software = "Strata 0.1.2";
    std::string stockName = "Portra 400";
    std::string emulsionMode = "Hybrid";
    std::string lensProfileName = "Native (Off)";
    float pushPullStops = 0.0f;
    std::string imageDescription; // Optional override; if empty, auto-formatted from stock/lens/pushPull
    uint32_t width = 0;
    uint32_t height = 0;
    uint16_t orientation = 1; // EXIF 1..8
    float exposureTimeSec = 0.0f;
    float fNumber = 0.0f;
    uint32_t iso = 0;
    float focalLengthMm = 0.0f;
    bool isSrgbColorSpace = false; // true -> ColorSpace=1 (sRGB), false -> 65535 (Uncalibrated/P3)
};

// Formats Strata's canonical EXIF ImageDescription / UserComment string.
std::string formatExifDescription(const ExifExportMeta& meta);

// Builds a Big-Endian TIFF EXIF block (starts with "MM\x00\x2A").
std::vector<uint8_t> buildExifTiffPayload(const ExifExportMeta& meta);

// Builds JPEG APP1 EXIF payload ("Exif\0\0" + TIFF EXIF block).
std::vector<uint8_t> buildJpegExifApp1Payload(const ExifExportMeta& meta);

} // namespace agx::android_export
