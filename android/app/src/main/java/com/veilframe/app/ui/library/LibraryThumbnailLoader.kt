package com.veilframe.app.ui.library

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.pdf.PdfRenderer
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.LruCache
import android.util.Size
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max

/**
 * Lightweight bounded LRU thumbnail loader for Compose Library rows and export inspection sheet.
 * Uses API 33+ platform decoders (`ContentResolver.loadThumbnail`, `ImageDecoder`, `PdfRenderer`,
 * `MediaMetadataRetriever`) off the main thread with strict pixel caps.
 */
object LibraryThumbnailLoader {

    private const val MAX_CACHE_BYTES = 8 * 1024 * 1024 // 8 MiB
    private val cache = object : LruCache<String, Bitmap>(MAX_CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount.coerceAtLeast(1)
    }

    suspend fun loadForPath(path: String?, maxEdgePx: Int = 192): Bitmap? {
        if (path.isNullOrBlank()) return null
        val key = "path:$path@$maxEdgePx"
        cache.get(key)?.takeUnless { it.isRecycled }?.let { return it }
        return withContext(Dispatchers.IO) {
            try {
                val file = File(path)
                if (!file.isFile || file.length() <= 0L) return@withContext null
                decodeFileImage(file, maxEdgePx)?.also { cache.put(key, it) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            }
        }
    }

    suspend fun loadForExport(
        context: Context,
        identity: String,
        file: File?,
        contentUri: Uri?,
        mimeType: String,
        maxEdgePx: Int = 192,
    ): Bitmap? {
        val key = "exp:$identity@$maxEdgePx"
        cache.get(key)?.takeUnless { it.isRecycled }?.let { return it }
        return withContext(Dispatchers.IO) {
            try {
                val bmp = when {
                    mimeType.startsWith("image/") -> {
                        if (contentUri != null) {
                            decodeContentImageOrThumbnail(context, contentUri, maxEdgePx)
                        } else if (file != null && file.isFile) {
                            decodeFileImage(file, maxEdgePx)
                        } else null
                    }
                    mimeType.startsWith("video/") -> {
                        if (contentUri != null) {
                            runCatching { context.contentResolver.loadThumbnail(contentUri, Size(maxEdgePx, maxEdgePx), null) }
                                .getOrNull()
                                ?: decodeVideoFrame(context, contentUri, null, maxEdgePx)
                        } else if (file != null && file.isFile) {
                            decodeVideoFrame(context, null, file, maxEdgePx)
                        } else null
                    }
                    mimeType == "application/pdf" -> {
                        val pfd = if (contentUri != null) {
                            context.contentResolver.openFileDescriptor(contentUri, "r")
                        } else if (file != null && file.isFile) {
                            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                        } else null
                        pfd?.use { renderPdfFirstPage(it, maxEdgePx) }
                    }
                    else -> null
                }
                bmp?.also { cache.put(key, it) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            }
        }
    }

    private fun decodeContentImageOrThumbnail(context: Context, uri: Uri, maxEdgePx: Int): Bitmap? {
        runCatching {
            return context.contentResolver.loadThumbnail(uri, Size(maxEdgePx, maxEdgePx), null)
        }
        return runCatching {
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val longest = max(info.size.width, info.size.height).coerceAtLeast(1)
                if (longest > maxEdgePx) {
                    val scale = maxEdgePx.toFloat() / longest
                    decoder.setTargetSize(
                        (info.size.width * scale).toInt().coerceAtLeast(1),
                        (info.size.height * scale).toInt().coerceAtLeast(1),
                    )
                }
            }
        }.getOrNull()
    }

    private fun decodeFileImage(file: File, maxEdgePx: Int): Bitmap? {
        runCatching {
            val source = ImageDecoder.createSource(file)
            return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val longest = max(info.size.width, info.size.height).coerceAtLeast(1)
                if (longest > maxEdgePx) {
                    val scale = maxEdgePx.toFloat() / longest
                    decoder.setTargetSize(
                        (info.size.width * scale).toInt().coerceAtLeast(1),
                        (info.size.height * scale).toInt().coerceAtLeast(1),
                    )
                }
            }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val longest = max(bounds.outWidth, bounds.outHeight)
        if (longest <= 0) return null
        var sample = 1
        while (longest / (sample * 2) >= maxEdgePx) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeFile(file.absolutePath, opts)
    }

    private fun decodeVideoFrame(context: Context, uri: Uri?, file: File?, maxEdgePx: Int): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            if (uri != null) retriever.setDataSource(context, uri)
            else if (file != null) retriever.setDataSource(file.absolutePath)
            else return null
            val vidW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val vidH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val (srcW, srcH) = if (rotation == 90 || rotation == 270) vidH to vidW else vidW to vidH
            val frame = if (srcW > 0 && srcH > 0) {
                val longest = max(srcW, srcH).toFloat()
                val scale = (maxEdgePx / longest).coerceAtMost(1f)
                val dstW = (srcW * scale).toInt().coerceAtLeast(1)
                val dstH = (srcH * scale).toInt().coerceAtLeast(1)
                retriever.getScaledFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, dstW, dstH)
            } else {
                retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } ?: return null
            scaleDown(frame, maxEdgePx)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun renderPdfFirstPage(pfd: ParcelFileDescriptor, maxEdgePx: Int): Bitmap? =
        PdfRenderer(pfd).use { renderer ->
            if (renderer.pageCount <= 0) return null
            renderer.openPage(0).use { page ->
                val longest = max(page.width, page.height).coerceAtLeast(1)
                val scale = maxEdgePx.toFloat() / longest
                val w = (page.width * scale).toInt().coerceAtLeast(1)
                val h = (page.height * scale).toInt().coerceAtLeast(1)
                val bmp = createBitmap(w, h)
                Canvas(bmp).drawColor(Color.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bmp
            }
        }

    private fun scaleDown(src: Bitmap, maxEdgePx: Int): Bitmap {
        val longest = max(src.width, src.height).coerceAtLeast(1)
        if (longest <= maxEdgePx) return src
        val scale = maxEdgePx.toFloat() / longest
        val dst = src.scale(
            (src.width * scale).toInt().coerceAtLeast(1),
            (src.height * scale).toInt().coerceAtLeast(1),
        )
        if (dst !== src) src.recycle()
        return dst
    }
}
