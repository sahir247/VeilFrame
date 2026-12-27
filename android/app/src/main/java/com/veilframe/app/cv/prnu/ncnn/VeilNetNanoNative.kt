package com.veilframe.app.cv.prnu.ncnn

import android.content.Context
import android.content.res.AssetManager
import android.graphics.Bitmap
import android.util.Log
import androidx.core.graphics.createBitmap

data class PurifyResult(
    val bitmap: Bitmap,
    val isSuccess: Boolean,
    val errorMessage: String? = null
)

/**
 * JNI bridge for VeilNet-Nano neural sensor attribution pre-scrambler.
 * Executes on-device NCNN inference with seam-free halo-padded sliding tiling
 * to scrub camera-specific demosaicing manifolds and high-frequency PRNU.
 */
object VeilNetNanoNative {
    private const val TAG = "VeilFrame.VeilNetNano"
    /** 1024 px core cut 12 MP Vulkan time from ~21.6s cold / 9.8s warm (480) to 9.1s (CPU 12.2s) on CPH2767. */
    const val DEFAULT_CORE_SIZE = 1024
    /**
     * VeilNetV2/V3.1 receptive-field radius is 25 px; halo=32 eliminates >1/255 ARM64 CPU
     * tile-edge divergence on CPH2767 and achieved 0/260051 delta on Vulkan.
     */
    const val DEFAULT_HALO = 32
    /** Vulkan FP16 was 1.75x faster (512) and 1.34-1.74x faster (12 MP) with 0.0423/255 mean delta on real1024. */
    const val DEFAULT_USE_GPU = true

    @Volatile
    private var isInitialized = false
    @Volatile
    private var initializedWithGpu = false

    init {
        try {
            System.loadLibrary("veilframe_ncnn")
            Log.i(TAG, "libveilframe_ncnn.so loaded successfully")
        } catch (e: UnsatisfiedLinkError) {
            Log.e(TAG, "Failed to load libveilframe_ncnn.so: ${e.message}")
        }
    }

    external fun nativeInit(
        assetManager: AssetManager?,
        paramPath: String,
        binPath: String,
        useGpu: Boolean
    ): Boolean

    external fun nativeIsLoaded(): Boolean

    external fun nativePurifyBitmap(
        srcBitmap: Bitmap,
        dstBitmap: Bitmap,
        coreSize: Int = DEFAULT_CORE_SIZE,
        halo: Int = DEFAULT_HALO
    ): Boolean

    external fun nativeRelease()

    @Synchronized
    fun ensureInitialized(
        context: Context,
        useGpu: Boolean = DEFAULT_USE_GPU,
        paramPath: String = "models/veilnet/veilnet_nano.ncnn.param",
        binPath: String = "models/veilnet/veilnet_nano.ncnn.bin"
    ): Boolean {
        if (isInitialized && nativeIsLoaded() && initializedWithGpu == useGpu) return true
        val ok = try {
            nativeInit(context.assets, paramPath, binPath, useGpu)
        } catch (e: Throwable) {
            Log.e(TAG, "nativeInit failed: ${e.message}", e)
            false
        }
        isInitialized = ok
        initializedWithGpu = ok && useGpu
        return ok
    }

    fun purifyResult(
        context: Context,
        src: Bitmap,
        useGpu: Boolean = DEFAULT_USE_GPU,
        coreSize: Int = DEFAULT_CORE_SIZE,
        halo: Int = DEFAULT_HALO
    ): PurifyResult {
        if (!ensureInitialized(context, useGpu)) {
            val msg = "VeilNet-Nano initialization failed"
            Log.w(TAG, "$msg; returning copy of source")
            return PurifyResult(
                bitmap = src.copy(src.config ?: Bitmap.Config.ARGB_8888, true),
                isSuccess = false,
                errorMessage = msg
            )
        }

        val dst = createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val success = try {
            nativePurifyBitmap(src, dst, coreSize, halo)
        } catch (e: Throwable) {
            Log.e(TAG, "nativePurifyBitmap failed: ${e.message}", e)
            false
        }

        if (success) return PurifyResult(bitmap = dst, isSuccess = true)

        // One-shot automatic CPU fallback if Vulkan runtime execution fails on a specific driver/tile size.
        if (useGpu) {
            Log.w(TAG, "Vulkan purify failed; retrying once on CPU")
            release()
            if (ensureInitialized(context, useGpu = false)) {
                val cpuCore = minOf(coreSize, 480)
                val cpuOk = try {
                    nativePurifyBitmap(src, dst, cpuCore, halo)
                } catch (e: Throwable) {
                    Log.e(TAG, "CPU fallback nativePurifyBitmap failed: ${e.message}", e)
                    false
                }
                if (cpuOk) return PurifyResult(bitmap = dst, isSuccess = true)
            }
        }

        dst.recycle()
        return PurifyResult(
            bitmap = src.copy(src.config ?: Bitmap.Config.ARGB_8888, true),
            isSuccess = false,
            errorMessage = "nativePurifyBitmap execution returned false"
        )
    }

    fun purify(
        context: Context,
        src: Bitmap,
        useGpu: Boolean = DEFAULT_USE_GPU,
        coreSize: Int = DEFAULT_CORE_SIZE,
        halo: Int = DEFAULT_HALO
    ): Bitmap = purifyResult(context, src, useGpu, coreSize, halo).bitmap

    @Synchronized
    fun release() {
        try {
            nativeRelease()
        } catch (e: Throwable) {
            Log.e(TAG, "nativeRelease failed: ${e.message}", e)
        }
        isInitialized = false
        initializedWithGpu = false
    }
}
