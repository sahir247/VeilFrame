package com.veilframe.app.media

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.content.FileProvider
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.toDrawable
import androidx.core.graphics.scale
import com.veilframe.app.cv.core.CvPriority
import com.veilframe.app.cv.core.CvRuntime
import com.veilframe.app.cv.segmentation.rembg.CelBackgroundRemover
import com.veilframe.app.cv.segmentation.rembg.ColorOsMattingPlugin
import com.veilframe.app.cv.segmentation.rembg.CutoutBackdrop
import com.veilframe.app.cv.segmentation.rembg.MaskPostprocessor
import com.veilframe.app.cv.segmentation.rembg.OriginalResolutionCutout
import com.veilframe.app.cv.segmentation.rembg.RembgAlphaMatte
import com.veilframe.app.cv.segmentation.rembg.RembgImageSource
import com.veilframe.app.cv.segmentation.rembg.RembgImageUtils
import com.veilframe.app.cv.segmentation.rembg.RembgModel
import com.veilframe.app.cv.segmentation.rembg.RembgModelDownloadManager
import com.veilframe.app.cv.segmentation.rembg.RembgModelRepository
import com.veilframe.app.cv.segmentation.rembg.RembgProgress
import com.veilframe.app.cv.segmentation.rembg.RembgResult
import com.veilframe.app.cv.segmentation.rembg.RembgSessionManager
import com.veilframe.app.cv.segmentation.rembg.RembgSourceInfo
import com.veilframe.app.media.refine.CutoutStroke
import com.veilframe.app.navigation.ToolWorkStateContract
import com.veilframe.app.ui.compose.components.VfDialogOption
import com.veilframe.app.ui.compose.components.VfStatusTone
import com.veilframe.app.ui.compose.components.showVfChoiceDialog
import com.veilframe.app.ui.compose.components.showVfConfirmDialog
import com.veilframe.app.ui.compose.dialogs.ModelRequiredComposeDialog
import com.veilframe.app.ui.compose.rembg.BackgroundRemoverCallbacks
import com.veilframe.app.ui.compose.rembg.BackgroundRemoverComposeScreen
import com.veilframe.app.ui.compose.rembg.BackgroundRemoverUiState
import com.veilframe.app.ui.compose.rembg.RembgCutoutAction
import com.veilframe.app.ui.compose.rembg.RembgExportFormat
import com.veilframe.app.ui.compose.rembg.RembgModelManagerContent
import com.veilframe.app.ui.compose.rembg.RembgModelRowUi
import com.veilframe.app.ui.compose.theme.VeilFrameExpressiveTheme
import com.veilframe.app.ui.compose.theme.attachVeilFrameDialogOwners
import com.veilframe.app.ui.dialogs.M3ExpressiveProgressDialog
import com.veilframe.app.ui.views.BeforeAfterSplitView
import com.veilframe.app.ui.views.RefineBrushCanvasView
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Controller managing the on-device AI Background Remover workspace hosted in M3 Expressive Compose.
 * Preserves governed NCNN/LiteRT inference, original-resolution strip export, ordered brush replay,
 * resource leases, and cancellation safety while wrapping [BeforeAfterSplitView] and
 * [RefineBrushCanvasView] inside `AndroidView`.
 */
class BackgroundRemoverController(
    private val activity: AppCompatActivity,
    private val composeView: ComposeView,
    private val scope: CoroutineScope,
    private val onPickImageRequest: () -> Unit,
    private val onExportPngRequest: (File, Boolean) -> Boolean,
    private val onNavigateBack: () -> Unit,
) : ToolWorkStateContract {

    private var processingJob: Job? = null
    private var sourceLoadJob: Job? = null
    @Volatile private var sourceGeneration = 0L

    private fun invalidateSourceLoad() {
        sourceGeneration++
        originalExportJob?.cancel()
        originalExportJob = null
        sourceLoadJob?.cancel()
        sourceLoadJob = null
    }

    private var sourceImage: RembgImageSource.Staged? = null
    private val sourceLeases = ResourceLeases<RembgImageSource.Staged> { it.file.delete() }
    private var removalGeneration = 0L
    private var originalMatte: RembgAlphaMatte? = null
    private var originalInfo: RembgSourceInfo? = null
    private var originalStrokes: List<CutoutStroke> = emptyList()
    private var lastMattingSummary: com.veilframe.app.cv.segmentation.rembg.RembgMattingSummary? = null
    private var originalExportJob: Job? = null

    private fun invalidateOriginalExport() {
        originalExportJob?.cancel()
        originalExportJob = null
        originalMatte = null
        originalInfo = null
        originalStrokes = emptyList()
        lastMattingSummary = null
    }

    private fun releaseSourceImage() {
        sourceImage?.let(sourceLeases::retire)
        sourceImage = null
    }

    private var sourceBitmap by mutableStateOf<Bitmap?>(null)
    private var resultBitmap by mutableStateOf<Bitmap?>(null)
    private var rawCutoutBitmap: Bitmap? = null
    private val cutoutLeases = ResourceLeases<Bitmap> { if (!it.isRecycled) it.recycle() }

    private var splitViewRef: BeforeAfterSplitView? = null
    private var refineCanvasRef: RefineBrushCanvasView? = null
    private var pendingRefineSource: Bitmap? = null
    private var pendingRefineCutout: Bitmap? = null
    private var pendingRefineToken = 0L
    private var attachedRefineToken = -1L

    private fun clearPendingRefine() {
        val pending = pendingRefineCutout
        pendingRefineCutout = null
        pendingRefineSource = null
        if (pending != null && pending !== rawCutoutBitmap && !pending.isRecycled) {
            pending.recycle()
        }
    }

    // Acquire before scheduling: even a queued encoder owns its pixels until completion.
    private fun launchCutoutExport(bitmap: Bitmap, block: suspend CoroutineScope.() -> Unit) {
        val release = cutoutLeases.acquire(bitmap)
        try {
            scope.launch(Dispatchers.IO, block = block).invokeOnCompletion { release() }
        } catch (failure: Throwable) {
            release()
            throw failure
        }
    }

    private fun releaseCutoutBitmaps() {
        invalidateOriginalExport()
        if (resultBitmap !== rawCutoutBitmap) {
            resultBitmap?.let(cutoutLeases::retire)
        }
        rawCutoutBitmap?.let(cutoutLeases::retire)
        resultBitmap = null
        rawCutoutBitmap = null
    }

    private var sourceFileName: String = "image"
    var currentSourceUri: Uri? = null

    enum class SaveCutoutState {
        IDLE,
        SAVING,
        SAVED,
        SAVE_AGAIN,
    }

    private var currentSaveCutoutState: SaveCutoutState = SaveCutoutState.IDLE
    private var saveStateJob: Job? = null

    enum class RembgMode {
        HYBRID,
        U2NETP,
        MODNET,
        LIFT_AND_SHIFT,
    }

    var currentMode: RembgMode = RembgMode.HYBRID
        private set

    private var currentModel: RembgModel = RembgModel.U2NETP
    private var lastFailure: String? = null
    private var trimTransparent: Boolean = false
    private var backdropMode: BeforeAfterSplitView.BackgroundMode = BeforeAfterSplitView.BackgroundMode.TRANSPARENT_CHECKERBOARD
    private var exportFormat: RembgExportFormat = RembgExportFormat.PNG
    private var splitFraction: Float = 0.5f
    private var isProcessingOverlayVisible: Boolean = false
    private var progressPercent: Int = 0
    private var progressMessage: String = ""
    private var brushMode: RefineBrushCanvasView.BrushMode = RefineBrushCanvasView.BrushMode.ERASE
    private var brushRadiusPx: Float = 30f
    private var canUndo: Boolean = false
    private var canRedo: Boolean = false

    var isRefineMode: Boolean = false
        private set

    internal var uiState by mutableStateOf(BackgroundRemoverUiState())
        private set

    private val repository = RembgModelRepository(activity)
    private val downloadManager = RembgModelDownloadManager(activity, repository)
    private val sessionManager = RembgSessionManager(repository)
    private val remover = CelBackgroundRemover(activity, repository, sessionManager)

    private companion object {
        const val TAG = "VeilFrame.BgRemover"
    }

    private val callbacks = BackgroundRemoverCallbacks(
        onBack = {
            if (isRefineMode) exitRefineMode(applyEdits = false) else onNavigateBack()
        },
        onOpenModelManager = { showModelManagerDialog() },
        onOpenModelInfo = { showModelInfoDialog() },
        onPickImage = { onPickImageRequest() },
        onSelectMode = { selectMode(it) },
        onToggleTrim = { toggleTrimTransparent(it) },
        onSelectBackdrop = { selectBackdrop(it) },
        onSelectExportFormat = { selectExportFormat(it) },
        onExecuteRemoval = { executeRemoval() },
        onEnterRefine = { enterRefineMode() },
        onSave = {
            if (currentSaveCutoutState != SaveCutoutState.SAVING) exportImage()
        },
        onMenuAction = { action ->
            when (action) {
                RembgCutoutAction.SAVE_AS_STICKER -> saveAsSticker()
                RembgCutoutAction.COPY_IMAGE -> copyImageToClipboard()
                RembgCutoutAction.SHARE_IMAGE -> shareCutoutImage()
                RembgCutoutAction.REPROCESS -> executeRemoval()
                RembgCutoutAction.EXPORT_ORIGINAL_RES -> confirmOriginalResolutionExport()
            }
        },
        onSetSplitFraction = { fraction ->
            splitFraction = fraction.coerceIn(0f, 1f)
            splitViewRef?.splitFraction = splitFraction
            syncUiState()
        },
        onResetSplitZoom = {
            splitViewRef?.resetViewAnimated()
        },
        onSelectBrushMode = { mode ->
            brushMode = mode
            refineCanvasRef?.brushMode = mode
            syncUiState()
        },
        onBrushRadiusChange = { radius ->
            brushRadiusPx = radius.coerceIn(4f, 120f)
            refineCanvasRef?.brushRadiusPx = brushRadiusPx
            refineCanvasRef?.showStrokePreview(brushRadiusPx, keepVisible = true)
            syncUiState()
        },
        onBrushPreviewFinished = {
            refineCanvasRef?.hideStrokePreview()
        },
        onRefineUndo = { refineCanvasRef?.undo() },
        onRefineRedo = { refineCanvasRef?.redo() },
        onRefineResetZoom = { refineCanvasRef?.resetView() },
        onRefineCancel = { exitRefineMode(applyEdits = false) },
        onRefineApply = { exitRefineMode(applyEdits = true) },
        onAttachSplitView = { view ->
            splitViewRef = view
            view.backgroundMode = backdropMode
            view.splitFraction = splitFraction
        },
        onAttachRefineCanvas = { view ->
            refineCanvasRef = view
            view.brushMode = brushMode
            view.brushRadiusPx = brushRadiusPx
            view.onHistoryChangedListener = { undo, redo ->
                if (canUndo != undo || canRedo != redo) {
                    canUndo = undo
                    canRedo = redo
                    syncUiState()
                }
            }
            val src = pendingRefineSource
            val cut = pendingRefineCutout
            if (isRefineMode && src != null && cut != null && attachedRefineToken != pendingRefineToken) {
                if (view.canEdit(cut)) {
                    view.setBitmaps(src, cut)
                    attachedRefineToken = pendingRefineToken
                    canUndo = view.canUndo()
                    canRedo = view.canRedo()
                    syncUiState()
                } else {
                    exitRefineMode(applyEdits = false)
                    Toast.makeText(activity, "Not enough memory for cutout refinement.", Toast.LENGTH_LONG).show()
                }
            }
        },
    )

    fun init() {
        syncUiState()
        composeView.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        composeView.setContent {
            VeilFrameExpressiveTheme(context = activity) {
                BackgroundRemoverComposeScreen(
                    state = uiState,
                    sourceBitmap = sourceBitmap,
                    resultBitmap = resultBitmap,
                    callbacks = callbacks,
                )
            }
        }
    }

    internal fun selectMode(nextMode: RembgMode) {
        currentMode = nextMode
        when (nextMode) {
            RembgMode.LIFT_AND_SHIFT -> {
                currentModel = RembgModel.COLOROS_LIFT_SHIFT
                if (sourceImage == null && !repository.isModelReady(RembgModel.COLOROS_LIFT_SHIFT)) {
                    showRequiredModelDownloadDialog(
                        title = "Download ColorOS Lift & Shift?",
                        message = "ColorOS Lift & Shift (${RembgModel.COLOROS_LIFT_SHIFT.sizeMbFormatted}) provides hardware-accelerated subject separation.\n\nWould you like to download Lift & Shift now, or proceed with the bundled engine?",
                        targetModel = RembgModel.COLOROS_LIFT_SHIFT,
                        onProceedWithBundled = {
                            currentMode = RembgMode.U2NETP
                            currentModel = RembgModel.U2NETP
                            syncUiState()
                        },
                    )
                }
            }
            RembgMode.U2NETP -> currentModel = RembgModel.U2NETP
            RembgMode.MODNET -> currentModel = RembgModel.MODNET
            RembgMode.HYBRID -> {
                currentModel = if (repository.isModelReady(RembgModel.MODNET)) RembgModel.MODNET else RembgModel.U2NETP
            }
        }
        syncUiState()
        if (sourceImage != null) {
            executeRemoval()
        }
    }

    private fun toggleTrimTransparent(checked: Boolean) {
        trimTransparent = checked
        val raw = rawCutoutBitmap
        if (raw != null) {
            val prev = resultBitmap
            resultBitmap = if (checked) MaskPostprocessor.trimTransparent(raw) else raw
            if (prev !== resultBitmap && prev !== raw) {
                prev?.let(cutoutLeases::retire)
            }
            splitViewRef?.setBitmaps(sourceBitmap, resultBitmap)
        }
        syncUiState()
    }

    private fun selectBackdrop(mode: BeforeAfterSplitView.BackgroundMode) {
        backdropMode = mode
        splitViewRef?.backgroundMode = mode
        syncUiState()
    }

    private fun selectExportFormat(format: RembgExportFormat) {
        exportFormat = format
        syncUiState()
    }

    fun cleanup() {
        invalidateSourceLoad()
        cancelProcessing()
        try {
            clearPendingRefine()
            splitViewRef?.setBitmaps(null, null)
            refineCanvasRef?.cleanup()
            splitViewRef = null
            refineCanvasRef = null
            ColorOsMattingPlugin.close()
            sessionManager.closeAll()
            downloadManager.cancelDownload()
            sourceBitmap?.recycle()
            sourceBitmap = null
            releaseCutoutBitmaps()
            releaseSourceImage()
            currentSourceUri = null
        } catch (_: Throwable) {
        }
    }

    fun handleImageSelected(uri: Uri) {
        if (processingJob?.isActive == true) {
            Toast.makeText(activity, "Finish or cancel the current removal first.", Toast.LENGTH_SHORT).show()
            return
        }
        invalidateSourceLoad()
        val generation = sourceGeneration
        sourceLoadJob = scope.launch(Dispatchers.Main) {
            var pendingBitmap: Bitmap? = null
            var pendingSource: RembgImageSource.Staged? = null
            try {
                withContext(Dispatchers.IO) {
                    val cc = kotlin.coroutines.coroutineContext
                    activity.contentResolver.openInputStream(uri)?.use { input ->
                        pendingSource = RembgImageSource.stage(input, activity.cacheDir) { cc.ensureActive() }
                    } ?: throw java.io.IOException("Could not open selected image")
                    pendingBitmap = RembgImageUtils.decodeAdaptivePreview(
                        checkNotNull(pendingSource),
                        maxDimension = RembgImageUtils.MAX_DISPLAY_PX,
                        checkpoint = { cc.ensureActive() },
                    )
                }
                if (generation != sourceGeneration) return@launch
                val decoded = checkNotNull(pendingBitmap)
                val oldSrc = sourceBitmap
                releaseSourceImage()
                sourceImage = checkNotNull(pendingSource)
                pendingSource = null
                sourceBitmap = decoded
                currentSourceUri = uri
                pendingBitmap = null
                releaseCutoutBitmaps()
                oldSrc?.recycle()
                lastFailure = null
                val rawName = uri.lastPathSegment?.substringAfterLast('/') ?: "photo"
                sourceFileName = rawName.substringBeforeLast('.', rawName)
                currentSaveCutoutState = SaveCutoutState.IDLE
                saveStateJob?.cancel()
                syncUiState()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Log.e(TAG, "Image import failed", e)
                if (generation == sourceGeneration) {
                    Toast.makeText(activity, "Could not open selected image: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            } finally {
                pendingBitmap?.recycle()
                pendingSource?.file?.delete()
            }
        }
    }

    private fun executeRemoval() {
        if (sourceLoadJob?.isActive == true || processingJob?.isActive == true) return
        val source = sourceImage ?: return

        if (currentMode == RembgMode.LIFT_AND_SHIFT && !repository.isModelReady(RembgModel.COLOROS_LIFT_SHIFT)) {
            showRequiredModelDownloadDialog(
                title = "ColorOS Lift & Shift Model Required",
                message = "ColorOS Lift & Shift (${RembgModel.COLOROS_LIFT_SHIFT.sizeMbFormatted}) provides hardware-accelerated subject separation.\n\nDownload it now, or switch to the bundled U²-Net-P model?",
                targetModel = RembgModel.COLOROS_LIFT_SHIFT,
                onProceedWithBundled = {
                    currentMode = RembgMode.U2NETP
                    currentModel = RembgModel.U2NETP
                    syncUiState()
                    runRemovalPipeline(source)
                },
            )
            return
        }

        if (currentMode == RembgMode.MODNET && !repository.isModelReady(RembgModel.MODNET)) {
            showRequiredModelDownloadDialog(
                title = "MODNet HD Model Required",
                message = "MODNet HD Portrait Matting (${RembgModel.MODNET.sizeMbFormatted}) is required for MODNet mode. Download it now, or switch to the bundled U²-Net-P model?",
                targetModel = RembgModel.MODNET,
                onProceedWithBundled = {
                    currentMode = RembgMode.U2NETP
                    currentModel = RembgModel.U2NETP
                    syncUiState()
                    runRemovalPipeline(source)
                },
            )
            return
        }

        if (currentMode == RembgMode.HYBRID && !repository.isModelReady(RembgModel.MODNET)) {
            showRequiredModelDownloadDialog(
                title = "Enhance Hybrid with HD Portrait Model?",
                message = "MODNet HD Portrait Model (${RembgModel.MODNET.sizeMbFormatted}) enables Hybrid Mode to handle fine hair while keeping U²-Net-P for objects.\n\nDownload MODNet now, or proceed immediately with the bundled engine?",
                targetModel = RembgModel.MODNET,
                onProceedWithBundled = { runRemovalPipeline(source) },
            )
            return
        }

        runRemovalPipeline(source)
    }

    private fun showRequiredModelDownloadDialog(
        title: String,
        message: String,
        targetModel: RembgModel,
        onProceedWithBundled: () -> Unit,
    ) {
        val intendedSource = sourceImage
        val intendedGeneration = sourceGeneration
        lateinit var reqHandle: ModelRequiredComposeDialog.Handle

        val reqListener = object : ModelDownloadBackgroundService.DownloadListener {
            override fun onProgress(modelId: String, downloaded: Long, total: Long, percent: Int, speedBytesPerSec: Long) {
                if (modelId != targetModel.id) return
                activity.runOnUiThread {
                    if (reqHandle.dialog.isShowing) {
                        val speedMb = speedBytesPerSec / (1024.0 * 1024.0)
                        reqHandle.updateProgress(
                            percent,
                            String.format(Locale.US, "Downloading %s: %d%% (%.1f MB/s)", targetModel.displayName, percent, speedMb),
                        )
                    }
                }
            }

            override fun onVerifying(modelId: String) {
                if (modelId != targetModel.id) return
                activity.runOnUiThread {
                    if (reqHandle.dialog.isShowing) reqHandle.showVerifying("Verifying integrity…")
                }
            }

            override fun onSuccess(modelId: String, modelType: String) {
                if (modelId != targetModel.id) return
                ModelDownloadBackgroundService.removeListener(this)
                activity.runOnUiThread {
                    val stillIntended = reqHandle.dialog.isShowing && intendedSource != null &&
                        intendedSource === sourceImage && intendedGeneration == sourceGeneration
                    reqHandle.dismissWithMorph()
                    syncUiState()
                    if (stillIntended) {
                        Toast.makeText(activity, "${targetModel.displayName} ready! Starting removal…", Toast.LENGTH_SHORT).show()
                        runRemovalPipeline(checkNotNull(intendedSource))
                    }
                }
            }

            override fun onError(modelId: String, error: String) {
                if (modelId != targetModel.id) return
                ModelDownloadBackgroundService.removeListener(this)
                activity.runOnUiThread {
                    if (reqHandle.dialog.isShowing) reqHandle.showError("Download failed: $error")
                }
            }

            override fun onCancelled(modelId: String) {
                if (modelId != targetModel.id) return
                ModelDownloadBackgroundService.removeListener(this)
                activity.runOnUiThread {
                    if (reqHandle.dialog.isShowing) reqHandle.resetIdle()
                }
            }
        }

        reqHandle = ModelRequiredComposeDialog.show(
            activity = activity,
            title = title,
            message = message,
            downloadLabel = "Download & Process",
            fallbackLabel = "Use Bundled U²-Net-P",
            originView = null,
            onCancelDownload = { ModelDownloadBackgroundService.cancelDownload(activity, targetModel.id) },
            onDownloadClick = { h ->
                ModelDownloadBackgroundService.addListener(reqListener)
                h.showConnecting("Connecting to download server…")
                ModelDownloadBackgroundService.startDownload(activity, "REMBG", targetModel.id, targetModel.displayName, runInBackground = false)
            },
            onFallbackClick = { onProceedWithBundled() },
            onDismiss = {
                ModelDownloadBackgroundService.removeListener(reqListener)
                if (ModelDownloadBackgroundService.isDownloading(targetModel.id)) {
                    ModelDownloadBackgroundService.promoteToBackground(activity)
                    Toast.makeText(activity, "Download continuing in background. Check notifications.", Toast.LENGTH_SHORT).show()
                }
            },
        )
    }

    private fun runRemovalPipeline(source: RembgImageSource.Staged) {
        if (source !== sourceImage || sourceLoadJob?.isActive == true || processingJob?.isActive == true) return
        val mode = currentMode
        val generation = ++removalGeneration
        fun ownsResult(): Boolean = generation == removalGeneration && source === sourceImage &&
            !activity.isFinishing && !activity.isDestroyed
        val effectiveModel = when (mode) {
            RembgMode.LIFT_AND_SHIFT -> RembgModel.COLOROS_LIFT_SHIFT
            RembgMode.U2NETP -> RembgModel.U2NETP
            RembgMode.MODNET -> RembgModel.MODNET
            RembgMode.HYBRID -> if (repository.isModelReady(RembgModel.MODNET)) RembgModel.MODNET else RembgModel.U2NETP
        }

        isProcessingOverlayVisible = true
        progressPercent = 10
        progressMessage = when (mode) {
            RembgMode.LIFT_AND_SHIFT -> "Running Lift & Shift cutout…"
            RembgMode.HYBRID -> "Running Hybrid (${effectiveModel.displayName})…"
            else -> "Loading ${effectiveModel.displayName}…"
        }
        syncUiState()

        val srcBmp = sourceBitmap
        val estimate = CvRuntime.estimateBytes(srcBmp?.width ?: 1024, srcBmp?.height ?: 1024, 4)

        val releaseSource = sourceLeases.acquire(source)
        try {
            processingJob = scope.launch {
                val pending = AtomicReference<RembgResult?>(null)
                var worker: com.veilframe.app.cv.core.CvJob<RembgResult>? = null
                try {
                    val job = CvRuntime.engine.submit(
                        name = "background-removal",
                        priority = CvPriority.INTERACTIVE,
                        memoryEstimate = estimate,
                        timeoutMs = 60_000L,
                    ) { ctx ->
                        ctx.ensureActive()
                        val progress: suspend (RembgProgress) -> Unit = { update ->
                            ctx.ensureActive()
                            ctx.reportProgress(update.percent / 100f)
                            withContext(Dispatchers.Main) {
                                if (!ownsResult()) throw CancellationException("Obsolete removal")
                                progressPercent = update.percent
                                progressMessage = update.message
                                syncUiState()
                            }
                        }
                        val result = if (mode == RembgMode.LIFT_AND_SHIFT) {
                            ColorOsMattingPlugin.process(activity, source, trim = false, onProgress = progress)
                        } else {
                            remover.removeBackground(
                                source,
                                effectiveModel,
                                trim = false,
                                allowHybridRouting = (mode == RembgMode.HYBRID),
                                onProgress = progress,
                            )
                        }
                        pending.set(result)
                        result
                    }
                    worker = job
                    val outcome = job.await()
                    withContext(Dispatchers.Main) {
                        if (!ownsResult()) return@withContext
                        isProcessingOverlayVisible = false
                        outcome.fold(
                            onOk = { result ->
                                val newRaw = result.cutoutBitmap
                                val newResult = if (trimTransparent) MaskPostprocessor.trimTransparent(newRaw) else newRaw
                                val prevRaw = rawCutoutBitmap
                                val prevRes = resultBitmap
                                invalidateOriginalExport()
                                rawCutoutBitmap = newRaw
                                resultBitmap = newResult
                                originalMatte = result.originalMatte
                                originalInfo = result.sourceInfo.takeIf { result.originalMatte != null }
                                lastMattingSummary = result.mattingSummary
                                pending.compareAndSet(result, null)
                                if (prevRaw !== newRaw && prevRaw !== newResult) prevRaw?.let(cutoutLeases::retire)
                                if (prevRes !== newResult && prevRes !== newRaw && prevRes !== prevRaw) prevRes?.let(cutoutLeases::retire)
                                lastFailure = null
                                syncUiState()
                                if (result.warnings.isNotEmpty()) {
                                    Toast.makeText(activity, result.warnings.first(), Toast.LENGTH_SHORT).show()
                                }
                            },
                            onErr = { err ->
                                lastFailure = err.message
                                Log.e(TAG, "Background removal failed: [${err.code}] ${err.message}")
                                Toast.makeText(activity, "Removal failed: ${err.message}", Toast.LENGTH_LONG).show()
                                syncUiState()
                            },
                        )
                    }
                } catch (cancelled: CancellationException) {
                    worker?.cancel("Background removal cancelled")
                    throw cancelled
                } catch (failure: Exception) {
                    if (ownsResult()) {
                        lastFailure = failure.message
                        isProcessingOverlayVisible = false
                        Toast.makeText(activity, "Removal failed: ${failure.message}", Toast.LENGTH_LONG).show()
                        syncUiState()
                    }
                } finally {
                    withContext(NonCancellable) {
                        worker?.let {
                            if (it.isActive) it.cancel("Removal owner left")
                            it.joinWorker()
                        }
                        pending.getAndSet(null)?.cutoutBitmap?.takeUnless { it.isRecycled }?.recycle()
                    }
                }
            }.also { it.invokeOnCompletion { releaseSource() } }
        } catch (failure: Throwable) {
            releaseSource()
            isProcessingOverlayVisible = false
            syncUiState()
            throw failure
        }
    }

    private fun showModelInfoDialog() {
        showVfConfirmDialog(
            activity = activity,
            title = "AI Matting Engines",
            message = "• Lift & Shift (Cutout)\n" +
                "Hardware-accelerated neural subject separation running on-device via LiteRT GPU/CPU.\n\n" +
                "• Hybrid (Auto)\n" +
                "Detects humans and objects first: uses MODNet for portraits (when downloaded) and bundled U²-Net-P for objects/animals. Both models fuse per-region when a photo contains people and objects. Falls back to U²-Net-P only when MODNet is not installed.\n\n" +
                "• U²-Net-P (Bundled)\n" +
                "Fast on-device saliency model for products and general subjects; no download required.\n\n" +
                "• MODNet (HD Portrait)\n" +
                "High-resolution neural portrait matting specialized in fine hair and outlines.",
            confirmLabel = activity.getString(android.R.string.ok),
            cancelLabel = null,
            onConfirm = {},
        )
    }

    fun showModelManagerDialog(@Suppress("UNUSED_PARAMETER") originView: View? = null) {
        val dlg = ComponentDialog(activity).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
        }
        var refreshTick by mutableIntStateOf(0)
        val progressMap = mutableStateMapOf<String, Int>()
        val verifyingMap = mutableStateMapOf<String, Boolean>()

        val models = listOf(RembgModel.U2NETP, RembgModel.MODNET, RembgModel.COLOROS_LIFT_SHIFT)
        val modelsById = models.associateBy { it.id }
        val managerListener = object : ModelDownloadBackgroundService.DownloadListener {
            override fun onProgress(modelId: String, downloaded: Long, total: Long, percent: Int, speedBytesPerSec: Long) {
                if (modelId !in modelsById) return
                activity.runOnUiThread {
                    if (dlg.isShowing) {
                        progressMap[modelId] = percent
                        verifyingMap[modelId] = false
                        refreshTick++
                    }
                }
            }

            override fun onVerifying(modelId: String) {
                if (modelId !in modelsById) return
                activity.runOnUiThread {
                    if (dlg.isShowing) {
                        verifyingMap[modelId] = true
                        refreshTick++
                    }
                }
            }

            override fun onSuccess(modelId: String, modelType: String) {
                if (modelId !in modelsById) return
                activity.runOnUiThread {
                    progressMap.remove(modelId)
                    verifyingMap.remove(modelId)
                    refreshTick++
                    syncUiState()
                    val name = modelsById.getValue(modelId).displayName
                    Toast.makeText(activity, "$name ready!", Toast.LENGTH_SHORT).show()
                }
            }

            override fun onError(modelId: String, error: String) {
                if (modelId !in modelsById) return
                activity.runOnUiThread {
                    progressMap.remove(modelId)
                    verifyingMap.remove(modelId)
                    refreshTick++
                    if (dlg.isShowing) {
                        Toast.makeText(activity, "Download failed: $error", Toast.LENGTH_LONG).show()
                    }
                }
            }

            override fun onCancelled(modelId: String) {
                if (modelId !in modelsById) return
                activity.runOnUiThread {
                    progressMap.remove(modelId)
                    verifyingMap.remove(modelId)
                    refreshTick++
                }
            }
        }
        ModelDownloadBackgroundService.addListener(managerListener)
        dlg.setOnDismissListener {
            ModelDownloadBackgroundService.removeListener(managerListener)
            if (modelsById.keys.any { ModelDownloadBackgroundService.isDownloading(it) }) {
                ModelDownloadBackgroundService.promoteToBackground(activity)
                Toast.makeText(activity, "Download continuing in background. Check notifications.", Toast.LENGTH_SHORT).show()
            }
        }

        val view = ComposeView(activity).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                @Suppress("UNUSED_VARIABLE")
                val ignored = refreshTick
                val usedBytes = repository.getTotalStorageUsedBytes()
                val availBytes = repository.getAvailableStorageBytes()
                val usedMb = String.format(Locale.US, "%.1f MB", usedBytes / (1024.0 * 1024.0))
                val availGb = String.format(Locale.US, "%.1f GB", availBytes / (1024.0 * 1024.0 * 1024.0))
                val readyCount = repository.listReadyModels().size
                val rows = models.map { model ->
                    val isDl = ModelDownloadBackgroundService.isDownloading(model.id)
                    val isActive = when (model) {
                        RembgModel.U2NETP -> currentMode == RembgMode.U2NETP
                        RembgModel.MODNET -> currentMode == RembgMode.MODNET
                        RembgModel.COLOROS_LIFT_SHIFT -> currentMode == RembgMode.LIFT_AND_SHIFT
                    }
                    RembgModelRowUi(
                        modelId = model.id,
                        displayName = model.displayName,
                        description = model.description,
                        sizeMbFormatted = model.sizeMbFormatted,
                        isBundled = model.isBundled,
                        isReady = model.isBundled || repository.isModelReady(model),
                        isActive = isActive,
                        isDownloading = isDl,
                        isVerifying = verifyingMap[model.id] == true,
                        progressPercent = progressMap[model.id] ?: 0,
                    )
                }
                VeilFrameExpressiveTheme(context = activity) {
                    RembgModelManagerContent(
                        storageSummary = "Model storage: $usedMb used · $availGb available",
                        readySummary = "$readyCount of ${models.size} models ready",
                        rows = rows,
                        onSelect = { modelId ->
                            val model = modelsById.getValue(modelId)
                            currentMode = when (model) {
                                RembgModel.MODNET -> RembgMode.MODNET
                                RembgModel.COLOROS_LIFT_SHIFT -> RembgMode.LIFT_AND_SHIFT
                                else -> RembgMode.U2NETP
                            }
                            currentModel = model
                            releaseCutoutBitmaps()
                            syncUiState()
                            dlg.dismiss()
                        },
                        onDownload = { modelId ->
                            val model = modelsById.getValue(modelId)
                            progressMap[model.id] = 0
                            verifyingMap[model.id] = false
                            refreshTick++
                            ModelDownloadBackgroundService.startDownload(activity, "REMBG", model.id, model.displayName, runInBackground = false)
                        },
                        onRedownload = { modelId ->
                            val model = modelsById.getValue(modelId)
                            progressMap[model.id] = 0
                            verifyingMap[model.id] = false
                            refreshTick++
                            ModelDownloadBackgroundService.startDownload(
                                activity, "REMBG", model.id, model.displayName, forceRedownload = true
                            )
                        },
                        onDelete = { modelId ->
                            val model = modelsById.getValue(modelId)
                            ModelDownloadBackgroundService.cancelDownload(activity, model.id)
                            repository.deleteModel(model)
                            if (model == RembgModel.COLOROS_LIFT_SHIFT) {
                                ColorOsMattingPlugin.close()
                                if (currentMode == RembgMode.LIFT_AND_SHIFT) currentMode = RembgMode.U2NETP
                            } else {
                                sessionManager.closeSession(model)
                                if (currentMode == RembgMode.MODNET) currentMode = RembgMode.HYBRID
                            }
                            currentModel = RembgModel.U2NETP
                            refreshTick++
                            syncUiState()
                        },
                        onCancelDownload = { modelId ->
                            val model = modelsById.getValue(modelId)
                            ModelDownloadBackgroundService.cancelDownload(activity, model.id)
                            progressMap.remove(model.id)
                            verifyingMap.remove(model.id)
                            refreshTick++
                        },
                        onClose = { dlg.dismiss() },
                    )
                }
            }
        }
        attachVeilFrameDialogOwners(dlg, activity)
        dlg.setContentView(view)
        dlg.window?.apply {
            setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.6f)
        }
        dlg.show()
    }

    fun enterRefineMode() {
        val src = sourceBitmap ?: return
        val res = rawCutoutBitmap ?: return
        val probe = RefineBrushCanvasView(activity)
        var selected: Bitmap? = null
        var reduced = false
        for (edge in listOf(2048, 1024, 512, 256)) {
            var working: Bitmap? = null
            try {
                val (w, h) = BeforeAfterSplitView.previewDimensions(res.width, res.height, edge)
                val candidate = if (w == res.width && h == res.height) res
                else res.scale(w, h)
                working = candidate
                if (!probe.canEdit(candidate)) continue
                selected = candidate
                reduced = candidate !== res
                working = null
                break
            } catch (_: OutOfMemoryError) {
                // try smaller edge
            } catch (_: IllegalStateException) {
                // try smaller edge
            } finally {
                working?.takeUnless { it === res || it.isRecycled }?.recycle()
            }
        }
        probe.cleanup()
        if (selected == null) {
            Toast.makeText(activity, "Not enough memory even for a small refinement preview.", Toast.LENGTH_LONG).show()
            return
        }
        if (reduced) {
            Toast.makeText(
                activity,
                if (originalMatte != null) {
                    "Editing a lightweight preview. Original-resolution export remains available in More options."
                } else {
                    "Editing a lightweight preview. Applied edits will use the preview resolution."
                },
                Toast.LENGTH_LONG,
            ).show()
        }

        clearPendingRefine()
        pendingRefineSource = src
        pendingRefineCutout = selected
        pendingRefineToken++
        attachedRefineToken = -1L
        canUndo = false
        canRedo = false
        isRefineMode = true
        syncUiState()
        (activity as? com.veilframe.app.MainActivity)?.navigationController?.updateBackCallbackState()
    }

    fun exitRefineMode(applyEdits: Boolean) {
        val canvas = refineCanvasRef
        if (applyEdits && canvas != null) {
            val edited = if (canvas.hasEdits) canvas.getRefinedBitmap() else null
            if (edited != null) {
                val prevRaw = rawCutoutBitmap
                val prevRes = resultBitmap
                val edits = canvas.replaySnapshot()
                originalExportJob?.cancel()
                originalExportJob = null
                if (originalMatte != null) {
                    originalStrokes = originalStrokes + edits
                }
                rawCutoutBitmap = edited
                resultBitmap = if (trimTransparent) MaskPostprocessor.trimTransparent(edited) else edited
                if (prevRaw !== rawCutoutBitmap && prevRaw !== resultBitmap) {
                    prevRaw?.let(cutoutLeases::retire)
                }
                if (prevRes !== resultBitmap && prevRes !== rawCutoutBitmap) {
                    prevRes?.let(cutoutLeases::retire)
                }
                Toast.makeText(activity, "Refinement applied successfully", Toast.LENGTH_SHORT).show()
            }
        }
        canvas?.cleanup()
        refineCanvasRef = null
        clearPendingRefine()
        isRefineMode = false
        canUndo = false
        canRedo = false
        syncUiState()
        (activity as? com.veilframe.app.MainActivity)?.navigationController?.updateBackCallbackState()
    }

    fun getRefineDockView(): View? = null

    fun handlePredictiveBackProgress(@Suppress("UNUSED_PARAMETER") progress: Float, @Suppress("UNUSED_PARAMETER") edge: Int) = Unit

    fun handlePredictiveBackCancelled() = Unit

    fun handleBackPressed(): Boolean {
        if (isRefineMode) {
            exitRefineMode(applyEdits = false)
            return true
        }
        return false
    }

    private fun confirmOriginalResolutionExport(offerStandardOption: Boolean = false) {
        val source = sourceImage ?: return
        val matte = originalMatte ?: return
        val info = originalInfo ?: return
        val stdBmp = resultBitmap
        val generation = sourceGeneration
        val strokes = originalStrokes
        val jpeg = exportFormat == RembgExportFormat.JPG
        val trim = trimTransparent
        val backdrop = when (backdropMode) {
            BeforeAfterSplitView.BackgroundMode.PURE_WHITE -> CutoutBackdrop.WHITE
            BeforeAfterSplitView.BackgroundMode.PURE_BLACK -> CutoutBackdrop.BLACK
            else -> if (jpeg) CutoutBackdrop.WHITE else CutoutBackdrop.TRANSPARENT
        }
        val backgroundLabel = when (backdrop) {
            CutoutBackdrop.WHITE -> "White backdrop."
            CutoutBackdrop.BLACK -> "Black backdrop."
            else -> "Transparent backdrop."
        }
        val dimensionsLabel = if (trim) "Transparent borders are cropped before compositing."
        else "Full dimensions are preserved."
        val pngSizeNote = if (!jpeg) {
            "\n\nNote: Lossless transparent PNG preserves alpha and every pixel, so it is typically 2–5× larger than a compressed JPEG photo. Choose JPG with a solid backdrop for a smaller file."
        } else ""
        val standardSummary = if (offerStandardOption && stdBmp != null) {
            "Standard (${stdBmp.width}×${stdBmp.height}): faster export, smaller file.\n" +
                "Original (${info.width}×${info.height}): full source colors" +
                (if (strokes.isNotEmpty()) " with brush edits replayed at full resolution." else ".") +
                "\n\n$dimensionsLabel $backgroundLabel$pngSizeNote"
        } else {
            "Export original colors from ${info.width}×${info.height} with the neural matte" +
                (if (strokes.isNotEmpty()) " and recorded brush edits (edges rendered at original resolution)." else ".") +
                " $dimensionsLabel $backgroundLabel$pngSizeNote"
        }
        val onOriginalExport = {
            if (source === sourceImage && matte === originalMatte && strokes === originalStrokes && generation == sourceGeneration) {
                exportOriginalResolution(source, info, matte, generation, trim, backdrop, strokes, jpeg)
            }
        }
        if (offerStandardOption && stdBmp != null) {
            showVfChoiceDialog(
                activity = activity,
                title = "Choose export resolution",
                message = standardSummary,
                options = listOf(
                    VfDialogOption(
                        title = "Original (${info.width}×${info.height})",
                        subtitle = "Full source colors & resolution",
                        onClick = onOriginalExport,
                    ),
                    VfDialogOption(
                        title = "Standard (${stdBmp.width}×${stdBmp.height})",
                        subtitle = "Faster export, smaller file",
                        onClick = { exportStandardResolution() },
                    ),
                ),
            )
        } else {
            showVfConfirmDialog(
                activity = activity,
                title = if (jpeg) "Original-resolution JPEG" else "Original-resolution PNG",
                message = standardSummary,
                confirmLabel = "Export",
                cancelLabel = "Cancel",
                onConfirm = onOriginalExport,
            )
        }
    }

    private fun exportOriginalResolution(
        source: RembgImageSource.Staged,
        info: RembgSourceInfo,
        matte: RembgAlphaMatte,
        generation: Long,
        trim: Boolean,
        backdrop: CutoutBackdrop,
        strokes: List<CutoutStroke>,
        jpeg: Boolean,
    ) {
        if (originalExportJob?.isActive == true || processingJob?.isActive == true) return
        val release = sourceLeases.acquire(source)
        val progress = M3ExpressiveProgressDialog(activity)
        try {
            progress.show(
                title = "Original-resolution export",
                initialStatus = if (trim) "Finding original-pixel alpha bounds and encoding…"
                else "Decoding original pixels in strips and encoding…",
                isIndeterminate = true,
                cancelable = true,
                onCancel = { originalExportJob?.cancel() },
            )
            originalExportJob = scope.launch(Dispatchers.Main) {
                var destination: File? = null
                var handedOff = false
                try {
                    withContext(Dispatchers.IO) {
                        val cc = kotlin.coroutines.coroutineContext
                        val dir = File(activity.cacheDir, "cutout_transfers").apply { mkdirs() }
                        val out = File.createTempFile("cutout_original_", if (jpeg) ".jpg" else ".png", dir)
                        destination = out
                        OriginalResolutionCutout.export(
                            source,
                            info,
                            matte,
                            out,
                            trim = trim,
                            backdrop = backdrop,
                            strokes = strokes,
                            jpeg = jpeg,
                        ) { cc.ensureActive() }
                    }
                    if (generation != sourceGeneration || source !== sourceImage ||
                        matte !== originalMatte || strokes !== originalStrokes || activity.isFinishing || activity.isDestroyed
                    ) return@launch
                    progress.dismiss()
                    handedOff = onExportPngRequest(checkNotNull(destination), true)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    if (generation == sourceGeneration && source === sourceImage) {
                        Toast.makeText(activity, "Original-resolution export failed: ${failure.message}", Toast.LENGTH_LONG).show()
                    }
                } finally {
                    progress.dismiss()
                    if (!handedOff) destination?.delete()
                }
            }.also { it.invokeOnCompletion { release() } }
        } catch (failure: Throwable) {
            release()
            progress.dismiss()
            throw failure
        }
    }

    private fun saveAsSticker() {
        val bmp = resultBitmap ?: run {
            Toast.makeText(activity, "No cutout available", Toast.LENGTH_SHORT).show()
            return
        }
        val capturedName = sourceFileName
        launchCutoutExport(bmp) {
            val trimmed = MaskPostprocessor.trimTransparent(bmp)
            val resolver = activity.contentResolver
            val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val fileName = "${capturedName}_STICKER_${System.currentTimeMillis()}.png"
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/VeilFrame/Stickers")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            var success = false
            var errorDetail: String? = null
            var savedUri: Uri? = null
            try {
                val target = resolver.insert(collection, values) ?: throw java.io.IOException("MediaStore insert failed")
                savedUri = target
                resolver.openOutputStream(target)?.use { out ->
                    if (!trimmed.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                        throw java.io.IOException("Sticker PNG encoding failed")
                    }
                } ?: throw java.io.IOException("openOutputStream failed")
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                check(resolver.update(target, values, null, null) > 0) { "Could not publish sticker" }
                success = true
            } catch (cancelled: CancellationException) {
                savedUri?.let { runCatching { resolver.delete(it, null, null) } }
                throw cancelled
            } catch (e: Exception) {
                savedUri?.let { runCatching { resolver.delete(it, null, null) } }
                errorDetail = e.message ?: e.javaClass.simpleName
                Log.e(TAG, "Save sticker failed", e)
            } finally {
                if (trimmed !== bmp) trimmed.recycle()
            }
            withContext(Dispatchers.Main) {
                Toast.makeText(
                    activity,
                    if (success) {
                        "Saved as sticker to Gallery (Pictures/VeilFrame/Stickers)"
                    } else {
                        "Failed to save sticker: ${errorDetail ?: "Unknown error"}"
                    },
                    if (success) Toast.LENGTH_SHORT else Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    private fun copyImageToClipboard() {
        val bmp = resultBitmap ?: run {
            Toast.makeText(activity, "No cutout available", Toast.LENGTH_SHORT).show()
            return
        }
        val capturedGeneration = sourceGeneration
        launchCutoutExport(bmp) {
            try {
                val cacheDir = File(activity.cacheDir, "clipboard").apply { mkdirs() }
                val cacheFile = File(cacheDir, "cutout_${UUID.randomUUID()}.png")
                FileOutputStream(cacheFile).use { fos ->
                    if (!bmp.compress(Bitmap.CompressFormat.PNG, 100, fos)) {
                        throw java.io.IOException("Cutout PNG encoding failed")
                    }
                }
                val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.provider", cacheFile)
                val clip = ClipData.newUri(activity.contentResolver, "VeilFrame Cutout", uri)
                withContext(Dispatchers.Main) {
                    if (capturedGeneration != sourceGeneration) return@withContext
                    val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(clip)
                    Toast.makeText(activity, "Cutout copied to clipboard", Toast.LENGTH_SHORT).show()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Log.e(TAG, "Copy to clipboard failed", e)
                withContext(Dispatchers.Main) {
                    if (capturedGeneration != sourceGeneration) return@withContext
                    Toast.makeText(activity, "Could not copy image: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun shareCutoutImage() {
        val bmp = resultBitmap ?: run {
            Toast.makeText(activity, "No cutout available", Toast.LENGTH_SHORT).show()
            return
        }
        val capturedName = sourceFileName
        val capturedGeneration = sourceGeneration
        launchCutoutExport(bmp) {
            try {
                val cacheDir = File(activity.cacheDir, "shares").apply { mkdirs() }
                val cacheFile = File(cacheDir, "${capturedName}_${UUID.randomUUID()}_cutout.png")
                FileOutputStream(cacheFile).use { fos ->
                    if (!bmp.compress(Bitmap.CompressFormat.PNG, 100, fos)) {
                        throw java.io.IOException("Cutout PNG encoding failed")
                    }
                }
                val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.provider", cacheFile)
                withContext(Dispatchers.Main) {
                    if (capturedGeneration != sourceGeneration) return@withContext
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "image/png"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    activity.startActivity(Intent.createChooser(shareIntent, "Share Cutout"))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Log.e(TAG, "Share failed", e)
                withContext(Dispatchers.Main) {
                    if (capturedGeneration != sourceGeneration) return@withContext
                    Toast.makeText(activity, "Share failed: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun exportImage() {
        val info = originalInfo
        val raw = rawCutoutBitmap
        if (originalMatte != null && info != null && raw != null &&
            (raw.width != info.width || raw.height != info.height || originalStrokes.isNotEmpty())
        ) {
            confirmOriginalResolutionExport(offerStandardOption = true)
            return
        }
        exportStandardResolution()
    }

    private fun exportStandardResolution() {
        val bmp = resultBitmap ?: run {
            Toast.makeText(
                activity,
                if (lastFailure != null) "No cutout to save — removal failed ($lastFailure)"
                else "No cutout to save yet",
                Toast.LENGTH_SHORT,
            ).show()
            return
        }

        saveStateJob?.cancel()
        currentSaveCutoutState = SaveCutoutState.SAVING
        syncUiState()

        val isJpg = exportFormat == RembgExportFormat.JPG
        val selectedBackdrop = backdropMode
        val exportBaseName = sourceFileName
        val capturedGeneration = sourceGeneration
        launchCutoutExport(bmp) {
            var staged: File? = null
            var composite: Bitmap? = null
            var retained = false
            val cc = kotlinx.coroutines.currentCoroutineContext()
            fun checkpoint() {
                cc.ensureActive()
                if (capturedGeneration != sourceGeneration) {
                    throw CancellationException("Stale cutout export")
                }
            }
            try {
                checkpoint()
                val exportDir = File(activity.filesDir, "exports").apply { mkdirs() }
                val ext = if (isJpg) "jpg" else "png"
                val mimeType = if (isJpg) "image/jpeg" else "image/png"
                val safeName = VideoStudioIntake.safeStem(exportBaseName)
                val outFile = File.createTempFile("${safeName}_BGREMOVED_", ".$ext", exportDir)
                staged = outFile

                val background = when {
                    selectedBackdrop == BeforeAfterSplitView.BackgroundMode.PURE_BLACK -> Color.BLACK
                    isJpg || selectedBackdrop == BeforeAfterSplitView.BackgroundMode.PURE_WHITE -> Color.WHITE
                    else -> null
                }
                val finalExportBmp = if (background != null) {
                    val flat = createBitmap(bmp.width, bmp.height, Bitmap.Config.ARGB_8888)
                    composite = flat
                    Canvas(flat).apply {
                        drawColor(background)
                        drawBitmap(bmp, 0f, 0f, null)
                    }
                    flat
                } else bmp

                checkpoint()
                FileOutputStream(outFile).buffered().use { output ->
                    val encoded = if (isJpg) {
                        finalExportBmp.compress(Bitmap.CompressFormat.JPEG, 90, output)
                    } else {
                        finalExportBmp.compress(Bitmap.CompressFormat.PNG, 100, output)
                    }
                    if (!encoded) throw java.io.IOException("Cutout image encoding failed")
                }
                check(outFile.length() > 0) { "Cutout image encoding produced no bytes" }
                checkpoint()
                val savedToGallery = try {
                    MotionGalleryPublisher.publishImage(activity.contentResolver, outFile, mimeType, ::checkpoint)
                    retained = true
                    true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    Log.e(TAG, "Gallery save failed, falling back to SAF", failure)
                    false
                }

                withContext(Dispatchers.Main) {
                    if (capturedGeneration != sourceGeneration || activity.isFinishing || activity.isDestroyed) {
                        return@withContext
                    }
                    if (savedToGallery) {
                        Toast.makeText(activity, "Saved to Gallery (Pictures/VeilFrame)", Toast.LENGTH_SHORT).show()
                        currentSaveCutoutState = SaveCutoutState.SAVED
                        syncUiState()
                        saveStateJob = scope.launch {
                            delay(2000)
                            currentSaveCutoutState = SaveCutoutState.SAVE_AGAIN
                            syncUiState()
                        }
                    } else {
                        retained = onExportPngRequest(outFile, true)
                        if (!retained) {
                            Toast.makeText(activity, "Save destination unavailable", Toast.LENGTH_SHORT).show()
                        }
                        currentSaveCutoutState = SaveCutoutState.SAVE_AGAIN
                        syncUiState()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Log.e(TAG, "Cutout export failed", failure)
                withContext(Dispatchers.Main) {
                    if (capturedGeneration == sourceGeneration && !activity.isFinishing && !activity.isDestroyed) {
                        Toast.makeText(activity, "Save failed: ${failure.message ?: "Unknown error"}", Toast.LENGTH_SHORT).show()
                        currentSaveCutoutState = SaveCutoutState.SAVE_AGAIN
                        syncUiState()
                    }
                }
            } finally {
                composite?.recycle()
                if (!retained) staged?.delete()
            }
        }
    }

    private fun syncUiState() {
        val isModNetReady = repository.isModelReady(RembgModel.MODNET)
        val isLiftShiftReady = repository.isModelReady(RembgModel.COLOROS_LIFT_SHIFT)
        val (modelName, badge, tone) = when (currentMode) {
            RembgMode.LIFT_AND_SHIFT -> Triple(
                "Lift & Shift (Cutout)",
                if (isLiftShiftReady) "Ready (LiteRT)" else "Download needed",
                if (isLiftShiftReady) VfStatusTone.SUCCESS else VfStatusTone.WARNING,
            )
            RembgMode.HYBRID -> {
                val summary = lastMattingSummary
                when {
                    summary == null -> Triple(
                        "Hybrid (Auto)",
                        if (isModNetReady) "MODNet + U²-Net-P" else "U²-Net-P only",
                        if (isModNetReady) VfStatusTone.SUCCESS else VfStatusTone.INFO,
                    )
                    summary.detectorFailed -> Triple(
                        "Hybrid → ${if (summary.primaryModel == RembgModel.MODNET) "MODNet" else "U²-Net-P"}",
                        "Detector fallback",
                        VfStatusTone.WARNING,
                    )
                    summary.usedModels.size > 1 -> Triple(
                        "Hybrid · MODNet + U²-Net-P",
                        "${summary.humanCount} person · ${summary.objectCount} obj",
                        VfStatusTone.SUCCESS,
                    )
                    summary.routedToObjectModel -> Triple(
                        "Hybrid → U²-Net-P",
                        if (summary.objectCount > 0) "${summary.objectCount} object" else "No person found",
                        VfStatusTone.INFO,
                    )
                    summary.primaryModel == RembgModel.MODNET -> Triple(
                        "Hybrid → MODNet",
                        "${summary.humanCount} person",
                        VfStatusTone.SUCCESS,
                    )
                    else -> Triple(
                        "Hybrid → U²-Net-P",
                        if (isModNetReady) "Auto" else "MODNet not installed",
                        VfStatusTone.INFO,
                    )
                }
            }
            RembgMode.U2NETP -> Triple(
                "U²-Net-P (Bundled)",
                "Ready (Bundled)",
                VfStatusTone.SUCCESS,
            )
            RembgMode.MODNET -> Triple(
                "MODNet (HD Portrait)",
                if (isModNetReady) "Installed (${RembgModel.MODNET.sizeMbFormatted})" else "Download needed",
                if (isModNetReady) VfStatusTone.SUCCESS else VfStatusTone.WARNING,
            )
        }
        uiState = BackgroundRemoverUiState(
            hasSource = sourceBitmap != null,
            hasResult = resultBitmap != null,
            isRefineMode = isRefineMode,
            isProcessing = isProcessingOverlayVisible,
            progressPercent = progressPercent,
            progressMessage = progressMessage,
            mode = currentMode,
            activeModelName = modelName,
            activeModelBadge = badge,
            activeModelBadgeTone = tone,
            trimTransparent = trimTransparent,
            backdropMode = backdropMode,
            exportFormat = exportFormat,
            saveState = currentSaveCutoutState,
            splitFraction = splitFraction,
            hasOriginalMatte = originalMatte != null && originalInfo != null,
            canExportOriginalRes = originalExportJob?.isActive != true && processingJob?.isActive != true,
            originalWidth = originalInfo?.width ?: 0,
            originalHeight = originalInfo?.height ?: 0,
            standardWidth = resultBitmap?.width ?: 0,
            standardHeight = resultBitmap?.height ?: 0,
            brushMode = brushMode,
            brushRadiusPx = brushRadiusPx,
            canUndo = canUndo,
            canRedo = canRedo,
            errorText = lastFailure,
        )
    }

    override fun hasPickedMedia(): Boolean = sourceLoadJob?.isActive == true || currentSourceUri != null || sourceBitmap != null
    override fun hasUnsavedWork(): Boolean = sourceLoadJob?.isActive == true || currentSourceUri != null || resultBitmap != null
    override val isProcessing: Boolean
        get() = processingJob?.isActive == true || originalExportJob?.isActive == true || isProcessingOverlayVisible
    override val supportsBackgroundExecution: Boolean get() = false

    override fun discardAndReleaseAllResources() {
        invalidateSourceLoad()
        cancelProcessing()
        clearPendingRefine()
        splitViewRef?.setBitmaps(null, null)
        refineCanvasRef?.cleanup()
        sessionManager.closeAll()
        ColorOsMattingPlugin.close()
        downloadManager.cancelDownload()
        sourceBitmap?.recycle()
        sourceBitmap = null
        releaseCutoutBitmaps()
        releaseSourceImage()
        currentSourceUri = null
        currentSaveCutoutState = SaveCutoutState.IDLE
        isRefineMode = false
        syncUiState()
    }

    fun cancelProcessing() {
        removalGeneration++
        originalExportJob?.cancel()
        originalExportJob = null
        processingJob?.cancel()
        processingJob = null
        isProcessingOverlayVisible = false
        syncUiState()
    }
}
