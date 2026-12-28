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
import kotlin.math.ceil
import kotlin.math.roundToInt

internal object HtmlPdfRenderer {
    private suspend fun WebView.js(script: String): String = suspendCancellableCoroutine { cont ->
        evaluateJavascript(script) { result ->
            if (cont.isActive) cont.resume(result.orEmpty())
        }
    }

    private fun WebView.sizeForPrint(width: Int, height: Int) {
        measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        layout(0, 0, width, height)
    }

    private suspend fun metrics(view: WebView, client: OfflineHtml): JSONArray {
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
                    check(m.getInt(4) == 0 && !client.missingAssets) {
                        "Some resources did not load. Select the HTML with its local assets or embed them and try again."
                    }
                    return m
                }
            }
        }
        throw IOException("The document is still changing. Open the viewer and print when it is ready.")
    }

    suspend fun convert(
        context: Context, document: HtmlDocument, output: OutputStream, width: Int, height: Int,
        progress: (Float) -> Unit,
    ): Result<HtmlConversionResult> = withContext(Dispatchers.Main) {
        try {
            require(width in 144..2400 && height in 144..2400)
            require(document.markup.isNotBlank()) { "The HTML source is empty." }
            val converted = withTimeoutOrNull(45_000L) {
                val view = WebView(context)
                val loaded = CompletableDeferred<Unit>()
                val client = OfflineHtml(document, { loaded.complete(Unit) }, { loaded.completeExceptionally(IOException(it)) })
                try {
                    val margin = HtmlPagination.MARGIN
                    val innerW = width - margin * 2
                    val innerH = height - margin * 2
                    // A CSS inch is 96px, a PDF inch is 72pt. Scale to the current screen density
                    // before loading so media queries and canvas charts see the final width.
                    val density = view.resources.displayMetrics.density.coerceIn(1f, 4f)
                    val pxWidth = (innerW * 4f / 3f * density).roundToInt()
                    val pxHeight = ((innerH * 4f / 3f - 4) * density).roundToInt()
                    view.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
                    view.sizeForPrint(pxWidth, pxHeight)
                    progress(.05f)
                    client.load(view, forPdf = true)
                    loaded.await()
                    check(view.js(HtmlPagination.PREPARE) == "true") { "HTML could not be laid out." }
                    val m = metrics(view, client)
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
                            delay(50)
                            check(!client.gone)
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
                        withContext(Dispatchers.IO) { pdf.writeTo(output) }
                    } finally {
                        pdf.close()
                    }
                    progress(1f)
                    HtmlConversionResult(pages, SourceType.HTML_STRING)
                } finally {
                    if (!client.gone) view.stopLoading()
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
