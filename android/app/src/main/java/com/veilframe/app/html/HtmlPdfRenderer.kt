package com.veilframe.app.html

import android.content.Context
import android.graphics.Color
import android.graphics.pdf.PdfDocument
import android.view.View
import android.webkit.WebView
import com.veilframe.app.pdf.operations.HtmlConversionResult
import com.veilframe.app.pdf.operations.HtmlToPdfConverter
import com.veilframe.app.pdf.operations.SourceType
import kotlinx.coroutines.*
import org.json.JSONArray
import java.io.IOException
import java.io.OutputStream
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal class HtmlNetworkBlockedException(val hosts: List<String>) : IOException(
    if (hosts.isEmpty()) {
        "External internet resources were blocked. Enable internet access for this document and try again."
    } else {
        "External internet resources were blocked (${hosts.joinToString(", ")}). Enable internet access for this document and try again."
    }
)

internal object HtmlPdfRenderer {
    /** Cap offscreen software WebView backing allocation to ~64 MB ARGB (above A4/Letter at 4x density). */
    internal const val MAX_VIEW_PIXELS = 16_000_000L

    internal fun computeViewSizePx(innerW: Int, innerH: Int, density: Float): Pair<Int, Int> {
        val clampedDensity = density.coerceIn(1f, 4f)
        val rawW = (innerW * 4f / 3f * clampedDensity).toDouble()
        val rawH = (innerH * 4f / 3f - 4.0) * clampedDensity.toDouble()
        val rawPixels = rawW * rawH
        val scale = if (rawPixels > MAX_VIEW_PIXELS.toDouble()) {
            clampedDensity * sqrt(MAX_VIEW_PIXELS.toDouble() / rawPixels)
        } else {
            clampedDensity.toDouble()
        }
        val pxW = (innerW * 4.0 / 3.0 * scale).roundToInt().coerceAtLeast(1)
        val pxH = ((innerH * 4.0 / 3.0 - 4.0) * scale).roundToInt().coerceAtLeast(1)
        return pxW to pxH
    }

    private suspend fun WebView.js(script: String): String = suspendCancellableCoroutine { cont ->
        evaluateJavascript(script) { result ->
            if (cont.isActive) cont.resume(result.orEmpty())
        }
    }

    private fun WebView.sizeForPrint(width: Int, height: Int) {
        measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
        )
        layout(0, 0, width, height)
    }

    private suspend fun awaitVisualCommit(view: WebView, client: OfflineHtml, requestId: Long) {
        view.invalidate()
        val armScript = "window.__vfFrameDone=false;" +
            "requestAnimationFrame(()=>requestAnimationFrame(()=>{window.__vfFrameDone=true}));'ok'"
        val armed = view.js(armScript).contains("ok")
        if (armed) {
            withTimeoutOrNull(600L) {
                while (currentCoroutineContext().isActive) {
                    check(!client.gone) { "HTML renderer stopped." }
                    if (view.js("window.__vfFrameDone===true") == "true") return@withTimeoutOrNull
                    delay(16)
                }
            }
        }
        // Best-effort compositor commit confirmation; detached software WebViews may omit the callback.
        withTimeoutOrNull(300L) {
            suspendCancellableCoroutine { cont ->
                view.postVisualStateCallback(requestId, object : WebView.VisualStateCallback() {
                    override fun onComplete(id: Long) {
                        if (cont.isActive) cont.resume(Unit)
                    }
                })
            }
        }
    }

    private suspend fun metrics(
        view: WebView,
        client: OfflineHtml,
        document: HtmlDocument,
        allowNetwork: Boolean,
        omitRemote: Boolean,
    ): JSONArray {
        var prior = ""
        var stable = 0
        repeat(48) {
            delay(110)
            check(!client.gone) { "HTML renderer stopped." }
            val raw = view.js(HtmlPagination.METRICS)
            if (raw.startsWith("[")) {
                val m = JSONArray(raw)
                stable = if (raw == prior && m.getInt(3) == 0) stable + 1 else 0
                prior = raw
                if (stable >= 3 && it >= 5 && m.getInt(0) > 0 && m.getInt(2) > 0) {
                    if (!allowNetwork && !omitRemote && client.blockedNetwork) {
                        throw HtmlNetworkBlockedException(client.blockedHosts)
                    }
                    if (!allowNetwork && !omitRemote && m.getInt(5) > 0) {
                        val detected = document.cachedNetworkInfo ?: withContext(Dispatchers.Default) {
                            document.ensureNetworkInfo()
                        }
                        if (detected.needed) {
                            throw HtmlNetworkBlockedException(detected.hosts)
                        }
                    }
                    val excluded = if (!allowNetwork && omitRemote) m.getInt(5) else 0
                    check(m.getInt(4) == excluded && !client.missingAssets) {
                        "Some resources did not load. Use Choose linked files to select local assets, or embed them and try again."
                    }
                    return m
                }
            }
        }
        if (!allowNetwork && !omitRemote && client.blockedNetwork) {
            throw HtmlNetworkBlockedException(client.blockedHosts)
        }
        throw IOException("The document is still changing. Open the viewer and print when it is ready.")
    }

    suspend fun convert(
        context: Context,
        document: HtmlDocument,
        output: OutputStream,
        width: Int,
        height: Int,
        scripts: Boolean = true,
        allowNetwork: Boolean = false,
        omitRemote: Boolean = false,
        progress: (Float) -> Unit = {},
    ): Result<HtmlConversionResult> = withContext(Dispatchers.Main) {
        try {
            require(width in 144..2400 && height in 144..2400)
            require(document.markup.isNotBlank()) { "The HTML source is empty." }
            val converted = withTimeoutOrNull(45_000L) {
                val view = WebView(context)
                val loaded = CompletableDeferred<Unit>()
                val client = OfflineHtml(
                    document = document,
                    onLoaded = { loaded.complete(Unit) },
                    onFailure = { loaded.completeExceptionally(IOException(it)) },
                    allowNetwork = allowNetwork,
                    // Keep WebView evaluateJavascript available for pagination while CSP blocks all document scripts.
                    blockPageScriptsViaCsp = !scripts,
                )
                try {
                    val margin = HtmlPagination.MARGIN
                    val innerW = width - margin * 2
                    val innerH = height - margin * 2
                    // A CSS inch is 96px, a PDF inch is 72pt. Scale to the current screen density
                    // within MAX_VIEW_PIXELS before loading so media queries and canvas charts fit memory.
                    val (pxWidth, pxHeight) = computeViewSizePx(innerW, innerH, view.resources.displayMetrics.density)
                    view.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
                    view.sizeForPrint(pxWidth, pxHeight)
                    progress(.05f)
                    client.load(view, forPdf = true, scripts = true)
                    loaded.await()
                    check(view.js(HtmlPagination.PREPARE) == "true") { "HTML could not be laid out." }
                    val m = metrics(view, client, document, allowNetwork, omitRemote)
                    val cssWidth = m.getInt(0)
                    val fullWidth = m.getInt(1)
                    val cssHeight = m.getInt(2)
                    require(fullWidth in cssWidth..(cssWidth * 8)) { "Content is too wide. Try landscape." }
                    val capacity = (innerH.toDouble() * fullWidth / innerW).toInt()
                    val limit = HtmlToPdfConverter.MAX_HTML_PDF_PAGES
                    require(cssHeight.toLong() <= limit.toLong() * capacity) {
                        "This document exceeds $limit pages. Split it before exporting."
                    }
                    val breaks = JSONArray(view.js(HtmlPagination.breaks(cssHeight, capacity, limit)))
                    val ends = List(breaks.length()) { breaks.getInt(it) }
                    HtmlPagination.validate(ends, cssHeight, capacity, limit)
                    val pages = ends.lastIndex
                    val pxPerCss = pxWidth.toFloat() / cssWidth
                    val scale = innerW.toFloat() / (fullWidth * pxPerCss)
                    progress(.30f)
                    // Keep the viewport fixed, including for vh-based layouts. Move each slice
                    // into the viewport before drawing so Chromium cannot cull later pages.
                    val fit = minOf(cssWidth.toDouble() / fullWidth, pxHeight.toDouble() / (capacity * pxPerCss))
                    val pdf = PdfDocument()
                    try {
                        for (index in 0 until pages) {
                            currentCoroutineContext().ensureActive()
                            check(!client.gone) { "HTML renderer stopped." }
                            val top = ends[index]
                            val script = """
                                (() => {
                                  const root = document.documentElement
                                  root.style.setProperty('transform-origin','0 0','important')
                                  root.style.setProperty('transform','scale($fit) translateY(-${top}px)','important')
                                  window.scrollTo(0,0)
                                  root.getBoundingClientRect()
                                  return true
                                })()
                            """.trimIndent()
                            check(view.js(script) == "true") { "The renderer stopped while drawing a page." }
                            awaitVisualCommit(view, client, index + 1L)
                            check(!client.gone) { "HTML renderer stopped." }
                            val page = pdf.startPage(PdfDocument.PageInfo.Builder(width, height, index + 1).create())
                            try {
                                val canvas = page.canvas
                                canvas.drawColor(Color.WHITE)
                                canvas.translate(margin.toFloat(), margin.toFloat())
                                canvas.clipRect(0f, 0f, innerW.toFloat(), (ends[index + 1] - top) * pxPerCss * scale)
                                val factor = (scale / fit).toFloat()
                                canvas.scale(factor, factor)
                                view.draw(canvas)
                            } finally {
                                pdf.finishPage(page)
                            }
                            progress(.30f + .60f * (index + 1) / pages)
                        }
                        if (!allowNetwork && !omitRemote && client.blockedNetwork) {
                            throw HtmlNetworkBlockedException(client.blockedHosts)
                        }
                        withContext(Dispatchers.IO) { pdf.writeTo(output) }
                    } finally {
                        pdf.close()
                    }
                    progress(1f)
                    HtmlConversionResult(pages, SourceType.HTML_STRING)
                } finally {
                    client.teardown(view)
                    view.destroy()
                }
            } ?: throw IOException("HTML conversion timed out. Open the viewer and print when ready.")
            Result.success(converted)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
    }
}
