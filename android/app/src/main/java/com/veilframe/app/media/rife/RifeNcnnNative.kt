package com.veilframe.app.media.rife

import android.graphics.Bitmap
import java.nio.ByteBuffer

/**
 * NCNN native JNI interface for RIFE v4 Real-Time Intermediate Flow Estimation.
 * Provides AI neural frame interpolation and FPS boost with Vulkan GPU acceleration.
 */
object RifeNcnnNative {
    val isNativeLoaded: Boolean = try {
        System.loadLibrary("veilframe_ncnn")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    }

    @JvmStatic
    @JvmOverloads
    external fun nativeInit(
        modelDir: String,
        useGpu: Boolean,
        padding: Int = 0
    ): Boolean

    @JvmStatic
    external fun nativeInterpolate(
        bitmap0: Bitmap,
        bitmap1: Bitmap,
        timestep: Float
    ): Bitmap?

    /**
     * Zero-copy direct-ByteBuffer RIFE interpolation over packed RGB24 frames (`width * height * 3`).
     * Eliminates per-row Bitmap lock/getPixels/setPixels JNI crossings and Bitmap allocations.
     */
    @JvmStatic
    external fun nativeInterpolateRgbBuffer(
        buf0: ByteBuffer,
        buf1: ByteBuffer,
        outBuf: ByteBuffer,
        width: Int,
        height: Int,
        timestep: Float
    ): Boolean

    /**
     * Converts packed RGB24 (`isBgr=false`) or BGR24 (`isBgr=true`) direct buffer into
     * Image/MediaCodec YUV_420_888 planes directly in C++, padding odd edges to [padW]x[padH] black.
     */
    @JvmStatic
    external fun nativePackToYuv420Planes(
        srcBuf: ByteBuffer,
        isBgr: Boolean,
        srcW: Int,
        srcH: Int,
        padW: Int,
        padH: Int,
        yPlane: ByteBuffer,
        yRowStride: Int,
        yPixelStride: Int,
        uPlane: ByteBuffer,
        uRowStride: Int,
        uPixelStride: Int,
        vPlane: ByteBuffer,
        vRowStride: Int,
        vPixelStride: Int
    ): Boolean

    /** Swaps packed RGB24 <-> BGR24 in native memory into [dstBytes] for optical-flow fallback. */
    @JvmStatic
    external fun nativeRgbBufferToBgrArray(
        rgbBuf: ByteBuffer,
        dstBgr: ByteArray,
        width: Int,
        height: Int
    ): Boolean

    /**
     * Applies deterministic zero-mean temporal PRNU dithering to a packed YUV420p direct buffer
     * (`width * height * 3 / 2`) and copies into MediaCodec YUV_420_888 input planes in C++.
     */
    @JvmStatic
    external fun nativeApplyTemporalNoiseAndPackYuv420(
        yuv420pBuf: ByteBuffer,
        width: Int,
        height: Int,
        frameIndex: Int,
        lumaNoiseAmp: Int,
        chromaNoiseAmp: Int,
        yPlane: ByteBuffer,
        yRowStride: Int,
        yPixelStride: Int,
        uPlane: ByteBuffer,
        uRowStride: Int,
        uPixelStride: Int,
        vPlane: ByteBuffer,
        vRowStride: Int,
        vPixelStride: Int
    ): Boolean

    @JvmStatic
    external fun nativeRelease()

    @JvmStatic
    external fun nativeGetGpuName(): String

    /**
     * Resolves the hardware GPU device name (e.g. "Adreno (TM) 829", "Mali-G715 Immortalis",
     * "Samsung Xclipse 940", etc.) via Vulkan physical device properties.
     */
    fun getGpuDeviceName(): String {
        if (isEmulator()) {
            return "Host Emulator Vulkan"
        }
        if (!isNativeLoaded) {
            return "Vulkan GPU"
        }
        return try {
            val name = nativeGetGpuName().trim()
            if (name.isNotEmpty()) name else "Vulkan GPU"
        } catch (t: Throwable) {
            "Vulkan GPU"
        }
    }

    /**
     * Detects if running on Android Studio Emulator / QEMU / Virtual device.
     * Used to safely route RIFE to CPU OpenMP on emulators where host GPU Vulkan is unstable.
     */
    fun isEmulator(): Boolean {
        val fingerprint = android.os.Build.FINGERPRINT.lowercase()
        val model = android.os.Build.MODEL.lowercase()
        val hardware = android.os.Build.HARDWARE.lowercase()
        val product = android.os.Build.PRODUCT.lowercase()
        val manufacturer = android.os.Build.MANUFACTURER.lowercase()
        return fingerprint.startsWith("generic") ||
            fingerprint.startsWith("unknown") ||
            model.contains("google_sdk") ||
            model.contains("emulator") ||
            model.contains("android sdk built for") ||
            hardware.contains("goldfish") ||
            hardware.contains("ranchu") ||
            product.contains("sdk_gphone") ||
            product.contains("google_sdk") ||
            manufacturer.contains("genymotion")
    }
}
