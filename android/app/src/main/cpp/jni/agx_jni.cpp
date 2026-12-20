#include <jni.h>
#include <android/log.h>

#include <agx/dng_loader.h>
#include <agx/dng_types.h>
#include <agx/film_pipeline.h>
#include <agx/stock_types.h>
#include <lens_profiles.h>

#include "exif_builder.h"
#include "isobmff_heic_muxer.h"
#include "jpeg_srgb_encoder.h"

#include <algorithm>
#include <cstring>
#include <limits>
#include <memory>
#include <string>
#include <vector>

namespace {

constexpr const char* kLogTag = "AgxDarkroomJNI";

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, kLogTag, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, kLogTag, __VA_ARGS__)

bool clearIfException(JNIEnv* env, const char* context) {
    if (env->ExceptionCheck()) {
        LOGE("JNI exception during %s", context);
        env->ExceptionClear();
        return true;
    }
    return false;
}

std::string jstringToStd(JNIEnv* env, jstring s) {
    if (!s) return {};
    const char* utf = env->GetStringUTFChars(s, nullptr);
    if (!utf || env->ExceptionCheck()) {
        clearIfException(env, "GetStringUTFChars");
        return {};
    }
    std::string out(utf);
    env->ReleaseStringUTFChars(s, utf);
    return out;
}

jstring safeNewStringUTF(JNIEnv* env, const std::string& s) {
    jstring js = env->NewStringUTF(s.c_str());
    if (!js || env->ExceptionCheck()) {
        clearIfException(env, "NewStringUTF");
        return nullptr;
    }
    return js;
}

jbyteArray vecToJByteArray(JNIEnv* env, const std::vector<uint8_t>& v) {
    if (v.size() > static_cast<size_t>(std::numeric_limits<jsize>::max())) {
        LOGE("vecToJByteArray overflow: size=%zu", v.size());
        return nullptr;
    }
    jbyteArray arr = env->NewByteArray(static_cast<jsize>(v.size()));
    if (!arr || env->ExceptionCheck()) {
        clearIfException(env, "NewByteArray(vec)");
        return nullptr;
    }
    if (!v.empty()) {
        env->SetByteArrayRegion(arr, 0, static_cast<jsize>(v.size()),
                                reinterpret_cast<const jbyte*>(v.data()));
        if (clearIfException(env, "SetByteArrayRegion(vec)")) {
            env->DeleteLocalRef(arr);
            return nullptr;
        }
    }
    return arr;
}

jbyteArray u16VecToJByteArray(JNIEnv* env, const std::vector<uint16_t>& v) {
    const size_t totalBytes = v.size() * sizeof(uint16_t);
    if (totalBytes > static_cast<size_t>(std::numeric_limits<jsize>::max())) {
        LOGE("u16VecToJByteArray overflow: bytes=%zu", totalBytes);
        return nullptr;
    }
    const jsize byteLen = static_cast<jsize>(totalBytes);
    jbyteArray arr = env->NewByteArray(byteLen);
    if (!arr || env->ExceptionCheck()) {
        clearIfException(env, "NewByteArray(u16)");
        return nullptr;
    }
    if (byteLen > 0) {
        env->SetByteArrayRegion(arr, 0, byteLen,
                                reinterpret_cast<const jbyte*>(v.data()));
        if (clearIfException(env, "SetByteArrayRegion(u16)")) {
            env->DeleteLocalRef(arr);
            return nullptr;
        }
    }
    return arr;
}

agx::FilmPipeline* fromHandle(jlong handle) {
    return reinterpret_cast<agx::FilmPipeline*>(handle);
}

agx::DarkroomParams buildParams(
    jint stockId,
    jint wbMode,
    jint emulsionMode,
    jint xrayStage,
    jint outputTarget,
    jint renderScale,
    jint roiX,
    jint roiY,
    jint roiW,
    jint roiH,
    jfloat exposureEv,
    jfloat halationStrength,
    jfloat grainStrength,
    jfloat tempShiftK,
    jfloat tintShift,
    jfloat enlargerC,
    jfloat enlargerM,
    jfloat enlargerY,
    jint mcSeed,
    jint lensProfileId,
    jfloat opticalStopF,
    jfloat cropFactor,
    jint aspectRatioMode,
    jint previewMaxLongEdge,
    jfloat pushPullStops,
    jfloat bleachBypass) {

    agx::DarkroomParams p{};
    p.stock = static_cast<agx::StockId>(
        std::clamp(stockId, 0, static_cast<jint>(agx::StockId::COUNT) - 1));
    p.wbMode = static_cast<agx::WbMode>(wbMode == 1 ? 1 : 0);
    p.emulsionMode = static_cast<agx::EmulsionMode>(emulsionMode == 1 ? 1 : 0);
    p.xrayStage = static_cast<agx::XRayStage>(
        std::clamp(xrayStage, 0, static_cast<jint>(agx::XRayStage::PASS1_5_LENS_OPTICS)));
    p.outputTarget = static_cast<agx::OutputTarget>(std::clamp(outputTarget, 0, 2));
    p.renderScale = static_cast<agx::RenderScale>(std::clamp(renderScale, 0, 2));
    p.roi.x = roiX > 0 ? static_cast<uint32_t>(roiX) : 0u;
    p.roi.y = roiY > 0 ? static_cast<uint32_t>(roiY) : 0u;
    p.roi.width = roiW > 0 ? static_cast<uint32_t>(roiW) : 0u;
    p.roi.height = roiH > 0 ? static_cast<uint32_t>(roiH) : 0u;
    p.exposureEv = exposureEv;
    p.halationStrength = halationStrength;
    p.grainStrength = grainStrength;
    p.tempShiftK = tempShiftK;
    p.tintShift = tintShift;
    p.enlargerC = enlargerC;
    p.enlargerM = enlargerM;
    p.enlargerY = enlargerY;
    p.mcSeed = static_cast<uint32_t>(mcSeed);
    const jint maxLensId = static_cast<jint>(agx::optics::LensProfileId::Count) - 1;
    p.lensProfileId = (lensProfileId >= 0 && lensProfileId <= maxLensId)
        ? static_cast<uint32_t>(lensProfileId)
        : 0u;
    p.opticalStopF = std::clamp(opticalStopF, 1.4f, 8.0f);
    p.cropFactor = std::clamp(cropFactor, 1.0f, 4.0f);
    p.aspectRatioMode = static_cast<uint32_t>(std::clamp(aspectRatioMode, 0, 3));
    p.previewMaxLongEdge = previewMaxLongEdge > 0 ? static_cast<uint32_t>(previewMaxLongEdge) : 0u;
    p.pushPullStops = std::clamp(pushPullStops, -2.0f, 3.0f);
    p.bleachBypass = std::clamp(bleachBypass, 0.0f, 1.0f);
    return p;
}

jobject buildMetadataJObject(JNIEnv* env, const agx::DngMetadata& m, const std::string& error) {
    jclass cls = env->FindClass("com/agxdarkroom/nativebridge/NativeDngMetadata");
    if (!cls || clearIfException(env, "FindClass(NativeDngMetadata)")) return nullptr;
    jmethodID ctor = env->GetMethodID(
        cls, "<init>",
        "(ZLjava/lang/String;IIIIIIILjava/lang/String;Ljava/lang/String;FIFF)V");
    if (!ctor || clearIfException(env, "GetMethodID(NativeDngMetadata)")) {
        env->DeleteLocalRef(cls);
        return nullptr;
    }

    jstring jErr = safeNewStringUTF(env, error);
    jstring jMake = safeNewStringUTF(env, m.make);
    jstring jModel = safeNewStringUTF(env, m.model);

    jobject obj = nullptr;
    if (jErr && jMake && jModel) {
        obj = env->NewObject(
            cls, ctor,
            error.empty() ? JNI_TRUE : JNI_FALSE,
            jErr,
            static_cast<jint>(m.width),
            static_cast<jint>(m.height),
            static_cast<jint>(m.orientation),
            static_cast<jint>(m.photometric),
            static_cast<jint>(m.compression),
            static_cast<jint>(m.samplesPerPixel),
            static_cast<jint>(m.opcodeList2GainMaps.size()),
            jMake,
            jModel,
            m.exposureTimeSec,
            static_cast<jint>(m.iso),
            m.fNumber,
            m.focalLengthMm);
        if (clearIfException(env, "NewObject(NativeDngMetadata)")) {
            obj = nullptr;
        }
    }

    if (jErr) env->DeleteLocalRef(jErr);
    if (jMake) env->DeleteLocalRef(jMake);
    if (jModel) env->DeleteLocalRef(jModel);
    env->DeleteLocalRef(cls);
    return obj;
}

jobject buildRenderResultJObject(JNIEnv* env, const agx::FrameOutput& out) {
    jclass resCls = env->FindClass("com/agxdarkroom/nativebridge/NativeRenderResult");
    if (!resCls || clearIfException(env, "FindClass(NativeRenderResult)")) return nullptr;
    jmethodID resCtor = env->GetMethodID(
        resCls, "<init>",
        "(ZLjava/lang/String;III[B[B[B[BFFFFFFIJJZZLjava/lang/String;)V");
    if (!resCtor || clearIfException(env, "GetMethodID(NativeRenderResult)")) {
        env->DeleteLocalRef(resCls);
        return nullptr;
    }

    bool allocFailed = false;
    jbyteArray jRgba8 = nullptr;
    if (!out.rgba8.empty()) {
        jRgba8 = vecToJByteArray(env, out.rgba8);
        if (!jRgba8) allocFailed = true;
    }
    jbyteArray jRgb8 = nullptr;
    if (!allocFailed && !out.rgb8.empty()) {
        jRgb8 = vecToJByteArray(env, out.rgb8);
        if (!jRgb8) allocFailed = true;
    }
    jbyteArray jP010Y = nullptr;
    if (!allocFailed && !out.p010Y.empty()) {
        jP010Y = u16VecToJByteArray(env, out.p010Y);
        if (!jP010Y) allocFailed = true;
    }
    jbyteArray jP010UV = nullptr;
    if (!allocFailed && !out.p010UV.empty()) {
        jP010UV = u16VecToJByteArray(env, out.p010UV);
        if (!jP010UV) allocFailed = true;
    }

    const std::string effectiveErr = allocFailed
        ? "Out of JVM memory allocating native render output buffer"
        : out.error;
    const jboolean effectiveOk = (!allocFailed && out.ok) ? JNI_TRUE : JNI_FALSE;

    jstring jErr = safeNewStringUTF(env, effectiveErr);
    jstring jGpu = safeNewStringUTF(env, out.telemetry.gpuName);

    jobject resultObj = nullptr;
    if (jErr && jGpu) {
        resultObj = env->NewObject(
            resCls, resCtor,
            effectiveOk,
            jErr,
            static_cast<jint>(out.width),
            static_cast<jint>(out.height),
            static_cast<jint>(out.target),
            allocFailed ? nullptr : jRgba8,
            allocFailed ? nullptr : jRgb8,
            allocFailed ? nullptr : jP010Y,
            allocFailed ? nullptr : jP010UV,
            out.telemetry.pass1Ms,
            out.telemetry.pass1_5Ms,
            out.telemetry.pass2Ms,
            out.telemetry.pass3Ms,
            out.telemetry.pass4Ms,
            out.telemetry.totalMs,
            static_cast<jint>(out.telemetry.tilesCompleted),
            static_cast<jlong>(out.telemetry.totalUniqueCrystals),
            static_cast<jlong>(out.telemetry.evaluatedCrystals),
            out.telemetry.pass3CacheHit ? JNI_TRUE : JNI_FALSE,
            out.telemetry.cancelled ? JNI_TRUE : JNI_FALSE,
            jGpu);
        if (clearIfException(env, "NewObject(NativeRenderResult)")) {
            resultObj = nullptr;
        }
    }

    if (jRgba8) env->DeleteLocalRef(jRgba8);
    if (jRgb8) env->DeleteLocalRef(jRgb8);
    if (jP010Y) env->DeleteLocalRef(jP010Y);
    if (jP010UV) env->DeleteLocalRef(jP010UV);
    if (jErr) env->DeleteLocalRef(jErr);
    if (jGpu) env->DeleteLocalRef(jGpu);
    env->DeleteLocalRef(resCls);
    return resultObj;
}

jobject buildNullPipelineRenderError(JNIEnv* env, jint outputTarget) {
    agx::FrameOutput empty{};
    empty.ok = false;
    empty.error = "Pipeline handle is null";
    empty.target = static_cast<agx::OutputTarget>(std::clamp(outputTarget, 0, 2));
    return buildRenderResultJObject(env, empty);
}

jobject buildMicroscopeSlabJObject(JNIEnv* env, const agx::MicroscopeSlabResult& slab) {
    jclass cls = env->FindClass("com/agxdarkroom/nativebridge/MicroscopeSlabData");
    if (!cls || clearIfException(env, "FindClass(MicroscopeSlabData)")) return nullptr;
    jmethodID ctor = env->GetMethodID(
        cls, "<init>",
        "(ZLjava/lang/String;IIJFFFFFFFF[F)V");
    if (!ctor || clearIfException(env, "GetMethodID(MicroscopeSlabData)")) {
        env->DeleteLocalRef(cls);
        return nullptr;
    }

    // Pack each MicroscopeCrystal into 8 floats (32 bytes = two vec4 attributes for GLES3 VBO):
    // [0] xUm, [1] yUm, [2] zUm, [3] radiusUm,
    // [4] layerIndex, [5] exposedFlag, [6] dyeOpacity, [7] stratumIndex
    constexpr size_t kStride = 8u;
    const size_t count = slab.crystals.size();
    std::vector<jfloat> packed(count * kStride);
    for (size_t i = 0; i < count; ++i) {
        const agx::MicroscopeCrystal& c = slab.crystals[i];
        const size_t base = i * kStride;
        packed[base + 0u] = c.xUm;
        packed[base + 1u] = c.yUm;
        packed[base + 2u] = c.zUm;
        packed[base + 3u] = c.radiusUm;
        packed[base + 4u] = static_cast<jfloat>(c.layerIndex);
        packed[base + 5u] = static_cast<jfloat>(c.exposedFlag);
        packed[base + 6u] = c.dyeOpacity;
        packed[base + 7u] = static_cast<jfloat>(c.stratumIndex);
    }

    bool allocFailed = false;
    jfloatArray jCrystals = env->NewFloatArray(static_cast<jsize>(packed.size()));
    if (!jCrystals || clearIfException(env, "NewFloatArray(MicroscopeSlab)")) {
        allocFailed = true;
        jCrystals = env->NewFloatArray(0);
        clearIfException(env, "NewFloatArray(0)");
    } else if (!packed.empty()) {
        env->SetFloatArrayRegion(jCrystals, 0, static_cast<jsize>(packed.size()), packed.data());
        if (clearIfException(env, "SetFloatArrayRegion(MicroscopeSlab)")) {
            allocFailed = true;
        }
    }

    const std::string effectiveErr = allocFailed
        ? "Out of JVM memory allocating microscope crystal buffer"
        : slab.error;
    jstring jErr = safeNewStringUTF(env, effectiveErr);
    jobject obj = nullptr;
    if (jErr && jCrystals) {
        obj = env->NewObject(
            cls, ctor,
            (!allocFailed && slab.ok) ? JNI_TRUE : JNI_FALSE,
            jErr,
            allocFailed ? 0 : static_cast<jint>(slab.totalCrystals),
            allocFailed ? 0 : static_cast<jint>(slab.exposedCount),
            static_cast<jlong>(slab.physicalTotalCrystals),
            slab.patchWidthUm,
            slab.patchHeightUm,
            slab.centerU,
            slab.centerV,
            slab.meanDensityC,
            slab.meanDensityM,
            slab.meanDensityY,
            slab.gpuDurationMs,
            jCrystals);
        if (clearIfException(env, "NewObject(MicroscopeSlabData)")) {
            obj = nullptr;
        }
    }

    if (jCrystals) env->DeleteLocalRef(jCrystals);
    if (jErr) env->DeleteLocalRef(jErr);
    env->DeleteLocalRef(cls);
    return obj;
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_agxdarkroom_nativebridge_AgxNativeBridge_nativeCreatePipeline(JNIEnv* env, jobject) {
    auto pipeline = std::make_unique<agx::FilmPipeline>();
    std::string err;
    if (!pipeline->initialize(&err)) {
        LOGE("FilmPipeline::initialize failed: %s", err.c_str());
        return 0;
    }
    LOGI("FilmPipeline initialized on GPU: %s", pipeline->deviceName().c_str());
    return reinterpret_cast<jlong>(pipeline.release());
}

JNIEXPORT void JNICALL
Java_com_agxdarkroom_nativebridge_AgxNativeBridge_nativeDestroyPipeline(JNIEnv*, jobject, jlong handle) {
    auto* pipeline = fromHandle(handle);
    if (pipeline) {
        pipeline->shutdown();
        delete pipeline;
    }
}

JNIEXPORT jstring JNICALL
Java_com_agxdarkroom_nativebridge_AgxNativeBridge_nativeGetGpuName(JNIEnv* env, jobject, jlong handle) {
    auto* pipeline = fromHandle(handle);
    if (!pipeline) return safeNewStringUTF(env, "Unavailable");
    return safeNewStringUTF(env, pipeline->deviceName());
}

JNIEXPORT jint JNICALL
Java_com_agxdarkroom_nativebridge_AgxNativeBridge_nativeGetAutoPairedLensForStock(
    JNIEnv*, jobject, jint stockId) {
    const uint32_t clamped = stockId >= 0 ? static_cast<uint32_t>(stockId) : 0u;
    return static_cast<jint>(agx::getAutoPairedLensForStock(clamped));
}

JNIEXPORT jobject JNICALL
Java_com_agxdarkroom_nativebridge_AgxNativeBridge_nativeLoadDngFile(
    JNIEnv* env, jobject, jlong handle, jstring filePath) {

    auto* pipeline = fromHandle(handle);
    agx::DngMetadata emptyMeta{};
    if (!pipeline) {
        return buildMetadataJObject(env, emptyMeta, "Pipeline not initialized");
    }

    const std::string path = jstringToStd(env, filePath);
    agx::DngLoadResult dng = agx::loadDngFromFile(path);
    if (!dng.ok) {
        LOGE("loadDngFromFile(%s) failed: %s", path.c_str(), dng.error.c_str());
        return buildMetadataJObject(env, emptyMeta, dng.error);
    }

    std::string err;
    if (!pipeline->loadNegative(dng.image, &err)) {
        LOGE("loadNegative failed: %s", err.c_str());
        return buildMetadataJObject(env, dng.image.meta, err);
    }

    return buildMetadataJObject(env, pipeline->activeMetadata(), "");
}

JNIEXPORT jobject JNICALL
Java_com_agxdarkroom_nativebridge_AgxNativeBridge_nativeLoadSyntheticNegative(
    JNIEnv* env, jobject, jlong handle, jint width, jint height) {

    auto* pipeline = fromHandle(handle);
    agx::DngMetadata emptyMeta{};
    if (!pipeline) {
        return buildMetadataJObject(env, emptyMeta, "Pipeline not initialized");
    }

    const uint32_t w = width > 0 ? static_cast<uint32_t>(width) : 1280u;
    const uint32_t h = height > 0 ? static_cast<uint32_t>(height) : 960u;
    agx::RawImage synthetic = agx::makeSyntheticBayerTestImage(w, h);
    std::string err;
    if (!pipeline->loadNegative(synthetic, &err)) {
        return buildMetadataJObject(env, synthetic.meta, err);
    }
    return buildMetadataJObject(env, pipeline->activeMetadata(), "");
}

JNIEXPORT jobject JNICALL
Java_com_agxdarkroom_nativebridge_AgxNativeBridge_nativeRender(
    JNIEnv* env,
    jobject,
    jlong handle,
    jint stockId,
    jint wbMode,
    jint emulsionMode,
    jint xrayStage,
    jint outputTarget,
    jint renderScale,
    jint roiX,
    jint roiY,
    jint roiW,
    jint roiH,
    jfloat exposureEv,
    jfloat halationStrength,
    jfloat grainStrength,
    jfloat tempShiftK,
    jfloat tintShift,
    jfloat enlargerC,
    jfloat enlargerM,
    jfloat enlargerY,
    jint mcSeed,
    jint lensProfileId,
    jfloat opticalStopF,
    jfloat cropFactor,
    jint aspectRatioMode,
    jint previewMaxLongEdge,
    jfloat pushPullStops,
    jfloat bleachBypass,
    jint gpuPriority,
    jobject tileCallback) {

    auto* pipeline = fromHandle(handle);
    if (!pipeline) {
        return buildNullPipelineRenderError(env, outputTarget);
    }

    const agx::DarkroomParams params = buildParams(
        stockId, wbMode, emulsionMode, xrayStage, outputTarget, renderScale,
        roiX, roiY, roiW, roiH, exposureEv, halationStrength, grainStrength,
        tempShiftK, tintShift, enlargerC, enlargerM, enlargerY, mcSeed,
        lensProfileId, opticalStopF, cropFactor, aspectRatioMode, previewMaxLongEdge,
        pushPullStops, bleachBypass);
    const auto priority = static_cast<agx::GpuPriority>(gpuPriority == 1 ? 1 : 0);

    jmethodID onTileMethod = nullptr;
    if (tileCallback) {
        jclass cbCls = env->GetObjectClass(tileCallback);
        if (cbCls) {
            onTileMethod = env->GetMethodID(cbCls, "onTileCompleted", "(IIIIIIF[B)V");
            clearIfException(env, "GetMethodID(onTileCompleted)");
            env->DeleteLocalRef(cbCls);
        }
    }

    std::function<void(const agx::TileProgressEvent&, const uint8_t*)> cb = nullptr;
    if (tileCallback && onTileMethod) {
        cb = [&](const agx::TileProgressEvent& ev, const uint8_t* tileRgba8) {
            jbyteArray tileBytes = nullptr;
            if (tileRgba8 && ev.tileW > 0 && ev.tileH > 0) {
                const size_t totalBytes = static_cast<size_t>(ev.tileW) * static_cast<size_t>(ev.tileH) * 4u;
                if (totalBytes <= static_cast<size_t>(std::numeric_limits<jsize>::max())) {
                    tileBytes = env->NewByteArray(static_cast<jsize>(totalBytes));
                    if (!tileBytes || clearIfException(env, "NewByteArray(tile)")) {
                        tileBytes = nullptr;
                    } else {
                        env->SetByteArrayRegion(
                            tileBytes, 0, static_cast<jsize>(totalBytes),
                            reinterpret_cast<const jbyte*>(tileRgba8));
                        if (clearIfException(env, "SetByteArrayRegion(tile)")) {
                            env->DeleteLocalRef(tileBytes);
                            tileBytes = nullptr;
                        }
                    }
                }
            }
            env->CallVoidMethod(
                tileCallback, onTileMethod,
                static_cast<jint>(ev.tileX),
                static_cast<jint>(ev.tileY),
                static_cast<jint>(ev.tileW),
                static_cast<jint>(ev.tileH),
                static_cast<jint>(ev.completedTiles),
                static_cast<jint>(ev.totalTiles),
                ev.gpuDurationMs,
                tileBytes);
            if (tileBytes) {
                env->DeleteLocalRef(tileBytes);
            }
            clearIfException(env, "CallVoidMethod(onTileCompleted)");
        };
    }

    agx::FrameOutput out = pipeline->render(params, priority, cb);
    return buildRenderResultJObject(env, out);
}

JNIEXPORT jobject JNICALL
Java_com_agxdarkroom_nativebridge_AgxNativeBridge_nativeRenderProgressive(
    JNIEnv* env,
    jobject,
    jlong handle,
    jint stockId,
    jint wbMode,
    jint emulsionMode,
    jint xrayStage,
    jint outputTarget,
    jint renderScale,
    jint roiX,
    jint roiY,
    jint roiW,
    jint roiH,
    jfloat exposureEv,
    jfloat halationStrength,
    jfloat grainStrength,
    jfloat tempShiftK,
    jfloat tintShift,
    jfloat enlargerC,
    jfloat enlargerM,
    jfloat enlargerY,
    jint mcSeed,
    jint lensProfileId,
    jfloat opticalStopF,
    jfloat cropFactor,
    jint aspectRatioMode,
    jint previewMaxLongEdge,
    jfloat pushPullStops,
    jfloat bleachBypass,
    jint gpuPriority,
    jobject passCallback) {

    auto* pipeline = fromHandle(handle);
    if (!pipeline) {
        return buildNullPipelineRenderError(env, outputTarget);
    }

    const agx::DarkroomParams params = buildParams(
        stockId, wbMode, emulsionMode, xrayStage, outputTarget, renderScale,
        roiX, roiY, roiW, roiH, exposureEv, halationStrength, grainStrength,
        tempShiftK, tintShift, enlargerC, enlargerM, enlargerY, mcSeed,
        lensProfileId, opticalStopF, cropFactor, aspectRatioMode, previewMaxLongEdge,
        pushPullStops, bleachBypass);
    const auto priority = static_cast<agx::GpuPriority>(gpuPriority == 1 ? 1 : 0);

    jmethodID onPassMethod = nullptr;
    if (passCallback) {
        jclass cbCls = env->GetObjectClass(passCallback);
        if (cbCls) {
            onPassMethod = env->GetMethodID(cbCls, "onDevelopmentPass", "(IIFLjava/lang/String;IIFJII[B)V");
            clearIfException(env, "GetMethodID(onDevelopmentPass)");
            env->DeleteLocalRef(cbCls);
        }
    }

    std::function<void(const agx::DevelopmentPassEvent&, const uint8_t*)> cb = nullptr;
    if (passCallback && onPassMethod) {
        cb = [&](const agx::DevelopmentPassEvent& ev, const uint8_t* frameRgba8) {
            jbyteArray frameBytes = nullptr;
            if (frameRgba8 && ev.width > 0 && ev.height > 0) {
                const size_t totalBytes = static_cast<size_t>(ev.width) * static_cast<size_t>(ev.height) * 4u;
                if (totalBytes <= static_cast<size_t>(std::numeric_limits<jsize>::max())) {
                    frameBytes = env->NewByteArray(static_cast<jsize>(totalBytes));
                    if (!frameBytes || clearIfException(env, "NewByteArray(passFrame)")) {
                        frameBytes = nullptr;
                    } else {
                        env->SetByteArrayRegion(
                            frameBytes, 0, static_cast<jsize>(totalBytes),
                            reinterpret_cast<const jbyte*>(frameRgba8));
                        if (clearIfException(env, "SetByteArrayRegion(passFrame)")) {
                            env->DeleteLocalRef(frameBytes);
                            frameBytes = nullptr;
                        }
                    }
                }
            }
            jstring jLabel = safeNewStringUTF(env, ev.stageLabel);
            if (jLabel) {
                env->CallVoidMethod(
                    passCallback, onPassMethod,
                    static_cast<jint>(ev.passIndex),
                    static_cast<jint>(ev.totalPasses),
                    ev.progress01,
                    jLabel,
                    static_cast<jint>(ev.activeStratum),
                    static_cast<jint>(ev.activeLayerMask),
                    ev.gpuMs,
                    static_cast<jlong>(ev.cumulativeCrystals),
                    static_cast<jint>(ev.width),
                    static_cast<jint>(ev.height),
                    frameBytes);
                clearIfException(env, "CallVoidMethod(onDevelopmentPass)");
                env->DeleteLocalRef(jLabel);
            }
            if (frameBytes) env->DeleteLocalRef(frameBytes);
        };
    }

    agx::FrameOutput out = pipeline->renderProgressive(params, priority, cb);
    return buildRenderResultJObject(env, out);
}

JNIEXPORT jobject JNICALL
Java_com_agxdarkroom_nativebridge_AgxNativeBridge_nativeSampleMicroscopeSlab(
    JNIEnv* env,
    jobject,
    jlong handle,
    jfloat centerU,
    jfloat centerV,
    jfloat patchWidthUm,
    jfloat patchHeightUm,
    jint stockId,
    jint wbMode,
    jint emulsionMode,
    jint xrayStage,
    jint outputTarget,
    jint renderScale,
    jint roiX,
    jint roiY,
    jint roiW,
    jint roiH,
    jfloat exposureEv,
    jfloat halationStrength,
    jfloat grainStrength,
    jfloat tempShiftK,
    jfloat tintShift,
    jfloat enlargerC,
    jfloat enlargerM,
    jfloat enlargerY,
    jint mcSeed,
    jint lensProfileId,
    jfloat opticalStopF,
    jfloat cropFactor,
    jint aspectRatioMode,
    jfloat pushPullStops,
    jfloat bleachBypass) {

    auto* pipeline = fromHandle(handle);
    if (!pipeline) {
        agx::MicroscopeSlabResult empty{};
        empty.ok = false;
        empty.error = "Pipeline handle is null";
        return buildMicroscopeSlabJObject(env, empty);
    }

    const agx::DarkroomParams params = buildParams(
        stockId, wbMode, emulsionMode, xrayStage, outputTarget, renderScale,
        roiX, roiY, roiW, roiH, exposureEv, halationStrength, grainStrength,
        tempShiftK, tintShift, enlargerC, enlargerM, enlargerY, mcSeed,
        lensProfileId, opticalStopF, cropFactor, aspectRatioMode, 0,
        pushPullStops, bleachBypass);

    const float u = std::clamp(centerU, 0.0f, 1.0f);
    const float v = std::clamp(centerV, 0.0f, 1.0f);
    const float wUm = patchWidthUm > 1.0f ? patchWidthUm : 60.0f;
    const float hUm = patchHeightUm > 1.0f ? patchHeightUm : 60.0f;

    agx::MicroscopeSlabResult slab = pipeline->sampleMicroscopeSlab(params, u, v, wUm, hUm);
    return buildMicroscopeSlabJObject(env, slab);
}

JNIEXPORT void JNICALL
Java_com_agxdarkroom_nativebridge_AgxNativeBridge_nativeCancelCurrentRender(
    JNIEnv*, jobject, jlong handle) {
    if (auto* pipeline = fromHandle(handle)) {
        pipeline->cancelCurrentRender();
    }
}

JNIEXPORT void JNICALL
Java_com_agxdarkroom_nativebridge_AgxNativeBridge_nativeSetForegroundActive(
    JNIEnv*, jobject, jlong handle, jboolean active) {
    if (auto* pipeline = fromHandle(handle)) {
        pipeline->setForegroundActive(active == JNI_TRUE);
    }
}

JNIEXPORT void JNICALL
Java_com_agxdarkroom_nativebridge_AgxNativeBridge_nativeReleaseIdleWorkingMemory(
    JNIEnv*, jobject, jlong handle) {
    if (auto* pipeline = fromHandle(handle)) {
        pipeline->releaseIdleWorkingMemory();
    }
}

JNIEXPORT jobject JNICALL
Java_com_agxdarkroom_nativebridge_AgxNativeBridge_nativeBakeViewfinderLut3D(
    JNIEnv* env, jobject, jlong handle, jint stockId, jfloat exposureEv) {

    jclass cls = env->FindClass("com/agxdarkroom/nativebridge/NativeLut3D");
    if (!cls || clearIfException(env, "FindClass(NativeLut3D)")) return nullptr;
    jmethodID ctor = env->GetMethodID(cls, "<init>", "(I[BF)V");
    if (!ctor || clearIfException(env, "GetMethodID(NativeLut3D)")) {
        env->DeleteLocalRef(cls);
        return nullptr;
    }

    auto* pipeline = fromHandle(handle);
    if (!pipeline) {
        jobject emptyObj = env->NewObject(cls, ctor, 33, nullptr, 0.0f);
        clearIfException(env, "NewObject(NativeLut3D empty)");
        env->DeleteLocalRef(cls);
        return emptyObj;
    }

    const auto stock = static_cast<agx::StockId>(
        std::clamp(stockId, 0, static_cast<jint>(agx::StockId::COUNT) - 1));
    agx::Lut3DData lut = pipeline->bakeViewfinderLut3D(stock, exposureEv);
    jbyteArray jData = lut.rgba8.empty() ? nullptr : vecToJByteArray(env, lut.rgba8);
    jobject obj = env->NewObject(cls, ctor, static_cast<jint>(lut.size), jData, lut.gpuDurationMs);
    clearIfException(env, "NewObject(NativeLut3D)");
    if (jData) env->DeleteLocalRef(jData);
    env->DeleteLocalRef(cls);
    return obj;
}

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
