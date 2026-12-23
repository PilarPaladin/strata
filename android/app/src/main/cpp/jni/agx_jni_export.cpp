#include "agx_jni_common.h"
#include "exif_builder.h"
#include "isobmff_heic_muxer.h"
#include "jpeg_srgb_encoder.h"

#include <cstddef>
#include <cstdint>
#include <vector>

using namespace agx::jni_util;
#define LOGI AGX_JNI_LOGI
#define LOGE AGX_JNI_LOGE

extern "C" {

JNIEXPORT jbyteArray JNICALL
Java_com_agxdarkroom_nativebridge_AgxNativeBridge_nativeMuxHeicP3(
    JNIEnv* env,
    jobject,
    jbyteArray csdAnnexB,
    jbyteArray idrAnnexB,
    jint width,
    jint height,
    jint orientation,
    jstring make,
    jstring model,
    jstring stockName,
    jstring emulsionMode,
    jfloat exposureTimeSec,
    jfloat fNumber,
    jint iso,
    jfloat focalLengthMm) {

    if (!idrAnnexB || width <= 0 || height <= 0) {
        return nullptr;
    }

    jbyte* idrPtr = env->GetByteArrayElements(idrAnnexB, nullptr);
    if (!idrPtr || clearIfException(env, "GetByteArrayElements(idrAnnexB)")) {
        return nullptr;
    }
    const jsize idrLen = env->GetArrayLength(idrAnnexB);

    jbyte* csdPtr = nullptr;
    jsize csdLen = 0;
    if (csdAnnexB) {
        csdPtr = env->GetByteArrayElements(csdAnnexB, nullptr);
        if (!csdPtr || clearIfException(env, "GetByteArrayElements(csdAnnexB)")) {
            env->ReleaseByteArrayElements(idrAnnexB, idrPtr, JNI_ABORT);
            return nullptr;
        }
        csdLen = env->GetArrayLength(csdAnnexB);
    }

    agx::android_export::HeicMuxInput in{};
    in.hevcAnnexBData = reinterpret_cast<const uint8_t*>(idrPtr);
    in.hevcAnnexBSize = static_cast<size_t>(idrLen);
    in.csdAnnexBData = csdPtr ? reinterpret_cast<const uint8_t*>(csdPtr) : nullptr;
    in.csdAnnexBSize = static_cast<size_t>(csdLen);
    in.width = static_cast<uint32_t>(width);
    in.height = static_cast<uint32_t>(height);
    in.exifOrientation = static_cast<uint16_t>(orientation > 0 ? orientation : 1);
    in.bitDepth = 10;
    in.exifMeta.make = jstringToStd(env, make);
    in.exifMeta.model = jstringToStd(env, model);
    in.exifMeta.stockName = jstringToStd(env, stockName);
    in.exifMeta.emulsionMode = jstringToStd(env, emulsionMode);
    in.exifMeta.exposureTimeSec = exposureTimeSec;
    in.exifMeta.fNumber = fNumber;
    in.exifMeta.iso = iso > 0 ? static_cast<uint32_t>(iso) : 0u;
    in.exifMeta.focalLengthMm = focalLengthMm;

    auto res = agx::android_export::muxHevcMain10ToDisplayP3Heic(in);

    env->ReleaseByteArrayElements(idrAnnexB, idrPtr, JNI_ABORT);
    if (csdAnnexB && csdPtr) {
        env->ReleaseByteArrayElements(csdAnnexB, csdPtr, JNI_ABORT);
    }

    if (!res.ok) {
        LOGE("muxHevcMain10ToDisplayP3Heic failed: %s", res.error.c_str());
        return nullptr;
    }
    return vecToJByteArray(env, res.heicBytes);
}

JNIEXPORT jbyteArray JNICALL
Java_com_agxdarkroom_nativebridge_AgxNativeBridge_nativeMuxTiledHeicP3(
    JNIEnv* env,
    jobject,
    jbyteArray csdAnnexB,
    jobjectArray tileIdrsAnnexB,
    jint tileWidth,
    jint tileHeight,
    jint gridCols,
    jint gridRows,
    jint outputWidth,
    jint outputHeight,
    jint bitDepth,
    jint orientation,
    jstring make,
    jstring model,
    jstring stockName,
    jstring emulsionMode,
    jfloat exposureTimeSec,
    jfloat fNumber,
    jint iso,
    jfloat focalLengthMm) {

    if (!tileIdrsAnnexB || tileWidth <= 0 || tileHeight <= 0 ||
        gridCols <= 0 || gridRows <= 0 || outputWidth <= 0 || outputHeight <= 0) {
        return nullptr;
    }

    const jsize tileCount = env->GetArrayLength(tileIdrsAnnexB);
    if (tileCount != gridCols * gridRows) {
        LOGE("nativeMuxTiledHeicP3: tileCount (%d) != gridCols*gridRows (%d)",
             static_cast<int>(tileCount), static_cast<int>(gridCols * gridRows));
        return nullptr;
    }

    jbyte* csdPtr = nullptr;
    jsize csdLen = 0;
    if (csdAnnexB) {
        csdPtr = env->GetByteArrayElements(csdAnnexB, nullptr);
        if (!csdPtr || clearIfException(env, "GetByteArrayElements(csdAnnexB tiled)")) {
            return nullptr;
        }
        csdLen = env->GetArrayLength(csdAnnexB);
    }

    std::vector<jbyteArray> tileArrays(static_cast<size_t>(tileCount), nullptr);
    std::vector<jbyte*> tilePtrs(static_cast<size_t>(tileCount), nullptr);
    agx::android_export::HeicTiledMuxInput in{};
    in.csdAnnexBData = csdPtr ? reinterpret_cast<const uint8_t*>(csdPtr) : nullptr;
    in.csdAnnexBSize = static_cast<size_t>(csdLen);
    in.tileWidth = static_cast<uint32_t>(tileWidth);
    in.tileHeight = static_cast<uint32_t>(tileHeight);
    in.gridCols = static_cast<uint32_t>(gridCols);
    in.gridRows = static_cast<uint32_t>(gridRows);
    in.outputWidth = static_cast<uint32_t>(outputWidth);
    in.outputHeight = static_cast<uint32_t>(outputHeight);
    in.exifOrientation = static_cast<uint16_t>(orientation > 0 ? orientation : 1);
    in.bitDepth = (bitDepth == 8) ? 8 : 10;
    in.exifMeta.make = jstringToStd(env, make);
    in.exifMeta.model = jstringToStd(env, model);
    in.exifMeta.stockName = jstringToStd(env, stockName);
    in.exifMeta.emulsionMode = jstringToStd(env, emulsionMode);
    in.exifMeta.exposureTimeSec = exposureTimeSec;
    in.exifMeta.fNumber = fNumber;
    in.exifMeta.iso = iso > 0 ? static_cast<uint32_t>(iso) : 0u;
    in.exifMeta.focalLengthMm = focalLengthMm;
    in.tiles.resize(static_cast<size_t>(tileCount));

    bool allValid = true;
    for (jsize i = 0; i < tileCount; ++i) {
        auto arr = static_cast<jbyteArray>(env->GetObjectArrayElement(tileIdrsAnnexB, i));
        if (clearIfException(env, "GetObjectArrayElement(tile)")) {
            allValid = false;
            break;
        }
        tileArrays[static_cast<size_t>(i)] = arr;
        if (!arr) {
            allValid = false;
            break;
        }
        jbyte* ptr = env->GetByteArrayElements(arr, nullptr);
        if (!ptr || clearIfException(env, "GetByteArrayElements(tile)")) {
            allValid = false;
            break;
        }
        tilePtrs[static_cast<size_t>(i)] = ptr;
        in.tiles[static_cast<size_t>(i)].annexBData = reinterpret_cast<const uint8_t*>(ptr);
        in.tiles[static_cast<size_t>(i)].annexBSize = static_cast<size_t>(env->GetArrayLength(arr));
    }

    agx::android_export::HeicMuxResult res{};
    if (allValid) {
        res = agx::android_export::muxTiledHevcMain10ToDisplayP3Heic(in);
    } else {
        res.error = "Null or inaccessible tile array element";
    }

    for (jsize i = 0; i < tileCount; ++i) {
        const size_t idx = static_cast<size_t>(i);
        if (tileArrays[idx] && tilePtrs[idx]) {
            env->ReleaseByteArrayElements(tileArrays[idx], tilePtrs[idx], JNI_ABORT);
        }
        if (tileArrays[idx]) {
            env->DeleteLocalRef(tileArrays[idx]);
        }
    }
    if (csdAnnexB && csdPtr) {
        env->ReleaseByteArrayElements(csdAnnexB, csdPtr, JNI_ABORT);
    }

    if (!res.ok) {
        LOGE("muxTiledHevcMain10ToDisplayP3Heic failed: %s", res.error.c_str());
        return nullptr;
    }
    return vecToJByteArray(env, res.heicBytes);
}

JNIEXPORT jbyteArray JNICALL
Java_com_agxdarkroom_nativebridge_AgxNativeBridge_nativeEncodeJpegSrgb(
    JNIEnv* env,
    jobject,
    jbyteArray rgb8Data,
    jint width,
    jint height,
    jint quality,
    jint orientation,
    jstring make,
    jstring model,
    jstring stockName,
    jstring emulsionMode,
    jfloat exposureTimeSec,
    jfloat fNumber,
    jint iso,
    jfloat focalLengthMm) {

    if (!rgb8Data || width <= 0 || height <= 0) {
        return nullptr;
    }

    jbyte* rgbPtr = env->GetByteArrayElements(rgb8Data, nullptr);
    if (!rgbPtr || clearIfException(env, "GetByteArrayElements(rgb8Data)")) {
        return nullptr;
    }
    const jsize rgbLen = env->GetArrayLength(rgb8Data);
    const size_t expected = static_cast<size_t>(width) * static_cast<size_t>(height) * 3;
    if (static_cast<size_t>(rgbLen) < expected) {
        env->ReleaseByteArrayElements(rgb8Data, rgbPtr, JNI_ABORT);
        LOGE("RGB8 buffer too small for JPEG encoding");
        return nullptr;
    }

    agx::android_export::ExifExportMeta meta{};
    meta.make = jstringToStd(env, make);
    meta.model = jstringToStd(env, model);
    meta.stockName = jstringToStd(env, stockName);
    meta.emulsionMode = jstringToStd(env, emulsionMode);
    meta.orientation = static_cast<uint16_t>(orientation > 0 ? orientation : 1);
    meta.exposureTimeSec = exposureTimeSec;
    meta.fNumber = fNumber;
    meta.iso = iso > 0 ? static_cast<uint32_t>(iso) : 0u;
    meta.focalLengthMm = focalLengthMm;
    meta.isSrgbColorSpace = true;

    auto res = agx::android_export::encodeSrgbJpeg(
        reinterpret_cast<const uint8_t*>(rgbPtr),
        static_cast<uint32_t>(width),
        static_cast<uint32_t>(height),
        quality,
        meta);

    env->ReleaseByteArrayElements(rgb8Data, rgbPtr, JNI_ABORT);

    if (!res.ok) {
        LOGE("encodeSrgbJpeg failed: %s", res.error.c_str());
        return nullptr;
    }
    return vecToJByteArray(env, res.jpegBytes);
}

} // extern "C"
