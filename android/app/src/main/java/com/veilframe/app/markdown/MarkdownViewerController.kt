package com.veilframe.app.markdown

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.print.PrintAttributes
import android.print.PrintManager
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.Toast
import com.veilframe.app.ui.compose.components.VfDialogOption
import com.veilframe.app.ui.compose.components.showVfChoiceDialog
import com.veilframe.app.ui.compose.components.showVfConfirmDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.google.android.material.color.MaterialColors
import com.veilframe.app.R
import com.veilframe.app.storage.SafStorageManager
import com.veilframe.app.ui.compose.markdown.MarkdownViewerCallbacks
import com.veilframe.app.ui.compose.markdown.MarkdownViewerComposeScreen
import com.veilframe.app.ui.compose.markdown.MarkdownViewerUiState
import com.veilframe.app.ui.compose.theme.VeilFrameExpressiveTheme
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray

/**
 * Controller managing the offline Markdown viewer & live Compose editor:
 * - State machine: IDLE -> LOADING_VIEWER -> VIEWER_READY -> RENDERING -> (MERMAID_*) -> RENDERED
 * - Only RENDERED hides the loading indicator
 * - Watchdog distinguishes init vs rendering vs mermaid timeouts
 * - Hardened offline WebView kept hot inside Compose `AndroidView` `FrameLayout`
 * - Atomic save, Save As (MD/PDF/DOCX), dirty-state Back guard, and Compose TOC sheet
 */
class MarkdownViewerController(
    private val activity: AppCompatActivity,
    private val composeView: ComposeView,
    private val onNavigateBack: () -> Unit,
    private val onOpenMarkdownFileRequest: () -> Unit = {},
    private val onSaveAsMarkdownRequest: (suggestedName: String, content: String) -> Unit = { _, _ -> },
) : MarkdownRenderer {

    companion object {
        private const val TAG = "VeilFrame.MdController"
        private const val VIEWER_URL = "https://appassets.androidplatform.net/assets/markdown/viewer.html"
        private const val WATCHDOG_CHECK_INTERVAL_MS = 1000L
        private const val MAX_INIT_TIMEOUT_MS = 5000L
        private const val MAX_RENDER_TIMEOUT_MS = 8000L
        private const val MAX_MERMAID_TIMEOUT_MS = 12000L

        internal fun ensureMarkdownFileName(rawTitle: String): String {
            val rawSafe = rawTitle.replace(Regex("[<>:\"|?*]"), "_")
            val leaf = SafStorageManager.sanitizeLeafFilename(rawSafe, "document.md")
            val ext = leaf.substringAfterLast('.', "").lowercase(java.util.Locale.US)
            return if (ext in setOf("md", "markdown", "mdown", "mkdn", "txt")) leaf else "$leaf.md"
        }
    }

    private val state = MarkdownViewerState()
    private var webSurface: FrameLayout? = null
    private var webView: WebView? = null
    private var released = false
    private val documentEpoch = MarkdownDocumentEpoch()
    val saveGeneration: Long get() = documentEpoch.current
    private var documentReady = false
    private var directSaveActive = false
    private var pendingSaveAsGeneration: Long? = null
    private val resourceResolver = MarkdownResourceResolver(activity)
    private var isPageLoaded = false
    private var pendingRenderTask: (() -> Unit)? = null
    private val scrollPositions = ConcurrentHashMap<String, Int>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var watchdogStartTime: Long = 0L
    private var watchdogRunnable: Runnable? = null
    private var hasPromptedNetworkAccess = false
    private var networkAccessConsent = false
    private var editorFieldValue = TextFieldValue("")
    private var uiState by mutableStateOf(MarkdownViewerUiState())

    val currentDocumentUri: Uri? get() = state.documentUri
    val currentDocumentFile: File? get() = state.documentFile

    private fun saving(): Boolean = directSaveActive || pendingSaveAsGeneration != null

    fun beginSaveAs(generation: Long, content: String): Boolean {
        if (saving() || !isCurrentSave(generation, content)) return false
        pendingSaveAsGeneration = generation
        return true
    }

    fun finishSaveAs(generation: Long) {
        if (pendingSaveAsGeneration == generation) pendingSaveAsGeneration = null
    }

    private fun beginDocument(ready: Boolean): Long {
        pendingRenderTask = null
        resourceResolver.setDocumentBase(null)
        hasPromptedNetworkAccess = false
        networkAccessConsent = false
        webView?.settings?.let { MarkdownSecurityPolicy.setNetworkAccessEnabled(it, false) }
        documentReady = ready
        state.isEditMode = false
        if (!ready) {
            state.rawMarkdown = ""
            editorFieldValue = TextFieldValue("")
        }
        syncUiState(errorDetails = null, showToc = false)
        return documentEpoch.advance()
    }

    private fun visibleContent(): String =
        if (state.isEditMode) editorFieldValue.text else state.rawMarkdown

    private fun isCurrentSave(generation: Long, content: String): Boolean =
        documentReady && documentEpoch.matches(generation) && visibleContent() == content

    private fun syncUiState(
        isLoading: Boolean = uiState.isLoading,
        errorDetails: String? = uiState.errorDetails,
        showToc: Boolean = uiState.showTocSheet,
        searchCountLabel: String = uiState.searchCountLabel,
    ) {
        uiState = MarkdownViewerUiState(
            title = state.documentTitle,
            isEditMode = state.isEditMode,
            isLoading = isLoading,
            isSearchActive = state.isSearchActive,
            searchQuery = state.searchQuery,
            searchCountLabel = searchCountLabel,
            errorDetails = errorDetails,
            editorValue = editorFieldValue,
            tocItems = state.tableOfContents,
            showTocSheet = showToc,
            readingWidthIsFull = state.readingWidth == ReadingWidth.FULL,
            themeIsDark = state.theme == MarkdownTheme.DARK,
            internetEnabled = networkAccessConsent,
        )
    }

    fun init() {
        state.lifecycleState = ViewerLifecycleState.LOADING_VIEWER
        val callbacks = MarkdownViewerCallbacks(
            onBack = ::handleBackAction,
            onOpenToc = ::openTableOfContents,
            onDismissToc = { syncUiState(showToc = false) },
            onSelectTocItem = { item ->
                scrollToHeading(item.id)
                syncUiState(showToc = false)
            },
            onOpenSearch = { toggleSearch(true) },
            onCloseSearch = { toggleSearch(false) },
            onSearchQueryChange = { query ->
                state.searchQuery = query
                syncUiState()
                find(query)
            },
            onSearchPrev = ::findPrevious,
            onSearchNext = ::findNext,
            onSwitchToPreview = ::switchToPreviewMode,
            onSwitchToWrite = ::switchToWriteMode,
            onEditorValueChange = { next ->
                val textChanged = next.text != editorFieldValue.text
                editorFieldValue = next
                if (textChanged && state.isEditMode) {
                    state.isModified = true
                }
                syncUiState()
            },
            onSaveAs = ::showExportAsDialog,
            onRetry = ::reload,
            onNewDocument = { confirmDocumentReplacement { createNewDocument() } },
            onOpenFile = { confirmDocumentReplacement(onOpenMarkdownFileRequest) },
            onSaveDocument = { saveCurrentDocument() },
            onToggleWidth = {
                setReadingWidth(
                    if (state.readingWidth == ReadingWidth.COMFORTABLE) ReadingWidth.FULL else ReadingWidth.COMFORTABLE,
                )
            },
            onFontSize = ::showFontSizeDialog,
            onToggleTheme = {
                setTheme(if (state.theme == MarkdownTheme.DARK) MarkdownTheme.LIGHT else MarkdownTheme.DARK)
            },
            onCopyRaw = ::copyRawMarkdown,
            onShare = ::shareDocument,
            onOpenWith = ::openWithExternalApp,
            onToggleInternet = {
                if (networkAccessConsent) {
                    networkAccessConsent = false
                    webView?.settings?.let { MarkdownSecurityPolicy.setNetworkAccessEnabled(it, false) }
                    syncUiState()
                    Toast.makeText(activity, "Internet access disabled (Offline mode)", Toast.LENGTH_SHORT).show()
                } else {
                    enableInternetAccess()
                }
            },
            onReload = ::reload,
            onWebSurfaceReady = { container ->
                webSurface = container
                if (!released && webView == null) {
                    setupWebView()
                }
            },
        )
        composeView.apply {
            isSaveFromParentEnabled = false
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                VeilFrameExpressiveTheme(context = activity) {
                    MarkdownViewerComposeScreen(state = uiState, cb = callbacks)
                }
            }
        }
    }

    @SuppressLint("JavascriptInterface")
    private fun setupWebView() {
        val surface = webSurface ?: return
        if (released || webView != null) return
        Log.d(TAG, "[MARKDOWN] Viewer initializing")
        val instance = WebView(activity).apply {
            id = R.id.wvMarkdown
            isSaveEnabled = false
            setBackgroundColor(
                MaterialColors.getColor(
                    activity,
                    android.R.attr.colorBackground,
                    activity.getColor(R.color.vf_bg_dark),
                ),
            )
        }
        webView = instance
        surface.removeAllViews()
        surface.addView(
            instance,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        state.lifecycleState = ViewerLifecycleState.LOADING_VIEWER
        MarkdownSecurityPolicy.configureWebSettings(instance.settings)
        MarkdownSecurityPolicy.setNetworkAccessEnabled(instance.settings, networkAccessConsent)

        instance.webViewClient = MarkdownWebViewClient(
            context = activity,
            resourceResolver = resourceResolver,
            onPageFinishedDiagnostic = { url ->
                Log.d(TAG, "[MARKDOWN] onPageFinished diagnostic callback: $url")
            },
            onRenderProcessGoneCallback = { detail ->
                if (webView === instance && !released) {
                    stopWatchdog()
                    isPageLoaded = false
                    pendingRenderTask = null
                    webView = null
                    webSurface?.removeView(instance)
                    instance.destroy()
                    state.lifecycleState = ViewerLifecycleState.ERROR
                    val msg = if (state.isEditMode) null else {
                        "Viewer renderer stopped (didCrash=${detail?.didCrash() ?: false}). Tap Retry to reload."
                    }
                    syncUiState(isLoading = false, errorDetails = msg)
                }
            },
        )

        instance.addJavascriptInterface(object {
            @JavascriptInterface
            fun onViewerReady() {
                activity.runOnUiThread {
                    if (released || webView !== instance) return@runOnUiThread
                    Log.d(TAG, "[MARKDOWN] Viewer ready (JS onViewerReady signal)")
                    isPageLoaded = true
                    state.lifecycleState = ViewerLifecycleState.VIEWER_READY
                    syncUiState(errorDetails = null)
                    setTheme(state.theme)
                    setTextScale(state.textScale)
                    setReadingWidth(state.readingWidth)
                    pendingRenderTask?.invoke()
                    pendingRenderTask = null
                }
            }

            @JavascriptInterface
            fun onStageChanged(stage: String) {
                activity.runOnUiThread {
                    if (released || webView !== instance) return@runOnUiThread
                    when (stage) {
                        "RENDERING" -> state.lifecycleState = ViewerLifecycleState.RENDERING
                        "MERMAID_LOADING" -> state.lifecycleState = ViewerLifecycleState.MERMAID_LOADING
                        "MERMAID_RENDERING" -> state.lifecycleState = ViewerLifecycleState.MERMAID_RENDERING
                    }
                }
            }

            @JavascriptInterface
            fun onTableOfContents(json: String) {
                activity.runOnUiThread {
                    if (released || webView !== instance) return@runOnUiThread
                    parseTocJson(json)
                    syncUiState()
                }
            }

            @JavascriptInterface
            fun onRenderFinished() {
                activity.runOnUiThread {
                    if (released || webView !== instance) return@runOnUiThread
                    stopWatchdog()
                    state.lifecycleState = ViewerLifecycleState.RENDERED
                    syncUiState(isLoading = false, errorDetails = null)
                    val key = getDocumentKey()
                    val savedY = scrollPositions[key] ?: state.scrollPosition
                    if (savedY > 0) setScrollPosition(savedY)
                }
            }

            @JavascriptInterface
            fun onRenderError(stage: String, error: String) {
                activity.runOnUiThread {
                    if (released || webView !== instance) return@runOnUiThread
                    Log.e(TAG, "[MARKDOWN] Render error in $stage: $error")
                    stopWatchdog()
                    state.lifecycleState = ViewerLifecycleState.ERROR
                    syncUiState(isLoading = false, errorDetails = "[$stage] $error")
                }
            }

            @JavascriptInterface
            fun onScrollPositionChanged(scrollPos: Int, docHeight: Int) {
                activity.runOnUiThread {
                    if (released || webView !== instance) return@runOnUiThread
                    scrollPositions[getDocumentKey()] = scrollPos
                    state.scrollPosition = scrollPos
                }
            }

            @JavascriptInterface
            fun onSearchMatchChanged(current: Int, total: Int) {
                activity.runOnUiThread {
                    if (released || webView !== instance) return@runOnUiThread
                    state.currentMatchIndex = current
                    state.totalMatches = total
                    val label = when {
                        total > 0 -> "$current / $total"
                        state.searchQuery.isNotEmpty() -> "0 / 0"
                        else -> ""
                    }
                    syncUiState(searchCountLabel = label)
                }
            }
        }, "VeilFrameBridge")

        syncUiState(isLoading = true)
        instance.loadUrl(VIEWER_URL)
        startWatchdog()
    }

    fun switchToPreviewMode() {
        if (state.isEditMode) {
            val edited = editorFieldValue.text
            state.rawMarkdown = edited
            state.isEditMode = false
            syncUiState(errorDetails = null)
            loadMarkdown(edited, state.documentUri, getDocumentKey())
            return
        }
        state.isEditMode = false
        syncUiState(errorDetails = null)
    }

    fun switchToWriteMode() {
        if (state.isEditMode) return
        if (!documentReady) {
            Toast.makeText(activity, "Open a readable document first", Toast.LENGTH_SHORT).show()
            return
        }
        val text = state.rawMarkdown
        editorFieldValue = TextFieldValue(text = text, selection = TextRange(text.length))
        state.isEditMode = true
        syncUiState(errorDetails = null)
    }

    internal fun snapshotDraft(): MarkdownDraft? = if (!documentReady) null else MarkdownDraft(
        state.documentUri,
        state.documentFile,
        state.documentTitle,
        visibleContent(),
        state.isEditMode,
        state.isModified,
        editorFieldValue.selection.start,
        editorFieldValue.selection.end,
    )

    internal fun setEditorContentForTest(text: String, selectionStart: Int, selectionEnd: Int) {
        val s = selectionStart.coerceIn(0, text.length)
        val e = selectionEnd.coerceIn(0, text.length)
        editorFieldValue = TextFieldValue(text = text, selection = TextRange(s, e))
        if (state.isEditMode) {
            state.rawMarkdown = text
            state.isModified = true
        }
        syncUiState()
    }

    internal fun restoreDraft(draft: MarkdownDraft) {
        beginDocument(true)
        state.documentUri = draft.uri
        state.documentFile = draft.file
        state.documentTitle = draft.title
        state.rawMarkdown = draft.content
        state.isModified = draft.modified
        val start = draft.selectionStart.coerceIn(0, draft.content.length)
        val end = draft.selectionEnd.coerceIn(0, draft.content.length)
        editorFieldValue = TextFieldValue(
            text = draft.content,
            selection = TextRange(minOf(start, end), maxOf(start, end)),
        )
        state.isEditMode = draft.editing
        if (!draft.editing) {
            loadMarkdown(draft.content, draft.uri, getDocumentKey())
        }
        state.isModified = draft.modified
        syncUiState(isLoading = false, errorDetails = null)
    }

    fun createNewDocument() {
        beginDocument(true)
        state.documentUri = null
        state.documentFile = null
        state.documentTitle = "Untitled.md"
        val starter = "# New Document\n\nWrite your Markdown content here...\n"
        state.rawMarkdown = starter
        state.isModified = true
        editorFieldValue = TextFieldValue(text = starter, selection = TextRange(starter.length))
        state.isEditMode = true
        syncUiState(isLoading = false, errorDetails = null)
        Toast.makeText(activity, "New Markdown document created", Toast.LENGTH_SHORT).show()
    }

    fun saveCurrentDocument(onSaved: () -> Unit = {}) {
        if (!documentReady || saving()) {
            Toast.makeText(activity, "Document not ready or save in progress", Toast.LENGTH_SHORT).show()
            return
        }
        val content = visibleContent()
        val generation = saveGeneration
        val local = state.documentFile?.takeIf { it.canWrite() }
        val uri = state.documentUri?.takeIf { it.scheme == "content" }
        if (local == null && uri == null) {
            saveAsDocument()
            return
        }
        directSaveActive = true
        activity.lifecycleScope.launch {
            try {
                val saved = withContext(Dispatchers.IO) {
                    val bytes = content.toByteArray(Charsets.UTF_8)
                    if (local != null) {
                        val cc = currentCoroutineContext()
                        MarkdownAtomicSave.write(local, bytes) { cc.ensureActive() }
                        true
                    } else {
                        SafStorageManager(activity).copyBytesToUriVerified(bytes, requireNotNull(uri), allowEmpty = true)
                    }
                }
                if (!saved) {
                    Toast.makeText(activity, "Save could not be verified; use Save As to a new destination", Toast.LENGTH_LONG).show()
                    return@launch
                }
                if (isCurrentSave(generation, content)) {
                    state.rawMarkdown = content
                    state.isModified = false
                    Toast.makeText(activity, "Saved document", Toast.LENGTH_SHORT).show()
                    onSaved()
                } else {
                    Toast.makeText(activity, "Earlier document version saved; current edits retained", Toast.LENGTH_LONG).show()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Log.w(TAG, "Document save failed", e)
                Toast.makeText(activity, "Save failed; current edits retained", Toast.LENGTH_LONG).show()
            } finally {
                directSaveActive = false
            }
        }
    }

    fun saveAsDocument() {
        if (!documentReady || saving()) {
            Toast.makeText(activity, "Document not ready or save in progress", Toast.LENGTH_SHORT).show()
            return
        }
        val content = visibleContent().also { if (state.isEditMode) state.rawMarkdown = it }
        val suggestedName = if (
            state.documentTitle.endsWith(".md", ignoreCase = true) ||
            state.documentTitle.endsWith(".markdown", ignoreCase = true)
        ) state.documentTitle else "${state.documentTitle}.md"
        onSaveAsMarkdownRequest(suggestedName, content)
    }

    fun onDocumentSavedAs(newUri: Uri, newName: String, generation: Long, content: String) {
        if (!isCurrentSave(generation, content)) {
            Toast.makeText(activity, "Earlier document version saved; current edits retained", Toast.LENGTH_LONG).show()
            return
        }
        documentEpoch.advance()
        state.rawMarkdown = content
        state.documentUri = newUri
        resourceResolver.setDocumentBase(newUri.toString())
        state.documentFile = null
        state.documentTitle = newName
        state.isModified = false
        syncUiState()
        Toast.makeText(activity, "Saved as $newName", Toast.LENGTH_SHORT).show()
    }

    fun isSearchActive(): Boolean = state.isSearchActive
    fun isModified(): Boolean = state.isModified

    fun handleBackPressed(): Boolean {
        if (uiState.showTocSheet) {
            syncUiState(showToc = false)
            return true
        }
        if (state.isSearchActive) {
            toggleSearch(false)
            return true
        }
        if (state.isModified) {
            showVfConfirmDialog(
                activity = activity,
                title = "Unsaved changes",
                message = "You have unsaved changes in '${state.documentTitle}'. Save before leaving?",
                confirmLabel = "Save",
                cancelLabel = "Discard",
                neutralLabel = "Cancel",
                onCancel = {
                    state.isModified = false
                    onNavigateBack()
                },
                onConfirm = { saveCurrentDocument { onNavigateBack() } },
            )
            return true
        }
        return false
    }

    private fun handleBackAction() {
        if (!handleBackPressed()) onNavigateBack()
    }

    fun loadMarkdown(uri: Uri, title: String? = null) = openDocument(uri, title)

    fun loadMarkdown(file: File, title: String? = null) {
        openDocument(file)
        if (title != null) {
            state.documentTitle = title
            syncUiState()
        }
    }

    fun openDocument(uri: Uri, title: String? = null) {
        val generation = beginDocument(false)
        val resolvedTitle = title ?: uri.lastPathSegment?.substringAfterLast('/') ?: "Document.md"
        state.documentUri = uri
        state.documentFile = null
        state.documentTitle = resolvedTitle
        state.isModified = false
        syncUiState(isLoading = true, errorDetails = null)

        activity.lifecycleScope.launch(Dispatchers.IO) {
            val content = try {
                activity.contentResolver.openInputStream(uri)?.use { stream ->
                    val cc = currentCoroutineContext()
                    MarkdownTextInput.read(stream) { cc.ensureActive() }
                } ?: throw IOException("Provider returned no input stream")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Log.e(TAG, "Failed to read document from URI: ${e.message}", e)
                null
            }

            withContext(Dispatchers.Main) {
                if (!documentEpoch.matches(generation)) return@withContext
                if (content == null) {
                    syncUiState(isLoading = false, errorDetails = "Could not open this document.")
                    return@withContext
                }
                documentReady = true
                state.rawMarkdown = content
                editorFieldValue = TextFieldValue(content)
                state.isEditMode = false
                syncUiState(errorDetails = null)
                loadMarkdown(content, uri, uri.toString())
            }
        }
    }

    fun openDocument(file: File) {
        val generation = beginDocument(false)
        state.documentFile = file
        state.documentUri = Uri.fromFile(file)
        state.documentTitle = file.name
        state.isModified = false
        syncUiState(isLoading = true, errorDetails = null)

        activity.lifecycleScope.launch(Dispatchers.IO) {
            val content = try {
                val cc = currentCoroutineContext()
                file.inputStream().use { MarkdownTextInput.read(it) { cc.ensureActive() } }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Log.e(TAG, "Failed to read document from File: ${e.message}", e)
                null
            }

            withContext(Dispatchers.Main) {
                if (!documentEpoch.matches(generation)) return@withContext
                if (content == null) {
                    syncUiState(isLoading = false, errorDetails = "Could not read file.")
                    return@withContext
                }
                documentReady = true
                state.rawMarkdown = content
                editorFieldValue = TextFieldValue(content)
                state.isEditMode = false
                syncUiState(errorDetails = null)
                loadMarkdown(content, Uri.fromFile(file), file.absolutePath)
            }
        }
    }

    fun openMarkdownContent(content: String, title: String, baseUri: Uri? = null) {
        beginDocument(true)
        state.documentFile = null
        state.documentUri = baseUri
        state.documentTitle = title
        state.rawMarkdown = content
        state.isModified = false
        editorFieldValue = TextFieldValue(content)
        state.isEditMode = false
        syncUiState(errorDetails = null)
        loadMarkdown(content, baseUri, title)
    }

    override fun loadMarkdown(content: String, baseUri: Uri?, documentId: String?) {
        if (released) return
        if (webView == null) setupWebView()
        state.rawMarkdown = content
        resourceResolver.setDocumentBase(baseUri?.toString())
        checkAndPromptRemoteContent(content)
        val sanitized = MarkdownSecurityPolicy.sanitizeMarkdown(content)
        val safeBaseUri = baseUri?.toString() ?: ""

        val generation = documentEpoch.current
        val execute: () -> Unit = execute@{
            if (!documentEpoch.matches(generation)) return@execute
            state.lifecycleState = ViewerLifecycleState.RENDERING
            syncUiState(isLoading = true, errorDetails = null)
            startWatchdog()
            val js = "window.VeilFrameMarkdown.render('${escapeJsString(sanitized)}', '${escapeJsString(safeBaseUri)}');"
            webView?.evaluateJavascript(js, null)
        }

        if (isPageLoaded) execute() else pendingRenderTask = execute
    }

    private fun startWatchdog() {
        stopWatchdog()
        watchdogStartTime = System.currentTimeMillis()
        watchdogRunnable = object : Runnable {
            override fun run() {
                val elapsed = System.currentTimeMillis() - watchdogStartTime
                val currentState = state.lifecycleState
                val timedOut = when (currentState) {
                    ViewerLifecycleState.LOADING_VIEWER -> elapsed > MAX_INIT_TIMEOUT_MS
                    ViewerLifecycleState.RENDERING -> elapsed > MAX_RENDER_TIMEOUT_MS
                    ViewerLifecycleState.MERMAID_LOADING, ViewerLifecycleState.MERMAID_RENDERING -> elapsed > MAX_MERMAID_TIMEOUT_MS
                    else -> false
                }
                if (timedOut && currentState != ViewerLifecycleState.RENDERED && currentState != ViewerLifecycleState.ERROR) {
                    val stageName = when (currentState) {
                        ViewerLifecycleState.LOADING_VIEWER -> "Viewer Initialization"
                        ViewerLifecycleState.RENDERING -> "Markdown Rendering"
                        ViewerLifecycleState.MERMAID_LOADING -> "Mermaid Loading"
                        ViewerLifecycleState.MERMAID_RENDERING -> "Mermaid Rendering"
                        else -> "Processing"
                    }
                    val instance = webView ?: return
                    val generation = documentEpoch.current
                    instance.evaluateJavascript("window.VeilFrameMarkdown ? window.VeilFrameMarkdown.getDiagnostics() : '{}'") { diag ->
                        if (released || webView !== instance || !documentEpoch.matches(generation)) return@evaluateJavascript
                        Log.w(TAG, "[MARKDOWN] Watchdog timeout in stage $stageName: $diag")
                        state.lifecycleState = ViewerLifecycleState.ERROR
                        syncUiState(isLoading = false, errorDetails = "$stageName took longer than expected. Diagnostics: $diag")
                    }
                    return
                }
                if (currentState != ViewerLifecycleState.RENDERED && currentState != ViewerLifecycleState.ERROR) {
                    mainHandler.postDelayed(this, WATCHDOG_CHECK_INTERVAL_MS)
                }
            }
        }
        mainHandler.postDelayed(watchdogRunnable!!, WATCHDOG_CHECK_INTERVAL_MS)
    }

    private fun stopWatchdog() {
        watchdogRunnable?.let { mainHandler.removeCallbacks(it) }
        watchdogRunnable = null
    }

    override fun reload() {
        if (documentReady) {
            loadMarkdown(visibleContent(), state.documentUri, getDocumentKey())
        } else {
            val file = state.documentFile
            val uri = state.documentUri
            when {
                file != null -> openDocument(file)
                uri != null -> openDocument(uri, state.documentTitle)
                else -> Toast.makeText(activity, "No document to reopen", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun clear() {
        if (released) return
        beginDocument(false)
        stopWatchdog()
        state.lifecycleState = ViewerLifecycleState.IDLE
        state.documentUri = null
        state.documentFile = null
        state.isModified = false
        state.rawMarkdown = ""
        state.tableOfContents = emptyList()
        syncUiState(isLoading = false, errorDetails = null, showToc = false)
        webView?.evaluateJavascript("window.VeilFrameMarkdown ? window.VeilFrameMarkdown.render('', '') : null;", null)
    }

    fun release() {
        if (released) return
        released = true
        documentEpoch.advance()
        documentReady = false
        pendingRenderTask = null
        resourceResolver.setDocumentBase(null)
        stopWatchdog()
        mainHandler.removeCallbacksAndMessages(null)
        val instance = webView
        webView = null
        isPageLoaded = false
        if (instance != null) {
            webSurface?.removeView(instance)
            instance.removeJavascriptInterface("VeilFrameBridge")
            instance.stopLoading()
            instance.destroy()
        }
        webSurface = null
        state.rawMarkdown = ""
        state.documentUri = null
        state.documentFile = null
        state.tableOfContents = emptyList()
        scrollPositions.clear()
    }

    override fun setTheme(theme: MarkdownTheme) {
        state.theme = theme
        syncUiState()
        webView?.evaluateJavascript("window.VeilFrameMarkdown ? window.VeilFrameMarkdown.setTheme('${theme.jsValue}') : null;", null)
    }

    override fun setTextScale(scale: Float) {
        state.textScale = scale.coerceIn(0.75f, 2.0f)
        webView?.evaluateJavascript("window.VeilFrameMarkdown ? window.VeilFrameMarkdown.setTextScale(${state.textScale}) : null;", null)
    }

    override fun setReadingWidth(width: ReadingWidth) {
        state.readingWidth = width
        syncUiState()
        webView?.evaluateJavascript("window.VeilFrameMarkdown ? window.VeilFrameMarkdown.setReadingWidth('${width.jsValue}') : null;", null)
    }

    override fun scrollToHeading(id: String) {
        webView?.evaluateJavascript("window.VeilFrameMarkdown ? window.VeilFrameMarkdown.scrollToHeading('${escapeJsString(id)}') : null;", null)
    }

    override fun find(query: String) {
        webView?.evaluateJavascript("window.VeilFrameMarkdown ? window.VeilFrameMarkdown.find('${escapeJsString(query)}') : 0;", null)
    }

    override fun findNext() {
        webView?.evaluateJavascript("window.VeilFrameMarkdown ? window.VeilFrameMarkdown.findNext() : null;", null)
    }

    override fun findPrevious() {
        webView?.evaluateJavascript("window.VeilFrameMarkdown ? window.VeilFrameMarkdown.findPrevious() : null;", null)
    }

    override fun clearFind() {
        webView?.evaluateJavascript("window.VeilFrameMarkdown ? window.VeilFrameMarkdown.clearFind() : null;", null)
    }

    override fun getScrollPosition(callback: (Int) -> Unit) {
        val instance = webView ?: run { callback(0); return }
        val generation = documentEpoch.current
        instance.evaluateJavascript("window.VeilFrameMarkdown ? window.VeilFrameMarkdown.getScrollY() : 0;") { res ->
            if (!released && webView === instance && documentEpoch.matches(generation)) {
                callback(res?.toIntOrNull() ?: 0)
            }
        }
    }

    override fun setScrollPosition(position: Int) {
        webView?.evaluateJavascript("window.VeilFrameMarkdown ? window.VeilFrameMarkdown.setScrollY($position) : null;", null)
    }

    private fun toggleSearch(show: Boolean) {
        state.isSearchActive = show
        if (show) {
            syncUiState()
            if (state.searchQuery.isNotEmpty()) find(state.searchQuery)
        } else {
            clearFind()
            state.searchQuery = ""
            syncUiState(searchCountLabel = "")
        }
    }

    private fun openTableOfContents() {
        if (state.tableOfContents.isEmpty()) {
            Toast.makeText(activity, "No headings found in document", Toast.LENGTH_SHORT).show()
            return
        }
        syncUiState(showToc = true)
    }

    private fun confirmDocumentReplacement(action: () -> Unit) {
        if (saving()) {
            Toast.makeText(activity, "Save in progress", Toast.LENGTH_SHORT).show()
            return
        }
        if (!state.isModified) {
            action()
            return
        }
        showVfConfirmDialog(
            activity = activity,
            title = "Unsaved changes",
            message = "Discard current edits before opening another document?",
            confirmLabel = "Discard",
            isDestructive = true,
            onConfirm = action,
        )
    }

    private fun checkAndPromptRemoteContent(content: String) {
        if (!hasPromptedNetworkAccess && !networkAccessConsent && MarkdownSecurityPolicy.hasRemoteImageResources(content)) {
            hasPromptedNetworkAccess = true
            val generation = documentEpoch.current
            showVfConfirmDialog(
                activity = activity,
                title = "Load remote images?",
                message = "This document references external web images or badges. VeilFrame keeps documents offline by default. Allow internet access for this document?",
                confirmLabel = "Allow",
                cancelLabel = "Keep offline",
                onConfirm = {
                    if (documentEpoch.matches(generation) && documentReady) enableInternetAccess()
                },
            )
        }
    }

    private fun enableInternetAccess() {
        networkAccessConsent = true
        webView?.settings?.let { MarkdownSecurityPolicy.setNetworkAccessEnabled(it, true) }
        syncUiState()
        Toast.makeText(activity, "Internet access enabled for remote images", Toast.LENGTH_SHORT).show()
        if (state.rawMarkdown.isNotEmpty()) {
            val sanitized = MarkdownSecurityPolicy.sanitizeMarkdown(state.rawMarkdown)
            val safeBaseUri = state.documentUri?.toString() ?: ""
            webView?.evaluateJavascript(
                "window.VeilFrameMarkdown.render('${escapeJsString(sanitized)}', '${escapeJsString(safeBaseUri)}');",
                null,
            )
        }
    }

    fun showExportAsDialog() {
        showVfChoiceDialog(
            activity = activity,
            title = "Save as",
            options = listOf(
                VfDialogOption("Markdown (.md)", "Source document", onClick = { saveAsDocument() }),
                VfDialogOption("PDF (.pdf)", "Rendered print layout", onClick = { showPdfThemeDialog() }),
                VfDialogOption("Word (.docx)", "Editable Office document", onClick = { exportToDocx() }),
            ),
        )
    }

    fun exportToPdfWithTheme(targetTheme: MarkdownTheme) {
        val instance = webView
        if (released || instance == null || state.isEditMode || !documentReady ||
            state.lifecycleState != ViewerLifecycleState.RENDERED
        ) {
            Toast.makeText(activity, "Open the finished preview before exporting PDF", Toast.LENGTH_SHORT).show()
            return
        }
        val generation = documentEpoch.current
        instance.evaluateJavascript("window.VeilFrameMarkdown.setTheme('${targetTheme.jsValue}');", null)
        mainHandler.postDelayed({
            if (!released && webView === instance && documentEpoch.matches(generation) &&
                !state.isEditMode && state.lifecycleState == ViewerLifecycleState.RENDERED
            ) {
                exportRenderedToPdf()
            }
            mainHandler.postDelayed({
                if (!released && webView === instance) setTheme(state.theme)
            }, 1200L)
        }, 350L)
    }

    fun showPdfThemeDialog() {
        val defaultChoice = if (state.theme == MarkdownTheme.DARK) 0 else 1
        showVfChoiceDialog(
            activity = activity,
            title = "PDF appearance",
            selectedIndex = defaultChoice,
            options = listOf(
                VfDialogOption("Dark theme PDF", "Dark background and light text", onClick = { exportToPdfWithTheme(MarkdownTheme.DARK) }),
                VfDialogOption("Light theme PDF", "White background for printing", onClick = { exportToPdfWithTheme(MarkdownTheme.LIGHT) }),
            ),
        )
    }

    private fun exportRenderedToPdf() {
        try {
            val printManager = activity.getSystemService(Context.PRINT_SERVICE) as? PrintManager
            if (printManager == null) {
                Toast.makeText(activity, "Printing service unavailable on this device", Toast.LENGTH_SHORT).show()
                return
            }
            val jobName = "${state.documentTitle.substringBeforeLast(".")}_Rendered"
            val printAdapter = webView?.createPrintDocumentAdapter(jobName) ?: return
            val printAttributes = PrintAttributes.Builder()
                .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
                .setColorMode(PrintAttributes.COLOR_MODE_COLOR)
                .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
                .build()
            printManager.print(jobName, printAdapter, printAttributes)
        } catch (e: Exception) {
            Log.e(TAG, "Error printing rendered PDF: ${e.message}", e)
            Toast.makeText(activity, "Failed to export PDF: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun exportToDocx() {
        try {
            val content = visibleContent()
            val baseName = SafStorageManager.sanitizeLeafFilename(state.documentTitle.substringBeforeLast("."), "document")
            val docxFileName = "$baseName.docx"
            val tempFile = SafStorageManager.safeStagingChild(activity.cacheDir, docxFileName)
            MarkdownDocxExporter.exportToDocx(content, tempFile, state.documentTitle)
            val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.provider", tempFile)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, docxFileName)
                clipData = ClipData.newUri(activity.contentResolver, docxFileName, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            activity.startActivity(Intent.createChooser(intent, "Share DOCX Document").apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            })
            Toast.makeText(activity, "Exported $docxFileName", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Log.e(TAG, "Error exporting DOCX: ${e.message}", e)
            Toast.makeText(activity, "Failed to export DOCX: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun stageSharedMarkdownFile(content: String): File {
        val shareDir = File(activity.cacheDir, "shared_markdown").apply { mkdirs() }
        val fileName = ensureMarkdownFileName(state.documentTitle)
        return SafStorageManager.safeStagingChild(shareDir, fileName).apply {
            writeText(content, Charsets.UTF_8)
        }
    }

    private fun openWithExternalApp() {
        try {
            val file = stageSharedMarkdownFile(visibleContent())
            val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.provider", file)
            activity.startActivity(
                Intent.createChooser(
                    Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, "text/markdown")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    },
                    "Open With",
                ),
            )
        } catch (e: Exception) {
            Toast.makeText(activity, "Could not open with external app: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showFontSizeDialog() {
        val sizes = arrayOf("Small (85%)", "Normal (100%)", "Large (120%)", "Extra Large (140%)")
        val scales = floatArrayOf(0.85f, 1.0f, 1.20f, 1.40f)
        val currentIndex = when {
            state.textScale <= 0.90f -> 0
            state.textScale <= 1.10f -> 1
            state.textScale <= 1.30f -> 2
            else -> 3
        }
        showVfChoiceDialog(
            activity = activity,
            title = "Text size",
            selectedIndex = currentIndex,
            options = sizes.mapIndexed { idx, label ->
                VfDialogOption(label, onClick = { setTextScale(scales[idx]) })
            },
        )
    }

    private fun copyRawMarkdown() {
        val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Markdown Document", visibleContent()))
        Toast.makeText(activity, "Markdown copied to clipboard", Toast.LENGTH_SHORT).show()
    }

    private fun shareDocument() {
        try {
            val file = stageSharedMarkdownFile(visibleContent())
            val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.provider", file)
            // Use text/plain for ACTION_SEND because Android's MimeTypeMap often lacks text/markdown,
            // which causes OEM share targets to rewrite the attachment extension to .bin.
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_TITLE, file.name)
                putExtra(Intent.EXTRA_SUBJECT, file.name)
                clipData = ClipData.newUri(activity.contentResolver, file.name, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            activity.startActivity(Intent.createChooser(intent, "Share Markdown Document").apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            })
        } catch (e: Exception) {
            Toast.makeText(activity, "Could not share: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun parseTocJson(json: String) {
        try {
            val array = JSONArray(json)
            val list = mutableListOf<TocItem>()
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                list.add(TocItem(obj.optString("id", ""), obj.optString("title", ""), obj.optInt("level", 1)))
            }
            state.tableOfContents = list
        } catch (e: Exception) {
            Log.e(TAG, "Error parsing TOC JSON: ${e.message}", e)
        }
    }

    private fun getDocumentKey(): String =
        state.documentUri?.toString() ?: state.documentFile?.absolutePath ?: state.documentTitle

    private fun escapeJsString(s: String): String =
        s.replace("\\", "\\\\")
            .replace("'", "\\'")
            .replace("\"", "\\\"")
            .replace("\r", "\\r")
            .replace("\n", "\\n")
            .replace("\t", "\\t")
}
