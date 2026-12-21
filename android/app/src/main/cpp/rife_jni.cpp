#include <jni.h>
#include <android/log.h>
#include <android/bitmap.h>
#include "rife/rife.h"
#include "gpu.h"
#include "cpu.h"
#include "vulkan_gpu_lifecycle.h"
#include "bitmap_scope.h"
#include "jni_utf_scope.h"
#include <cmath>
#include <mutex>
#include <string>
#include <vector>
#include <cstring>
#include <algorithm>
#include <memory>

#define TAG "VeilFrame.RifeNcnn"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

static std::mutex g_rife_mutex;
static RIFE* g_rife = nullptr;
static int g_rife_gpuid = -1;
static veilframe::GpuInstanceLease g_rife_gpu_lease;
static std::string g_rife_model_dir;
static int g_rife_padding = 32;

// Cached global references for zero reflection overhead per frame
static jclass g_bitmapClass = nullptr;
static jmethodID g_createBitmapMethod = nullptr;
static jobject g_argbConfig = nullptr;

// Reusable persistent buffers across frames (mutex-protected)
static std::vector<unsigned char> g_rgb0;
static std::vector<unsigned char> g_rgb1;
static std::vector<unsigned char> g_rgb_out;

static void clear_rife_bitmap_refs(JNIEnv* env) {
    if (g_bitmapClass) {
        env->DeleteGlobalRef(g_bitmapClass);
        g_bitmapClass = nullptr;
    }
    g_createBitmapMethod = nullptr;
    if (g_argbConfig) {
        env->DeleteGlobalRef(g_argbConfig);
        g_argbConfig = nullptr;
    }
}

static jboolean do_rife_native_init(
    JNIEnv* env,
    jstring modelDir,
    jboolean useGpu,
    jint padding
) {
    // Keep exclusive ownership through exception cleanup. A lock scoped only
    // to try released before catch, allowing an unrelated successful init to be
    // overwritten by this failing invocation.
    std::unique_lock<std::mutex> lock(g_rife_mutex, std::defer_lock);
    try {
        lock.lock();

        if (g_rife != nullptr) {
            delete g_rife;
            g_rife = nullptr;
        }
        g_rife_gpu_lease.reset();
        g_rife_gpuid = -1;
        g_rife_model_dir.clear();

        if (!modelDir) {
            LOGE("RIFE modelDir is null");
            return JNI_FALSE;
        }
        veilframe::JniUtfStringScope dir_scope(env, modelDir);
        if (!dir_scope) {
            LOGE("Failed to get modelDir UTF chars");
            return JNI_FALSE;
        }
        std::string dir_str(dir_scope.c_str());
        dir_scope.release();
        g_rife_model_dir = dir_str;

        std::string param_path = dir_str + "/flownet.param";
        FILE* fp = fopen(param_path.c_str(), "rb");
        if (!fp) {
            LOGE("RIFE model files not found in %s", dir_str.c_str());
            return JNI_FALSE;
        }
        fclose(fp);

        veilframe::GpuInstanceLease local_gpu_lease;
        bool gpu_requested = useGpu;
        if (gpu_requested) {
            if (local_gpu_lease.acquire()) {
                gpu_requested = true;
            } else {
                gpu_requested = false;
            }
        }

        int gpu_count = (gpu_requested && local_gpu_lease.is_acquired()) ? ncnn::get_gpu_count() : 0;
        if (gpu_requested && gpu_count > 0) {
            ncnn::VulkanDevice* vkdev = ncnn::get_gpu_device(0);
            g_rife_gpuid = (vkdev != nullptr) ? 0 : -1;
        } else {
            g_rife_gpuid = -1;
        }

        // Release local GPU lease if GPU device could not be acquired or opened
        if (g_rife_gpuid < 0) {
            local_gpu_lease.reset();
        }

        // Detect CPU big cores for maximum throughput
        int cpu_threads = std::max(2, ncnn::get_big_cpu_count());
        if (cpu_threads > 4) cpu_threads = 4; // Balance thermal headroom on mobile

        // Construct RIFE v4 instance: gpuid, tta, tta_temporal, uhd, num_threads, rife_v2, rife_v4, padding
        int init_padding = padding > 0 ? padding : 32;
        g_rife_padding = init_padding;
        // Keep the candidate private until both model loading and JNI setup succeed.
        // If any constructor/load/JNI operation throws, unique_ptr releases it and the
        // globally visible engine remains null rather than partially initialized.
        std::unique_ptr<RIFE> candidate(
            new RIFE(g_rife_gpuid, false, false, false, cpu_threads, false, true, init_padding)
        );

        int ret = candidate->load(dir_str);
        if (ret != 0 && g_rife_gpuid >= 0) {
            LOGI("RIFE GPU load failed (ret=%d), falling back to CPU OpenMP (%d threads)", ret, cpu_threads);
            candidate.reset();
            g_rife_gpuid = -1;
            local_gpu_lease.reset();
            candidate.reset(new RIFE(-1, false, false, false, cpu_threads, false, true, init_padding));
            ret = candidate->load(dir_str);
        }
        if (ret != 0) {
            LOGE("Failed to load RIFE v4 model from %s (ret=%d)", dir_str.c_str(), ret);
            candidate.reset();
            g_rife_gpuid = -1;
            local_gpu_lease.reset();
            return JNI_FALSE;
        }

        // Cache JNI reflection targets globally. Never issue another JNI lookup while
        // an exception is pending, and do not publish the RIFE instance on partial setup.
        if (!g_bitmapClass) {
            jclass localBitmapClass = env->FindClass("android/graphics/Bitmap");
            if (localBitmapClass) {
                g_bitmapClass = static_cast<jclass>(env->NewGlobalRef(localBitmapClass));
                env->DeleteLocalRef(localBitmapClass);
            }
        }
        if (!env->ExceptionCheck() && g_bitmapClass && !g_createBitmapMethod) {
            g_createBitmapMethod = env->GetStaticMethodID(
                g_bitmapClass, "createBitmap",
                "(IILandroid/graphics/Bitmap$Config;)Landroid/graphics/Bitmap;"
            );
        }
        if (env->ExceptionCheck()) {
            LOGE("Failed to resolve Bitmap.createBitmap JNI method");
            env->ExceptionClear();
            clear_rife_bitmap_refs(env);
            candidate.reset();
            g_rife_gpuid = -1;
            local_gpu_lease.reset();
            return JNI_FALSE;
        }

        if (!g_argbConfig) {
            jclass localConfigClass = env->FindClass("android/graphics/Bitmap$Config");
            if (localConfigClass) {
                jfieldID argbField = env->GetStaticFieldID(
                    localConfigClass, "ARGB_8888",
                    "Landroid/graphics/Bitmap$Config;"
                );
                if (!env->ExceptionCheck() && argbField) {
                    jobject localConfig = env->GetStaticObjectField(localConfigClass, argbField);
                    if (localConfig) {
                        g_argbConfig = env->NewGlobalRef(localConfig);
                        env->DeleteLocalRef(localConfig);
                    }
                }
                env->DeleteLocalRef(localConfigClass);
            }
        }

        if (env->ExceptionCheck() || !g_bitmapClass || !g_createBitmapMethod || !g_argbConfig) {
            LOGE("Failed to initialize required Bitmap JNI references");
            if (env->ExceptionCheck()) env->ExceptionClear();
            clear_rife_bitmap_refs(env);
            candidate.reset();
            g_rife_gpuid = -1;
            local_gpu_lease.reset();
            return JNI_FALSE;
        }

        const int loadedPadding = candidate->get_padding();
        // Transfer the lease while candidate still owns the model. If lease transfer fails,
        // stack unwinding destroys candidate and the engine is never published globally.
        if (g_rife_gpuid >= 0) {
            g_rife_gpu_lease = std::move(local_gpu_lease);
        }
        g_rife = candidate.release();

        LOGI("RIFE v4 engine initialized successfully (GPU: %d, threads: %d, padding: %d)",
             g_rife_gpuid, cpu_threads, loadedPadding);
        return JNI_TRUE;
    } catch (const std::bad_alloc& e) {
        if (!lock.owns_lock()) return JNI_FALSE;
        delete g_rife;
        g_rife = nullptr;
        g_rife_gpuid = -1;
        g_rife_gpu_lease.reset();
        g_rife_model_dir.clear();
        LOGE("Out of memory in RIFE nativeInit: %s", e.what());
        return JNI_FALSE;
    } catch (const std::exception& e) {
        if (!lock.owns_lock()) return JNI_FALSE;
        delete g_rife;
        g_rife = nullptr;
        g_rife_gpuid = -1;
        g_rife_gpu_lease.reset();
        g_rife_model_dir.clear();
        LOGE("Exception in RIFE nativeInit: %s", e.what());
        return JNI_FALSE;
    } catch (...) {
        if (!lock.owns_lock()) return JNI_FALSE;
        delete g_rife;
        g_rife = nullptr;
        g_rife_gpuid = -1;
        g_rife_gpu_lease.reset();
        g_rife_model_dir.clear();
        LOGE("Unknown exception in RIFE nativeInit");
        return JNI_FALSE;
    }
}

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_veilframe_app_media_rife_RifeNcnnNative_nativeInit(
    JNIEnv* env, jclass clazz,
    jstring modelDir,
    jboolean useGpu,
    jint padding
) {
    return do_rife_native_init(env, modelDir, useGpu, padding);
}

JNIEXPORT jboolean JNICALL
Java_com_veilframe_app_media_rife_RifeNcnnNative_nativeInit__Ljava_lang_String_2ZI(
    JNIEnv* env, jclass clazz,
    jstring modelDir,
    jboolean useGpu,
    jint padding
) {
    return do_rife_native_init(env, modelDir, useGpu, padding);
}

JNIEXPORT jboolean JNICALL
Java_com_veilframe_app_media_rife_RifeNcnnNative_nativeInit__Ljava_lang_String_2Z(
    JNIEnv* env, jclass clazz,
    jstring modelDir,
    jboolean useGpu
) {
    return do_rife_native_init(env, modelDir, useGpu, 0);
}

JNIEXPORT jobject JNICALL
Java_com_veilframe_app_media_rife_RifeNcnnNative_nativeInterpolate(
    JNIEnv* env, jclass clazz,
    jobject bitmap0,
    jobject bitmap1,
    jfloat timestep
) {
    std::lock_guard<std::mutex> lock(g_rife_mutex);
    if (!g_rife) {
        LOGE("RIFE engine not initialized");
        return nullptr;
    }

    if (!bitmap0 || !bitmap1) {
        LOGE("RIFE input bitmaps cannot be null");
        return nullptr;
    }

    if (!std::isfinite(timestep) || timestep < 0.0f || timestep > 1.0f) {
        LOGE("RIFE invalid interpolation timestep: %f", timestep);
        return nullptr;
    }

    AndroidBitmapInfo info0, info1;
    if (AndroidBitmap_getInfo(env, bitmap0, &info0) != ANDROID_BITMAP_RESULT_SUCCESS ||
        AndroidBitmap_getInfo(env, bitmap1, &info1) != ANDROID_BITMAP_RESULT_SUCCESS) {
        return nullptr;
    }

    if (info0.format != ANDROID_BITMAP_FORMAT_RGBA_8888 ||
        info1.format != ANDROID_BITMAP_FORMAT_RGBA_8888) {
        LOGE("RIFE requires ARGB_8888 format (got %d, %d)", info0.format, info1.format);
        return nullptr;
    }

    if (info0.width != info1.width || info0.height != info1.height) {
        LOGE("Frame dimension mismatch in RIFE");
        return nullptr;
    }

    const int w = info0.width;
    const int h = info0.height;
    if (w <= 0 || h <= 0 ||
        static_cast<uint64_t>(w) * h > veilframe::MAX_BITMAP_PIXELS) {
        LOGE("RIFE rejected invalid frame dimensions: %dx%d", w, h);
        return nullptr;
    }

    const uint64_t pixel_count = static_cast<uint64_t>(w) * h;
    const size_t needed_bytes = static_cast<size_t>(pixel_count) * 3;

    try {
        veilframe::BitmapPixelScope scope0(env, bitmap0);
        if (!scope0.locked || !scope0.pixels) {
            LOGE("Failed to lock bitmap0 pixels");
            return nullptr;
        }

        veilframe::BitmapPixelScope scope1(env, bitmap1);
        if (!scope1.locked || !scope1.pixels) {
            LOGE("Failed to lock bitmap1 pixels");
            return nullptr;
        }

        // Reuse persistent preallocated buffers
        if (g_rgb0.size() < needed_bytes) g_rgb0.resize(needed_bytes);
        if (g_rgb1.size() < needed_bytes) g_rgb1.resize(needed_bytes);
        if (g_rgb_out.size() < needed_bytes) g_rgb_out.resize(needed_bytes);

        const unsigned char* p0 = reinterpret_cast<const unsigned char*>(scope0.pixels);
        const unsigned char* p1 = reinterpret_cast<const unsigned char*>(scope1.pixels);
        unsigned char* d0 = g_rgb0.data();
        unsigned char* d1 = g_rgb1.data();

        const int stride0 = static_cast<int>(info0.stride);
        const int stride1 = static_cast<int>(info1.stride);

        for (int y = 0; y < h; y++) {
            const unsigned char* row0 = p0 + y * stride0;
            const unsigned char* row1 = p1 + y * stride1;
            unsigned char* dst0 = d0 + y * w * 3;
            unsigned char* dst1 = d1 + y * w * 3;
            for (int x = 0; x < w; x++) {
                dst0[x * 3 + 0] = row0[x * 4 + 0];
                dst0[x * 3 + 1] = row0[x * 4 + 1];
                dst0[x * 3 + 2] = row0[x * 4 + 2];
                dst1[x * 3 + 0] = row1[x * 4 + 0];
                dst1[x * 3 + 1] = row1[x * 4 + 1];
                dst1[x * 3 + 2] = row1[x * 4 + 2];
            }
        }

        scope0.unlock();
        scope1.unlock();

        ncnn::Mat in0(w, h, reinterpret_cast<void*>(g_rgb0.data()), (size_t)3u, 1);
        ncnn::Mat in1(w, h, reinterpret_cast<void*>(g_rgb1.data()), (size_t)3u, 1);

        ncnn::Mat outimage(w, h, g_rgb_out.data(), (size_t)3u, 1);
        int ret = g_rife->process(in0, in1, timestep, outimage);
        if (ret != 0 && g_rife_gpuid >= 0 && !g_rife_model_dir.empty()) {
            LOGI("RIFE GPU process failed (%d), dynamically recovering via CPU OpenMP", ret);
            delete g_rife;
            g_rife = nullptr;
            g_rife_gpuid = -1;
            g_rife_gpu_lease.reset();
            int cpu_threads = std::max(2, ncnn::get_big_cpu_count());
            if (cpu_threads > 4) cpu_threads = 4;
            try {
                g_rife = new RIFE(-1, false, false, false, cpu_threads, false, true, g_rife_padding);
                if (g_rife->load(g_rife_model_dir) == 0) {
                    ret = g_rife->process(in0, in1, timestep, outimage);
                } else {
                    LOGE("Failed to reload RIFE model on CPU fallback");
                    delete g_rife;
                    g_rife = nullptr;
                }
            } catch (const std::exception& e) {
                LOGE("Exception in RIFE CPU fallback: %s", e.what());
                delete g_rife;
                g_rife = nullptr;
            } catch (...) {
                LOGE("Unknown exception in RIFE CPU fallback");
                delete g_rife;
                g_rife = nullptr;
            }
        }

        if (ret != 0) {
            LOGE("RIFE process failed with code %d", ret);
            return nullptr;
        }

        if (!g_bitmapClass || !g_createBitmapMethod || !g_argbConfig) {
            LOGE("Bitmap creation JNI references not initialized");
            return nullptr;
        }

        jobject outBitmap = env->CallStaticObjectMethod(
            g_bitmapClass, g_createBitmapMethod,
            w, h, g_argbConfig
        );
        if (!outBitmap) return nullptr;

        AndroidBitmapInfo out_info;
        if (AndroidBitmap_getInfo(env, outBitmap, &out_info) != ANDROID_BITMAP_RESULT_SUCCESS) {
            LOGE("Failed to get outBitmap info");
            return nullptr;
        }

        veilframe::BitmapPixelScope out_scope(env, outBitmap);
        if (!out_scope.locked || !out_scope.pixels) {
            LOGE("Failed to lock outBitmap pixels");
            return nullptr;
        }

        const unsigned char* rgb_out = reinterpret_cast<const unsigned char*>(outimage.data ? outimage.data : g_rgb_out.data());
        unsigned char* p_out = reinterpret_cast<unsigned char*>(out_scope.pixels);
        const int out_stride = static_cast<int>(out_info.stride);

        for (int y = 0; y < h; y++) {
            const unsigned char* src_rgb = rgb_out + y * w * 3;
            unsigned char* dst_row = p_out + y * out_stride;
            for (int x = 0; x < w; x++) {
                dst_row[x * 4 + 0] = src_rgb[x * 3 + 0];
                dst_row[x * 4 + 1] = src_rgb[x * 3 + 1];
                dst_row[x * 4 + 2] = src_rgb[x * 3 + 2];
                dst_row[x * 4 + 3] = 255;
            }
        }
        out_scope.unlock();

        return outBitmap;
    } catch (const std::bad_alloc&) {
        LOGE("RIFE nativeInterpolate out of memory");
        return nullptr;
    } catch (const std::exception& e) {
        LOGE("RIFE nativeInterpolate exception: %s", e.what());
        return nullptr;
    } catch (...) {
        LOGE("RIFE nativeInterpolate unknown exception");
        return nullptr;
    }
}

JNIEXPORT jboolean JNICALL
Java_com_veilframe_app_media_rife_RifeNcnnNative_nativeInterpolateRgbBuffer(
    JNIEnv* env, jclass clazz,
    jobject buf0,
    jobject buf1,
    jobject outBuf,
    jint width,
    jint height,
    jfloat timestep
) {
    std::lock_guard<std::mutex> lock(g_rife_mutex);
    if (!g_rife || !buf0 || !buf1 || !outBuf) {
        LOGE("RIFE nativeInterpolateRgbBuffer invalid engine or buffer");
        return JNI_FALSE;
    }
    if (!std::isfinite(timestep) || timestep < 0.0f || timestep > 1.0f) {
        LOGE("RIFE nativeInterpolateRgbBuffer invalid timestep: %f", timestep);
        return JNI_FALSE;
    }
    const int w = static_cast<int>(width);
    const int h = static_cast<int>(height);
    if (w <= 0 || h <= 0 || static_cast<uint64_t>(w) * h > veilframe::MAX_BITMAP_PIXELS) {
        LOGE("RIFE nativeInterpolateRgbBuffer rejected invalid dimensions: %dx%d", w, h);
        return JNI_FALSE;
    }
    const size_t needed_bytes = static_cast<size_t>(static_cast<uint64_t>(w) * h * 3u);
    auto* ptr0 = static_cast<unsigned char*>(env->GetDirectBufferAddress(buf0));
    auto* ptr1 = static_cast<unsigned char*>(env->GetDirectBufferAddress(buf1));
    auto* ptrOut = static_cast<unsigned char*>(env->GetDirectBufferAddress(outBuf));
    const jlong cap0 = env->GetDirectBufferCapacity(buf0);
    const jlong cap1 = env->GetDirectBufferCapacity(buf1);
    const jlong capOut = env->GetDirectBufferCapacity(outBuf);
    if (!ptr0 || !ptr1 || !ptrOut ||
        cap0 < static_cast<jlong>(needed_bytes) ||
        cap1 < static_cast<jlong>(needed_bytes) ||
        capOut < static_cast<jlong>(needed_bytes)) {
        LOGE("RIFE nativeInterpolateRgbBuffer requires direct ByteBuffers >= %zu bytes", needed_bytes);
        return JNI_FALSE;
    }

    try {
        ncnn::Mat in0(w, h, reinterpret_cast<void*>(ptr0), static_cast<size_t>(3u), 1);
        ncnn::Mat in1(w, h, reinterpret_cast<void*>(ptr1), static_cast<size_t>(3u), 1);
        ncnn::Mat outimage(w, h, reinterpret_cast<void*>(ptrOut), static_cast<size_t>(3u), 1);

        int ret = g_rife->process(in0, in1, timestep, outimage);
        if (ret != 0 && g_rife_gpuid >= 0 && !g_rife_model_dir.empty()) {
            LOGI("RIFE GPU buffer process failed (%d), falling back to CPU OpenMP", ret);
            delete g_rife;
            g_rife = nullptr;
            g_rife_gpuid = -1;
            g_rife_gpu_lease.reset();
            int cpu_threads = std::max(2, ncnn::get_big_cpu_count());
            if (cpu_threads > 4) cpu_threads = 4;
            auto fallback = std::make_unique<RIFE>(-1, false, false, false, cpu_threads, false, true, g_rife_padding);
            if (fallback->load(g_rife_model_dir) == 0) {
                g_rife = fallback.release();
                ret = g_rife->process(in0, in1, timestep, outimage);
            } else {
                return JNI_FALSE;
            }
        }
        if (ret != 0) {
            LOGE("RIFE nativeInterpolateRgbBuffer failed with code %d", ret);
            return JNI_FALSE;
        }
        // RIFE::process reassigns `outimage = in0image`/`in1image` for timestep == 0/1 without writing ptrOut.
        if (outimage.data != ptrOut && outimage.data != nullptr) {
            std::memcpy(ptrOut, outimage.data, needed_bytes);
        }
        return JNI_TRUE;
    } catch (const std::exception& e) {
        LOGE("RIFE nativeInterpolateRgbBuffer exception: %s", e.what());
        return JNI_FALSE;
    } catch (...) {
        LOGE("RIFE nativeInterpolateRgbBuffer unknown exception");
        return JNI_FALSE;
    }
}

JNIEXPORT jboolean JNICALL
Java_com_veilframe_app_media_rife_RifeNcnnNative_nativePackToYuv420Planes(
    JNIEnv* env, jclass,
    jobject srcBuf, jboolean isBgr, jint srcW, jint srcH, jint padW, jint padH,
    jobject yPlane, jint yRowStride, jint yPixelStride,
    jobject uPlane, jint uRowStride, jint uPixelStride,
    jobject vPlane, jint vRowStride, jint vPixelStride
) {
    if (!srcBuf || !yPlane || !uPlane || !vPlane) return JNI_FALSE;
    if (srcW <= 0 || srcH <= 0 || padW < srcW || padH < srcH || (padW & 1) != 0 || (padH & 1) != 0) {
        return JNI_FALSE;
    }
    if (yPixelStride <= 0 || uPixelStride <= 0 || vPixelStride <= 0 ||
        yRowStride < static_cast<jlong>(padW) * yPixelStride ||
        uRowStride < static_cast<jlong>(padW / 2) * uPixelStride ||
        vRowStride < static_cast<jlong>(padW / 2) * vPixelStride) {
        return JNI_FALSE;
    }
    const auto* src = static_cast<const unsigned char*>(env->GetDirectBufferAddress(srcBuf));
    auto* yDst = static_cast<unsigned char*>(env->GetDirectBufferAddress(yPlane));
    auto* uDst = static_cast<unsigned char*>(env->GetDirectBufferAddress(uPlane));
    auto* vDst = static_cast<unsigned char*>(env->GetDirectBufferAddress(vPlane));
    if (!src || !yDst || !uDst || !vDst) return JNI_FALSE;

    const size_t expectedSrc = static_cast<size_t>(srcW) * static_cast<size_t>(srcH) * 3u;
    if (env->GetDirectBufferCapacity(srcBuf) < static_cast<jlong>(expectedSrc)) return JNI_FALSE;
    const jlong reqY = static_cast<jlong>(padH - 1) * yRowStride + static_cast<jlong>(padW - 1) * yPixelStride + 1;
    const jlong reqU = static_cast<jlong>((padH / 2) - 1) * uRowStride + static_cast<jlong>((padW / 2) - 1) * uPixelStride + 1;
    const jlong reqV = static_cast<jlong>((padH / 2) - 1) * vRowStride + static_cast<jlong>((padW / 2) - 1) * vPixelStride + 1;
    if (env->GetDirectBufferCapacity(yPlane) < reqY ||
        env->GetDirectBufferCapacity(uPlane) < reqU ||
        env->GetDirectBufferCapacity(vPlane) < reqV) {
        return JNI_FALSE;
    }

    auto readRgb = [&](int x, int y, int& r, int& g, int& b) {
        if (x >= srcW || y >= srcH) {
            r = 0; g = 0; b = 0;
            return;
        }
        const unsigned char* p = src + (static_cast<size_t>(y) * srcW + x) * 3u;
        if (isBgr) {
            b = p[0]; g = p[1]; r = p[2];
        } else {
            r = p[0]; g = p[1]; b = p[2];
        }
    };

    for (int y = 0; y < padH; y += 2) {
        unsigned char* yRow0 = yDst + static_cast<size_t>(y) * yRowStride;
        unsigned char* yRow1 = yDst + static_cast<size_t>(y + 1) * yRowStride;
        unsigned char* uRow = uDst + static_cast<size_t>(y / 2) * uRowStride;
        unsigned char* vRow = vDst + static_cast<size_t>(y / 2) * vRowStride;
        for (int x = 0; x < padW; x += 2) {
            int r00, g00, b00, r01, g01, b01, r10, g10, b10, r11, g11, b11;
            readRgb(x,     y,     r00, g00, b00);
            readRgb(x + 1, y,     r01, g01, b01);
            readRgb(x,     y + 1, r10, g10, b10);
            readRgb(x + 1, y + 1, r11, g11, b11);

            auto luma = [](int r, int g, int b) -> unsigned char {
                int yv = ((66 * r + 129 * g + 25 * b + 128) >> 8) + 16;
                return static_cast<unsigned char>(yv < 16 ? 16 : (yv > 235 ? 235 : yv));
            };
            yRow0[x * yPixelStride] = luma(r00, g00, b00);
            yRow0[(x + 1) * yPixelStride] = luma(r01, g01, b01);
            yRow1[x * yPixelStride] = luma(r10, g10, b10);
            yRow1[(x + 1) * yPixelStride] = luma(r11, g11, b11);

            const int rAvg = (r00 + r01 + r10 + r11 + 2) >> 2;
            const int gAvg = (g00 + g01 + g10 + g11 + 2) >> 2;
            const int bAvg = (b00 + b01 + b10 + b11 + 2) >> 2;
            int uv = ((-38 * rAvg - 74 * gAvg + 112 * bAvg + 128) >> 8) + 128;
            int vv = ((112 * rAvg - 94 * gAvg - 18 * bAvg + 128) >> 8) + 128;
            uRow[(x / 2) * uPixelStride] = static_cast<unsigned char>(uv < 16 ? 16 : (uv > 240 ? 240 : uv));
            vRow[(x / 2) * vPixelStride] = static_cast<unsigned char>(vv < 16 ? 16 : (vv > 240 ? 240 : vv));
        }
    }
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_veilframe_app_media_rife_RifeNcnnNative_nativeRgbBufferToBgrArray(
    JNIEnv* env, jclass,
    jobject rgbBuf, jbyteArray dstBgr, jint width, jint height
) {
    if (!rgbBuf || !dstBgr || width <= 0 || height <= 0) return JNI_FALSE;
    const uint64_t totalPixels64 = static_cast<uint64_t>(width) * static_cast<uint64_t>(height);
    if (totalPixels64 > static_cast<uint64_t>(64ULL * 1024ULL * 1024ULL) ||
        totalPixels64 > static_cast<uint64_t>(std::numeric_limits<jsize>::max()) / 3ULL) {
        return JNI_FALSE;
    }
    const size_t totalPixels = static_cast<size_t>(totalPixels64);
    const size_t needed = totalPixels * 3u;
    const auto* src = static_cast<const unsigned char*>(env->GetDirectBufferAddress(rgbBuf));
    if (!src || env->GetDirectBufferCapacity(rgbBuf) < static_cast<jlong>(needed)) return JNI_FALSE;
    if (env->GetArrayLength(dstBgr) < static_cast<jsize>(needed)) return JNI_FALSE;
    auto* dst = reinterpret_cast<unsigned char*>(env->GetPrimitiveArrayCritical(dstBgr, nullptr));
    if (!dst) return JNI_FALSE;
    for (size_t i = 0; i < totalPixels; ++i) {
        const size_t p = i * 3u;
        dst[p + 0] = src[p + 2];
        dst[p + 1] = src[p + 1];
        dst[p + 2] = src[p + 0];
    }
    env->ReleasePrimitiveArrayCritical(dstBgr, dst, 0);
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_veilframe_app_media_rife_RifeNcnnNative_nativeApplyTemporalNoiseAndPackYuv420(
    JNIEnv* env, jclass,
    jobject yuv420pBuf, jint width, jint height,
    jint frameIndex, jint lumaNoiseAmp, jint chromaNoiseAmp,
    jobject yPlane, jint yRowStride, jint yPixelStride,
    jobject uPlane, jint uRowStride, jint uPixelStride,
    jobject vPlane, jint vRowStride, jint vPixelStride
) {
    if (!yuv420pBuf || !yPlane || !uPlane || !vPlane) return JNI_FALSE;
    if (width <= 0 || height <= 0 || (width & 1) != 0 || (height & 1) != 0) return JNI_FALSE;
    if (yRowStride < width || yPixelStride <= 0 || uRowStride < (width / 2) || uPixelStride <= 0 ||
        vRowStride < (width / 2) || vPixelStride <= 0) {
        return JNI_FALSE;
    }

    const auto* src = static_cast<const unsigned char*>(env->GetDirectBufferAddress(yuv420pBuf));
    auto* yDst = static_cast<unsigned char*>(env->GetDirectBufferAddress(yPlane));
    auto* uDst = static_cast<unsigned char*>(env->GetDirectBufferAddress(uPlane));
    auto* vDst = static_cast<unsigned char*>(env->GetDirectBufferAddress(vPlane));
    if (!src || !yDst || !uDst || !vDst) return JNI_FALSE;

    const size_t yBytes = static_cast<size_t>(width) * static_cast<size_t>(height);
    const size_t uvW = static_cast<size_t>(width) / 2u;
    const size_t uvH = static_cast<size_t>(height) / 2u;
    const size_t uvBytes = uvW * uvH;
    const size_t expectedSrc = yBytes + 2u * uvBytes;
    if (env->GetDirectBufferCapacity(yuv420pBuf) < static_cast<jlong>(expectedSrc)) return JNI_FALSE;

    const jlong reqY = static_cast<jlong>(height - 1) * yRowStride + static_cast<jlong>(width - 1) * yPixelStride + 1;
    const jlong reqU = static_cast<jlong>(uvH - 1) * uRowStride + static_cast<jlong>(uvW - 1) * uPixelStride + 1;
    const jlong reqV = static_cast<jlong>(uvH - 1) * vRowStride + static_cast<jlong>(uvW - 1) * vPixelStride + 1;
    if (env->GetDirectBufferCapacity(yPlane) < reqY ||
        env->GetDirectBufferCapacity(uPlane) < reqU ||
        env->GetDirectBufferCapacity(vPlane) < reqV) {
        return JNI_FALSE;
    }

    const unsigned char* srcY = src;
    const unsigned char* srcU = src + yBytes;
    const unsigned char* srcV = srcU + uvBytes;

    const int clampedLumaAmp = lumaNoiseAmp < 0 ? 0 : (lumaNoiseAmp > 24 ? 24 : lumaNoiseAmp);
    const int clampedChromaAmp = chromaNoiseAmp < 0 ? 0 : (chromaNoiseAmp > 16 ? 16 : chromaNoiseAmp);
    const uint32_t frameSeed = (static_cast<uint32_t>(frameIndex + 1) * 0x9E3779B9u) ^ 0x85EBCA6Bu;

    // Pack Y plane with zero-mean deterministic per-frame temporal noise
    for (int y = 0; y < height; ++y) {
        const unsigned char* srcRow = srcY + static_cast<size_t>(y) * width;
        unsigned char* dstRow = yDst + static_cast<size_t>(y) * yRowStride;
        if (clampedLumaAmp == 0) {
            if (yPixelStride == 1) {
                std::memcpy(dstRow, srcRow, static_cast<size_t>(width));
            } else {
                for (int x = 0; x < width; ++x) dstRow[x * yPixelStride] = srcRow[x];
            }
            continue;
        }
        uint32_t rng = frameSeed ^ (static_cast<uint32_t>(y + 1) * 0xC2B2AE35u);
        if (rng == 0u) rng = 0x27D4EB2Fu;
        const uint32_t mod = static_cast<uint32_t>(clampedLumaAmp * 2 + 1);
        for (int x = 0; x < width; ++x) {
            rng ^= rng << 13;
            rng ^= rng >> 17;
            rng ^= rng << 5;
            const int delta = static_cast<int>(rng % mod) - clampedLumaAmp;
            int v = static_cast<int>(srcRow[x]) + delta;
            if (v < 0) v = 0;
            else if (v > 255) v = 255;
            dstRow[x * yPixelStride] = static_cast<unsigned char>(v);
        }
    }

    // Pack U and V planes (with subtle chroma noise only when enabled)
    for (size_t y = 0; y < uvH; ++y) {
        const unsigned char* srcURow = srcU + y * uvW;
        const unsigned char* srcVRow = srcV + y * uvW;
        unsigned char* dstURow = uDst + y * uRowStride;
        unsigned char* dstVRow = vDst + y * vRowStride;
        if (clampedChromaAmp == 0) {
            if (uPixelStride == 1) {
                std::memcpy(dstURow, srcURow, uvW);
            } else {
                for (size_t x = 0; x < uvW; ++x) dstURow[x * uPixelStride] = srcURow[x];
            }
            if (vPixelStride == 1) {
                std::memcpy(dstVRow, srcVRow, uvW);
            } else {
                for (size_t x = 0; x < uvW; ++x) dstVRow[x * vPixelStride] = srcVRow[x];
            }
            continue;
        }
        uint32_t rngU = (frameSeed ^ 0xA5A5A5A5u) ^ (static_cast<uint32_t>(y + 1) * 0x165667B1u);
        if (rngU == 0u) rngU = 0x1B873593u;
        const uint32_t modC = static_cast<uint32_t>(clampedChromaAmp * 2 + 1);
        for (size_t x = 0; x < uvW; ++x) {
            rngU ^= rngU << 13;
            rngU ^= rngU >> 17;
            rngU ^= rngU << 5;
            int u = static_cast<int>(srcURow[x]) + (static_cast<int>(rngU % modC) - clampedChromaAmp);
            int v = static_cast<int>(srcVRow[x]) + (static_cast<int>((rngU >> 16) % modC) - clampedChromaAmp);
            if (u < 0) u = 0; else if (u > 255) u = 255;
            if (v < 0) v = 0; else if (v > 255) v = 255;
            dstURow[x * uPixelStride] = static_cast<unsigned char>(u);
            dstVRow[x * vPixelStride] = static_cast<unsigned char>(v);
        }
    }
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_veilframe_app_media_rife_RifeNcnnNative_nativeRelease(
    JNIEnv* env, jclass clazz
) {
    try {
        std::lock_guard<std::mutex> lock(g_rife_mutex);
        if (g_rife) {
            delete g_rife;
            g_rife = nullptr;
        }
        g_rife_gpuid = -1;
        g_rife_model_dir.clear();
        g_rife_gpu_lease.reset();

        if (g_bitmapClass) {
            env->DeleteGlobalRef(g_bitmapClass);
            g_bitmapClass = nullptr;
            g_createBitmapMethod = nullptr;
        }
        if (g_argbConfig) {
            env->DeleteGlobalRef(g_argbConfig);
            g_argbConfig = nullptr;
        }
        g_rgb0.clear();
        g_rgb0.shrink_to_fit();
        g_rgb1.clear();
        g_rgb1.shrink_to_fit();
        g_rgb_out.clear();
        g_rgb_out.shrink_to_fit();
        LOGI("RIFE engine released and buffers reclaimed");
    } catch (...) {
        LOGE("Exception in RIFE nativeRelease");
    }
}

JNIEXPORT jstring JNICALL
Java_com_veilframe_app_media_rife_RifeNcnnNative_nativeGetGpuName(
    JNIEnv* env, jclass clazz
) {
    try {
        veilframe::GpuInstanceLease lease(true);
        if (!lease.is_acquired() || ncnn::get_gpu_count() <= 0) {
            return env->NewStringUTF("");
        }
        ncnn::VulkanDevice* vkdev = ncnn::get_gpu_device(0);
        if (!vkdev) {
            return env->NewStringUTF("");
        }
        const char* name = vkdev->info.device_name();
        if (!name) {
            return env->NewStringUTF("");
        }
        return env->NewStringUTF(name);
    } catch (...) {
        return env->NewStringUTF("");
    }
}

} // extern "C"
