package com.veilframe.app.media

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.net.Uri
import androidx.core.graphics.drawable.toDrawable
import android.provider.MediaStore
import android.util.Log
import android.view.View
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import com.veilframe.app.ui.compose.motion.MotionLabCallbacks
import com.veilframe.app.ui.compose.motion.MotionLabComposeScreen
import com.veilframe.app.ui.compose.motion.MotionLabUiState
import com.veilframe.app.ui.compose.motion.MotionRateChipUi
import com.veilframe.app.ui.compose.theme.VeilFrameExpressiveTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import com.arthenica.ffmpegkit.ReturnCode
import com.veilframe.app.ui.compose.components.showVfConfirmDialog
import com.veilframe.app.R
import com.veilframe.app.ui.compose.theme.attachVeilFrameDialogOwners
import com.veilframe.app.ui.compose.videostudio.VideoTrimDialogContent
import androidx.activity.ComponentDialog
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.common.MediaItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.veilframe.app.media.rife.RifeModelManager
import com.veilframe.app.media.rife.MotionModelSelectorDialog
import com.veilframe.app.VeilFrameProcessingService
import com.veilframe.app.cv.core.CvRuntime
import com.veilframe.app.cv.motion.MotionLabTimingContract
import com.veilframe.app.cv.motion.MotionLabDiskBudget
import com.veilframe.app.cv.motion.MotionLabTrimContract
import com.veilframe.app.cv.motion.MotionLabTrackInspection
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Motion Lab — RIFE neural and optical-flow frame interpolation workspace.
 *
 * Streams decoded frames through native JNI buffers / OpenCV Mats using bounded
 * proportional scaling (max long edge 1920 px), upfront estimated storage verification
 * alongside a 256 MiB free-space safety reserve, and hardware AVC / software libx264
 * encoding with original audio remuxed onto a verified CFR or VFR presentation timeline.
 *
 * Clips up to [MAX_DURATION_S]s / [MAX_FRAMES] frames are gated up front by estimated
 * free-space capacity (unbypassable) plus an advisory confirmation popup past [WARN_DURATION_S]s.
 */
class MotionLabController(
    private val activity: Activity,
    private val composeView: ComposeView,
    private val scope: CoroutineScope,
    private val onPickVideoRequest: () -> Unit,
    private val onNavigateBack: () -> Unit,
) : com.veilframe.app.navigation.ToolWorkStateContract {

    companion object {
        const val TAG = "VeilFrame.MotionLab"
        const val MAX_DURATION_S = (MotionLabTimingContract.MAX_DURATION_MS / 1000L).toInt()
        const val MAX_FRAMES = MotionLabTimingContract.MAX_SOURCE_FRAMES
        const val WARN_DURATION_S = 30
        // Save readers can outlive a controller during recreation. Keep
        // retirement and leases process-wide, not tied to an Activity.
        private val resultLeases=ResourceLeases<File>(identity=false) { file ->
            runCatching { check(!file.exists() || file.delete()) { "Motion output deletion refused" } }
                .onFailure { Log.w(TAG, "Failed retiring motion output", it) }
        }
    }

    enum class MotionMethod {
        RIFE,
        DIS,
        FARNEBACK
    }

    private var sourceUri: Uri? = null
    private var ownedTrimFile: File? = null
    private var activeTrimDialog: ComponentDialog? = null
    private var sourceGeneration = 0L
    val currentSourceUri: Uri? get() = sourceUri
    private var videoDurationMs: Long = 0L
    private var sourceRawWidth: Int = 1280
    private var sourceRawHeight: Int = 720
    private var sourceRotation: Int = 0
    private var sourceFileBytes: Long = 0L
    private var sourceHasAudio: Boolean = false
    private var sourceFps: Double? = null
    private var sourceIsVfr: Boolean = false
    private var dynamicCfrTargetFps: Double = MotionLabCadencePlanner.DEFAULT_CFR_FPS
    private var multiplier = 2
    private var isTarget60fps = true
    private var method = MotionMethod.RIFE
    private var job: Job? = null
    private var activeJobId: UUID? = null
    private var isTrimming = false
    override val isProcessing: Boolean get() = activeJobId != null || job?.isActive == true || isTrimming
    override val supportsBackgroundExecution: Boolean get() = true
    @Volatile private var cancelRequested = false
    private val results=MotionResultOwner(resultLeases)
    private val outputFile: File? get()=results.currentFile
    internal var uiState by mutableStateOf(MotionLabUiState())
        private set

    private fun retireOutput() = results.discard()

    internal fun selectMethod(next: MotionMethod) {
        method = next
        syncRateChipsForMethod()
        if (next == MotionMethod.RIFE) {
            val rifeManager = RifeModelManager(activity)
            if (!rifeManager.isModelReady()) {
                showRifeDownloadDialog {}
            }
        }
        updateControlStates()
    }

    internal fun selectCfr() {
        isTarget60fps = true
        multiplier = 2
        updateControlStates()
    }

    internal fun selectMultiplier(value: Int) {
        isTarget60fps = false
        multiplier = value
        updateControlStates()
    }

    internal fun handlePrimaryAction() {
        if (isProcessing) {
            showCancelConfirmationDialog()
            return
        }
        if (outputFile != null && outputFile?.exists() == true) {
            saveToGallery()
            return
        }
        if (method == MotionMethod.RIFE) {
            val rifeManager = RifeModelManager(activity)
            if (!rifeManager.isModelReady()) {
                showRifeDownloadDialog { runInterpolation() }
                return
            }
        }
        runInterpolation()
    }

    init {
        wire()
        syncWithActiveService()
    }

    private fun wire() {
        val callbacks = MotionLabCallbacks(
            onBack = onNavigateBack,
            onPickVideo = { if (!isProcessing) onPickVideoRequest() },
            onTrimVideo = { if (!isProcessing) openTrimDialog() },
            onSelectMethod = ::selectMethod,
            onSelectCfr = ::selectCfr,
            onSelect2x = { selectMultiplier(2) },
            onSelect4x = { selectMultiplier(4) },
            onOpenModels = { if (!isProcessing) openModelSelectorDialog() },
            onPrimaryAction = ::handlePrimaryAction,
            onDiscardResult = ::discardCurrentWork,
            onSaveResult = ::saveToGallery,
        )
        composeView.apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                VeilFrameExpressiveTheme(context = activity) {
                    MotionLabComposeScreen(state = uiState, cb = callbacks)
                }
            }
        }
        syncRateChipsForMethod()
        updateControlStates()
    }

    override fun hasPickedMedia(): Boolean = sourceUri != null
    override fun hasUnsavedWork(): Boolean = sourceUri != null || outputFile != null

    fun discardCurrentWork() {
        retireOutput()
        uiState = uiState.copy(hasResult = false, resultInfo = "")
        updateControlStates()
        Toast.makeText(activity, "Work discarded", Toast.LENGTH_SHORT).show()
    }

    override fun discardAndReleaseAllResources() {
        cancel()
        retireOutput()
        reset()
        MotionLabForegroundService.stop(activity)
    }

    fun reset() {
        sourceGeneration++
        cancelRequested = true
        activeTrimDialog?.dismiss()
        activeTrimDialog = null
        activeJobId?.let { id ->
            VeilFrameProcessingService.cancelProcessing(activity, id)
            activeJobId = null
        }
        rifeDownloadJob?.cancel()
        job?.cancel()
        isTrimming = false
        retireOutput()
        ownedTrimFile?.delete()
        ownedTrimFile = null
        sourceUri = null
        videoDurationMs = 0L
        sourceFps = null
        sourceIsVfr = false
        dynamicCfrTargetFps = MotionLabCadencePlanner.DEFAULT_CFR_FPS
        isTarget60fps = true
        multiplier = 2
        method = MotionMethod.RIFE
        uiState = uiState.copy(
            hasSource = false,
            sourceSummary = activity.getString(R.string.vf_ml_no_video_selected),
            showProgress = false,
            hasResult = false,
            resultInfo = "",
            statusText = "",
            progressPercent = 0,
            progressIndeterminate = true,
        )
        syncRateChipsForMethod()
        updateControlStates()
    }

    override fun moveToBackground() {
        // VeilFrameProcessingService is already running in foreground for activeJobId.
        // Only start MotionLabForegroundService if a local coroutine job is active without VeilFrameProcessingService.
        if (activeJobId == null && job?.isActive == true && !MotionLabForegroundService.isVeilFrameServiceRunning()) {
            val label = if (isTarget60fps) {
                "Motion Lab (${dynamicCfrTargetFps.roundToInt()} fps) in background"
            } else {
                "Motion Lab (${multiplier}x) in background"
            }
            MotionLabForegroundService.start(activity, label)
        }
    }

    private fun showCancelConfirmationDialog() {
        if (!isProcessing) return
        MotionLabDialogs.showCancelConfirmationDialog(activity) {
            if (isProcessing) cancel()
        }
    }

    fun cancel() {
        sourceGeneration++
        cancelRequested = true
        activeJobId?.let { id ->
            VeilFrameProcessingService.cancelProcessing(activity, id)
            activeJobId = null
        }
        rifeDownloadJob?.cancel()
        job?.cancel()
        isTrimming = false
        // The trim coroutine cancels its own native session; the foreground
        // service likewise owns its native sessions. Never cancel globally.
        MotionLabForegroundService.stop(activity)
        retireOutput()
        val cancelledGeneration=sourceGeneration
        scope.launch(Dispatchers.Main) {
            if (cancelledGeneration != sourceGeneration || activeJobId != null ||
                activity.isDestroyed || activity.isFinishing
            ) return@launch
            uiState = uiState.copy(
                showProgress = false,
                hasResult = false,
                statusText = "Cancelled",
            )
            updateControlStates()
        }
    }

    private fun updateControlStates() {
        val busy = isProcessing
        val hasSource = sourceUri != null
        val hasResult = outputFile != null && outputFile?.exists() == true
        syncRateChipsForMethod()

        val isRife = method == MotionMethod.RIFE
        val rifeManager = if (isRife) RifeModelManager(activity) else null
        val selected = rifeManager?.getSelectedModel()
        val isDownloaded = if (rifeManager != null && selected != null) rifeManager.isModelDownloaded(selected) else false
        val details = if (rifeManager != null && selected != null) {
            val vfrBadge = activity.getString(
                if (rifeManager.supportsVfrInterpolation(selected)) R.string.ui_motion_vfr_supported
                else R.string.ui_motion_vfr_fixed_only,
            )
            "${selected.sizeFormatted} • $vfrBadge • ${selected.requiredPadding}px pad"
        } else {
            ""
        }

        uiState = uiState.copy(
            hasSource = hasSource,
            method = method,
            isTargetCfr = isTarget60fps,
            multiplier = multiplier,
            isBusy = busy,
            hasResult = hasResult,
            activeModelName = selected?.displayName.orEmpty(),
            activeModelDetails = details,
            activeModelReady = isDownloaded,
        )
    }

    fun setSource(uri: Uri) = setSourceInternal(uri, restoringCompleted = false)

    private fun setSourceInternal(uri: Uri, restoringCompleted: Boolean) {
        if (job?.isActive == true || activeJobId != null || isTrimming) return
        sourceGeneration++
        try {
            val retriever = android.media.MediaMetadataRetriever()
            val durationMs: Long
            val captureFps: Float?
            val rawW: Int
            val rawH: Int
            val rot: Int
            val hasAudioMeta: String?
            try {
                if (uri.scheme == "file" && uri.path != null) {
                    retriever.setDataSource(uri.path)
                } else {
                    retriever.setDataSource(activity, uri)
                }
                durationMs = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                captureFps = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)?.toFloatOrNull()
                rawW = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 1280
                rawH = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 720
                rot = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                hasAudioMeta = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)
            } finally {
                runCatching { retriever.release() }
            }

            sourceRawWidth = rawW.coerceAtLeast(16)
            sourceRawHeight = rawH.coerceAtLeast(16)
            sourceRotation = when (((rot % 360) + 360) % 360) {
                90, 180, 270 -> ((rot % 360) + 360) % 360
                else -> 0
            }
            sourceHasAudio = hasAudioMeta.equals("yes", ignoreCase = true)
            sourceFileBytes = querySourceSizeBytes(uri)
            videoDurationMs = durationMs
            val name = queryDisplayName(uri) ?: "video"
            val durationS = durationMs / 1000
            val initialFpsHint = captureFps?.toDouble()?.takeIf { it.isFinite() && it > 0.0 }

            val skipWarning = MotionLabDialogs.shouldSkipLongVideoWarning(activity)

            if (!restoringCompleted && durationMs > MotionLabTimingContract.MAX_DURATION_MS) {
                applySourceInternal(uri, durationMs, durationS, initialFpsHint, name)
                showVfConfirmDialog(
                    activity = activity,
                    title = activity.getString(R.string.ui_motion_trim_required_title),
                    message = activity.getString(R.string.ui_motion_trim_required_msg, durationS),
                    confirmLabel = "Trim video",
                    cancelLabel = "Later",
                    onConfirm = {
                        if (!isProcessing) openTrimDialog()
                    },
                )
            } else if (!restoringCompleted && durationS > WARN_DURATION_S && !skipWarning) {
                applySourceInternal(uri, durationMs, durationS, initialFpsHint, name)
                MotionLabDialogs.showLongVideoWarningDialog(activity, durationS)
            } else {
                applySourceInternal(uri, durationMs, durationS, initialFpsHint, name)
            }
        } catch (e: Exception) {
            Log.e(TAG, "setSource failed", e)
            uiState = uiState.copy(sourceSummary = "Could not read that video: ${e.message}")
            updateControlStates()
        }
    }

    private fun applySourceInternal(
        uri: Uri,
        durationMs: Long,
        durationS: Long,
        initialFpsHint: Double?,
        name: String
    ) {
        if (ownedTrimFile?.let { Uri.fromFile(it) } != uri) {
            ownedTrimFile?.delete()
            ownedTrimFile = null
        }
        val gen = sourceGeneration
        sourceUri = uri
        results.clearSelection()
        videoDurationMs = durationMs
        sourceFps = initialFpsHint
        sourceIsVfr = false
        val initialHint = MotionLabCadencePlanner.SourceCadenceInfo(initialFpsHint, isVfr = false, sampledFrameCount = 0)
        uiState = uiState.copy(
            hasSource = true,
            hasResult = false,
            resultInfo = "",
            sourceSummary = "$name · ${MotionLabCadencePlanner.formatCadenceSummary(durationS, initialHint)}",
        )
        syncRateChipsForMethod()
        updateControlStates()

        scope.launch(Dispatchers.IO) {
            val probed = MotionLabCadencePlanner.probeVideoCadence(activity, uri)
            withContext(Dispatchers.Main) {
                if (gen != sourceGeneration || sourceUri != uri || activity.isDestroyed || activity.isFinishing) {
                    return@withContext
                }
                probed.measuredFps?.let { sourceFps = it }
                sourceIsVfr = probed.isVfr
                val merged = probed.copy(measuredFps = sourceFps)
                uiState = uiState.copy(
                    sourceSummary = "$name · ${MotionLabCadencePlanner.formatCadenceSummary(durationS, merged)}",
                )
                syncRateChipsForMethod()
                updateControlStates()
            }
        }
    }

    private fun querySourceSizeBytes(uri: Uri): Long = try {
        if (uri.scheme == "file" && uri.path != null) {
            File(uri.path!!).length().coerceAtLeast(0L)
        } else {
            activity.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)
                ?.use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0).coerceAtLeast(0L) else 0L }
                ?: 0L
        }
    } catch (_: Exception) {
        0L
    }

    private fun queryDisplayName(uri: Uri): String? = try {
        if (uri.scheme == "file" && uri.path != null) {
            java.io.File(uri.path!!).name
        } else {
            activity.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: uri.lastPathSegment
        }
    } catch (_: Exception) { uri.lastPathSegment }

    private fun setStatus(text: String) {
        scope.launch(Dispatchers.Main) { uiState = uiState.copy(statusText = text) }
    }

    private fun setProgress(done: Int, total: Int) {
        val pct = if (total > 0) (done * 100 / total).coerceIn(0, 100) else 0
        if (activeJobId == null) {
            MotionLabForegroundService.updateProgress(activity, "Synthesising frames ($done/$total)", pct)
        }
        scope.launch(Dispatchers.Main) {
            uiState = uiState.copy(
                progressIndeterminate = total <= 0,
                progressPercent = if (total > 0) pct else uiState.progressPercent,
            )
        }
    }

    private fun formatDuration(ms: Long): String {
        val totalSec = ms / 1000
        val min = totalSec / 60
        val sec = totalSec % 60
        val tenths = (ms % 1000) / 100
        return String.format(Locale.US, "%02d:%02d.%d", min, sec, tenths)
    }

    private fun updateRangeSliderSafely(
        slider: com.google.android.material.slider.RangeSlider,
        from: Float,
        to: Float,
        startVal: Float,
        endVal: Float
    ) {
        val safeTo = if (to <= from) from + 1f else to
        val safeStart = startVal.coerceIn(from, safeTo)
        val safeEnd = endVal.coerceIn(safeStart, safeTo)
        slider.valueFrom = from
        slider.valueTo = safeTo
        slider.values = listOf(safeStart, safeEnd)
    }

    private fun openTrimDialog() {
        val currentUri = sourceUri ?: return
        val dlg = ComponentDialog(activity).apply { requestWindowFeature(android.view.Window.FEATURE_NO_TITLE) }
        val trimPlayer = ExoPlayer.Builder(activity).build().apply {
            setMediaItem(MediaItem.fromUri(currentUri))
            prepare()
        }
        val composeView = ComposeView(activity).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                VeilFrameExpressiveTheme(context = activity) {
                    VideoTrimDialogContent(
                        player = trimPlayer,
                        durationMs = videoDurationMs,
                        initialStartMs = 0L,
                        initialEndMs = videoDurationMs,
                        middleDurationSec = WARN_DURATION_S.toFloat(),
                        formatDuration = ::formatDuration,
                        onApply = { sMs, eMs ->
                            val sSec = sMs / 1000f
                            val clipDurSec = (eMs - sMs) / 1000f
                            if (clipDurSec < 0.5f) {
                                Toast.makeText(activity, "Clip too short (minimum 0.5s)", Toast.LENGTH_SHORT).show()
                            } else {
                                dlg.dismiss()
                                executeTrim(currentUri, sSec, clipDurSec)
                            }
                        },
                        onReset = {
                            trimPlayer.seekTo(0L)
                        },
                        onClose = { dlg.dismiss() },
                    )
                }
            }
        }
        attachVeilFrameDialogOwners(dlg, activity)
        dlg.setContentView(composeView)
        dlg.window?.apply {
            setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
            setLayout(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
            addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.6f)
        }
        dlg.setOnDismissListener {
            if (activeTrimDialog === dlg) activeTrimDialog = null
            trimPlayer.stop()
            trimPlayer.release()
        }
        activeTrimDialog = dlg
        dlg.show()
    }

    private fun executeTrim(inputUri: Uri, startSec: Float, durationSec: Float) {
        if (isProcessing || sourceUri != inputUri) return
        val generation = ++sourceGeneration
        isTrimming = true
        uiState = uiState.copy(
            showProgress = true,
            progressIndeterminate = true,
            statusText = "Trimming clip via FFmpeg…",
        )
        updateControlStates()

        job = scope.launch(Dispatchers.IO) {
            var ownedInput: File? = null
            val trimmedFile = File(activity.cacheDir, "motion_clip_${UUID.randomUUID()}.mp4")
            var handedOff = false
            try {
                val localInputFile = if (inputUri.scheme == "file") {
                    File(inputUri.path ?: "")
                } else {
                    val temp = File(activity.cacheDir, "motion_temp_in_${UUID.randomUUID()}.mp4")
                    ownedInput = temp
                    activity.contentResolver.openInputStream(inputUri)?.use { input ->
                        MotionLabDiskBudget.stageInput(input,temp,activity.cacheDir)
                    } ?: error("Cannot open source video")
                    temp
                }
                check(localInputFile.isFile && localInputFile.length() > 0) { "Failed to read source video" }
                val sourceAudioTracks=MotionLabTrackInspection.audioTrackCount(localInputFile)
                val args=MotionLabTrimContract.arguments(localInputFile.absolutePath,
                    trimmedFile.absolutePath,startSec,durationSec)
                val session = MotionLabDiskBudget.monitor(check={
                    MotionLabDiskBudget.requireHeadroom(activity.cacheDir)
                }) { executeOwnedFfmpeg(args) }
                check(ReturnCode.isSuccess(session.returnCode) && trimmedFile.isFile && trimmedFile.length() > 0) {
                    "Trim failed. Please try another segment."
                }
                val trimmedTimeline=MotionLabTrackInspection.read(trimmedFile)
                MotionLabTrimContract.verifyCadence(session.getAllLogsAsString(5000),
                    trimmedTimeline.presentationUs,sourceAudioTracks,trimmedTimeline.audioTracks)
                val retriever = android.media.MediaMetadataRetriever()
                val clipDuration = try {
                    retriever.setDataSource(trimmedFile.absolutePath)
                    retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)
                        ?.toLongOrNull()?.takeIf { it > 0L } ?: error("Trimmed video has no readable duration")
                } finally { retriever.release() }
                MotionLabTrimContract.verifyDuration(clipDuration,durationSec)
                ensureActive()
                withContext(Dispatchers.Main) {
                    if (generation != sourceGeneration || sourceUri != inputUri) return@withContext
                    // setSource() rejects an active trim job; commit the validated
                    // result directly on the UI owner instead.
                    isTrimming = false
                    val previous = ownedTrimFile
                    ownedTrimFile = trimmedFile
                    applySourceInternal(Uri.fromFile(trimmedFile), clipDuration, clipDuration / 1000L,
                        null, trimmedFile.name)
                    handedOff = true
                    previous?.takeIf { it != trimmedFile }?.delete()
                    Toast.makeText(activity, "Clip trimmed (${String.format(Locale.US, "%.1f", clipDuration / 1000.0)}s)", Toast.LENGTH_SHORT).show()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Log.e(TAG, "executeTrim error", e)
                withContext(Dispatchers.Main) {
                    if (generation == sourceGeneration) Toast.makeText(activity, "Trim error: ${e.message}", Toast.LENGTH_LONG).show()
                }
            } finally {
                ownedInput?.delete()
                if (!handedOff) trimmedFile.delete()
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) {
                    if (generation == sourceGeneration) {
                        job = null
                        isTrimming = false
                        uiState = uiState.copy(showProgress = false)
                        updateControlStates()
                    }
                }
            }
        }
    }

    private var rifeDownloadJob: Job? = null

    private fun openModelSelectorDialog(onModelReady: (() -> Unit)? = null) {
        val rifeManager = RifeModelManager(activity)
        val dialog = MotionModelSelectorDialog(activity, scope, rifeManager) { spec ->
            updateControlStates()
            Toast.makeText(activity, "Active model: ${spec.shortBadge}", Toast.LENGTH_SHORT).show()
            onModelReady?.invoke()
        }
        dialog.show()
    }

    private fun showRifeDownloadDialog(onModelReady: () -> Unit) {
        val rifeManager = RifeModelManager(activity)
        if (rifeManager.isModelReady()) {
            onModelReady()
            return
        }
        openModelSelectorDialog(onModelReady)
    }

    private fun runInterpolation() {
        val uri = sourceUri ?: return
        if (isProcessing) return
        if (videoDurationMs <= 0L ||
            videoDurationMs > MotionLabTimingContract.MAX_DURATION_MS
        ) {
            Toast.makeText(
                activity,
                "Please trim or select a valid video clip before interpolation",
                Toast.LENGTH_LONG
            ).show()
            openTrimDialog()
            return
        }
        val exportDir = File(activity.filesDir, "exports").apply { mkdirs() }
        val estimatedOutFps = if (isTarget60fps) {
            dynamicCfrTargetFps
        } else {
            (sourceFps ?: 30.0) * multiplier
        }
        val plan = com.veilframe.app.cv.motion.MotionLabSourceGeometry(
            width = sourceRawWidth,
            height = sourceRawHeight,
            rotation = sourceRotation,
        ).plan(rife = method == MotionMethod.RIFE)
        val estimatedJobBytes = MotionLabDiskBudget.estimateJobWorkspaceBytes(
            width = plan.paddedWidth,
            height = plan.paddedHeight,
            outputFps = estimatedOutFps,
            durationMs = videoDurationMs,
            sourceFileBytes = sourceFileBytes,
            hasAudio = sourceHasAudio,
            includesInputStage = uri.scheme == "content"
        )
        try {
            MotionLabDiskBudget.requireUpfrontJobFit(activity.cacheDir, exportDir, estimatedJobBytes)
        } catch (storageFailure: IllegalStateException) {
            val message = storageFailure.message ?: "Insufficient free storage for Motion Lab"
            uiState = uiState.copy(statusText = message)
            updateControlStates()
            showVfConfirmDialog(
                activity = activity,
                title = activity.getString(R.string.vf_insufficient_storage),
                message = message,
                confirmLabel = activity.getString(android.R.string.ok),
                cancelLabel = "Close",
                onConfirm = {},
            )
            return
        }

        cancelRequested = false

        try {
            CvRuntime.requireAvailable()
        } catch (e: Exception) {
            uiState = uiState.copy(statusText = "CV Runtime unavailable: ${e.message}")
            updateControlStates()
            Toast.makeText(activity, "CV Runtime unavailable: ${e.message}", Toast.LENGTH_LONG).show()
            return
        }

        uiState = uiState.copy(
            showProgress = true,
            hasResult = false,
            progressIndeterminate = true,
            progressPercent = 0,
            statusText = "Starting Motion Lab in foreground service…",
        )

        val jobId = UUID.randomUUID()
        activeJobId = jobId

        val resultFile = File(exportDir, "motionlab_$jobId.mp4")
        results.clearSelection()

        attachJobCallback(jobId)
        updateControlStates()

        VeilFrameProcessingService.startMotionLab(
            context = activity,
            inputUri = uri,
            outputPath = resultFile.absolutePath,
            method = method.name,
            multiplier = multiplier,
            target60fps = isTarget60fps,
            targetOutputFps = dynamicCfrTargetFps,
            jobId = jobId
        )
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun saveToGallery() {
        val lease=results.acquireCurrent() ?: return
        val out=lease.file
        scope.launch(Dispatchers.IO, start = kotlinx.coroutines.CoroutineStart.ATOMIC) {
            try {
                val cc = kotlinx.coroutines.currentCoroutineContext()
                MotionGalleryPublisher.publishVideo(activity.contentResolver,out) { cc.ensureActive() }
                withContext(Dispatchers.Main) {
                    if (!activity.isDestroyed && !activity.isFinishing && results.isCurrent(lease))
                        Toast.makeText(activity, "Saved to Gallery (Movies/VeilFrame)", Toast.LENGTH_SHORT).show()
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Log.e(TAG, "Gallery save failed", e)
                withContext(Dispatchers.Main) {
                    if (!activity.isDestroyed && !activity.isFinishing && results.isCurrent(lease))
                        Toast.makeText(activity, "Save failed: ${e.message}", Toast.LENGTH_LONG).show()
                }
            } finally {
                lease.release()
            }
        }
    }

    fun syncWithActiveService() {
        val currentJob = VeilFrameProcessingService.activeJob
        if (currentJob != null && currentJob.type == com.veilframe.app.media.JobType.MOTION_LAB_RIFE) {
            if (activeJobId!=null && activeJobId!=currentJob.id) return
            if (sourceUri!=null && sourceUri!=currentJob.inputUri) return
            when (currentJob.state) {
                com.veilframe.app.media.JobState.RUNNING -> {
                    if (sourceUri == null) {
                        // Restore metadata before the busy flag would block intake.
                        setSourceInternal(currentJob.inputUri,restoringCompleted=true)
                    }
                    activeJobId = currentJob.id
                    val pct = currentJob.progressPercent
                    uiState = uiState.copy(
                        showProgress = true,
                        hasResult = false,
                        progressIndeterminate = pct <= 0,
                        progressPercent = pct.coerceIn(0, 100),
                        statusText = if (pct > 0) "Synthesising frames ($pct%)…" else "Processing in background…",
                    )
                    attachJobCallback(currentJob.id)
                    updateControlStates()
                }
                com.veilframe.app.media.JobState.COMPLETED -> {
                    val outUri = currentJob.outputUri
                    val outFile = outUri?.path?.let { File(it) }
                    if(activeJobId==currentJob.id) activeJobId=null
                    if (outFile != null && results.admissible(outFile)) {
                        if (sourceUri == null) {
                            setSourceInternal(currentJob.inputUri, restoringCompleted = true)
                        }
                        if(!results.adopt(outFile)) return
                        val mb = outFile.length() / (1024.0 * 1024.0)
                        uiState = uiState.copy(
                            showProgress = false,
                            hasResult = true,
                            resultInfo = "Interpolation complete · ${String.format(Locale.US, "%.1f", mb)} MB · saved to Library exports",
                        )
                        updateControlStates()
                    }
                }
                com.veilframe.app.media.JobState.FAILED -> {
                    if (activeJobId == currentJob.id) {
                        activeJobId = null
                        uiState = uiState.copy(
                            showProgress = false,
                            statusText = "Failed: ${currentJob.errorMessage ?: "Processing failed"}",
                        )
                        updateControlStates()
                    }
                }
                else -> {}
            }
        }
    }

    private fun attachJobCallback(expectedJobId: UUID) {
        MotionLabForegroundService.cancelHook = {
            scope.launch(Dispatchers.Main) {
                if (activeJobId == expectedJobId && !activity.isDestroyed && !activity.isFinishing) cancel()
            }
        }
        VeilFrameProcessingService.jobCallback = object : VeilFrameProcessingService.Companion.JobCallback {
            override fun onProgress(jobId: UUID, percent: Int, status: String) {
                if (jobId == expectedJobId) {
                    scope.launch(Dispatchers.Main) {
                        if (activeJobId != jobId || activity.isDestroyed || activity.isFinishing) return@launch
                        uiState = uiState.copy(
                            statusText = status,
                            progressIndeterminate = false,
                            progressPercent = percent.coerceIn(0, 100),
                        )
                    }
                }
            }

            override fun onCompleted(jobId: UUID, outputPath: String) {
                if (jobId == expectedJobId) {
                    val out = File(outputPath)
                    scope.launch(Dispatchers.Main) {
                        if (activeJobId != jobId || activity.isDestroyed || activity.isFinishing) return@launch
                        activeJobId = null
                        if (!results.adopt(out)) {
                            uiState = uiState.copy(showProgress = false, statusText = "Motion output unavailable")
                            updateControlStates()
                            return@launch
                        }
                        val mb = out.length() / (1024.0 * 1024.0)
                        val targetFpsStr = if (isTarget60fps) {
                            activity.getString(R.string.vf_ml_target_fps_cfr, dynamicCfrTargetFps.roundToInt())
                        } else {
                            activity.getString(R.string.vf_ml_target_multiplier_cadence, multiplier)
                        }
                        val outResolution = MotionLabCadencePlanner.readOutputResolution(out)
                        val resSuffix = if (outResolution != null) " · $outResolution" else ""
                        uiState = uiState.copy(
                            showProgress = false,
                            hasResult = true,
                            resultInfo = "Interpolation complete · $targetFpsStr$resSuffix · ${String.format(Locale.US, "%.1f", mb)} MB · saved to Library exports",
                        )
                        updateControlStates()
                    }
                }
            }

            override fun onFailed(jobId: UUID, error: String) {
                if (jobId == expectedJobId) {
                    scope.launch(Dispatchers.Main) {
                        if (activeJobId != jobId || activity.isDestroyed || activity.isFinishing) return@launch
                        activeJobId = null
                        uiState = uiState.copy(showProgress = false, statusText = "Failed: $error")
                        updateControlStates()
                        Toast.makeText(activity, "Motion Lab: $error", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun syncRateChipsForMethod() {
        val rateState = MotionLabCadencePlanner.computeRateOptions(
            sourceFps = sourceFps,
            isVfr = sourceIsVfr,
            isProcessing = isProcessing,
        )
        dynamicCfrTargetFps = rateState.cfrTargetFps

        if (!isProcessing) {
            if (!isTarget60fps && multiplier == 4 && !rateState.x4Chip.enabled) {
                if (rateState.x2Chip.enabled) {
                    multiplier = 2
                } else {
                    isTarget60fps = true
                    multiplier = 2
                }
            } else if (!isTarget60fps && multiplier == 2 && !rateState.x2Chip.enabled) {
                isTarget60fps = true
                multiplier = 2
            }
        }

        uiState = uiState.copy(
            cfrChip = MotionRateChipUi(rateState.cfrChip.localizedLabel(activity), rateState.cfrChip.enabled),
            x2Chip = MotionRateChipUi(rateState.x2Chip.localizedLabel(activity), rateState.x2Chip.enabled),
            x4Chip = MotionRateChipUi(rateState.x4Chip.localizedLabel(activity), rateState.x4Chip.enabled),
            isTargetCfr = isTarget60fps,
            multiplier = multiplier,
        )
    }
}
