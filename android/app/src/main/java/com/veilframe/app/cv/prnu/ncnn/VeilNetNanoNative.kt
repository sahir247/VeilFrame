package com.veilframe.app.cv.prnu.ncnn

import android.content.Context
import android.content.res.AssetManager
import android.graphics.Bitmap
import android.util.Log
import androidx.core.graphics.createBitmap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

data class PurifyResult(
    val bitmap: Bitmap,
    val isSuccess: Boolean,
    val errorMessage: String? = null
)

/**
 * The retry covers both model initialization and execution.
 * Never retry on CPU when the active backend was already CPU (for example after silent native fallback).
 */
internal inline fun runVeilNetPass(
    useGpu: Boolean,
    coreSize: Int,
    initialize: (Boolean) -> Boolean,
    isGpuActive: () -> Boolean = { useGpu },
    releaseGpu: () -> Unit,
    run: (Int) -> Boolean,
): Boolean {
    if (!initialize(useGpu)) {
        if (!useGpu) return false
        releaseGpu()
        return initialize(false) && run(minOf(coreSize, 480))
    }
    val activeGpu = isGpuActive()
    if (run(coreSize)) return true
    if (!activeGpu) return false
    releaseGpu()
    return initialize(false) && run(minOf(coreSize, 480))
}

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

    private val lock = ReentrantLock()
    @Volatile
    private var isInitialized = false
    @Volatile
    private var requestedGpu = false
    @Volatile
    private var initializedWithGpu = false
    @Volatile
    private var initializedParamPath: String? = null
    @Volatile
    private var initializedBinPath: String? = null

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

    /** The configured backend after initialization or retry, including native CPU fallback. */
    external fun nativeIsVulkanEnabled(): Boolean

    external fun nativePurifyBitmap(
        srcBitmap: Bitmap,
        dstBitmap: Bitmap,
        coreSize: Int = DEFAULT_CORE_SIZE,
        halo: Int = DEFAULT_HALO
    ): Boolean

    external fun nativeRelease()

    fun ensureInitialized(
        context: Context,
        useGpu: Boolean = DEFAULT_USE_GPU,
        paramPath: String = "models/veilnet/veilnet_nano.ncnn.param",
        binPath: String = "models/veilnet/veilnet_nano.ncnn.bin"
    ): Boolean = lock.withLock {
        if (isInitialized &&
            initializedParamPath == paramPath &&
            initializedBinPath == binPath &&
            nativeIsLoaded() &&
            (requestedGpu == useGpu || initializedWithGpu == useGpu)
        ) {
            return true
        }
        val ok = try {
            nativeInit(context.assets, paramPath, binPath, useGpu)
        } catch (e: Throwable) {
            Log.e(TAG, "nativeInit failed: ${e.message}", e)
            false
        }
        isInitialized = ok
        requestedGpu = ok && useGpu
        initializedParamPath = if (ok) paramPath else null
        initializedBinPath = if (ok) binPath else null
        initializedWithGpu = ok && try {
            nativeIsVulkanEnabled()
        } catch (_: Throwable) {
            false
        }
        return ok
    }

    // Initialization, inference and release share one native model. Do not let
    // concurrent callers replace the backend between those operations.
    fun purifyResult(
        context: Context,
        src: Bitmap,
        useGpu: Boolean = DEFAULT_USE_GPU,
        coreSize: Int = DEFAULT_CORE_SIZE,
        halo: Int = DEFAULT_HALO
    ): PurifyResult = lock.withLock {
        var dst: Bitmap? = null
        var lastBackend = if (useGpu) "Vulkan" else "CPU"
        val success = runVeilNetPass(
            useGpu = useGpu,
            coreSize = coreSize,
            initialize = { gpu ->
                lastBackend = if (gpu) "Vulkan" else "CPU"
                ensureInitialized(context, gpu)
            },
            isGpuActive = {
                initializedWithGpu.also { active ->
                    lastBackend = if (active) "Vulkan" else "CPU"
                }
            },
            releaseGpu = {
                Log.w(TAG, "Vulkan pass unavailable; retrying once on CPU")
                releaseLocked()
            },
        ) { tile ->
            val output = dst ?: createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888).also { dst = it }
            try {
                nativePurifyBitmap(src, output, tile, halo)
            } catch (e: Throwable) {
                Log.e(TAG, "nativePurifyBitmap failed on $lastBackend: ${e.message}", e)
                false
            }
        }
        if (success) return PurifyResult(bitmap = checkNotNull(dst), isSuccess = true)
        dst?.recycle()
        return PurifyResult(
            bitmap = src,
            isSuccess = false,
            errorMessage = if (dst == null) {
                "VeilNet-Nano initialization failed ($lastBackend)"
            } else {
                "VeilNet-Nano inference failed on $lastBackend"
            },
        )
    }

    fun purify(
        context: Context,
        src: Bitmap,
        useGpu: Boolean = DEFAULT_USE_GPU,
        coreSize: Int = DEFAULT_CORE_SIZE,
        halo: Int = DEFAULT_HALO
    ): Bitmap = purifyResult(context, src, useGpu, coreSize, halo).bitmap

    fun release() = lock.withLock {
        releaseLocked()
    }

    /** Releases native model memory only when no inference pass currently holds the lock. */
    fun releaseIfIdle(): Boolean {
        if (!isInitialized) return false
        if (!lock.tryLock()) return false
        return try {
            if (isInitialized) {
                releaseLocked()
                true
            } else {
                false
            }
        } finally {
            lock.unlock()
        }
    }

    private fun releaseLocked() {
        try {
            nativeRelease()
        } catch (e: Throwable) {
            Log.e(TAG, "nativeRelease failed: ${e.message}", e)
        }
        isInitialized = false
        requestedGpu = false
        initializedWithGpu = false
        initializedParamPath = null
        initializedBinPath = null
    }
}
