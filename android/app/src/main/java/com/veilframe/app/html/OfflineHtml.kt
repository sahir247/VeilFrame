package com.veilframe.app.html

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.veilframe.app.pdf.operations.HtmlToPdfConverter
import java.io.ByteArrayInputStream
import java.util.Collections
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A fresh origin for each document. No file or content URLs, app bridge or persisted storage.
 * External HTTPS subresources remain blocked unless the user explicitly enables network access.
 */
internal class OfflineHtml(
    private val document: HtmlDocument,
    private val onLoaded: () -> Unit,
    private val onFailure: (String) -> Unit,
    private val allowNetwork: Boolean = false,
    private val blockPageScriptsViaCsp: Boolean = false,
    private val onMissingAsset: () -> Unit = {},
    private val onNetworkBlocked: (String) -> Unit = {},
) : WebViewClient() {
    private val host = "vf-${UUID.randomUUID()}.invalid"
    private val url = "https://$host/index.html"
    private val mainHandler = Handler(Looper.getMainLooper())
    private val missing = AtomicBoolean(false)
    private val blockedHostsSet = Collections.synchronizedSet(linkedSetOf<String>())
    private val blockedInsecure = AtomicBoolean(false)
    val missingAssets: Boolean get() = missing.get()
    val blockedHosts: List<String> get() = synchronized(blockedHostsSet) { blockedHostsSet.toList() }
    val blockedNetwork: Boolean get() = synchronized(blockedHostsSet) { blockedHostsSet.isNotEmpty() } || blockedInsecure.get()
    var gone = false
        private set
    private var failed = false

    @SuppressLint("SetJavaScriptEnabled")
    fun load(view: WebView, forPdf: Boolean = false, scripts: Boolean = true) {
        view.settings.apply {
            allowFileAccess = false
            allowContentAccess = false
            blockNetworkLoads = !allowNetwork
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

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
        val uri = request.url
        if (uri.scheme == "https" && uri.host == host && uri.port == -1 && request.method == "GET") {
            if (request.isForMainFrame && uri.path == "/index.html") {
                return response("text/html", document.markupBytes)
            }
            if (!request.isForMainFrame) {
                val asset = resolveAsset(document.resources, uri.path, uri.lastPathSegment)
                if (asset != null) return response(asset.mime, asset.bytes)
                val path = uri.path?.trimStart('/')
                if (path != null && path in document.omittedFiles) {
                    // Omitted images reserve their layout box without a broken-image icon.
                    if (HtmlDocument.assetMime(path)?.startsWith("image/") == true) {
                        return response("image/svg+xml", EMPTY_IMAGE)
                    }
                    return blockedResponse("Skipped")
                }
                if (uri.lastPathSegment != "favicon.ico") {
                    if (missing.compareAndSet(false, true)) {
                        mainHandler.post { onMissingAsset() }
                    }
                }
            }
            return blockedResponse("Offline")
        }

        val scheme = uri.scheme?.lowercase()
        val reqHost = uri.host?.trimEnd('.')?.lowercase().orEmpty()
        if (!request.isForMainFrame && (scheme == "https" || scheme == "http") && reqHost.isNotEmpty() && reqHost != host) {
            if (allowNetwork && scheme == "https") {
                // Validate host/IP on WebView's IO thread with a bounded short-TTL cache to avoid repeated DNS lookups.
                val targetAuthority = uri.encodedAuthority
                val isPublic = !targetAuthority.isNullOrEmpty() && isPublicAuthorityCached(targetAuthority)
                if (isPublic) return null
                return blockedResponse("Blocked")
            }
            recordBlockedExternal(uri)
        }
        return blockedResponse("Offline")
    }

    private fun blockedResponse(reason: String) =
        WebResourceResponse("text/plain", "UTF-8", 403, reason, emptyMap(), ByteArrayInputStream(ByteArray(0)))

    private fun recordBlockedExternal(uri: android.net.Uri) {
        val scheme = uri.scheme?.lowercase()
        val reqHost = uri.host?.trimEnd('.')?.lowercase().orEmpty()
        if ((scheme != "https" && scheme != "http") || reqHost.isEmpty() || reqHost == host) return
        if (!allowNetwork) {
            val newlyAdded = blockedHostsSet.add(reqHost)
            if (scheme == "http") blockedInsecure.set(true)
            if (newlyAdded) mainHandler.post { onNetworkBlocked(reqHost) }
        } else if (scheme == "http") {
            blockedInsecure.set(true)
            mainHandler.post { onNetworkBlocked(reqHost) }
        }
    }

    private fun contentPolicy(): String = when {
        allowNetwork && blockPageScriptsViaCsp -> CONTENT_POLICY_ONLINE_NO_SCRIPTS
        allowNetwork -> CONTENT_POLICY_ONLINE
        blockPageScriptsViaCsp -> CONTENT_POLICY_NO_SCRIPTS
        else -> CONTENT_POLICY
    }

    private fun response(mime: String, bytes: ByteArray) = WebResourceResponse(
        mime, if (mime.startsWith("text/")) "UTF-8" else null,
        200, "OK", mapOf(
            "Content-Security-Policy" to contentPolicy(),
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
        } else {
            // Chromium enforces blockNetworkLoads=true before shouldInterceptRequest,
            // so record blocked external subresources here too.
            recordBlockedExternal(request.url)
        }
    }

    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        failed = true
        gone = true
        onFailure("The HTML renderer stopped. Try reopening the document.")
        return true
    }

    fun teardown(view: WebView) {
        mainHandler.removeCallbacksAndMessages(null)
        if (!gone) {
            view.stopLoading()
        }
        view.setDownloadListener(null)
        view.setOnLongClickListener(null)
        view.setFindListener(null)
        view.setOnScrollChangeListener(null)
        view.webChromeClient = null
        view.webViewClient = TEARDOWN_CLIENT
    }

    companion object {
        private val EMPTY_IMAGE = """<svg xmlns="http://www.w3.org/2000/svg" width="1" height="1"/>""".toByteArray()
        private val TEARDOWN_CLIENT = object : WebViewClient() {
            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean = true
        }
        private const val HOST_CACHE_MAX = 128
        private const val HOST_CACHE_ALLOW_TTL_MS = 60_000L
        private const val HOST_CACHE_DENY_TTL_MS = 15_000L
        private val hostCacheLock = Any()
        private val hostCache = object : LinkedHashMap<String, Pair<Boolean, Long>>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Boolean, Long>>?): Boolean =
                size > HOST_CACHE_MAX
        }

        internal fun isPublicAuthorityCached(encodedAuthority: String): Boolean {
            val key = encodedAuthority.trimEnd('.').lowercase()
            val now = android.os.SystemClock.elapsedRealtime()
            synchronized(hostCacheLock) {
                hostCache[key]?.let { (allowed, expiresAt) ->
                    if (now < expiresAt) return allowed
                    hostCache.remove(key)
                }
            }
            val allowed = runCatching {
                HtmlToPdfConverter.validatePublicWebUrl("https://$key/")
            }.isSuccess
            val ttl = if (allowed) HOST_CACHE_ALLOW_TTL_MS else HOST_CACHE_DENY_TTL_MS
            synchronized(hostCacheLock) {
                hostCache[key] = allowed to (now + ttl)
            }
            return allowed
        }
        const val CONTENT_POLICY = "default-src 'none'; base-uri 'none'; form-action 'none'; frame-src 'none'; " +
            "object-src 'none'; worker-src 'none'; script-src 'self' 'unsafe-inline' blob: data:; " +
            "style-src 'self' 'unsafe-inline' data:; img-src 'self' data: blob:; font-src 'self' data:; " +
            "connect-src 'self' data: blob:; media-src 'self' data: blob:"

        const val CONTENT_POLICY_NO_SCRIPTS = "default-src 'none'; base-uri 'none'; form-action 'none'; frame-src 'none'; " +
            "object-src 'none'; worker-src 'none'; script-src 'none'; " +
            "style-src 'self' 'unsafe-inline' data:; img-src 'self' data: blob:; font-src 'self' data:; " +
            "connect-src 'self' data: blob:; media-src 'self' data: blob:"

        const val CONTENT_POLICY_ONLINE = "default-src 'none'; base-uri 'none'; form-action 'none'; frame-src https:; " +
            "object-src 'none'; worker-src 'none'; script-src 'self' 'unsafe-inline' blob: data: https:; " +
            "style-src 'self' 'unsafe-inline' data: https:; img-src 'self' data: blob: https:; " +
            "font-src 'self' data: https:; connect-src 'self' data: blob: https: wss:; " +
            "media-src 'self' data: blob: https:"

        const val CONTENT_POLICY_ONLINE_NO_SCRIPTS = "default-src 'none'; base-uri 'none'; form-action 'none'; frame-src https:; " +
            "object-src 'none'; worker-src 'none'; script-src 'none'; " +
            "style-src 'self' 'unsafe-inline' data: https:; img-src 'self' data: blob: https:; " +
            "font-src 'self' data: https:; connect-src 'self' data: blob: https: wss:; " +
            "media-src 'self' data: blob: https:"

        /**
         * Prefer exact relative-path lookup when resource keys preserve directories.
         * Fall back to a flat basename entry only for SAF-picked files that have no directory info,
         * never cross-matching a nested key from a different directory.
         */
        internal fun resolveAsset(
            resources: Map<String, HtmlDocument.Resource>,
            path: String?,
            lastSegment: String?,
        ): HtmlDocument.Resource? {
            val normalized = path?.trimStart('/')?.takeIf { it.isNotEmpty() && !it.contains('\\') }
            if (normalized != null) {
                val segments = normalized.split('/')
                if (segments.any { it.isEmpty() || it == "." || it == ".." }) return null
                resources[normalized]?.let { return it }
            }
            val base = lastSegment?.takeIf { it.isNotEmpty() && '/' !in it && '\\' !in it && it != "." && it != ".." }
                ?: return null
            return resources[base]?.takeIf { it.flat }
        }
    }
}
