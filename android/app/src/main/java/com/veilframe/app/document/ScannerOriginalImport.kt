package com.veilframe.app.document

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import com.veilframe.app.media.StagedImage
import kotlin.math.sqrt
import android.net.Uri
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException

internal class ScannerImportLimitException : IOException("Image exceeds safe memory or storage budget")

internal object ScannerImportBudget {
    private const val MAX_PIXELS = 32_000_000L
    private const val MIN_REDUCED_PIXELS = 1_000_000L

    fun initial(maxHeap: Long): Long = (maxHeap / 4).coerceIn(0L, 128L * 1024 * 1024)

    fun accepts(width: Int, height: Int, remaining: Long): Boolean {
        if (width <= 0 || height <= 0 || remaining <= 0) return false
        val pixels = width.toLong() * height
        return pixels <= MAX_PIXELS && pixels <= remaining / 4
    }

    /** Reserve a modest usable working image for subsequent selected pages. */
    fun pageAllowance(remaining: Long, pagesLeft: Int): Long {
        if (remaining <= 0 || pagesLeft <= 0) return 0L
        val reserve = (pagesLeft - 1).toLong() * MIN_REDUCED_PIXELS * 4
        return maxOf(remaining / pagesLeft, remaining - reserve).coerceAtMost(remaining)
    }

    fun target(width: Int, height: Int, remaining: Long): Pair<Int, Int>? {
        if (width <= 0 || height <= 0 || remaining < 4) return null
        if (accepts(width, height, remaining)) return width to height
        val cap = minOf(MAX_PIXELS, remaining / 4)
        if (cap < MIN_REDUCED_PIXELS) return null
        val factor = sqrt(cap.toDouble() / (width.toLong() * height))
        var w = (width * factor).toInt().coerceAtLeast(1)
        var h = (height * factor).toInt().coerceAtLeast(1)
        // A very narrow source can round its short axis up to one pixel.
        // Keep the long axis inside the pixel budget rather than rejecting it.
        if (w.toLong() * h > cap) {
            if (w >= h) w = minOf(w.toLong(), cap / h).toInt()
            else h = minOf(h.toLong(), cap / w).toInt()
        }
        return (w to h).takeIf { accepts(w, h, remaining) }
    }
}

/** Exact-resolution first; only use a bounded smaller working original when necessary. */
internal object ScannerOriginalImport {
    data class Result(val bitmap: Bitmap, val sourceWidth: Int, val sourceHeight: Int) {
        val reduced: Boolean get() = bitmap.width.toLong() * bitmap.height < sourceWidth.toLong() * sourceHeight
    }

    suspend fun decode(context: Context, uri: Uri, remaining: Long): Result? {
        if (remaining < 4) throw ScannerImportLimitException()
        val cc = currentCoroutineContext()
        val stage = try { StagedImage.copy(context, uri) }
        catch (_: StagedImage.LimitExceeded) { throw ScannerImportLimitException() }
        if (stage == null) return null
        var decoded: Bitmap? = null
        var handedOff = false
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(stage.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val target = ScannerImportBudget.target(bounds.outWidth, bounds.outHeight, remaining)
                ?: throw ScannerImportLimitException()
            cc.ensureActive()
            val full = target.first == bounds.outWidth && target.second == bounds.outHeight
            val result = if (full) {
                BitmapFactory.decodeFile(stage.absolutePath, BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                    inScaled = false
                })
            } else {
                // ImageDecoder computes a target before allocating the output; its
                // header dimensions may be EXIF-oriented. Preserve their aspect ratio.
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(stage)) { decoder, info, _ ->
                    val size = info.size
                    val safe = ScannerImportBudget.target(size.width, size.height, remaining)
                        ?: throw ScannerImportLimitException()
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.setTargetColorSpace(android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB))
                    decoder.setTargetSize(safe.first, safe.second)
                    decoder.setOnPartialImageListener { false }
                }
            } ?: return null
            decoded = result
            cc.ensureActive()
            if (!ScannerImportBudget.accepts(result.width, result.height, remaining) ||
                result.allocationByteCount.toLong() > remaining ||
                (full && (result.width != bounds.outWidth || result.height != bounds.outHeight))) throw ScannerImportLimitException()
            handedOff = true
            return Result(result, bounds.outWidth, bounds.outHeight)
        } finally {
            if (!handedOff) decoded?.takeUnless { it.isRecycled }?.recycle()
            stage.delete()
        }
    }
}
