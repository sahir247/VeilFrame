package com.veilframe.app.pdf.operations

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.io.ByteArrayInputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URI
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Result of HTML to PDF conversion.
 */
data class HtmlConversionResult(
    val pageCount: Int,
    val sourceType: SourceType
)

enum class SourceType {
    URL,
    HTML_STRING
}

/**
 * Handles HTML to PDF conversion using Android's WebView.
 * This is an offline solution that renders HTML content to PDF.
 *
 * Note: This must be called from the main thread initially to set up the WebView.
 */
class HtmlToPdfConverter {

    companion object {
        internal const val MAX_HTML_PDF_PAGES = 50
        internal fun isPrivateOrLocalAddress(addr: InetAddress): Boolean {
            if (addr.isAnyLocalAddress || addr.isLoopbackAddress || addr.isLinkLocalAddress ||
                addr.isSiteLocalAddress || addr.isMulticastAddress
            ) {
                return true
            }
            val bytes = addr.address
            if (addr is Inet4Address && bytes.size == 4) {
                val b0 = bytes[0].toInt() and 0xFF
                val b1 = bytes[1].toInt() and 0xFF
                // Carrier-grade NAT 100.64.0.0/10 and benchmark/reserved blocks
                if (b0 == 0 || (b0 == 100 && b1 in 64..127) || b0 >= 224) return true
            }
            if (bytes.size == 16) {
                val first = bytes[0].toInt() and 0xFE
                // IPv6 Unique Local Address fc00::/7
                if (first == 0xFC) return true
            }
            return false
        }

        private val IPV4_LITERAL_REGEX = Regex("""^\d{1,3}(?:\.\d{1,3}){3}$""")

        internal fun isNumericIpLiteral(host: String): Boolean {
            val bare = host.removePrefix("[").removeSuffix("]")
            return bare.contains(':') || IPV4_LITERAL_REGEX.matches(bare)
        }

        /**
         * Syntax + literal-IP check safe to run on the Android main thread (never performs DNS).
         */
        internal fun validatePublicWebUrlSyntax(urlString: String): URI {
            val uri = try {
                URI(urlString.trim()).parseServerAuthority()
            } catch (e: Exception) {
                throw IllegalArgumentException("Invalid URL: ${e.message}", e)
            }
            val scheme = uri.scheme?.lowercase()
            require(scheme == "http" || scheme == "https") {
                "Unsupported URL scheme '$scheme': only public HTTP/HTTPS URLs are allowed"
            }
            require(uri.rawUserInfo == null) { "Credentials in URL are rejected" }
            val host = uri.host?.trimEnd('.')?.lowercase()
                ?: throw IllegalArgumentException("URL missing host")
            require(
                host != "localhost" && !host.endsWith(".local") && !host.endsWith(".internal") &&
                        !host.endsWith(".localhost")
            ) {
                "Local or internal hostname '$host' is blocked"
            }
            if (isNumericIpLiteral(host)) {
                val bare = host.removePrefix("[").removeSuffix("]")
                val addr = InetAddress.getByName(bare)
                require(!isPrivateOrLocalAddress(addr)) {
                    "Target IP '$host' is a private or loopback address"
                }
            }
            return uri
        }

        internal fun validatePublicWebUrl(urlString: String): URI {
            val uri = validatePublicWebUrlSyntax(urlString)
            val host = uri.host.trimEnd('.').lowercase()
            if (!isNumericIpLiteral(host)) {
                val resolved = InetAddress.getAllByName(host)
                require(resolved.isNotEmpty() && resolved.none(::isPrivateOrLocalAddress)) {
                    "Target host '$host' resolved to a private or loopback network address"
                }
            }
            return uri
        }

        internal fun isAllowedInlineHtmlSubresource(urlString: String): Boolean {
            val trimmed = urlString.trim().lowercase()
            return trimmed.startsWith("data:") || trimmed.startsWith("about:")
        }

        internal fun calculatePageCount(measuredHeightPx: Int, pageHeightPx: Int): Int {
            if (pageHeightPx <= 0 || measuredHeightPx <= 0) return 1
            return kotlin.math.ceil(measuredHeightPx.toDouble() / pageHeightPx.toDouble()).toInt().coerceAtLeast(1)
        }
    }

    private suspend fun awaitLayoutSettled(view: WebView, minWaitMs: Long, maxWaitMs: Long) {
        val startMs = android.os.SystemClock.elapsedRealtime()
        kotlinx.coroutines.delay(minWaitMs)
        var lastHeight = view.contentHeight
        var stableTicks = 0
        while (android.os.SystemClock.elapsedRealtime() - startMs < maxWaitMs) {
            yield()
            kotlinx.coroutines.delay(120)
            val currentHeight = view.contentHeight
            if (currentHeight > 0 && currentHeight == lastHeight) {
                stableTicks++
                if (stableTicks >= 2) break
            } else {
                stableTicks = 0
                lastHeight = currentHeight
            }
        }
    }

    /**
     * Convert a URL to PDF.
     * Must be called from Main thread.
     *
     * @param context Android context
     * @param url URL to convert
     * @param outputStream Output stream for the PDF
     * @param pageWidth Page width in points (default A4)
     * @param pageHeight Page height in points (default A4)
     * @param onProgress Progress callback
     * @return HtmlConversionResult
     */
    suspend fun convertUrlToPdf(
        context: Context,
        url: String,
        outputStream: OutputStream,
        pageWidth: Int = 595, // A4 width in points
        pageHeight: Int = 842, // A4 height in points
        onProgress: (Float) -> Unit = {}
    ): Result<HtmlConversionResult> = withContext(Dispatchers.Main) {
        var webView: WebView? = null
        try {
            onProgress(0.1f)
            withContext(Dispatchers.IO) {
                validatePublicWebUrl(url)
            }

            val view = WebView(context).apply {
                settings.javaScriptEnabled = false
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.loadWithOverviewMode = true
                settings.useWideViewPort = true
                settings.builtInZoomControls = false
                settings.domStorageEnabled = false
                settings.blockNetworkImage = false
                settings.loadsImagesAutomatically = true
            }
            webView = view

            onProgress(0.2f)

            // Wait for page to load while blocking subresource/redirect pivots to private/local hosts
            val loadSuccess = suspendCancellableCoroutine<Boolean> { continuation ->
                view.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                        val nextUrl = request?.url?.toString() ?: return true
                        // Main-thread callback: syntax & literal-IP check only (no blocking DNS);
                        // shouldInterceptRequest enforces full DNS/IP validation on WebView's IO thread.
                        return runCatching { validatePublicWebUrlSyntax(nextUrl); false }.getOrElse { true }
                    }

                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): WebResourceResponse? {
                        val reqUrl = request?.url?.toString() ?: return WebResourceResponse(
                            "text/plain",
                            "UTF-8",
                            ByteArrayInputStream(ByteArray(0))
                        )
                        val ok = runCatching { validatePublicWebUrl(reqUrl); true }.getOrDefault(false)
                        return if (ok) null else WebResourceResponse(
                            "text/plain",
                            "UTF-8",
                            403,
                            "Blocked",
                            emptyMap(),
                            ByteArrayInputStream(ByteArray(0))
                        )
                    }

                    override fun onPageFinished(view: WebView?, pageUrl: String?) {
                        if (!continuation.isCompleted) {
                            continuation.resume(true)
                        }
                    }

                    override fun onReceivedError(
                        view: WebView?,
                        request: WebResourceRequest?,
                        error: WebResourceError?
                    ) {
                        if (request?.isForMainFrame != false && !continuation.isCompleted) {
                            continuation.resumeWithException(
                                Exception("Failed to load URL: ${error?.description ?: "WebView error"}")
                            )
                        }
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onReceivedError(
                        view: WebView?,
                        errorCode: Int,
                        description: String?,
                        failingUrl: String?
                    ) {
                        if (!continuation.isCompleted) {
                            continuation.resumeWithException(
                                Exception("Failed to load URL: $description")
                            )
                        }
                    }

                    override fun onRenderProcessGone(
                        view: WebView?,
                        detail: RenderProcessGoneDetail?
                    ): Boolean {
                        if (!continuation.isCompleted) {
                            continuation.resumeWithException(
                                Exception("WebView render process gone (didCrash=${detail?.didCrash() ?: false})")
                            )
                        }
                        return true
                    }
                }

                view.loadUrl(url)

                continuation.invokeOnCancellation {
                    view.stopLoading()
                }
            }

            if (!loadSuccess) {
                return@withContext Result.failure(Exception("Failed to load URL"))
            }

            onProgress(0.4f)

            awaitLayoutSettled(view, minWaitMs = 350L, maxWaitMs = 2500L)

            onProgress(0.5f)

            // Create print adapter and generate PDF
            val result = generatePdfFromWebView(
                webView = view,
                outputStream = outputStream,
                pageWidth = pageWidth,
                pageHeight = pageHeight,
                onProgress = { progress ->
                    onProgress(0.5f + progress * 0.5f)
                }
            )

            result.map {
                HtmlConversionResult(
                    pageCount = it,
                    sourceType = SourceType.URL
                )
            }
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            webView?.stopLoading()
            webView?.destroy()
        }
    }

    /**
     * Convert raw HTML string to PDF.
     * Must be called from Main thread.
     *
     * @param context Android context
     * @param htmlContent Raw HTML string
     * @param outputStream Output stream for the PDF
     * @param baseUrl Optional base URL for resolving relative links
     * @param pageWidth Page width in points (default A4)
     * @param pageHeight Page height in points (default A4)
     * @param onProgress Progress callback
     * @return HtmlConversionResult
     */
    suspend fun convertHtmlToPdf(
        context: Context,
        htmlContent: String,
        outputStream: OutputStream,
        baseUrl: String? = null,
        pageWidth: Int = 595,
        pageHeight: Int = 842,
        onProgress: (Float) -> Unit = {}
    ): Result<HtmlConversionResult> = withContext(Dispatchers.Main) {
        var webView: WebView? = null
        try {
            onProgress(0.1f)

            val view = WebView(context).apply {
                settings.javaScriptEnabled = false
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.loadWithOverviewMode = true
                settings.useWideViewPort = true
                settings.domStorageEnabled = false
            }
            webView = view

            onProgress(0.2f)

            // Wait for content to load
            val loadSuccess = suspendCancellableCoroutine<Boolean> { continuation ->
                view.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                        val nextUrl = request?.url?.toString() ?: return true
                        return !isAllowedInlineHtmlSubresource(nextUrl) &&
                                runCatching { validatePublicWebUrlSyntax(nextUrl); false }.getOrElse { true }
                    }

                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): WebResourceResponse? {
                        val reqUrl = request?.url?.toString() ?: return WebResourceResponse(
                            "text/plain",
                            "UTF-8",
                            ByteArrayInputStream(ByteArray(0))
                        )
                        if (isAllowedInlineHtmlSubresource(reqUrl)) return null
                        val ok = runCatching { validatePublicWebUrl(reqUrl); true }.getOrDefault(false)
                        return if (ok) null else WebResourceResponse(
                            "text/plain",
                            "UTF-8",
                            403,
                            "Blocked",
                            emptyMap(),
                            ByteArrayInputStream(ByteArray(0))
                        )
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        if (!continuation.isCompleted) {
                            continuation.resume(true)
                        }
                    }

                    override fun onRenderProcessGone(
                        view: WebView?,
                        detail: RenderProcessGoneDetail?
                    ): Boolean {
                        if (!continuation.isCompleted) {
                            continuation.resumeWithException(
                                Exception("WebView render process gone (didCrash=${detail?.didCrash() ?: false})")
                            )
                        }
                        return true
                    }
                }

                view.loadDataWithBaseURL(
                    baseUrl,
                    htmlContent,
                    "text/html",
                    "UTF-8",
                    null
                )

                continuation.invokeOnCancellation {
                    view.stopLoading()
                }
            }

            if (!loadSuccess) {
                return@withContext Result.failure(Exception("Failed to load HTML"))
            }

            onProgress(0.4f)

            awaitLayoutSettled(view, minWaitMs = 180L, maxWaitMs = 1200L)

            onProgress(0.5f)

            val result = generatePdfFromWebView(
                webView = view,
                outputStream = outputStream,
                pageWidth = pageWidth,
                pageHeight = pageHeight,
                onProgress = { progress ->
                    onProgress(0.5f + progress * 0.5f)
                }
            )

            result.map {
                HtmlConversionResult(
                    pageCount = it,
                    sourceType = SourceType.HTML_STRING
                )
            }
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            webView?.stopLoading()
            webView?.destroy()
        }
    }

    /**
     * Generate PDF from a loaded WebView.
     * Properly measures and lays out the WebView before drawing to PDF.
     */
    private suspend fun generatePdfFromWebView(
        webView: WebView,
        outputStream: OutputStream,
        pageWidth: Int,
        pageHeight: Int,
        onProgress: (Float) -> Unit
    ): Result<Int> {
        return try {
            withContext(Dispatchers.Main) {
                // Calculate dimensions - use higher resolution for better quality
                val scale = 1.5f
                val widthPx = (pageWidth * scale).toInt()
                val heightPx = (pageHeight * scale).toInt()

                // CRITICAL: Measure and layout the WebView before drawing.
                val widthMeasureSpec = android.view.View.MeasureSpec.makeMeasureSpec(
                    widthPx, android.view.View.MeasureSpec.EXACTLY
                )
                val heightMeasureSpec = android.view.View.MeasureSpec.makeMeasureSpec(
                    0, android.view.View.MeasureSpec.UNSPECIFIED
                )

                webView.measure(widthMeasureSpec, heightMeasureSpec)
                val initialHeight = webView.measuredHeight.coerceAtLeast(heightPx)
                webView.layout(0, 0, widthPx, initialHeight)
                webView.requestLayout()

                // Allow Blink to complete layout and report full contentHeight.
                kotlinx.coroutines.delay(250)

                onProgress(0.3f)

                // Re-measure: offscreen WebView.measuredHeight can stay clamped to initialHeight
                // while contentHeight * scale reports the true full document height.
                webView.measure(widthMeasureSpec, heightMeasureSpec)
                @Suppress("DEPRECATION")
                val webScale = webView.scale.takeIf { it.isFinite() && it > 0.05f }
                    ?: webView.resources.displayMetrics.density
                val contentHeightPx = kotlin.math.ceil(
                    webView.contentHeight.toDouble() * webScale.toDouble()
                ).toInt()
                val maxTotalHeightPx = heightPx * MAX_HTML_PDF_PAGES
                val totalContentHeight = maxOf(webView.measuredHeight, contentHeightPx, heightPx)
                    .coerceAtMost(maxTotalHeightPx)
                if (totalContentHeight != webView.height) {
                    webView.layout(0, 0, widthPx, totalContentHeight)
                    kotlinx.coroutines.delay(150)
                }
                val numPages = calculatePageCount(totalContentHeight, heightPx)

                val pdfDocument = PdfDocument()
                try {
                    for (pageNum in 0 until numPages) {
                        yield()
                        val pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNum + 1).create()
                        val page = pdfDocument.startPage(pageInfo)

                        val canvas = page.canvas

                        // Scale down to fit page dimensions
                        canvas.scale(1f / scale, 1f / scale)

                        // Translate to show the correct portion of the content
                        canvas.translate(0f, -(pageNum * heightPx).toFloat())

                        // Draw the WebView content
                        webView.draw(canvas)

                        pdfDocument.finishPage(page)

                        onProgress(0.3f + (0.6f * (pageNum + 1) / numPages))
                        if ((pageNum + 1) % 2 == 0) {
                            kotlinx.coroutines.delay(16)
                        }
                    }

                    // Write to output stream on IO thread
                    withContext(Dispatchers.IO) {
                        pdfDocument.writeTo(outputStream)
                    }
                } finally {
                    pdfDocument.close()
                }

                onProgress(1.0f)

                Result.success(numPages)
            }
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
