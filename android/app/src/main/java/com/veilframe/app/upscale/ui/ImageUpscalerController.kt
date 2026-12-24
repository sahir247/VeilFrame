package com.veilframe.app.upscale.ui

import android.app.ActivityManager
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.content.FileProvider
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.toDrawable
import androidx.core.graphics.scale
import com.veilframe.app.R
import com.veilframe.app.cv.core.MemInfoMemoryProbe
import com.veilframe.app.media.MediaDecoder
import com.veilframe.app.media.ModelDownloadBackgroundService
import com.veilframe.app.media.ResourceLeases
import com.veilframe.app.navigation.ToolWorkStateContract
import com.veilframe.app.runtime.ThermalGovernor
import com.veilframe.app.ui.compose.components.VfStatusTone
import com.veilframe.app.ui.compose.components.showVfConfirmDialog
import com.veilframe.app.ui.compose.dialogs.ModelRequiredComposeDialog
import com.veilframe.app.ui.compose.theme.VeilFrameExpressiveTheme
import com.veilframe.app.ui.compose.theme.attachVeilFrameDialogOwners
import com.veilframe.app.ui.compose.upscale.ImageUpscalerCallbacks
import com.veilframe.app.ui.compose.upscale.ImageUpscalerComposeScreen
import com.veilframe.app.ui.compose.upscale.ImageUpscalerUiState
import com.veilframe.app.ui.compose.upscale.UpscaleModelManagerContent
import com.veilframe.app.ui.compose.upscale.UpscaleModelManagerRowUi
import com.veilframe.app.ui.compose.upscale.UpscaleModelSelectorContent
import com.veilframe.app.ui.compose.upscale.UpscaleSelectorOptionUi
import com.veilframe.app.upscale.UpscaleForegroundService
import com.veilframe.app.upscale.download.ModelDownloadManager
import com.veilframe.app.upscale.inference.BitmapSource
import com.veilframe.app.upscale.inference.HybridScalePlan
import com.veilframe.app.upscale.inference.NcnnNative
import com.veilframe.app.upscale.inference.PendingPublication
import com.veilframe.app.upscale.inference.SourceAccess
import com.veilframe.app.upscale.inference.ThermalShutdownException
import com.veilframe.app.upscale.inference.UpscaleInferenceEngine
import com.veilframe.app.upscale.inference.UpscaleInferenceParams
import com.veilframe.app.upscale.inference.UpscaleMemoryException
import com.veilframe.app.upscale.inference.UpscaleOutput
import com.veilframe.app.upscale.inference.UriRegionSource
import com.veilframe.app.upscale.model.ModelType
import com.veilframe.app.upscale.model.UpscaleModel
import com.veilframe.app.upscale.model.UpscaleModelRegistry
import com.veilframe.app.upscale.model.UpscaleModelRepository
import com.veilframe.app.upscale.model.UpscaleModelResolver
import com.veilframe.app.upscale.preset.UpscalePreset
import com.veilframe.app.upscale.preset.UpscalePresetRegistry
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Controller orchestrating the AI Image Upscaler M3 Expressive Compose UI, model management,
 * tiled super-resolution inference execution, and atomic artifact export.
 */
class ImageUpscalerController(
    private val activity: AppCompatActivity,
    private val composeView: ComposeView,
    private val onBackRequested: () -> Unit,
    private val onPickImageRequested: () -> Unit,
    private val onLog: (String) -> Unit = {},
) : ToolWorkStateContract {

    companion object {
        private const val TAG = "VeilFrame.ImageUpscaler"
        private const val OUTPUT_PIXEL_CAP = 200_000_000L
        private val cachePruneStarted = AtomicBoolean()
        private val staleBefore = System.currentTimeMillis() - 24L * 60 * 60 * 1000
    }

    val repository: UpscaleModelRepository = UpscaleModelRepository(activity)
    val downloadManager: ModelDownloadManager = ModelDownloadManager(activity, repository)
    private val inferenceEngine: UpscaleInferenceEngine = UpscaleInferenceEngine(activity, repository)

    private val scope = CoroutineScope(Dispatchers.Main + Job())

    var selectedUri: Uri? = null
        private set

    private var sourceBitmap: Bitmap? = null
    private var previewBitmap by mutableStateOf<Bitmap?>(null)
    private var displayResultBitmap by mutableStateOf<Bitmap?>(null)
    private var sourceAccess: SourceAccess? = null
    private var sourceW: Int = 0
    private var sourceH: Int = 0
    private var sourceInfoText: String = ""
    private var isLoadingImage: Boolean = false

    private var resultOutput: UpscaleOutput? = null
    private val outputLeases = ResourceLeases<UpscaleOutput> { it.discardUnclaimed() }
    private var activePreset: UpscalePreset = UpscalePresetRegistry.PHOTO
    private var targetScale: Int = UpscalePresetRegistry.PHOTO.defaultScale
    private var explicitModel: UpscaleModel? = null
    private var inferenceJob: Job? = null
    private var downloadJob: Job? = null
    private var currentLoadJob: Job? = null
    @Volatile private var imageLoadGeneration: Long = 0L
    private var released = false
    private var isCancelling: Boolean = false
    private var isSharing: Boolean = false
    private var isBenchmarking: Boolean = false

    private var badgeText: String = "Original"
    private var badgeTone: VfStatusTone = VfStatusTone.INFO
    private var progressIndeterminate: Boolean = true
    private var progressPercent: Int = 0
    private var progressStatus: String = ""
    private var resultDetailsText: String = ""
    private var diagHardware: String = ""
    private var diagBackend: String = ""
    private var diagProfile: String = ""
    private var diagThroughput: String = "Throughput: Idle"

    var onImportCustomModelRequested: (() -> Unit)? = null
    var inferenceParams: UpscaleInferenceParams = UpscaleInferenceParams()

    internal var uiState by mutableStateOf(ImageUpscalerUiState())
        private set

    private val callbacks = ImageUpscalerCallbacks(
        onBack = { onBackRequested() },
        onOpenModelManager = { showModelManagerDialog() },
        onPickImage = { onPickImageRequested() },
        onSelectScale = { selectScale(it) },
        onExecuteOrCancel = {
            when {
                isCancelling -> Unit
                sourceAccess == null -> onPickImageRequested()
                isProcessing -> cancelActiveOperations()
                else -> startUpscalingFlow()
            }
        },
        onSave = { saveUpscaledImage() },
        onShare = { shareUpscaledImage() },
        onSelectPreset = { selectPreset(it) },
        onOpenModelSelector = { showModelSelectorDialog() },
        onRunBenchmark = { runBenchmark() },
    )

    private fun retireSource() {
        val access = sourceAccess
        val bitmap = sourceBitmap
        val preview = previewBitmap
        sourceAccess = null
        sourceBitmap = null
        previewBitmap = null
        sourceW = 0
        sourceH = 0
        sourceInfoText = ""
        val worker = inferenceJob
        val dispose = {
            runCatching { access?.close() }
            if (bitmap != null && !bitmap.isRecycled) bitmap.recycle()
            if (preview != null && preview !== bitmap && !preview.isRecycled) preview.recycle()
        }
        if (worker != null && !worker.isCompleted) worker.invokeOnCompletion { dispose() }
        else dispose()
    }

    private fun retireResult() {
        val oldDisplay = displayResultBitmap
        displayResultBitmap = null
        val previous = resultOutput ?: run {
            if (oldDisplay != null && oldDisplay !== previewBitmap && !oldDisplay.isRecycled) oldDisplay.recycle()
            return
        }
        resultOutput = null
        if (oldDisplay != null && oldDisplay !== previewBitmap && oldDisplay !== previous.previewBitmap() && !oldDisplay.isRecycled) {
            oldDisplay.recycle()
        }
        outputLeases.retire(previous)
    }

    fun init() {
        ThermalGovernor.register(activity)

        if (cachePruneStarted.compareAndSet(false, true)) {
            scope.launch(Dispatchers.IO) {
                val cutoff = staleBefore
                listOf("upscale_outputs", "upscale_streaming", "shared_upscaled").forEach { dirName ->
                    runCatching {
                        File(activity.cacheDir, dirName).listFiles()?.forEach { f ->
                            if (f.isFile && f.lastModified() < cutoff) f.delete()
                        }
                    }
                }
            }
        }

        refreshDiagnosticsSummary()
        syncUiState()

        composeView.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        composeView.setContent {
            VeilFrameExpressiveTheme(context = activity) {
                ImageUpscalerComposeScreen(
                    state = uiState,
                    previewBitmap = displayResultBitmap ?: previewBitmap,
                    callbacks = callbacks,
                )
            }
        }
    }

    internal fun selectPreset(preset: UpscalePreset) {
        activePreset = preset
        if (preset != UpscalePresetRegistry.CUSTOM) {
            explicitModel = null
        }
        val resolved = getResolvedModel()
        if (targetScale !in resolved.supportedOutputScales) {
            targetScale = resolved.supportedOutputScales.firstOrNull() ?: resolved.nativeScale
        }
        refreshDiagnosticsSummary()
        syncUiState()
        onLog("[UPSCALER] Selected preset: ${preset.name}")
    }

    internal fun selectScale(requestedScale: Int) {
        val model = runCatching { getResolvedModel() }.getOrNull()
        if (model != null && requestedScale !in model.supportedOutputScales) {
            targetScale = model.supportedOutputScales.firstOrNull() ?: model.nativeScale
            Toast.makeText(
                activity,
                "${model.name} supports ${model.supportedOutputScales.joinToString("×, ")}× output.",
                Toast.LENGTH_SHORT,
            ).show()
            syncUiState()
            return
        }
        targetScale = requestedScale
        refreshDiagnosticsSummary()
        syncUiState()
        onLog("[UPSCALER] Target scale set to ${targetScale}×")
    }

    fun handleImageSelected(uri: Uri) {
        if (isProcessing) cancelActiveOperations()
        currentLoadJob?.cancel()
        val generation = ++imageLoadGeneration
        retireResult()
        retireSource()

        selectedUri = uri
        isLoadingImage = true
        resultDetailsText = ""
        badgeText = "Loading…"
        badgeTone = VfStatusTone.INFO
        syncUiState()

        currentLoadJob = scope.launch(Dispatchers.IO) {
            var pendingPreview: Bitmap? = null
            var pendingBitmap: Bitmap? = null
            var pendingAccess: SourceAccess? = null
            try {
                val boundsOptions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                activity.contentResolver.openInputStream(uri)?.use { s ->
                    BitmapFactory.decodeStream(s, null, boundsOptions)
                }
                if (generation != imageLoadGeneration || !isActive) return@launch

                val origW = boundsOptions.outWidth
                val origH = boundsOptions.outHeight
                if (origW <= 0 || origH <= 0) {
                    withContext(Dispatchers.Main) {
                        if (generation == imageLoadGeneration) {
                            resetToEmptySelectionState()
                            Toast.makeText(activity, "Could not decode selected image dimensions", Toast.LENGTH_SHORT).show()
                            onLog("[UPSCALER] Failed to decode selected image dimensions: ${origW}x${origH}")
                        }
                    }
                    return@launch
                }

                val heapBytes = Runtime.getRuntime().maxMemory()
                val sourceBudget = heapBytes * 35 / 100
                val fullBytes = origW.toLong() * origH.toLong() * 4L

                val preview = MediaDecoder.decodeSampled(
                    activity.contentResolver,
                    uri,
                    MediaDecoder.PREVIEW_PIXEL_CAP,
                )
                pendingPreview = preview
                if (preview == null || generation != imageLoadGeneration || !isActive) {
                    if (preview == null) {
                        withContext(Dispatchers.Main) {
                            if (generation == imageLoadGeneration) {
                                resetToEmptySelectionState()
                                Toast.makeText(activity, "Failed to load image", Toast.LENGTH_SHORT).show()
                                onLog("[UPSCALER] Failed to decode sampled preview for image")
                            }
                        }
                    }
                    return@launch
                }

                var fullBitmap: Bitmap? = null
                if (fullBytes <= sourceBudget) {
                    fullBitmap = try {
                        activity.contentResolver.openInputStream(uri)?.use { s ->
                            BitmapFactory.decodeStream(s)
                        }
                    } catch (oom: OutOfMemoryError) {
                        Log.e(TAG, "Full decode OOM at ${origW}x${origH}; falling back to streaming", oom)
                        null
                    }
                }
                pendingBitmap = fullBitmap
                if (generation != imageLoadGeneration || !isActive) return@launch

                val access: SourceAccess = if (fullBitmap != null) {
                    BitmapSource(fullBitmap)
                } else {
                    UriRegionSource(activity, uri, origW, origH)
                }
                pendingAccess = access
                val sizeBytes = getUriFileSize(uri)
                val filename = getFileName(uri) ?: uri.lastPathSegment ?: "image"

                withContext(Dispatchers.Main) {
                    if (generation != imageLoadGeneration || released) return@withContext
                    sourceAccess = access
                    sourceBitmap = fullBitmap
                    previewBitmap = preview
                    sourceW = origW
                    sourceH = origH
                    isLoadingImage = false
                    pendingAccess = null
                    pendingBitmap = null
                    pendingPreview = null

                    val sizeFormatted = String.format(Locale.US, "%.1f MB", sizeBytes / (1024.0 * 1024.0))
                    val streamingNote = if (fullBitmap == null) " · streamed" else ""
                    sourceInfoText = "$filename · ${origW}×${origH} · $sizeFormatted$streamingNote"
                    badgeText = "Original"
                    badgeTone = VfStatusTone.INFO

                    refreshDiagnosticsSummary()
                    syncUiState()
                    onLog("[UPSCALER] Loaded source image ${origW}×${origH} (in-memory=${fullBitmap != null})")
                }
            } catch (e: Exception) {
                if (e is CancellationException) return@launch
                Log.e(TAG, "Error loading image: ${e.message}", e)
                withContext(Dispatchers.Main) {
                    if (generation == imageLoadGeneration) {
                        resetToEmptySelectionState()
                        Toast.makeText(activity, "Error loading image: ${e.message}", Toast.LENGTH_SHORT).show()
                        onLog("[UPSCALER] Error loading image: ${e.message}")
                    }
                }
            } finally {
                pendingAccess?.close()
                pendingBitmap?.let { if (!it.isRecycled) it.recycle() }
                pendingPreview?.let { if (!it.isRecycled) it.recycle() }
            }
        }
    }

    private fun resetToEmptySelectionState() {
        ++imageLoadGeneration
        currentLoadJob?.cancel()
        selectedUri = null
        isLoadingImage = false
        retireResult()
        retireSource()
        resultDetailsText = ""
        badgeText = "Original"
        badgeTone = VfStatusTone.INFO
        syncUiState()
    }

    private fun getUriFileSize(uri: Uri): Long = try {
        activity.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: 0L
    } catch (_: Exception) {
        0L
    }

    fun handleCustomModelImport(uri: Uri) {
        scope.launch {
            try {
                val fileName = getFileName(uri) ?: "custom_model.zip"
                val model = withContext(Dispatchers.IO) {
                    if (fileName.endsWith(".zip", ignoreCase = true)) {
                        repository.importCustomNcnnFromZip(uri, fileName)
                    } else {
                        repository.importCustomModelFromUri(uri, fileName)
                    }
                }
                explicitModel = model
                refreshDiagnosticsSummary()
                syncUiState()
                onLog("[UPSCALER] Successfully imported custom model: ${model.name}")
                Toast.makeText(activity, "Imported custom model: ${model.name}", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Log.e(TAG, "Failed to import custom model: ${e.message}", e)
                onLog("[UPSCALER] Failed to import model: ${e.message}")
                Toast.makeText(activity, "Import failed: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun getFileName(uri: Uri): String? {
        var result: String? = null
        if (uri.scheme == "content") {
            activity.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx != -1) result = cursor.getString(idx)
                }
            }
        }
        if (result == null) {
            result = uri.path
            val cut = result?.lastIndexOf('/') ?: -1
            if (cut != -1) result = result?.substring(cut + 1)
        }
        return result
    }

    private fun refreshDiagnosticsSummary() {
        val actManager = activity.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo().also { actManager?.getMemoryInfo(it) }
        val availMb = memInfo.availMem / (1024 * 1024)
        val totalMb = memInfo.totalMem / (1024 * 1024)
        val cpuCores = Runtime.getRuntime().availableProcessors()

        diagHardware = "Device: ${Build.MANUFACTURER} ${Build.MODEL} · $cpuCores CPU cores (~${availMb}MB / ${totalMb}MB RAM)"
        val activeModel = getResolvedModel()
        if (activeModel.type == ModelType.AI_NCNN) {
            val vulkanAvailable = NcnnNative.isAvailable
            val gpuCount = if (vulkanAvailable) NcnnNative.getGpuCount() else 0
            val gpuName = if (gpuCount > 0) NcnnNative.getGpuDeviceName(0) ?: "GPU 0" else "CPU only"
            diagBackend = when {
                gpuCount > 0 -> "Active backend: NCNN Vulkan ($gpuName, $gpuCount GPU)"
                vulkanAvailable -> "Active backend: NCNN CPU (Vulkan active, 0 discrete GPU)"
                else -> "Active backend: NCNN CPU (fallback / host)"
            }
            diagProfile = "Engine: NCNN native tile (${activeModel.nativeScale}×) · thermal: ${ThermalGovernor.statusName()}"
        } else {
            diagBackend = "Active backend: CPU (algorithmic — ${activeModel.name})"
            diagProfile = "Engine: Mathematical (${activeModel.name}) · thermal: ${ThermalGovernor.statusName()}"
        }
    }

    private fun runBenchmark() {
        if (isBenchmarking) return
        isBenchmarking = true
        diagThroughput = "Testing model initialization…"
        syncUiState()
        scope.launch {
            val model = getResolvedModel()
            val startTime = System.currentTimeMillis()
            val infoText = if (model.type == ModelType.AI_NCNN) {
                if (!repository.isModelInstalled(model)) {
                    "Model not installed. Download ${model.name} to check."
                } else if (!NcnnNative.isAvailable) {
                    "NCNN native library unavailable on this platform."
                } else {
                    withContext(Dispatchers.Default) {
                        try {
                            val paramFile = repository.getNcnnParamFile(model.id)
                            val binFile = repository.getNcnnBinFile(model.id)
                            val backendName = if (NcnnNative.getGpuCount() > 0) "Vulkan GPU" else "CPU"
                            val elapsed = System.currentTimeMillis() - startTime
                            "Verified ${model.name} ($backendName) in ${elapsed}ms (param=${paramFile.length() / 1024}KB, bin=${binFile.length() / (1024 * 1024)}MB)"
                        } catch (e: Exception) {
                            "NCNN check failed: ${e.message ?: e.javaClass.simpleName}"
                        }
                    }
                }
            } else {
                val elapsed = System.currentTimeMillis() - startTime
                "Built-in algorithmic filter (${model.name}): ready (${elapsed}ms)."
            }
            withContext(Dispatchers.Main) {
                isBenchmarking = false
                diagThroughput = infoText
                syncUiState()
                Toast.makeText(activity, infoText, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun getResolvedModel(): UpscaleModel = UpscaleModelResolver.resolve(
        preset = activePreset,
        targetScale = targetScale,
        repository = repository,
        explicitModel = explicitModel,
    )

    private fun syncUiState() {
        val model = getResolvedModel()
        val supported = model.supportedOutputScales
        if (targetScale !in supported) {
            targetScale = supported.firstOrNull() ?: model.nativeScale
        }
        val isInstalled = repository.isModelInstalled(model)
        val hasImage = sourceAccess != null
        val hasResult = resultOutput != null

        val targetDimText = if (hasImage && sourceW > 0 && sourceH > 0) {
            val targetW = sourceW * targetScale
            val targetH = sourceH * targetScale
            val mp = (targetW.toLong() * targetH.toLong()) / 1_000_000.0
            val scalePlan = HybridScalePlan.create(targetScale, model.nativeScale)
            val suffix = if (model.type != ModelType.ALGORITHMIC && scalePlan.requiresRefinement) {
                " · ${scalePlan.aiScale}× AI + ${scalePlan.refinementScale}× refine"
            } else {
                ""
            }
            String.format(Locale.US, "Output: %d × %d (~%.1f MP)%s", targetW, targetH, mp, suffix)
        } else {
            "Output: — × —"
        }

        val (execLabel, execIcon) = when {
            isCancelling -> "Cancelling…" to R.drawable.ic_close
            isProcessing -> "Cancel" to R.drawable.ic_close
            !hasImage -> "Select image" to R.drawable.ic_file_pick
            !isInstalled -> "Download model & upscale" to R.drawable.ic_system_update
            hasResult -> "Upscale again" to R.drawable.ic_resize
            else -> "Upscale (${targetScale}×)" to R.drawable.ic_resize
        }

        val sizeMb = String.format(Locale.US, "%.1f MB", model.sizeBytes / (1024.0 * 1024.0))
        uiState = ImageUpscalerUiState(
            hasImage = hasImage,
            isLoadingImage = isLoadingImage,
            hasResult = hasResult,
            isProcessing = isProcessing,
            isCancelling = isCancelling,
            isSharing = isSharing,
            isBenchmarking = isBenchmarking,
            badgeText = badgeText,
            badgeTone = badgeTone,
            sourceInfo = sourceInfoText,
            supportedScales = supported,
            targetScale = targetScale,
            targetDimensionsText = targetDimText,
            progressIndeterminate = progressIndeterminate,
            progressPercent = progressPercent,
            progressStatus = progressStatus,
            resultDetailsText = resultDetailsText,
            presets = UpscalePresetRegistry.ALL_PRESETS,
            activePresetId = activePreset.id,
            activePresetDescription = activePreset.description,
            modelNameDisplay = if (explicitModel != null) {
                "${model.name} (Manual)"
            } else {
                "${model.name} (Auto · ${activePreset.name})"
            },
            modelInstalled = isInstalled,
            modelStatusText = if (isInstalled) "Installed & ready" else "Needs download ($sizeMb)",
            modelStatusTone = if (isInstalled) VfStatusTone.SUCCESS else VfStatusTone.WARNING,
            executeLabel = execLabel,
            executeIconRes = execIcon,
            diagHardware = diagHardware,
            diagBackend = diagBackend,
            diagProfile = diagProfile,
            diagThroughput = diagThroughput,
        )
    }

    private fun startUpscalingFlow() {
        val src = sourceAccess ?: run {
            Toast.makeText(activity, "Please select an image first", Toast.LENGTH_SHORT).show()
            return
        }
        val model = getResolvedModel()
        if (repository.isModelInstalled(model)) {
            executeUpscaling(src, model, targetScale)
        } else {
            showModelRequiredDialog(model)
        }
    }

    private fun showRefusalDialog(message: String, offerTwoX: Boolean) {
        if (offerTwoX && targetScale > 2) {
            showVfConfirmDialog(
                activity = activity,
                title = "Cannot run this job",
                message = message,
                confirmLabel = "Switch to 2×",
                cancelLabel = "Cancel",
                onConfirm = {
                    targetScale = 2
                    syncUiState()
                    startUpscalingFlow()
                },
            )
        } else {
            showVfConfirmDialog(
                activity = activity,
                title = "Cannot run this job",
                message = message,
                confirmLabel = "OK",
                cancelLabel = null,
                onConfirm = {},
            )
        }
        onLog("[UPSCALER] Refused: $message")
    }

    private fun evaluateExecutionGate(model: UpscaleModel, scale: Int): String? {
        val outPixels = sourceW.toLong() * scale * (sourceH.toLong() * scale)
        if (outPixels > OUTPUT_PIXEL_CAP) {
            return String.format(
                Locale.US,
                "Output would be ~%.0f MP — above the 200 MP device-safety cap. Use a smaller scale or crop the source first.",
                outPixels / 1_000_000.0,
            )
        }
        if (model.type == ModelType.ALGORITHMIC) {
            val heap = Runtime.getRuntime().maxMemory()
            val avail = try {
                MemInfoMemoryProbe().availableMemoryBytes()
            } catch (_: Throwable) {
                0L
            }
            var budget = minOf(heap * 45 / 100, 220L * 1024L * 1024L)
            if (avail > 0L) budget = minOf(budget, avail / 2)

            if (sourceBitmap == null && sourceW.toLong() * sourceH.toLong() * 4L > heap * 35 / 100) {
                return "Lanczos/Bicubic needs the whole image in memory — too large on this device. Use an AI model (streams from disk) or a smaller source."
            }
            val outBytes = outPixels * 4L
            if (outBytes > budget) {
                return String.format(
                    Locale.US,
                    "Algorithmic output needs ~%d MB in memory (current budget ~%d MB). Use an AI model (streams to disk) or a smaller scale.",
                    outBytes / (1024 * 1024),
                    budget / (1024 * 1024),
                )
            }
        }
        return null
    }

    private fun showModelRequiredDialog(model: UpscaleModel) {
        val intendedSource = sourceAccess ?: return
        val intendedScale = targetScale
        val sizeMb = String.format(Locale.US, "%.1f MB", model.sizeBytes / (1024.0 * 1024.0))
        lateinit var reqHandle: ModelRequiredComposeDialog.Handle

        val reqListener = object : ModelDownloadBackgroundService.DownloadListener {
            override fun onProgress(modelId: String, downloaded: Long, total: Long, percent: Int, speedBytesPerSec: Long) {
                if (modelId != model.id) return
                activity.runOnUiThread {
                    if (reqHandle.dialog.isShowing) {
                        val speedMb = speedBytesPerSec / (1024.0 * 1024.0)
                        reqHandle.updateProgress(
                            percent,
                            String.format(Locale.US, "Downloading: %d%% (%.1f MB/s)", percent, speedMb),
                        )
                    }
                }
            }

            override fun onVerifying(modelId: String) {
                if (modelId != model.id) return
                activity.runOnUiThread {
                    if (reqHandle.dialog.isShowing) reqHandle.showVerifying("Verifying SHA-256 integrity…")
                }
            }

            override fun onSuccess(modelId: String, modelType: String) {
                if (modelId != model.id) return
                ModelDownloadBackgroundService.removeListener(this)
                activity.runOnUiThread {
                    val shouldRun = reqHandle.dialog.isShowing && !released &&
                        intendedSource === sourceAccess && intendedScale == targetScale
                    reqHandle.dismissWithMorph()
                    syncUiState()
                    onLog("[UPSCALER] Model ${model.name} successfully downloaded and verified.")
                    if (shouldRun) executeUpscaling(intendedSource, model, intendedScale)
                }
            }

            override fun onError(modelId: String, error: String) {
                if (modelId != model.id) return
                ModelDownloadBackgroundService.removeListener(this)
                activity.runOnUiThread {
                    if (reqHandle.dialog.isShowing) reqHandle.showError("Download failed: $error")
                    onLog("[UPSCALER] Download error: $error")
                }
            }

            override fun onCancelled(modelId: String) {
                if (modelId != model.id) return
                ModelDownloadBackgroundService.removeListener(this)
                activity.runOnUiThread {
                    if (reqHandle.dialog.isShowing) reqHandle.resetIdle()
                }
            }
        }

        reqHandle = ModelRequiredComposeDialog.show(
            activity = activity,
            title = "${model.name} is required",
            message = "The selected preset uses ${model.name} ($sizeMb). Download it now to proceed?",
            downloadLabel = "Download & Upscale",
            fallbackLabel = "Use Built-in Lanczos Instead",
            originView = null,
            onCancelDownload = { ModelDownloadBackgroundService.cancelDownload(activity, model.id) },
            onDownloadClick = { h ->
                ModelDownloadBackgroundService.addListener(reqListener)
                h.showConnecting("Connecting to download server…")
                ModelDownloadBackgroundService.startDownload(activity, "UPSCALE", model.id, model.name, runInBackground = false)
            },
            onFallbackClick = {
                explicitModel = UpscaleModelRegistry.LANCZOS
                refreshDiagnosticsSummary()
                syncUiState()
                executeUpscaling(intendedSource, UpscaleModelRegistry.LANCZOS, intendedScale)
            },
            onDismiss = {
                ModelDownloadBackgroundService.removeListener(reqListener)
                if (ModelDownloadBackgroundService.isDownloading(model.id)) {
                    ModelDownloadBackgroundService.promoteToBackground(activity)
                    Toast.makeText(activity, "Download continuing in background. Check notifications.", Toast.LENGTH_SHORT).show()
                }
            },
        )
    }

    private fun executeUpscaling(src: SourceAccess, model: UpscaleModel, scale: Int) {
        if (released || src !== sourceAccess || inferenceJob?.isCompleted == false) return
        val generation = imageLoadGeneration
        fun ownsUi() = !released && generation == imageLoadGeneration && !activity.isDestroyed
        progressIndeterminate = true
        progressPercent = 0
        progressStatus = "Preparing ${model.name} pipeline…"
        syncUiState()

        val job = scope.launch {
            var unclaimed: UpscaleOutput? = null
            try {
                onLog("[UPSCALER] Starting upscale: ${model.name}, scale=${scale}×, input=${src.width}×${src.height}")

                val prep = withContext(Dispatchers.IO) {
                    val gate = evaluateExecutionGate(model, scale)
                    var p = UpscaleInferenceParams.forDevice(activity, scale)
                    var note: String? = null
                    if (gate == null) {
                        when {
                            ThermalGovernor.isThrottled -> {
                                p = p.copy(
                                    parallelWorkers = 1,
                                    chunkSize = (p.chunkSize / 2).coerceAtLeast(128),
                                )
                                note = "[UPSCALER] Thermal ${ThermalGovernor.statusName()} — efficiency profile chunk=${p.chunkSize} workers=1"
                            }
                            ThermalGovernor.batteryConstrained(activity) -> {
                                p = p.copy(parallelWorkers = 1)
                                note = "[UPSCALER] Battery constrained — efficiency profile workers=1"
                            }
                        }
                    }
                    Triple(gate, p, note)
                }
                if (!ownsUi()) return@launch
                if (prep.first != null) {
                    showRefusalDialog(prep.first!!, scale > 2)
                    syncUiState()
                    return@launch
                }
                prep.third?.let { onLog(it) }

                UpscaleForegroundService.cancelHook = { cancelActiveOperations() }
                UpscaleForegroundService.start(activity, "${model.name} · ${scale}×")

                val startTime = System.currentTimeMillis()
                val result = inferenceEngine.upscale(
                    source = src,
                    model = model,
                    targetScale = scale,
                    params = prep.second,
                    listener = object : UpscaleInferenceEngine.InferenceProgressListener {
                        override fun onProgress(currentTile: Int, totalTiles: Int, percent: Int) {
                            scope.launch(Dispatchers.Main) {
                                if (!ownsUi() || isCancelling) return@launch
                                progressIndeterminate = false
                                progressPercent = percent.coerceIn(0, 100)
                                syncUiState()
                            }
                        }

                        override fun onStatus(message: String) {
                            scope.launch(Dispatchers.Main) {
                                if (!ownsUi() || isCancelling) return@launch
                                progressStatus = message
                                syncUiState()
                                onLog("[UPSCALER] $message")
                            }
                        }

                        override fun onStage(stage: String, currentTile: Int, totalTiles: Int) {
                            scope.launch(Dispatchers.Main) {
                                if (!ownsUi() || isCancelling) return@launch
                                if (totalTiles > 1) {
                                    progressStatus = "$stage: Tile $currentTile of $totalTiles"
                                    syncUiState()
                                }
                            }
                        }
                    },
                )

                unclaimed = result.getOrNull()
                val elapsedSec = (System.currentTimeMillis() - startTime) / 1000.0

                withContext(Dispatchers.Main) {
                    if (!ownsUi() || isCancelling) return@withContext
                    result.fold(
                        onSuccess = { output ->
                            val display = displayBitmapFor(output)
                            retireResult()
                            resultOutput = output
                            displayResultBitmap = display
                            unclaimed = null

                            val resolvedModel = getResolvedModel()
                            val scalePlan = HybridScalePlan.create(scale, resolvedModel.nativeScale)
                            badgeText = if (resolvedModel.type != ModelType.ALGORITHMIC && scalePlan.requiresRefinement) {
                                "${scale}× (${scalePlan.aiScale}× AI + ${scalePlan.refinementScale}× refine)"
                            } else {
                                "Upscaled (${scale}×)"
                            }
                            badgeTone = VfStatusTone.SUCCESS

                            val mp = (output.width.toLong() * output.height) / 1_000_000.0
                            val throughput = if (elapsedSec > 0.0) mp / elapsedSec else 0.0
                            val formatText = if (output is UpscaleOutput.Streamed) "Streaming PNG" else "Lossless PNG"
                            resultDetailsText = String.format(
                                Locale.US,
                                "Upscaled %d×%d (~%.1f MP) · %s · %.1fs elapsed",
                                output.width,
                                output.height,
                                mp,
                                formatText,
                                elapsedSec,
                            )
                            diagThroughput = String.format(
                                Locale.US,
                                "Throughput: ~%.1f MP/s (%.1fs for %.1f MP)%s",
                                throughput,
                                elapsedSec,
                                mp,
                                if (output is UpscaleOutput.Streamed) " · streamed" else "",
                            )
                            onLog(
                                String.format(
                                    Locale.US,
                                    "[UPSCALER] Upscale completed in %.1fs (~%.1f MP/s): %d×%d (~%.1f MP, streamed=%b)",
                                    elapsedSec,
                                    throughput,
                                    output.width,
                                    output.height,
                                    mp,
                                    output is UpscaleOutput.Streamed,
                                ),
                            )
                            UpscaleForegroundService.notifyComplete(
                                activity,
                                "${model.name} (${output.width}×${output.height})",
                                (output as? UpscaleOutput.Streamed)?.file?.absolutePath,
                            )
                            Toast.makeText(
                                activity,
                                String.format(Locale.US, "Upscaled to %d×%d (~%.1f MP/s) in %.1fs", output.width, output.height, throughput, elapsedSec),
                                Toast.LENGTH_SHORT,
                            ).show()
                        },
                        onFailure = { err ->
                            Log.e(TAG, "Upscale failed: ${err.message}", err)
                            onLog("[UPSCALER] Error: ${err.message}")
                            when (err) {
                                is UpscaleMemoryException -> showMemoryDegradeDialog()
                                is ThermalShutdownException -> Toast.makeText(
                                    activity,
                                    "Stopped — device temperature is critical. Let it cool down, then retry.",
                                    Toast.LENGTH_LONG,
                                ).show()
                                else -> Toast.makeText(activity, "Upscale failed: ${err.message}", Toast.LENGTH_LONG).show()
                            }
                        },
                    )
                }
            } catch (_: CancellationException) {
                onLog("[UPSCALER] Upscaling job cancelled.")
            } catch (e: Exception) {
                Log.e(TAG, "Unhandled exception in upscale job: ${e.message}", e)
            } finally {
                unclaimed?.discardUnclaimed()
                withContext(NonCancellable + Dispatchers.Main) {
                    UpscaleForegroundService.cancelHook = null
                    if (resultOutput == null) {
                        UpscaleForegroundService.stop(activity)
                    }
                    isCancelling = false
                    inferenceJob = null
                    if (!released && !activity.isDestroyed) {
                        syncUiState()
                    }
                }
            }
        }
        inferenceJob = job
        syncUiState()
    }

    private fun showMemoryDegradeDialog() {
        val canLanczos = sourceBitmap != null
        when {
            canLanczos -> showVfConfirmDialog(
                activity = activity,
                title = "Neural upscale ran out of memory",
                message = "The AI pipeline exceeded this device's memory budget even with reduced tiles.\n\n" +
                    "Apply Lanczos 3 resampling instead? It is fast and memory-safe, with softer detail than the neural model.",
                confirmLabel = "Apply Lanczos 3",
                cancelLabel = "Cancel",
                onConfirm = {
                    explicitModel = UpscaleModelRegistry.LANCZOS
                    refreshDiagnosticsSummary()
                    syncUiState()
                    sourceAccess?.let { executeUpscaling(it, UpscaleModelRegistry.LANCZOS, targetScale) }
                },
            )
            targetScale > 2 -> showVfConfirmDialog(
                activity = activity,
                title = "Neural upscale ran out of memory",
                message = "The AI pipeline exceeded this device's memory budget even with reduced tiles. " +
                    "This source is streamed from disk, so the in-memory Lanczos fallback is also unavailable.",
                confirmLabel = "Retry at 2×",
                cancelLabel = "Cancel",
                onConfirm = {
                    targetScale = 2
                    syncUiState()
                    startUpscalingFlow()
                },
            )
            else -> showVfConfirmDialog(
                activity = activity,
                title = "Neural upscale ran out of memory",
                message = "The AI pipeline exceeded this device's memory budget even with reduced tiles. Try a smaller source image.",
                confirmLabel = "OK",
                cancelLabel = null,
                onConfirm = {},
            )
        }
        onLog("[UPSCALER] Memory degrade offered (lanczos=$canLanczos)")
    }

    override fun hasPickedMedia(): Boolean = selectedUri != null
    override fun hasUnsavedWork(): Boolean = selectedUri != null || resultOutput != null
    override val isProcessing: Boolean
        get() = (inferenceJob?.isActive == true || downloadJob?.isActive == true) || isCancelling
    override val supportsBackgroundExecution: Boolean
        get() = true

    override fun discardAndReleaseAllResources() {
        cancelProcessing()
        resetToEmptySelectionState()
        UpscaleForegroundService.stop(activity)
    }

    override fun moveToBackground() {
        if (isProcessing) {
            val modelName = runCatching { getResolvedModel().name }.getOrDefault("Image Upscaler")
            UpscaleForegroundService.start(activity, "$modelName · background")
        }
    }

    fun cancelProcessing() = cancelActiveOperations()

    private fun cancelActiveOperations() {
        if (isCancelling) return
        isCancelling = true
        onLog("[UPSCALER] Active operation cancellation requested.")
        progressStatus = "Cancelling upscale…"

        UpscaleForegroundService.cancelHook = null
        UpscaleForegroundService.stop(activity)

        val activeInference = inferenceJob?.isActive == true
        val activeDownload = downloadJob?.isActive == true
        inferenceJob?.cancel()
        downloadJob?.cancel()

        if (!activeInference && !activeDownload) {
            isCancelling = false
            inferenceJob = null
            downloadJob = null
        }
        syncUiState()
    }

    fun showModelSelectorDialog(@Suppress("UNUSED_PARAMETER") originView: View? = null) {
        val dlg = ComponentDialog(activity).apply { requestWindowFeature(Window.FEATURE_NO_TITLE) }
        val allNcnnModels = (UpscaleModelRegistry.NCNN_MODELS + UpscaleModelRegistry.ALL_MODELS.filter { it.isImported }).distinctBy { it.id }
        val ncnnOptions = allNcnnModels.map { m ->
            val mb = if (m.sizeBytes > 0) String.format(Locale.US, "%.1f MB", m.sizeBytes / (1024.0 * 1024.0)) else ""
            val info = if (mb.isNotEmpty()) " (${m.nativeScale}× · $mb)" else " (${m.nativeScale}×)"
            UpscaleSelectorOptionUi(
                model = m,
                title = "${m.name}$info",
                subtitle = m.description,
                isAlgorithmic = false,
            )
        }
        val algorithmicOptions = listOf(
            UpscaleModelRegistry.LANCZOS,
            UpscaleModelRegistry.BICUBIC,
            UpscaleModelRegistry.NEAREST,
        ).map { m ->
            UpscaleSelectorOptionUi(
                model = m,
                title = "${m.name} (Built-in · 0 MB)",
                subtitle = m.description,
                isAlgorithmic = true,
            )
        }
        val allById = (allNcnnModels + algorithmicOptions.map { it.model }).associateBy { it.id }
        var selectedId by mutableStateOf(explicitModel?.id)

        val view = ComposeView(activity).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                VeilFrameExpressiveTheme(context = activity) {
                    UpscaleModelSelectorContent(
                        ncnnOptions = ncnnOptions,
                        algorithmicOptions = algorithmicOptions,
                        selectedModelId = selectedId,
                        onSelectOption = { selectedId = it },
                        onApply = {
                            val chosen = selectedId?.let { allById[it] }
                            explicitModel = chosen
                            val modelForScale = chosen ?: runCatching { getResolvedModel() }.getOrNull()
                            if (modelForScale?.type == ModelType.AI_NCNN && targetScale !in modelForScale.supportedOutputScales) {
                                val corrected = modelForScale.supportedOutputScales.minByOrNull { abs(it - targetScale) }
                                if (corrected != null) {
                                    targetScale = corrected
                                    Toast.makeText(
                                        activity,
                                        "Selected model supports ${modelForScale.supportedOutputScales.joinToString(", ") { "${it}×" }} only. Set to ${corrected}×.",
                                        Toast.LENGTH_LONG,
                                    ).show()
                                }
                            }
                            refreshDiagnosticsSummary()
                            syncUiState()
                            dlg.dismiss()
                            onLog("[UPSCALER] Model explicitly selected: ${chosen?.name ?: "Auto"}")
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

    fun showCustomModelImportInstructionsDialog() {
        showVfConfirmDialog(
            activity = activity,
            title = "Import Custom NCNN Model",
            message = "VeilFrame's neural upscaler runs native Vulkan/NCNN models (not ONNX/ORT).\n\n" +
                "Archive requirements (.zip):\n" +
                "• <model_name>.param (graph)\n" +
                "• <model_name>.bin (weights)\n\n" +
                "Compatible architectures: RealSR, Real-ESRGAN, Real-ESRNet, Waifu2x, Real-CUGAN, SPAN / Compact SR.\n\n" +
                "Tap 'Select Model (.zip)' to browse device files.",
            confirmLabel = "Select Model (.zip)",
            cancelLabel = "Cancel",
            onConfirm = { onImportCustomModelRequested?.invoke() },
        )
    }

    fun showModelManagerDialog(@Suppress("UNUSED_PARAMETER") originView: View? = null) {
        val dlg = ComponentDialog(activity).apply { requestWindowFeature(Window.FEATURE_NO_TITLE) }
        val allNcnnModels = (UpscaleModelRegistry.NCNN_MODELS + UpscaleModelRegistry.ALL_MODELS.filter { it.isImported }).distinctBy { it.id }
        var refreshTick by mutableIntStateOf(0)

        val managedIds = allNcnnModels.mapTo(mutableSetOf()) { it.id }
        val managerListener = object : ModelDownloadBackgroundService.DownloadListener {
            override fun onProgress(modelId: String, downloaded: Long, total: Long, percent: Int, speedBytesPerSec: Long) {
                if (modelId !in managedIds) return
                activity.runOnUiThread { if (dlg.isShowing) refreshTick++ }
            }

            override fun onVerifying(modelId: String) {
                if (modelId !in managedIds) return
                activity.runOnUiThread { if (dlg.isShowing) refreshTick++ }
            }

            override fun onSuccess(modelId: String, modelType: String) {
                if (modelId !in managedIds) return
                activity.runOnUiThread {
                    refreshTick++
                    syncUiState()
                }
            }

            override fun onError(modelId: String, error: String) {
                if (modelId !in managedIds) return
                activity.runOnUiThread {
                    refreshTick++
                    if (dlg.isShowing) Toast.makeText(activity, "Download failed: $error", Toast.LENGTH_SHORT).show()
                }
            }

            override fun onCancelled(modelId: String) {
                if (modelId !in managedIds) return
                activity.runOnUiThread { if (dlg.isShowing) refreshTick++ }
            }
        }
        ModelDownloadBackgroundService.addListener(managerListener)
        dlg.setOnDismissListener {
            ModelDownloadBackgroundService.removeListener(managerListener)
            if (managedIds.any { ModelDownloadBackgroundService.isDownloading(it) }) {
                ModelDownloadBackgroundService.promoteToBackground(activity)
                Toast.makeText(activity, "Download continuing in background. Check notifications.", Toast.LENGTH_SHORT).show()
            }
        }

        val view = ComposeView(activity).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                @Suppress("UNUSED_VARIABLE")
                val ignored = refreshTick
                val usedMb = String.format(Locale.US, "%.1f MB", repository.getTotalStorageUsedBytes() / (1024.0 * 1024.0))
                val availGb = String.format(Locale.US, "%.1f GB", repository.getAvailableStorageBytes() / (1024.0 * 1024.0 * 1024.0))
                val installedNcnn = allNcnnModels.count { repository.isModelInstalled(it) }
                val customCount = allNcnnModels.count { it.isImported }
                val countText = "$installedNcnn of ${allNcnnModels.size} NCNN models installed" +
                    if (customCount > 0) " · $customCount custom" else ""
                val rows = allNcnnModels.map { model ->
                    UpscaleModelManagerRowUi(
                        model = model,
                        sizeFormatted = String.format(Locale.US, "%.1f MB", model.sizeBytes / (1024.0 * 1024.0)),
                        isInstalled = repository.isModelInstalled(model),
                        isDownloading = ModelDownloadBackgroundService.isDownloading(model.id),
                    )
                }
                VeilFrameExpressiveTheme(context = activity) {
                    UpscaleModelManagerContent(
                        storageSummary = "Model storage: $usedMb used · $availGb available",
                        countSummary = countText,
                        rows = rows,
                        onImportCustom = {
                            dlg.dismiss()
                            showCustomModelImportInstructionsDialog()
                        },
                        onDownload = { model ->
                            ModelDownloadBackgroundService.startDownload(activity, "UPSCALE", model.id, model.name, runInBackground = false)
                            refreshTick++
                        },
                        onDelete = { model ->
                            ModelDownloadBackgroundService.cancelDownload(activity, model.id)
                            repository.deleteModel(model.id)
                            refreshTick++
                            syncUiState()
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

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun saveUpscaledImage() {
        val output = resultOutput ?: return
        val scale = targetScale
        val releaseOutput = outputLeases.acquire(output)
        scope.launch(Dispatchers.IO, start = CoroutineStart.ATOMIC) {
            try {
                val cc = currentCoroutineContext()
                val checkpoint: () -> Unit = { cc.ensureActive() }
                checkpoint()
                val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val filename = "VeilFrame_Upscaled_${scale}x_${timestamp}_${UUID.randomUUID()}.png"
                val resolver = activity.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, filename)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/VeilFrame")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                val savedUri = resolver.insert(collection, values)
                    ?: throw java.io.IOException("MediaStore could not create destination")
                PendingPublication.run(
                    rollback = { resolver.delete(savedUri, null, null) },
                    write = {
                        val stream = resolver.openOutputStream(savedUri, "w")
                            ?: throw java.io.IOException("MediaStore destination unavailable")
                        stream.use { writeOutput(output, it, checkpoint) }
                        checkpoint()
                    },
                    publish = {
                        val ready = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                        resolver.update(savedUri, ready, null, null) == 1
                    },
                )
                withContext(Dispatchers.Main) {
                    if (released || activity.isDestroyed || activity.isFinishing || resultOutput !== output) return@withContext
                    resultDetailsText = "Saved to Pictures/VeilFrame ($filename)"
                    syncUiState()
                    Toast.makeText(activity, "Saved to Pictures/VeilFrame: $filename", Toast.LENGTH_LONG).show()
                    onLog("[UPSCALER] Saved upscaled image: $filename")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Log.e(TAG, "Error saving upscaled image", failure)
                withContext(Dispatchers.Main) {
                    if (released || activity.isDestroyed || activity.isFinishing || resultOutput !== output) return@withContext
                    resultDetailsText = "Save error: ${failure.message}. Tap Save to retry."
                    syncUiState()
                    Toast.makeText(activity, "Save error: ${failure.message}", Toast.LENGTH_SHORT).show()
                }
            } finally {
                releaseOutput()
            }
        }
    }

    private fun displayBitmapFor(output: UpscaleOutput): Bitmap {
        val bmp = output.previewBitmap() ?: return createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        val maxEdge = maxOf(bmp.width, bmp.height)
        if (maxEdge <= 4096) return bmp
        val scale = 4096f / maxEdge
        return bmp.scale(
            (bmp.width * scale).toInt().coerceAtLeast(1),
            (bmp.height * scale).toInt().coerceAtLeast(1),
        )
    }

    private fun writeOutput(output: UpscaleOutput, os: OutputStream, checkpoint: () -> Unit = {}) {
        checkpoint()
        when (output) {
            is UpscaleOutput.InMemory -> {
                if (!output.bitmap.compress(Bitmap.CompressFormat.PNG, 100, os)) {
                    throw java.io.IOException("PNG encoder failed")
                }
            }
            is UpscaleOutput.Streamed -> {
                val expected = output.file.length()
                if (expected <= 0) throw java.io.IOException("Missing upscale output")
                var copied = 0L
                output.file.inputStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        checkpoint()
                        val n = input.read(buffer)
                        if (n < 0) break
                        if (n == 0 || n.toLong() > expected - copied) {
                            throw java.io.IOException("Upscale output changed during copy")
                        }
                        os.write(buffer, 0, n)
                        copied += n
                    }
                }
                if (copied != expected) throw java.io.IOException("Incomplete upscale output copy")
            }
        }
        checkpoint()
        os.flush()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun shareUpscaledImage() {
        val output = resultOutput ?: return
        if (released || isSharing) return
        val releaseOutput = outputLeases.acquire(output)
        isSharing = true
        syncUiState()

        scope.launch(start = CoroutineStart.ATOMIC) {
            var staging: File? = null
            var published: File? = null
            var handedOff = false
            try {
                ensureActive()
                Toast.makeText(activity, "Preparing image for sharing…", Toast.LENGTH_SHORT).show()
                withContext(Dispatchers.IO) {
                    val cc = currentCoroutineContext()
                    val cacheDir = File(activity.cacheDir, "shared_upscaled")
                    check(cacheDir.isDirectory || cacheDir.mkdirs()) { "Share cache unavailable" }
                    val temp = File.createTempFile("upscaled_", ".part", cacheDir)
                    staging = temp
                    val destination = File(cacheDir, temp.name.removeSuffix(".part") + ".png")
                    FileOutputStream(temp).use { writeOutput(output, it) { cc.ensureActive() } }
                    cc.ensureActive()
                    Files.move(temp.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
                    published = destination
                }
                ensureActive()
                if (released || activity.isDestroyed || activity.isFinishing || resultOutput !== output) return@launch
                val shareFile = checkNotNull(published)
                val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.provider", shareFile)
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "image/png"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    clipData = ClipData.newUri(activity.contentResolver, "Share Upscaled Image", uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                activity.startActivity(
                    Intent.createChooser(intent, "Share Upscaled Image").apply {
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    },
                )
                handedOff = true
                onLog("[UPSCALER] Triggered share intent for upscaled image.")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Log.e(TAG, "Error sharing image: ${e.message}", e)
                if (!released && !activity.isDestroyed && !activity.isFinishing && resultOutput === output) {
                    Toast.makeText(activity, "Share error: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            } finally {
                try {
                    staging?.delete()
                    if (!handedOff) published?.delete()
                } finally {
                    releaseOutput()
                    isSharing = false
                    if (!released && !activity.isDestroyed && !activity.isFinishing) {
                        syncUiState()
                    }
                }
            }
        }
    }

    fun resetSession() {
        ++imageLoadGeneration
        currentLoadJob?.cancel()
        inferenceJob?.cancel()
        downloadJob?.cancel()
        retireResult()
        retireSource()
        selectedUri = null
        isLoadingImage = false
        UpscaleForegroundService.cancelHook = null
        UpscaleForegroundService.stop(activity)
        ThermalGovernor.unregister()
        syncUiState()
    }

    fun release() {
        released = true
        resetSession()
        scope.cancel()
    }
}
