#include <jni.h>
#include <android/log.h>
#include <android/bitmap.h>
#include <android/asset_manager_jni.h>
#include "net.h"
#include "bitmap_scope.h"
#include "vulkan_gpu_lifecycle.h"
#include "jni_utf_scope.h"
#include <algorithm>
#include <mutex>
#include <cmath>
#include <memory>
#include <string>

#define TAG "VeilFrame.MattingNcnn"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

static std::mutex g_matting_mutex;
static ncnn::Net* g_u2netp_net = nullptr;
static ncnn::Net* g_modnet_net = nullptr;
static veilframe::GpuInstanceLease g_u2netp_gpu_lease;
static veilframe::GpuInstanceLease g_modnet_gpu_lease;

static ncnn::UnlockedPoolAllocator g_matting_blob_allocator;
static ncnn::PoolAllocator g_matting_workspace_allocator;

enum MattingModelType {
    MODEL_U2NETP = 0,
    MODEL_MODNET = 1
};

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_veilframe_app_cv_segmentation_ncnn_NcnnMattingNative_nativeInit(
    JNIEnv* env, jclass clazz,
    jobject assetManager,
    jstring paramPath,
    jstring binPath,
    jint modelType,
    jboolean useGpu,
    jboolean isAsset
) {
    try {
        std::lock_guard<std::mutex> lock(g_matting_mutex);

        if (modelType != MODEL_U2NETP && modelType != MODEL_MODNET) {
            LOGE("Invalid matting model type: %d", modelType);
            return JNI_FALSE;
        }

        if (!paramPath || !binPath) {
            LOGE("Matting paramPath or binPath is null");
            return JNI_FALSE;
        }

        veilframe::JniUtfStringScope param_c(env, paramPath);
        if (!param_c) {
            LOGE("Failed to get paramPath UTF chars");
            return JNI_FALSE;
        }

        veilframe::JniUtfStringScope bin_c(env, binPath);
        if (!bin_c) {
            LOGE("Failed to get binPath UTF chars");
            return JNI_FALSE;
        }

        // Declare the lease first: on an early return or exception, destroy the
        // partially loaded Net (including Vulkan pipelines) before its GPU lease.
        veilframe::GpuInstanceLease local_lease;
        std::unique_ptr<ncnn::Net> net = std::make_unique<ncnn::Net>();
        net->opt.lightmode = true;
        net->opt.num_threads = 4;
        net->opt.blob_allocator = &g_matting_blob_allocator;
        net->opt.workspace_allocator = &g_matting_workspace_allocator;

        if (useGpu) {
            if (local_lease.acquire() && ncnn::get_gpu_count() > 0) {
                net->opt.use_vulkan_compute = true;
            } else {
                local_lease.reset();
                net->opt.use_vulkan_compute = false;
            }
        } else {
            net->opt.use_vulkan_compute = false;
        }

        int ret_param = -1;
        int ret_bin = -1;

        if (isAsset) {
            AAssetManager* mgr = AAssetManager_fromJava(env, assetManager);
            if (mgr == nullptr) {
                LOGE("AAssetManager_fromJava returned null");
                return JNI_FALSE;
            }
            ret_param = net->load_param(mgr, param_c.c_str());
            ret_bin = net->load_model(mgr, bin_c.c_str());
        } else {
            ret_param = net->load_param(param_c.c_str());
            ret_bin = net->load_model(bin_c.c_str());
        }

        if (ret_param != 0 || ret_bin != 0) {
            LOGE("Failed to load matting model: param=%d, bin=%d (type=%d, isAsset=%d)",
                 ret_param, ret_bin, modelType, isAsset ? 1 : 0);
            return JNI_FALSE;
        }

        const bool use_vulkan = net->opt.use_vulkan_compute;
        if (modelType == MODEL_U2NETP) {
            if (g_u2netp_net != nullptr) {
                delete g_u2netp_net;
            }
            g_u2netp_net = net.release();
            g_u2netp_gpu_lease = std::move(local_lease);
        } else {
            if (g_modnet_net != nullptr) {
                delete g_modnet_net;
            }
            g_modnet_net = net.release();
            g_modnet_gpu_lease = std::move(local_lease);
        }

        LOGI("Matting model %d loaded successfully (GPU: %d)", modelType, use_vulkan ? 1 : 0);
        return JNI_TRUE;
    } catch (const std::bad_alloc& e) {
        LOGE("Out of memory in Matting nativeInit: %s", e.what());
        return JNI_FALSE;
    } catch (const std::exception& e) {
        LOGE("Exception in Matting nativeInit: %s", e.what());
        return JNI_FALSE;
    } catch (...) {
        LOGE("Unknown exception in Matting nativeInit");
        return JNI_FALSE;
    }
}

JNIEXPORT jboolean JNICALL
Java_com_veilframe_app_cv_segmentation_ncnn_NcnnMattingNative_isModelLoaded(
    JNIEnv* env, jclass clazz,
    jint modelType
) {
    try {
        if (modelType != MODEL_U2NETP && modelType != MODEL_MODNET) return JNI_FALSE;
        std::lock_guard<std::mutex> lock(g_matting_mutex);
        ncnn::Net* net = (modelType == MODEL_U2NETP) ? g_u2netp_net : g_modnet_net;
        return (net != nullptr) ? JNI_TRUE : JNI_FALSE;
    } catch (...) {
        return JNI_FALSE;
    }
}

JNIEXPORT jboolean JNICALL
Java_com_veilframe_app_cv_segmentation_ncnn_NcnnMattingNative_isModelGpu(
    JNIEnv* env, jclass clazz, jint modelType
) {
    try {
        if (modelType != MODEL_U2NETP && modelType != MODEL_MODNET) return JNI_FALSE;
        std::lock_guard<std::mutex> lock(g_matting_mutex);
        ncnn::Net* net = (modelType == MODEL_U2NETP) ? g_u2netp_net : g_modnet_net;
        return net && net->opt.use_vulkan_compute ? JNI_TRUE : JNI_FALSE;
    } catch (...) { return JNI_FALSE; }
}

JNIEXPORT jobject JNICALL
Java_com_veilframe_app_cv_segmentation_ncnn_NcnnMattingNative_nativeProcess(
    JNIEnv* env, jclass clazz,
    jobject srcBitmap,
    jint modelType,
    jboolean useGpu,
    jboolean letterbox
) {
    try {
        std::lock_guard<std::mutex> lock(g_matting_mutex);

        if (modelType != MODEL_U2NETP && modelType != MODEL_MODNET) {
            LOGE("Invalid matting model type: %d", modelType);
            return nullptr;
        }

        ncnn::Net* net = (modelType == MODEL_U2NETP) ? g_u2netp_net : g_modnet_net;
        if (net == nullptr) {
            LOGE("Model %d is not initialized", modelType);
            return nullptr;
        }
        if (!srcBitmap) return nullptr;

        AndroidBitmapInfo info;
        if (AndroidBitmap_getInfo(env, srcBitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS) {
            LOGE("AndroidBitmap_getInfo failed");
            return nullptr;
        }

        if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) {
            LOGE("Source bitmap format must be RGBA_8888");
            return nullptr;
        }

        const int src_w = info.width;
        const int src_h = info.height;
        if (src_w <= 0 || src_h <= 0 ||
            static_cast<uint64_t>(src_w) * src_h > veilframe::MAX_BITMAP_PIXELS) {
            LOGE("Rejected invalid matting dimensions: %dx%d", src_w, src_h);
            return nullptr;
        }

        veilframe::BitmapPixelScope src_scope(env, srcBitmap);
        if (!src_scope.locked || !src_scope.pixels) {
            LOGE("AndroidBitmap_lockPixels failed");
            return nullptr;
        }

        const int target = (modelType == MODEL_U2NETP) ? 320 : 512;

        int scaled_w = target;
        int scaled_h = target;
        int pad_left = 0, pad_right = 0, pad_top = 0, pad_bottom = 0;

        if (letterbox) {
            // Aspect-preserving letterbox scale with constant border padding
            const float scale = std::min(static_cast<float>(target) / src_w, static_cast<float>(target) / src_h);
            scaled_w = std::min(target, std::max(1, static_cast<int>(std::round(src_w * scale))));
            scaled_h = std::min(target, std::max(1, static_cast<int>(std::round(src_h * scale))));

            pad_left = (target - scaled_w) / 2;
            pad_right = target - scaled_w - pad_left;
            pad_top = (target - scaled_h) / 2;
            pad_bottom = target - scaled_h - pad_top;

            LOGI("Letterbox matting: src=%dx%d, scaled=%dx%d, pad=[top=%d, bot=%d, left=%d, right=%d], target=%d",
                 src_w, src_h, scaled_w, scaled_h, pad_top, pad_bottom, pad_left, pad_right, target);
        } else {
            LOGI("Direct resize matting: src=%dx%d -> %dx%d (full tensor utilization)",
                 src_w, src_h, target, target);
        }

        ncnn::Mat in_scaled = ncnn::Mat::from_pixels_resize(
            reinterpret_cast<const unsigned char*>(src_scope.pixels),
            ncnn::Mat::PIXEL_RGBA2RGB,
            src_w, src_h,
            static_cast<int>(info.stride),
            scaled_w, scaled_h
        );

        src_scope.unlock();
        if (in_scaled.empty() || in_scaled.w != scaled_w || in_scaled.h != scaled_h ||
            in_scaled.c != 3) return nullptr;

        if (modelType == MODEL_U2NETP) {
            // ImageNet mean/std
            const float mean_vals[3] = {0.485f * 255.f, 0.456f * 255.f, 0.406f * 255.f};
            const float norm_vals[3] = {1.0f / (0.229f * 255.f), 1.0f / (0.224f * 255.f), 1.0f / (0.225f * 255.f)};
            in_scaled.substract_mean_normalize(mean_vals, norm_vals);
        } else {
            // MODNet [-1.0, 1.0]
            const float mean_vals[3] = {127.5f, 127.5f, 127.5f};
            const float norm_vals[3] = {0.0078431f, 0.0078431f, 0.0078431f};
            in_scaled.substract_mean_normalize(mean_vals, norm_vals);
        }

        ncnn::Mat in;
        if (letterbox && (pad_top > 0 || pad_bottom > 0 || pad_left > 0 || pad_right > 0)) {
            // 0.0f in normalized space is exact neutral gray / ImageNet mean
            ncnn::copy_make_border(
                in_scaled, in,
                pad_top, pad_bottom, pad_left, pad_right,
                ncnn::BORDER_CONSTANT, 0.0f
            );
        } else {
            in = in_scaled;
        }

        ncnn::Extractor ex = net->create_extractor();
        ex.set_light_mode(true);

        const char* in_blob = (modelType == MODEL_U2NETP) ? "in0" : "input";
        const char* out_blob = (modelType == MODEL_U2NETP) ? "out0" : "output";

        if (in.empty() || in.w != target || in.h != target || ex.input(in_blob, in) != 0) {
            LOGE("Matting input tensor rejected");
            return nullptr;
        }
        ncnn::Mat out;
        int ret_extract = ex.extract(out_blob, out);
        // Our two supported graphs expose a single, unpacked float probability
        // plane at the model input resolution. Never reinterpret half/packed data.
        if (ret_extract != 0 || out.empty() || (out.dims != 2 && out.dims != 3) ||
            out.c != 1 || out.elempack != 1 || out.elemsize != sizeof(float) ||
            out.w != target || out.h != target) {
            LOGE("NCNN extract failed (code %d, empty=%d, dims=%d, c=%d, w=%d, h=%d)",
                 ret_extract, out.empty(), out.dims, out.c, out.w, out.h);
            return nullptr;
        }

        // Unpad output to recover active aspect region when letterboxing
        ncnn::Mat out_unpadded;
        if (letterbox && (pad_top > 0 || pad_bottom > 0 || pad_left > 0 || pad_right > 0)) {
            ncnn::copy_cut_border(
                out, out_unpadded,
                pad_top, pad_bottom, pad_left, pad_right
            );
        } else {
            out_unpadded = out;
        }

        if (out_unpadded.empty() || out_unpadded.c != 1 ||
            out_unpadded.elempack != 1 || out_unpadded.elemsize != sizeof(float) ||
            out_unpadded.w != scaled_w || out_unpadded.h != scaled_h) {
            LOGE("Unpadded matting tensor is invalid (empty=%d, dims=%d, c=%d, w=%d, h=%d)",
                 out_unpadded.empty(), out_unpadded.dims, out_unpadded.c, out_unpadded.w, out_unpadded.h);
            return nullptr;
        }

        // The bundled U2-Net-P graph ends in convsigmoid_112 producing out0
        // (NCNN convolution activation parameter 9=4 == sigmoid). Both models
        // therefore return values in [0,1], not logits. Never activate twice.
        float* ptr = reinterpret_cast<float*>(out_unpadded.data);
        if (!ptr) return nullptr;
        const int size = out_unpadded.w * out_unpadded.h;
        float min_val = 1.f;
        float max_val = 0.f;
        for (int i = 0; i < size; i++) {
            if (!std::isfinite(ptr[i]) || ptr[i] < -0.02f || ptr[i] > 1.02f) {
                LOGE("Matting output violates probability contract");
                return nullptr;
            }
            ptr[i] = std::max(0.f, std::min(1.f, ptr[i]));
            min_val = std::min(min_val, ptr[i]);
            max_val = std::max(max_val, ptr[i]);
        }
        if (modelType == MODEL_U2NETP) {
            // Retain the upstream saliency normPRED convention for compatibility.
            // Flat outputs retain their original probability rather than dividing
            // by a near-zero range. This is saliency, not calibrated opacity.
            const float range = max_val - min_val;
            if (range > 1e-4f) {
                for (int i = 0; i < size; i++) {
                    ptr[i] = (ptr[i] - min_val) / range;
                }
            }
        }

        // Upscale output alpha matte directly to source dimensions
        ncnn::Mat alpha_full;
        ncnn::resize_bilinear(out_unpadded, alpha_full, src_w, src_h);
        if (alpha_full.empty() || alpha_full.data == nullptr || alpha_full.w != src_w || alpha_full.h != src_h) {
            LOGE("Matting resize_bilinear output is invalid");
            return nullptr;
        }

        // Create Java Bitmap for the mask (ARGB_8888)
        jclass bitmapClass = env->FindClass("android/graphics/Bitmap");
        if (!bitmapClass) return nullptr;

        jmethodID createBitmapMethod = env->GetStaticMethodID(
            bitmapClass, "createBitmap",
            "(IILandroid/graphics/Bitmap$Config;)Landroid/graphics/Bitmap;"
        );
        if (!createBitmapMethod) return nullptr;

        jclass configClass = env->FindClass("android/graphics/Bitmap$Config");
        if (!configClass) return nullptr;

        jfieldID argbField = env->GetStaticFieldID(configClass, "ARGB_8888", "Landroid/graphics/Bitmap$Config;");
        if (!argbField) return nullptr;

        jobject argbConfig = env->GetStaticObjectField(configClass, argbField);
        if (env->ExceptionCheck() || !argbConfig) {
            if (env->ExceptionCheck()) env->ExceptionClear();
            LOGE("Failed to resolve Bitmap.Config.ARGB_8888");
            return nullptr;
        }
        jobject maskBitmap = env->CallStaticObjectMethod(
            bitmapClass, createBitmapMethod,
            src_w, src_h, argbConfig
        );
        if (env->ExceptionCheck() || !maskBitmap) {
            if (env->ExceptionCheck()) env->ExceptionClear();
            LOGE("Failed to allocate mask bitmap");
            return nullptr;
        }

        AndroidBitmapInfo mask_info;
        if (AndroidBitmap_getInfo(env, maskBitmap, &mask_info) != ANDROID_BITMAP_RESULT_SUCCESS) {
            LOGE("Failed to get mask bitmap info");
            return nullptr;
        }

        veilframe::BitmapPixelScope mask_scope(env, maskBitmap);
        if (!mask_scope.locked || !mask_scope.pixels) {
            LOGE("Failed to lock mask bitmap pixels");
            return nullptr;
        }

        const float* alpha_data = reinterpret_cast<const float*>(alpha_full.data);
        unsigned char* rgba_out = reinterpret_cast<unsigned char*>(mask_scope.pixels);
        const int mask_stride = static_cast<int>(mask_info.stride);

        #pragma omp parallel for
        for (int y = 0; y < src_h; y++) {
            const float* alpha_row = alpha_data + y * src_w;
            unsigned char* out_row = rgba_out + y * mask_stride;
            for (int x = 0; x < src_w; x++) {
                float val = alpha_row[x];
                if (val < 0.0f) val = 0.0f;
                if (val > 1.0f) val = 1.0f;
                const unsigned char a = static_cast<unsigned char>(val * 255.0f);

                // Android ARGB_8888 is premultiplied by default. A white
                // mask with alpha A has stored RGB=A, not RGB=255.
                out_row[x * 4 + 0] = a;
                out_row[x * 4 + 1] = a;
                out_row[x * 4 + 2] = a;
                out_row[x * 4 + 3] = a;   // Alpha
            }
        }

        mask_scope.unlock();
        return maskBitmap;
    } catch (const std::bad_alloc& e) {
        LOGE("Out of memory in Matting nativeProcess: %s", e.what());
        return nullptr;
    } catch (const std::exception& e) {
        LOGE("Exception in Matting nativeProcess: %s", e.what());
        return nullptr;
    } catch (...) {
        LOGE("Unknown exception in Matting nativeProcess");
        return nullptr;
    }
}

JNIEXPORT jobject JNICALL
Java_com_veilframe_app_cv_segmentation_ncnn_NcnnMattingNative_nativeProcessLegacy(
    JNIEnv* env, jclass clazz,
    jobject srcBitmap,
    jint modelType,
    jboolean useGpu
) {
    try {
        std::lock_guard<std::mutex> lock(g_matting_mutex);

        if (modelType != MODEL_U2NETP && modelType != MODEL_MODNET) {
            LOGE("Invalid matting model type: %d", modelType);
            return nullptr;
        }

        ncnn::Net* net = (modelType == MODEL_U2NETP) ? g_u2netp_net : g_modnet_net;
        if (!net) {
            LOGE("Model %d not initialized in nativeProcessLegacy", modelType);
            return nullptr;
        }
        if (!srcBitmap) return nullptr;

        AndroidBitmapInfo info;
        if (AndroidBitmap_getInfo(env, srcBitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS) {
            LOGE("AndroidBitmap_getInfo failed");
            return nullptr;
        }

        if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) {
            LOGE("Source bitmap format must be RGBA_8888");
            return nullptr;
        }

        const int src_w = info.width;
        const int src_h = info.height;
        if (src_w <= 0 || src_h <= 0 ||
            static_cast<uint64_t>(src_w) * src_h > veilframe::MAX_BITMAP_PIXELS) {
            LOGE("Rejected invalid legacy matting dimensions: %dx%d", src_w, src_h);
            return nullptr;
        }

        veilframe::BitmapPixelScope src_scope(env, srcBitmap);
        if (!src_scope.locked || !src_scope.pixels) {
            LOGE("AndroidBitmap_lockPixels failed");
            return nullptr;
        }

        const int target_w = (modelType == MODEL_U2NETP) ? 320 : 512;
        const int target_h = (modelType == MODEL_U2NETP) ? 320 : 512;

        // UNPATCHED / LEGACY: Anamorphic direct stretch to square without preserving aspect ratio
        ncnn::Mat in = ncnn::Mat::from_pixels_resize(
            reinterpret_cast<const unsigned char*>(src_scope.pixels),
            ncnn::Mat::PIXEL_RGBA2RGB,
            src_w, src_h,
            static_cast<int>(info.stride),
            target_w, target_h
        );

        src_scope.unlock();

        if (modelType == MODEL_U2NETP) {
            const float mean_vals[3] = {0.485f * 255.f, 0.456f * 255.f, 0.406f * 255.f};
            const float norm_vals[3] = {1.0f / (0.229f * 255.f), 1.0f / (0.224f * 255.f), 1.0f / (0.225f * 255.f)};
            in.substract_mean_normalize(mean_vals, norm_vals);
        } else {
            const float mean_vals[3] = {127.5f, 127.5f, 127.5f};
            const float norm_vals[3] = {0.0078431f, 0.0078431f, 0.0078431f};
            in.substract_mean_normalize(mean_vals, norm_vals);
        }

        ncnn::Extractor ex = net->create_extractor();
        ex.set_light_mode(true);

        const char* in_blob = (modelType == MODEL_U2NETP) ? "in0" : "input";
        const char* out_blob = (modelType == MODEL_U2NETP) ? "out0" : "output";

        ex.input(in_blob, in);
        ncnn::Mat out;
        int ret_extract = ex.extract(out_blob, out);
        if (ret_extract != 0 || out.empty() || out.dims < 2 || out.c < 1 || out.w <= 0 || out.h <= 0) {
            LOGE("NCNN extract failed with code %d (empty=%d)", ret_extract, out.empty());
            return nullptr;
        }

        // UNPATCHED / LEGACY: Double-sigmoid + min-max stretch on U2NETP
        if (modelType == MODEL_U2NETP) {
            float* ptr = out.channel(0);
            if (!ptr) {
                LOGE("Failed to get channel 0 pointer for legacy U2NETP");
                return nullptr;
            }
            float min_val = 1e9f;
            float max_val = -1e9f;
            const int out_size = out.w * out.h;
            for (int i = 0; i < out_size; i++) {
                float s = 1.0f / (1.0f + expf(-ptr[i]));
                ptr[i] = s;
                if (s < min_val) min_val = s;
                if (s > max_val) max_val = s;
            }
            float range = max_val - min_val;
            if (range < 1e-6f) range = 1e-6f;
            for (int i = 0; i < out_size; i++) {
                ptr[i] = (ptr[i] - min_val) / range;
            }
        }

        // Direct bilinear stretch back to src_w x src_h (anamorphic)
        ncnn::Mat alpha_full;
        ncnn::resize_bilinear(out, alpha_full, src_w, src_h);
        if (alpha_full.empty() || alpha_full.data == nullptr || alpha_full.w != src_w || alpha_full.h != src_h) {
            LOGE("Matting resize_bilinear output is invalid in legacy");
            return nullptr;
        }

        jclass bitmapClass = env->FindClass("android/graphics/Bitmap");
        if (!bitmapClass) return nullptr;

        jmethodID createBitmap = env->GetStaticMethodID(
            bitmapClass,
            "createBitmap",
            "(IILandroid/graphics/Bitmap$Config;)Landroid/graphics/Bitmap;"
        );
        if (!createBitmap) return nullptr;

        jclass configClass = env->FindClass("android/graphics/Bitmap$Config");
        if (!configClass) return nullptr;

        jfieldID argb8888Field = env->GetStaticFieldID(configClass, "ARGB_8888", "Landroid/graphics/Bitmap$Config;");
        if (!argb8888Field) return nullptr;

        jobject configObj = env->GetStaticObjectField(configClass, argb8888Field);
        if (env->ExceptionCheck() || !configObj) {
            if (env->ExceptionCheck()) env->ExceptionClear();
            LOGE("Failed to resolve legacy Bitmap.Config.ARGB_8888");
            return nullptr;
        }

        jobject maskBitmap = env->CallStaticObjectMethod(bitmapClass, createBitmap, src_w, src_h, configObj);
        if (env->ExceptionCheck() || !maskBitmap) {
            if (env->ExceptionCheck()) env->ExceptionClear();
            LOGE("Failed to allocate legacy mask bitmap");
            return nullptr;
        }

        AndroidBitmapInfo mask_info;
        if (AndroidBitmap_getInfo(env, maskBitmap, &mask_info) != ANDROID_BITMAP_RESULT_SUCCESS) {
            LOGE("AndroidBitmap_getInfo failed on legacy maskBitmap");
            return nullptr;
        }

        veilframe::BitmapPixelScope mask_scope(env, maskBitmap);
        if (!mask_scope.locked || !mask_scope.pixels) {
            LOGE("AndroidBitmap_lockPixels failed on legacy maskBitmap");
            return nullptr;
        }

        const float* alpha_data = reinterpret_cast<const float*>(alpha_full.data);
        unsigned char* rgba_out = reinterpret_cast<unsigned char*>(mask_scope.pixels);
        const int mask_stride = static_cast<int>(mask_info.stride);

        #pragma omp parallel for
        for (int y = 0; y < src_h; y++) {
            const float* alpha_row = alpha_data + y * src_w;
            unsigned char* out_row = rgba_out + y * mask_stride;
            for (int x = 0; x < src_w; x++) {
                float val = alpha_row[x];
                if (val < 0.0f) val = 0.0f;
                if (val > 1.0f) val = 1.0f;
                const unsigned char a = static_cast<unsigned char>(val * 255.0f);
                out_row[x * 4 + 0] = 255;
                out_row[x * 4 + 1] = 255;
                out_row[x * 4 + 2] = 255;
                out_row[x * 4 + 3] = a;
            }
        }

        mask_scope.unlock();
        return maskBitmap;
    } catch (const std::bad_alloc& e) {
        LOGE("Out of memory in Matting nativeProcessLegacy: %s", e.what());
        return nullptr;
    } catch (const std::exception& e) {
        LOGE("Exception in Matting nativeProcessLegacy: %s", e.what());
        return nullptr;
    } catch (...) {
        LOGE("Unknown exception in Matting nativeProcessLegacy");
        return nullptr;
    }
}

JNIEXPORT jstring JNICALL
Java_com_veilframe_app_cv_segmentation_ncnn_NcnnMattingNative_nativeInspectContract(
    JNIEnv* env, jclass clazz,
    jint modelType
) {
    try {
        if (modelType != MODEL_U2NETP && modelType != MODEL_MODNET) return nullptr;
        std::lock_guard<std::mutex> lock(g_matting_mutex);
        ncnn::Net* net = (modelType == MODEL_U2NETP) ? g_u2netp_net : g_modnet_net;
        if (!net) return nullptr;
        const auto& inputs = net->input_names();
        const auto& outputs = net->output_names();
        std::string summary = "in=";
        for (size_t i = 0; i < inputs.size(); ++i) {
            if (i > 0) summary += ",";
            summary += inputs[i] ? inputs[i] : "";
        }
        summary += "|out=";
        for (size_t i = 0; i < outputs.size(); ++i) {
            if (i > 0) summary += ",";
            summary += outputs[i] ? outputs[i] : "";
        }
        const int target = (modelType == MODEL_U2NETP) ? 320 : 512;
        const char* in_blob = (modelType == MODEL_U2NETP) ? "in0" : "input";
        const char* out_blob = (modelType == MODEL_U2NETP) ? "out0" : "output";
        ncnn::Mat probe(target, target, 3);
        probe.fill(0.0f);
        ncnn::Extractor ex = net->create_extractor();
        ex.set_light_mode(true);
        if (ex.input(in_blob, probe) != 0) return env->NewStringUTF(summary.c_str());
        ncnn::Mat out;
        int ret = ex.extract(out_blob, out);
        summary += "|extract=" + std::to_string(ret);
        summary += "|dims=" + std::to_string(out.dims);
        summary += "|c=" + std::to_string(out.c);
        summary += "|w=" + std::to_string(out.w);
        summary += "|h=" + std::to_string(out.h);
        return env->NewStringUTF(summary.c_str());
    } catch (...) {
        return nullptr;
    }
}

JNIEXPORT void JNICALL
Java_com_veilframe_app_cv_segmentation_ncnn_NcnnMattingNative_nativeRelease(
    JNIEnv* env, jclass clazz
) {
    try {
        std::lock_guard<std::mutex> lock(g_matting_mutex);
        if (g_u2netp_net != nullptr) {
            delete g_u2netp_net;
            g_u2netp_net = nullptr;
        }
        g_u2netp_gpu_lease.reset();

        if (g_modnet_net != nullptr) {
            delete g_modnet_net;
            g_modnet_net = nullptr;
        }
        g_modnet_gpu_lease.reset();
        LOGI("Matting nets released");
    } catch (...) {
        LOGE("Exception in Matting nativeRelease");
    }
}

} // extern "C"
