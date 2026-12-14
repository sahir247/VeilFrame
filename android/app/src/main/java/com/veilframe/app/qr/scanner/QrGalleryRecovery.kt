package com.veilframe.app.qr.scanner

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.net.Uri
import com.veilframe.app.media.MediaDecoder
import com.veilframe.app.media.StagedImage
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal object QrGalleryRecovery {
    data class Tile(val left: Int, val top: Int, val right: Int, val bottom: Int)
    data class Plan(val sample: Int, val tiles: List<Tile>)
    private const val TILE_EDGE = 1280
    private const val MAX_TILES = 36

    fun plan(width: Int, height: Int): Plan {
        require(width > 0 && height > 0)
        var sample = 1
        while (true) {
            val edge = TILE_EDGE.toLong() * sample
            val step = edge * 3 / 4
            fun count(size: Int): Long = 1 + ((size.toLong() - edge).coerceAtLeast(0) + step - 1) / step
            if (count(width) * count(height) <= MAX_TILES) {
                fun starts(size: Int): List<Int> = (0 until count(size).toInt()).map {
                    minOf(it * step, (size.toLong() - edge).coerceAtLeast(0)).toInt()
                }.distinct()
                val tiles = starts(height).flatMap { y -> starts(width).map { x ->
                    Tile(x, y, minOf(width.toLong(), x + edge).toInt(), minOf(height.toLong(), y + edge).toInt())
                } }
                return Plan(sample, tiles)
            }
            sample *= 2
        }
    }

    suspend fun decode(context: Context, uri: Uri): String? {
        val cc = currentCoroutineContext()
        val staged = StagedImage.copy(context, uri) ?: return null
        try {
            val overview = MediaDecoder.decodeSampledFile(staged, 1_638_400L)
            if (overview != null) {
                val result = try { QrScanner.decode(overview) } finally { overview.recycle() }
                if (result != null) return result
            }
            cc.ensureActive()
            val decoder = try { BitmapRegionDecoder.newInstance(staged.absolutePath) }
                catch (_: java.io.IOException) { return null }
            try {
                val plan = plan(decoder.width, decoder.height)
                for (tile in plan.tiles) {
                    cc.ensureActive()
                    val region = decoder.decodeRegion(Rect(tile.left, tile.top, tile.right, tile.bottom),
                        BitmapFactory.Options().apply { inSampleSize = plan.sample; inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888 })
                        ?: continue
                    try {
                        if (region.width > TILE_EDGE || region.height > TILE_EDGE) continue
                        QrScanner.decodeRegionPixels(region)?.let { return it }
                    } finally { region.recycle() }
                }
            } finally { decoder.recycle() }
            return null
        } finally { staged.delete() }
    }
}
