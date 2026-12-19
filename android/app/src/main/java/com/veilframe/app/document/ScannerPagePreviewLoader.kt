package com.veilframe.app.document

import android.graphics.Bitmap
import android.widget.ImageView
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
    private data class Source(
        val session: String, val page: String, val revision: Long,
        val rendered: Boolean, val bitmap: Bitmap?, val path: String?
    )
    private var active: Source? = null
    private var job: Job? = null
    private var status = ""
    private var statusChanged: ((String) -> Unit)? = null
    private val requests = ScannerPreviewEpoch()

    fun show(session: String, page: ScannedPage, onStatus: (String) -> Unit) {
        val processed = page.processedBitmapCache?.takeUnless { it.isRecycled || page.renderedVersion != page.editVersion }
        val processedPath = page.processedImagePath?.takeIf { page.persistedRenderVersion == page.editVersion }
        val currentRender = processed != null || processedPath != null
        val source = Source(session, page.id, page.editVersion, currentRender,
            if (currentRender) processed else page.originalBitmapCache?.takeUnless { it.isRecycled },
            if (currentRender) processedPath else page.originalImagePath.takeIf { it.isNotBlank() })
        statusChanged = onStatus
        if (active == source) { onStatus(status); return }
        job?.cancel()
        val ticket = requests.advance()
        active = source
        image.setImageDrawable(null)
        status = "Loading preview"
        onStatus(status)
        job = scope.launch(Dispatchers.IO) {
            var owned: Bitmap? = null
            var adopted = false
            try {
                val borrowed = source.bitmap
                val result = if (borrowed != null) {
                    val cap = MediaDecoder.PREVIEW_PIXEL_CAP
                    val pixels = borrowed.width.toLong() * borrowed.height
                    if (pixels <= cap) borrowed else {
                        val scale = sqrt(cap.toDouble() / pixels)
                        Bitmap.createScaledBitmap(borrowed, (borrowed.width * scale).toInt().coerceAtLeast(1),
                            (borrowed.height * scale).toInt().coerceAtLeast(1), true).also {
                            if (it !== borrowed) owned = it
                        }
                    }
                } else source.path?.let { MediaDecoder.decodeSampledFile(File(it)) }?.also { owned = it }
                withContext(Dispatchers.Main) {
                    if (!requests.matches(ticket)) return@withContext
                    image.setImageBitmap(result)
                    adopted = true
                    status = when {
                        result == null -> "Preview unavailable"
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
