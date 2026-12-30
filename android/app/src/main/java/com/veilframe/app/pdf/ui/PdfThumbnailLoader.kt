package com.veilframe.app.pdf.ui

import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.LruCache
import com.veilframe.app.pdf.operations.MergeImageSource
import com.veilframe.app.pdf.operations.PageSize
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlin.math.min
import kotlin.math.roundToInt
import androidx.core.graphics.createBitmap

/** Bounds thumbnails to a predictable pixel envelope while preserving page aspect ratio. */
internal object PdfThumbnailSizing {
    fun calculate(pageWidth: Int, pageHeight: Int, maxWidth: Int, maxHeight: Int): Pair<Int, Int>? {
        if (pageWidth <= 0 || pageHeight <= 0 || maxWidth <= 0 || maxHeight <= 0) return null
        val scale = min(maxWidth.toFloat() / pageWidth, maxHeight.toFloat() / pageHeight)
        return maxOf(1, (pageWidth * scale).roundToInt()) to
            maxOf(1, (pageHeight * scale).roundToInt())
    }
}

/** Rotate about the page centre and fit the full result inside the new bounds. */
internal fun previewRotation(w: Int, h: Int, outW: Int, outH: Int, degrees: Int): Matrix {
    val swapped = degrees == 90 || degrees == 270
    return Matrix().apply {
        setTranslate(-w / 2f, -h / 2f)
        postRotate(degrees.toFloat())
        postScale(outW.toFloat() / (if (swapped) h else w), outH.toFloat() / (if (swapped) w else h))
        postTranslate(outW / 2f, outH / 2f)
    }
}

/** Match ImageConverter's centred fit on fixed paper. The input stays owned by the caller. */
internal fun imageOnPaper(image: Bitmap, paper: PageSize, edge: Int): Bitmap {
    val rect = paper.rectangle
    val scale = edge / maxOf(rect.width, rect.height)
    val page = createBitmap((rect.width * scale).roundToInt(), (rect.height * scale).roundToInt())
    val src = RectF(0f, 0f, image.width.toFloat(), image.height.toFloat())
    val dst = RectF(0f, 0f, page.width.toFloat(), page.height.toFloat())
    val matrix = Matrix().apply { setRectToRect(src, dst, Matrix.ScaleToFit.CENTER) }
    Canvas(page).apply {
        drawColor(Color.WHITE)
        drawBitmap(image, matrix, Paint(Paint.FILTER_BITMAP_FLAG))
    }
    return page
}

/** Serializes cache invalidation against late native render publication. */
internal class PdfThumbnailCacheEpoch {
    private var epoch = 0L
    @Synchronized fun snapshot(): Long = epoch
    @Synchronized fun publish(expected: Long, write: () -> Unit): Boolean {
        if (expected != epoch) return false
        write()
        return true
    }
    @Synchronized fun invalidate(clear: () -> Unit) {
        epoch++
        clear()
    }
}

/**
 * Process-wide, memory-bounded PDF thumbnail renderer.
 * Rendering is limited to two concurrent PdfRenderer instances. The cache has an absolute
 * upper bound independent of largeHeap, and Android memory-trim events release cached bitmaps.
 */
class PdfThumbnailLoader(context: Context) {
    private val appContext = context.applicationContext

    /** Counts are reused by the merge-file list rather than reparsing each PDF on every bind. */
    suspend fun loadPageCount(uri: Uri): Int? = withContext(Dispatchers.IO) {
        val epoch = cacheEpoch.snapshot()
        val key = "$epoch:$uri"
        pageCountCache.get(key)?.let { return@withContext it }
        renderSemaphore.withPermit {
            pageCountCache.get(key)?.let { return@withPermit it }
            val descriptor = try {
                appContext.contentResolver.openFileDescriptor(uri, "r")
            } catch (_: Exception) {
                null
            } ?: return@withPermit null
            try {
                PdfRenderer(descriptor).use { renderer ->
                    renderer.pageCount.also { count ->
                        cacheEpoch.publish(epoch) { pageCountCache.put(key,count) }
                    }
                }
            } catch (_: Exception) {
                null
            } finally {
                runCatching { descriptor.close() }
            }
        }
    }

    /** Match the export decoder and EXIF orientation. Share the PDF concurrency limit. */
    internal suspend fun loadImagePreview(
        uri: Uri, expectedHash: String?, maxEdge: Int, paper: PageSize? = null,
        onDecoded: (String) -> Unit = {},
    ): Bitmap? =
        withContext(Dispatchers.IO) {
            val epoch = cacheEpoch.snapshot()
            val edge = maxEdge.coerceIn(MIN_WIDTH, MAX_PREVIEW_HEIGHT)
            val key = expectedHash?.let { "$epoch:image:$it:$edge:$paper" }
            renderSemaphore.withPermit {
                key?.let { memoryCache.get(it) }?.let { return@withPermit it }
                try {
                    MergeImageSource.open(appContext, uri).use { source ->
                        if (expectedHash != null && source.sha256 != expectedHash) return@withPermit null
                        val decoded = source.decode(edge)
                        val bitmap = if (paper == null || paper == PageSize.FIT_IMAGE) decoded else try {
                            imageOnPaper(decoded, paper, edge)
                        } finally {
                            decoded.recycle()
                        }
                        if (key != null) cacheEpoch.publish(epoch) { memoryCache.put(key, bitmap) }
                        onDecoded(source.sha256)
                        bitmap
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                } catch (_: OutOfMemoryError) {
                    null
                }
            }
        }

    suspend fun loadPageThumbnail(uri: Uri, pageIndex: Int, targetWidth: Int = DEFAULT_WIDTH,
        useCache: Boolean = true, rotationDegrees: Int = 0): Bitmap? =
        withContext(Dispatchers.IO) {
            if (pageIndex < 0) return@withContext null
            val boundedWidth = targetWidth.coerceIn(MIN_WIDTH,if (useCache) MAX_WIDTH else MAX_PREVIEW_WIDTH)
            val maxHeight = if (useCache) MAX_HEIGHT else MAX_PREVIEW_HEIGHT
            val epoch = cacheEpoch.snapshot()
            val key = if (useCache) "$epoch:$uri-page-$pageIndex-width-$boundedWidth-rotation-$rotationDegrees" else null
            key?.let { memoryCache.get(it) }?.let { return@withContext it }

            renderSemaphore.withPermit {
                key?.let { memoryCache.get(it) }?.let { return@withPermit it }
                renderThumbnail(uri,pageIndex,boundedWidth,maxHeight,key,epoch,rotationDegrees)
            }
        }

    private fun renderThumbnail(uri: Uri,pageIndex: Int,targetWidth: Int,maxHeight: Int,
        key: String?,epoch: Long,rotationDegrees: Int): Bitmap? {
        var descriptor: ParcelFileDescriptor? = null
        var renderer: PdfRenderer? = null
        var page: PdfRenderer.Page? = null
        var bitmap: Bitmap? = null
        try {
            descriptor = appContext.contentResolver.openFileDescriptor(uri, "r") ?: return null
            renderer = PdfRenderer(descriptor)
            descriptor = null // Renderer owns the descriptor after successful construction.
            if (key != null) {
                val count = renderer.pageCount
                cacheEpoch.publish(epoch) { pageCountCache.put("$epoch:$uri",count) }
            }
            if (pageIndex >= renderer.pageCount) return null
            page = renderer.openPage(pageIndex)

            val swapped = rotationDegrees == 90 || rotationDegrees == 270
            val dimensions = PdfThumbnailSizing.calculate(
                if (swapped) page.height else page.width,
                if (swapped) page.width else page.height, targetWidth, maxHeight
            ) ?: return null
            val openedPage=page
            val attempts=listOf(1,2,4,8).map { factor ->
                maxOf(1,dimensions.first/factor) to maxOf(1,dimensions.second/factor)
            }.distinct()
            bitmap = SignatureCanvasRenderBudget.renderWithFallback(attempts) { size ->
                val candidate=createBitmap(size.first,size.second,Bitmap.Config.ARGB_8888)
                try {
                    Canvas(candidate).drawColor(Color.WHITE)
                    val transform = if (rotationDegrees == 0) null else
                        previewRotation(openedPage.width, openedPage.height, size.first, size.second, rotationDegrees)
                    openedPage.render(candidate,null,transform,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    candidate
                } catch(failure: Throwable) {
                    candidate.recycle()
                    throw failure
                }
            }
            if (key != null) {
                val completed = requireNotNull(bitmap)
                cacheEpoch.publish(epoch) { memoryCache.put(key,completed) }
            }
            return bitmap
        } catch (cancelled: CancellationException) {
            bitmap?.takeUnless { it.isRecycled }?.recycle()
            throw cancelled
        } catch (_: OutOfMemoryError) {
            bitmap?.takeUnless { it.isRecycled }?.recycle()
            memoryCache.evictAll()
            return null
        } catch (_: Exception) {
            bitmap?.takeUnless { it.isRecycled }?.recycle()
            return null
        } finally {
            runCatching { page?.close() }
            runCatching { renderer?.close() }
            runCatching { descriptor?.close() }
        }
    }

    fun clearCache() = clearAllCaches()

    companion object {
        private const val DEFAULT_WIDTH = 220
        private const val MIN_WIDTH = 64
        private const val MAX_WIDTH = 512
        private const val MAX_HEIGHT = 1024
        private const val MAX_PREVIEW_WIDTH = 1080
        private const val MAX_PREVIEW_HEIGHT = 1920
        private val cacheEpoch = PdfThumbnailCacheEpoch()
        private const val MIB = 1024 * 1024
        private val cacheMaxBytes = (Runtime.getRuntime().maxMemory() / 16L)
            .coerceIn(2L * MIB, 32L * MIB).toInt()

        private val memoryCache = object : LruCache<String, Bitmap>(cacheMaxBytes) {
            override fun sizeOf(key: String, bitmap: Bitmap): Int = bitmap.allocationByteCount
        }
        private val pageCountCache = LruCache<String, Int>(128)
        private val renderSemaphore = Semaphore(permits = 2)

        /** Called by the Application when Android reports process memory pressure. */
        fun onTrimMemory(level: Int) {
            when {
                level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> clearAllCaches()
                level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> memoryCache.trimToSize(cacheMaxBytes / 4)
            }
        }

        fun clearAllCaches() = cacheEpoch.invalidate {
            memoryCache.evictAll()
            pageCountCache.evictAll()
        }
    }
}
