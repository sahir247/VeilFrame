package com.veilframe.app.media

import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import androidx.activity.ComponentDialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.graphics.drawable.toDrawable
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.exoplayer.ExoPlayer
import com.veilframe.app.ui.compose.theme.VeilFrameExpressiveTheme
import com.veilframe.app.ui.compose.theme.attachVeilFrameDialogOwners
import com.veilframe.app.ui.compose.videostudio.VideoAspectDialogContent
import com.veilframe.app.ui.compose.videostudio.VideoAudioMixDialogContent
import com.veilframe.app.ui.compose.videostudio.VideoColorDialogContent
import com.veilframe.app.ui.compose.videostudio.VideoExtractAudioDialogContent
import com.veilframe.app.ui.compose.videostudio.VideoScaleDialogContent
import com.veilframe.app.ui.compose.videostudio.VideoSpeedDialogContent
import com.veilframe.app.ui.compose.videostudio.VideoTrimDialogContent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.math.abs

private fun VideoStudioController.createVideoDialog(
    content: @Composable (ComponentDialog) -> Unit,
): ComponentDialog {
    playerController.pause()
    val dlg = ComponentDialog(activity).apply { requestWindowFeature(Window.FEATURE_NO_TITLE) }
    val view = ComposeView(activity).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        setContent {
            VeilFrameExpressiveTheme(context = activity) {
                content(dlg)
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
    return dlg
}

internal fun VideoStudioController.showTrimDialog(@Suppress("UNUSED_PARAMETER") originView: View? = null) {
    val trimPlayer = ExoPlayer.Builder(activity).build()
    if (!playerController.beginToolPreview(trimPlayer)) {
        trimPlayer.release()
        return
    }
    try {
        val f = originalFile
        if (f != null && f.exists()) {
            trimPlayer.setMediaItem(MediaItem.fromUri(Uri.fromFile(f)))
            trimPlayer.prepare()
        }
        val totalDur = editState.durationMs.takeIf { it > 0L } ?: currentItem?.durationMs ?: 0L
        val initStart = editState.trimStartMs.coerceIn(0L, totalDur)
        val initEnd = editState.trimEndMs.takeIf { it > initStart } ?: totalDur

        val dlg = createVideoDialog { d ->
            VideoTrimDialogContent(
                player = trimPlayer,
                durationMs = totalDur,
                initialStartMs = initStart,
                initialEndMs = initEnd,
                middleDurationSec = null,
                formatDuration = ::formatDuration,
                onApply = { sMs, eMs ->
                    editState.trimStartMs = sMs
                    editState.trimEndMs = eMs
                    playerController.setTrimBounds(sMs, eMs)
                    playerController.seekTo(sMs)
                    refreshStats()
                    d.dismiss()
                },
                onReset = {
                    editState.trimStartMs = 0L
                    editState.trimEndMs = totalDur
                    playerController.setTrimBounds(0L, totalDur)
                    playerController.seekTo(0L)
                    refreshStats()
                },
                onClose = { d.dismiss() },
            )
        }
        dlg.setOnDismissListener { playerController.endToolPreview(trimPlayer) }
        dlg.show()
    } catch (failure: Throwable) {
        playerController.endToolPreview(trimPlayer)
        throw failure
    }
}

internal fun VideoStudioController.showScaleDialog(@Suppress("UNUSED_PARAMETER") originView: View? = null) {
    createVideoDialog { d ->
        VideoScaleDialogContent(
            initialScale = editState.scalePreset,
            onApply = { scale ->
                editState.scalePreset = scale
                refreshStats()
                d.dismiss()
            },
            onClose = { d.dismiss() },
        )
    }.show()
}

internal fun VideoStudioController.applyColorProfile(profileId: String) {
    activeColorPreviewOverride = profileId
    uiState = uiState.copy(colorProfile = profileId)
}

internal fun VideoStudioController.showColorDialog(@Suppress("UNUSED_PARAMETER") originView: View? = null) {
    val thumb = currentItem?.thumbnailBitmap
    val dlg = createVideoDialog { d ->
        VideoColorDialogContent(
            thumbnailBitmap = thumb,
            initialProfile = editState.colorProfile,
            onPreviewProfile = { previewId -> applyColorProfile(previewId) },
            onApply = { profileId ->
                editState.colorProfile = profileId
                activeColorPreviewOverride = null
                refreshStats()
                d.dismiss()
            },
            onClose = {
                activeColorPreviewOverride = null
                uiState = uiState.copy(colorProfile = editState.colorProfile)
                d.dismiss()
            },
        )
    }
    dlg.setOnCancelListener {
        activeColorPreviewOverride = null
        uiState = uiState.copy(colorProfile = editState.colorProfile)
    }
    dlg.show()
}

internal fun VideoStudioController.showSpeedDialog(@Suppress("UNUSED_PARAMETER") originView: View? = null) {
    createVideoDialog { d ->
        VideoSpeedDialogContent(
            initialSpeed = editState.speed,
            onApply = { speed ->
                editState.speed = speed
                playerController.setSpeed(speed)
                refreshStats()
                d.dismiss()
            },
            onClose = { d.dismiss() },
        )
    }.show()
}

internal fun VideoStudioController.showAspectDialog(originView: View? = null) {
    val srcFile = originalFile
    val fallbackThumb = currentItem?.thumbnailBitmap
    val playheadMs = uiState.positionMs.coerceAtLeast(0L)
    val srcW = editState.originalWidth.takeIf { it > 0 } ?: currentItem?.width ?: 1920
    val srcH = editState.originalHeight.takeIf { it > 0 } ?: currentItem?.height ?: 1080
    var ownedFrame: Bitmap? = null

    val dlg = createVideoDialog { d ->
        var previewBmp by remember { mutableStateOf<Bitmap?>(fallbackThumb) }
        LaunchedEffect(srcFile, playheadMs) {
            if (srcFile != null && srcFile.exists()) {
                val extracted = withContext(Dispatchers.IO) {
                    runCatching {
                        MediaMetadataRetriever().use { retriever ->
                            retriever.setDataSource(srcFile.absolutePath)
                            retriever.getFrameAtTime(playheadMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        }
                    }.getOrNull()
                }
                if (extracted != null) {
                    ownedFrame = extracted
                    previewBmp = extracted
                }
            }
        }
        VideoAspectDialogContent(
            previewBitmap = previewBmp,
            srcWidth = srcW,
            srcHeight = srcH,
            initialAspect = editState.aspect,
            initialCropSpec = editState.customCropSpec,
            initialCustomCropPercent = editState.customCropPercent,
            initialRotation = editState.rotationAngle,
            initialFlipH = editState.flipH,
            initialFlipV = editState.flipV,
            onApply = { aspect, cropSpec, rotation, flipH, flipV ->
                if (aspect.startsWith("Smart Auto-Reframe")) {
                    editState.customCropPercent = 0
                    editState.customCropSpec = null
                    editState.rotationAngle = rotation
                    editState.flipH = flipH
                    editState.flipV = flipV
                    d.dismiss()
                    applySmartAutoReframe(originView)
                } else {
                    editState.aspect = aspect
                    editState.customCropPercent = 0
                    editState.customCropSpec = cropSpec?.takeUnless { it.isIdentity() }
                    editState.rotationAngle = rotation
                    editState.flipH = flipH
                    editState.flipV = flipV
                    editState.dynamicCropFilter = null
                    applyAspectRatioPreview()
                    refreshStats()
                    d.dismiss()
                }
            },
            onClose = { d.dismiss() },
        )
    }
    dlg.setOnDismissListener {
        val frame = ownedFrame
        ownedFrame = null
        if (frame != null && frame !== fallbackThumb && !frame.isRecycled) {
            frame.recycle()
        }
    }
    dlg.show()
}

internal fun VideoStudioController.showAudioDialog(@Suppress("UNUSED_PARAMETER") originView: View? = null) {
    val srcFile = originalFile ?: return
    val mixVideoPlayer = ExoPlayer.Builder(activity).build()
    if (!playerController.beginToolPreview(mixVideoPlayer)) {
        mixVideoPlayer.release()
        return
    }
    val trackPlayers = linkedMapOf<String, ExoPlayer>()
    fun releaseTrackPlayers() {
        trackPlayers.values.forEach { p -> runCatching { p.stop(); p.release() } }
        trackPlayers.clear()
    }
    try {
        if (srcFile.exists()) {
            mixVideoPlayer.setMediaItem(MediaItem.fromUri(Uri.fromFile(srcFile)))
            mixVideoPlayer.prepare()
            val speed = editState.speed.takeIf { it.isFinite() && it > 0.05f } ?: 1.0f
            mixVideoPlayer.playbackParameters = PlaybackParameters(speed)
            mixVideoPlayer.seekTo(editState.trimStartMs.coerceAtLeast(0L))
        }
        val totalDur = editState.durationMs.takeIf { it > 0L } ?: currentItem?.durationMs ?: 0L
        val trimStart = editState.trimStartMs.coerceIn(0L, totalDur)
        val trimEnd = editState.trimEndMs.takeIf { it > trimStart } ?: totalDur
        val videoTimelineMs = (trimEnd - trimStart).coerceAtLeast(1000L)
        val isTrimmed = trimStart > 0L || (totalDur > 0L && trimEnd < totalDur)
        audioMixImportError = null
        val appliedRef = BooleanArray(1)

        val dlg = createVideoDialog { d ->
            VideoAudioMixDialogContent(
                videoPlayer = mixVideoPlayer,
                videoTimelineMs = videoTimelineMs,
                trimStartMs = trimStart,
                isTrimmed = isTrimmed,
                videoSpeed = editState.speed,
                sourceHasAudio = editState.sourceHasAudio,
                initialMode = editState.audioMode,
                initialChannels = editState.audioChannels,
                initialVolume = editState.audioVolume,
                initialAddedTracks = editState.addedAudioTracks,
                isImportingAudio = isAudioMixImporting,
                importError = audioMixImportError,
                formatDuration = ::formatDuration,
                onRegisterImportListener = { listener -> audioMixDraftImportListener = listener },
                onAddAudioClicked = { onPickAudioTracksRequest() },
                onSyncPreview = { playheadMs, isPlaying, origMuted, origVol, tracks ->
                    mixVideoPlayer.volume = if (origMuted) 0f else origVol.coerceIn(0f, 1f)
                    val activeIds = tracks.mapTo(mutableSetOf()) { it.id }
                    val staleIds = trackPlayers.keys.filter { it !in activeIds }
                    staleIds.forEach { id ->
                        trackPlayers.remove(id)?.let { p -> runCatching { p.stop(); p.release() } }
                    }
                    tracks.forEach { track ->
                        val f = File(track.stagedFilePath)
                        if (!f.isFile) return@forEach
                        val tp = trackPlayers.getOrPut(track.id) {
                            ExoPlayer.Builder(activity).build().apply {
                                setMediaItem(MediaItem.fromUri(Uri.fromFile(f)))
                                prepare()
                            }
                        }
                        val inWindow = !track.muted &&
                            playheadMs >= track.startOnVideoMs &&
                            playheadMs < track.endOnVideoMs
                        tp.volume = if (inWindow) track.volume.coerceIn(0f, 1f) else 0f
                        if (isPlaying && inWindow) {
                            val targetPos = track.clipStartMs + (playheadMs - track.startOnVideoMs)
                            if (abs(tp.currentPosition - targetPos) > 250L) {
                                tp.seekTo(targetPos.coerceIn(0L, track.durationMs))
                            }
                            if (!tp.playWhenReady) tp.play()
                        } else {
                            if (tp.playWhenReady) tp.pause()
                        }
                    }
                },
                onApply = { mode, channels, volume, tracks ->
                    appliedRef[0] = true
                    editState.audioMode = mode
                    editState.audioChannels = channels
                    editState.audioVolume = volume
                    editState.addedAudioTracks = tracks.map { it.copy() }
                    playerController.setMute(mode == AudioMode.MUTE)
                    retireUnreferencedAudioFiles()
                    refreshStats()
                    d.dismiss()
                },
                onCancelWithNewTracks = { unappliedPaths ->
                    if (unappliedPaths.isNotEmpty()) {
                        val keepSet = editState.addedAudioTracks.mapTo(mutableSetOf()) { it.stagedFilePath }
                        unappliedPaths.forEach { path ->
                            if (path !in keepSet) {
                                val f = File(path)
                                ownedVideoFiles.remove(f)
                                videoFileLeases.retire(f)
                            }
                        }
                    }
                },
                onClose = { d.dismiss() },
            )
        }
        dlg.setOnDismissListener {
            audioMixDraftImportListener = null
            // A-P1-6: Cancel in-flight audio imports on dismiss so closing the dialog never mutates editState.
            audioImportJob?.cancel()
            audioImportJob = null
            isAudioMixImporting = false
            releaseTrackPlayers()
            playerController.endToolPreview(mixVideoPlayer)
            if (!appliedRef[0]) retireUnreferencedAudioFiles()
        }
        dlg.show()
    } catch (failure: Throwable) {
        audioMixDraftImportListener = null
        releaseTrackPlayers()
        playerController.endToolPreview(mixVideoPlayer)
        throw failure
    }
}

internal fun VideoStudioController.showExtractAudioDialog(@Suppress("UNUSED_PARAMETER") originView: View? = null) {
    val srcFile = originalFile ?: return
    val item = currentItem ?: return
    val extractPlayer = ExoPlayer.Builder(activity).build()
    if (!playerController.beginToolPreview(extractPlayer)) {
        extractPlayer.release()
        return
    }
    try {
        if (srcFile.exists() && item.hasAudio) {
            extractPlayer.setMediaItem(MediaItem.fromUri(Uri.fromFile(srcFile)))
            extractPlayer.prepare()
        }
        val totalDur = editState.durationMs.takeIf { it > 0L } ?: item.durationMs
        val defaultStem = VideoStudioIntake.safeStem(item.displayName.substringBeforeLast('.'))
        val dlg = createVideoDialog { d ->
            VideoExtractAudioDialogContent(
                player = extractPlayer,
                videoDurationMs = totalDur,
                videoTrimStartMs = editState.trimStartMs,
                videoTrimEndMs = editState.trimEndMs,
                sourceHasAudio = editState.sourceHasAudio,
                defaultStem = defaultStem,
                formatDuration = ::formatDuration,
                formatBytes = ::formatBytes,
                onRunExtract = { sMs, eMs, fmt, stem ->
                    val outDir = File(activity.cacheDir, "studio_audio_extract/${UUID.randomUUID()}")
                    val prevDir = lastExtractedAudioDir
                    lastExtractedAudioDir = outDir
                    prevDir?.deleteRecursively()
                    withContext(Dispatchers.IO) {
                        VideoAudioExtractor.extract(
                            srcFile = srcFile,
                            outputDir = outDir,
                            stem = stem,
                            videoDurationMs = totalDur,
                            startMs = sMs,
                            endMs = eMs,
                            format = fmt,
                        )
                    }
                },
                onSaveExtracted = { file, _ ->
                    onExportFileRequest(file)
                },
                onShareExtracted = { file, mime ->
                    onShareFileRequest(file, mime)
                },
                onCleanupTempFile = { file ->
                    // Keep lastExtractedAudioDir alive until replaced or cleared so async export snapshot never races.
                    if (file.parentFile != lastExtractedAudioDir) {
                        file.delete()
                    }
                },
                onClose = { d.dismiss() },
            )
        }
        dlg.setOnDismissListener {
            playerController.endToolPreview(extractPlayer)
        }
        dlg.show()
    } catch (failure: Throwable) {
        playerController.endToolPreview(extractPlayer)
        throw failure
    }
}
