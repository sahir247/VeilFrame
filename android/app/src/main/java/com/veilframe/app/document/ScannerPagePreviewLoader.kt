package com.veilframe.app.document

import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.widget.ImageView
import androidx.core.graphics.scale
import com.veilframe.app.media.MediaDecoder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.sqrt

/** Preview-only owner: never runs full native rendering or populates export caches on Main. */
internal class ScannerPagePreviewLoader(
    private val scope: CoroutineScope,
    private val image: ImageView
) {
    companion object {
        /** Returns dimensions fitting inside [pixelCap] without ever upscaling smaller bitmaps. */
        internal fun fitPreviewWithinCap(width: Int, height: Int, pixelCap: Long): Pair<Int, Int> {
            val safeW = width.coerceAtLeast(1)
            val safeH = height.coerceAtLeast(1)
            val pixels = safeW.toLong() * safeH
            if (pixels <= pixelCap || pixelCap <= 0L) return safeW to safeH
            val scale = sqrt(pixelCap.toDouble() / pixels)
            return (safeW * scale).toInt().coerceAtLeast(1) to (safeH * scale).toInt().coerceAtLeast(1)
        }
    }

    private data class Source(
        val session: String, val page: String, val revision: Long,
        val rendered: Boolean, val bitmap: Bitmap?, val path: String?
    )
    private var active: Source? = null
    private var job: Job? = null
    private var beforeJob: Job? = null
    private var showingBefore = false
    private var savedCurrentDrawable: Drawable? = null
    private var savedOriginalPageId: String? = null
    private var savedOriginalBitmap: Bitmap? = null
    private var status = ""
    private var statusChanged: ((String) -> Unit)? = null
    private val requests = ScannerPreviewEpoch()

    /**
     * Press-and-hold compare: displays the page's original uncropped/unfiltered image while held,
     * and restores the exact current drawable on release without touching edit/crop state.
     */
    fun showBefore(page: ScannedPage?, show: Boolean, onBeforeVisible: (Boolean) -> Unit) {
        if (!show || page == null) {
            beforeJob?.cancel()
            beforeJob = null
            if (showingBefore) {
                showingBefore = false
                savedCurrentDrawable?.let { image.setImageDrawable(it) }
                savedCurrentDrawable = null
            }
            onBeforeVisible(false)
            return
        }
        if (showingBefore) return
        val hasOriginal = page.originalBitmapCache?.takeUnless { it.isRecycled } != null ||
            page.originalImagePath.isNotBlank()
        if (!hasOriginal) return

        savedCurrentDrawable = image.drawable
        showingBefore = true

        val cachedOriginal = savedOriginalBitmap?.takeIf {
            savedOriginalPageId == page.id && !it.isRecycled
        } ?: page.originalBitmapCache?.takeUnless { it.isRecycled }?.let { orig ->
            val pixels = orig.width.toLong() * orig.height
            if (pixels <= MediaDecoder.PREVIEW_PIXEL_CAP) orig else null
        }

        if (cachedOriginal != null) {
            image.setImageBitmap(cachedOriginal)
            onBeforeVisible(true)
            return
        }

        beforeJob?.cancel()
        val targetPageId = page.id
        val path = page.originalImagePath
        val memCache = page.originalBitmapCache?.takeUnless { it.isRecycled }
        beforeJob = scope.launch(Dispatchers.IO) {
            val loaded = try {
                if (memCache != null) {
                    val (w, h) = fitPreviewWithinCap(memCache.width, memCache.height, MediaDecoder.PREVIEW_PIXEL_CAP)
                    if (w == memCache.width && h == memCache.height) memCache else memCache.scale(w, h)
                } else if (path.isNotBlank()) {
                    MediaDecoder.decodeSampledFile(File(path))
                } else null
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            }
            withContext(Dispatchers.Main) {
                if (!showingBefore || active?.page != targetPageId || loaded == null) return@withContext
                savedOriginalPageId = targetPageId
                savedOriginalBitmap = loaded
                image.setImageBitmap(loaded)
                onBeforeVisible(true)
            }
        }
    }

    fun show(session: String, page: ScannedPage, onStatus: (String) -> Unit) {
        if (active?.session != session || active?.page != page.id) {
            beforeJob?.cancel()
            beforeJob = null
            showingBefore = false
            savedCurrentDrawable = null
        }
        val exactProcessed = page.processedBitmapCache?.takeUnless { it.isRecycled || page.renderedVersion != page.editVersion }
        val exactProcessedPath = page.processedImagePath?.takeIf { page.persistedRenderVersion == page.editVersion }
        val exactRender = exactProcessed != null || exactProcessedPath != null

        // Stale-while-revalidate: while an edit re-render is pending for the same page,
        // keep showing the previous cropped/processed bitmap instead of blanking or
        // flashing back to the uncropped original photo.
        val staleProcessed = if (!exactRender) page.processedBitmapCache?.takeUnless { it.isRecycled } else null
        val staleProcessedPath = if (!exactRender) page.processedImagePath?.takeIf { it.isNotBlank() && File(it).isFile } else null
        val hasAnyProcessed = exactRender || staleProcessed != null || staleProcessedPath != null

        val source = Source(
            session = session,
            page = page.id,
            revision = page.editVersion,
            rendered = exactRender,
            bitmap = when {
                exactRender -> exactProcessed
                staleProcessed != null -> staleProcessed
                staleProcessedPath != null -> null
                else -> page.originalBitmapCache?.takeUnless { it.isRecycled }
            },
            path = when {
                exactRender -> exactProcessedPath
                staleProcessed != null -> null
                staleProcessedPath != null -> staleProcessedPath
                else -> page.originalImagePath.takeIf { it.isNotBlank() }
            }
        )
        val sameDisplayedPage = active != null && active?.session == session && active?.page == page.id
        statusChanged = onStatus
        if (active == source) { onStatus(status); return }
        job?.cancel()
        val ticket = requests.advance()
        active = source
        if (!sameDisplayedPage || (!hasAnyProcessed && image.drawable == null)) {
            image.setImageDrawable(null)
            status = "Loading preview"
        } else {
            // Keep existing drawable visible while the updated render computes in background.
            status = if (exactRender) "" else "Updating preview…"
        }
        onStatus(status)
        job = scope.launch(Dispatchers.IO) {
            var owned: Bitmap? = null
            var adopted = false
            try {
                val borrowed = source.bitmap
                val result = if (borrowed != null) {
                    val (w, h) = fitPreviewWithinCap(borrowed.width, borrowed.height, MediaDecoder.PREVIEW_PIXEL_CAP)
                    if (w == borrowed.width && h == borrowed.height) borrowed else {
                        borrowed.scale(w, h).also {
                            if (it !== borrowed) owned = it
                        }
                    }
                } else source.path?.let { MediaDecoder.decodeSampledFile(File(it)) }?.also { owned = it }
                withContext(Dispatchers.Main) {
                    if (!requests.matches(ticket)) return@withContext
                    if (result != null) {
                        image.setImageBitmap(result)
                        adopted = true
                    }
                    status = when {
                        result == null -> "Preview unavailable"
                        !source.rendered && hasAnyProcessed -> "Updating preview…"
                        !source.rendered -> "Original preview — edits not rendered"
                        else -> ""
                    }
                    statusChanged?.invoke(status)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    if (requests.matches(ticket)) {
                        status = "Preview unavailable"
                        statusChanged?.invoke(status)
                    }
                }
            } catch (_: OutOfMemoryError) {
                withContext(Dispatchers.Main) {
                    if (requests.matches(ticket)) {
                        status = "Preview memory limit"
                        statusChanged?.invoke(status)
                    }
                }
            } finally {
                if (!adopted) owned?.takeUnless { it.isRecycled }?.recycle()
                // Adopted previews may still be drawn by the UI; do not recycle them.
            }
        }
    }

    fun clear() {
        requests.advance()
        job?.cancel()
        job = null
        beforeJob?.cancel()
        beforeJob = null
        showingBefore = false
        savedCurrentDrawable = null
        savedOriginalPageId = null
        savedOriginalBitmap = null
        active = null
        statusChanged = null
        status = ""
        image.setImageDrawable(null)
    }
}

internal class ScannerPreviewEpoch {
    private var value = 0L
    fun advance(): Long = ++value
    fun matches(ticket: Long): Boolean = value == ticket
}
