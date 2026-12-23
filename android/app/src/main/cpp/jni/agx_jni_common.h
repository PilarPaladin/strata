#pragma once

#include <jni.h>
#include <android/log.h>

#include <cstddef>
#include <cstdint>
#include <limits>
#include <string>
#include <vector>

namespace agx::jni_util {

constexpr const char* kLogTag = "AgxDarkroomJNI";

#ifndef AGX_JNI_LOGI
#define AGX_JNI_LOGI(...) __android_log_print(ANDROID_LOG_INFO, agx::jni_util::kLogTag, __VA_ARGS__)
#endif

#ifndef AGX_JNI_LOGE
#define AGX_JNI_LOGE(...) __android_log_print(ANDROID_LOG_ERROR, agx::jni_util::kLogTag, __VA_ARGS__)
#endif

inline bool clearIfException(JNIEnv* env, const char* context) {
    if (env->ExceptionCheck()) {
        AGX_JNI_LOGE("JNI exception during %s", context);
        env->ExceptionClear();
        return true;
    }
    return false;
}

inline std::string jstringToStd(JNIEnv* env, jstring s) {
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

inline jstring safeNewStringUTF(JNIEnv* env, const std::string& s) {
    jstring js = env->NewStringUTF(s.c_str());
    if (!js || env->ExceptionCheck()) {
        clearIfException(env, "NewStringUTF");
        return nullptr;
    }
    return js;
}

inline jbyteArray vecToJByteArray(JNIEnv* env, const std::vector<uint8_t>& v) {
    if (v.size() > static_cast<size_t>(std::numeric_limits<jsize>::max())) {
        AGX_JNI_LOGE("vecToJByteArray overflow: size=%zu", v.size());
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

inline jbyteArray u16VecToJByteArray(JNIEnv* env, const std::vector<uint16_t>& v) {
    const size_t totalBytes = v.size() * sizeof(uint16_t);
    if (totalBytes > static_cast<size_t>(std::numeric_limits<jsize>::max())) {
        AGX_JNI_LOGE("u16VecToJByteArray overflow: bytes=%zu", totalBytes);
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

} // namespace agx::jni_util
