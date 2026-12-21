// Pure C++17 JNI bridge for OCRia-nano v1.5.2 TNMX E axial attention table head.
// Zero OpenCV or NCNN link dependency (~50 KB stripped ARM64 .so).
#include <cerrno>
#include <jni.h>
#include <limits>
#include <malloc.h>
#include <memory>
#include <string>
#include <vector>

#include "tnet_axial_ref.hpp"

namespace {
void throwIllegalState(JNIEnv* env, const char* msg) {
    if (env->ExceptionCheck()) return;
    jclass cls = env->FindClass("java/lang/IllegalStateException");
    if (cls != nullptr) {
        env->ThrowNew(cls, msg);
    }
}
}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_veilframe_app_ocr_OcrAxialHeadNative_nativeLoad(
    JNIEnv* env, jclass /*clazz*/, jstring pathStr) {
    if (pathStr == nullptr) {
        throwIllegalState(env, "TNMX axial head path is null");
        return 0;
    }
    const char* cPath = env->GetStringUTFChars(pathStr, nullptr);
    if (cPath == nullptr) {
        throwIllegalState(env, "Failed to decode TNMX axial head path");
        return 0;
    }
    std::string path(cPath);
    env->ReleaseStringUTFChars(pathStr, cPath);
    try {
        auto head = std::make_unique<ocria::native::AxialGridHeadCpp>();
        head->load(path);
        return reinterpret_cast<jlong>(head.release());
    } catch (const std::exception& e) {
        throwIllegalState(env, e.what());
        return 0;
    }
}

JNIEXPORT void JNICALL
Java_com_veilframe_app_ocr_OcrAxialHeadNative_nativeDestroy(
    JNIEnv* /*env*/, jclass /*clazz*/, jlong handle) {
    if (handle != 0) {
        delete reinterpret_cast<ocria::native::AxialGridHeadCpp*>(handle);
    }
}

JNIEXPORT jboolean JNICALL
Java_com_veilframe_app_ocr_OcrAxialHeadNative_nativePurgeAllocator(
    JNIEnv* /*env*/, jclass /*clazz*/) {
#if defined(__ANDROID__) && defined(M_PURGE)
    return mallopt(M_PURGE, 0) != 0 ? JNI_TRUE : JNI_FALSE;
#elif defined(__linux__) && defined(__GLIBC__)
    return malloc_trim(0) != 0 ? JNI_TRUE : JNI_FALSE;
#else
    return JNI_FALSE;
#endif
}

JNIEXPORT jfloatArray JNICALL
Java_com_veilframe_app_ocr_OcrAxialHeadNative_nativeForward(
    JNIEnv* env, jclass /*clazz*/, jlong handle, jfloatArray featsArr, jint rows, jint cols) {
    if (handle == 0 || featsArr == nullptr || rows <= 0 || cols <= 0) {
        throwIllegalState(env, "Invalid arguments to OcrAxialHeadNative.nativeForward");
        return nullptr;
    }
    const jsize nFeats = env->GetArrayLength(featsArr);
    const jlong cells = static_cast<jlong>(rows) * static_cast<jlong>(cols);
    auto* head = reinterpret_cast<ocria::native::AxialGridHeadCpp*>(handle);
    if (nFeats <= 0 || cells <= 0 || (nFeats % cells) != 0 ||
        (static_cast<jlong>(nFeats) / cells) != head->input_dim()) {
        throwIllegalState(env, "Feature array length must match rows * cols * axial inputDim");
        return nullptr;
    }
    jfloat* feats = env->GetFloatArrayElements(featsArr, nullptr);
    if (feats == nullptr) {
        throwIllegalState(env, "Failed to pin feature array");
        return nullptr;
    }
    std::vector<float> mr, md, hd;
    try {
        head->forward(feats, rows, cols, mr, md, hd);
    } catch (const std::exception& e) {
        env->ReleaseFloatArrayElements(featsArr, feats, JNI_ABORT);
        throwIllegalState(env, e.what());
        return nullptr;
    }
    env->ReleaseFloatArrayElements(featsArr, feats, JNI_ABORT);

    const size_t totalOut = mr.size() + md.size() + hd.size();
    if (totalOut > static_cast<size_t>(std::numeric_limits<jsize>::max())) {
        throwIllegalState(env, "Axial output exceeds jsize limit");
        return nullptr;
    }
    const jsize outLen = static_cast<jsize>(totalOut);
    jfloatArray out = env->NewFloatArray(outLen);
    if (out == nullptr) {
        throwIllegalState(env, "Failed to allocate axial output array");
        return nullptr;
    }
    jsize off = 0;
    if (!mr.empty()) {
        env->SetFloatArrayRegion(out, off, static_cast<jsize>(mr.size()), mr.data());
        off += static_cast<jsize>(mr.size());
    }
    if (!md.empty()) {
        env->SetFloatArrayRegion(out, off, static_cast<jsize>(md.size()), md.data());
        off += static_cast<jsize>(md.size());
    }
    if (!hd.empty()) {
        env->SetFloatArrayRegion(out, off, static_cast<jsize>(hd.size()), hd.data());
    }
    return out;
}

}  // extern "C"
