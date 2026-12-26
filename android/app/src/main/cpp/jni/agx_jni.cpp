#include "agx_jni_common.h"

#include <agx/dng_loader.h>
#include <agx/dng_types.h>
#include <agx/film_pipeline.h>
#include <agx/stock_types.h>
#include <lens_profiles.h>

#include <algorithm>
#include <cstring>
#include <exception>
#include <limits>
#include <memory>
#include <new>
#include <string>
#include <vector>

using namespace agx::jni_util;
#define LOGI AGX_JNI_LOGI
#define LOGE AGX_JNI_LOGE

namespace {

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
    jfloat bleachBypass,
    jfloat blackPoint,
    jint dateStampMode,
    jint dateStampFormat,
    jint dateStampYear,
    jint dateStampMonth,
    jint dateStampDay,
    jint dateStampRotationDeg) {

    agx::DarkroomParams p{};
    const jint maxStockId = static_cast<jint>(agx::StockId::COUNT) - 1;
    p.stock = static_cast<agx::StockId>(
        (stockId >= 0 && stockId <= maxStockId) ? stockId : 0);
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
    p.opticalStopF = (p.lensProfileId == 5u) ? 10.0f : std::clamp(opticalStopF, 1.4f, 10.0f);
    p.cropFactor = std::clamp(cropFactor, 1.0f, 4.0f);
    p.aspectRatioMode = static_cast<uint32_t>(std::clamp(aspectRatioMode, 0, 4));
    p.previewMaxLongEdge = previewMaxLongEdge > 0 ? static_cast<uint32_t>(previewMaxLongEdge) : 0u;
    p.pushPullStops = std::clamp(pushPullStops, -2.0f, 3.0f);
    p.bleachBypass = std::clamp(bleachBypass, 0.0f, 1.0f);
    p.blackPoint = std::clamp(blackPoint, -0.5f, 1.0f);
    p.dateStampMode = (dateStampMode >= 0 && dateStampMode <= 2)
        ? static_cast<uint32_t>(dateStampMode)
        : 0u;
    p.dateStampFormat = (dateStampFormat >= 0 && dateStampFormat <= 2)
        ? static_cast<uint32_t>(dateStampFormat)
        : 0u;
    p.dateStampYear = static_cast<uint32_t>(std::clamp(dateStampYear, 1970, 2099));
    p.dateStampMonth = static_cast<uint32_t>(std::clamp(dateStampMonth, 1, 12));
    p.dateStampDay = static_cast<uint32_t>(std::clamp(dateStampDay, 1, 31));
    const int normRot = ((dateStampRotationDeg % 360) + 360) % 360;
    p.dateStampRotationDeg = (normRot == 90 || normRot == 180 || normRot == 270)
        ? static_cast<uint32_t>(normRot)
        : 0u;
    return p;
}

jobject buildMetadataJObject(JNIEnv* env, const agx::DngMetadata& m, const std::string& error) {
    jclass cls = env->FindClass("com/agxdarkroom/nativebridge/NativeDngMetadata");
    if (!cls || clearIfException(env, "FindClass(NativeDngMetadata)")) return nullptr;
    jmethodID ctor = env->GetMethodID(
        cls, "<init>",
        "(ZLjava/lang/String;IIIIIIILjava/lang/String;Ljava/lang/String;FIFFLjava/lang/String;)V");
    if (!ctor || clearIfException(env, "GetMethodID(NativeDngMetadata)")) {
        env->DeleteLocalRef(cls);
        return nullptr;
    }

    jstring jErr = safeNewStringUTF(env, error);
    jstring jMake = safeNewStringUTF(env, m.make);
    jstring jModel = safeNewStringUTF(env, m.model);
    jstring jDateTimeOrig = safeNewStringUTF(env, m.dateTimeOriginal);

    jobject obj = nullptr;
    if (jErr && jMake && jModel && jDateTimeOrig) {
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
            m.focalLengthMm,
            jDateTimeOrig);
        if (clearIfException(env, "NewObject(NativeDngMetadata)")) {
            obj = nullptr;
        }
    }

    if (jErr) env->DeleteLocalRef(jErr);
    if (jMake) env->DeleteLocalRef(jMake);
    if (jModel) env->DeleteLocalRef(jModel);
    if (jDateTimeOrig) env->DeleteLocalRef(jDateTimeOrig);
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

jobject buildRenderError(JNIEnv* env, jint outputTarget, const std::string& msg) {
    agx::FrameOutput empty{};
    empty.ok = false;
    empty.error = msg;
    empty.target = static_cast<agx::OutputTarget>(std::clamp(outputTarget, 0, 2));
    return buildRenderResultJObject(env, empty);
}

jobject buildNullPipelineRenderError(JNIEnv* env, jint outputTarget) {
    return buildRenderError(env, outputTarget, "Pipeline handle is null");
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
    try {
        auto pipeline = std::make_unique<agx::FilmPipeline>();
        std::string err;
        if (!pipeline->initialize(&err)) {
            LOGE("FilmPipeline::initialize failed: %s", err.c_str());
            return 0;
        }
        LOGI("FilmPipeline initialized on GPU: %s", pipeline->deviceName().c_str());
        return reinterpret_cast<jlong>(pipeline.release());
    } catch (const std::bad_alloc&) {
        LOGE("nativeCreatePipeline: out of native memory");
        return 0;
    } catch (const std::exception& e) {
        LOGE("nativeCreatePipeline exception: %s", e.what());
        return 0;
    } catch (...) {
        LOGE("nativeCreatePipeline unknown native exception");
        return 0;
    }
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

    try {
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
    } catch (const std::bad_alloc&) {
        LOGE("nativeLoadDngFile: out of native memory");
        return buildMetadataJObject(env, emptyMeta, "Out of native memory while loading DNG");
    } catch (const std::exception& e) {
        LOGE("nativeLoadDngFile exception: %s", e.what());
        return buildMetadataJObject(env, emptyMeta, std::string("Native DNG load error: ") + e.what());
    } catch (...) {
        LOGE("nativeLoadDngFile unknown native exception");
        return buildMetadataJObject(env, emptyMeta, "Unknown native error while loading DNG");
    }
}

JNIEXPORT jobject JNICALL
Java_com_agxdarkroom_nativebridge_AgxNativeBridge_nativeLoadSyntheticNegative(
    JNIEnv* env, jobject, jlong handle, jint width, jint height) {

    auto* pipeline = fromHandle(handle);
    agx::DngMetadata emptyMeta{};
    if (!pipeline) {
        return buildMetadataJObject(env, emptyMeta, "Pipeline not initialized");
    }

    try {
        const uint32_t w = width > 0 ? static_cast<uint32_t>(width) : 1280u;
        const uint32_t h = height > 0 ? static_cast<uint32_t>(height) : 960u;
        agx::RawImage synthetic = agx::makeSyntheticBayerTestImage(w, h);
        std::string err;
        if (!pipeline->loadNegative(synthetic, &err)) {
            return buildMetadataJObject(env, synthetic.meta, err);
        }
        return buildMetadataJObject(env, pipeline->activeMetadata(), "");
    } catch (const std::bad_alloc&) {
        LOGE("nativeLoadSyntheticNegative: out of native memory");
        return buildMetadataJObject(env, emptyMeta, "Out of native memory creating synthetic negative");
    } catch (const std::exception& e) {
        LOGE("nativeLoadSyntheticNegative exception: %s", e.what());
        return buildMetadataJObject(env, emptyMeta, e.what());
    } catch (...) {
        LOGE("nativeLoadSyntheticNegative unknown native exception");
        return buildMetadataJObject(env, emptyMeta, "Unknown native error creating synthetic negative");
    }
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
    jfloat blackPoint,
    jint dateStampMode,
    jint dateStampFormat,
    jint dateStampYear,
    jint dateStampMonth,
    jint dateStampDay,
    jint dateStampRotationDeg,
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
        pushPullStops, bleachBypass, blackPoint,
        dateStampMode, dateStampFormat, dateStampYear, dateStampMonth, dateStampDay,
        dateStampRotationDeg);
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

    try {
        agx::FrameOutput out = pipeline->render(params, priority, cb);
        return buildRenderResultJObject(env, out);
    } catch (const std::bad_alloc&) {
        LOGE("nativeRender: out of native memory");
        return buildRenderError(env, outputTarget, "Out of native memory during Vulkan render");
    } catch (const std::exception& e) {
        LOGE("nativeRender exception: %s", e.what());
        return buildRenderError(env, outputTarget, std::string("Native render error: ") + e.what());
    } catch (...) {
        LOGE("nativeRender unknown native exception");
        return buildRenderError(env, outputTarget, "Unknown native error during Vulkan render");
    }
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
    jfloat blackPoint,
    jint dateStampMode,
    jint dateStampFormat,
    jint dateStampYear,
    jint dateStampMonth,
    jint dateStampDay,
    jint dateStampRotationDeg,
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
        pushPullStops, bleachBypass, blackPoint,
        dateStampMode, dateStampFormat, dateStampYear, dateStampMonth, dateStampDay,
        dateStampRotationDeg);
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

    try {
        agx::FrameOutput out = pipeline->renderProgressive(params, priority, cb);
        return buildRenderResultJObject(env, out);
    } catch (const std::bad_alloc&) {
        LOGE("nativeRenderProgressive: out of native memory");
        return buildRenderError(env, outputTarget, "Out of native memory during progressive Vulkan render");
    } catch (const std::exception& e) {
        LOGE("nativeRenderProgressive exception: %s", e.what());
        return buildRenderError(env, outputTarget, std::string("Native progressive render error: ") + e.what());
    } catch (...) {
        LOGE("nativeRenderProgressive unknown native exception");
        return buildRenderError(env, outputTarget, "Unknown native error during progressive Vulkan render");
    }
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
    jfloat bleachBypass,
    jfloat blackPoint,
    jint dateStampMode,
    jint dateStampFormat,
    jint dateStampYear,
    jint dateStampMonth,
    jint dateStampDay,
    jint dateStampRotationDeg) {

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
        pushPullStops, bleachBypass, blackPoint,
        dateStampMode, dateStampFormat, dateStampYear, dateStampMonth, dateStampDay,
        dateStampRotationDeg);

    const float u = std::clamp(centerU, 0.0f, 1.0f);
    const float v = std::clamp(centerV, 0.0f, 1.0f);
    const float wUm = patchWidthUm > 1.0f ? patchWidthUm : 60.0f;
    const float hUm = patchHeightUm > 1.0f ? patchHeightUm : 60.0f;

    try {
        agx::MicroscopeSlabResult slab = pipeline->sampleMicroscopeSlab(params, u, v, wUm, hUm);
        return buildMicroscopeSlabJObject(env, slab);
    } catch (const std::bad_alloc&) {
        LOGE("nativeSampleMicroscopeSlab: out of native memory");
        agx::MicroscopeSlabResult empty{};
        empty.ok = false;
        empty.error = "Out of native memory sampling 3D grain slab";
        return buildMicroscopeSlabJObject(env, empty);
    } catch (const std::exception& e) {
        LOGE("nativeSampleMicroscopeSlab exception: %s", e.what());
        agx::MicroscopeSlabResult empty{};
        empty.ok = false;
        empty.error = std::string("Native microscope error: ") + e.what();
        return buildMicroscopeSlabJObject(env, empty);
    } catch (...) {
        LOGE("nativeSampleMicroscopeSlab unknown native exception");
        agx::MicroscopeSlabResult empty{};
        empty.ok = false;
        empty.error = "Unknown native error sampling 3D grain slab";
        return buildMicroscopeSlabJObject(env, empty);
    }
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

    try {
        const jint maxStockId = static_cast<jint>(agx::StockId::COUNT) - 1;
        const auto stock = static_cast<agx::StockId>(
            (stockId >= 0 && stockId <= maxStockId) ? stockId : 0);
        agx::Lut3DData lut = pipeline->bakeViewfinderLut3D(stock, exposureEv);
        jbyteArray jData = lut.rgba8.empty() ? nullptr : vecToJByteArray(env, lut.rgba8);
        jobject obj = env->NewObject(cls, ctor, static_cast<jint>(lut.size), jData, lut.gpuDurationMs);
        clearIfException(env, "NewObject(NativeLut3D)");
        if (jData) env->DeleteLocalRef(jData);
        env->DeleteLocalRef(cls);
        return obj;
    } catch (const std::bad_alloc&) {
        LOGE("nativeBakeViewfinderLut3D: out of native memory");
        jobject emptyObj = env->NewObject(cls, ctor, 33, nullptr, 0.0f);
        clearIfException(env, "NewObject(NativeLut3D oom)");
        env->DeleteLocalRef(cls);
        return emptyObj;
    } catch (const std::exception& e) {
        LOGE("nativeBakeViewfinderLut3D exception: %s", e.what());
        jobject emptyObj = env->NewObject(cls, ctor, 33, nullptr, 0.0f);
        clearIfException(env, "NewObject(NativeLut3D err)");
        env->DeleteLocalRef(cls);
        return emptyObj;
    } catch (...) {
        LOGE("nativeBakeViewfinderLut3D unknown native exception");
        jobject emptyObj = env->NewObject(cls, ctor, 33, nullptr, 0.0f);
        clearIfException(env, "NewObject(NativeLut3D unknown)");
        env->DeleteLocalRef(cls);
        return emptyObj;
    }
}

} // extern "C"
