package com.veilframe.app.media.preview

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import com.veilframe.app.media.ImageEditState
import com.veilframe.app.media.transform.ExifOrientationTransform
import com.veilframe.app.media.transform.ImageTransformEngine
import java.io.File

/**
 * High-performance, memory-safe image preview engine.
 * Never decodes massive 48-200 MP photos into full RAM for interactive UI previews.
 * Uses inJustDecodeBounds + inSampleSize to guarantee bounded heap consumption,
 * and bakes EXIF orientation once on decode so preview, PII, and stripped exports align.
 */
object ImagePreviewEngine {

    private const val TAG = "VeilFrame.ImagePreviewEngine"
    private const val MAX_PREVIEW_DIMENSION = 1280

    data class ImageDimensions(val width: Int, val height: Int)

    data class ImageProbeInfo(
        val rawWidth: Int,
        val rawHeight: Int,
        val displayWidth: Int,
        val displayHeight: Int,
        val exifOrientation: Int
    )

    fun probeInfo(file: File): ImageProbeInfo? {
        return try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, opts)
            if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
            val orientation = ExifOrientationTransform.readOrientation(file)
            val (displayW, displayH) = ExifOrientationTransform.displayDimensions(
                opts.outWidth, opts.outHeight, orientation
            )
            ImageProbeInfo(
                rawWidth = opts.outWidth,
                rawHeight = opts.outHeight,
                displayWidth = displayW,
                displayHeight = displayH,
                exifOrientation = orientation
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed to probe dimensions: ${e.message}")
            null
        }
    }

    /** Returns upright display dimensions after accounting for EXIF orientation. */
    fun probeDimensions(file: File): ImageDimensions? {
        val info = probeInfo(file) ?: return null
        return ImageDimensions(info.displayWidth, info.displayHeight)
    }

    fun decodePreviewBitmap(file: File, maxDim: Int = MAX_PREVIEW_DIMENSION): Bitmap? {
        return try {
            val info = probeInfo(file) ?: return null
            val origW = info.rawWidth
            val origH = info.rawHeight

            var inSample = 1
            while ((origW / inSample) > maxDim || (origH / inSample) > maxDim) {
                inSample *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = inSample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val rawBmp = BitmapFactory.decodeFile(file.absolutePath, decodeOpts) ?: return null
            ExifOrientationTransform.applyToBitmap(rawBmp, info.exifOrientation, recycleSource = true)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to decode preview bitmap: ${e.message}", e)
            null
        }
    }

    /**
     * Decodes a full-resolution bitmap ONLY at 1:1 (inSampleSize=1) when the uncompressed buffer
     * plus working headroom safely fits in the Java heap. Returns null when strip/tile export
     * is required rather than silently downsampling.
     */
    fun decodeFullResolutionExact(file: File): Bitmap? {
        val info = probeInfo(file) ?: return null
        val pixelBytes = info.rawWidth.toLong() * info.rawHeight.toLong() * 4L
        val maxBudgetBytes = safeHeapBudgetBytes()
        if (pixelBytes > maxBudgetBytes) {
            Log.i(
                TAG,
                "Exact 1:1 bitmap (${info.displayWidth}x${info.displayHeight}, ${pixelBytes / (1024 * 1024)} MiB) " +
                    "exceeds heap budget (${maxBudgetBytes / (1024 * 1024)} MiB); caller should use strip export."
            )
            return null
        }
        return try {
            val opts = BitmapFactory.Options().apply {
                inSampleSize = 1
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val rawBmp = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return null
            ExifOrientationTransform.applyToBitmap(rawBmp, info.exifOrientation, recycleSource = true)
        } catch (oom: OutOfMemoryError) {
            Log.w(TAG, "OutOfMemoryError decoding exact 1:1 bitmap; deferring to strip path", oom)
            System.gc()
            null
        } catch (e: Exception) {
            Log.e(TAG, "Error decoding exact 1:1 bitmap: ${e.message}", e)
            null
        }
    }

    fun decodeFullResolution(file: File): Bitmap? {
        val info = probeInfo(file)
        val origW = info?.rawWidth ?: 0
        val origH = info?.rawHeight ?: 0
        val orientation = info?.exifOrientation ?: ExifInterface.ORIENTATION_NORMAL

        var initialSample = 1
        val maxBudgetBytes = safeHeapBudgetBytes()
        if (origW > 0 && origH > 0) {
            while (initialSample <= 16) {
                val estW = origW / initialSample
                val estH = origH / initialSample
                val estBytes = estW.toLong() * estH.toLong() * 4L
                if (estBytes <= maxBudgetBytes) {
                    break
                }
                initialSample *= 2
            }
        }

        var currentSample = initialSample.coerceAtLeast(1)
        while (currentSample <= 16) {
            try {
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = currentSample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val rawBmp = BitmapFactory.decodeFile(file.absolutePath, opts)
                if (rawBmp != null) {
                    val oriented = ExifOrientationTransform.applyToBitmap(rawBmp, orientation, recycleSource = true)
                    if (currentSample > 1) {
                        Log.w(
                            TAG,
                            "Decoded bitmap with inSampleSize=$currentSample (${oriented.width}x${oriented.height}) to protect memory budget."
                        )
                    }
                    return oriented
                }
            } catch (oom: OutOfMemoryError) {
                Log.w(TAG, "OutOfMemoryError decoding at inSampleSize=$currentSample; triggering GC and retrying with downsampling", oom)
                System.gc()
            } catch (e: Exception) {
                Log.e(TAG, "Error decoding bitmap at inSampleSize=$currentSample: ${e.message}", e)
                break
            }
            currentSample *= 2
        }
        return null
    }

    internal fun safeHeapBudgetBytes(): Long {
        val runtime = Runtime.getRuntime()
        val maxMem = runtime.maxMemory()
        // Reserve room for at least one transform buffer + encoder scratch alongside the decoded frame.
        return (maxMem * 0.45).toLong().coerceAtLeast(48L * 1024 * 1024)
    }

    internal fun requiresStripExport(width: Int, height: Int): Boolean {
        if (width <= 0 || height <= 0) return false
        return width.toLong() * height.toLong() * 4L > safeHeapBudgetBytes()
    }

    fun renderPreview(
        previewSource: Bitmap?,
        state: ImageEditState,
        origFullW: Int,
        origFullH: Int
    ): Bitmap? {
        val src = previewSource ?: return null
        return ImageTransformEngine.transform(
            src = src,
            state = state,
            origFullW = origFullW,
            origFullH = origFullH,
            useFullRes = false
        )
    }
}
