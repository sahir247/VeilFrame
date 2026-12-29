package com.veilframe.app.document

import android.annotation.SuppressLint
import com.google.android.material.color.MaterialColors
import com.veilframe.app.settings.ThemeSettingsManager
import android.content.ContentValues
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.PointF
import android.net.Uri
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.Toast
import androidx.camera.view.PreviewView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import com.veilframe.app.ui.compose.scanner.DocumentScannerCallbacks
import com.veilframe.app.ui.compose.scanner.DocumentScannerComposeScreen
import com.veilframe.app.ui.compose.scanner.DocumentScannerUiState
import com.veilframe.app.ui.compose.scanner.FocusRingEvent
import com.veilframe.app.ui.compose.scanner.ScannerFilterOption
import com.veilframe.app.ui.compose.scanner.ScannerFlashMode
import com.veilframe.app.ui.compose.scanner.ScannerShutterState
import com.veilframe.app.ui.compose.scanner.ScannerThumbnailUiItem
import com.veilframe.app.ui.compose.scanner.ScannerTrackingState
import com.veilframe.app.ui.compose.scanner.ScannerWmPosition
import com.veilframe.app.ui.compose.theme.VeilFrameExpressiveTheme
import com.veilframe.app.ui.views.DocumentQuadOverlayView
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.util.Size
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.UseCase
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import com.veilframe.app.cv.geometry.CameraIntrinsics
import com.veilframe.app.cv.geometry.OpticalMeasures
import kotlin.math.max
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.card.MaterialCardView
import com.veilframe.app.R
import com.veilframe.app.cv.core.BitmapBridge
import com.veilframe.app.cv.core.CvJob
import com.veilframe.app.cv.core.CvResult
import com.veilframe.app.cv.document.DocumentScanner
import com.veilframe.app.cv.document.QuadStabilizer
import com.veilframe.app.ui.compose.pdf.showDocumentExportComposeSheet
import com.veilframe.app.storage.SafStorageManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.opencv.core.Point
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Live document scanning output emitted from decoupled background analyzer.
 */
data class ScanResult(
    val corners: List<Point>?,
    val frameId: Long = 0L,
    val frameWidth: Int = 0,
    val frameHeight: Int = 0,
    val stabilizerState: QuadStabilizer.State = QuadStabilizer.State.SEARCHING,
    val cameraGeneration: Long = -1L,
)

internal val ScannerFilterOption.documentMode: DocumentScanner.DocumentMode
    get() = when (this) {
        ScannerFilterOption.CRISP -> DocumentScanner.DocumentMode.CLEAN_SCAN
        ScannerFilterOption.SHARP_TEXT -> DocumentScanner.DocumentMode.SHARP_TEXT
        ScannerFilterOption.INK_SAVING -> DocumentScanner.DocumentMode.INK_SAVING
        ScannerFilterOption.ENHANCED -> DocumentScanner.DocumentMode.ENHANCED
        ScannerFilterOption.BW -> DocumentScanner.DocumentMode.BLACK_AND_WHITE
        ScannerFilterOption.GRAYSCALE -> DocumentScanner.DocumentMode.GRAYSCALE
        ScannerFilterOption.RECEIPT -> DocumentScanner.DocumentMode.RECEIPT
        ScannerFilterOption.ID_DOC -> DocumentScanner.DocumentMode.ID_DOCUMENT
        ScannerFilterOption.WHITEBOARD -> DocumentScanner.DocumentMode.WHITEBOARD
        ScannerFilterOption.ORIGINAL, ScannerFilterOption.SEPIA, ScannerFilterOption.VINTAGE,
        ScannerFilterOption.COOL, ScannerFilterOption.WARM -> DocumentScanner.DocumentMode.ORIGINAL
    }

internal fun scannerFilterFor(mode: DocumentScanner.DocumentMode, preset: String): ScannerFilterOption =
    ScannerFilterOption.entries.firstOrNull { it.preset != "None" && it.preset == preset }
        ?: ScannerFilterOption.entries.firstOrNull { it.preset == "None" && it.documentMode == mode }
        ?: ScannerFilterOption.ORIGINAL

/**
 * Controller orchestrating the dedicated Document Scanner workspace:
 * - Dedicated CameraX viewfinder with real-time OpenCV quadrilateral tracking
 * - Pinch-to-zoom, zoom preset buttons, tap-to-focus with animated indicator, and lens flipping
 * - Rapid continuous multi-capture (burst scanning into session)
 * - Persistent Page Manager with visual horizontal thumbnail strip (reorder, rotate, duplicate, auto-crop, delete)
 * - Multi-format export pipeline (Single PDF, Separate PDFs, Image Sequence, Custom Paper Sizes & Margins)
 */
class DocumentScannerController(
    private val activity: AppCompatActivity,
    private val composeView: ComposeView,
    private val safStorageManager: SafStorageManager,
    private val scope: CoroutineScope,
    private val onTakePhotoRequest: () -> Unit,
    private val onChoosePhotosRequest: () -> Unit,
    private val onExportFileRequest: (File, String) -> Boolean,
    private val onNavigateBack: () -> Unit,
    private val onRequestCameraPermission: () -> Unit = {}
) : com.veilframe.app.navigation.ToolWorkStateContract {
    val session = DocumentSession()
    // Main-thread ownership token for asynchronous import, restore and discard.
    @Volatile private var sessionGeneration = 0L
    private var importJob: Job? = null
    private var restoreJob: Job? = null
    private var restoringSessionId: String? = null
    private var restoringPageIndex: Int? = null
    internal fun recoveryIdentity(): Pair<String, Int?>? = restoringSessionId?.let { it to restoringPageIndex }
    private var exportJob: Job? = null
    private var checkpointObserver: Job? = null
    // Decoupled live analyzer flow: 60fps UI observation without GC pressure
    private val _scannerState = MutableSharedFlow<ScanResult>(
        replay = 1,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val scannerState: SharedFlow<ScanResult> = _scannerState.asSharedFlow()

    private val isInternalProcessing = AtomicBoolean(false)
    private val viewfinderSessionId = java.util.concurrent.atomic.AtomicLong(0L)
    private var activeAnalysisJob: Job? = null
    private var frameIdCounter = 0L
    private var scannerJob: Job? = null
    private val segmentationService: com.veilframe.app.cv.segmentation.DocumentSegmentationService by lazy {
        com.veilframe.app.cv.segmentation.DocumentSegmentationService.getInstance(activity)
    }

    // CameraX runtime
    private var cameraProvider: ProcessCameraProvider? = null
    private var imageCapture: ImageCapture? = null
    @Volatile private var cameraMetering: ScannerMetering? = null
    private var meteringJob: Job? = null
    private var ownedCameraCases: List<UseCase> = emptyList()
    private var previewLoader: ScannerPagePreviewLoader? = null
    private var cameraPreviewView: PreviewView? = null
    private var quadOverlayView: DocumentQuadOverlayView? = null
    private val attemptedRecoveryRenders = mutableSetOf<String>()
    private var camera: Camera? = null
    private var isFlashOn = false
    private var flashMode = ScannerFlashMode.OFF
    private var isBackCamera = true
    private var currentZoomRatio = 1.0f
    private var focusRingSeq = 0L
    private var autoScanJob: Job? = null
    private var autoScanCooldownUntilMs = 0L
    private var autoScanDipStartMs = 0L
    private var autoScanMissStreak = 0
    @Volatile private var lastStableHapticMs = 0L
    private var lastAutoScanCorners: List<Point>? = null
    private var lastAutoScanFrameW = 0
    private var lastAutoScanFrameH = 0
    private var latchedAutoScanCorners: List<Point>? = null
    private var latchedFrameW = 0
    private var latchedFrameH = 0
    private var scaleGestureDetector: ScaleGestureDetector? = null
    private val cameraExecutor: java.util.concurrent.ExecutorService =
        com.veilframe.app.cv.core.CvRuntime.cameraExecutor
    private var uiState by mutableStateOf(DocumentScannerUiState())

    private val cropLoader = ScannerCropLoader(scope, onLoading = { loading ->
        uiState = uiState.copy(isLoadingCrop = loading)
    })

    private val pageJobs = ScannerPageJobs(scope) { pageId, running ->
        if (session.currentPage?.id == pageId) {
            uiState = uiState.copy(isDeepUnblurRunning = running)
        }
    }
    // Detached staged edits (S06): live ScannedPage only updates after render succeeds.
    private val pendingCandidates = mutableMapOf<String, ScannedPage>()
    private val pendingEditTokens = mutableMapOf<String, Long>()
    private var nextEditToken = 0L

    private fun detachedCandidate(page: ScannedPage, mutate: ScannedPage.() -> Unit): ScannedPage {
        val base = pendingCandidates[page.id] ?: page
        val copy = base.copy(
            corners = base.corners?.map { Point(it.x, it.y) },
            originalBitmapCache = page.originalBitmapCache?.takeUnless { it.isRecycled },
            processedBitmapCache = null,
            thumbnailBitmapCache = null,
        )
        copy.mutate()
        return copy
    }

    // FairScan optical measures & camera intrinsics
    private var cameraIntrinsics: CameraIntrinsics? = null
    private var canUseFocusDistance = false
    @Volatile
    private var lastFocusDistanceDiopters: Float? = null
    private var isThermalRegistered = false

    private fun registerThermalGovernor() {
        if (!isThermalRegistered) {
            com.veilframe.app.runtime.ThermalGovernor.register(activity)
            isThermalRegistered = true
        }
    }

    private fun unregisterThermalGovernor() {
        if (isThermalRegistered) {
            com.veilframe.app.runtime.ThermalGovernor.unregister()
            isThermalRegistered = false
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    fun init() {
        registerThermalGovernor()
        scaleGestureDetector = ScaleGestureDetector(activity, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val cam = camera ?: return false
                val zoomState = cam.cameraInfo.zoomState.value ?: return false
                setCameraZoom(zoomState.zoomRatio * detector.scaleFactor)
                return true
            }
        })

        val callbacks = DocumentScannerCallbacks(
            onBack = onNavigateBack,
            onRenameTitle = { newTitle ->
                val trimmed = newTitle.trim().take(100)
                if (trimmed.isNotEmpty() && trimmed != session.title) {
                    session.title = trimmed
                    session.lastModifiedAt = System.currentTimeMillis()
                    persistSession()
                    uiState = uiState.copy(documentTitle = trimmed)
                }
            },
            onExport = { if (!session.isEmpty && restoringSessionId == null) showExportOptionsDialog() },
            onOpenCamera = ::openCameraViewfinder,
            onImportPhotos = {
                cropLoader.cancel()
                onChoosePhotosRequest()
            },
            onAutoCrop = { requestCrop(::runAutoCropOnPage) },
            onSelectPage = { index ->
                if (restoringSessionId == null) {
                    session.selectPage(index)
                    persistSession()
                    updateUi()
                }
            },
            onMoveLeft = {
                val curr = session.activePageIndex
                if (curr > 0) {
                    session.movePage(curr, curr - 1)
                    persistSession()
                    updateUi()
                }
            },
            onMoveRight = {
                val curr = session.activePageIndex
                if (curr < session.pageCount - 1) {
                    session.movePage(curr, curr + 1)
                    persistSession()
                    updateUi()
                }
            },
            onRotate = {
                val page = session.currentPage ?: return@DocumentScannerCallbacks
                val candidate = detachedCandidate(page) {
                    rotationDegrees = (rotationDegrees + 90) % 360
                }
                renderPage(page, candidate = candidate)
            },
            onRotateLeft = {
                val page = session.currentPage ?: return@DocumentScannerCallbacks
                val candidate = detachedCandidate(page) {
                    rotationDegrees = ((rotationDegrees - 90) % 360 + 360) % 360
                }
                renderPage(page, candidate = candidate)
            },
            onSplitSpread = ::splitCurrentPageSpread,
            onApplyLookToAll = ::applyCurrentLookToAllPages,
            onOpenCropEditor = { requestCrop(::showCropEditorDialog) },
            onResetCrop = ::resetCropOnCurrentPage,
            onDuplicatePage = {
                val duplicate = session.duplicatePage(session.activePageIndex, activity)
                if (duplicate == null) {
                    Toast.makeText(activity, "Original image unavailable; page not duplicated", Toast.LENGTH_LONG).show()
                } else {
                    if (duplicate.renderedVersion != duplicate.editVersion) renderPage(duplicate)
                    else persistSession()
                    updateUi()
                    Toast.makeText(activity, "Page duplicated", Toast.LENGTH_SHORT).show()
                }
            },
            onDeletePage = ::confirmDeleteCurrentPage,
            onPreviewCompare = { show ->
                previewLoader?.showBefore(if (show) session.currentPage else null, show) { visible ->
                    uiState = uiState.copy(showingBefore = visible)
                }
            },
            onSelectFilter = { opt -> applyFilterToCurrentPage(opt.documentMode, opt.preset) },
            onCommitAdjustments = { exp, con, sat, warmth, sharpen, denoise ->
                val page = session.currentPage ?: return@DocumentScannerCallbacks
                val candidate = detachedCandidate(page) {
                    exposureStops = exp.toDouble()
                    contrast = con.toDouble()
                    saturation = sat.toDouble()
                    this.warmth = warmth.toDouble()
                    adjustSharpen = sharpen.toDouble()
                    adjustDenoise = denoise.toDouble()
                }
                renderPage(page, candidate = candidate)
            },
            onWatermarkTextChange = { text ->
                val page = session.currentPage ?: return@DocumentScannerCallbacks
                uiState = uiState.copy(watermarkText = text)
                val base = pendingCandidates[page.id] ?: page
                if (base.watermarkText == text) return@DocumentScannerCallbacks
                val candidate = detachedCandidate(page) { watermarkText = text }
                renderPage(page, candidate = candidate, debounceMs = 300L)
            },
            onCommitWatermark = { text, pos, size, opacityPct ->
                val page = session.currentPage ?: return@DocumentScannerCallbacks
                val trimmed = text.trim()
                val candidate = detachedCandidate(page) {
                    watermarkText = trimmed
                    watermarkPosition = pos.id
                    watermarkSize = size.toInt()
                    watermarkOpacity = opacityPct / 100f
                }
                uiState = uiState.copy(
                    watermarkText = trimmed,
                    watermarkPosition = pos,
                    watermarkSize = size,
                    watermarkOpacity = opacityPct,
                )
                renderPage(page, candidate = candidate)
            },
            onResetAdjustments = {
                val page = session.currentPage ?: return@DocumentScannerCallbacks
                val candidate = detachedCandidate(page) {
                    mode = DocumentScanner.DocumentMode.ORIGINAL
                    filterPreset = "None"
                    exposureStops = 0.0
                    contrast = 1.0
                    saturation = 1.0
                    warmth = 0.0
                    adjustSharpen = 0.0
                    adjustDenoise = 0.0
                    generalUnblurApplied = false
                    deepUnblurApplied = false
                    watermarkText = ""
                    watermarkPosition = "bottom-right"
                    watermarkSize = 28
                    watermarkOpacity = 0.6f
                }
                renderPage(page, candidate = candidate, onComplete = {
                    Toast.makeText(activity, "Adjustments reset", Toast.LENGTH_SHORT).show()
                })
            },
            onToggleGeneralUnblur = ::toggleGeneralUnblurOnCurrentPage,
            onToggleDeepUnblur = ::toggleDeepUnblurOnCurrentPage,
            onPreviewImageReady = { imageView ->
                previewLoader = ScannerPagePreviewLoader(scope, imageView)
                updateSelectedPreview()
            },
            onCloseCamera = ::closeCameraViewfinder,
            onToggleFlash = ::toggleFlash,
            onCycleFlashMode = ::cycleFlashMode,
            onToggleAutoScan = ::toggleAutoScan,
            onFlipCamera = flip@{
                if (isCapturing) return@flip
                cancelAutoScanCountdown()
                isBackCamera = !isBackCamera
                flashMode = ScannerFlashMode.OFF
                isFlashOn = false
                uiState = uiState.copy(isFlashOn = false, flashMode = ScannerFlashMode.OFF)
                bindCameraUseCases()
            },
            onShutter = ::takeCameraScan,
            onSetZoom = ::setCameraZoom,
            onCameraPreviewReady = { previewView ->
                cameraPreviewView = previewView
                var focusTap = false
                previewView.setOnTouchListener { v, event ->
                    if (isCapturing) {
                        focusTap = false
                        return@setOnTouchListener true
                    }
                    if (event.actionMasked == MotionEvent.ACTION_DOWN) focusTap = true
                    scaleGestureDetector?.onTouchEvent(event)
                    // A pinch ends before the final finger lifts. Don't start a new AF
                    // sweep at the last finger's position when the user finishes zooming.
                    if (event.pointerCount > 1 || scaleGestureDetector?.isInProgress == true) focusTap = false
                    if (event.actionMasked == MotionEvent.ACTION_UP && focusTap) {
                        handleTapToFocus(event.x, event.y)
                        v.performClick()
                    }
                    true
                }
                if (uiState.isCameraOpen && cameraProvider != null) {
                    bindCameraUseCases()
                }
            },
            onQuadOverlayReady = { overlay -> quadOverlayView = overlay },
        )

        composeView.apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                VeilFrameExpressiveTheme(context = activity) {
                    DocumentScannerComposeScreen(state = uiState, cb = callbacks)
                }
            }
        }
        updateUi()
    }

    private fun confirmDeleteCurrentPage() {
        cropLoader.cancel()
        val pageId = session.currentPage?.id ?: return
        val sessionId = session.id
        val count = session.pageCount
        com.veilframe.app.ui.compose.components.showVfConfirmDialog(
            activity = activity,
            title = if (count == 1) "Delete this scan?" else "Remove this page?",
            message = if (count == 1) {
                "Removing the last page also deletes the saved scan from Library."
            } else {
                "This page and its edits will be removed from the scan."
            },
            confirmLabel = if (count == 1) "Delete scan" else "Remove page",
            isDestructive = true,
            onConfirm = {
                if (session.id == sessionId && session.currentPage?.id == pageId && session.pageCount == count) {
                    removeCurrentPage()
                }
            },
        )
    }

    private fun removeCurrentPage() {
        session.currentPage?.let {
            pageJobs.cancel(it.id)
            attemptedRecoveryRenders.remove(it.id)
            pendingCandidates.remove(it.id)
            pendingEditTokens.remove(it.id)
        }
        session.removePage(session.activePageIndex)
        if (session.isEmpty) {
            val retiredId = session.id
            session.id = java.util.UUID.randomUUID().toString()
            session.title = "Scanned Document"
            session.createdAt = System.currentTimeMillis()
            scope.launch(Dispatchers.IO) {
                val deleted = DocumentSession.deleteSession(activity, retiredId)
                withContext(Dispatchers.Main) {
                    if (!deleted) Toast.makeText(activity, "Could not delete saved document; retry in Library", Toast.LENGTH_LONG).show()
                }
            }
        } else persistSession()
        updateUi()
        Toast.makeText(activity, "Page removed from document", Toast.LENGTH_SHORT).show()
    }

    // =========================================================================
    // CAMERA-X VIEWFINDER & LIVE QUAD TRACKING
    // =========================================================================

    fun openCameraViewfinder() {
        cropLoader.cancel()
        if (restoringSessionId != null) return
        if (ContextCompat.checkSelfPermission(activity, android.Manifest.permission.CAMERA) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            onRequestCameraPermission()
            return
        }
        registerThermalGovernor()
        retireCameraBinding()
        previewLoader?.clear()
        val expectedSession = viewfinderSessionId.get()
        uiState = uiState.copy(isCameraOpen = true, shutterState = ScannerShutterState.UNBOUND, pageCount = session.pageCount)

        startScannerStateCollection()

        val cameraProviderFuture = ProcessCameraProvider.getInstance(activity)
        cameraProviderFuture.addListener({
            if (viewfinderSessionId.get() != expectedSession ||
                activity.isFinishing || activity.isDestroyed ||
                !uiState.isCameraOpen
            ) {
                return@addListener
            }
            try {
                cameraProvider = cameraProviderFuture.get()
                if (cameraPreviewView != null) bindCameraUseCases()
            } catch (e: Exception) {
                android.util.Log.e("VeilFrame.DocScanner", "CameraX provider initialization failed", e)
            }
        }, ContextCompat.getMainExecutor(activity))
    }

    val isCameraOpen: Boolean get() = uiState.isCameraOpen

    fun handleBackPressed(): Boolean {
        if (!uiState.isCameraOpen) return false
        closeCameraViewfinder()
        return true
    }

    fun closeCameraViewfinder() = closeCameraViewfinder(refreshUi = true)

    private fun closeCameraViewfinder(refreshUi: Boolean) {
        retireCameraBinding()
        cameraProvider = null
        cameraPreviewView = null
        quadOverlayView?.clear()
        quadOverlayView = null
        stopScannerStateCollection()
        uiState = uiState.copy(isCameraOpen = false, shutterState = ScannerShutterState.UNBOUND, focusRing = null)
        if (refreshUi) updateUi()
    }

    fun release() {
        cropLoader.cancel()
        pageJobs.cancelAll()
        closeCameraViewfinder(refreshUi = false)
        checkpointObserver?.cancel()
        previewLoader?.clear()
        previewLoader = null
        unregisterThermalGovernor()
    }

    private fun retireCameraBinding() {
        viewfinderSessionId.incrementAndGet()
        cancelAutoScanCountdown()
        activeAnalysisJob?.cancel()
        activeAnalysisJob = null
        // The previous frame owns the single-flight flag until its completion handler exits.
        // Resetting that flag here would allow an old worker to unlock a newer frame.
        quadStabilizer.reset()
        maskTemporalFilter.reset()
        lastRotDegrees = -1
        lastStabState = QuadStabilizer.State.SEARCHING
        lastStableHapticMs = 0L
        lastAutoScanCorners = null
        lastAutoScanFrameW = 0
        lastAutoScanFrameH = 0
        latchedAutoScanCorners = null
        latchedFrameW = 0
        latchedFrameH = 0
        autoScanMissStreak = 0
        autoScanDipStartMs = 0L
        activeCapture = null
        meteringJob?.cancel()
        meteringJob = null
        cameraMetering = null
        uiState = uiState.copy(
            shutterState = ScannerShutterState.UNBOUND,
            stabilizerState = ScannerTrackingState.SEARCHING,
            focusRing = null,
            autoScanProgress = 0f,
            autoScanWaitingFocus = false,
            autoScanLatched = false,
        )
        runCatching { camera?.cameraControl?.enableTorch(false) }
        val cases = ownedCameraCases
        ownedCameraCases = emptyList()
        try {
            cases.filterIsInstance<ImageAnalysis>().forEach { it.clearAnalyzer() }
            if (cases.isNotEmpty()) cameraProvider?.unbind(*cases.toTypedArray())
        } catch (failure: Exception) {
            android.util.Log.w("VeilFrame.DocScanner", "Camera use-case release failed", failure)
        } finally {
            camera = null
            imageCapture = null
            cameraIntrinsics = null
            canUseFocusDistance = false
            lastFocusDistanceDiopters = null
            flashMode = ScannerFlashMode.OFF
            isFlashOn = false
            uiState = uiState.copy(isFlashOn = false, flashMode = ScannerFlashMode.OFF)
        }
    }

    private fun acceptsCamera(generation: Long): Boolean =
        viewfinderSessionId.get() == generation && !activity.isDestroyed && !activity.isFinishing

    @androidx.annotation.OptIn(androidx.camera.camera2.interop.ExperimentalCamera2Interop::class)
    private fun bindCameraUseCases() {
        val provider = cameraProvider ?: return
        retireCameraBinding()
        val generation = viewfinderSessionId.get()
        // Reset zoom to true uncropped 1x whenever camera opens or lens flips.
        currentZoomRatio = 1.0f

        val ratio43 = ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
            .build()

        val cameraSelector = if (isBackCamera) {
            CameraSelector.DEFAULT_BACK_CAMERA
        } else {
            CameraSelector.DEFAULT_FRONT_CAMERA
        }

        val preview = Preview.Builder()
            .setResolutionSelector(ratio43)
            .build().also {
                cameraPreviewView?.surfaceProvider?.let(it::setSurfaceProvider)
            }

        val imageCaptureBuilder = ScannerStillCapture.builder()

        Camera2Interop.Extender(imageCaptureBuilder)
            .setSessionCaptureCallback(object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureStarted(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    timestamp: Long,
                    frameNumber: Long,
                ) {
                    val metering = cameraMetering ?: return
                    if (viewfinderSessionId.get() == generation) metering.frameStarted(frameNumber)
                }

                override fun onCaptureCompleted(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    result: TotalCaptureResult
                ) {
                    val metering = cameraMetering ?: return
                    if (viewfinderSessionId.get() != generation) return
                    result.get(CaptureResult.LENS_FOCUS_DISTANCE)?.let { lastFocusDistanceDiopters = it }
                    // Session callbacks include still captures. Only the live stream can arm a tap.
                    val intent = request.get(CaptureRequest.CONTROL_CAPTURE_INTENT)
                    if (intent == CameraMetadata.CONTROL_CAPTURE_INTENT_PREVIEW || intent == null) {
                        metering.observe(result)
                    }
                }
            })

        val capture = imageCaptureBuilder.build()

        val analysisSelector = ResolutionSelector.Builder()
            .setResolutionStrategy(
                ResolutionStrategy(
                    Size(640, 480),
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                )
            )
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
            .build()

        val imageAnalysis = ImageAnalysis.Builder()
            .setResolutionSelector(analysisSelector)
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .build()

        imageAnalysis.setAnalyzer(cameraExecutor) { imageProxy ->
            processFrameAsync(imageProxy, generation)
        }

        // Bind directly without a tall-screen ViewPort crop so Capture, Analysis, and Preview
        // share the full uncropped 4:3 sensor FOV (matching upstream FairScan CameraPreview).
        ownedCameraCases = listOf(preview, capture, imageAnalysis)

        try {
            val cam = provider.bindToLifecycle(
                activity,
                cameraSelector,
                preview,
                capture,
                imageAnalysis
            )
            camera = cam
            imageCapture = capture
            updateCameraCharacteristics(Camera2CameraInfo.from(cam.cameraInfo))
            val zs = cam.cameraInfo.zoomState.value
            val minZ = zs?.minZoomRatio ?: 1f
            val maxZ = zs?.maxZoomRatio ?: 4f
            uiState = uiState.copy(
                minZoomRatio = minZ,
                maxZoomRatio = maxZ,
                shutterState = ScannerShutterState.READY,
            )
            applyFlashMode()
            setCameraZoom(currentZoomRatio)
        } catch (fallbackEx: Exception) {
            retireCameraBinding()
            Toast.makeText(activity, "Camera binding error: ${fallbackEx.message}", Toast.LENGTH_SHORT).show()
        }
    }

    @androidx.annotation.OptIn(androidx.camera.camera2.interop.ExperimentalCamera2Interop::class)
    private fun updateCameraCharacteristics(cameraInfo: Camera2CameraInfo) {
        val afModes = cameraInfo.getCameraCharacteristic(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
        cameraMetering = ScannerMetering(
            fixedFocus = cameraInfo.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) == 0f ||
                (afModes != null && afModes.isNotEmpty() && afModes.all {
                    it == CameraMetadata.CONTROL_AF_MODE_OFF || it == CameraMetadata.CONTROL_AF_MODE_EDOF
                }),
            legacy = cameraInfo.getCameraCharacteristic(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL) ==
                CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY,
            realtimeTimestamps = cameraInfo.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE) ==
                CameraMetadata.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME,
        )
        val focalLengths = cameraInfo.getCameraCharacteristic(
            CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS
        )
        val sensorSize = cameraInfo.getCameraCharacteristic(
            CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE
        )
        cameraIntrinsics = if (focalLengths == null || focalLengths.size != 1 || sensorSize == null) {
            null
        } else {
            CameraIntrinsics(
                focalLengths[0],
                max(sensorSize.width, sensorSize.height)
            )
        }
        val calibration = cameraInfo.getCameraCharacteristic(
            CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION
        )
        canUseFocusDistance =
            calibration == CameraMetadata.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_CALIBRATED ||
            calibration == CameraMetadata.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_APPROXIMATE
    }

    private fun invalidateMetering() {
        cameraMetering?.invalidate()
        if (uiState.shutterState.retry) {
            uiState = uiState.copy(shutterState = ScannerShutterState.READY)
        }
    }

    private fun setCameraZoom(ratio: Float) {
        if (isCapturing) return
        val cam = camera ?: return
        val zoomState = cam.cameraInfo.zoomState.value ?: return
        val clamped = ratio.coerceIn(zoomState.minZoomRatio, zoomState.maxZoomRatio)
        if (clamped != currentZoomRatio) {
            invalidateMetering()
            cancelAutoScanCountdown()
            maskTemporalFilter.reset()
        }
        cam.cameraControl.setZoomRatio(clamped)
        currentZoomRatio = clamped
        uiState = uiState.copy(
            zoomRatio = clamped,
            minZoomRatio = zoomState.minZoomRatio,
            maxZoomRatio = zoomState.maxZoomRatio,
        )
    }

    private fun handleTapToFocus(x: Float, y: Float) {
        val cam = camera ?: return
        val factory = cameraPreviewView?.meteringPointFactory ?: return
        val point = factory.createPoint(x, y)
        val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
            .setAutoCancelDuration(3, TimeUnit.SECONDS)
            .build()
        invalidateMetering()
        cam.cameraControl.startFocusAndMetering(action)
        uiState = uiState.copy(focusRing = FocusRingEvent(id = ++focusRingSeq, xPx = x, yPx = y))
    }

    private fun startScannerStateCollection() {
        scannerJob?.cancel()
        scannerJob = scope.launch(Dispatchers.Main) {
            scannerState.collect { result ->
                if (!acceptsCamera(result.cameraGeneration)) return@collect
                quadOverlayView?.setCorners(
                    corners = result.corners,
                    sourceWidth = result.frameWidth,
                    sourceHeight = result.frameHeight,
                    frameId = result.frameId,
                )
                val tracking = when (result.stabilizerState) {
                    QuadStabilizer.State.STABLE -> ScannerTrackingState.STABLE
                    QuadStabilizer.State.TRACKING -> ScannerTrackingState.TRACKING
                    QuadStabilizer.State.SEARCHING -> ScannerTrackingState.SEARCHING
                }
                uiState = uiState.copy(stabilizerState = tracking)
                updateAutoScanProgress(
                    tracking = tracking,
                    corners = result.corners,
                    frameWidth = result.frameWidth,
                    frameHeight = result.frameHeight,
                    generation = result.cameraGeneration,
                )
            }
        }
    }

    private fun toggleAutoScan() {
        val next = !uiState.autoScanEnabled
        cancelAutoScanCountdown()
        latchedAutoScanCorners = null
        latchedFrameW = 0
        latchedFrameH = 0
        autoScanMissStreak = 0
        uiState = uiState.copy(
            autoScanEnabled = next,
            autoScanProgress = 0f,
            autoScanWaitingFocus = false,
            autoScanLatched = false,
        )
        if (next && uiState.stabilizerState == ScannerTrackingState.STABLE && lastAutoScanCorners != null) {
            updateAutoScanProgress(
                tracking = uiState.stabilizerState,
                corners = lastAutoScanCorners,
                frameWidth = lastAutoScanFrameW,
                frameHeight = lastAutoScanFrameH,
                generation = viewfinderSessionId.get(),
            )
        }
    }

    private fun cancelAutoScanCountdown() {
        autoScanJob?.cancel()
        autoScanJob = null
        autoScanDipStartMs = 0L
        if (uiState.autoScanProgress != 0f) {
            uiState = uiState.copy(autoScanProgress = 0f)
        }
    }

    private fun updateAutoScanProgress(
        tracking: ScannerTrackingState,
        corners: List<Point>?,
        frameWidth: Int,
        frameHeight: Int,
        generation: Long,
    ) {
        val hasQuad = corners != null && corners.size == 4
        if (hasQuad) {
            lastAutoScanCorners = corners
            lastAutoScanFrameW = frameWidth
            lastAutoScanFrameH = frameHeight
            autoScanMissStreak = 0
            val latched = latchedAutoScanCorners
            if (latched != null && !isSameAutoScanDocument(
                    current = corners,
                    latched = latched,
                    frameWidth = maxOf(frameWidth, latchedFrameW),
                    frameHeight = maxOf(frameHeight, latchedFrameH),
                )
            ) {
                latchedAutoScanCorners = null
                latchedFrameW = 0
                latchedFrameH = 0
            }
        } else {
            lastAutoScanCorners = null
            autoScanMissStreak++
            if (autoScanMissStreak >= AUTO_SCAN_UNLATCH_MISSES) {
                latchedAutoScanCorners = null
                latchedFrameW = 0
                latchedFrameH = 0
            }
        }

        val isLatched = latchedAutoScanCorners != null
        val meteringReady = cameraMetering?.isReady() == true
        val waitingFocus = uiState.autoScanEnabled &&
            !isCapturing &&
            !isLatched &&
            hasQuad &&
            tracking == ScannerTrackingState.STABLE &&
            !meteringReady
        if (uiState.autoScanLatched != isLatched || uiState.autoScanWaitingFocus != waitingFocus) {
            uiState = uiState.copy(
                autoScanLatched = isLatched,
                autoScanWaitingFocus = waitingFocus,
            )
        }

        val eligible = shouldArmAutoScan(
            autoScanEnabled = uiState.autoScanEnabled,
            cameraOpen = uiState.isCameraOpen,
            isCapturing = isCapturing,
            shutterState = uiState.shutterState,
            tracking = tracking,
            hasQuad = hasQuad,
            nowMs = SystemClock.elapsedRealtime(),
            cooldownUntilMs = autoScanCooldownUntilMs,
            meteringReady = meteringReady,
            isLatched = isLatched,
        )
        if (!eligible) {
            // Allow a brief single-frame TRACKING dip during an active countdown instead of
            // violently resetting progress to 0% on transient blur or frame jitter.
            val canGrace = autoScanJob?.isActive == true &&
                uiState.autoScanEnabled &&
                uiState.isCameraOpen &&
                !isCapturing &&
                !isLatched &&
                hasQuad &&
                tracking == ScannerTrackingState.TRACKING
            if (canGrace) {
                val now = SystemClock.elapsedRealtime()
                if (autoScanDipStartMs == 0L) autoScanDipStartMs = now
                if (now - autoScanDipStartMs <= AUTO_SCAN_TRACKING_GRACE_MS) return
            }
            cancelAutoScanCountdown()
            return
        }
        autoScanDipStartMs = 0L
        if (autoScanJob?.isActive == true) return
        autoScanJob = scope.launch(Dispatchers.Main) {
            try {
                kotlinx.coroutines.delay(AUTO_SCAN_PRE_DELAY_MS)
                val stepMs = 50L
                val steps = (AUTO_SCAN_DURATION_MS / stepMs).coerceAtLeast(1L)
                for (i in 1..steps) {
                    val now = SystemClock.elapsedRealtime()
                    val stableOrGrace = uiState.stabilizerState == ScannerTrackingState.STABLE ||
                        (uiState.stabilizerState == ScannerTrackingState.TRACKING &&
                            autoScanDipStartMs != 0L && now - autoScanDipStartMs <= AUTO_SCAN_TRACKING_GRACE_MS)
                    if (!acceptsCamera(generation) || !uiState.autoScanEnabled || isCapturing ||
                        latchedAutoScanCorners != null || !stableOrGrace
                    ) {
                        uiState = uiState.copy(autoScanProgress = 0f)
                        return@launch
                    }
                    uiState = uiState.copy(autoScanProgress = i.toFloat() / steps.toFloat())
                    kotlinx.coroutines.delay(stepMs)
                }
                if (acceptsCamera(generation) && uiState.autoScanEnabled && !isCapturing &&
                    latchedAutoScanCorners == null &&
                    uiState.shutterState.canCapture &&
                    uiState.stabilizerState == ScannerTrackingState.STABLE &&
                    cameraMetering?.isReady() == true
                ) {
                    // Latch the current document BEFORE shooting so neither success nor a
                    // metering retry can ever loop continuously on the same page.
                    latchedAutoScanCorners = lastAutoScanCorners?.map { Point(it.x, it.y) }
                    latchedFrameW = lastAutoScanFrameW
                    latchedFrameH = lastAutoScanFrameH
                    autoScanCooldownUntilMs = SystemClock.elapsedRealtime() + AUTO_SCAN_COOLDOWN_MS
                    uiState = uiState.copy(autoScanProgress = 0f, autoScanLatched = latchedAutoScanCorners != null, autoScanWaitingFocus = false)
                    takeCameraScan()
                }
            } finally {
                autoScanDipStartMs = 0L
                if (uiState.autoScanProgress != 0f) uiState = uiState.copy(autoScanProgress = 0f)
            }
        }
    }

    private fun stopScannerStateCollection() {
        scannerJob?.cancel()
        scannerJob = null
    }

    private fun processFrameAsync(imageProxy: ImageProxy, currentSession: Long) {
        if (viewfinderSessionId.get() != currentSession || !com.veilframe.app.cv.core.CvRuntime.isNativeAvailable) {
            imageProxy.close()
            return
        }

        if (isCapturing) {
            imageProxy.close()
            return
        }

        if (com.veilframe.app.runtime.ThermalGovernor.isCritical) {
            imageProxy.close()
            return
        }
        if (com.veilframe.app.runtime.ThermalGovernor.isThrottled) {
            frameSeq++
            if (frameSeq % 2L == 1L) {
                imageProxy.close()
                return
            }
        }

        if (!isInternalProcessing.compareAndSet(false, true)) {
            imageProxy.close()
            return
        }

        val rotation = imageProxy.imageInfo.rotationDegrees
        val currentFrameId = frameIdCounter++

        val rawBitmap = try {
            imageProxy.toBitmap()
        } catch (_: Throwable) {
            null
        } finally {
            imageProxy.close()
        }

        if (rawBitmap == null) {
            isInternalProcessing.set(false)
            return
        }

        // Match upstream FairScan CameraViewModel: keep raw sensor orientation for LiteRT
        // (avoids per-frame 90/270 bitmap rotation blur and GC churn in portrait),
        // then rotate the 4 detected corner points into upright preview coordinates.
        val frameBitmap = prepareAnalysisBitmap(rawBitmap, 0)

        val width = frameBitmap.width
        val height = frameBitmap.height
        val normalizedRot = ((rotation % 360) + 360) % 360
        val outWidth = if (normalizedRot == 90 || normalizedRot == 270) height else width
        val outHeight = if (normalizedRot == 90 || normalizedRot == 270) width else height

        val frameReleased = AtomicBoolean(false)
        fun releaseFrameResources() {
            if (frameReleased.compareAndSet(false, true)) {
                if (!frameBitmap.isRecycled) frameBitmap.recycle()
                isInternalProcessing.set(false)
            }
        }

        val job = scope.launch(Dispatchers.Default) {
            try {
                ensureActive()
                if (viewfinderSessionId.get() != currentSession) {
                    return@launch
                }

                // FairScan Live Analysis: MobileNetV2 neural segmentation inference
                val segResult = segmentationService.runSegmentation(frameBitmap)

                if (viewfinderSessionId.get() != currentSession) {
                    return@launch
                }

                // Reset temporal mask smoothing whenever display rotation changes (portrait <-> landscape)
                if (lastRotDegrees != normalizedRot) {
                    lastRotDegrees = normalizedRot
                    maskTemporalFilter.reset()
                    quadStabilizer.reset()
                }
                val rawCorners = if (segResult != null) {
                    val seg = segResult.segmentation
                    val smoothedProb = maskTemporalFilter.smooth(seg.probmap, seg.width, seg.height)
                    val smoothedSeg = com.veilframe.app.cv.segmentation.DocumentSegmentation(
                        probmap = smoothedProb,
                        width = seg.width,
                        height = seg.height,
                    )
                    com.veilframe.app.cv.geometry.QuadDetector.detectFromSegmentation(
                        segmentation = smoothedSeg,
                        originalWidth = width,
                        originalHeight = height,
                        isCaptureMode = false
                    )
                } else null
                val corners = if (rawCorners != null && rawCorners.size == 4) {
                    rotateCornersClockwise(rawCorners, width, height, normalizedRot)
                } else null

                // FairScan live quad stabilization with EMA smoothing
                val stable = quadStabilizer.update(if (corners != null && corners.size == 4) corners else null)
                val stabState = quadStabilizer.state
                val becameStable = stabState == QuadStabilizer.State.STABLE &&
                    lastStabState != QuadStabilizer.State.STABLE
                lastStabState = stabState

                if (becameStable) {
                    val nowMs = SystemClock.elapsedRealtime()
                    if (nowMs - lastStableHapticMs >= AUTO_SCAN_HAPTIC_COOLDOWN_MS) {
                        lastStableHapticMs = nowMs
                        withContext(Dispatchers.Main) {
                            if (acceptsCamera(currentSession)) quadOverlayView?.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        }
                    }
                }

                if (viewfinderSessionId.get() != currentSession) {
                    return@launch
                }

                _scannerState.emit(
                    ScanResult(
                        corners = stable,
                        frameId = currentFrameId,
                        frameWidth = outWidth,
                        frameHeight = outHeight,
                        stabilizerState = stabState,
                        cameraGeneration = currentSession,
                    )
                )
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                if (System.currentTimeMillis() - lastFrameErrorLogMs > 5_000L) {
                    lastFrameErrorLogMs = System.currentTimeMillis()
                    android.util.Log.w("VeilFrame.DocScanner", "Frame analysis failed", t)
                }
                withContext(Dispatchers.Main) {
                    if (acceptsCamera(currentSession)) quadOverlayView?.clear()
                }
            } finally {
                releaseFrameResources()
            }
        }
        job.invokeOnCompletion { releaseFrameResources() }
        activeAnalysisJob = job
    }

    @Volatile
    private var lastFrameErrorLogMs = 0L

    private var frameSeq = 0L

    // Temporal smoothing of the raw 256x256 segmentation map + glitch-resistant quad stabilizer.
    private val maskTemporalFilter = com.veilframe.app.cv.document.MaskTemporalFilter()
    @Volatile private var lastRotDegrees = -1
    private val quadStabilizer = QuadStabilizer(
        alpha = 0.30f,
        stableAlpha = 0.12f,
        matchTolerancePx = 42.0,
        stableHits = 4,
        maxConsecutiveMisses = 4,
        maxAgeMs = 800L,
        deadbandPx = 6.0,
        holdStableMisses = 1,
        outlierResetFrames = 2,
    )
    private var lastStabState = QuadStabilizer.State.SEARCHING

    // Main owns the ticket. The analyzer and the still worker only read it.
    @Volatile private var activeCapture: Any? = null
    private val isCapturing: Boolean get() = activeCapture != null

    private fun toggleFlash() {
        if (isCapturing) return
        flashMode = if (flashMode == ScannerFlashMode.TORCH) ScannerFlashMode.OFF else ScannerFlashMode.TORCH
        applyFlashMode()
    }

    private fun cycleFlashMode() {
        if (isCapturing) return
        flashMode = flashMode.next()
        applyFlashMode()
    }

    private fun applyFlashMode() {
        val cam = camera ?: return
        val capture = imageCapture
        invalidateMetering()
        val torch = flashMode == ScannerFlashMode.TORCH
        val capMode = when (flashMode) {
            ScannerFlashMode.OFF, ScannerFlashMode.TORCH -> ImageCapture.FLASH_MODE_OFF
            ScannerFlashMode.AUTO -> ImageCapture.FLASH_MODE_AUTO
            ScannerFlashMode.ON -> ImageCapture.FLASH_MODE_ON
        }
        runCatching { capture?.flashMode = capMode }
        runCatching { cam.cameraControl.enableTorch(torch) }
        isFlashOn = torch
        uiState = uiState.copy(isFlashOn = torch, flashMode = flashMode)
    }

    private fun takeCameraScan() {
        cancelAutoScanCountdown()
        val capture = imageCapture ?: return
        val metering = cameraMetering ?: return
        if (isCapturing) return
        if (uiState.autoScanEnabled && lastAutoScanCorners != null) {
            latchedAutoScanCorners = lastAutoScanCorners?.map { Point(it.x, it.y) }
            latchedFrameW = lastAutoScanFrameW
            latchedFrameH = lastAutoScanFrameH
            uiState = uiState.copy(autoScanLatched = true, autoScanWaitingFocus = false)
        }
        val tappedAt = SystemClock.elapsedRealtime()
        val ticket = Any()
        val cameraGeneration = viewfinderSessionId.get()
        val documentGeneration = sessionGeneration
        val documentId = session.id
        val intrinsics = cameraIntrinsics
        val useFocusDistance = canUseFocusDistance
        fun acceptsCapture(): Boolean = activeCapture === ticket && acceptsCamera(cameraGeneration) &&
            sessionGeneration == documentGeneration && session.id == documentId
        activeCapture = ticket
        quadOverlayView?.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)

        fun finishCapture(state: ScannerShutterState = ScannerShutterState.READY) {
            if (activeCapture !== ticket) return
            activeCapture = null
            uiState = uiState.copy(shutterState = state)
        }

        fun submit() {
            val meteringMs = SystemClock.elapsedRealtime() - tappedAt
            uiState = uiState.copy(shutterState = ScannerShutterState.CAPTURING)
            val callback = object : ImageCapture.OnImageCapturedCallback() {
                private var startedAt: Long? = null

                override fun onCaptureStarted() {
                    startedAt = SystemClock.elapsedRealtime()
                }

                override fun onCaptureSuccess(image: ImageProxy) {
                    val deliveredAt = SystemClock.elapsedRealtime()
                    if (activeCapture !== ticket || viewfinderSessionId.get() != cameraGeneration) {
                        image.close()
                        return
                    }
                    val diopters = lastFocusDistanceDiopters
                    val subjectDistanceMm = if (useFocusDistance && diopters != null && diopters != 0.0f)
                        1000f / diopters else null
                    val opticalMeasures = intrinsics?.let { OpticalMeasures(it, subjectDistanceMm) }
                    var releasedAt = deliveredAt
                    val bitmap = try {
                        ScannerStillCapture.decodeAndClose(image) {
                            releasedAt = SystemClock.elapsedRealtime()
                            activity.runOnUiThread {
                                if (acceptsCapture()) {
                                    uiState = uiState.copy(shutterState = ScannerShutterState.ADDING_PAGE)
                                }
                            }
                        }
                    } catch (failure: Exception) {
                        android.util.Log.w("VeilFrame.DocScanner", "Capture decode failed", failure)
                        null
                    } catch (oom: OutOfMemoryError) {
                        android.util.Log.e("VeilFrame.DocScanner", "Capture decode exceeded memory", oom)
                        null
                    }
                    val decodedAt = SystemClock.elapsedRealtime()
                    activity.runOnUiThread {
                        val mainAt = SystemClock.elapsedRealtime()
                        if (!acceptsCapture()) {
                            bitmap?.recycle()
                            finishCapture()
                            return@runOnUiThread
                        }
                        try {
                            if (bitmap != null) {
                                processCapturedPhotoThroughFirstPipeline(bitmap, opticalMeasures)
                            } else {
                                Toast.makeText(activity, R.string.vf_ds_cam_decode_failed, Toast.LENGTH_SHORT).show()
                            }
                        } finally {
                            finishCapture()
                        }
                        val addedAt = SystemClock.elapsedRealtime()
                        // Callback intervals, not sensor timestamps. Never log page contents or IDs.
                        android.util.Log.d("VeilFrame.DocScanner",
                            "capture success=${bitmap != null} meteringMs=$meteringMs " +
                                "tapToStartMs=${startedAt?.minus(tappedAt)} " +
                                "tapToImageMs=${deliveredAt - tappedAt} copyMs=${releasedAt - deliveredAt} " +
                                "decodeRotateMs=${decodedAt - releasedAt} mainQueueMs=${mainAt - decodedAt} " +
                                "addPageMs=${addedAt - mainAt} totalMs=${addedAt - tappedAt}")
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    activity.runOnUiThread {
                        val showError = acceptsCapture()
                        finishCapture()
                        if (showError) Toast.makeText(activity, "Capture failed: ${exception.message}", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            try {
                capture.takePicture(ScannerStillCapture.executor, callback)
            } catch (failure: Exception) {
                finishCapture()
                Toast.makeText(activity, "Could not start capture", Toast.LENGTH_SHORT).show()
            }
        }

        // Never trigger a new AF sweep or wait for the UI animation on stable shots.
        if (metering.isReady()) {
            submit()
            return
        }

        uiState = uiState.copy(shutterState = ScannerShutterState.SETTLING)
        meteringJob = scope.launch(Dispatchers.Main.immediate) {
            val ready = try {
                metering.awaitReady(tappedAt)
            } catch (cancelled: CancellationException) {
                finishCapture()
                throw cancelled
            }
            if (!acceptsCapture() || imageCapture !== capture) {
                finishCapture()
            } else if (!ready) {
                val retry = if (metering.needsLight()) ScannerShutterState.RETRY_LIGHT else ScannerShutterState.RETRY
                finishCapture(retry)
                android.util.Log.d("VeilFrame.DocScanner",
                    "capture retry=$retry meteringMs=${SystemClock.elapsedRealtime() - tappedAt}")
            } else {
                submit()
            }
        }
    }

    private fun updateCameraDoneBadge() {
        uiState = uiState.copy(pageCount = session.pageCount)
    }

    // =========================================================================
    // PAGE MANAGEMENT & PHOTO IMPORT
    // =========================================================================

    fun handleCameraPhotoCaptured(bitmap: Bitmap) {
        processCapturedPhotoThroughFirstPipeline(bitmap, null)
    }

    fun processCapturedPhotoThroughFirstPipeline(
        sourceBitmap: Bitmap,
        opticalMeasures: OpticalMeasures? = null
    ) {
        val page = ScannedPage(
            originalBitmapCache = sourceBitmap,
            processedBitmapCache = sourceBitmap,
            renderedVersion = -1L,
            persistedRenderVersion = -1L
        )
        session.addPage(page)
        persistSession()
        updateUi()

        val pageId = page.id
        val targetVersion = ++page.editVersion
        val estimate = com.veilframe.app.cv.core.CvRuntime.estimateBytes(sourceBitmap.width, sourceBitmap.height, 3)

        pageJobs.replace(page.id) {
            // Step 1: FairScan MobileNetV2 Neural Segmentation (run inside coroutine)
            val segResult = segmentationService.runSegmentation(sourceBitmap)

            val produced = ScannerWorkerOutput<Bitmap> { bitmap ->
                if (bitmap !== sourceBitmap && !bitmap.isRecycled) bitmap.recycle()
            }
            val job = com.veilframe.app.cv.core.CvRuntime.engine.submit(
                name = "doc-first-pipeline",
                priority = com.veilframe.app.cv.core.CvPriority.INTERACTIVE,
                memoryEstimate = estimate,
                timeoutMs = 15_000L,
            ) { ctx ->
                com.veilframe.app.cv.core.CvRuntime.requireAvailable()
                ctx.ensureActive()

                // Step 2: Continuous Probability-Map Quad Detection
                val corners = if (segResult != null) {
                    com.veilframe.app.cv.geometry.QuadDetector.detectFromSegmentation(
                        segmentation = segResult.segmentation,
                        originalWidth = sourceBitmap.width,
                        originalHeight = sourceBitmap.height,
                        isCaptureMode = true
                    )
                } else null

                val srcMat = BitmapBridge.toMat(sourceBitmap)
                try {
                    ctx.ensureActive()
                    val resolvedCorners = if (corners != null && corners.size == 4) {
                        corners
                    } else {
                        com.veilframe.app.cv.geometry.QuadDetector.detect(srcMat, context = ctx)?.corners
                    }
                    if (resolvedCorners != null && resolvedCorners.size == 4) {
                        // Perspective-rectify the detected document, but NEVER silently apply a filter
                        // the user did not select. Keep ORIGINAL so dark screens, colored graphics,
                        // and photos are preserved until the user explicitly chooses a look.
                        val warpedMat = com.veilframe.app.cv.geometry.PerspectiveCorrector.correct(
                            image = srcMat,
                            sourceCorners = resolvedCorners,
                            opticalMeasures = opticalMeasures,
                        )
                        try {
                            ctx.ensureActive()
                            Triple(
                                resolvedCorners,
                                DocumentScanner.DocumentMode.ORIGINAL,
                                BitmapBridge.toBitmap(warpedMat).also(produced::record),
                            )
                        } finally {
                            if (warpedMat !== srcMat) warpedMat.release()
                        }
                    } else {
                        null
                    }
                } finally {
                    srcMat.release()
                }
            }

            job.awaitScannerResult(produced).fold(
                onOk = { result ->
                    if (session.pages.any { it === page } && page.editVersion == targetVersion) {
                        if (result != null) {
                            page.corners = result.first
                            page.mode = result.second
                            page.updateCaches(result.third)
                        } else {
                            page.corners = null
                            page.mode = DocumentScanner.DocumentMode.ORIGINAL
                            page.updateCaches(sourceBitmap)
                        }
                        persistSession()
                        updateUi()
                    } else {
                        result?.third?.takeUnless { it === sourceBitmap || it.isRecycled }?.recycle()
                    }
                },
                onErr = { err ->
                    android.util.Log.w("VeilFrame.DocScanner", "First pipeline failed for page $pageId: ${err.message}")
                    if (session.currentPage?.id == pageId && page.editVersion == targetVersion) {
                        updateUi()
                    }
                }
            )
        }
    }

    fun handlePhotosImported(uris: List<Uri>) {
        if (uris.isEmpty() || restoringSessionId != null) return
        val generation = sessionGeneration
        importJob?.cancel()
        importJob = scope.launch(Dispatchers.IO) {
            val loadedPages = mutableListOf<ScannedPage>()
            var handedOff = false
            var rejectedForBudget = 0
            var reducedCount = 0
            val budget = ScannerImportBudget.initial(Runtime.getRuntime().maxMemory())
            var remaining = budget
            try {
                for ((index, uri) in uris.withIndex()) {
                    ensureActive()
                    try {
                        val allowance = ScannerImportBudget.pageAllowance(remaining, uris.size - index)
                        val imported = ScannerOriginalImport.decode(activity.applicationContext, uri, allowance)
                        if (imported != null) {
                            val bmp = imported.bitmap
                            remaining -= bmp.allocationByteCount.toLong()
                            if (imported.reduced) reducedCount++
                            loadedPages.add(ScannedPage(
                                sourceUri = uri, originalBitmapCache = bmp,
                                importedSourcePixels = if (imported.reduced) imported.sourceWidth.toLong() * imported.sourceHeight else 0L,
                                processedBitmapCache = bmp, renderedVersion = -1L,
                                persistedRenderVersion = -1L
                            ))
                        }
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (_: ScannerImportLimitException) {
                        rejectedForBudget++
                    } catch (_: OutOfMemoryError) {
                        rejectedForBudget++
                        break
                    } catch (_: Exception) {}
                }
                withContext(Dispatchers.Main) {
                    if (generation != sessionGeneration) return@withContext
                    session.addPages(loadedPages)
                    handedOff = true
                    if (loadedPages.size != uris.size || reducedCount > 0) {
                        val reduced = if (reducedCount > 0) " • $reducedCount reduced to fit memory (export uses reduced resolution)" else ""
                        val reason = if (rejectedForBudget > 0) " • Some images still exceed the safe budget; try smaller batches" else ""
                        Toast.makeText(activity, "Imported ${loadedPages.size} of ${uris.size} pages$reduced$reason", Toast.LENGTH_LONG).show()
                    }
                    if (loadedPages.isEmpty()) return@withContext
                    persistSession()
                    updateUi()
                    updateCameraDoneBadge()
                    for (page in loadedPages) {
                        page.originalBitmapCache?.let { runAutoCropOnPage(page, it) }
                    }
                }
            } finally {
                if (!handedOff) loadedPages.forEach { it.originalBitmapCache?.recycle() }
            }
        }
    }

    fun resumeSession(sessionId: String, pageIndex: Int? = null) = resumeSession(sessionId, pageIndex, null)

    internal fun resumeSession(sessionId: String, pageIndex: Int?, retained: DocumentSession?) {
        if (sessionId.isBlank() || sessionId.length > 128 || sessionId in setOf(".", "..") ||
            sessionId.any { it == '/' || it == '\\' || it.isISOControl() }) return
        val generation = ++sessionGeneration
        cropLoader.cancel()
        pageJobs.cancelAll()
        pendingCandidates.clear()
        pendingEditTokens.clear()
        exportJob?.cancel()
        attemptedRecoveryRenders.clear()
        restoringSessionId = sessionId
        restoringPageIndex = pageIndex
        closeCameraViewfinder()
        uiState = uiState.copy(isBusy = true)
        importJob?.cancel()
        restoreJob?.cancel()
        restoreJob = scope.launch(Dispatchers.IO) {
            val loaded = try {
                ScannerCheckpoints.awaitLatest(sessionId)
                retained?.takeIf { it.id == sessionId && !it.isEmpty } ?: DocumentSession.loadFromDisk(activity, sessionId)
            }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { null }
            withContext(Dispatchers.Main) {
                if (generation != sessionGeneration) return@withContext
                restoringSessionId = null
                restoringPageIndex = null
                androidx.lifecycle.ViewModelProvider(activity)[ScannerRecreationStore::class.java].clearIf(sessionId)
                uiState = uiState.copy(isBusy = false)
                if (loaded != null && !loaded.isEmpty) {
                    session.replaceAllPages(loaded.pages)
                    session.id = loaded.id
                    session.title = loaded.title
                    session.createdAt = loaded.createdAt
                    session.lastModifiedAt = loaded.lastModifiedAt
                    session.selectPage(pageIndex?.takeIf { it in 0 until loaded.pageCount } ?: loaded.activePageIndex)
                    if (retained === loaded) persistSession()
                    updateUi()
                    Toast.makeText(activity, "Resumed document with ${session.pageCount} pages", Toast.LENGTH_SHORT).show()
                } else {
                    updateUi()
                    Toast.makeText(activity, "Saved document could not be restored", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun renderCurrentPage(onComplete: (() -> Unit)? = null) {
        val page = session.currentPage ?: return
        renderPage(page, onComplete)
    }

    private fun toggleGeneralUnblurOnCurrentPage() {
        val page = session.currentPage ?: return
        val base = pendingCandidates[page.id] ?: page
        val enable = !base.generalUnblurApplied
        val candidate = detachedCandidate(page) {
            generalUnblurApplied = enable
        }
        renderPage(page, candidate = candidate)
    }

    private fun toggleDeepUnblurOnCurrentPage() {
        val page = session.currentPage ?: return
        if (pageJobs.isUnblurring(page.id)) return
        val base = pendingCandidates[page.id] ?: page
        val enable = !base.deepUnblurApplied
        if (!enable) {
            val candidate = detachedCandidate(page) { deepUnblurApplied = false }
            renderPage(page, candidate = candidate)
            return
        }
        if (!com.veilframe.app.cv.document.DocumentDeepDeblurEngine.isModelAvailable(activity)) {
            Toast.makeText(
                activity,
                activity.getString(R.string.vf_ds_deep_unblur_failed, "model unavailable"),
                Toast.LENGTH_LONG,
            ).show()
            return
        }
        // Keep the opt-in provisional on a detached candidate. Only a successful render commits.
        val candidate = detachedCandidate(page) { deepUnblurApplied = true }
        renderPage(page, candidate = candidate, tryUnblur = true)
    }

    private fun renderPage(
        page: ScannedPage,
        onComplete: (() -> Unit)? = null,
        textRevision: Long? = null,
        tryUnblur: Boolean = false,
        cropOriginal: Bitmap? = null,
        candidate: ScannedPage? = null,
        debounceMs: Long = 0L,
    ) {
        if (session.pages.none { it === page }) return
        attemptedRecoveryRenders.add(page.id)
        val generation = sessionGeneration
        val pageId = page.id
        val token = ++nextEditToken
        pendingEditTokens[pageId] = token
        val hasCandidate = candidate != null
        val targetVersion = textRevision ?: page.editVersion
        val sourcePage = candidate ?: page
        if (candidate != null) {
            pendingCandidates[pageId] = candidate.copy(
                corners = candidate.corners?.map { Point(it.x, it.y) },
                originalBitmapCache = null,
                processedBitmapCache = null,
                thumbnailBitmapCache = null,
            )
        } else {
            pendingCandidates.remove(pageId)
        }
        val borrowed = (cropOriginal ?: page.originalBitmapCache)?.takeUnless { it.isRecycled }
        val renderSnapshot = sourcePage.copy(
            corners = sourcePage.corners?.map { Point(it.x, it.y) },
            deepUnblurApplied = tryUnblur || sourcePage.deepUnblurApplied,
            originalBitmapCache = borrowed,
            processedBitmapCache = null,
            thumbnailBitmapCache = null,
        )
        if (session.currentPage === page) updateSelectedPreview()
        pageJobs.replace(page.id, unblur = tryUnblur) {
            if (debounceMs > 0L) {
                kotlinx.coroutines.delay(debounceMs)
                if (generation != sessionGeneration || pendingEditTokens[pageId] != token) return@replace
            } else if (textRevision != null) {
                kotlinx.coroutines.delay(300)
                if (generation != sessionGeneration || page.editVersion != targetVersion) return@replace
            }
            val dimensions = withContext(Dispatchers.IO) {
                if (borrowed != null) borrowed.width to borrowed.height else {
                    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(renderSnapshot.originalImagePath, opts)
                    opts.outWidth to opts.outHeight
                }
            }
            if (generation != sessionGeneration || session.pages.none { it === page } || pendingEditTokens[pageId] != token) return@replace
            if (dimensions.first <= 0 || dimensions.second <= 0) {
                if (pendingEditTokens[pageId] == token) {
                    pendingCandidates.remove(pageId)
                    pendingEditTokens.remove(pageId)
                }
                Toast.makeText(activity, "Original image unavailable; edits not rendered", Toast.LENGTH_LONG).show()
                if (session.currentPage === page) updateUi()
                return@replace
            }
            val estimate = com.veilframe.app.cv.core.CvRuntime.estimateBytes(dimensions.first, dimensions.second, 3)
            val produced = ScannerWorkerOutput<Bitmap> { bitmap ->
                if (bitmap !== borrowed && !bitmap.isRecycled) bitmap.recycle()
            }
            val job = try {
                com.veilframe.app.cv.core.CvRuntime.engine.submit(
                    name = "doc-render-page",
                    priority = com.veilframe.app.cv.core.CvPriority.INTERACTIVE,
                    memoryEstimate = estimate,
                    timeoutMs = 15_000L,
                ) { ctx ->
                    com.veilframe.app.cv.core.CvRuntime.requireAvailable()
                    ctx.ensureActive()
                    try {
                        requireNotNull(renderSnapshot.render(activity, ctx, updateCaches = false)) {
                            "Original image unavailable"
                        }.also(produced::record)
                    } finally {
                        renderSnapshot.originalBitmapCache?.takeUnless { it === borrowed || it.isRecycled }?.recycle()
                        renderSnapshot.originalBitmapCache = null
                    }
                }
            } catch (submitError: Exception) {
                if (pendingEditTokens[pageId] == token) {
                    pendingCandidates.remove(pageId)
                    pendingEditTokens.remove(pageId)
                }
                Toast.makeText(activity, "Page edits not applied: ${submitError.message}", Toast.LENGTH_LONG).show()
                updateUi()
                return@replace
            }

            try {
                job.awaitScannerResult(produced).fold(
                    onOk = { renderedBmp ->
                        if (generation == sessionGeneration && session.pages.any { it === page } &&
                            pendingEditTokens[pageId] == token && (hasCandidate || page.editVersion == targetVersion)) {
                            pendingCandidates.remove(pageId)
                            pendingEditTokens.remove(pageId)
                            if (hasCandidate && candidate != null) {
                                page.applyCommittedEditsFrom(candidate)
                            } else if (tryUnblur) {
                                page.deepUnblurApplied = true
                                ++page.editVersion
                            }
                            page.updateCaches(renderedBmp)
                            persistSession()
                            updateUi()
                            if (session.currentPage?.id == pageId) onComplete?.invoke()
                        } else {
                            renderedBmp.takeUnless { it === borrowed || it.isRecycled }?.recycle()
                        }
                    },
                    onErr = { err ->
                        android.util.Log.w("VeilFrame.DocScanner", "Render failed for page $pageId: ${err.message}")
                        if (generation == sessionGeneration && session.pages.any { it === page } &&
                            pendingEditTokens[pageId] == token) {
                            pendingCandidates.remove(pageId)
                            pendingEditTokens.remove(pageId)
                            if (tryUnblur) {
                                Toast.makeText(activity, activity.getString(R.string.vf_ds_deep_unblur_failed, err.message), Toast.LENGTH_LONG).show()
                            } else if (session.currentPage === page) {
                                Toast.makeText(activity, "Page edits not applied: ${err.message}", Toast.LENGTH_LONG).show()
                            }
                            updateUi()
                        }
                    }
                )
            } finally {
                if (pendingEditTokens[pageId] == token) {
                    pendingCandidates.remove(pageId)
                    pendingEditTokens.remove(pageId)
                }
            }
        }
    }

    private suspend fun detectCornersFromBitmap(origBmp: Bitmap): List<Point>? {
        val estimate = com.veilframe.app.cv.core.CvRuntime.estimateBytes(origBmp.width, origBmp.height, 3)
        return try {
            val segResult = segmentationService.runSegmentation(origBmp)
            val job = com.veilframe.app.cv.core.CvRuntime.engine.submit(
                name = "doc-detect-corners",
                priority = com.veilframe.app.cv.core.CvPriority.INTERACTIVE,
                memoryEstimate = estimate,
                timeoutMs = 15_000L
            ) { ctx ->
                com.veilframe.app.cv.core.CvRuntime.requireAvailable()
                ctx.ensureActive()
                val corners = if (segResult != null) {
                    com.veilframe.app.cv.geometry.QuadDetector.detectFromSegmentation(
                        segmentation = segResult.segmentation,
                        originalWidth = origBmp.width,
                        originalHeight = origBmp.height,
                        isCaptureMode = true
                    )
                } else null

                if (corners != null && corners.size == 4) {
                    corners
                } else {
                    val srcMat = BitmapBridge.toMat(origBmp)
                    try {
                        com.veilframe.app.cv.geometry.QuadDetector.detect(srcMat, context = ctx)?.corners
                    } finally {
                        srcMat.release()
                    }
                }
            }
            job.awaitScannerResult().getOrNull()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("VeilFrame.DocScanner", "detectCornersFromBitmap failed", e)
            null
        }
    }

    private fun requestCrop(action: (ScannedPage, Bitmap) -> Unit) {
        val page = session.currentPage ?: return
        val generation = sessionGeneration
        val revision = page.editVersion
        cropLoader.request(page.id, page.originalImagePath, page.originalBitmapCache, current = {
            generation == sessionGeneration && session.currentPage === page && page.editVersion == revision &&
                restoringSessionId == null && !uiState.isCameraOpen && !activity.isFinishing && !activity.isDestroyed
        }) { image ->
            if (image != null) action(page, image)
            else Toast.makeText(activity, R.string.vf_ds_crop_unavailable, Toast.LENGTH_LONG).show()
        }
    }

    private fun runAutoCropOnPage(page: ScannedPage, origBmp: Bitmap) {
        if (session.pages.none { it === page }) return
        attemptedRecoveryRenders.add(page.id)
        val targetVersion = page.editVersion
        val pageId = page.id
        if (session.currentPage === page) updateSelectedPreview()

        val estimate = com.veilframe.app.cv.core.CvRuntime.estimateBytes(origBmp.width, origBmp.height, 3)
        pageJobs.replace(page.id) {
            val segResult = segmentationService.runSegmentation(origBmp)

            val job = com.veilframe.app.cv.core.CvRuntime.engine.submit(
                name = "doc-auto-crop",
                priority = com.veilframe.app.cv.core.CvPriority.INTERACTIVE,
                memoryEstimate = estimate,
                timeoutMs = 15_000L,
            ) { ctx ->
                com.veilframe.app.cv.core.CvRuntime.requireAvailable()
                ctx.ensureActive()
                val corners = if (segResult != null) {
                    com.veilframe.app.cv.geometry.QuadDetector.detectFromSegmentation(
                        segmentation = segResult.segmentation,
                        originalWidth = origBmp.width,
                        originalHeight = origBmp.height,
                        isCaptureMode = true
                    )
                } else null

                val srcMat = BitmapBridge.toMat(origBmp)
                try {
                    val resolvedCorners = if (corners != null && corners.size == 4) {
                        corners
                    } else {
                        com.veilframe.app.cv.geometry.QuadDetector.detect(srcMat, context = ctx)?.corners
                    }
                    if (resolvedCorners != null && resolvedCorners.size == 4) {
                        val contentClass = com.veilframe.app.cv.document.ColorDetector.classifyDocumentContent(srcMat, resolvedCorners)
                        Pair(resolvedCorners, contentClass)
                    } else {
                        null
                    }
                } finally {
                    srcMat.release()
                }
            }

            job.awaitScannerResult().fold(
                onOk = { result ->
                    if (session.pages.any { it === page } && page.editVersion == targetVersion) {
                        if (result != null) {
                            // A-P1-14: Stage auto-crop corners/mode in candidate copy; commit only after render succeeds.
                            val candidate = page.copy(
                                corners = result.first.map { Point(it.x, it.y) },
                                mode = if (page.mode == DocumentScanner.DocumentMode.AUTO) {
                                    DocumentScanner.autoModeFor(result.second)
                                } else page.mode,
                                editVersion = page.editVersion + 1,
                                originalBitmapCache = null,
                                processedBitmapCache = null,
                                thumbnailBitmapCache = null,
                            )
                            renderPage(page, cropOriginal = origBmp, candidate = candidate)
                        } else {
                            if (session.currentPage?.id == pageId) {
                                Toast.makeText(activity, "No reliable automatic crop detected; existing crop retained", Toast.LENGTH_SHORT).show()
                            }
                            renderPage(page, cropOriginal = origBmp)
                        }
                    }
                },
                onErr = { err ->
                    android.util.Log.w("VeilFrame.DocScanner", "Auto-crop failed for page ${page.id} [${err.code}]: ${err.message}")
                    if (session.pages.any { it === page } && page.editVersion == targetVersion) {
                        if (session.currentPage?.id == pageId) {
                            Toast.makeText(activity, "Automatic crop failed; previous crop retained", Toast.LENGTH_LONG).show()
                        }
                        renderPage(page, cropOriginal = origBmp)
                    }
                }
            )
        }
    }

    private fun resetCropOnCurrentPage() {
        val page = session.currentPage ?: return
        val candidate = detachedCandidate(page) { corners = null }
        renderPage(page, candidate = candidate, onComplete = {
            Toast.makeText(activity, "Reset to full photo", Toast.LENGTH_SHORT).show()
        })
    }

    /**
     * FairScan-style interactive document crop & perspective boundary editor.
     * Displays the full uncropped source photo with draggable corners and darkened scrim.
     */
    private fun showCropEditorDialog(page: ScannedPage, origBmp: Bitmap) {
        val initialCorners = page.corners?.map { PointF(it.x.toFloat(), it.y.toFloat()) }
        val generation = sessionGeneration
        var detectionTicket = 0L
        var detectionJob: Job? = null
        lateinit var handle: com.veilframe.app.ui.compose.scanner.DocumentCropEditorHandle

        fun ownsDialog(): Boolean = handle.dialog.isShowing && generation == sessionGeneration &&
            session.currentPage === page && session.pages.any { it === page }

        fun requestDetection(explicit: Boolean, cropView: com.veilframe.app.ui.views.InteractiveDocumentCropView) {
            val ticket = ++detectionTicket
            val revision = cropView.interactionRevision
            detectionJob?.cancel()
            handle.updateDetecting(true)
            detectionJob = scope.launch {
                val detected = detectCornersFromBitmap(origBmp)
                if (!ownsDialog() || ticket != detectionTicket) return@launch
                if (revision == cropView.interactionRevision) {
                    if (detected != null && detected.size == 4) {
                        cropView.setCorners(detected.map { PointF(it.x.toFloat(), it.y.toFloat()) })
                        if (explicit) Toast.makeText(activity, "Document corners auto-detected", Toast.LENGTH_SHORT).show()
                    } else if (explicit) {
                        Toast.makeText(activity, "Could not detect document boundaries", Toast.LENGTH_SHORT).show()
                    }
                }
                handle.updateDetecting(false)
            }
        }

        handle = com.veilframe.app.ui.compose.scanner.showDocumentCropEditorComposeDialog(
            context = activity,
            sourceBitmap = origBmp,
            initialCorners = initialCorners,
            initialRotationDegrees = page.rotationDegrees,
            onAutoDetect = { cropView -> requestDetection(true, cropView) },
            onApply = { sourceCorners, rotationDegrees ->
                if (ownsDialog() && sourceCorners.size == 4) {
                    val cvCorners = sourceCorners.map { Point(it.x.toDouble(), it.y.toDouble()) }
                    if (!isValidDocumentCrop(cvCorners, origBmp.width, origBmp.height)) {
                        Toast.makeText(activity, "Crop corners must form a non-crossing document boundary", Toast.LENGTH_LONG).show()
                        return@showDocumentCropEditorComposeDialog false
                    }
                    val candidate = detachedCandidate(page) {
                        corners = cvCorners
                        this.rotationDegrees = ((rotationDegrees % 360) + 360) % 360
                    }
                    renderPage(page, candidate = candidate, cropOriginal = origBmp, onComplete = {
                        Toast.makeText(activity, "Crop adjusted", Toast.LENGTH_SHORT).show()
                    })
                }
                true
            },
            onDismiss = {
                detectionTicket++
                detectionJob?.cancel()
            },
        )
        if (initialCorners == null) {
            activity.window.decorView.post {
                val cropView = handle.cropView() ?: return@post
                if (ownsDialog()) requestDetection(false, cropView)
            }
        }
    }

    private fun applyFilterToCurrentPage(mode: DocumentScanner.DocumentMode, preset: String = "None") {
        val page = session.currentPage ?: return
        val base = pendingCandidates[page.id] ?: page
        if (base.mode == mode && base.filterPreset == preset) return
        val candidate = detachedCandidate(page) {
            this.mode = mode
            this.filterPreset = preset
        }
        renderPage(page, candidate = candidate)
    }

    private fun applyCurrentLookToAllPages() {
        val active = session.currentPage ?: return
        val source = pendingCandidates[active.id] ?: active
        val targets = session.pages.filter { it.id != active.id }
        if (targets.isEmpty()) return
        for (other in targets) {
            val candidate = detachedCandidate(other) {
                mode = source.mode
                filterPreset = source.filterPreset
                exposureStops = source.exposureStops
                contrast = source.contrast
                saturation = source.saturation
                warmth = source.warmth
                adjustSharpen = source.adjustSharpen
                adjustDenoise = source.adjustDenoise
                generalUnblurApplied = source.generalUnblurApplied
            }
            renderPage(other, candidate = candidate)
        }
        Toast.makeText(activity, R.string.vf_ds_apply_all_done, Toast.LENGTH_SHORT).show()
    }

    private fun splitCurrentPageSpread() {
        if (uiState.isSplittingSpread || restoringSessionId != null) return
        val page = session.currentPage ?: return
        if (pageJobs.isPending(page.id)) {
            Toast.makeText(activity, R.string.vf_ds_wait_for_unblur, Toast.LENGTH_SHORT).show()
            return
        }
        val expectedSessionId = session.id
        val expectedPageId = page.id
        val generation = sessionGeneration
        uiState = uiState.copy(isSplittingSpread = true)
        scope.launch {
            var leftBmp: Bitmap? = null
            var rightBmp: Bitmap? = null
            var committed = false
            try {
                val splitResult = withContext(Dispatchers.Default) {
                    val src = page.openBitmapForExport(activity) ?: return@withContext null
                    src.use { opened ->
                        val mat = BitmapBridge.toMat(opened.bitmap)
                        try {
                            val split = com.veilframe.app.cv.document.BookGutterSplitter.detect(mat)
                            if (!split.canSplit) return@withContext null
                            val lRect = checkNotNull(split.leftPage)
                            val rRect = checkNotNull(split.rightPage)
                            val lb = Bitmap.createBitmap(opened.bitmap, lRect.x, lRect.y, lRect.width, lRect.height)
                            val rb = Bitmap.createBitmap(opened.bitmap, rRect.x, rRect.y, rRect.width, rRect.height)
                            lb to rb
                        } finally {
                            mat.release()
                        }
                    }
                }
                if (splitResult == null) {
                    if (generation == sessionGeneration) {
                        Toast.makeText(activity, R.string.vf_ds_split_none, Toast.LENGTH_SHORT).show()
                    }
                    return@launch
                }
                leftBmp = splitResult.first
                rightBmp = splitResult.second
                if (generation != sessionGeneration || session.id != expectedSessionId) return@launch
                val leftPage = ScannedPage(
                    originalBitmapCache = leftBmp,
                    processedBitmapCache = leftBmp,
                    mode = DocumentScanner.DocumentMode.ORIGINAL,
                    renderedVersion = 0L,
                    persistedRenderVersion = -1L,
                )
                val rightPage = ScannedPage(
                    originalBitmapCache = rightBmp,
                    processedBitmapCache = rightBmp,
                    mode = DocumentScanner.DocumentMode.ORIGINAL,
                    renderedVersion = 0L,
                    persistedRenderVersion = -1L,
                )
                if (session.replacePageWithSplit(expectedPageId, leftPage, rightPage)) {
                    committed = true
                    pageJobs.cancel(expectedPageId)
                    pendingCandidates.remove(expectedPageId)
                    pendingEditTokens.remove(expectedPageId)
                    attemptedRecoveryRenders.remove(expectedPageId)
                    persistSession()
                    updateUi()
                    Toast.makeText(activity, R.string.vf_ds_split_done, Toast.LENGTH_SHORT).show()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (generation == sessionGeneration) {
                    Toast.makeText(activity, "Could not split spread: ${error.message}", Toast.LENGTH_LONG).show()
                }
            } finally {
                if (!committed) {
                    leftBmp?.takeUnless { it.isRecycled }?.recycle()
                    rightBmp?.takeUnless { it.isRecycled }?.recycle()
                }
                uiState = uiState.copy(isSplittingSpread = false)
            }
        }
    }



    internal fun requestCheckpoint() = persistSession()

    private fun persistSession() {
        if (session.isEmpty || restoringSessionId != null) return
        val generation = sessionGeneration
        val completion = ScannerCheckpoints.submit(activity.applicationContext, session, session.captureSaveSnapshot())
        // The writer survives Activity recreation; only this UI observer is retired.
        checkpointObserver?.cancel()
        checkpointObserver = scope.launch {
            val saved = completion.await()
            if (generation != sessionGeneration) return@launch
            if (saved && !session.isEmpty) {
                renderThumbnailStrip()
                updateSelectedPreview()
            } else if (!saved) Toast.makeText(activity,
                "Document changes could not be saved for recovery. Keep this session open or export your document.",
                Toast.LENGTH_LONG).show()
        }
    }

    // =========================================================================
    // ADVANCED DOCUMENT EXPORT SYSTEM
    // =========================================================================

    private fun showExportOptionsDialog() {
        cropLoader.cancel()
        if (session.isEmpty) {
            Toast.makeText(activity, "Add at least one page before exporting", Toast.LENGTH_SHORT).show()
            return
        }

        showDocumentExportComposeSheet(
            activity = activity,
            title = session.title,
            pageCount = session.pageCount,
            activePageIndex = session.activePageIndex,
            onExport = { options, isCurrentPageOnly ->
                executeExport(options, isCurrentPageOnly)
            },
        )
    }

    private fun executeExport(options: DocumentExportEngine.ExportOptions, isCurrentPageOnly: Boolean) {
        if (exportJob?.isActive == true || session.isEmpty) return
        val pending = if (isCurrentPageOnly) session.currentPage?.let { pageJobs.isPending(it.id) } == true
            else pageJobs.hasPending
        if (pending) {
            Toast.makeText(activity, R.string.vf_ds_wait_for_unblur, Toast.LENGTH_LONG).show()
            return
        }
        val generation = sessionGeneration
        val snapshot = session.snapshotForExport()
        Toast.makeText(activity, "Compiling document export...", Toast.LENGTH_SHORT).show()
        exportJob = scope.launch {
            var result: DocumentExportEngine.ExportResult? = null
            var handedOff = false
            try {
                val exported = if (isCurrentPageOnly) {
                    val index = snapshot.activePageIndex
                    DocumentExportEngine.exportSinglePage(activity, snapshot.pages[index], index, snapshot.title, options) { result = it }
                } else {
                    DocumentExportEngine.exportDocument(activity, snapshot, options) { result = it }
                }
                result = exported
                if (generation != sessionGeneration) return@launch
                if (exported.files.size > 1 && options.format == DocumentExportEngine.OutputFormat.IMAGES && !options.isZipArchive) {
                    // A complete Library export remains available even if gallery delivery is interrupted.
                    handedOff = true
                    val saved = withContext(Dispatchers.IO) {
                        var count = 0
                        for (file in exported.files) {
                            kotlinx.coroutines.currentCoroutineContext().ensureActive()
                            if (saveImageToMediaStore(activity, file, options.imageFormat.mimeType, generation) != null) count++
                        }
                        count
                    }
                    if (generation == sessionGeneration) Toast.makeText(activity,
                        "Saved $saved of ${exported.files.size} images to Gallery", Toast.LENGTH_LONG).show()
                } else {
                    handedOff = onExportFileRequest(exported.file, exported.mimeType)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                if (generation == sessionGeneration) Toast.makeText(activity, "Export failed: ${e.message}", Toast.LENGTH_LONG).show()
            } finally {
                if (!handedOff) result?.files?.forEach { it.delete() }
            }
        }
    }

    private suspend fun saveImageToMediaStore(context: android.content.Context, file: File, mimeType: String, generation: Long): Uri? {
        return try {
            val cc = kotlinx.coroutines.currentCoroutineContext()
            com.veilframe.app.media.MotionGalleryPublisher.publishImage(context.contentResolver,file,mimeType) {
                cc.ensureActive()
                if (generation != sessionGeneration) throw kotlinx.coroutines.CancellationException("Stale document export")
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            android.util.Log.e("VeilFrame.DocScanner", "Failed to save image to MediaStore", e)
            null
        }
    }

    private fun updateSelectedPreview() {
        // The camera only shows the page count. Refresh the editor on close instead
        // of scaling a full-resolution still for a hidden ImageView after each shot.
        if (uiState.isCameraOpen) return
        val page = session.currentPage ?: run {
            previewLoader?.clear()
            uiState = uiState.copy(pageIndicator = "", showingBefore = false)
            return
        }
        val indicator = activity.getString(R.string.doc_page_indicator, session.activePageIndex + 1, session.pageCount)
        val loader = previewLoader
        if (loader == null) {
            val resolution = if (page.importedSourcePixels > 0) " • Reduced import resolution" else ""
            uiState = uiState.copy(pageIndicator = indicator + resolution)
            return
        }
        loader.show(session.id, page) { status ->
            val resolution = if (page.importedSourcePixels > 0) " • Reduced import resolution" else ""
            uiState = uiState.copy(pageIndicator = indicator + resolution + if (status.isEmpty()) "" else " • $status")
        }
    }

    private fun updateUi() {
        cropLoader.cancelUnless(session.currentPage?.id)
        if (session.isEmpty) {
            previewLoader?.clear()
            uiState = uiState.copy(
                pageCount = 0,
                activePageIndex = 0,
                pageIndicator = "",
                showingBefore = false,
                canMoveLeft = false,
                canMoveRight = false,
                thumbnails = emptyList(),
            )
            return
        }

        val currentPage = session.currentPage
        updateSelectedPreview()
        if (restoringSessionId == null && currentPage != null && currentPage.originalBitmapCache == null &&
            (currentPage.persistedRenderVersion != currentPage.editVersion || currentPage.processedImagePath == null) &&
            attemptedRecoveryRenders.add(currentPage.id)
        ) {
            renderPage(currentPage)
        }

        val normOpacity = if (currentPage != null && currentPage.watermarkOpacity > 1.0f) {
            currentPage.watermarkOpacity / 100f
        } else {
            currentPage?.watermarkOpacity ?: 0.6f
        }
        uiState = uiState.copy(
            documentTitle = session.title,
            pageCount = session.pageCount,
            activePageIndex = session.activePageIndex,
            canMoveLeft = session.activePageIndex > 0,
            canMoveRight = session.activePageIndex < session.pageCount - 1,
            rotationDegrees = currentPage?.rotationDegrees ?: 0,
            filterOption = currentPage?.let { scannerFilterFor(it.mode, it.filterPreset) }
                ?: ScannerFilterOption.ORIGINAL,
            exposureStops = currentPage?.exposureStops?.toFloat()?.coerceIn(-2f, 2f) ?: 0f,
            contrast = currentPage?.contrast?.toFloat()?.coerceIn(0.5f, 2f) ?: 1f,
            saturation = currentPage?.saturation?.toFloat()?.coerceIn(0f, 2f) ?: 1f,
            warmth = currentPage?.warmth?.toFloat()?.coerceIn(-1f, 1f) ?: 0f,
            sharpen = currentPage?.adjustSharpen?.toFloat()?.coerceIn(0f, 2f) ?: 0f,
            denoise = currentPage?.adjustDenoise?.toFloat()?.coerceIn(0f, 10f) ?: 0f,
            generalUnblurApplied = currentPage?.generalUnblurApplied == true,
            deepUnblurApplied = currentPage?.deepUnblurApplied == true,
            isDeepUnblurRunning = currentPage != null && pageJobs.isUnblurring(currentPage.id),
            watermarkText = currentPage?.watermarkText.orEmpty(),
            watermarkPosition = currentPage?.let { ScannerWmPosition.fromValue(it.watermarkPosition) }
                ?: ScannerWmPosition.BOTTOM_RIGHT,
            watermarkSize = currentPage?.watermarkSize?.toFloat()?.coerceIn(12f, 72f) ?: 28f,
            watermarkOpacity = (normOpacity * 100f).coerceIn(10f, 100f),
        )
        renderThumbnailStrip()
    }

    private fun renderThumbnailStrip() {
        val owner = session.id
        val active = session.activePageIndex
        val items = session.pages.mapIndexed { index, page ->
            ScannerThumbnailUiItem(
                sessionId = owner,
                pageId = page.id,
                index = index,
                selected = index == active,
                renderedVersion = page.renderedVersion,
                persistedVersion = page.persistedRenderVersion,
                cachedBitmap = page.thumbnailBitmapCache?.takeUnless { it.isRecycled },
                path = page.thumbnailPath ?: page.processedImagePath ?: page.originalImagePath,
            )
        }
        uiState = uiState.copy(thumbnails = items)
    }

    val isBusyProcessing: Boolean
        get() = restoringSessionId != null || uiState.isLoadingCrop || pageJobs.hasPending || importJob?.isActive == true || isCapturing || isInternalProcessing.get() || scannerJob?.isActive == true || activeAnalysisJob?.isActive == true || exportJob?.isActive == true

    override fun hasPickedMedia(): Boolean = session.pageCount > 0
    override fun hasUnsavedWork(): Boolean = session.pageCount > 0
    override val isProcessing: Boolean
        get() = isBusyProcessing
    override val supportsBackgroundExecution: Boolean
        get() = false

    override fun discardAndReleaseAllResources() {
        ++sessionGeneration
        androidx.lifecycle.ViewModelProvider(activity)[ScannerRecreationStore::class.java].replace(null)
        checkpointObserver?.cancel()
        cropLoader.cancel()
        pageJobs.cancelAll()
        pendingCandidates.clear()
        pendingEditTokens.clear()
        attemptedRecoveryRenders.clear()
        importJob?.cancel()
        restoreJob?.cancel()
        restoringSessionId = null
        restoringPageIndex = null
        uiState = uiState.copy(isBusy = false)
        exportJob?.cancel()
        cancelProcessing()
        // Existing autosaved documents remain recoverable; a fresh session must not
        // overwrite the last saved document with an empty manifest.
        session.replaceAllPages(emptyList())
        session.id = java.util.UUID.randomUUID().toString()
        session.title = "Scanned Document"
        session.createdAt = System.currentTimeMillis()
        closeCameraViewfinder()
        quadOverlayView?.clear()
        updateUi()
    }

    companion object {
        internal const val ANALYSIS_MAX_EDGE = 640
        internal const val AUTO_SCAN_PRE_DELAY_MS = 650L
        internal const val AUTO_SCAN_DURATION_MS = 850L
        internal const val AUTO_SCAN_COOLDOWN_MS = 1800L
        internal const val AUTO_SCAN_HAPTIC_COOLDOWN_MS = 1500L
        internal const val AUTO_SCAN_UNLATCH_MISSES = 3
        internal const val AUTO_SCAN_TRACKING_GRACE_MS = 250L
        internal const val AUTO_SCAN_SAME_DOC_RATIO = 0.10

        internal fun shouldArmAutoScan(
            autoScanEnabled: Boolean,
            cameraOpen: Boolean,
            isCapturing: Boolean,
            shutterState: ScannerShutterState,
            tracking: ScannerTrackingState,
            hasQuad: Boolean,
            nowMs: Long,
            cooldownUntilMs: Long,
            meteringReady: Boolean = true,
            isLatched: Boolean = false,
        ): Boolean =
            autoScanEnabled &&
                cameraOpen &&
                !isCapturing &&
                shutterState == ScannerShutterState.READY &&
                tracking == ScannerTrackingState.STABLE &&
                hasQuad &&
                meteringReady &&
                !isLatched &&
                nowMs >= cooldownUntilMs

        internal fun isSameAutoScanDocument(
            current: List<Point>,
            latched: List<Point>,
            frameWidth: Int,
            frameHeight: Int,
            maxDiagRatio: Double = AUTO_SCAN_SAME_DOC_RATIO,
        ): Boolean {
            if (current.size != 4 || latched.size != 4) return false
            val fw = frameWidth.coerceAtLeast(1).toDouble()
            val fh = frameHeight.coerceAtLeast(1).toDouble()
            val maxAllowed = kotlin.math.hypot(fw, fh) * maxDiagRatio
            for (i in 0 until 4) {
                if (kotlin.math.hypot(current[i].x - latched[i].x, current[i].y - latched[i].y) > maxAllowed) {
                    return false
                }
            }
            return true
        }

        /**
         * Rotates 4 detected corners clockwise from a raw sensor frame ([srcWidth] x [srcHeight])
         * into upright display coordinates matching [rotationDegrees], preserving TL/TR/BR/BL order.
         */
        internal fun rotateCornersClockwise(
            corners: List<Point>,
            srcWidth: Int,
            srcHeight: Int,
            rotationDegrees: Int,
        ): List<Point> {
            if (corners.size != 4) return corners
            val rot = ((rotationDegrees % 360) + 360) % 360
            val w = srcWidth.toDouble()
            val h = srcHeight.toDouble()
            val rotated = corners.map { p ->
                when (rot) {
                    90 -> Point(h - p.y, p.x)
                    180 -> Point(w - p.x, h - p.y)
                    270 -> Point(p.y, w - p.x)
                    else -> Point(p.x, p.y)
                }
            }
            return com.veilframe.app.cv.geometry.Geometry.orderCorners(rotated)
        }

        /**
         * Rotates and bounds live camera analysis bitmaps to [maxEdge] on the long edge
         * in a single Matrix pass so the 256x256 segmentation model never allocates 8-12 MP bitmaps.
         */
        internal fun prepareAnalysisBitmap(
            rawBitmap: Bitmap,
            rotationDegrees: Int,
            maxEdge: Int = ANALYSIS_MAX_EDGE
        ): Bitmap {
            val w = rawBitmap.width.coerceAtLeast(1)
            val h = rawBitmap.height.coerceAtLeast(1)
            val longEdge = maxOf(w, h)
            val needsScale = longEdge > maxEdge
            val normalizedRot = ((rotationDegrees % 360) + 360) % 360
            val needsRotate = normalizedRot != 0
            if (!needsRotate && !needsScale) return rawBitmap
            return try {
                val scale = if (needsScale) maxEdge.toFloat() / longEdge.toFloat() else 1f
                val matrix = Matrix().apply {
                    if (needsScale) postScale(scale, scale)
                    if (needsRotate) postRotate(normalizedRot.toFloat())
                }
                val out = Bitmap.createBitmap(rawBitmap, 0, 0, w, h, matrix, true)
                if (out !== rawBitmap) rawBitmap.recycle()
                out
            } catch (_: Throwable) {
                rawBitmap
            }
        }
    }

    fun cancelProcessing() {
        meteringJob?.cancel()
        meteringJob = null
        cropLoader.cancel()
        pageJobs.cancelAll()
        scannerJob?.cancel()
        scannerJob = null
        activeAnalysisJob?.cancel()
        activeAnalysisJob = null
    }
}

/** Await a scanner job already admitted through CvRuntime; retain ownership until its worker exits. */
internal suspend fun <T> CvJob<T>.awaitScannerResult(output: ScannerWorkerOutput<*>? = null): CvResult<T> {
    try {
        val result = await()
        if (result is CvResult.Ok) output?.transfer()
        else withContext(NonCancellable) {
            joinWorker()
            output?.discard()
        }
        return result
    } catch (cancelled: CancellationException) {
        cancel("scanner request retired")
        withContext(NonCancellable) {
            joinWorker()
            output?.discard()
        }
        throw cancelled
    }
}
