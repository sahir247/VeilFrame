package com.veilframe.app.markdown

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.View
import android.view.inputmethod.EditorInfo
import android.print.PrintAttributes
import android.print.PrintManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.veilframe.app.R
import com.veilframe.app.databinding.DialogMarkdownTocBinding
import com.veilframe.app.databinding.LayoutMarkdownViewerBinding
import com.veilframe.app.storage.SafStorageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File

/**
 * Controller managing the offline Markdown viewer & GitHub-style live editor:
 * - State machine: IDLE -> LOADING_VIEWER -> VIEWER_READY -> RENDERING -> (MERMAID_LOADING -> MERMAID_RENDERING) -> RENDERED
 * - Only RENDERED hides the loading indicator
 * - Watchdog distinguishes viewer initialization vs rendering vs mermaid timeouts
 * - Non-blocking asynchronous Mermaid rendering
 * - Token-based Marked.js 15 API compatibility
 * - Live Markdown Editor with Write / Preview mode switching (renders on tab switch, not keystroke)
 * - In-place overwrite (Save) and SAF export (Save As)
 * - Dirty-state guard on back navigation (Save / Discard / Cancel)
 * - "New MD Maker" to create Markdown documents from scratch
 */
class MarkdownViewerController(
    private val activity: AppCompatActivity,
    private val binding: LayoutMarkdownViewerBinding,
    private val onNavigateBack: () -> Unit,
    private val onOpenMarkdownFileRequest: () -> Unit = {},
    private val onSaveAsMarkdownRequest: (suggestedName: String, content: String) -> Unit = { _, _ -> }
) : MarkdownRenderer {

    companion object {
        private const val TAG = "VeilFrame.MdController"
        private const val VIEWER_URL = "https://appassets.androidplatform.net/assets/markdown/viewer.html"
        private const val WATCHDOG_CHECK_INTERVAL_MS = 1000L
        private const val MAX_INIT_TIMEOUT_MS = 5000L
        private const val MAX_RENDER_TIMEOUT_MS = 8000L
        private const val MAX_MERMAID_TIMEOUT_MS = 12000L
    }

    private val state = MarkdownViewerState()
    private var webView: WebView? = null
    private var released = false
    private val documentEpoch = MarkdownDocumentEpoch()
    val saveGeneration: Long get() = documentEpoch.current
    private var documentReady = false
    private var directSaveActive = false
    private var pendingSaveAsGeneration: Long?=null

    private fun saving(): Boolean=directSaveActive || pendingSaveAsGeneration!=null

    fun beginSaveAs(generation: Long,content: String): Boolean {
        if(saving() || !isCurrentSave(generation,content)) return false
        pendingSaveAsGeneration=generation
        return true
    }

    fun finishSaveAs(generation: Long) {
        if(pendingSaveAsGeneration==generation) pendingSaveAsGeneration=null
    }

    private fun beginDocument(ready: Boolean): Long {
        pendingRenderTask = null
        resourceResolver.setDocumentBase(null)
        hasPromptedNetworkAccess = false
        networkAccessConsent = false
        webView?.settings?.let { MarkdownSecurityPolicy.setNetworkAccessEnabled(it, false) }
        documentReady=ready
        // Programmatic editor updates cannot dirty the new document.
        state.isEditMode=false
        if(!ready) {
            state.rawMarkdown=""
            binding.etMarkdownSource.setText("")
        }
        return documentEpoch.advance()
    }

    private fun visibleContent(): String =
        if(state.isEditMode) binding.etMarkdownSource.text.toString() else state.rawMarkdown

    private fun isCurrentSave(generation: Long, content: String): Boolean =
        documentReady && documentEpoch.matches(generation) && visibleContent()==content
    val currentDocumentUri: Uri? get() = state.documentUri
    val currentDocumentFile: File? get() = state.documentFile
    private val resourceResolver = MarkdownResourceResolver(activity)
    private var isPageLoaded = false
    private var pendingRenderTask: (() -> Unit)? = null
    private val scrollPositions = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var watchdogStartTime: Long = 0L
    private var watchdogRunnable: Runnable? = null
    private var hasPromptedNetworkAccess = false
    private var networkAccessConsent = false

    fun init() {
        // Expressive polish: tactile spring feedback across the viewer chrome.
        com.veilframe.app.ui.motion.VeilFrameInteraction.bindWorkspace(binding.root)

        state.lifecycleState = ViewerLifecycleState.LOADING_VIEWER
        setupWebView()
        setupToolbar()
        setupModeSwitcher()
        setupEditor()
        binding.root.isSaveFromParentEnabled = false
        binding.etMarkdownSource.isSaveEnabled = false
        setupSearch()
        setupErrorView()
    }

    @SuppressLint("JavascriptInterface")
    private fun setupWebView() {
        if (released || webView != null) return
        Log.d(TAG, "[MARKDOWN] Viewer initializing")
        val instance = WebView(activity).apply {
            id = R.id.wvMarkdown
            isSaveEnabled = false
            setBackgroundColor(com.google.android.material.color.MaterialColors.getColor(
                activity, android.R.attr.colorBackground, activity.getColor(R.color.vf_bg_dark)))
        }
        webView = instance
        binding.markdownWebSurface.addView(instance, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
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
                // WebViewClient invokes this on the UI thread. Retire exactly the dead
                // instance before acknowledging recovery; never reuse it for Retry.
                if (webView === instance && !released) {
                    stopWatchdog()
                    isPageLoaded = false
                    pendingRenderTask = null
                    webView = null
                    binding.markdownWebSurface.removeView(instance)
                    instance.destroy()
                    state.lifecycleState = ViewerLifecycleState.ERROR
                    binding.progressMarkdownLoading.visibility = View.GONE
                    binding.layoutMarkdownError.visibility = if (state.isEditMode) View.GONE else View.VISIBLE
                    binding.tvMarkdownErrorDetails.text =
                        "Viewer renderer stopped (didCrash=${detail?.didCrash() ?: false}). Tap Retry to reload."
                }
            }
        )

        instance.addJavascriptInterface(object {
            @JavascriptInterface
            fun onViewerReady() {
                activity.runOnUiThread {
                    if (released || webView !== instance) return@runOnUiThread
                    Log.d(TAG, "[MARKDOWN] Viewer ready (JS onViewerReady signal)")
                    isPageLoaded = true
                    state.lifecycleState = ViewerLifecycleState.VIEWER_READY
                    binding.layoutMarkdownError.visibility = View.GONE

                    // Sync initial styling properties to CSS variables without reloading
                    setTheme(state.theme)
                    setTextScale(state.textScale)
                    setReadingWidth(state.readingWidth)

                    // Execute any pending render task. NOTE: Loading indicator remains visible until RENDERED!
                    pendingRenderTask?.invoke()
                    pendingRenderTask = null
                }
            }

            @JavascriptInterface
            fun onStageChanged(stage: String) {
                activity.runOnUiThread {
                    if (released || webView !== instance) return@runOnUiThread
                    when (stage) {
                        "RENDERING" -> {
                            Log.d(TAG, "[MARKDOWN] Render started")
                            state.lifecycleState = ViewerLifecycleState.RENDERING
                        }
                        "MERMAID_LOADING" -> {
                            Log.d(TAG, "[MARKDOWN] Mermaid loading")
                            state.lifecycleState = ViewerLifecycleState.MERMAID_LOADING
                        }
                        "MERMAID_RENDERING" -> {
                            Log.d(TAG, "[MARKDOWN] Mermaid rendering")
                            state.lifecycleState = ViewerLifecycleState.MERMAID_RENDERING
                        }
                    }
                }
            }

            @JavascriptInterface
            fun onTableOfContents(json: String) {
                activity.runOnUiThread {
                    if (released || webView !== instance) return@runOnUiThread
                    parseTocJson(json)
                }
            }

            @JavascriptInterface
            fun onRenderFinished() {
                activity.runOnUiThread {
                    if (released || webView !== instance) return@runOnUiThread
                    Log.d(TAG, "[MARKDOWN] Render finished")
                    stopWatchdog()
                    state.lifecycleState = ViewerLifecycleState.RENDERED

                    // ONLY RENDERED hides the progress indicator
                    binding.progressMarkdownLoading.visibility = View.GONE
                    binding.layoutMarkdownError.visibility = View.GONE

                    // Staged restore of saved scroll position if any
                    val key = getDocumentKey()
                    val savedY = scrollPositions[key] ?: state.scrollPosition
                    if (savedY > 0) {
                        setScrollPosition(savedY)
                    }
                }
            }

            @JavascriptInterface
            fun onRenderError(stage: String, error: String) {
                activity.runOnUiThread {
                    if (released || webView !== instance) return@runOnUiThread
                    Log.e(TAG, "[MARKDOWN] Render error in $stage: $error")
                    stopWatchdog()
                    state.lifecycleState = ViewerLifecycleState.ERROR
                    binding.progressMarkdownLoading.visibility = View.GONE
                    binding.layoutMarkdownError.visibility = View.VISIBLE
                    binding.tvMarkdownErrorDetails.text = "[$stage] $error"
                }
            }

            @JavascriptInterface
            fun onScrollPositionChanged(scrollPos: Int, docHeight: Int) {
                activity.runOnUiThread {
                    if (released || webView !== instance) return@runOnUiThread
                    val key = getDocumentKey()
                    scrollPositions[key] = scrollPos
                    state.scrollPosition = scrollPos
                }
            }

            @JavascriptInterface
            fun onSearchMatchChanged(current: Int, total: Int) {
                activity.runOnUiThread {
                    if (released || webView !== instance) return@runOnUiThread
                    state.currentMatchIndex = current
                    state.totalMatches = total
                    if (total > 0) {
                        binding.tvMarkdownSearchCount.text = "$current / $total"
                    } else if (state.searchQuery.isNotEmpty()) {
                        binding.tvMarkdownSearchCount.text = "0 / 0"
                    } else {
                        binding.tvMarkdownSearchCount.text = ""
                    }
                }
            }
        }, "VeilFrameBridge")

        binding.progressMarkdownLoading.visibility = View.VISIBLE
        instance.loadUrl(VIEWER_URL)
        startWatchdog()
    }

    private fun setupToolbar() {
        binding.btnMarkdownBack.setOnClickListener {
            handleBackAction()
        }

        binding.btnMarkdownToc.setOnClickListener {
            showTableOfContentsDialog()
        }

        binding.btnMarkdownSearch.setOnClickListener {
            toggleSearch(true)
        }

        binding.btnMarkdownMenu.setOnClickListener { view ->
            showOverflowMenu(view)
        }

        binding.btnMarkdownSaveAs.setOnClickListener {
            showExportAsDialog()
        }
    }

    private fun setupModeSwitcher() {
        binding.toggleMarkdownMode.check(R.id.btnMarkdownTabPreview)
        binding.toggleMarkdownMode.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (isChecked) {
                when (checkedId) {
                    R.id.btnMarkdownTabPreview -> {
                        switchToPreviewMode()
                    }
                    R.id.btnMarkdownTabWrite -> {
                        switchToWriteMode()
                    }
                }
            }
        }
    }

    private fun setupEditor() {
        binding.etMarkdownSource.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (state.isEditMode) {
                    state.isModified = true
                    binding.btnMarkdownSaveAs.visibility = View.VISIBLE
                }
            }
            override fun afterTextChanged(s: Editable?) {}
        })
    }

    private fun setupErrorView() {
        binding.btnMarkdownRetry.setOnClickListener {
            reload()
        }

        binding.btnMarkdownSwitchToEditor.setOnClickListener {
            switchToWriteMode()
            binding.toggleMarkdownMode.check(R.id.btnMarkdownTabWrite)
        }
    }

    private fun setupSearch() {
        binding.btnMarkdownSearchClose.setOnClickListener {
            toggleSearch(false)
        }

        binding.btnMarkdownSearchNext.setOnClickListener {
            findNext()
        }

        binding.btnMarkdownSearchPrev.setOnClickListener {
            findPrevious()
        }

        binding.etMarkdownSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val query = s?.toString() ?: ""
                state.searchQuery = query
                find(query)
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        binding.etMarkdownSearch.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                findNext()
                true
            } else {
                false
            }
        }
    }

    fun switchToPreviewMode() {
        if (state.isEditMode) {
            val edited = binding.etMarkdownSource.text.toString()
            state.rawMarkdown = edited
            loadMarkdown(edited, state.documentUri, getDocumentKey())
        }
        state.isEditMode = false
        binding.markdownWebSurface.visibility = View.VISIBLE
        binding.layoutMarkdownEditor.visibility = View.GONE
        binding.layoutMarkdownError.visibility = View.GONE
        binding.btnMarkdownSaveAs.visibility = View.VISIBLE
    }

    fun switchToWriteMode() {
        if (state.isEditMode) return
        if(!documentReady) {
            Toast.makeText(activity,"Open a readable document first",Toast.LENGTH_SHORT).show()
            return
        }
        binding.markdownWebSurface.visibility = View.GONE
        binding.layoutMarkdownEditor.visibility = View.VISIBLE
        binding.layoutMarkdownError.visibility = View.GONE

        binding.etMarkdownSource.setText(state.rawMarkdown)
        binding.etMarkdownSource.setSelection(binding.etMarkdownSource.text.length)
        state.isEditMode = true

        binding.btnMarkdownSaveAs.visibility = View.VISIBLE
    }

    internal fun snapshotDraft(): MarkdownDraft? = if (!documentReady) null else MarkdownDraft(
        state.documentUri, state.documentFile, state.documentTitle, visibleContent(), state.isEditMode,
        state.isModified, binding.etMarkdownSource.selectionStart, binding.etMarkdownSource.selectionEnd
    )

    internal fun restoreDraft(draft: MarkdownDraft) {
        beginDocument(true)
        state.documentUri = draft.uri
        state.documentFile = draft.file
        state.documentTitle = draft.title
        state.rawMarkdown = draft.content
        state.isModified = draft.modified
        binding.tvMarkdownTitle.text = draft.title
        binding.etMarkdownSource.setText(draft.content)
        if (draft.editing) {
            binding.toggleMarkdownMode.check(R.id.btnMarkdownTabWrite)
            switchToWriteMode()
            val start = draft.selectionStart.coerceIn(0, draft.content.length)
            val end = draft.selectionEnd.coerceIn(0, draft.content.length)
            binding.etMarkdownSource.setSelection(minOf(start, end), maxOf(start, end))
        } else {
            binding.toggleMarkdownMode.check(R.id.btnMarkdownTabPreview)
            switchToPreviewMode()
            loadMarkdown(draft.content, draft.uri, getDocumentKey())
        }
        state.isModified = draft.modified
        binding.progressMarkdownLoading.visibility = View.GONE
    }

    fun createNewDocument() {
        beginDocument(true)
        state.documentUri = null
        state.documentFile = null
        state.documentTitle = "Untitled.md"
        state.rawMarkdown = "# New Document\n\nWrite your Markdown content here...\n"
        state.isModified = true

        binding.tvMarkdownTitle.text = state.documentTitle
        binding.toggleMarkdownMode.check(R.id.btnMarkdownTabWrite)
        switchToWriteMode()
        Toast.makeText(activity, "New Markdown document created", Toast.LENGTH_SHORT).show()
    }

    fun saveCurrentDocument(onSaved: ()->Unit = {}) {
        if(!documentReady || saving()) {
            Toast.makeText(activity,"Document not ready or save in progress",Toast.LENGTH_SHORT).show()
            return
        }
        val content=visibleContent()
        val generation=saveGeneration
        val local=state.documentFile?.takeIf { it.canWrite() }
        val uri=state.documentUri?.takeIf { it.scheme=="content" }
        if(local==null && uri==null) {
            // Save As adopts the destination only after successful verification.
            // Stay in the viewer until the user can see the result.
            saveAsDocument()
            return
        }
        directSaveActive=true
        activity.lifecycleScope.launch {
            try {
                val saved=withContext(Dispatchers.IO) {
                    val bytes=content.toByteArray(Charsets.UTF_8)
                    if(local!=null) {
                        val cc=kotlinx.coroutines.currentCoroutineContext()
                        MarkdownAtomicSave.write(local,bytes) { cc.ensureActive() }
                        true
                    } else SafStorageManager(activity).copyBytesToUriVerified(bytes,requireNotNull(uri),allowEmpty=true)
                }
                if(!saved) {
                    Toast.makeText(activity,"Save could not be verified; use Save As to a new destination",Toast.LENGTH_LONG).show()
                    return@launch
                }
                if(isCurrentSave(generation,content)) {
                    state.rawMarkdown=content
                    state.isModified=false
                    Toast.makeText(activity,"Saved document",Toast.LENGTH_SHORT).show()
                    onSaved()
                } else Toast.makeText(activity,"Earlier document version saved; current edits retained",Toast.LENGTH_LONG).show()
            } catch(cancelled: CancellationException) {
                throw cancelled
            } catch(e: Exception) {
                Log.w(TAG,"Document save failed",e)
                Toast.makeText(activity,"Save failed; current edits retained",Toast.LENGTH_LONG).show()
            } finally { directSaveActive=false }
        }
    }

    fun saveAsDocument() {
        if(!documentReady || saving()) {
            Toast.makeText(activity,"Document not ready or save in progress",Toast.LENGTH_SHORT).show()
            return
        }
        val content = if (state.isEditMode) {
            val edited = binding.etMarkdownSource.text.toString()
            state.rawMarkdown = edited
            edited
        } else {
            state.rawMarkdown
        }
        val suggestedName = if (state.documentTitle.endsWith(".md", ignoreCase = true) ||
            state.documentTitle.endsWith(".markdown", ignoreCase = true)) {
            state.documentTitle
        } else {
            "${state.documentTitle}.md"
        }
        onSaveAsMarkdownRequest(suggestedName, content)
    }

    fun onDocumentSavedAs(newUri: Uri, newName: String, generation: Long, content: String) {
        if(!isCurrentSave(generation,content)) {
            Toast.makeText(activity,"Earlier document version saved; current edits retained",Toast.LENGTH_LONG).show()
            return
        }
        documentEpoch.advance()
        state.rawMarkdown=content
        state.documentUri = newUri
        resourceResolver.setDocumentBase(newUri.toString())
        state.documentFile = null
        state.documentTitle = newName
        state.isModified = false
        binding.tvMarkdownTitle.text = newName
        Toast.makeText(activity, "Saved as $newName", Toast.LENGTH_SHORT).show()
    }

    fun isSearchActive(): Boolean = state.isSearchActive

    fun isModified(): Boolean = state.isModified

    /**
     * Handles back press with dirty-state guard. Returns true if consumed (e.g. showing unsaved dialog).
     */
    fun handleBackPressed(): Boolean {
        if (state.isSearchActive) {
            toggleSearch(false)
            return true
        }

        if (state.isModified) {
            AlertDialog.Builder(activity)
                .setTitle("Unsaved changes")
                .setMessage("You have unsaved changes in '${state.documentTitle}'. Do you want to save before leaving?")
                .setPositiveButton("Save") { _, _ ->
                    saveCurrentDocument { onNavigateBack() }
                }
                .setNegativeButton("Discard") { _, _ ->
                    state.isModified = false
                    onNavigateBack()
                }
                .setNeutralButton("Cancel", null)
                .show()
            return true
        }

        return false
    }

    private fun handleBackAction() {
        if (!handleBackPressed()) {
            onNavigateBack()
        }
    }

    fun loadMarkdown(uri: Uri, title: String? = null) {
        openDocument(uri, title)
    }

    fun loadMarkdown(file: File, title: String? = null) {
        openDocument(file)
        if (title != null) {
            state.documentTitle = title
            binding.tvMarkdownTitle.text = title
        }
    }

    fun openDocument(uri: Uri, title: String? = null) {
        val generation=beginDocument(false)
        val resolvedTitle = title ?: uri.lastPathSegment?.substringAfterLast('/') ?: "Document.md"
        Log.d(TAG, "[MARKDOWN] Document loaded: $resolvedTitle")
        state.documentUri = uri
        state.documentFile = null
        state.documentTitle = resolvedTitle
        state.isModified = false
        binding.tvMarkdownTitle.text = resolvedTitle

        binding.progressMarkdownLoading.visibility = View.VISIBLE
        binding.layoutMarkdownError.visibility = View.GONE

        activity.lifecycleScope.launch(Dispatchers.IO) {
            val content = try {
                activity.contentResolver.openInputStream(uri)?.use { stream ->
                    val cc=kotlinx.coroutines.currentCoroutineContext()
                    MarkdownTextInput.read(stream) { cc.ensureActive() }
                } ?: throw java.io.IOException("Provider returned no input stream")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Log.e(TAG, "Failed to read document from URI: ${e.message}", e)
                null
            }

            withContext(Dispatchers.Main) {
                if(!documentEpoch.matches(generation)) return@withContext
                if(content==null) {
                    binding.progressMarkdownLoading.visibility=View.GONE
                    binding.layoutMarkdownError.visibility=View.VISIBLE
                    return@withContext
                }
                documentReady=true
                state.rawMarkdown = content
                binding.etMarkdownSource.setText(content)
                binding.toggleMarkdownMode.check(R.id.btnMarkdownTabPreview)
                switchToPreviewMode()
                loadMarkdown(content, uri, uri.toString())
            }
        }
    }

    fun openDocument(file: File) {
        val generation=beginDocument(false)
        Log.d(TAG, "[MARKDOWN] Document loaded: ${file.name}")
        state.documentFile = file
        state.documentUri = Uri.fromFile(file)
        state.documentTitle = file.name
        state.isModified = false
        binding.tvMarkdownTitle.text = file.name

        binding.progressMarkdownLoading.visibility = View.VISIBLE
        binding.layoutMarkdownError.visibility = View.GONE

        activity.lifecycleScope.launch(Dispatchers.IO) {
            val content = try {
                val cc=kotlinx.coroutines.currentCoroutineContext()
                file.inputStream().use { MarkdownTextInput.read(it) { cc.ensureActive() } }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Log.e(TAG, "Failed to read document from File: ${e.message}", e)
                null
            }

            withContext(Dispatchers.Main) {
                if(!documentEpoch.matches(generation)) return@withContext
                if(content==null) {
                    binding.progressMarkdownLoading.visibility=View.GONE
                    binding.layoutMarkdownError.visibility=View.VISIBLE
                    return@withContext
                }
                documentReady=true
                state.rawMarkdown = content
                binding.etMarkdownSource.setText(content)
                binding.toggleMarkdownMode.check(R.id.btnMarkdownTabPreview)
                switchToPreviewMode()
                loadMarkdown(content, Uri.fromFile(file), file.absolutePath)
            }
        }
    }

    fun openMarkdownContent(content: String, title: String, baseUri: Uri? = null) {
        beginDocument(true)
        Log.d(TAG, "[MARKDOWN] Document loaded: $title")
        state.documentFile = null
        state.documentUri = baseUri
        state.documentTitle = title
        state.rawMarkdown = content
        state.isModified = false
        binding.tvMarkdownTitle.text = title
        binding.etMarkdownSource.setText(content)
        binding.toggleMarkdownMode.check(R.id.btnMarkdownTabPreview)
        switchToPreviewMode()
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
            Log.d(TAG, "[MARKDOWN] Render started")
            binding.progressMarkdownLoading.visibility = View.VISIBLE
            binding.layoutMarkdownError.visibility = View.GONE
            startWatchdog()

            val escapedContent = escapeJsString(sanitized)
            val escapedBase = escapeJsString(safeBaseUri)
            val js = "window.VeilFrameMarkdown.render('$escapedContent', '$escapedBase');"
            webView?.evaluateJavascript(js, null)
        }

        if (isPageLoaded) {
            execute()
        } else {
            pendingRenderTask = execute
        }
    }

    /**
     * Watchdog timer distinguishing stage-specific timeouts:
     * - LOADING_VIEWER: viewer initialization timeout
     * - RENDERING: Markdown rendering timeout
     * - MERMAID_LOADING / MERMAID_RENDERING: Mermaid rendering timeout
     */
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
                    Log.w(TAG, "[MARKDOWN] Watchdog timeout in stage $stageName after ${elapsed}ms")

                    val instance = webView ?: return
                    val generation = documentEpoch.current
                    instance.evaluateJavascript("window.VeilFrameMarkdown ? window.VeilFrameMarkdown.getDiagnostics() : '{}'") { diag ->
                        if (released || webView !== instance || !documentEpoch.matches(generation)) return@evaluateJavascript
                        Log.w(TAG, "[MARKDOWN] JS diagnostics on timeout: $diag")
                        state.lifecycleState = ViewerLifecycleState.ERROR
                        binding.progressMarkdownLoading.visibility = View.GONE
                        binding.layoutMarkdownError.visibility = View.VISIBLE
                        binding.tvMarkdownErrorDetails.text = "$stageName took longer than expected. Diagnostics: $diag"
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
        if(documentReady) {
            loadMarkdown(visibleContent(),state.documentUri,getDocumentKey())
        } else {
            val file=state.documentFile
            val uri=state.documentUri
            when {
                file!=null -> openDocument(file)
                uri!=null -> openDocument(uri,state.documentTitle)
                else -> Toast.makeText(activity,"No document to reopen",Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun clear() {
        if (released) return
        beginDocument(false)
        stopWatchdog()
        state.lifecycleState = ViewerLifecycleState.IDLE
        state.documentUri=null
        state.documentFile=null
        state.isModified=false
        state.rawMarkdown = ""
        state.tableOfContents = emptyList()
        webView?.evaluateJavascript("window.VeilFrameMarkdown ? window.VeilFrameMarkdown.render('', '') : null;", null)
    }

    /** Destruction is terminal; unlike clear(), do not leave a live renderer behind. */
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
            binding.markdownWebSurface.removeView(instance)
            instance.removeJavascriptInterface("VeilFrameBridge")
            instance.stopLoading()
            instance.destroy()
        }
        state.rawMarkdown = ""
        state.documentUri = null
        state.documentFile = null
        state.tableOfContents = emptyList()
        scrollPositions.clear()
    }

    override fun setTheme(theme: MarkdownTheme) {
        state.theme = theme
        val js = "window.VeilFrameMarkdown ? window.VeilFrameMarkdown.setTheme('${theme.jsValue}') : null;"
        webView?.evaluateJavascript(js, null)
    }

    override fun setTextScale(scale: Float) {
        state.textScale = scale.coerceIn(0.75f, 2.0f)
        val js = "window.VeilFrameMarkdown ? window.VeilFrameMarkdown.setTextScale(${state.textScale}) : null;"
        webView?.evaluateJavascript(js, null)
    }

    override fun setReadingWidth(width: ReadingWidth) {
        state.readingWidth = width
        val js = "window.VeilFrameMarkdown ? window.VeilFrameMarkdown.setReadingWidth('${width.jsValue}') : null;"
        webView?.evaluateJavascript(js, null)
    }

    override fun scrollToHeading(id: String) {
        val safeId = escapeJsString(id)
        val js = "window.VeilFrameMarkdown ? window.VeilFrameMarkdown.scrollToHeading('$safeId') : null;"
        webView?.evaluateJavascript(js, null)
    }

    override fun find(query: String) {
        val escaped = escapeJsString(query)
        val js = "window.VeilFrameMarkdown ? window.VeilFrameMarkdown.find('$escaped') : 0;"
        webView?.evaluateJavascript(js, null)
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
        val js = "window.VeilFrameMarkdown ? window.VeilFrameMarkdown.setScrollY($position) : null;"
        webView?.evaluateJavascript(js, null)
    }

    private fun toggleSearch(show: Boolean) {
        state.isSearchActive = show
        binding.layoutMarkdownSearch.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            binding.etMarkdownSearch.requestFocus()
            if (state.searchQuery.isNotEmpty()) {
                find(state.searchQuery)
            }
        } else {
            clearFind()
            binding.etMarkdownSearch.setText("")
            binding.tvMarkdownSearchCount.text = ""
        }
    }

    private fun showTableOfContentsDialog() {
        if (state.tableOfContents.isEmpty()) {
            Toast.makeText(activity, "No headings found in document", Toast.LENGTH_SHORT).show()
            return
        }

        val dialog = BottomSheetDialog(activity)
        val dialogBinding = DialogMarkdownTocBinding.inflate(activity.layoutInflater)

        dialogBinding.recyclerToc.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(activity)
        dialogBinding.recyclerToc.adapter = TocAdapter(state.tableOfContents) { item ->
            scrollToHeading(item.id)
            dialog.dismiss()
        }

        dialogBinding.btnCloseToc.setOnClickListener { dialog.dismiss() }

        dialog.setContentView(dialogBinding.root)
        dialog.show()
    }

    private fun showOverflowMenu(anchor: View) {
        val popup = PopupMenu(activity, anchor)
        popup.menu.add(0, 20, 0, "New Markdown Document")
        popup.menu.add(0, 10, 0, "Contents (TOC)")
        popup.menu.add(0, 11, 0, "Find in Document")
        popup.menu.add(0, 12, 0, "Open File...")
        popup.menu.add(0, 21, 0, "Save Document")
        popup.menu.add(0, 22, 0, "Save As...")
        popup.menu.add(0, 1, 0, if (state.readingWidth == ReadingWidth.COMFORTABLE) "Width: Full" else "Width: Comfortable")
        popup.menu.add(0, 2, 0, "Font Size...")
        popup.menu.add(0, 3, 0, if (state.theme == MarkdownTheme.DARK) "Theme: Light" else "Theme: Dark")
        popup.menu.add(0, 4, 0, "Copy Raw Markdown")
        popup.menu.add(0, 5, 0, "Share Document...")
        popup.menu.add(0, 7, 0, "Open With...")
        popup.menu.add(0, 31, 0, if (networkAccessConsent) "Internet Access: Enabled" else "Internet Access: Offline")
        popup.menu.add(0, 6, 0, "Reload")

        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                20 -> {
                    confirmDocumentReplacement { createNewDocument() }
                    true
                }
                10 -> {
                    showTableOfContentsDialog()
                    true
                }
                11 -> {
                    toggleSearch(true)
                    true
                }
                12 -> {
                    confirmDocumentReplacement(onOpenMarkdownFileRequest)
                    true
                }
                21 -> {
                    saveCurrentDocument()
                    true
                }
                22, 30 -> {
                    showExportAsDialog()
                    true
                }
                1 -> {
                    val nextWidth = if (state.readingWidth == ReadingWidth.COMFORTABLE) ReadingWidth.FULL else ReadingWidth.COMFORTABLE
                    setReadingWidth(nextWidth)
                    true
                }
                2 -> {
                    showFontSizeDialog()
                    true
                }
                3 -> {
                    val nextTheme = if (state.theme == MarkdownTheme.DARK) MarkdownTheme.LIGHT else MarkdownTheme.DARK
                    setTheme(nextTheme)
                    true
                }
                4 -> {
                    copyRawMarkdown()
                    true
                }
                5 -> {
                    shareDocument()
                    true
                }
                7 -> {
                    openWithExternalApp()
                    true
                }
                31 -> {
                    if (networkAccessConsent) {
                        networkAccessConsent = false
                        webView?.settings?.let { MarkdownSecurityPolicy.setNetworkAccessEnabled(it, false) }
                        Toast.makeText(activity, "Internet access disabled (Offline mode)", Toast.LENGTH_SHORT).show()
                    } else {
                        enableInternetAccess()
                    }
                    true
                }
                6 -> {
                    reload()
                    true
                }
                else -> false
            }
        }
        popup.show()
    }

    private fun confirmDocumentReplacement(action: () -> Unit) {
        if (saving()) {
            Toast.makeText(activity, "Save in progress", Toast.LENGTH_SHORT).show()
            return
        }
        if (!state.isModified) { action(); return }
        AlertDialog.Builder(activity)
            .setTitle("Unsaved changes")
            .setMessage("Discard current edits before opening another document?")
            .setPositiveButton("Discard") { _, _ -> action() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun checkAndPromptRemoteContent(content: String) {
        if (!hasPromptedNetworkAccess && !networkAccessConsent && MarkdownSecurityPolicy.hasRemoteImageResources(content)) {
            hasPromptedNetworkAccess = true
            val generation = documentEpoch.current
            AlertDialog.Builder(activity)
                .setTitle("Load Remote Images & Badges?")
                .setMessage("This Markdown document contains external web images or badges (such as shields.io badges). VeilFrame keeps documents offline by default to protect your privacy. Would you like to enable internet access to load these external images?")
                .setPositiveButton("Allow") { _, _ ->
                    if (documentEpoch.matches(generation) && documentReady) enableInternetAccess()
                }
                .setNegativeButton("Keep Offline", null)
                .show()
        }
    }

    private fun enableInternetAccess() {
        networkAccessConsent = true
        webView?.settings?.let { MarkdownSecurityPolicy.setNetworkAccessEnabled(it, true) }
        Toast.makeText(activity, "Internet access enabled for remote images", Toast.LENGTH_SHORT).show()
        if (state.rawMarkdown.isNotEmpty()) {
            val sanitized = MarkdownSecurityPolicy.sanitizeMarkdown(state.rawMarkdown)
            val safeBaseUri = state.documentUri?.toString() ?: ""
            val escapedContent = escapeJsString(sanitized)
            val escapedBase = escapeJsString(safeBaseUri)
            val js = "window.VeilFrameMarkdown.render('$escapedContent', '$escapedBase');"
            webView?.evaluateJavascript(js, null)
        }
    }

    fun showExportAsDialog() {
        val options = arrayOf(
            "Markdown Document (.md)",
            "PDF Document (.pdf)",
            "Word Document (.docx)"
        )
        AlertDialog.Builder(activity)
            .setTitle("Save As")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> saveAsDocument()
                    1 -> showPdfThemeDialog()
                    2 -> exportToDocx()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    fun exportToPdfWithTheme(targetTheme: MarkdownTheme) {
        val instance = webView
        if (released || instance == null || state.isEditMode || !documentReady ||
            state.lifecycleState != ViewerLifecycleState.RENDERED) {
            Toast.makeText(activity, "Open the finished preview before exporting PDF", Toast.LENGTH_SHORT).show()
            return
        }
        val generation = documentEpoch.current
        // Temporary print palette must not mutate the persistent reading preference.
        instance.evaluateJavascript("window.VeilFrameMarkdown.setTheme('${targetTheme.jsValue}');", null)
        mainHandler.postDelayed({
            if (!released && webView === instance && documentEpoch.matches(generation) &&
                !state.isEditMode && state.lifecycleState == ViewerLifecycleState.RENDERED) {
                exportRenderedToPdf()
            }
            mainHandler.postDelayed({
                if (!released && webView === instance) setTheme(state.theme)
            }, 1200L)
        }, 350L)
    }

    fun showPdfThemeDialog() {
        val themeOptions = arrayOf(
            "Dark Theme PDF",
            "Light Theme (White Background) PDF"
        )
        val defaultChoice = if (state.theme == MarkdownTheme.DARK) 0 else 1
        AlertDialog.Builder(activity)
            .setTitle("Select PDF Appearance")
            .setSingleChoiceItems(themeOptions, defaultChoice) { dialog, which ->
                dialog.dismiss()
                val targetTheme = if (which == 0) MarkdownTheme.DARK else MarkdownTheme.LIGHT
                exportToPdfWithTheme(targetTheme)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun exportRenderedToPdf() {
        try {
            val printManager = activity.getSystemService(Context.PRINT_SERVICE) as? PrintManager
            if (printManager == null) {
                Toast.makeText(activity, "Printing service unavailable on this device", Toast.LENGTH_SHORT).show()
                return
            }
            val baseName = state.documentTitle.substringBeforeLast(".")
            val jobName = "${baseName}_Rendered"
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
            val content = if (state.isEditMode) binding.etMarkdownSource.text.toString() else state.rawMarkdown
            val baseName = SafStorageManager.sanitizeLeafFilename(
                state.documentTitle.substringBeforeLast("."),
                "document"
            )
            val docxFileName = "$baseName.docx"
            val tempFile = SafStorageManager.safeStagingChild(activity.cacheDir, docxFileName)
            MarkdownDocxExporter.exportToDocx(content, tempFile, state.documentTitle)
            val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.provider", tempFile)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, docxFileName)
                clipData = android.content.ClipData.newUri(activity.contentResolver, docxFileName, uri)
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

    private fun openWithExternalApp() {
        try {
            val file = state.documentFile ?: run {
                val safeTitle = SafStorageManager.sanitizeLeafFilename(state.documentTitle, "document.md")
                val tempFile = SafStorageManager.safeStagingChild(activity.cacheDir, safeTitle)
                tempFile.writeText(state.rawMarkdown, Charsets.UTF_8)
                tempFile
            }
            val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.provider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "text/markdown")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            activity.startActivity(Intent.createChooser(intent, "Open With"))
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

        AlertDialog.Builder(activity)
            .setTitle("Text Size")
            .setSingleChoiceItems(sizes, currentIndex) { dialog, which ->
                setTextScale(scales[which])
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun copyRawMarkdown() {
        val content = if (state.isEditMode) binding.etMarkdownSource.text.toString() else state.rawMarkdown
        val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = ClipData.newPlainText("Markdown Document", content)
        clipboard.setPrimaryClip(clip)
        Toast.makeText(activity, "Markdown copied to clipboard", Toast.LENGTH_SHORT).show()
    }

    private fun shareDocument() {
        try {
            val content = if (state.isEditMode) binding.etMarkdownSource.text.toString() else state.rawMarkdown
            val file = state.documentFile ?: run {
                val safeTitle = SafStorageManager.sanitizeLeafFilename(state.documentTitle, "document.md")
                val tempFile = SafStorageManager.safeStagingChild(activity.cacheDir, safeTitle)
                tempFile.writeText(content, Charsets.UTF_8)
                tempFile
            }
            val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.provider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/markdown"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, state.documentTitle)
                clipData = android.content.ClipData.newUri(activity.contentResolver, state.documentTitle, uri)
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
                list.add(
                    TocItem(
                        id = obj.optString("id", ""),
                        title = obj.optString("title", ""),
                        level = obj.optInt("level", 1)
                    )
                )
            }
            state.tableOfContents = list
        } catch (e: Exception) {
            Log.e(TAG, "Error parsing TOC JSON: ${e.message}", e)
        }
    }

    private fun getDocumentKey(): String {
        return state.documentUri?.toString() ?: state.documentFile?.absolutePath ?: state.documentTitle
    }

    private fun escapeJsString(s: String): String {
        return s.replace("\\", "\\\\")
            .replace("'", "\\'")
            .replace("\"", "\\\"")
            .replace("\r", "\\r")
            .replace("\n", "\\n")
            .replace("\t", "\\t")
    }

    // RecyclerView Adapter for Table of Contents
    private class TocAdapter(
        private val items: List<TocItem>,
        private val onItemClick: (TocItem) -> Unit
    ) : androidx.recyclerview.widget.RecyclerView.Adapter<TocViewHolder>() {

        override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): TocViewHolder {
            val view = android.view.LayoutInflater.from(parent.context)
                .inflate(R.layout.item_markdown_toc, parent, false)
            return TocViewHolder(view)
        }

        override fun onBindViewHolder(holder: TocViewHolder, position: Int) {
            val item = items[position]
            val indent = ((item.level - 1) * 16).coerceAtLeast(0)
            holder.title.setPadding(
                (16 + indent) * holder.itemView.resources.displayMetrics.density.toInt(),
                12 * holder.itemView.resources.displayMetrics.density.toInt(),
                16 * holder.itemView.resources.displayMetrics.density.toInt(),
                12 * holder.itemView.resources.displayMetrics.density.toInt()
            )
            holder.title.text = item.title
            holder.itemView.setOnClickListener { onItemClick(item) }
        }

        override fun getItemCount(): Int = items.size
    }

    private class TocViewHolder(view: View) : androidx.recyclerview.widget.RecyclerView.ViewHolder(view) {
        val title: android.widget.TextView = view.findViewById(R.id.tvTocTitle)
    }
}
