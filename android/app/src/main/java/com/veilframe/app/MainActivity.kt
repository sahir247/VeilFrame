package com.veilframe.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Trace
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import com.veilframe.app.databinding.*
import com.veilframe.app.document.DocumentScannerController
import com.veilframe.app.launchers.MainActivityLaunchers
import com.veilframe.app.logging.ConsoleLogController
import com.veilframe.app.markdown.MarkdownViewerController
import com.veilframe.app.media.BackgroundRemoverController
import com.veilframe.app.media.ImageQualityController
import com.veilframe.app.media.ImageStudioController
import com.veilframe.app.media.MotionLabController
import com.veilframe.app.media.ProvenanceController
import com.veilframe.app.media.VideoStudioController
import com.veilframe.app.navigation.MainActivityIntentHandler
import com.veilframe.app.navigation.MainNavigationController
import com.veilframe.app.navigation.ScreenState
import com.veilframe.app.navigation.ToolDispatchTarget
import com.veilframe.app.navigation.ToolOperation
import com.veilframe.app.navigation.ToolOperationDispatcher
import com.veilframe.app.navigation.ToolWorkStateContract
import com.veilframe.app.navigation.WorkspaceRoute
import com.veilframe.app.pdf.PdfQuickToolController
import com.veilframe.app.pdf.PdfSignatureController
import com.veilframe.app.pdf.PdfSuiteCoordinator
import com.veilframe.app.pdf.PdfUnlockController
import com.veilframe.app.qr.ui.QrStudioController
import com.veilframe.app.settings.ThemeSettingsManager
import com.veilframe.app.storage.SafStorageManager
import com.veilframe.app.tools.BundleReviewDialogCoordinator
import com.veilframe.app.tools.ToolExecutionController
import com.veilframe.app.tools.ToolMode
import com.veilframe.app.tools.ToolSessionManager
import com.veilframe.app.tools.ToolTargetSelectionCoordinator
import com.veilframe.app.ui.MainShellUiBinder
import com.veilframe.app.ui.dialogs.MainDialogHelper
import com.veilframe.app.ui.haptics.SliderHapticsHelper
import com.veilframe.app.ui.intake.HomeFileIntakeCoordinator
import com.veilframe.app.ui.intake.HomeIntakeSource
import com.veilframe.app.ui.library.LibraryCoordinator
import com.veilframe.app.ui.motion.VeilFrameInteraction
import com.veilframe.app.ui.picker.SharedSourcePickerSheet
import com.veilframe.app.ui.settings.SettingsOverlayCoordinator
import com.veilframe.app.ui.theme.ShellThemeStyler
import com.veilframe.app.updates.AppUpdateManager
import com.veilframe.app.upscale.ui.ImageUpscalerController
import com.veilframe.app.util.AppVersionProvider
import com.veilframe.app.workspace.MainWorkspaceRegistry
import com.veilframe.app.workspace.WorkspaceHost
import java.io.File

/**
 * VeilFrame Mobile Hub shell Activity.
 * Coordinates startup wiring, lifecycle hooks, and delegates feature workspaces,
 * state persistence, file intake, target indexing, and bundle review to dedicated coordinators.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    // Core Shell Coordinators
    internal lateinit var safStorageManager: SafStorageManager
    internal lateinit var consoleLogController: ConsoleLogController
    internal lateinit var workspaceHost: WorkspaceHost
    internal lateinit var navigationController: MainNavigationController
    internal lateinit var toolSessionManager: ToolSessionManager
    internal lateinit var pdfSuiteCoordinator: PdfSuiteCoordinator
    internal lateinit var homeFileIntakeCoordinator: HomeFileIntakeCoordinator

    private lateinit var toolExecutionController: ToolExecutionController
    private lateinit var appUpdateManager: AppUpdateManager
    private lateinit var libraryCoordinator: LibraryCoordinator
    internal lateinit var settingsOverlayCoordinator: SettingsOverlayCoordinator
    private lateinit var workspaceRegistry: MainWorkspaceRegistry
    private lateinit var bundleReviewCoordinator: BundleReviewDialogCoordinator
    private lateinit var targetSelectionCoordinator: ToolTargetSelectionCoordinator

    private var isConsoleExpanded: Boolean = false
    private var homeScrollTopSignal by androidx.compose.runtime.mutableIntStateOf(0)
    private var toolsScrollTopSignal by androidx.compose.runtime.mutableIntStateOf(0)
    private var libraryScrollTopSignal by androidx.compose.runtime.mutableIntStateOf(0)

    // Activity Result Launchers (registered before STARTED)
    internal val launchers = MainActivityLaunchers(this)

    // Delegated Feature Workspace Controllers (preserved for internal/launcher/intent callers)
    internal val imageStudioController: ImageStudioController get() = workspaceRegistry.imageStudioController
    internal val videoStudioController: VideoStudioController get() = workspaceRegistry.videoStudioController
    internal val imageUpscalerController: ImageUpscalerController get() = workspaceRegistry.imageUpscalerController
    internal val markdownViewerController: MarkdownViewerController get() = workspaceRegistry.markdownViewerController
    internal val docScannerController: DocumentScannerController get() = workspaceRegistry.docScannerController
    internal val backgroundRemoverController: BackgroundRemoverController get() = workspaceRegistry.backgroundRemoverController
    internal val motionLabController: MotionLabController get() = workspaceRegistry.motionLabController
    internal val imageQualityController: ImageQualityController get() = workspaceRegistry.imageQualityController
    internal val provenanceController: ProvenanceController get() = workspaceRegistry.provenanceController
    internal val qrStudioController: QrStudioController get() = workspaceRegistry.qrStudioController
    val pdfSignatureController: PdfSignatureController get() = workspaceRegistry.pdfSignatureController
    val pdfUnlockController: PdfUnlockController get() = workspaceRegistry.pdfUnlockController

    val isQrStudioControllerInitialized: Boolean get() = workspaceRegistry.isQrStudioControllerInitialized
    val isPdfSignatureControllerInitialized: Boolean get() = workspaceRegistry.isPdfSignatureControllerInitialized
    val isPdfUnlockControllerInitialized: Boolean get() = workspaceRegistry.isPdfUnlockControllerInitialized
    val isMotionLabControllerInitialized: Boolean get() = workspaceRegistry.isMotionLabControllerInitialized
    val isMotionLabProcessing: Boolean get() = workspaceRegistry.isMotionLabProcessing
    fun syncMotionLabIfActive() = workspaceRegistry.syncMotionLabIfActive()

    private inline fun <T> traceStartup(name: String, block: () -> T): T {
        Trace.beginSection(name)
        return try {
            block()
        } finally {
            Trace.endSection()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MainActivityStateCoordinator.cleanupOrphanedCacheAsync(cacheDir, lifecycleScope)

        traceStartup("VF.PDFBox.resources") {
            com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(applicationContext)
        }
        traceStartup("VF.crypto.provider") {
            try {
                java.security.Security.removeProvider("BC")
                java.security.Security.insertProviderAt(org.bouncycastle.jce.provider.BouncyCastleProvider(), 1)
            } catch (_: Exception) {}
        }

        ThemeSettingsManager.applyActivityTheme(this)
        traceStartup("VF.inflate.MainActivity") {
            binding = ActivityMainBinding.inflate(layoutInflater)
            setContentView(binding.root)
        }
        ShellThemeStyler.apply(this, binding)
        ThemeSettingsManager.applySystemBarAppearance(this)
        MainActivityStateCoordinator.applySeamlessSettingsPreDrawIfNeeded(savedInstanceState, binding)
        ThemeSettingsManager.applyTypography(this)

        val prefs = getSharedPreferences("veilframe_prefs", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("has_prompted_notification_permission", false)) {
            prefs.edit().putBoolean("has_prompted_notification_permission", true).apply()
            launchers.launchNotificationPermission()
        }

        initSubControllers()
        MainShellUiBinder.bindSettingsMetadataLabels(this, settingsOverlayCoordinator)
        MainShellUiBinder.bindWindowInsets(binding, resources, workspaceHost)

        traceStartup("VF.workspaces.init") { workspaceRegistry.initEagerWorkspaces() }
        traceStartup("VF.listeners.init") { setupListeners() }
        traceStartup("VF.interactions.bind") { VeilFrameInteraction.bindWorkspace(binding.root) }
        traceStartup("VF.haptics.scan") { SliderHapticsHelper.attachRecursively(binding.root) }

        MainShellUiBinder.bindInstalledVersionStatus(this, settingsOverlayCoordinator)
        consoleLogController.log("[SYS] Initialized VeilFrame ${AppVersionProvider.getVersionName(this)} Native Core Runtime")
        consoleLogController.log("[SYS] Native Media3, FFmpegKit 8.1.9, and AndroidX Privacy Engine active.")

        if (savedInstanceState != null) {
            libraryCoordinator.restoreState(savedInstanceState)
            MainActivityStateCoordinator.restoreInstanceState(this, savedInstanceState, workspaceRegistry)
        } else {
            navigationController.showHomeScreen()
            MainActivityStateCoordinator.consumePendingSeamlessSettingsScrollYIfAny()?.let { scrollY ->
                openSettingsOverlay(animate = false, restoreScrollY = scrollY)
            }
            MainActivityIntentHandler.handle(this, intent)
        }

        if (savedInstanceState == null) {
            appUpdateManager.checkForUpdates(isUserInitiated = false)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        MainActivityIntentHandler.handle(this, intent)
    }

    override fun onResume() {
        super.onResume()
        appUpdateManager.onResume()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (::navigationController.isInitialized && navigationController.isBlockingTouchForTransition()) {
            return true
        }
        if (ev.action == MotionEvent.ACTION_DOWN) {
            val v = currentFocus
            if (v is EditText) {
                val outRect = android.graphics.Rect()
                v.getGlobalVisibleRect(outRect)
                if (!outRect.contains(ev.rawX.toInt(), ev.rawY.toInt())) {
                    v.clearFocus()
                    val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                    imm?.hideSoftInputFromWindow(v.windowToken, 0)
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onPause() {
        if (::navigationController.isInitialized) navigationController.resetRootTabGestures()
        super.onPause()
        workspaceRegistry.pauseVideoPlayback()
    }

    override fun onStop() {
        super.onStop()
        workspaceRegistry.onStop()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::navigationController.isInitialized) {
            navigationController.onDestroy()
        }
        launchers.releasePendingExports()
        bundleReviewCoordinator.dismiss()
        appUpdateManager.onDestroy()
        workspaceRegistry.releaseAllOnDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        MainActivityStateCoordinator.saveInstanceState(this, outState, binding, workspaceRegistry)
        libraryCoordinator.saveState(outState)
    }

    private fun initSubControllers() {
        safStorageManager = SafStorageManager(this)
        consoleLogController = ConsoleLogController(
            context = this,
            tvConsoleLog = binding.tvConsoleLog,
            scrollConsole = binding.scrollConsole,
            btnCopyLogs = binding.btnCopyLogs,
            btnClearLogs = binding.btnClearLogs,
            btnExpandLogs = binding.btnExpandLogs,
            onLogUpdated = { newLog -> toolSessionManager.currentState.consoleLogs = newLog }
        ).apply { init() }

        workspaceRegistry = MainWorkspaceRegistry(
            activity = this,
            binding = binding,
            safStorageManager = safStorageManager,
            consoleLogController = consoleLogController,
            launchers = launchers,
            shareStudioFile = { file, mime, explicitUri ->
                MainShellUiBinder.shareStudioFile(this, file, mime, explicitUri)
            }
        )
        workspaceHost = workspaceRegistry.createWorkspaceHost()

        navigationController = MainNavigationController(
            activity = this,
            binding = binding,
            workspaceHost = workspaceHost,
            onSaveActiveToolState = { toolSessionManager.saveCurrentToolState() },
            onPauseVideoPlayback = { workspaceRegistry.pauseVideoPlayback() },
            onHomeScreenEntered = { workspaceRegistry.scheduleBackClearWork() },
            onMarkdownBackPressed = {
                workspaceRegistry.isMarkdownViewerControllerInitialized &&
                    markdownViewerController.handleBackPressed()
            },
            onLibraryScreenEntered = { libraryCoordinator.refresh() }
        )

        pdfSuiteCoordinator = PdfSuiteCoordinator(
            activity = this,
            scope = lifecycleScope,
            workspaceHost = workspaceHost,
            navigationController = navigationController,
            safStorageManager = safStorageManager,
            onOpenPdfSignature = { openPdfSignature() },
            onOpenPdfUnlock = { openPdfUnlock() },
            onSaveActiveToolState = { toolSessionManager.saveCurrentToolState() },
            onPauseVideoPlayback = { workspaceRegistry.pauseVideoPlayback() },
            onClearBackTimer = { workspaceRegistry.clearBackTimer() },
            canNavigate = { workspaceRegistry.canNavigate() },
            log = { consoleLogController.log(it) }
        )

        toolSessionManager = ToolSessionManager(
            activity = this,
            binding = binding,
            safStorageManager = safStorageManager,
            onLog = { msg -> consoleLogController.log(msg) },
            onOpenFilePicker = { openFilePickerForCurrentTool() }
        ).apply { init() }

        toolExecutionController = ToolExecutionController(
            activity = this,
            binding = binding,
            sessionManager = toolSessionManager,
            safStorageManager = safStorageManager,
            scope = lifecycleScope,
            onOpenFilePicker = { openFilePickerForCurrentTool() },
            onOpenFolderPicker = { launchers.launchFolderPicker() },
            onLog = { msg ->
                consoleLogController.log(msg)
                toolSessionManager.appendCleanerLog(msg)
            },
            getImageStudioController = { if (workspaceRegistry.isImageStudioControllerInitialized) imageStudioController else null },
            getVideoStudioController = { if (workspaceRegistry.isVideoStudioControllerInitialized) videoStudioController else null }
        )

        workspaceRegistry.bindDependencies(
            navigationController = navigationController,
            toolSessionManager = toolSessionManager,
            toolExecutionController = toolExecutionController,
            pdfSuiteCoordinator = pdfSuiteCoordinator
        )
        navigationController.init()
        MainShellUiBinder.setupToolScrollDockBehavior(binding, resources, navigationController)

        appUpdateManager = AppUpdateManager(
            activity = this,
            binding = binding,
            safStorageManager = safStorageManager,
            scope = lifecycleScope,
            onLog = { msg -> consoleLogController.log(msg) }
        )

        libraryCoordinator = LibraryCoordinator(
            activity = this,
            feedbackAnchor = { binding.hostLibrary },
            safStorageManager = safStorageManager,
            scope = lifecycleScope,
            onResumeSession = { sessionId ->
                openDocumentScanner()
                docScannerController.resumeSession(sessionId)
            },
            onShareFile = { file, mime, contentUri ->
                MainShellUiBinder.shareStudioFile(this, file, mime, contentUri)
            },
            onExploreTools = { navigationController.showToolsScreen() }
        )

        settingsOverlayCoordinator = SettingsOverlayCoordinator(
            activity = this,
            composeSettingsView = binding.composeSettings,
            settingsContainer = binding.containerSettings,
            scrimSettings = binding.scrimSettings,
            rootCoordinator = binding.rootCoordinator,
            scope = lifecycleScope,
            onRecreateNeeded = { restoreScrollY ->
                MainActivityStateCoordinator.seamlessRecreateSettings(this, binding, restoreScrollY)
            },
            onOpenDiagnostics = { showDiagnosticsDialog() },
            onOpenOcrModels = {
                val repo = com.veilframe.app.ocr.OcrBackendCoordinator.packRepository(this)
                val dl = com.veilframe.app.ocr.OcrBackendCoordinator.packDownloadManager(this)
                com.veilframe.app.ocr.ui.OcrModelManagerDialog(this, lifecycleScope, repo, dl).show()
            },
            onCheckUpdates = { appUpdateManager.checkForUpdates(isUserInitiated = true) },
            onRepairApp = { appUpdateManager.repairApp() },
            onOpenUrl = { url -> MainShellUiBinder.openWebUrl(this, url) },
            onShowAbout = { MainDialogHelper.showAboutDialog(this) }
        )

        homeFileIntakeCoordinator = HomeFileIntakeCoordinator(
            activity = this,
            onLaunchPicker = { source ->
                when (source) {
                    HomeIntakeSource.PHOTO -> launchers.launchHomePhotoPicker()
                    HomeIntakeSource.VIDEO -> launchers.launchHomeVideoPicker()
                    HomeIntakeSource.DOC -> launchers.launchHomeDocPicker()
                    HomeIntakeSource.ANY -> launchers.launchHomeFilePicker()
                }
            }
        )

        bundleReviewCoordinator = BundleReviewDialogCoordinator(
            activity = this,
            toolSessionManager = toolSessionManager,
            scope = lifecycleScope,
            getLastGeneratedFile = { toolSessionManager.currentState.lastGeneratedFile },
            onExportReviewed = { reviewed, owned ->
                val mimeType = safStorageManager.getExportMimeType(reviewed)
                launchers.launchExportDocument(reviewed.name, mimeType, reviewed, owned)
            },
            onShareReviewed = { reviewed -> toolExecutionController.shareLastResult(reviewed) }
        )

        targetSelectionCoordinator = ToolTargetSelectionCoordinator(
            context = this,
            binding = binding,
            safStorageManager = safStorageManager,
            toolSessionManager = toolSessionManager,
            toolExecutionController = toolExecutionController,
            consoleLogController = consoleLogController,
            scope = lifecycleScope
        )
    }

    private fun setupListeners() {
        binding.btnSettings.setOnClickListener { openSettingsOverlay() }
        binding.btnToolSettings.setOnClickListener { openSettingsOverlay() }

        MainShellUiBinder.bindInteractiveBounceViews(binding)

        bindRootComposeTabs()

        binding.btnPickFolder.setOnClickListener { launchers.launchFolderPicker() }
        binding.btnPickFile.setOnClickListener { openFilePickerForCurrentTool() }
        binding.btnClearTarget.setOnClickListener { targetSelectionCoordinator.clearSelectedTargetWithCancel() }
        binding.btnChangeTarget.setOnClickListener { openFilePickerForCurrentTool() }

        binding.btnToggleConsole.setOnClickListener {
            isConsoleExpanded = !isConsoleExpanded
            binding.layoutConsoleBody.visibility = if (isConsoleExpanded) View.VISIBLE else View.GONE
            binding.btnToggleConsole.setIconResource(
                if (isConsoleExpanded) R.drawable.ic_expand_less else R.drawable.ic_expand_more
            )
        }

        binding.btnResultSave.setOnClickListener { bundleReviewCoordinator.launchExportCurrentArtifact() }
        binding.btnResultShare.setOnClickListener { bundleReviewCoordinator.launchShareCurrentArtifact() }
        binding.btnResultPreview.setOnClickListener {
            val file = toolSessionManager.currentState.lastGeneratedFile
            if (file != null && file.exists()) openMarkdownViewer(file)
        }

        binding.btnExecute.setOnClickListener { toolExecutionController.executeSelectedMode() }
        binding.btnExportResult.setOnClickListener { bundleReviewCoordinator.launchExportCurrentArtifact() }
        binding.btnShareResult.setOnClickListener { bundleReviewCoordinator.launchShareCurrentArtifact() }

        binding.composeMediaCleaner.apply {
            setViewCompositionStrategy(androidx.compose.ui.platform.ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                com.veilframe.app.ui.compose.theme.VeilFrameExpressiveTheme(context = this@MainActivity) {
                    com.veilframe.app.ui.compose.cleaner.MediaCleanerScreen(
                        state = toolSessionManager.cleanerComposeState,
                        onBack = { navigationController.navigateBackFromWorkspace() },
                        onOpenSettings = { openSettingsOverlay() },
                        onPickFolder = { launchers.launchFolderPicker() },
                        onPickFile = { openFilePickerForCurrentTool() },
                        onClearTarget = { targetSelectionCoordinator.clearSelectedTargetWithCancel() },
                        onSelectPreset = { toolSessionManager.selectPrimaryOption(it) },
                        onSelectFormat = { toolSessionManager.selectFormatOption(it) },
                        onSliderChange = { toolSessionManager.setCleanerSliderValue(it) },
                        onToggleBundleFullDepth = { toolSessionManager.setBundleFullDepth(it) },
                        onStepBundleDepth = { toolSessionManager.stepBundleDepth(it) },
                        onToggleSwitch = { slot, checked -> toolSessionManager.setSwitchOption(slot, checked) },
                        onExecute = { toolExecutionController.executeSelectedMode() },
                        onSaveResult = { bundleReviewCoordinator.launchExportCurrentArtifact() },
                        onShareResult = { bundleReviewCoordinator.launchShareCurrentArtifact() },
                        onPreviewResult = {
                            val file = toolSessionManager.currentState.lastGeneratedFile
                            if (file != null && file.exists()) openMarkdownViewer(file)
                        },
                    )
                }
            }
        }
    }

    private fun bindRootComposeTabs() {
        val quickTools = listOf(
            com.veilframe.app.ui.compose.home.HomeQuickTool(
                id = "video_cleaner",
                title = "Video Cleaner",
                subtitle = "Strip metadata & GPS tags",
                iconRes = R.drawable.ic_shield_video,
            ) { openTool(ToolMode.VIDEO_CLEANER) },
            com.veilframe.app.ui.compose.home.HomeQuickTool(
                id = "image_cleaner",
                title = "Image Cleaner",
                subtitle = "Remove EXIF & camera data",
                iconRes = R.drawable.ic_shield_image,
            ) { openTool(ToolMode.IMAGE_CLEANER) },
            com.veilframe.app.ui.compose.home.HomeQuickTool(
                id = "image_upscaler",
                title = "AI Upscaler",
                subtitle = "Enhance resolution offline",
                iconRes = R.drawable.ic_resize,
            ) { openImageUpscaler() },
            com.veilframe.app.ui.compose.home.HomeQuickTool(
                id = "ai_bundle",
                title = "Code Bundler",
                subtitle = "Package code for LLMs",
                iconRes = R.drawable.ic_tab_bundle,
            ) { openTool(ToolMode.AI_BUNDLE) },
        )

        binding.hostHome.onScrollToTop = { homeScrollTopSignal++ }
        binding.hostHome.composeView.setContent {
            com.veilframe.app.ui.compose.theme.VeilFrameExpressiveTheme(context = this@MainActivity) {
                com.veilframe.app.ui.compose.home.HomeComposeScreen(
                    intake = homeFileIntakeCoordinator.uiState,
                    quickTools = quickTools,
                    scrollToTopSignal = homeScrollTopSignal,
                    onPickPhoto = { launchers.launchHomePhotoPicker() },
                    onPickVideo = { launchers.launchHomeVideoPicker() },
                    onPickDocument = { launchers.launchHomeDocPicker() },
                    onBrowseAny = { launchers.launchHomeFilePicker() },
                    onChangeIntakeFile = { homeFileIntakeCoordinator.changeSource() },
                    onClearIntakeFile = { clearHomeFileIntake() },
                    onOpenToolsForIntake = homeFileIntakeCoordinator::showFileActions,
                    onSeeAllTools = { navigationController.showToolsScreen() },
                )
            }
        }

        binding.hostTools.onScrollToTop = { toolsScrollTopSignal++ }
        binding.hostTools.composeView.setContent {
            com.veilframe.app.ui.compose.theme.VeilFrameExpressiveTheme(context = this@MainActivity) {
                com.veilframe.app.ui.compose.tools.ToolsComposeScreen(
                    scrollToTopSignal = toolsScrollTopSignal,
                    onOpenOperation = ::openToolOperation,
                )
            }
        }

        binding.hostLibrary.onScrollToTop = { libraryScrollTopSignal++ }
        binding.hostLibrary.composeView.setContent {
            com.veilframe.app.ui.compose.theme.VeilFrameExpressiveTheme(context = this@MainActivity) {
                com.veilframe.app.ui.compose.library.LibraryComposeScreen(
                    state = libraryCoordinator.uiState,
                    scrollToTopSignal = libraryScrollTopSignal,
                    onSelectFilter = libraryCoordinator::selectFilter,
                    onResumeScan = libraryCoordinator::resumeScan,
                    onRequestDeleteScan = libraryCoordinator::requestDeleteScan,
                    onUndoDeleteScan = libraryCoordinator::undoDeleteScan,
                    onShareExport = libraryCoordinator::shareExport,
                    onDeleteExport = libraryCoordinator::deleteExport,
                    onExploreTools = libraryCoordinator::exploreTools,
                )
            }
        }
    }

    internal fun openToolOperation(operation: ToolOperation) {
        if (operation.id == "image_redact_pii") {
            openImageStudio()
            if (navigationController.currentScreen == ScreenState.IMAGE_STUDIO) launchers.launchRedactionPicker()
            return
        }
        when (val target = ToolOperationDispatcher.resolve(operation)) {
            is ToolDispatchTarget.Workspace -> openWorkspaceRoute(target.route)
            is ToolDispatchTarget.PdfQuick -> pdfSuiteCoordinator.openQuickTool(target.mode)
            is ToolDispatchTarget.PdfExtractText -> pdfSuiteCoordinator.openExtractText(target.preset)
            ToolDispatchTarget.PdfExtractPages -> pdfSuiteCoordinator.openExtractPages()
            ToolDispatchTarget.PdfWatermark -> pdfSuiteCoordinator.openWatermark()
            ToolDispatchTarget.PdfFlatten -> pdfSuiteCoordinator.openFlatten()
            ToolDispatchTarget.PdfImposition -> pdfSuiteCoordinator.openImposition()
            ToolDispatchTarget.PdfUnlock -> openPdfUnlock()
            ToolDispatchTarget.PdfSignature -> openPdfSignature()
        }
    }

    private fun openWorkspaceRoute(route: WorkspaceRoute) {
        when (route) {
            WorkspaceRoute.IMAGE_STUDIO -> openImageStudio()
            WorkspaceRoute.VIDEO_STUDIO -> openVideoStudio()
            WorkspaceRoute.QR_STUDIO -> openQrStudio()
            WorkspaceRoute.DOCUMENT_SCANNER -> openDocumentScanner()
            WorkspaceRoute.BACKGROUND_REMOVER -> openBackgroundRemover()
            WorkspaceRoute.MOTION_LAB -> openMotionLab()
            WorkspaceRoute.IMAGE_UPSCALER -> openImageUpscaler()
            WorkspaceRoute.IMAGE_CLEANER -> openTool(ToolMode.IMAGE_CLEANER)
            WorkspaceRoute.VIDEO_CLEANER -> openTool(ToolMode.VIDEO_CLEANER)
            WorkspaceRoute.IMAGE_QUALITY -> showImageQualitySourcePicker()
            WorkspaceRoute.FOLDER_SCANNER -> openTool(ToolMode.FOLDER_SCANNER)
            WorkspaceRoute.AI_BUNDLE -> openTool(ToolMode.AI_BUNDLE)
            WorkspaceRoute.MARKDOWN_STUDIO -> showMarkdownStudioEntryDialog()
            WorkspaceRoute.PROVENANCE -> openProvenance()
            WorkspaceRoute.PDF_SIGNATURE -> openPdfSignature()
            WorkspaceRoute.PDF_UNLOCK -> openPdfUnlock()
            WorkspaceRoute.PDF_STUDIO -> openPdfStudio()
        }
    }

    internal fun handleHomeFileIntake(uri: Uri, source: HomeIntakeSource = HomeIntakeSource.ANY) =
        homeFileIntakeCoordinator.handleHomeFileIntake(uri, source)
    internal fun clearHomeFileIntake() = homeFileIntakeCoordinator.clearHomeFileIntake()
    internal fun handleSingleFileSelected(uri: Uri) = targetSelectionCoordinator.handleSingleFileSelected(uri)
    internal fun handleFolderSelected(uri: Uri) = targetSelectionCoordinator.handleFolderSelected(uri)
    private fun openFilePickerForCurrentTool() = launchers.openFilePickerForCurrentTool(toolSessionManager.currentToolMode)

    private fun showImageQualitySourcePicker() {
        SharedSourcePickerSheet.newInstance(
            title = "Quality Inspector Source",
            mediaType = SharedSourcePickerSheet.MediaType.IMAGE_ONLY,
            isCameraEnabled = false,
            cameraDisabledReason = "Select an existing image from Photos or Files to inspect quality"
        ) { source ->
            openImageQuality()
            if (navigationController.currentScreen == ScreenState.IMAGE_QUALITY) {
                when (source) {
                    SharedSourcePickerSheet.SourceType.FILES -> launchers.launchQualityFilePicker()
                    SharedSourcePickerSheet.SourceType.PHOTOS -> launchers.launchQualityPicker()
                    SharedSourcePickerSheet.SourceType.CAMERA -> Unit
                }
            }
        }.show(supportFragmentManager, SharedSourcePickerSheet.TAG)
    }

    private fun showDiagnosticsDialog() {
        MainDialogHelper.showDiagnosticsDialog(this, consoleLogController)
    }

    private fun showMarkdownStudioEntryDialog() {
        MainDialogHelper.showMarkdownStudioEntryDialog(
            activity = this,
            onOpenExisting = { launchers.launchMarkdownPicker() },
            onCreateNew = {
                navigationController.showMarkdownViewerScreen()
                markdownViewerController.createNewDocument()
            }
        )
    }

    internal fun openSettingsOverlay(animate: Boolean = true, restoreScrollY: Int? = null) {
        settingsOverlayCoordinator.open(animate, restoreScrollY)
        navigationController.updateBackCallbackState()
    }

    internal fun closeSettingsOverlay(animate: Boolean = true) {
        settingsOverlayCoordinator.close(animate)
        navigationController.updateBackCallbackState()
    }

    internal fun isComposeCleanerMode(): Boolean =
        ::toolSessionManager.isInitialized && toolSessionManager.isComposeCleanerMode

    internal fun openTool(toolMode: ToolMode) = workspaceRegistry.openTool(toolMode)
    internal fun openImageStudio() = workspaceRegistry.openImageStudio()
    internal fun openVideoStudio() = workspaceRegistry.openVideoStudio()
    fun openImageUpscaler() = workspaceRegistry.openImageUpscaler()
    fun openQrStudio() = workspaceRegistry.openQrStudio()
    fun openMarkdownViewer(uri: Uri, title: String? = null) = workspaceRegistry.openMarkdownViewer(uri, title)
    fun openMarkdownViewer(file: File, title: String? = null) = workspaceRegistry.openMarkdownViewer(file, title)
    fun openDocumentScanner() = workspaceRegistry.openDocumentScanner()
    fun openBackgroundRemover() = workspaceRegistry.openBackgroundRemover()
    fun openMotionLab() = workspaceRegistry.openMotionLab()
    fun setMotionLabSource(uri: Uri) = workspaceRegistry.setMotionLabSource(uri)
    fun openImageQuality() = workspaceRegistry.openImageQuality()
    fun openProvenance() = workspaceRegistry.openProvenance()
    fun openPdfSignature() = workspaceRegistry.openPdfSignature()
    fun openPdfUnlock() = workspaceRegistry.openPdfUnlock()
    fun openPdfStudio() = workspaceRegistry.openPdfStudio()
    fun openPdfWatermark() = workspaceRegistry.openPdfWatermark()
    fun openPdfExtractText() = workspaceRegistry.openPdfExtractText()
    fun openPdfExtractPages() = workspaceRegistry.openPdfExtractPages()
    fun openPdfFlatten() = workspaceRegistry.openPdfFlatten()
    fun openPdfImposition() = workspaceRegistry.openPdfImposition()
    fun openPdfQuickTool(mode: PdfQuickToolController.QuickMode) = workspaceRegistry.openPdfQuickTool(mode)

    fun getActiveToolWorkContract(screen: ScreenState = navigationController.currentScreen): ToolWorkStateContract? =
        workspaceRegistry.getActiveToolWorkContract(screen)

    fun handleToolBackPressed(screen: ScreenState = navigationController.currentScreen): Boolean =
        workspaceRegistry.handleToolBackPressed(screen)

    fun isMarkdownSearchActive(): Boolean = workspaceRegistry.isMarkdownSearchActive()
    fun isMarkdownModified(): Boolean = workspaceRegistry.isMarkdownModified()
    fun canHandleInnerToolBack(): Boolean = workspaceRegistry.canHandleInnerToolBack()
    fun getInnerToolPredictiveView(): View? = workspaceRegistry.getInnerToolPredictiveView()
    fun handleInnerToolBackProgressed(progress: Float, edge: Int) =
        workspaceRegistry.handleInnerToolBackProgressed(progress, edge)

    fun handleInnerToolBackCancelled() = workspaceRegistry.handleInnerToolBackCancelled()
    fun hasActiveProcessing(): Boolean = workspaceRegistry.hasActiveProcessing()
    fun cancelAllActiveProcessing() = workspaceRegistry.cancelAllActiveProcessing()
}
