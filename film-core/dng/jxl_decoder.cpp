#include "dng_internal.h"

#include <jxl/decode.h>
#include <jxl/decode_cxx.h>
#if defined(AGX_DNG_HAS_JXL_THREADS)
#include <jxl/thread_parallel_runner.h>
#include <jxl/thread_parallel_runner_cxx.h>
#endif

#include <algorithm>
#include <cstdint>
#include <cstring>
#include <string>
#include <vector>

namespace agx::dng_internal {
namespace {

bool decodeJxlCodestreamToU16(const uint8_t* bytes,
                              size_t len,
                              uint32_t expectedChannels,
                              uint32_t& outW,
                              uint32_t& outH,
                              uint32_t& outBitsPerSample,
                              std::vector<uint16_t>& outPixels,
                              std::string& err) {
    outW = 0;
    outH = 0;
    outBitsPerSample = 16;
    outPixels.clear();

    if (!bytes || len == 0) {
        err = "Empty JPEG-XL payload";
        return false;
    }

    auto dec = JxlDecoderMake(nullptr);
    if (!dec) {
        err = "Failed to create JxlDecoder";
        return false;
    }

#if defined(AGX_DNG_HAS_JXL_THREADS)
    auto runner = JxlThreadParallelRunnerMake(nullptr, JxlThreadParallelRunnerDefaultNumWorkerThreads());
    if (runner) {
        JxlDecoderSetParallelRunner(dec.get(), JxlThreadParallelRunner, runner.get());
    }
#endif

    if (JxlDecoderSubscribeEvents(dec.get(), JXL_DEC_BASIC_INFO | JXL_DEC_FULL_IMAGE) != JXL_DEC_SUCCESS) {
        err = "JxlDecoderSubscribeEvents failed";
        return false;
    }

    // Preserve raw orientation from TIFF tag 274 (do not double-rotate inside libjxl)
    JxlDecoderSetKeepOrientation(dec.get(), JXL_TRUE);

    if (JxlDecoderSetInput(dec.get(), bytes, len) != JXL_DEC_SUCCESS) {
        err = "JxlDecoderSetInput failed";
        return false;
    }
    JxlDecoderCloseInput(dec.get());

    JxlBasicInfo info{};
    JxlPixelFormat format{};
    format.num_channels = expectedChannels;
    format.data_type = JXL_TYPE_UINT16;
    format.endianness = JXL_NATIVE_ENDIAN;
    format.align = 0;

    bool gotImage = false;
    for (;;) {
        const JxlDecoderStatus status = JxlDecoderProcessInput(dec.get());
        if (status == JXL_DEC_ERROR) {
            err = "libjxl decoder error";
            return false;
        }
        if (status == JXL_DEC_NEED_MORE_INPUT) {
            err = "libjxl truncated codestream (NEED_MORE_INPUT)";
            return false;
        }
        if (status == JXL_DEC_BASIC_INFO) {
            if (JxlDecoderGetBasicInfo(dec.get(), &info) != JXL_DEC_SUCCESS) {
                err = "JxlDecoderGetBasicInfo failed";
                return false;
            }
            outW = info.xsize;
            outH = info.ysize;
            outBitsPerSample = info.bits_per_sample;
            if (format.num_channels == 0) {
                format.num_channels = info.num_color_channels;
            }
        } else if (status == JXL_DEC_NEED_IMAGE_OUT_BUFFER) {
            size_t bufferSizeBytes = 0;
            if (JxlDecoderImageOutBufferSize(dec.get(), &format, &bufferSizeBytes) != JXL_DEC_SUCCESS) {
                err = "JxlDecoderImageOutBufferSize failed";
                return false;
            }
            const size_t expectedSamples =
                static_cast<size_t>(outW) * static_cast<size_t>(outH) * format.num_channels;
            if (bufferSizeBytes != expectedSamples * sizeof(uint16_t)) {
                err = "libjxl output buffer size mismatch";
                return false;
            }
            outPixels.resize(expectedSamples);
            if (JxlDecoderSetImageOutBuffer(dec.get(), &format, outPixels.data(), bufferSizeBytes) != JXL_DEC_SUCCESS) {
                err = "JxlDecoderSetImageOutBuffer failed";
                return false;
            }
        } else if (status == JXL_DEC_FULL_IMAGE) {
            gotImage = true;
        } else if (status == JXL_DEC_SUCCESS) {
            break;
        } else {
            err = "Unexpected JxlDecoderStatus: " + std::to_string(static_cast<int>(status));
            return false;
        }
    }

    if (!gotImage || outPixels.empty()) {
        err = "libjxl did not produce image frame";
        return false;
    }
    return true;
}

} // namespace

bool decodeJxlRawImage(const TiffReader& r,
                       const ParsedIfd& rawIfd,
                       const DngMetadata& meta,
                       std::vector<uint16_t>& outPixels,
                       std::string& err) {
    const uint32_t width = meta.width;
    const uint32_t height = meta.height;
    const uint32_t channels = meta.samplesPerPixel;
    if (width == 0 || height == 0 || (channels != 1 && channels != 3)) {
        err = "Unsupported JPEG-XL RAW dimensions/channels";
        return false;
    }

    auto maybeShiftBitDepth = [&](std::vector<uint16_t>& buf, uint32_t jxlBps) {
        if (jxlBps > 0 && jxlBps < 16) {
            const uint32_t maxCode = (1u << jxlBps) - 1u;
            if (meta.whiteLevel[0] <= static_cast<float>(maxCode) + 1.f) {
                const uint32_t shift = 16u - jxlBps;
                for (uint16_t& v : buf) {
                    v = static_cast<uint16_t>(v >> shift);
                }
            }
        }
    };

    // Case 1: Tiled JPEG-XL (DNG 1.7 tiled storage)
    if (!rawIfd.tileOffsets.empty() && rawIfd.tileOffsets.size() == rawIfd.tileByteCounts.size() &&
        rawIfd.tileWidth > 0 && rawIfd.tileLength > 0) {
        const uint32_t tilesAcross = (width + rawIfd.tileWidth - 1u) / rawIfd.tileWidth;
        const uint32_t tilesDown = (height + rawIfd.tileLength - 1u) / rawIfd.tileLength;
        const size_t totalTiles = static_cast<size_t>(tilesAcross) * static_cast<size_t>(tilesDown);
        if (rawIfd.tileOffsets.size() < totalTiles) {
            err = "JPEG-XL DNG tile table incomplete";
            return false;
        }

        outPixels.assign(static_cast<size_t>(width) * height * channels, 0u);
        std::vector<uint16_t> tileBuf;

        for (uint32_t ty = 0; ty < tilesDown; ++ty) {
            for (uint32_t tx = 0; tx < tilesAcross; ++tx) {
                const size_t tileIdx = static_cast<size_t>(ty) * tilesAcross + tx;
                const uint32_t off = rawIfd.tileOffsets[tileIdx];
                const uint32_t cnt = rawIfd.tileByteCounts[tileIdx];
                if (!r.inBounds(off, cnt)) {
                    err = "JPEG-XL tile byte range out of bounds";
                    return false;
                }
                uint32_t tw = 0, th = 0, bps = 16;
                if (!decodeJxlCodestreamToU16(r.data + off, cnt, channels, tw, th, bps, tileBuf, err)) {
                    return false;
                }
                maybeShiftBitDepth(tileBuf, bps);

                const uint32_t dstX0 = tx * rawIfd.tileWidth;
                const uint32_t dstY0 = ty * rawIfd.tileLength;
                const uint32_t copyW = std::min(tw, width - dstX0);
                const uint32_t copyH = std::min(th, height - dstY0);
                for (uint32_t row = 0; row < copyH; ++row) {
                    const size_t srcOff = static_cast<size_t>(row) * tw * channels;
                    const size_t dstOff = (static_cast<size_t>(dstY0 + row) * width + dstX0) * channels;
                    std::memcpy(outPixels.data() + dstOff,
                                tileBuf.data() + srcOff,
                                static_cast<size_t>(copyW) * channels * sizeof(uint16_t));
                }
            }
        }
        return true;
    }

    // Case 2: Single-strip JPEG-XL (Samsung Galaxy S23+ Expert RAW / DNG 1.7 layout)
    if (rawIfd.stripOffsets.size() == 1 && rawIfd.stripByteCounts.size() == 1) {
        const uint32_t off = rawIfd.stripOffsets[0];
        const uint32_t cnt = rawIfd.stripByteCounts[0];
        if (!r.inBounds(off, cnt)) {
            err = "JPEG-XL strip byte range out of bounds";
            return false;
        }
        uint32_t dw = 0, dh = 0, bps = 16;
        if (!decodeJxlCodestreamToU16(r.data + off, cnt, channels, dw, dh, bps, outPixels, err)) {
            return false;
        }
        if (dw != width || dh != height) {
            err = "JPEG-XL decoded dimensions (" + std::to_string(dw) + "x" + std::to_string(dh) +
                  ") do not match TIFF IFD (" + std::to_string(width) + "x" + std::to_string(height) + ")";
            return false;
        }
        maybeShiftBitDepth(outPixels, bps);
        return true;
    }

    // Case 3: Multi-strip JPEG-XL
    if (!rawIfd.stripOffsets.empty() && rawIfd.stripOffsets.size() == rawIfd.stripByteCounts.size()) {
        const uint32_t rowsPerStrip = rawIfd.rowsPerStrip > 0 ? rawIfd.rowsPerStrip : height;
        outPixels.assign(static_cast<size_t>(width) * height * channels, 0u);
        std::vector<uint16_t> stripBuf;

        for (size_t s = 0; s < rawIfd.stripOffsets.size(); ++s) {
            const uint32_t off = rawIfd.stripOffsets[s];
            const uint32_t cnt = rawIfd.stripByteCounts[s];
            if (!r.inBounds(off, cnt)) {
                err = "JPEG-XL multi-strip byte range out of bounds";
                return false;
            }
            uint32_t sw = 0, sh = 0, bps = 16;
            if (!decodeJxlCodestreamToU16(r.data + off, cnt, channels, sw, sh, bps, stripBuf, err)) {
                return false;
            }
            maybeShiftBitDepth(stripBuf, bps);

            const uint32_t dstY0 = static_cast<uint32_t>(s) * rowsPerStrip;
            if (dstY0 >= height) break;
            const uint32_t copyW = std::min(sw, width);
            const uint32_t copyH = std::min(sh, height - dstY0);
            for (uint32_t row = 0; row < copyH; ++row) {
                const size_t srcOff = static_cast<size_t>(row) * sw * channels;
                const size_t dstOff = static_cast<size_t>(dstY0 + row) * width * channels;
                std::memcpy(outPixels.data() + dstOff,
                            stripBuf.data() + srcOff,
                            static_cast<size_t>(copyW) * channels * sizeof(uint16_t));
            }
        }
        return true;
    }

    err = "JPEG-XL DNG missing valid StripOffsets/TileOffsets";
    return false;
}

} // namespace agx::dng_internal
