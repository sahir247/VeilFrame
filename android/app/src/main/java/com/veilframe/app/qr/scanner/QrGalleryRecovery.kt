package com.veilframe.app.qr.scanner

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.net.Uri
import android.system.Os
import android.system.OsConstants
import java.io.FileDescriptor
import java.io.IOException
import kotlinx.coroutines.CancellationException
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

    private const val OVERVIEW_PIXELS = 1_638_400L
    private const val MAX_DIRECT_BYTES = 512L * 1024 * 1024

    // The original encoded image remains unchanged. Decoding a bounded overview
    // or region is preferable to a lossy encode/decode round trip.
    suspend fun decode(context: Context, uri: Uri): String? {
        val staged = try { StagedImage.copy(context, uri) }
        catch (_: StagedImage.LimitExceeded) { return decodeSeekable(context, uri) }
        if (staged == null) return null
        try {
            val overview = MediaDecoder.decodeSampledFile(staged, OVERVIEW_PIXELS)
            decodeOverview(overview)?.let { return it }
            currentCoroutineContext().ensureActive()
            val decoder = try { BitmapRegionDecoder.newInstance(staged.absolutePath) }
            catch (_: IOException) { return null }
            return decodeTiles(decoder)
        } finally { staged.delete() }
    }

    // Read-only fallback for sources that cannot fit the private scratch copy.
    // Only regular seekable descriptors are admitted; no unbounded stream copy.
    internal suspend fun decodeSeekable(context: Context, uri: Uri): String? {
        val cc = currentCoroutineContext()
        return try {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { descriptor ->
                val fd = descriptor.fileDescriptor
                val before = Os.fstat(fd)
                if (!OsConstants.S_ISREG(before.st_mode) || before.st_size !in 1L..MAX_DIRECT_BYTES)
                    return null
                if (Os.lseek(fd, 0L, OsConstants.SEEK_SET) != 0L) return null
                cc.ensureActive()
                val overview = decodeDescriptorOverview(fd)
                val payload = decodeOverview(overview) ?: run {
                    cc.ensureActive()
                    Os.lseek(fd, 0L, OsConstants.SEEK_SET)
                    val decoder = BitmapRegionDecoder.newInstance(descriptor)
                    decodeTiles(decoder)
                }
                cc.ensureActive()
                val after = Os.fstat(fd)
                // Best-effort change detection, not an immutable snapshot.
                payload.takeIf { before.st_size == after.st_size && before.st_mtime == after.st_mtime &&
                    before.st_ctime == after.st_ctime }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    private fun decodeDescriptorOverview(fd: FileDescriptor): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFileDescriptor(fd, null, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        Os.lseek(fd, 0L, OsConstants.SEEK_SET)
        val opts = BitmapFactory.Options().apply {
            inSampleSize = MediaDecoder.sampleSizeFor(bounds.outWidth, bounds.outHeight, OVERVIEW_PIXELS)
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inScaled = false
        }
        return BitmapFactory.decodeFileDescriptor(fd, null, opts)
    }

    private suspend fun decodeOverview(bitmap: Bitmap?): String? {
        if (bitmap == null) return null
        try {
            currentCoroutineContext().ensureActive()
            if (bitmap.width.toLong() * bitmap.height > OVERVIEW_PIXELS ||
                bitmap.allocationByteCount.toLong() > OVERVIEW_PIXELS * 4) return null
            return QrScanner.decode(bitmap)
        } finally { bitmap.recycle() }
    }

    private suspend fun decodeTiles(decoder: BitmapRegionDecoder): String? {
        val cc = currentCoroutineContext()
        try {
            val plan = plan(decoder.width, decoder.height)
            for (tile in plan.tiles) {
                cc.ensureActive()
                val region = try {
                    decoder.decodeRegion(Rect(tile.left, tile.top, tile.right, tile.bottom),
                        BitmapFactory.Options().apply {
                            inSampleSize = plan.sample
                            inPreferredConfig = Bitmap.Config.ARGB_8888
                        })
                } catch (_: IllegalArgumentException) { continue }
                    ?: continue
                try {
                    cc.ensureActive()
                    if (region.width > TILE_EDGE || region.height > TILE_EDGE ||
                        region.allocationByteCount.toLong() > OVERVIEW_PIXELS * 4) continue
                    QrScanner.decode(region)?.takeIf { it.isNotBlank() }?.let { return it }
                } finally { region.recycle() }
            }
            return null
        } finally { decoder.recycle() }
    }
}
