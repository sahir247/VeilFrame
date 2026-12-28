package com.veilframe.app.html

import android.annotation.SuppressLint
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.ByteArrayInputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** A fresh origin for each document. No file or content URLs, network, app bridge or persisted storage. */
internal class OfflineHtml(
    private val document: HtmlDocument,
    private val onLoaded: () -> Unit,
    private val onFailure: (String) -> Unit,
) : WebViewClient() {
    private val host = "vf-${UUID.randomUUID()}.invalid"
    private val url = "https://$host/index.html"
    private val missing = AtomicBoolean(false)
    val missingAssets: Boolean get() = missing.get()
    var gone = false
        private set
    private var failed = false

    @SuppressLint("SetJavaScriptEnabled")
    fun load(view: WebView, forPdf: Boolean = false, scripts: Boolean = true) {
        view.settings.apply {
            allowFileAccess = false
            allowContentAccess = false
            blockNetworkLoads = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            javaScriptCanOpenWindowsAutomatically = false
            domStorageEnabled = false
            cacheMode = WebSettings.LOAD_NO_CACHE
            mediaPlaybackRequiresUserGesture = true
            useWideViewPort = !forPdf
            loadWithOverviewMode = !forPdf
            setSupportZoom(!forPdf)
            builtInZoomControls = !forPdf
            displayZoomControls = false
            textZoom = 100
            javaScriptEnabled = scripts
        }
        view.webViewClient = this
        view.setDownloadListener { _, _, _, _, _ -> }
        view.isLongClickable = !forPdf
        view.loadUrl(url)
    }

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        // Permit only fragment navigation within the current document.
        return !request.isForMainFrame || request.url.toString().substringBefore('#') != url
    }

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
        val uri = request.url
        if (uri.scheme == "https" && uri.host == host && uri.port == -1 && request.method == "GET") {
            if (request.isForMainFrame && uri.path == "/index.html") {
                return response("text/html", document.markup.toByteArray(Charsets.UTF_8))
            }
            if (!request.isForMainFrame) {
                val name = uri.lastPathSegment
                val asset = document.resources[name]
                if (asset != null) return response(asset.mime, asset.bytes)
                if (name != "favicon.ico") missing.set(true)
            }
        }
        return WebResourceResponse("text/plain", "UTF-8", 403, "Offline", emptyMap(), ByteArrayInputStream(ByteArray(0)))
    }

    private fun response(mime: String, bytes: ByteArray) = WebResourceResponse(
        mime, if (mime.startsWith("text/")) "UTF-8" else null,
        200, "OK", mapOf(
            "Content-Security-Policy" to CONTENT_POLICY,
            "X-Content-Type-Options" to "nosniff",
            "Referrer-Policy" to "no-referrer",
            "Cache-Control" to "no-store",
        ), ByteArrayInputStream(bytes)
    )

    override fun onPageFinished(view: WebView, loadedUrl: String?) {
        if (!failed && loadedUrl?.substringBefore('#') == url) onLoaded()
    }

    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
        if (request.isForMainFrame) {
            failed = true
            onFailure(error.description.toString())
        }
    }

    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        failed = true
        gone = true
        onFailure("The HTML renderer stopped. Try reopening the document.")
        return true
    }

    companion object {
        const val CONTENT_POLICY = "default-src 'none'; base-uri 'none'; form-action 'none'; frame-src 'none'; " +
            "object-src 'none'; worker-src 'none'; script-src 'self' 'unsafe-inline' blob: data:; " +
            "style-src 'self' 'unsafe-inline' data:; img-src 'self' data: blob:; font-src 'self' data:; " +
            "connect-src 'self' data: blob:; media-src 'self' data: blob:"
    }
}
