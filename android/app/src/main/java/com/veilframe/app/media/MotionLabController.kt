package com.veilframe.app.media

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import android.view.View
import android.widget.Toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import com.arthenica.ffmpegkit.ReturnCode
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.veilframe.app.ui.dialogs.showWithTypography
import com.veilframe.app.R
import com.veilframe.app.databinding.DialogVideoTrimBinding
import com.veilframe.app.databinding.LayoutMotionLabBinding
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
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
    private val binding: LayoutMotionLabBinding,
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
    private var activeTrimDialog: androidx.appcompat.app.AlertDialog? = null
    private var sourceGeneration = 0L
    val currentSourceUri: Uri? get() = sourceUri
    private var videoDurationMs: Long = 0L
    private var sourceWidth: Int = 1280
    private var sourceHeight: Int = 720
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

    private fun retireOutput() = results.discard()


    init {
        wire()
        syncWithActiveService()
    }

    private fun wire() {
        binding.btnMotionLabBack.setOnClickListener { onNavigateBack() }
        binding.btnMotionLabPick.setOnClickListener { if (!isProcessing) onPickVideoRequest() }
        binding.btnMotionLabRun.setOnClickListener {
            if (isProcessing) {
                showCancelConfirmationDialog()
                return@setOnClickListener
            }

            if (outputFile != null && outputFile?.exists() == true) {
                saveToGallery()
                return@setOnClickListener
            }

            if (method == MotionMethod.RIFE) {
                val rifeManager = RifeModelManager(activity)
                if (!rifeManager.isModelReady()) {
                    showRifeDownloadDialog {
                        runInterpolation()
                    }
                    return@setOnClickListener
                }
            }
            runInterpolation()
        }
        binding.btnMotionLabDiscard.setOnClickListener {
            discardCurrentWork()
        }
        binding.btnMotionLabSave.setOnClickListener {
            saveToGallery()
        }
        binding.chipMotion60fps.setOnClickListener {
            isTarget60fps = true
            multiplier = 2
            updateControlStates()
        }
        binding.chipMotion2x.setOnClickListener {
            isTarget60fps = false
            multiplier = 2
            updateControlStates()
        }
        binding.chipMotion4x.setOnClickListener {
            isTarget60fps = false
            multiplier = 4
            updateControlStates()
        }
        binding.chipMotionRife.setOnClickListener {
            method = MotionMethod.RIFE
            syncRateChipsForMethod()
            val rifeManager = RifeModelManager(activity)
            if (!rifeManager.isModelReady()) {
                showRifeDownloadDialog {
                    // Ready for interpolation
                }
            }
            updateControlStates()
        }
        binding.chipMotionFast.setOnClickListener {
            method = MotionMethod.DIS
            syncRateChipsForMethod()
            updateControlStates()
        }
        binding.chipMotionQuality.setOnClickListener {
            method = MotionMethod.FARNEBACK
            syncRateChipsForMethod()
            updateControlStates()
        }
        syncRateChipsForMethod()
        binding.btnMotionLabTrim.setOnClickListener { if (!isProcessing) openTrimDialog() }
        binding.btnMotionSwitchModel.setOnClickListener {
            if (!isProcessing) openModelSelectorDialog()
        }
        binding.cardMotionActiveModel.setOnClickListener {
            if (!isProcessing) openModelSelectorDialog()
        }
        updateControlStates()
        // Insets: applied centrally by MainActivity's single listener (Phase-1 contract).
    }

    override fun hasPickedMedia(): Boolean = sourceUri != null
    override fun hasUnsavedWork(): Boolean = sourceUri != null || outputFile != null

    fun discardCurrentWork() {
        retireOutput()
        binding.cardMotionLabResult.visibility = View.GONE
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
        binding.chipMotion60fps.isChecked = true
        binding.chipMotionRife.isChecked = true
        syncRateChipsForMethod()
        binding.containerMotionLabProgress.visibility = View.GONE
        binding.cardMotionLabResult.visibility = View.GONE
        binding.btnMotionLabTrim.visibility = View.GONE
        binding.tvMotionLabSource.text = "No video selected"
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
            if(cancelledGeneration!=sourceGeneration || activeJobId!=null ||
                activity.isDestroyed || activity.isFinishing) return@launch
            binding.containerMotionLabProgress.visibility = View.GONE
            binding.cardMotionLabResult.visibility = View.GONE
            binding.tvMotionLabStatus.text = "Cancelled"
            updateControlStates()
        }
    }

    private fun updateControlStates() {
        val busy = isProcessing
        val hasSource = sourceUri != null
        val hasResult = outputFile != null && outputFile?.exists() == true

        // 1. Source & Trim Controls
        binding.btnMotionLabPick.isEnabled = !busy
        binding.btnMotionLabPick.alpha = if (!busy) 1.0f else 0.4f

        binding.btnMotionLabTrim.isEnabled = !busy && hasSource
        binding.btnMotionLabTrim.alpha = if (!busy && hasSource) 1.0f else 0.4f

        // 2. Method & Dynamic Rate Chips
        binding.chipMotionRife.isEnabled = !busy
        binding.chipMotionFast.isEnabled = !busy
        binding.chipMotionQuality.isEnabled = !busy
        syncRateChipsForMethod()

        // 3. Dynamic Action Button (Interpolate -> Cancel during job; hidden when Result card is shown)
        when {
            busy -> {
                binding.btnMotionLabRun.visibility = View.VISIBLE
                binding.btnMotionLabRun.isEnabled = true
                binding.btnMotionLabRun.alpha = 1.0f
                binding.btnMotionLabRun.setText(R.string.ui_cancel)
                binding.btnMotionLabRun.setIconResource(R.drawable.ic_close)
            }
            hasResult -> {
                binding.btnMotionLabRun.visibility = View.GONE
            }
            hasSource -> {
                binding.btnMotionLabRun.visibility = View.VISIBLE
                binding.btnMotionLabRun.isEnabled = true
                binding.btnMotionLabRun.alpha = 1.0f
                binding.btnMotionLabRun.setText(R.string.ui_interpolate)
                binding.btnMotionLabRun.icon = null
            }
            else -> {
                binding.btnMotionLabRun.visibility = View.VISIBLE
                binding.btnMotionLabRun.isEnabled = false
                binding.btnMotionLabRun.alpha = 0.4f
                binding.btnMotionLabRun.setText(R.string.ui_interpolate)
                binding.btnMotionLabRun.icon = null
            }
        }

        // 4. Active RIFE Model Card
        val isRife = method == MotionMethod.RIFE
        binding.cardMotionActiveModel.visibility = if (isRife) View.VISIBLE else View.GONE
        if (isRife) {
            val rifeManager = RifeModelManager(activity)
            val selected = rifeManager.getSelectedModel()
            binding.textMotionActiveModelName.text = selected.displayName
            val isDownloaded = rifeManager.isModelDownloaded(selected)
            val statusSuffix = activity.getString(
                if (isDownloaded) R.string.ui_motion_ready else R.string.ui_motion_download_needed
            )
            val vfrBadge = activity.getString(
                if (rifeManager.supportsVfrInterpolation(selected)) {
                    R.string.ui_motion_vfr_supported
                } else {
                    R.string.ui_motion_vfr_fixed_only
                }
            )
            binding.textMotionActiveModelDetails.text = activity.getString(
                R.string.ui_motion_model_details_fmt,
                selected.sizeFormatted,
                selected.requiredPadding,
                vfrBadge,
                statusSuffix
            )
            binding.btnMotionSwitchModel.isEnabled = !busy
        }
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

            val orientedW = if (rot == 90 || rot == 270) rawH else rawW
            val orientedH = if (rot == 90 || rot == 270) rawW else rawH
            val (cappedW, cappedH) = com.veilframe.app.cv.motion.MotionLabFrameSampling.fitWithinMaxEdge(
                width = orientedW.coerceAtLeast(16),
                height = orientedH.coerceAtLeast(16)
            )
            sourceWidth = cappedW
            sourceHeight = cappedH
            sourceHasAudio = hasAudioMeta.equals("yes", ignoreCase = true)
            sourceFileBytes = querySourceSizeBytes(uri)
            videoDurationMs = durationMs
            val name = queryDisplayName(uri) ?: "video"
            val durationS = durationMs / 1000
            val initialFpsHint = captureFps?.toDouble()?.takeIf { it.isFinite() && it > 0.0 }

            val skipWarning = MotionLabDialogs.shouldSkipLongVideoWarning(activity)

            if (!restoringCompleted && durationMs > MotionLabTimingContract.MAX_DURATION_MS) {
                applySourceInternal(uri, durationMs, durationS, initialFpsHint, name)
                MaterialAlertDialogBuilder(activity)
                    .setTitle(R.string.ui_motion_trim_required_title)
                    .setMessage(activity.getString(R.string.ui_motion_trim_required_msg, durationS))
                    .setPositiveButton("Trim video") { _, _ ->
                        if (!isProcessing) openTrimDialog()
                    }
                    .setNegativeButton("Later", null)
                    .showWithTypography()
            } else if (!restoringCompleted && durationS > WARN_DURATION_S && !skipWarning) {
                applySourceInternal(uri, durationMs, durationS, initialFpsHint, name)
                MotionLabDialogs.showLongVideoWarningDialog(activity, durationS)
            } else {
                applySourceInternal(uri, durationMs, durationS, initialFpsHint, name)
            }
        } catch (e: Exception) {
            Log.e(TAG, "setSource failed", e)
            binding.tvMotionLabSource.text = "Could not read that video: ${e.message}"
            binding.btnMotionLabTrim.visibility = View.GONE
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
        binding.cardMotionLabResult.visibility = View.GONE
        binding.btnMotionLabTrim.visibility = View.VISIBLE
        val initialHint = MotionLabCadencePlanner.SourceCadenceInfo(initialFpsHint, isVfr = false, sampledFrameCount = 0)
        binding.tvMotionLabSource.text = "$name · ${MotionLabCadencePlanner.formatCadenceSummary(durationS, initialHint)}"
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
                binding.tvMotionLabSource.text = "$name · ${MotionLabCadencePlanner.formatCadenceSummary(durationS, merged)}"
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
        scope.launch(Dispatchers.Main) { binding.tvMotionLabStatus.text = text }
    }

    private fun setProgress(done: Int, total: Int) {
        val pct = if (total > 0) (done * 100 / total).coerceIn(0, 100) else 0
        if (activeJobId == null) {
            MotionLabForegroundService.updateProgress(activity, "Synthesising frames ($done/$total)", pct)
        }
        scope.launch(Dispatchers.Main) {
            binding.progressMotionLab.isIndeterminate = false
            if (total > 0) {
                binding.progressMotionLab.setProgressCompat(pct, true)
            }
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
        val dialogBinding = DialogVideoTrimBinding.inflate(activity.layoutInflater)
        val dialog = MaterialAlertDialogBuilder(activity).setView(dialogBinding.root).create()

        val trimPlayer = ExoPlayer.Builder(activity).build()
        dialogBinding.trimPlayerView.player = trimPlayer
        val mediaItem = MediaItem.fromUri(currentUri)
        trimPlayer.setMediaItem(mediaItem)
        trimPlayer.prepare()

        val durSec = (videoDurationMs / 1000.0).toFloat().coerceAtLeast(1f)
        val initialEndSec = durSec
        updateRangeSliderSafely(dialogBinding.rangeSliderTrim, 0f, durSec, 0f, initialEndSec)

        dialogBinding.tvTrimStartTime.text = "00:00.0"
        dialogBinding.tvTrimEndTime.text = formatDuration((initialEndSec * 1000).toLong())
        dialogBinding.tvTrimDuration.text = formatDuration((initialEndSec * 1000).toLong())
        dialogBinding.tvTrimPlayheadPosition.text = "00:00.0"

        var lastStartSec = 0f
        var lastEndSec = initialEndSec

        trimPlayer.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                dialogBinding.btnTrimPlayPause.setIconResource(
                    if (isPlaying) R.drawable.ic_action_pause else R.drawable.ic_action_play
                )
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                dialogBinding.trimBufferingBar.visibility =
                    if (playbackState == Player.STATE_BUFFERING) View.VISIBLE else View.GONE
            }
        })

        // Live scrub seeking with visual preview
        dialogBinding.rangeSliderTrim.addOnChangeListener { slider, _, fromUser ->
            val sSec = slider.values[0]
            val eSec = slider.values[1]
            val sMs = (sSec * 1000).toLong()
            val eMs = (eSec * 1000).toLong()
            dialogBinding.tvTrimStartTime.text = formatDuration(sMs)
            dialogBinding.tvTrimEndTime.text = formatDuration(eMs)
            dialogBinding.tvTrimDuration.text = formatDuration((eMs - sMs).coerceAtLeast(0))

            if (fromUser) {
                if (Math.abs(sSec - lastStartSec) > 0.02f) {
                    lastStartSec = sSec
                    trimPlayer.pause()
                    trimPlayer.seekTo(sMs)
                    dialogBinding.tvTrimPlayheadPosition.text = formatDuration(sMs)
                } else if (Math.abs(eSec - lastEndSec) > 0.02f) {
                    lastEndSec = eSec
                    trimPlayer.pause()
                    trimPlayer.seekTo(eMs)
                    dialogBinding.tvTrimPlayheadPosition.text = formatDuration(eMs)
                }
            }
        }

        dialogBinding.btnTrimPlayPause.setOnClickListener {
            if (trimPlayer.isPlaying) {
                trimPlayer.pause()
            } else {
                val curPos = trimPlayer.currentPosition
                val sMs = (dialogBinding.rangeSliderTrim.values[0] * 1000).toLong()
                val eMs = (dialogBinding.rangeSliderTrim.values[1] * 1000).toLong()
                if (curPos < sMs || curPos >= eMs) {
                    trimPlayer.seekTo(sMs)
                }
                trimPlayer.play()
            }
        }

        val tickerJob = scope.launch(Dispatchers.Main) {
            while (isActive) {
                if (trimPlayer.isPlaying) {
                    val curPos = trimPlayer.currentPosition
                    val sMs = (dialogBinding.rangeSliderTrim.values[0] * 1000).toLong()
                    val eMs = (dialogBinding.rangeSliderTrim.values[1] * 1000).toLong()
                    if (curPos >= eMs) {
                        trimPlayer.seekTo(sMs)
                    }
                    dialogBinding.tvTrimPlayheadPosition.text = formatDuration(curPos)
                }
                delay(100L)
            }
        }

        dialogBinding.chipTrimStory15.setOnClickListener {
            val e = 15f.coerceAtMost(durSec)
            dialogBinding.rangeSliderTrim.values = listOf(0f, e)
            trimPlayer.seekTo(0L)
            dialogBinding.tvTrimPlayheadPosition.text = formatDuration(0L)
        }
        dialogBinding.chipTrimStatus30.setOnClickListener {
            val e = 30f.coerceAtMost(durSec)
            dialogBinding.rangeSliderTrim.values = listOf(0f, e)
            trimPlayer.seekTo(0L)
            dialogBinding.tvTrimPlayheadPosition.text = formatDuration(0L)
        }
        dialogBinding.chipTrimMiddle.setOnClickListener {
            val targetLen = WARN_DURATION_S.toFloat().coerceAtMost(durSec)
            val midStart = ((durSec - targetLen) / 2f).coerceAtLeast(0f)
            val midEnd = (midStart + targetLen).coerceAtMost(durSec)
            dialogBinding.rangeSliderTrim.values = listOf(midStart, midEnd)
            val seekMs = (midStart * 1000).toLong()
            trimPlayer.seekTo(seekMs)
            dialogBinding.tvTrimPlayheadPosition.text = formatDuration(seekMs)
        }
        dialogBinding.chipTrimFull.setOnClickListener {
            val e = durSec
            dialogBinding.rangeSliderTrim.values = listOf(0f, e)
            trimPlayer.seekTo(0L)
            dialogBinding.tvTrimPlayheadPosition.text = formatDuration(0L)
        }

        fun cleanup() {
            tickerJob.cancel()
            trimPlayer.stop()
            trimPlayer.release()
            dialogBinding.trimPlayerView.player = null
        }

        dialog.setOnDismissListener {
            if (activeTrimDialog === dialog) activeTrimDialog = null
            cleanup()
        }
        dialogBinding.btnTrimClose.setOnClickListener { dialog.dismiss() }
        dialogBinding.btnTrimCancel.setOnClickListener { dialog.dismiss() }
        dialogBinding.btnTrimReset.setOnClickListener {
            dialogBinding.rangeSliderTrim.values = listOf(0f, initialEndSec)
            trimPlayer.seekTo(0L)
            dialogBinding.tvTrimPlayheadPosition.text = formatDuration(0L)
        }

        dialogBinding.btnTrimApply.setOnClickListener {
            val sSec = dialogBinding.rangeSliderTrim.values[0]
            val eSec = dialogBinding.rangeSliderTrim.values[1]
            val clipDurSec = eSec - sSec
            if (clipDurSec < 0.5f) {
                Toast.makeText(activity, "Clip too short (minimum 0.5s)", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            dialog.dismiss()
            executeTrim(currentUri, sSec, clipDurSec)
        }

        activeTrimDialog = dialog
        dialog.show()
    }

    private fun executeTrim(inputUri: Uri, startSec: Float, durationSec: Float) {
        if (isProcessing || sourceUri != inputUri) return
        val generation = ++sourceGeneration
        isTrimming = true
        binding.containerMotionLabProgress.visibility = View.VISIBLE
        binding.progressMotionLab.isIndeterminate = true
        binding.tvMotionLabStatus.text = "Trimming clip via FFmpeg…"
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
                        binding.containerMotionLabProgress.visibility = View.GONE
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
        val estimatedJobBytes = MotionLabDiskBudget.estimateJobWorkspaceBytes(
            width = sourceWidth,
            height = sourceHeight,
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
            binding.tvMotionLabStatus.text = message
            updateControlStates()
            MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.vf_insufficient_storage)
                .setMessage(message)
                .setPositiveButton(android.R.string.ok, null)
                .showWithTypography()
            return
        }

        cancelRequested = false

        try {
            CvRuntime.requireAvailable()
        } catch (e: Exception) {
            binding.tvMotionLabStatus.text = "CV Runtime unavailable: ${e.message}"
            updateControlStates()
            Toast.makeText(activity, "CV Runtime unavailable: ${e.message}", Toast.LENGTH_LONG).show()
            return
        }

        binding.containerMotionLabProgress.visibility = View.VISIBLE
        binding.cardMotionLabResult.visibility = View.GONE
        binding.progressMotionLab.isIndeterminate = true
        binding.tvMotionLabStatus.text = "Starting Motion Lab in foreground service…"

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
                    binding.containerMotionLabProgress.visibility = View.VISIBLE
                    binding.cardMotionLabResult.visibility = View.GONE
                    val pct = currentJob.progressPercent
                    if (pct > 0) {
                        binding.progressMotionLab.isIndeterminate = false
                        binding.progressMotionLab.setProgressCompat(pct, true)
                        binding.tvMotionLabStatus.text = "Synthesising frames ($pct%)…"
                    } else {
                        binding.progressMotionLab.isIndeterminate = true
                        binding.tvMotionLabStatus.text = "Processing in background…"
                    }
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
                        binding.containerMotionLabProgress.visibility = View.GONE
                        binding.cardMotionLabResult.visibility = View.VISIBLE
                        val mb = outFile.length() / (1024.0 * 1024.0)
                        binding.tvMotionLabResultInfo.text =
                            "Interpolation complete · ${String.format(Locale.US, "%.1f", mb)} MB · saved to Library exports"
                        updateControlStates()
                    }
                }
                com.veilframe.app.media.JobState.FAILED -> {
                    if (activeJobId == currentJob.id) {
                        activeJobId = null
                        binding.containerMotionLabProgress.visibility = View.GONE
                        binding.tvMotionLabStatus.text = "Failed: ${currentJob.errorMessage ?: "Processing failed"}"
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
                        binding.tvMotionLabStatus.text = status
                        binding.progressMotionLab.isIndeterminate = false
                        binding.progressMotionLab.setProgressCompat(percent, true)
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
                            binding.containerMotionLabProgress.visibility = View.GONE
                            binding.tvMotionLabStatus.text = "Motion output unavailable"
                            updateControlStates()
                            return@launch
                        }
                        binding.containerMotionLabProgress.visibility = View.GONE
                        binding.cardMotionLabResult.visibility = View.VISIBLE
                        val mb = out.length() / (1024.0 * 1024.0)
                        val targetFpsStr = if (isTarget60fps) "${dynamicCfrTargetFps.roundToInt()} fps (CFR)" else "${multiplier}× frames · source cadence"
                        val outResolution = MotionLabCadencePlanner.readOutputResolution(out)
                        val resSuffix = if (outResolution != null) " · $outResolution" else ""
                        binding.tvMotionLabResultInfo.text =
                            "Interpolation complete · $targetFpsStr$resSuffix · ${String.format(Locale.US, "%.1f", mb)} MB · saved to Library exports"
                        updateControlStates()
                    }
                }
            }

            override fun onFailed(jobId: UUID, error: String) {
                if (jobId == expectedJobId) {
                    scope.launch(Dispatchers.Main) {
                        if (activeJobId != jobId || activity.isDestroyed || activity.isFinishing) return@launch
                        activeJobId = null
                        binding.containerMotionLabProgress.visibility = View.GONE
                        binding.tvMotionLabStatus.text = "Failed: $error"
                        updateControlStates()
                        Toast.makeText(activity, "Motion Lab: $error", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun syncRateChipsForMethod() {
        // Dynamically compute target rates from source FPS & VFR cadence without ever
        // forcing rate changes when switching between RIFE, Fast (DIS), and Quality.
        val rateState = MotionLabCadencePlanner.computeRateOptions(
            sourceFps = sourceFps,
            isVfr = sourceIsVfr,
            isProcessing = isProcessing
        )
        dynamicCfrTargetFps = rateState.cfrTargetFps

        fun applyChipSpec(chip: com.google.android.material.chip.Chip, spec: MotionLabCadencePlanner.RateChipSpec) {
            if (chip.text?.toString() != spec.label) {
                chip.text = spec.label
            }
            if (chip.isEnabled != spec.enabled) {
                chip.isEnabled = spec.enabled
            }
            chip.alpha = if (spec.enabled) 1f else .38f
        }

        applyChipSpec(binding.chipMotion60fps, rateState.cfrChip)
        applyChipSpec(binding.chipMotion2x, rateState.x2Chip)
        applyChipSpec(binding.chipMotion4x, rateState.x4Chip)

        // Never alter the user's selected rate simply because controls are disabled while
        // processing; only step down when not busy and the source's own FPS exceeds 120 fps.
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

        when {
            !isTarget60fps && multiplier == 4 -> if (!binding.chipMotion4x.isChecked) binding.chipMotion4x.isChecked = true
            !isTarget60fps && multiplier == 2 -> if (!binding.chipMotion2x.isChecked) binding.chipMotion2x.isChecked = true
            else -> if (!binding.chipMotion60fps.isChecked) binding.chipMotion60fps.isChecked = true
        }
    }
}
