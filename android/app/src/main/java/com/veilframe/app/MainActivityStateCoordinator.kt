package com.veilframe.app

import android.app.Activity
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.net.toUri
import com.veilframe.app.databinding.ActivityMainBinding
import com.veilframe.app.document.ScannerRecreationStore
import com.veilframe.app.navigation.ScreenState
import com.veilframe.app.navigation.NavigationHistory
import com.veilframe.app.pdf.PdfQuickToolController
import com.veilframe.app.pdf.PdfPageDraft
import com.veilframe.app.settings.ThemeSettingsManager
import com.veilframe.app.tools.ToolMode
import com.veilframe.app.workspace.MainWorkspaceRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import androidx.core.view.isVisible

/**
 * Coordinates instance state persistence, configuration-change restoration,
 * seamless settings theme recreation, and stale review cache cleanup for [MainActivity].
 */
object MainActivityStateCoordinator {

    private const val KEY_SCREEN_STATE = "key_screen_state"
    private const val KEY_NAVIGATION_HISTORY = "key_navigation_history"
    private const val KEY_TOOL_MODE = "key_tool_mode"
    private const val KEY_SELECTED_FILE_URI = "key_selected_file_uri"
    private const val KEY_IS_FOLDER_SELECTED = "key_is_folder_selected"
    private const val KEY_STUDIO_IMAGE_URIS = "key_studio_image_uris"
    private const val KEY_STUDIO_VIDEO_URIS = "key_studio_video_uris"
    private const val KEY_UPSCALER_URI = "key_upscaler_uri"
    private const val KEY_MOTION_LAB_URI = "key_motion_lab_uri"
    private const val KEY_DOC_SCANNER_SESSION_ID = "key_doc_scanner_session_id"
    private const val KEY_DOC_SCANNER_PAGE_INDEX = "key_doc_scanner_page_index"
    private const val KEY_BG_REMOVER_URI = "key_bg_remover_uri"
    private const val KEY_IMAGE_QUALITY_URI = "key_image_quality_uri"
    private const val KEY_PROVENANCE_URI = "key_provenance_uri"
    private const val KEY_MARKDOWN_URI = "key_markdown_uri"
    private const val KEY_MARKDOWN_FILE_PATH = "key_markdown_file_path"
    private const val KEY_PDF_QUICK_MODE = "key_pdf_quick_mode"
    private const val KEY_PDF_QUICK_SOURCES = "key_pdf_quick_sources"
    private const val KEY_PDF_PAGE_COUNT = "key_pdf_page_count"
    private const val KEY_PDF_PAGE_DRAFT = "key_pdf_page_draft"
    private const val KEY_PDF_PAGE_OPTION = "key_pdf_page_option"
    private const val KEY_PDF_PAGE_RANGE = "key_pdf_page_range"
    private const val KEY_PDF_PAGE_HASHES = "key_pdf_page_hashes"
    private const val KEY_SETTINGS_OPEN = "key_settings_open"
    private const val KEY_SETTINGS_SCROLL_Y = "key_settings_scroll_y"
    private const val KEY_SOURCE_RESELECT = "key_source_reselect"

    private fun saveSource(bundle: Bundle, key: String, source: String) {
        if (WorkspaceSavedSources.acceptSingle(source)) bundle.putString(key, source)
        else bundle.putBoolean(KEY_SOURCE_RESELECT, true)
    }

    private fun saveSources(bundle: Bundle, key: String, sources: List<String>) {
        if (WorkspaceSavedSources.acceptList(sources)) bundle.putStringArrayList(key, ArrayList(sources))
        else bundle.putBoolean(KEY_SOURCE_RESELECT, true)
    }

    private fun source(bundle: Bundle, key: String): String? =
        bundle.getString(key)?.takeIf(WorkspaceSavedSources::acceptSingle)

    private fun sources(bundle: Bundle, key: String): List<String>? =
        bundle.getStringArrayList(key)?.takeIf(WorkspaceSavedSources::acceptList)

    private var pendingSeamlessSettingsRestore: Boolean = false
    private var pendingSeamlessSettingsScrollY: Int = 0

    fun cleanupOrphanedCacheAsync(cacheDir: File, scope: CoroutineScope) {
        scope.launch(Dispatchers.IO) {
            val cutoff = System.currentTimeMillis() - 24L * 60L * 60L * 1000L
            cacheDir.listFiles()?.forEach { candidate ->
                if (candidate.isDirectory && candidate.name.startsWith("bundle_review_") &&
                    candidate.lastModified() < cutoff
                ) {
                    candidate.deleteRecursively()
                }
                if (candidate.isFile && candidate.lastModified() < cutoff &&
                    candidate.name.endsWith(".pdf") &&
                    (candidate.name.startsWith("veilframe_unlocked_") ||
                        candidate.name.startsWith("veilframe_unlock_save_"))
                ) {
                    candidate.delete()
                }
            }
        }
    }

    /** Reveals the settings container before first draw when restoring after seamless theme recreation. */
    fun applySeamlessSettingsPreDrawIfNeeded(savedInstanceState: Bundle?, binding: ActivityMainBinding) {
        val wasSettingsOpen = (savedInstanceState?.getBoolean(KEY_SETTINGS_OPEN, false) == true) ||
            pendingSeamlessSettingsRestore
        if (wasSettingsOpen) {
            binding.containerSettings.visibility = View.VISIBLE
            binding.containerSettings.translationX = 0f
            binding.containerSettings.alpha = 1f
            binding.scrimSettings.visibility = View.VISIBLE
            binding.scrimSettings.alpha = 1f
        }
    }

    fun consumePendingSeamlessSettingsScrollYIfAny(): Int? {
        if (!pendingSeamlessSettingsRestore) return null
        val scrollY = pendingSeamlessSettingsScrollY
        pendingSeamlessSettingsRestore = false
        pendingSeamlessSettingsScrollY = 0
        return scrollY
    }

    fun seamlessRecreateSettings(
        activity: Activity,
        binding: ActivityMainBinding,
        restoreScrollY: Int? = null
    ) {
        val scrollY = restoreScrollY ?: (activity as? MainActivity)?.settingsOverlayCoordinator?.currentScrollY ?: 0
        pendingSeamlessSettingsRestore = true
        pendingSeamlessSettingsScrollY = scrollY
        val selectedMode = ThemeSettingsManager.getThemeMode(activity)
        val policy = when (selectedMode) {
            ThemeSettingsManager.ThemeMode.SYSTEM -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            ThemeSettingsManager.ThemeMode.LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
            else -> AppCompatDelegate.MODE_NIGHT_YES
        }
        val policyChanged = AppCompatDelegate.getDefaultNightMode() != policy
        val wasDark = ThemeSettingsManager.isDarkUi(activity)
        val wantsDark = when (selectedMode) {
            ThemeSettingsManager.ThemeMode.LIGHT -> false
            ThemeSettingsManager.ThemeMode.DARK,
            ThemeSettingsManager.ThemeMode.AMOLED -> true
            ThemeSettingsManager.ThemeMode.SYSTEM ->
                (activity.applicationContext.resources.configuration.uiMode and
                    Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        }
        if (Build.VERSION.SDK_INT >= 34) {
            activity.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_OPEN, 0, 0)
            activity.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            activity.overridePendingTransition(0, 0)
        }
        // AppCompat recreates when the effective night configuration changes.
        // Same-night palette or OLED changes need our own single recreation.
        if (policyChanged) {
            ThemeSettingsManager.applyNightMode(selectedMode)
        }
        if (!policyChanged || wasDark == wantsDark) {
            activity.recreate()
        }
    }

    fun saveInstanceState(
        activity: MainActivity,
        outState: Bundle,
        binding: ActivityMainBinding,
        registry: MainWorkspaceRegistry
    ) {
        outState.putBoolean(
            KEY_SETTINGS_OPEN,
            binding.containerSettings.isVisible || pendingSeamlessSettingsRestore
        )
        outState.putInt(
            KEY_SETTINGS_SCROLL_Y,
            if (pendingSeamlessSettingsRestore) pendingSeamlessSettingsScrollY
            else activity.settingsOverlayCoordinator.currentScrollY
        )
        val activeScreen = activity.navigationController.currentScreen
        androidx.lifecycle.ViewModelProvider(activity)[com.veilframe.app.markdown.MarkdownDraftStore::class.java]
            .replace(if (activeScreen == ScreenState.MARKDOWN_VIEWER && registry.isMarkdownViewerControllerInitialized)
                registry.markdownViewerController.snapshotDraft() else null)
        outState.putString(KEY_SCREEN_STATE, activeScreen.name)
        outState.putStringArrayList(KEY_NAVIGATION_HISTORY, activity.navigationController.saveHistory().encode())
        outState.putString(KEY_TOOL_MODE, activity.toolSessionManager.currentToolMode.name)

        val toolState = activity.toolSessionManager.currentState
        toolState.selectedUri?.let { uri ->
            saveSource(outState, KEY_SELECTED_FILE_URI, uri.toString())
            outState.putBoolean(KEY_IS_FOLDER_SELECTED, toolState.isFolderSelected)
        }

        if (registry.isImageStudioControllerInitialized && registry.imageStudioController.selectedMediaList.isNotEmpty()) {
            saveSources(outState, KEY_STUDIO_IMAGE_URIS,
                registry.imageStudioController.selectedMediaList.map { it.uri.toString() })
        }
        if (registry.isVideoStudioControllerInitialized && registry.videoStudioController.selectedMediaList.isNotEmpty()) {
            saveSources(outState, KEY_STUDIO_VIDEO_URIS,
                registry.videoStudioController.selectedMediaList.map { it.uri.toString() })
        }
        if (registry.isImageUpscalerControllerInitialized) {
            registry.imageUpscalerController.selectedUri?.let { saveSource(outState, KEY_UPSCALER_URI, it.toString()) }
        }
        if (registry.isMotionLabControllerInitialized) {
            registry.motionLabController.currentSourceUri?.let { saveSource(outState, KEY_MOTION_LAB_URI, it.toString()) }
        }
        val scannerStore = androidx.lifecycle.ViewModelProvider(activity)[ScannerRecreationStore::class.java]
        val scannerRecovery = if (registry.isDocScannerControllerInitialized) registry.docScannerController.recoveryIdentity() else null
        if (scannerRecovery != null) {
            // Keep a retained snapshot for this same pending restoration, if present.
            scannerStore.retainOnly(scannerRecovery.first)
            outState.putString(KEY_DOC_SCANNER_SESSION_ID, scannerRecovery.first)
            scannerRecovery.second?.let { outState.putInt(KEY_DOC_SCANNER_PAGE_INDEX, it) }
        } else if (registry.isDocScannerControllerInitialized && !registry.docScannerController.session.isEmpty) {
            val scanner = registry.docScannerController
            scannerStore.replace(scanner.session.snapshotForExport())
            scanner.requestCheckpoint()
            outState.putInt(KEY_DOC_SCANNER_PAGE_INDEX, scanner.session.activePageIndex)
            outState.putString(KEY_DOC_SCANNER_SESSION_ID, scanner.session.sessionId)
        } else scannerStore.replace(null)
        if (registry.isBackgroundRemoverControllerInitialized) {
            registry.backgroundRemoverController.currentSourceUri?.let { saveSource(outState, KEY_BG_REMOVER_URI, it.toString()) }
        }
        if (registry.isImageQualityControllerInitialized) {
            registry.imageQualityController.currentSourceUri?.let { saveSource(outState, KEY_IMAGE_QUALITY_URI, it.toString()) }
        }
        if (registry.isProvenanceControllerInitialized) {
            registry.provenanceController.currentSourceUri?.let { saveSource(outState, KEY_PROVENANCE_URI, it.toString()) }
        }
        if (registry.isMarkdownViewerControllerInitialized) {
            registry.markdownViewerController.currentDocumentUri?.let { saveSource(outState, KEY_MARKDOWN_URI, it.toString()) }
            registry.markdownViewerController.currentDocumentFile?.let { saveSource(outState, KEY_MARKDOWN_FILE_PATH, it.absolutePath) }
        }
        if (activity.pdfSuiteCoordinator.isQuickToolControllerInitialized) {
            val quick = activity.pdfSuiteCoordinator.quickToolController
            outState.putString(KEY_PDF_QUICK_MODE, quick.currentMode.name)
            if (activity.navigationController.currentScreen == ScreenState.PDF_QUICK_TOOL) {
                val sources = quick.snapshotSourceUris().map { it.toString() }
                if (sources.size <= 64 && WorkspaceSavedSources.acceptList(sources)) {
                    outState.putStringArrayList(KEY_PDF_QUICK_SOURCES, ArrayList(sources))
                    quick.snapshotPageDraft()?.let { draft ->
                        outState.putInt(KEY_PDF_PAGE_COUNT, draft.count)
                        outState.putIntArray(KEY_PDF_PAGE_DRAFT, draft.pages.toIntArray())
                        outState.putString(KEY_PDF_PAGE_OPTION, draft.option)
                        outState.putString(KEY_PDF_PAGE_RANGE, draft.rangeText)
                        outState.putStringArrayList(KEY_PDF_PAGE_HASHES, ArrayList(draft.sourceHashes))
                    }
                } else outState.putBoolean(KEY_SOURCE_RESELECT, true)
            }
        }
    }

    fun restoreInstanceState(
        activity: MainActivity,
        savedInstanceState: Bundle,
        registry: MainWorkspaceRegistry
    ) {
        val nav = activity.navigationController
        nav.isRestoringState = true
        try {
            val targetScreen = savedInstanceState.getString(KEY_SCREEN_STATE)
                ?.let { runCatching { ScreenState.valueOf(it) }.getOrNull() }
                ?: ScreenState.HOME
            val toolMode = savedInstanceState.getString(KEY_TOOL_MODE)
                ?.let { runCatching { ToolMode.valueOf(it) }.getOrNull() }
                ?: ToolMode.VIDEO_CLEANER
            activity.toolSessionManager.currentToolMode = toolMode

            source(savedInstanceState, KEY_SELECTED_FILE_URI)?.let { toolUriStr ->
                val uri = toolUriStr.toUri()
                if (savedInstanceState.getBoolean(KEY_IS_FOLDER_SELECTED, false)) {
                    activity.handleFolderSelected(uri)
                } else {
                    activity.handleSingleFileSelected(uri)
                }
            }

            sources(savedInstanceState, KEY_STUDIO_IMAGE_URIS)?.let { uriStrings ->
                val uris = uriStrings.map { it.toUri() }
                if (uris.isNotEmpty() && registry.isImageStudioControllerInitialized) {
                    registry.imageStudioController.handleImagesSelected(uris)
                }
            }
            sources(savedInstanceState, KEY_STUDIO_VIDEO_URIS)?.let { uriStrings ->
                val uris = uriStrings.map { it.toUri() }
                if (uris.isNotEmpty() && registry.isVideoStudioControllerInitialized) {
                    registry.videoStudioController.handleVideosSelected(uris)
                }
            }
            source(savedInstanceState, KEY_UPSCALER_URI)?.let { uriStr ->
                if (targetScreen == ScreenState.IMAGE_UPSCALER) activity.workspaceHost.getOrInflateImageUpscaler()
                if (registry.isImageUpscalerControllerInitialized) registry.imageUpscalerController.handleImageSelected(uriStr.toUri())
            }
            source(savedInstanceState, KEY_MOTION_LAB_URI)?.let { uriStr ->
                if (targetScreen == ScreenState.MOTION_LAB) activity.workspaceHost.getOrInflateMotionLab()
                if (registry.isMotionLabControllerInitialized) registry.motionLabController.setSource(uriStr.toUri())
            }
            savedInstanceState.getString(KEY_DOC_SCANNER_SESSION_ID)?.let { sessionId ->
                if (targetScreen in listOf(
                        ScreenState.DOCUMENT_SCANNER_ENTRY,
                        ScreenState.DOCUMENT_SCANNER_CAMERA,
                        ScreenState.DOCUMENT_SCANNER_PAGES,
                        ScreenState.DOCUMENT_SCANNER_EDITOR,
                        ScreenState.DOCUMENT_SCANNER_EXPORT
                    )
                ) {
                    activity.workspaceHost.getOrInflateDocScanner()
                }
                if (registry.isDocScannerControllerInitialized) {
                    val retained = androidx.lifecycle.ViewModelProvider(activity)[ScannerRecreationStore::class.java].peek(sessionId)
                    registry.docScannerController.resumeSession(sessionId,
                        savedInstanceState.getInt(KEY_DOC_SCANNER_PAGE_INDEX, -1).takeIf { it >= 0 }, retained)
                }
            }
            source(savedInstanceState, KEY_BG_REMOVER_URI)?.let { uriStr ->
                if (targetScreen == ScreenState.BACKGROUND_REMOVER) activity.workspaceHost.getOrInflateBackgroundRemover()
                if (registry.isBackgroundRemoverControllerInitialized) registry.backgroundRemoverController.handleImageSelected(uriStr.toUri())
            }
            source(savedInstanceState, KEY_IMAGE_QUALITY_URI)?.let { uriStr ->
                if (registry.isImageQualityControllerInitialized) registry.imageQualityController.handleImageSelected(uriStr.toUri())
            }

            restoreScreenNavigation(activity, savedInstanceState, targetScreen, toolMode, registry)
            if (savedInstanceState.getBoolean(KEY_SOURCE_RESELECT, false)) {
                android.widget.Toast.makeText(activity, "Some sources exceeded the restoration limit; select them again", android.widget.Toast.LENGTH_LONG).show()
            }
            // Rebuild the screen first; route entry can mutate the stack as a side effect.
            // Then install the original validated logical history, not synthetic entry history.
            NavigationHistory.decode(savedInstanceState.getStringArrayList(KEY_NAVIGATION_HISTORY))?.forRecreation()?.let(nav::restoreHistory)

            if (savedInstanceState.getBoolean(KEY_SETTINGS_OPEN, false) || pendingSeamlessSettingsRestore) {
                val scrollY = if (pendingSeamlessSettingsRestore) {
                    pendingSeamlessSettingsScrollY
                } else {
                    savedInstanceState.getInt(KEY_SETTINGS_SCROLL_Y, 0)
                }
                pendingSeamlessSettingsRestore = false
                pendingSeamlessSettingsScrollY = 0
                activity.openSettingsOverlay(animate = false, restoreScrollY = scrollY)
            }
        } finally {
            nav.isRestoringState = false
        }
    }

    private fun restoreScreenNavigation(
        activity: MainActivity,
        savedInstanceState: Bundle,
        targetScreen: ScreenState,
        toolMode: ToolMode,
        registry: MainWorkspaceRegistry
    ) {
        val nav = activity.navigationController
        when (targetScreen) {
            ScreenState.HOME -> nav.showHomeScreen()
            ScreenState.TOOLS -> nav.showToolsScreen()
            ScreenState.LIBRARY -> nav.showLibraryScreen()
            ScreenState.TOOL -> {
                nav.showToolScreen {
                    activity.toolSessionManager.configureToolUI(toolMode)
                    activity.toolSessionManager.restoreToolState(activity.toolSessionManager.currentState)
                }
            }
            ScreenState.IMAGE_STUDIO -> registry.openImageStudio()
            ScreenState.VIDEO_STUDIO -> registry.openVideoStudio()
            ScreenState.QR_STUDIO -> registry.openQrStudio(freshSession = false)
            ScreenState.IMAGE_UPSCALER -> registry.openImageUpscaler()
            ScreenState.DOCUMENT_SCANNER_ENTRY,
            ScreenState.DOCUMENT_SCANNER_CAMERA,
            ScreenState.DOCUMENT_SCANNER_PAGES,
            ScreenState.DOCUMENT_SCANNER_EDITOR,
            ScreenState.DOCUMENT_SCANNER_EXPORT -> registry.openDocumentScanner()
            ScreenState.BACKGROUND_REMOVER -> registry.openBackgroundRemover()
            ScreenState.IMAGE_QUALITY -> registry.openImageQuality()
            ScreenState.MOTION_LAB -> registry.openMotionLab()
            ScreenState.PROVENANCE -> {
                // Opening Provenance resets its controller; restore the source only after activation.
                registry.openProvenance()
                source(savedInstanceState, KEY_PROVENANCE_URI)?.let { source ->
                    if (registry.isProvenanceControllerInitialized) registry.provenanceController.handleFileSelected(source.toUri())
                }
            }
            ScreenState.PDF_SIGNATURE -> registry.openPdfSignature()
            ScreenState.PDF_UNLOCK -> registry.openPdfUnlock()
            ScreenState.PDF_STUDIO -> registry.openPdfStudio()
            ScreenState.PDF_WATERMARK -> registry.openPdfWatermark()
            ScreenState.PDF_EXTRACT_TEXT -> registry.openPdfExtractText()
            ScreenState.PDF_EXTRACT_PAGES -> registry.openPdfExtractPages()
            ScreenState.PDF_FLATTEN -> registry.openPdfFlatten()
            ScreenState.PDF_IMPOSITION -> registry.openPdfImposition()
            ScreenState.PDF_QUICK_TOOL -> {
                val restoredMode = savedInstanceState.getString(KEY_PDF_QUICK_MODE)
                    ?.let { runCatching { PdfQuickToolController.QuickMode.valueOf(it) }.getOrNull() }
                    ?: PdfQuickToolController.QuickMode.MERGE
                registry.openPdfQuickTool(restoredMode)
                val sources = savedInstanceState.getStringArrayList(KEY_PDF_QUICK_SOURCES)
                if (sources != null && sources.size in 1..64 && WorkspaceSavedSources.acceptList(sources)) {
                    val uris = sources.map { it.toUri() }
                    if (uris.all { it.scheme == "content" } && activity.pdfSuiteCoordinator.isQuickToolControllerInitialized) {
                        val persisted = activity.contentResolver.persistedUriPermissions.filter { it.isReadPermission }.map { it.uri }.toSet()
                        if (uris.all { it in persisted }) {
                            val draft = savedInstanceState.getIntArray(KEY_PDF_PAGE_DRAFT)?.let { pages ->
                                PdfPageDraft(savedInstanceState.getInt(KEY_PDF_PAGE_COUNT), pages.toList(),
                                    savedInstanceState.getString(KEY_PDF_PAGE_OPTION).orEmpty(),
                                    savedInstanceState.getString(KEY_PDF_PAGE_RANGE).orEmpty(),
                                    savedInstanceState.getStringArrayList(KEY_PDF_PAGE_HASHES).orEmpty())
                            }
                            activity.pdfSuiteCoordinator.quickToolController.restoreSources(uris, draft)
                        } else {
                            android.widget.Toast.makeText(activity, R.string.pdf_restore_source_required, android.widget.Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
            ScreenState.MARKDOWN_VIEWER -> {
                val mdUriStr = source(savedInstanceState, KEY_MARKDOWN_URI)
                val mdFilePath = source(savedInstanceState, KEY_MARKDOWN_FILE_PATH)
                val draft = androidx.lifecycle.ViewModelProvider(activity)[com.veilframe.app.markdown.MarkdownDraftStore::class.java].consume()
                when {
                    draft != null && registry.isMarkdownViewerControllerInitialized -> {
                        nav.showMarkdownViewerScreen()
                        registry.markdownViewerController.restoreDraft(draft)
                    }
                    mdFilePath != null -> registry.openMarkdownViewer(File(mdFilePath))
                    mdUriStr != null -> registry.openMarkdownViewer(mdUriStr.toUri())
                    else -> nav.showMarkdownViewerScreen()
                }
            }
        }
    }
}
