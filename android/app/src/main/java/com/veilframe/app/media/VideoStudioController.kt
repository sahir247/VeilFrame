package com.veilframe.app.media

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import com.arthenica.ffmpegkit.FFmpegKit
import com.veilframe.app.ui.compose.components.showVfConfirmDialog
import com.veilframe.app.R
import com.veilframe.app.navigation.ToolWorkStateContract
import com.veilframe.app.privacy.PiiNcnnEngine
import com.veilframe.app.ui.compose.videostudio.StudioVideoThumbUi
import com.veilframe.app.ui.compose.videostudio.VideoStudioUiState
import com.veilframe.app.ui.compose.videostudio.buildVideoEditSummaryItems
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

data class StudioVideoItem(
    val uri: Uri,
    val file: File,
    val displayName: String,
    val originalBytes: Long,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    var thumbnailBitmap: Bitmap? = null,
    val editState: VideoEditState = VideoEditState(),
    var copyJob: Job? = null,
    val hasAudio: Boolean = true,
)

/**
 * Controller managing the M3 Expressive Compose Mobile Video Studio workspace.
 * Coordinates between Compose UI state, edit models, FFmpegKit exports, AI pipelines,
 * and the Media3 [VideoPlayerController].
 */
class VideoStudioController(
    internal val activity: AppCompatActivity,
    internal val composeView: ComposeView,
    val playerController: VideoPlayerController,
    internal val safManager: SafDestinationManager,
    internal val scope: CoroutineScope,
    internal val onPickVideoRequest: () -> Unit,
    internal val onAddMoreVideoRequest: () -> Unit = onPickVideoRequest,
    internal val onPickAudioTracksRequest: () -> Unit = {},
    internal val onPickFolderRequest: () -> Unit,
    internal val onExportFileRequest: (File) -> Unit,
    internal val onShareFileRequest: (File, String) -> Unit,
    internal val onNavigateHome: () -> Unit,
) : ToolWorkStateContract {

    val editState = VideoEditState()
    val outputConfig = VideoOutputConfig()

    val selectedMediaList = mutableListOf<StudioVideoItem>()
    var currentMediaIndex: Int = 0
        private set
    val currentItem: StudioVideoItem? get() = selectedMediaList.getOrNull(currentMediaIndex)

    val selectedUri: Uri? get() = currentItem?.uri
    val originalFile: File? get() = currentItem?.file
    val originalBytes: Long get() = currentItem?.originalBytes ?: 0L
    internal var lastResultFile: File? = null
    internal var lastResultFiles: List<File> = emptyList()
    internal var lastResultBaseName: String = "compressed_video"
    internal var lastResultDir: File? = null
    internal var lastExtractedAudioDir: File? = null
    internal var lastResultZipFile: File? = null
    internal var lastResultExt: String = "mp4"
    internal var lastResultOriginalBytes: Long = 0L
    internal var lastResultCompressedBytes: Long = 0L
    internal var batchActionJob: Job? = null
    internal val videoSessionRegistry = VideoSessionRegistry { id -> FFmpegKit.cancel(id) }

    internal var compressionJob: Job? = null
    internal var audioImportJob: Job? = null
    internal var audioMixDraftImportListener: ((List<AudioOverlayTrack>) -> Unit)? = null
    internal var audioMixImportError by mutableStateOf<String?>(null)
    internal var isAudioMixImporting by mutableStateOf(false)
    internal var piiScanJob: Job? = null
    internal var reframeJob: Job? = null
    internal var isScrubbing: Boolean = false

    @Volatile
    internal var activeGeneration: Long = 0L
    internal val loadToken = AtomicLong(0L)
    internal var loadJob: Job? = null

    @Volatile
    internal var released = false
    internal val ownedVideoFiles = linkedSetOf<File>()
    internal val videoFileLeases = ResourceLeases<File>(identity = false) { it.delete() }

    internal var uiState by mutableStateOf(VideoStudioUiState(destinationName = safManager.videoDestinationName))
    internal var thumbnailBitmapState by mutableStateOf<Bitmap?>(null)
    internal var beforeStatsCache: String = "No video selected"
    internal var afterStatsCache: String = "Select a video to calculate"
    internal var actualStatsCache: String? = null
    internal var customTargetMbText: String = ""
    internal var activeColorPreviewOverride: String? = null

    internal fun launchVideoRead(files: List<File>, block: suspend CoroutineScope.() -> Unit): Job {
        val leases = mutableListOf<() -> Unit>()
        try {
            for (file in files.distinct()) leases.add(videoFileLeases.acquire(file))
            return scope.launch(Dispatchers.IO, block = block).also { job ->
                job.invokeOnCompletion { leases.forEach { it() } }
            }
        } catch (failure: Throwable) {
            leases.forEach { it() }
            throw failure
        }
    }

    internal val TAG = "VeilFrame.VideoStudio"
    internal var piiEngine: PiiNcnnEngine? = null
    internal val piiLock = Any()

    internal fun getOrInitPiiEngine(): PiiNcnnEngine? = synchronized(piiLock) {
        if (released) return@synchronized null
        if (piiEngine == null) {
            try {
                piiEngine = PiiNcnnEngine(activity)
            } catch (t: Throwable) {
                Log.w(TAG, "PiiNcnnEngine initialization failed: ${t.message}")
            }
        }
        piiEngine
    }

    internal var stabilizationJob: Job? = null
    internal var videoRedactionJob: Job? = null

    fun initWorkspace() = bindWorkspaceControls()

    fun onDestinationFolderSelected(uri: Uri) {
        safManager.takePersistablePermission(uri)
        safManager.videoDestinationUri = uri
        val name = safManager.getFolderDisplayName(uri)
        safManager.videoDestinationName = name
        uiState = uiState.copy(destinationName = name)
    }

    fun handleVideoSelected(uri: Uri) {
        handleVideosSelected(listOf(uri))
    }

    fun handleVideosSelected(uris: List<Uri>) {
        if (uris.isEmpty() || released) return
        clear()
        loadVideos(uris, isAppend = false)
    }

    fun handleVideosAdded(uris: List<Uri>) {
        if (uris.isEmpty() || released) return
        loadVideos(uris, isAppend = true)
    }

    private fun loadVideos(uris: List<Uri>, isAppend: Boolean) {
        val currentToken = loadToken.incrementAndGet()
        uiState = uiState.copy(isLoading = true, loadingStatus = "Loading ${uris.size} video(s)…", isBuffering = true)

        loadJob?.cancel()
        loadJob = scope.launch(Dispatchers.IO) {
            val newItems = mutableListOf<StudioVideoItem>()
            var adopted = false
            val cc = kotlin.coroutines.coroutineContext
            try {
                for (uri in uris) {
                    cc.ensureActive()
                    if (released || currentToken != loadToken.get()) break
                    var staged: File? = null
                    var thumbnail: Bitmap? = null
                    try {
                        val displayName = getDisplayName(uri)
                        val ext = displayName.substringAfterLast('.', "").lowercase(Locale.US)
                        val supported = setOf("mp4", "mov", "m4v", "webm", "mkv", "avi", "3gp", "flv", "ts", "wmv")
                        val mime = activity.contentResolver.getType(uri).orEmpty()
                        if (ext !in supported && mime.isNotEmpty() && !mime.startsWith("video/") &&
                            !mime.contains("matroska") && mime != "application/octet-stream"
                        ) continue
                        val file = VideoStudioIntake.stage(activity.cacheDir, displayName) {
                            activity.contentResolver.openInputStream(uri)
                        }
                        staged = file
                        val retriever = MediaMetadataRetriever()
                        try {
                            retriever.setDataSource(file.absolutePath)
                            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                                ?.toLongOrNull()?.takeIf { it > 0 } ?: error("Unreadable video duration")
                            var width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                                ?.toIntOrNull()?.takeIf { it > 0 } ?: error("Unreadable video width")
                            var height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                                ?.toIntOrNull()?.takeIf { it > 0 } ?: error("Unreadable video height")
                            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                                ?.toIntOrNull() ?: 0
                            if (rotation == 90 || rotation == 270) {
                                val tmp = width
                                width = height
                                height = tmp
                            }
                            val (tw, th) = VideoThumbnailPolicy.fitWithin(width, height)
                            thumbnail = runCatching {
                                retriever.getScaledFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, tw, th)
                            }.getOrNull()
                            if (thumbnail == null && width.toLong() * height <= 2_100_000L) {
                                thumbnail = runCatching {
                                    retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                                }.getOrNull()
                            }
                            val sourceAudio = VideoAudioExtractor.probeAudio(file)
                            cc.ensureActive()
                            val initial = VideoEditState().apply {
                                reset(duration)
                                originalWidth = width
                                originalHeight = height
                                sourceHasAudio = sourceAudio.hasAudio
                            }
                            newItems.add(
                                StudioVideoItem(
                                    uri,
                                    file,
                                    displayName,
                                    file.length(),
                                    duration,
                                    width,
                                    height,
                                    thumbnail,
                                    initial,
                                    hasAudio = sourceAudio.hasAudio,
                                ),
                            )
                            staged = null
                            thumbnail = null
                        } finally {
                            retriever.release()
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        Log.w(TAG, "Video import failed", failure)
                    } finally {
                        thumbnail?.recycle()
                        staged?.delete()
                    }
                }
                withContext(Dispatchers.Main) {
                    if (released || currentToken != loadToken.get() || activity.isFinishing || activity.isDestroyed) {
                        return@withContext
                    }
                    uiState = uiState.copy(isLoading = false, loadingStatus = "", isBuffering = false)
                    if (newItems.isEmpty()) {
                        if (!isAppend && selectedMediaList.isEmpty()) {
                            showVfConfirmDialog(
                                activity = activity,
                                title = activity.getString(R.string.vf_video_read_failed),
                                message = activity.getString(R.string.vf_video_read_failed_message),
                                confirmLabel = activity.getString(android.R.string.ok),
                                cancelLabel = "Close",
                                onConfirm = {},
                            )
                        }
                        return@withContext
                    }

                    val previousSize = selectedMediaList.size
                    selectedMediaList.addAll(newItems)
                    ownedVideoFiles.addAll(newItems.map { it.file })
                    adopted = true

                    if (!isAppend || previousSize == 0) {
                        selectMediaIndexInternal(0, false)
                    } else {
                        selectMediaIndex(previousSize)
                    }
                }
            } finally {
                if (!adopted) newItems.forEach { it.thumbnailBitmap?.recycle(); it.file.delete() }
            }
        }
    }

    fun selectMediaIndex(index: Int) = selectMediaIndexInternal(index, true)

    private fun selectMediaIndexInternal(index: Int, persistDraft: Boolean) {
        if (released || index !in selectedMediaList.indices) return
        activeGeneration++
        audioImportJob?.cancel()
        audioImportJob = null
        isAudioMixImporting = false
        audioMixImportError = null
        reframeJob?.cancel()
        reframeJob = null
        piiScanJob?.cancel()
        piiScanJob = null
        compressionJob?.cancel()
        videoSessionRegistry.cancel(compressionJob)
        compressionJob = null
        stabilizationJob?.cancel()
        videoSessionRegistry.cancel(stabilizationJob)
        stabilizationJob = null
        videoRedactionJob?.cancel()
        videoSessionRegistry.cancel(videoRedactionJob)
        videoRedactionJob = null
        batchActionJob?.cancel()
        batchActionJob = null
        lastResultDir?.deleteRecursively()
        lastResultDir = null
        lastExtractedAudioDir?.deleteRecursively()
        lastExtractedAudioDir = null
        lastResultFiles = emptyList()
        lastResultZipFile = null
        lastResultFile = null
        actualStatsCache = null

        VideoStudioIntake.persistDraft(currentItem?.editState, editState, persistDraft)

        currentMediaIndex = index
        val item = selectedMediaList[index]

        editState.copyFrom(item.editState)
        if (editState.durationMs == 0L && item.durationMs > 0L) {
            editState.reset(item.durationMs)
            editState.originalWidth = item.width
            editState.originalHeight = item.height
            item.editState.copyFrom(editState)
        }

        val baseName = item.displayName.substringBeforeLast('.')
        val ext = if (outputConfig.outputMode == VideoOutputMode.GIF) "gif" else outputConfig.format.lowercase(Locale.US)
        thumbnailBitmapState = item.thumbnailBitmap
        beforeStatsCache = "${formatBytes(item.originalBytes)} • ${formatDuration(item.durationMs)} • ${item.width}×${item.height}"

        uiState = uiState.copy(
            positionMs = 0L,
            totalDurationMs = item.durationMs,
            outputFilename = "compressed_${baseName}.$ext",
            showThumbnailOverlay = item.thumbnailBitmap != null,
            isBuffering = true,
            isProcessing = false,
            processingStatus = "",
            hasResult = false,
            actualStatsText = null,
        )

        playerController.onPreparedListener = { _, _, _ ->
            uiState = uiState.copy(isBuffering = false, showThumbnailOverlay = false)
        }
        playerController.onErrorListener = { what, extra ->
            uiState = uiState.copy(isBuffering = false)
            Log.w(TAG, "MediaPlayer error: what=$what extra=$extra")
            android.widget.Toast.makeText(activity, "Playback error ($what/$extra)", android.widget.Toast.LENGTH_SHORT).show()
        }
        playerController.setDataSource(Uri.fromFile(item.file))
        playerController.setSpeed(editState.speed)
        playerController.setMute(editState.audioMode == AudioMode.MUTE)
        playerController.setTrimBounds(editState.trimStartMs, editState.trimEndMs)

        applyAspectRatioPreview()
        applyColorProfile(editState.colorProfile)
        refreshStats()
        syncUiState()
    }

    internal fun retireUnreferencedAudioFiles(extraKeepPaths: Set<String> = emptySet()) {
        val referencedPaths = buildSet {
            addAll(extraKeepPaths)
            editState.addedAudioTracks.forEach { add(it.stagedFilePath) }
            selectedMediaList.forEach { item ->
                item.editState.addedAudioTracks.forEach { add(it.stagedFilePath) }
            }
        }
        val videoPaths = selectedMediaList.mapTo(mutableSetOf()) { it.file.absolutePath }
        val toRetire = ownedVideoFiles.filter { file ->
            file.absolutePath !in videoPaths && file.absolutePath !in referencedPaths
        }
        toRetire.forEach { file ->
            ownedVideoFiles.remove(file)
            videoFileLeases.retire(file)
        }
    }

    fun handleAudioTracksAdded(uris: List<Uri>) {
        if (uris.isEmpty() || released) return
        val generation = activeGeneration
        isAudioMixImporting = true
        audioMixImportError = null
        audioImportJob?.cancel()
        audioImportJob = scope.launch(Dispatchers.IO) {
            val imported = mutableListOf<AudioOverlayTrack>()
            val rejected = mutableListOf<String>()
            var adopted = false
            try {
                for (uri in uris) {
                    kotlin.coroutines.coroutineContext.ensureActive()
                    if (released || generation != activeGeneration) break
                    var staged: File? = null
                    try {
                        val displayName = getDisplayName(uri)
                        val file = VideoStudioIntake.stage(activity.cacheDir, displayName) {
                            activity.contentResolver.openInputStream(uri)
                        }
                        staged = file
                        val info = VideoAudioExtractor.probeAudio(file)
                        if (!info.hasAudio || info.durationMs < VideoAudioMixPlanner.MIN_CLIP_DURATION_MS) {
                            rejected.add(displayName)
                            file.delete()
                            staged = null
                            continue
                        }
                        val track = AudioOverlayTrack(
                            id = java.util.UUID.randomUUID().toString(),
                            uriString = uri.toString(),
                            stagedFilePath = file.absolutePath,
                            displayName = displayName,
                            durationMs = info.durationMs,
                            startOnVideoMs = 0L,
                            clipStartMs = 0L,
                            clipEndMs = info.durationMs,
                            volume = 1.0f,
                            muted = false,
                        )
                        imported.add(track)
                        staged = null
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (e: Exception) {
                        Log.w(TAG, "Audio track import failed", e)
                        rejected.add(getDisplayName(uri))
                    } finally {
                        staged?.delete()
                    }
                }
                withContext(Dispatchers.Main) {
                    if (released || generation != activeGeneration || activity.isFinishing || activity.isDestroyed) {
                        return@withContext
                    }
                    isAudioMixImporting = false
                    if (imported.isNotEmpty()) {
                        imported.forEach { ownedVideoFiles.add(File(it.stagedFilePath)) }
                        adopted = true
                        val listener = audioMixDraftImportListener
                        if (listener != null) {
                            listener(imported)
                        } else {
                            val room = (VideoAudioMixPlanner.MAX_ADDED_AUDIO_TRACKS - editState.addedAudioTracks.size)
                                .coerceAtLeast(0)
                            val accepted = imported.take(room)
                            val dropped = imported.drop(room)
                            editState.addedAudioTracks = editState.addedAudioTracks + accepted
                            dropped.forEach { file ->
                                val f = File(file.stagedFilePath)
                                ownedVideoFiles.remove(f)
                                videoFileLeases.retire(f)
                            }
                            refreshStats()
                        }
                    }
                    if (rejected.isNotEmpty()) {
                        val msg = "Skipped ${rejected.size} unreadable/unsupported audio file(s): ${rejected.take(2).joinToString()}"
                        audioMixImportError = msg
                        android.widget.Toast.makeText(activity, msg, android.widget.Toast.LENGTH_LONG).show()
                    }
                }
            } finally {
                if (!adopted) {
                    imported.forEach { File(it.stagedFilePath).delete() }
                }
            }
        }
    }

    fun removeCurrentItem() {
        if (selectedMediaList.isEmpty()) return
        val item = selectedMediaList.removeAt(currentMediaIndex)
        thumbnailBitmapState = null
        if (selectedMediaList.isEmpty()) {
            clear()
        } else {
            currentMediaIndex = currentMediaIndex.coerceAtMost(selectedMediaList.lastIndex)
            selectMediaIndexInternal(currentMediaIndex, false)
            retireUnreferencedAudioFiles()
        }
        item.thumbnailBitmap?.recycle()
    }

    internal fun computePreviewAspectRatio(): Float {
        val rawW = (editState.originalWidth.takeIf { it > 0 } ?: currentItem?.width ?: 16).toFloat()
        val rawH = (editState.originalHeight.takeIf { it > 0 } ?: currentItem?.height ?: 9).toFloat()
        val isQuarterTurn = editState.rotationAngle == 90 || editState.rotationAngle == 270
        val effW = if (isQuarterTurn) rawH else rawW
        val effH = if (isQuarterTurn) rawW else rawH
        val crop = editState.customCropSpec?.takeUnless { it.isIdentity() }
        if (crop != null) {
            return ((effW * crop.widthFraction) / (effH * crop.heightFraction).coerceAtLeast(1f)).coerceIn(0.35f, 3.0f)
        }
        val ratioSpec = AspectSpec.fromString(editState.aspect)
        if (ratioSpec is AspectSpec.Ratio) return ratioSpec.aspect.coerceIn(0.35f, 3.0f)
        return (effW / effH.coerceAtLeast(1f)).coerceIn(0.35f, 3.0f)
    }

    internal fun applyAspectRatioPreview() {
        val activeCrop = editState.customCropSpec?.takeUnless { it.isIdentity() }
        val cropFactor = if (activeCrop == null && editState.aspect == "Custom Crop") {
            (1.0f - (editState.customCropPercent / 100f).coerceIn(0f, 0.75f)).coerceIn(0.25f, 1.0f)
        } else 1.0f
        uiState = uiState.copy(
            previewAspectRatio = computePreviewAspectRatio(),
            previewRotationDeg = editState.rotationAngle.toFloat(),
            previewFlipH = editState.flipH,
            previewFlipV = editState.flipV,
            previewCropFactor = cropFactor,
            previewCropSpec = activeCrop,
        )
    }

    internal fun toggleMute() {
        val newMuted = !playerController.isMuted
        playerController.setMute(newMuted)
        editState.audioMode = if (newMuted) AudioMode.MUTE else AudioMode.KEEP
        refreshStats()
        syncUiState()
        android.widget.Toast.makeText(
            activity,
            if (newMuted) "Player muted" else "Player unmuted",
            android.widget.Toast.LENGTH_SHORT,
        ).show()
    }

    internal fun setEncodingControlsLockedForWhatsapp(locked: Boolean) {
        if (locked) {
            outputConfig.format = "MP4"
            outputConfig.codec = "H.264"
            editState.scalePreset = "Original (No scaling)"
        }
    }

    internal fun updateUiForOutputMode() {
        if (outputConfig.outputMode == VideoOutputMode.GIF) {
            editState.audioMode = AudioMode.MUTE
        }
    }

    internal fun updateOutputFilenameExtension() {
        val currentName = uiState.outputFilename.trim()
        if (currentName.isNotEmpty()) {
            val base = currentName.substringBeforeLast('.')
            val ext = if (outputConfig.outputMode == VideoOutputMode.GIF) "gif" else outputConfig.format.lowercase(Locale.US)
            uiState = uiState.copy(outputFilename = "$base.$ext")
        }
    }

    internal fun syncUiState() {
        val item = currentItem
        val hasMedia = selectedMediaList.isNotEmpty() && item != null
        val isBusy = compressionJob?.isActive == true
        val hasResult = lastResultFile != null && lastResultFile?.exists() == true
        val isWhatsapp = outputConfig.targetPreset == "WhatsApp Status"
        val isGif = outputConfig.outputMode == VideoOutputMode.GIF
        val summaryItems = if (hasMedia) buildVideoEditSummaryItems(editState, outputConfig, ::formatDuration) else emptyList()
        val hasEdits = hasMedia && (editState.hasEdits() || isGif || isWhatsapp)

        val reframeActive = editState.aspect.startsWith("Smart Auto-Reframe")
        val reframeLabel = if (reframeActive) "${editState.aspect} • Edit" else "Smart AI Auto-Reframe"
        val stabilizeActive = editState.isStabilized
        val stabilizeLabel = if (stabilizeActive) "EIS: ${editState.eisConfig.shortSummary()}" else "Stabilize Footage"
        val piiActive = !editState.piiRedactionFilter.isNullOrBlank() || editState.isPiiBaked
        val piiLabel = when {
            editState.isPiiBaked -> "PII Masks Applied • Rescan"
            !editState.piiRedactionFilter.isNullOrBlank() -> "PII Masks • Edit / Clear"
            else -> "Auto-Redact PII (AI)"
        }

        val executeLabel = when {
            !hasMedia -> "Select video"
            isBusy -> "Cancel"
            hasResult -> "Compress again"
            else -> "Compress"
        }

        uiState = uiState.copy(
            hasMedia = hasMedia,
            isProcessing = isBusy || reframeJob?.isActive == true,
            hasResult = hasResult,
            totalCount = selectedMediaList.size,
            currentIndex = currentMediaIndex,
            thumbnails = selectedMediaList.mapIndexed { idx, entry ->
                StudioVideoThumbUi(idx, entry.displayName, entry.thumbnailBitmap)
            },
            currentFileName = item?.displayName.orEmpty(),
            currentFileDetails = if (item != null) {
                "${formatBytes(item.originalBytes)} • ${formatDuration(item.durationMs)} • ${item.width}×${item.height}"
            } else "",
            beforeStatsText = beforeStatsCache,
            afterStatsText = afterStatsCache,
            actualStatsText = actualStatsCache,
            destinationName = safManager.videoDestinationName,
            totalDurationMs = item?.durationMs ?: 0L,
            trimStartMs = editState.trimStartMs,
            trimEndMs = if (editState.trimEndMs > 0L) editState.trimEndMs else (item?.durationMs ?: 0L),
            trimDurationLabel = "Trimmed: ${formatDuration(editState.trimmedDurationMs.takeIf { it > 0L } ?: (item?.durationMs ?: 0L))}",
            speedBadgeText = "${editState.speed}×",
            isMuted = playerController.isMuted || editState.audioMode == AudioMode.MUTE,
            previewAspectRatio = computePreviewAspectRatio(),
            previewRotationDeg = editState.rotationAngle.toFloat(),
            previewFlipH = editState.flipH,
            previewFlipV = editState.flipV,
            previewCropFactor = if (editState.customCropSpec == null && editState.aspect == "Custom Crop") {
                (1.0f - (editState.customCropPercent / 100f).coerceIn(0f, 0.75f)).coerceIn(0.25f, 1.0f)
            } else 1.0f,
            previewCropSpec = editState.customCropSpec?.takeUnless { it.isIdentity() },
            colorProfile = activeColorPreviewOverride ?: editState.colorProfile,
            format = outputConfig.format,
            isGifMode = isGif,
            targetPreset = outputConfig.targetPreset,
            customTargetMbText = customTargetMbText,
            whatsappResolution = outputConfig.whatsappStatusResolution,
            isWhatsappLocked = isWhatsapp,
            codec = outputConfig.codec,
            crf = outputConfig.crf,
            compressionPreset = outputConfig.compressionPreset,
            pixelFormat = outputConfig.pixelFormat,
            scalePreset = editState.scalePreset,
            audioMode = editState.audioMode,
            sourceHasAudio = editState.sourceHasAudio,
            addedAudioTrackCount = editState.addedAudioTracks.size,
            reframeButtonLabel = reframeLabel,
            reframeActive = reframeActive,
            stabilizeButtonLabel = stabilizeLabel,
            stabilizeActive = stabilizeActive,
            piiButtonLabel = piiLabel,
            piiActive = piiActive,
            editSummaryItems = summaryItems,
            hasEdits = hasEdits,
            executeLabel = executeLabel,
        )
    }

    fun refreshStats() = refreshStatsInternal()
    fun updateEditSummary() = syncUiState()
    fun resetEdits() = resetEditsInternal()
    fun applySmartAutoReframe(originView: View? = null) = applySmartAutoReframeInternal(originView)
    fun toggleStabilization(originView: View? = null) = toggleStabilizationInternal(originView)
    fun runVideoPiiRedaction() = runVideoPiiRedactionInternal()

    internal fun updateReframeButtonState() = syncUiState()
    internal fun updateStabilizeButtonState() = syncUiState()
    internal fun updatePiiButtonState() = syncUiState()

    fun execute() {
        handleExecute()
    }

    fun release() {
        released = true
        activeGeneration++
        loadToken.incrementAndGet()
        loadJob?.cancel()
        audioImportJob?.cancel()
        audioImportJob = null
        audioMixDraftImportListener = null
        reframeJob?.cancel()
        reframeJob = null
        stabilizationJob?.cancel()
        stabilizationJob = null
        videoRedactionJob?.cancel()
        videoRedactionJob = null
        piiScanJob?.cancel()
        piiScanJob = null
        compressionJob?.cancel()
        compressionJob = null
        videoSessionRegistry.cancelAll()
        val engine = synchronized(piiLock) { piiEngine.also { piiEngine = null } }
        if (engine != null) CoroutineScope(Dispatchers.IO).launch { runCatching { engine.close() } }
        playerController.clearMedia()
        thumbnailBitmapState = null
        selectedMediaList.forEach { it.thumbnailBitmap?.recycle() }
        selectedMediaList.clear()
        ownedVideoFiles.forEach(videoFileLeases::retire)
        ownedVideoFiles.clear()
        lastExtractedAudioDir?.deleteRecursively()
        lastExtractedAudioDir = null
    }

    override fun hasPickedMedia(): Boolean = selectedMediaList.isNotEmpty()
    override fun hasUnsavedWork(): Boolean = selectedMediaList.isNotEmpty() || lastResultFile != null
    override val isProcessing: Boolean
        get() = compressionJob?.isActive == true || stabilizationJob?.isActive == true ||
            videoRedactionJob?.isActive == true
    override val supportsBackgroundExecution: Boolean
        get() = true

    override fun discardAndReleaseAllResources() {
        clear()
        VideoStudioForegroundService.stop(activity)
    }

    override fun moveToBackground() {
        if (isProcessing) {
            VideoStudioForegroundService.start(activity, "Video Studio compression in background")
        }
    }

    fun cancelProcessing() {
        activeGeneration++
        VideoStudioForegroundService.stop(activity)
        compressionJob?.cancel()
        videoSessionRegistry.cancel(compressionJob)
        compressionJob = null
        uiState = uiState.copy(isProcessing = false, processingStatus = "")
        syncUiState()
    }

    fun clear() {
        activeGeneration++
        loadToken.incrementAndGet()
        loadJob?.cancel()
        loadJob = null
        audioImportJob?.cancel()
        audioImportJob = null
        audioMixDraftImportListener = null
        audioMixImportError = null
        isAudioMixImporting = false
        reframeJob?.cancel()
        reframeJob = null
        piiScanJob?.cancel()
        piiScanJob = null
        cancelProcessing()
        stabilizationJob?.cancel()
        videoSessionRegistry.cancel(stabilizationJob)
        stabilizationJob = null
        videoRedactionJob?.cancel()
        videoSessionRegistry.cancel(videoRedactionJob)
        videoRedactionJob = null
        videoSessionRegistry.cancelAll()
        thumbnailBitmapState = null
        selectedMediaList.forEach { it.thumbnailBitmap?.recycle() }
        selectedMediaList.clear()
        currentMediaIndex = 0
        batchActionJob?.cancel()
        batchActionJob = null
        lastResultDir?.deleteRecursively()
        lastResultDir = null
        lastExtractedAudioDir?.deleteRecursively()
        lastExtractedAudioDir = null
        lastResultFiles = emptyList()
        lastResultZipFile = null
        lastResultFile = null
        actualStatsCache = null
        activeColorPreviewOverride = null
        beforeStatsCache = "No video selected"
        afterStatsCache = "Select a video to calculate"

        playerController.clearMedia()
        ownedVideoFiles.forEach(videoFileLeases::retire)
        ownedVideoFiles.clear()

        editState.reset()
        uiState = uiState.copy(
            isBuffering = false,
            isPlaying = false,
            showThumbnailOverlay = false,
            positionMs = 0L,
            outputFilename = "",
            processingStatus = "",
        )
        syncUiState()
    }

    internal fun getDisplayName(uri: Uri): String {
        return try {
            activity.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (cursor.moveToFirst() && nameIndex != -1) cursor.getString(nameIndex) else "video.mp4"
            } ?: "video.mp4"
        } catch (_: Exception) {
            "video.mp4"
        }
    }

    internal fun formatBytes(bytes: Long): String {
        if (bytes <= 0) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB")
        var size = bytes.toDouble()
        var unitIndex = 0
        while (size >= 1024.0 && unitIndex < units.size - 1) {
            size /= 1024.0
            unitIndex++
        }
        return String.format(Locale.US, "%.1f %s", size, units[unitIndex])
    }

    internal fun formatDuration(millis: Long): String {
        val totalSec = millis / 1000
        val min = totalSec / 60
        val sec = totalSec % 60
        val msTenth = (millis % 1000) / 100
        return String.format(Locale.US, "%02d:%02d.%d", min, sec, msTenth)
    }

    fun syncFloatingDockState() = syncUiState()
}
