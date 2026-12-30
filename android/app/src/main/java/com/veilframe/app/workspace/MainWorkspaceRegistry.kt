package com.veilframe.app.workspace

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.view.View
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.veilframe.app.MainActivity
import com.veilframe.app.VeilFrameProcessingService
import com.veilframe.app.databinding.ActivityMainBinding
import androidx.compose.ui.platform.ComposeView
import com.veilframe.app.document.DocumentScannerController
import com.veilframe.app.launchers.MainActivityLaunchers
import com.veilframe.app.logging.ConsoleLogController
import com.veilframe.app.markdown.MarkdownTheme
import com.veilframe.app.markdown.MarkdownViewerController
import com.veilframe.app.media.BackgroundRemoverController
import com.veilframe.app.media.ImageQualityController
import com.veilframe.app.media.ImageStudioController
import com.veilframe.app.media.JobState
import com.veilframe.app.media.MotionLabController
import com.veilframe.app.media.ProvenanceController
import com.veilframe.app.media.SafDestinationManager
import com.veilframe.app.media.VideoPlayerController
import com.veilframe.app.media.VideoStudioController
import com.veilframe.app.navigation.MainNavigationController
import com.veilframe.app.navigation.ScreenState
import com.veilframe.app.navigation.ToolWorkStateContract
import com.veilframe.app.pdf.PdfQuickToolController
import com.veilframe.app.pdf.PdfSignatureController
import com.veilframe.app.pdf.PdfSuiteCoordinator
import com.veilframe.app.pdf.PdfUnlockController
import com.veilframe.app.qr.ui.QrStudioController
import com.veilframe.app.qr.ui.QrStudioViewModel
import com.veilframe.app.storage.SafStorageManager
import com.veilframe.app.tools.ToolExecutionController
import com.veilframe.app.tools.ToolMode
import com.veilframe.app.tools.ToolSessionManager
import com.veilframe.app.tools.ToolUsageTracker
import com.veilframe.app.upscale.ui.ImageUpscalerController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File

/**
 * Owns construction, lazy ViewStub initialization, navigation opening, back handling,
 * and resource teardown across all VeilFrame media, CV, PDF, and QR studio workspaces.
 */
class MainWorkspaceRegistry(
    private val activity: MainActivity,
    private val binding: ActivityMainBinding,
    private val safStorageManager: SafStorageManager,
    private val consoleLogController: ConsoleLogController,
    private val launchers: MainActivityLaunchers,
    private val shareStudioFile: (File, String, Uri?) -> Unit
) {
    private lateinit var navigationController: MainNavigationController
    private lateinit var toolSessionManager: ToolSessionManager
    private lateinit var toolExecutionController: ToolExecutionController
    private lateinit var pdfSuiteCoordinator: PdfSuiteCoordinator
    private lateinit var workspaceHost: WorkspaceHost

    lateinit var safDestinationManager: SafDestinationManager
        private set
    lateinit var videoPlayerController: VideoPlayerController
        private set
    lateinit var imageStudioController: ImageStudioController
        private set
    lateinit var videoStudioController: VideoStudioController
        private set
    lateinit var imageUpscalerController: ImageUpscalerController
        private set
    lateinit var markdownViewerController: MarkdownViewerController
        private set
    lateinit var docScannerController: DocumentScannerController
        private set
    lateinit var backgroundRemoverController: BackgroundRemoverController
        private set
    lateinit var motionLabController: MotionLabController
        private set
    lateinit var imageQualityController: ImageQualityController
        private set
    lateinit var provenanceController: ProvenanceController
        private set
    lateinit var qrStudioController: QrStudioController
        private set
    lateinit var pdfSignatureController: PdfSignatureController
        private set
    lateinit var pdfUnlockController: PdfUnlockController
        private set

    val isImageStudioControllerInitialized: Boolean get() = ::imageStudioController.isInitialized
    val isVideoStudioControllerInitialized: Boolean get() = ::videoStudioController.isInitialized
    val isImageUpscalerControllerInitialized: Boolean get() = ::imageUpscalerController.isInitialized
    val isMarkdownViewerControllerInitialized: Boolean get() = ::markdownViewerController.isInitialized
    val isDocScannerControllerInitialized: Boolean get() = ::docScannerController.isInitialized
    val isBackgroundRemoverControllerInitialized: Boolean get() = ::backgroundRemoverController.isInitialized
    val isMotionLabControllerInitialized: Boolean get() = ::motionLabController.isInitialized
    val isImageQualityControllerInitialized: Boolean get() = ::imageQualityController.isInitialized
    val isProvenanceControllerInitialized: Boolean get() = ::provenanceController.isInitialized
    val isQrStudioControllerInitialized: Boolean get() = ::qrStudioController.isInitialized
    val isPdfSignatureControllerInitialized: Boolean get() = ::pdfSignatureController.isInitialized
    val isPdfUnlockControllerInitialized: Boolean get() = ::pdfUnlockController.isInitialized
    val isMotionLabProcessing: Boolean get() = isMotionLabControllerInitialized && motionLabController.isProcessing

    private var backClearTimerJob: Job? = null
    private var lastNavClickTime = 0L

    fun createWorkspaceHost(): WorkspaceHost {
        return WorkspaceHost(
            binding = binding,
            onImageUpscalerInflated = ::initImageUpscaler,
            onDocScannerInflated = ::initDocScanner,
            onBackgroundRemoverInflated = ::initBackgroundRemover,
            onMotionLabInflated = ::initMotionLab,
            onProvenanceInflated = ::initProvenance,
            onPdfSignatureInflated = ::initPdfSignature,
            onPdfUnlockInflated = ::initPdfUnlock,
            onPdfStudioInflated = { pdfSuiteCoordinator.initPdfStudio(it) },
            onPdfWatermarkInflated = { pdfSuiteCoordinator.initPdfWatermark(it) },
            onPdfExtractTextInflated = { pdfSuiteCoordinator.initPdfExtractText(it) },
            onPdfExtractPagesInflated = { pdfSuiteCoordinator.initPdfExtractPages(it) },
            onPdfFlattenInflated = { pdfSuiteCoordinator.initPdfFlatten(it) },
            onPdfImpositionInflated = { pdfSuiteCoordinator.initPdfImposition(it) },
            onPdfQuickToolInflated = { pdfSuiteCoordinator.initPdfQuickTool(it) },
            onQrStudioInflated = ::initQrStudio
        ).also { workspaceHost = it }
    }

    fun bindDependencies(
        navigationController: MainNavigationController,
        toolSessionManager: ToolSessionManager,
        toolExecutionController: ToolExecutionController,
        pdfSuiteCoordinator: PdfSuiteCoordinator
    ) {
        this.navigationController = navigationController
        this.toolSessionManager = toolSessionManager
        this.toolExecutionController = toolExecutionController
        this.pdfSuiteCoordinator = pdfSuiteCoordinator
    }

    fun initEagerWorkspaces() {
        val scope = activity.lifecycleScope
        markdownViewerController = MarkdownViewerController(
            activity = activity,
            composeView = binding.composeMarkdownViewer,
            onNavigateBack = { navigationController.navigateBackFromWorkspace() },
            onOpenMarkdownFileRequest = { launchers.launchMarkdownPicker() },
            onSaveAsMarkdownRequest = { suggestedName, content ->
                launchers.launchMarkdownSaveAs(suggestedName, content)
            }
        ).apply { init() }

        safDestinationManager = SafDestinationManager(activity)
        videoPlayerController = VideoPlayerController(
            context = activity,
            textureView = null,
            scope = scope
        )

        imageStudioController = ImageStudioController(
            activity = activity,
            composeView = binding.composeImageStudio,
            safManager = safDestinationManager,
            scope = scope,
            onPickImageRequest = { launchers.launchImgStudioPicker() },
            onAddMoreImageRequest = { launchers.launchImgStudioAddMore() },
            onPickFolderRequest = { launchers.launchImgFolderPicker() },
            onExportFileRequest = { file ->
                val mime = safStorageManager.getExportMimeType(file)
                launchers.launchImgStudioExport(file, mime)
            },
            onShareFileRequest = { file, mime -> shareStudioFile(file, mime, null) },
            onNavigateHome = { navigationController.navigateBackFromWorkspace() }
        ).apply { initWorkspace() }

        videoStudioController = VideoStudioController(
            activity = activity,
            composeView = binding.composeVideoStudio,
            playerController = videoPlayerController,
            safManager = safDestinationManager,
            scope = scope,
            onPickVideoRequest = { launchers.launchVidStudioPicker() },
            onAddMoreVideoRequest = { launchers.launchVidStudioAddMore() },
            onPickAudioTracksRequest = { launchers.launchVidAudioOverlayPicker() },
            onPickFolderRequest = { launchers.launchVidFolderPicker() },
            onExportFileRequest = { file ->
                val mime = safStorageManager.getExportMimeType(file)
                launchers.launchVidStudioExport(file, mime)
            },
            onShareFileRequest = { file, mime -> shareStudioFile(file, mime, null) },
            onNavigateHome = { navigationController.navigateBackFromWorkspace() }
        ).apply { initWorkspace() }

        imageQualityController = ImageQualityController(
            activity = activity,
            composeView = binding.composeImageQuality,
            scope = scope,
            onPickPhotosRequest = { launchers.launchQualityPicker() },
            onPickFilesRequest = { launchers.launchQualityFilePicker() },
            onShareReportRequest = { reportText ->
                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "VeilFrame Image Quality Report")
                    putExtra(Intent.EXTRA_TEXT, reportText)
                }
                activity.startActivity(Intent.createChooser(sendIntent, "Share Quality Report"))
            },
            onNavigateBack = { navigationController.navigateBackFromWorkspace() }
        ).apply { init() }
    }

    private fun initImageUpscaler(composeView: ComposeView) {
        imageUpscalerController = ImageUpscalerController(
            activity = activity,
            composeView = composeView,
            onBackRequested = { navigationController.navigateBackFromWorkspace() },
            onPickImageRequested = { launchers.openImageUpscalerPicker() },
            onLog = { msg -> consoleLogController.log(msg) },
        ).apply {
            onImportCustomModelRequested = { launchers.launchModelPicker() }
            init()
        }
    }

    private fun initDocScanner(composeView: ComposeView) {
        docScannerController = DocumentScannerController(
            activity = activity,
            composeView = composeView,
            safStorageManager = safStorageManager,
            scope = activity.lifecycleScope,
            onTakePhotoRequest = { docScannerController.openCameraViewfinder() },
            onChoosePhotosRequest = { launchers.launchDocScannerPhotos() },
            onExportFileRequest = { file, mime -> launchers.launchDocScannerExport(file, mime) },
            onNavigateBack = { navigationController.navigateBackFromWorkspace() },
            onRequestCameraPermission = { launchers.launchDocScannerCameraPermission() }
        ).apply { init() }
    }

    private fun initMotionLab(composeView: ComposeView) {
        motionLabController = MotionLabController(
            activity = activity,
            composeView = composeView,
            scope = activity.lifecycleScope,
            onPickVideoRequest = { launchers.launchMotionLabPicker() },
            onNavigateBack = { navigationController.navigateBackFromWorkspace() }
        )
    }

    private fun initBackgroundRemover(composeView: ComposeView) {
        backgroundRemoverController = BackgroundRemoverController(
            activity = activity,
            composeView = composeView,
            scope = activity.lifecycleScope,
            onPickImageRequest = { launchers.launchBgRemoverPicker() },
            onExportPngRequest = { file, owned ->
                val mime = safStorageManager.getExportMimeType(file)
                launchers.launchBgRemoverExport(file, mime, owned)
            },
            onNavigateBack = { navigationController.navigateBackFromWorkspace() },
        ).apply { init() }
    }

    private fun initProvenance(composeView: ComposeView) {
        provenanceController = ProvenanceController(
            activity = activity,
            composeView = composeView,
            safStorageManager = safStorageManager,
            scope = activity.lifecycleScope,
            onPickFileRequest = { launchers.launchProvenancePicker() },
            onNavigateBack = { navigationController.navigateBackFromWorkspace() }
        ).apply { init() }
    }

    private fun initPdfSignature(composeView: ComposeView) {
        pdfSignatureController = PdfSignatureController(
            activity = activity,
            composeView = composeView,
            scope = activity.lifecycleScope,
            onPickPdfRequest = { launchers.launchPdfSignaturePicker() },
            onSavePdfRequest = { bytes, fileName -> launchers.launchPdfSignatureSave(fileName, bytes) },
            onNavigateBack = { navigationController.navigateBackFromWorkspace() },
            onImportCaCertRequest = { launchers.launchPdfCaCertPicker() },
            onOpenPdfStudio = { openPdfStudio() }
        ).apply { init() }
    }

    private fun initPdfUnlock(composeView: ComposeView) {
        pdfUnlockController = PdfUnlockController(
            activity = activity,
            composeView = composeView,
            scope = activity.lifecycleScope,
            onPickPdfRequest = { launchers.launchPdfUnlockPicker() },
            onSavePdfRequest = { bytes, fileName -> launchers.launchPdfUnlockSave(fileName, bytes) },
            onSavePdfFromDiskRequest = { file, fileName -> launchers.launchPdfUnlockSave(fileName, file) },
            onNavigateBack = { navigationController.navigateBackFromWorkspace() },
            onOpenPdfStudio = { openPdfStudio() }
        ).apply { init() }
    }

    private fun initQrStudio(composeView: ComposeView) {
        val vm = ViewModelProvider(activity)[QrStudioViewModel::class.java]
        qrStudioController = QrStudioController(
            activity = activity,
            composeView = composeView,
            vm = vm,
            onNavigateBack = { navigationController.navigateBackFromWorkspace() }
        )
    }

    fun canNavigate(): Boolean {
        if (::navigationController.isInitialized && navigationController.isRestoringState) return true
        val now = SystemClock.elapsedRealtime()
        if (now - lastNavClickTime < 500L) return false
        lastNavClickTime = now
        return true
    }

    fun clearBackTimer() {
        backClearTimerJob?.cancel()
        backClearTimerJob = null
    }

    private fun prepareWorkspaceNavigation(
        trackedTool: ToolUsageTracker.TrackedTool? = null,
        toolModeOverride: ToolMode? = null,
        discardPdfInactive: Boolean = false,
        block: () -> Unit
    ) {
        if (!canNavigate()) return
        clearBackTimer()
        pauseVideoPlayback()
        trackedTool?.let { ToolUsageTracker.recordToolLaunch(activity, it) }
        if (discardPdfInactive && ::pdfSuiteCoordinator.isInitialized) {
            pdfSuiteCoordinator.discardInactiveResources()
        }
        block()
        toolModeOverride?.let { toolSessionManager.currentToolMode = it }
    }

    fun openTool(toolMode: ToolMode) = prepareWorkspaceNavigation {
        navigationController.showToolScreen {
            toolSessionManager.configureToolUI(toolMode)
            toolSessionManager.restoreToolState(toolSessionManager.currentState)
        }
        consoleLogController.log("[UI] Opened ${toolSessionManager.getToolTitle(toolMode)} workspace.")
    }

    fun openImageStudio() = prepareWorkspaceNavigation(
        trackedTool = ToolUsageTracker.TrackedTool.IMAGE_STUDIO,
        toolModeOverride = ToolMode.IMAGE_COMPRESSOR
    ) {
        navigationController.showImageStudioScreen()
        consoleLogController.log("[UI] Opened Image Studio workspace.")
    }

    fun openVideoStudio() = prepareWorkspaceNavigation(
        trackedTool = ToolUsageTracker.TrackedTool.VIDEO_STUDIO,
        toolModeOverride = ToolMode.VIDEO_COMPRESSOR
    ) {
        navigationController.showVideoStudioScreen()
        consoleLogController.log("[UI] Opened Video Studio workspace.")
    }

    fun openImageUpscaler() = prepareWorkspaceNavigation(
        trackedTool = ToolUsageTracker.TrackedTool.IMAGE_UPSCALER,
        toolModeOverride = ToolMode.IMAGE_UPSCALER
    ) {
        navigationController.showImageUpscalerScreen()
        consoleLogController.log("[UI] Opened Image Upscaler workspace.")
    }

    fun openQrStudio(freshSession: Boolean = true) = prepareWorkspaceNavigation(
        trackedTool = ToolUsageTracker.TrackedTool.QR_STUDIO
    ) {
        workspaceHost.getOrInflateQrStudio()
        if (freshSession) {
            qrStudioController.startFreshSession()
        }
        navigationController.showQrStudioScreen()
        consoleLogController.log("[UI] Opened QR Studio workspace.")
    }

    fun openMarkdownViewer(uri: Uri, title: String? = null, printTheme: MarkdownTheme? = null) = prepareWorkspaceNavigation {
        navigationController.showMarkdownViewerScreen()
        markdownViewerController.openDocument(uri, title, printTheme)
        consoleLogController.log("[MARKDOWN] Opened viewer: ${title ?: uri.lastPathSegment}")
    }

    fun openMarkdownViewer(file: File, title: String? = null) = prepareWorkspaceNavigation {
        navigationController.showMarkdownViewerScreen()
        markdownViewerController.loadMarkdown(file, title)
        consoleLogController.log("[MARKDOWN] Opened viewer: ${file.name}")
    }

    fun openDocumentScanner() = prepareWorkspaceNavigation(
        trackedTool = ToolUsageTracker.TrackedTool.DOCUMENT_SCANNER
    ) {
        navigationController.showDocumentScannerScreen()
        consoleLogController.log("[UI] Opened Document Scanner workspace.")
    }

    fun openBackgroundRemover() = prepareWorkspaceNavigation {
        navigationController.showBackgroundRemoverScreen()
        consoleLogController.log("[UI] Opened BG Remover workspace.")
    }

    fun openMotionLab() = prepareWorkspaceNavigation {
        navigationController.showMotionLabScreen()
        workspaceHost.getOrInflateMotionLab()
        syncMotionLabIfActive()
        consoleLogController.log("[UI] Opened Motion Lab workspace.")
    }

    fun setMotionLabSource(uri: Uri) {
        workspaceHost.getOrInflateMotionLab()
        if (isMotionLabControllerInitialized) {
            motionLabController.setSource(uri)
        }
    }

    fun syncMotionLabIfActive() {
        if (isMotionLabControllerInitialized) {
            motionLabController.syncWithActiveService()
        }
    }

    fun openImageQuality() = prepareWorkspaceNavigation {
        navigationController.showImageQualityScreen()
        consoleLogController.log("[UI] Opened Image Quality Forensics workspace.")
    }

    fun openProvenance() = prepareWorkspaceNavigation {
        if (isProvenanceControllerInitialized) {
            provenanceController.reset()
        }
        navigationController.showProvenanceScreen()
        consoleLogController.log("[UI] Opened Provenance & Verify workspace.")
    }

    fun openPdfSignature() = prepareWorkspaceNavigation(discardPdfInactive = true) {
        workspaceHost.getOrInflatePdfSignature()
        navigationController.showPdfSignatureScreen()
        consoleLogController.log("[UI] Opened PDF Signature Validator workspace.")
    }

    fun openPdfUnlock() = prepareWorkspaceNavigation(discardPdfInactive = true) {
        workspaceHost.getOrInflatePdfUnlock()
        navigationController.showPdfUnlockScreen()
        consoleLogController.log("[UI] Opened PDF Unlock workspace.")
    }

    fun openPdfStudio() = pdfSuiteCoordinator.openPdfStudio()
    fun openPdfWatermark() = pdfSuiteCoordinator.openWatermark()
    fun openPdfExtractText() = pdfSuiteCoordinator.openExtractText()
    fun openPdfExtractPages() = pdfSuiteCoordinator.openExtractPages()
    fun openPdfFlatten() = pdfSuiteCoordinator.openFlatten()
    fun openPdfImposition() = pdfSuiteCoordinator.openImposition()
    fun openPdfQuickTool(mode: PdfQuickToolController.QuickMode) = pdfSuiteCoordinator.openQuickTool(mode)

    fun pauseVideoPlayback() {
        if (isVideoStudioControllerInitialized) {
            // videoPlayerController is initialized together with videoStudioController
            videoPlayerController.pause()
        } else if (::videoPlayerController.isInitialized) {
            videoPlayerController.pause()
        }
    }

    fun onStop() {
        workspaceHost.pause()
        if (isDocScannerControllerInitialized) {
            docScannerController.closeCameraViewfinder()
        }
    }

    fun scheduleBackClearWork() {
        clearBackTimer()
        val isVideoProcessing = isVideoStudioControllerInitialized && videoStudioController.isProcessing
        val isUpscalerProcessing = isImageUpscalerControllerInitialized && imageUpscalerController.isProcessing
        val isDocScannerProcessing = isDocScannerControllerInitialized && docScannerController.isBusyProcessing
        val isBgRemoverProcessing = isBackgroundRemoverControllerInitialized && backgroundRemoverController.isProcessing
        val isImageProcessing = isImageStudioControllerInitialized && imageStudioController.isProcessing
        val isMotionLabRunning = isMotionLabProcessing
        val isToolExecuting = ::toolExecutionController.isInitialized && toolExecutionController.isExecuting
        val isPdfSigProcessing = isPdfSignatureControllerInitialized && pdfSignatureController.isProcessing
        val isPdfUnlockProcessing = isPdfUnlockControllerInitialized && pdfUnlockController.isProcessing
        val isPdfSuiteProcessing = ::pdfSuiteCoordinator.isInitialized && pdfSuiteCoordinator.hasActiveProcessing()

        if (isVideoStudioControllerInitialized && !isVideoProcessing) videoStudioController.clear()
        if (::videoPlayerController.isInitialized && !isVideoProcessing) videoPlayerController.clearMedia()
        if (isImageStudioControllerInitialized && !isImageProcessing) imageStudioController.clear()
        if (isImageUpscalerControllerInitialized && !isUpscalerProcessing) imageUpscalerController.resetSession()
        if (isDocScannerControllerInitialized && !isDocScannerProcessing) docScannerController.release()
        if (isBackgroundRemoverControllerInitialized && !isBgRemoverProcessing) backgroundRemoverController.cleanup()
        if (isMotionLabControllerInitialized && !isMotionLabRunning) motionLabController.reset()
        if (isProvenanceControllerInitialized) provenanceController.reset()
        if (isImageQualityControllerInitialized) imageQualityController.discardAndReleaseAllResources()
        if (isMarkdownViewerControllerInitialized) markdownViewerController.clear()
        if (isPdfSignatureControllerInitialized && !isPdfSigProcessing) pdfSignatureController.discardAndReleaseAllResources()
        if (isPdfUnlockControllerInitialized && !isPdfUnlockProcessing) pdfUnlockController.discardAndReleaseAllResources()
        if (::pdfSuiteCoordinator.isInitialized) pdfSuiteCoordinator.discardInactiveResources()

        if (!isUpscalerProcessing && !isDocScannerProcessing && !isBgRemoverProcessing &&
            !isVideoProcessing && !isImageProcessing && !isMotionLabRunning &&
            !isToolExecuting && !isPdfSigProcessing && !isPdfUnlockProcessing && !isPdfSuiteProcessing
        ) {
            workspaceHost.pause()
        }
        if (!isToolExecuting) {
            toolSessionManager.clearCurrentTool()
        }
        activity.lifecycleScope.launch(Dispatchers.IO) {
            try {
                File(activity.cacheDir, "temp_drafts").deleteRecursively()
                File(activity.cacheDir, "temp_renders").deleteRecursively()
            } catch (_: Exception) {}
        }
        consoleLogController.log("[SESSION] Cleared inactive media studio resources on Home.")
    }

    fun releaseAllOnDestroy() {
        if (::toolExecutionController.isInitialized) toolExecutionController.release()
        if (isDocScannerControllerInitialized) docScannerController.release()
        if (isMotionLabControllerInitialized && !activity.isChangingConfigurations) motionLabController.cancel()
        if (isImageStudioControllerInitialized) imageStudioController.release()
        if (isVideoStudioControllerInitialized) videoStudioController.release()
        if (::videoPlayerController.isInitialized) videoPlayerController.release()
        if (isImageUpscalerControllerInitialized) imageUpscalerController.release()
        if (isMarkdownViewerControllerInitialized) {
            if (activity.isChangingConfigurations && currentScreenOrNull() == ScreenState.MARKDOWN_VIEWER) {
                androidx.lifecycle.ViewModelProvider(activity)[com.veilframe.app.markdown.MarkdownDraftStore::class.java]
                    .replace(markdownViewerController.snapshotDraft())
            }
            markdownViewerController.release()
        }
        if (isBackgroundRemoverControllerInitialized) backgroundRemoverController.cleanup()
        if (isPdfSignatureControllerInitialized) pdfSignatureController.discardAndReleaseAllResources()
        if (isPdfUnlockControllerInitialized) pdfUnlockController.discardAndReleaseAllResources()
        if (::pdfSuiteCoordinator.isInitialized) pdfSuiteCoordinator.discardAllResources()
        if (isQrStudioControllerInitialized) qrStudioController.onDestroy(
            preserveDraft = activity.isChangingConfigurations && currentScreenOrNull() == ScreenState.QR_STUDIO
        )
        if (isImageQualityControllerInitialized) imageQualityController.discardAndReleaseAllResources()
        if (isProvenanceControllerInitialized) provenanceController.reset()
        workspaceHost.onDestroy()
    }

    private fun currentScreenOrNull(): ScreenState? =
        if (::navigationController.isInitialized) navigationController.currentScreen else null

    fun getActiveToolWorkContract(screen: ScreenState? = currentScreenOrNull()): ToolWorkStateContract? {
        return when (screen ?: return null) {
            ScreenState.VIDEO_STUDIO -> if (isVideoStudioControllerInitialized) videoStudioController else null
            ScreenState.IMAGE_STUDIO -> if (isImageStudioControllerInitialized) imageStudioController else null
            ScreenState.IMAGE_UPSCALER -> if (isImageUpscalerControllerInitialized) imageUpscalerController else null
            ScreenState.BACKGROUND_REMOVER -> if (isBackgroundRemoverControllerInitialized) backgroundRemoverController else null
            ScreenState.MOTION_LAB -> if (isMotionLabControllerInitialized) motionLabController else null
            ScreenState.QR_STUDIO -> if (isQrStudioControllerInitialized) qrStudioController else null
            ScreenState.PROVENANCE -> if (isProvenanceControllerInitialized) provenanceController else null
            ScreenState.IMAGE_QUALITY -> if (isImageQualityControllerInitialized) imageQualityController else null
            ScreenState.DOCUMENT_SCANNER_ENTRY,
            ScreenState.DOCUMENT_SCANNER_CAMERA,
            ScreenState.DOCUMENT_SCANNER_PAGES,
            ScreenState.DOCUMENT_SCANNER_EDITOR,
            ScreenState.DOCUMENT_SCANNER_EXPORT -> if (isDocScannerControllerInitialized) docScannerController else null
            ScreenState.TOOL -> if (::toolExecutionController.isInitialized) toolExecutionController else null
            ScreenState.PDF_SIGNATURE -> if (isPdfSignatureControllerInitialized) pdfSignatureController else null
            ScreenState.PDF_UNLOCK -> if (isPdfUnlockControllerInitialized) pdfUnlockController else null
            ScreenState.PDF_STUDIO,
            ScreenState.PDF_WATERMARK,
            ScreenState.PDF_EXTRACT_TEXT,
            ScreenState.PDF_EXTRACT_PAGES,
            ScreenState.PDF_FLATTEN,
            ScreenState.PDF_IMPOSITION,
            ScreenState.PDF_QUICK_TOOL -> if (::pdfSuiteCoordinator.isInitialized) pdfSuiteCoordinator.getActiveToolWorkContract(screen) else null
            else -> null
        }
    }

    fun isMarkdownSearchActive(): Boolean =
        isMarkdownViewerControllerInitialized && markdownViewerController.isSearchActive()

    fun isMarkdownModified(): Boolean =
        isMarkdownViewerControllerInitialized && markdownViewerController.isModified()

    fun handleToolBackPressed(screen: ScreenState? = currentScreenOrNull()): Boolean {
        return when (screen) {
            ScreenState.BACKGROUND_REMOVER -> isBackgroundRemoverControllerInitialized && backgroundRemoverController.handleBackPressed()
            ScreenState.DOCUMENT_SCANNER_ENTRY,
            ScreenState.DOCUMENT_SCANNER_CAMERA,
            ScreenState.DOCUMENT_SCANNER_PAGES,
            ScreenState.DOCUMENT_SCANNER_EDITOR,
            ScreenState.DOCUMENT_SCANNER_EXPORT -> isDocScannerControllerInitialized && docScannerController.handleBackPressed()
            ScreenState.PDF_QUICK_TOOL -> (getActiveToolWorkContract(screen) as? PdfQuickToolController)
                ?.handlePlacementBack() == true
            ScreenState.QR_STUDIO -> isQrStudioControllerInitialized && qrStudioController.handleBackPressed()
            else -> false
        }
    }

    fun canHandleInnerToolBack(): Boolean {
        val current = currentScreenOrNull() ?: return false
        if (current == ScreenState.BACKGROUND_REMOVER && isBackgroundRemoverControllerInitialized && backgroundRemoverController.isRefineMode) {
            return true
        }
        if ((current == ScreenState.DOCUMENT_SCANNER_ENTRY ||
                current == ScreenState.DOCUMENT_SCANNER_CAMERA ||
                current == ScreenState.DOCUMENT_SCANNER_PAGES ||
                current == ScreenState.DOCUMENT_SCANNER_EDITOR ||
                current == ScreenState.DOCUMENT_SCANNER_EXPORT) &&
            isDocScannerControllerInitialized && docScannerController.isCameraOpen
        ) {
            return true
        }
        if (current == ScreenState.PDF_QUICK_TOOL) {
            return (getActiveToolWorkContract(current) as? PdfQuickToolController)?.placingSignatures == true
        }
        if (current == ScreenState.QR_STUDIO && isQrStudioControllerInitialized && qrStudioController.canHandleInnerBack()) {
            return true
        }
        return false
    }

    fun getInnerToolPredictiveView(): View? {
        if (currentScreenOrNull() == ScreenState.BACKGROUND_REMOVER &&
            isBackgroundRemoverControllerInitialized && backgroundRemoverController.isRefineMode
        ) {
            return backgroundRemoverController.getRefineDockView()
        }
        return null
    }

    fun handleInnerToolBackProgressed(progress: Float, edge: Int) {
        if (currentScreenOrNull() == ScreenState.BACKGROUND_REMOVER &&
            isBackgroundRemoverControllerInitialized && backgroundRemoverController.isRefineMode
        ) {
            backgroundRemoverController.handlePredictiveBackProgress(progress, edge)
        }
    }

    fun handleInnerToolBackCancelled() {
        if (currentScreenOrNull() == ScreenState.BACKGROUND_REMOVER &&
            isBackgroundRemoverControllerInitialized && backgroundRemoverController.isRefineMode
        ) {
            backgroundRemoverController.handlePredictiveBackCancelled()
        }
    }

    fun hasActiveProcessing(): Boolean {
        if (getActiveToolWorkContract()?.isProcessing == true) return true
        if (isVideoStudioControllerInitialized && videoStudioController.isProcessing) return true
        if (isImageStudioControllerInitialized && imageStudioController.isProcessing) return true
        if (isImageUpscalerControllerInitialized && imageUpscalerController.isProcessing) return true
        if (isBackgroundRemoverControllerInitialized && backgroundRemoverController.isProcessing) return true
        if (isMotionLabProcessing) return true
        if (isQrStudioControllerInitialized && qrStudioController.isProcessing) return true
        if (isDocScannerControllerInitialized && docScannerController.isBusyProcessing) return true
        if (::toolExecutionController.isInitialized && toolExecutionController.isExecuting) return true
        if (isPdfSignatureControllerInitialized && pdfSignatureController.isProcessing) return true
        if (isPdfUnlockControllerInitialized && pdfUnlockController.isProcessing) return true
        if (::pdfSuiteCoordinator.isInitialized && pdfSuiteCoordinator.hasActiveProcessing()) return true
        if (VeilFrameProcessingService.activeJob?.state == JobState.RUNNING) return true
        return false
    }

    fun cancelAllActiveProcessing() {
        getActiveToolWorkContract()?.discardAndReleaseAllResources()
        if (VeilFrameProcessingService.activeJob?.state == JobState.RUNNING) {
            VeilFrameProcessingService.cancelProcessing(activity)
        }
    }
}
