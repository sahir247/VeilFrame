package com.veilframe.app.document

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.recyclerview.widget.DiffUtil

/** Immutable per-bind identity; never retains a full-resolution original bitmap. */
internal data class ScannerThumbnailRow(
    val sessionId: String,
    val pageId: String?,
    val index: Int,
    val selected: Boolean = false,
    val renderedVersion: Long = -1,
    val persistedVersion: Long = -1,
    val cached: Bitmap? = null,
    val path: String? = null
)

internal object ScannerThumbnailRowDiff : DiffUtil.ItemCallback<ScannerThumbnailRow>() {
    override fun areItemsTheSame(oldItem: ScannerThumbnailRow, newItem: ScannerThumbnailRow): Boolean =
        oldItem.sessionId == newItem.sessionId && oldItem.pageId == newItem.pageId

    override fun areContentsTheSame(oldItem: ScannerThumbnailRow, newItem: ScannerThumbnailRow): Boolean =
        oldItem == newItem
}

internal object ScannerThumbnailDecoder {
    // Decode only a small raster, never a full-sized original or an OpenCV render.
    internal fun sampleSize(width: Int, height: Int, maxEdge: Int = 256): Int {
        require(maxEdge > 0)
        if (width <= 0 || height <= 0) return 1
        val edge = maxOf(width, height).toLong()
        var sample = 1
        while (edge / sample > maxEdge && sample <= Int.MAX_VALUE / 2) sample *= 2
        return sample
    }

    fun decode(path: String): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            BitmapFactory.decodeFile(path, BitmapFactory.Options().apply {
                inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight)
            })
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }
}
