package com.veilframe.app.media

import android.widget.Toast
import androidx.compose.ui.platform.ViewCompositionStrategy
import com.veilframe.app.ui.compose.components.showVfConfirmDialog
import com.veilframe.app.R
import com.veilframe.app.ui.compose.theme.VeilFrameExpressiveTheme
import com.veilframe.app.ui.compose.videostudio.VideoStudioCallbacks
import com.veilframe.app.ui.compose.videostudio.VideoStudioComposeScreen
import com.veilframe.app.ui.compose.videostudio.VideoStudioTool

internal fun VideoStudioController.bindWorkspaceControls() {
    playerController.onPlaybackStateChange = { isPlaying ->
        uiState = uiState.copy(isPlaying = isPlaying)
    }
    playerController.onErrorListener = { _, _ ->
        uiState = uiState.copy(isBuffering = false)
        Toast.makeText(activity, "Playback warning: video preview format partially supported", Toast.LENGTH_SHORT).show()
    }
    playerController.onProgressUpdate = { posMs ->
        if (!isScrubbing) {
            uiState = uiState.copy(positionMs = posMs)
        }
    }

    val callbacks = VideoStudioCallbacks(
        onBack = { onNavigateHome() },
        onPickVideos = { onPickVideoRequest() },
        onAddMoreVideos = { onAddMoreVideoRequest() },
        onClearAll = { clear() },
        onRemoveCurrent = { removeCurrentItem() },
        onSelectIndex = { idx -> selectMediaIndex(idx) },
        onPickDestination = { onPickFolderRequest() },
        onTogglePlayPause = { playerController.togglePlayPause() },
        onReplay = { playerController.replay() },
        onToggleMute = { toggleMute() },
        onResetPreviewToStart = {
            playerController.pause()
            playerController.seekTo(0L)
        },
        onScrubStarted = { isScrubbing = true },
        onScrubChanged = { ms -> uiState = uiState.copy(positionMs = ms) },
        onScrubFinished = { ms ->
            isScrubbing = false
            playerController.seekTo(ms)
            uiState = uiState.copy(positionMs = ms)
        },
        onOpenTool = { tool ->
            when (tool) {
                VideoStudioTool.TRIM -> showTrimDialog()
                VideoStudioTool.SCALE -> showScaleDialog()
                VideoStudioTool.COLOR -> showColorDialog()
                VideoStudioTool.SPEED -> showSpeedDialog()
                VideoStudioTool.ASPECT -> showAspectDialog()
                VideoStudioTool.AUDIO -> showAudioDialog()
            }
        },
        onAutoReframe = { applySmartAutoReframe() },
        onStabilize = { toggleStabilization() },
        onPiiRedact = { runVideoPiiRedaction() },
        onResetEditsRequested = {
            val selected = currentItem ?: return@VideoStudioCallbacks
            if (isProcessing) return@VideoStudioCallbacks
            showVfConfirmDialog(
                activity = activity,
                title = activity.getString(R.string.confirm_reset_video_edits),
                message = "Trim, speed, aspect, stabilization, color, audio, and PII settings on this clip will be cleared.",
                confirmLabel = activity.getString(R.string.ui_reset),
                isDestructive = true,
                onConfirm = {
                    if (currentItem === selected && !isProcessing) resetEdits()
                },
            )
        },
        onSelectFormat = { fmt ->
            if (fmt.equals("GIF", ignoreCase = true)) {
                outputConfig.format = "GIF"
                outputConfig.outputMode = VideoOutputMode.GIF
                if (outputConfig.targetPreset == "WhatsApp Status") {
                    outputConfig.targetPreset = "Auto (Balanced CRF 28)"
                    outputConfig.targetMb = null
                    setEncodingControlsLockedForWhatsapp(false)
                }
            } else {
                outputConfig.outputMode = VideoOutputMode.VIDEO
                outputConfig.format = fmt
            }
            updateUiForOutputMode()
            updateOutputFilenameExtension()
            refreshStats()
        },
        onSelectTargetPreset = { preset ->
            when (preset) {
                "WhatsApp Status" -> {
                    outputConfig.targetPreset = preset
                    outputConfig.targetMb = 16f
                    outputConfig.outputMode = VideoOutputMode.VIDEO
                    outputConfig.format = "MP4"
                    outputConfig.codec = "H.264"
                    editState.scalePreset = "Original (No scaling)"
                    setEncodingControlsLockedForWhatsapp(true)
                }
                "Instagram Story" -> applySocialPreset(preset, 50f, 20)
                "TikTok (72 MB)" -> applySocialPreset(preset, 72f, 21)
                "YouTube Shorts" -> applySocialPreset(preset, 100f, 18)
                "Twitter / X" -> applySocialPreset(preset, 120f, 21)
                "Telegram HD" -> applySocialPreset(preset, 200f, 22)
                "Discord (25 MB)" -> applySimpleBudgetPreset(preset, 25f)
                "Discord Nitro (50 MB)" -> applySimpleBudgetPreset(preset, 50f)
                "Email Attachment (8 MB)" -> applySimpleBudgetPreset(preset, 8f)
                "Web Stream (10 MB)" -> applySimpleBudgetPreset(preset, 10f)
                "Custom" -> {
                    outputConfig.targetPreset = "Custom"
                    outputConfig.targetMb = customTargetMbText.toFloatOrNull()
                    setEncodingControlsLockedForWhatsapp(false)
                }
                else -> {
                    outputConfig.targetPreset = "Auto (Balanced CRF 28)"
                    outputConfig.targetMb = null
                    setEncodingControlsLockedForWhatsapp(false)
                }
            }
            updateUiForOutputMode()
            updateOutputFilenameExtension()
            refreshStats()
        },
        onSelectWhatsappResolution = { res ->
            outputConfig.whatsappStatusResolution = res
            refreshStats()
        },
        onSelectWhatsappStrictPassthrough = { enabled ->
            outputConfig.whatsappStrictPassthrough = enabled
            refreshStats()
        },
        onCustomTargetMbChange = { raw ->
            customTargetMbText = raw
            outputConfig.targetMb = raw.toFloatOrNull()
            refreshStats()
        },
        onSelectCodec = { codec ->
            outputConfig.codec = codec
            refreshStats()
        },
        onCrfChange = { crf ->
            outputConfig.crf = crf.coerceIn(14, 40)
            refreshStats()
        },
        onSelectSpeedPreset = { preset ->
            outputConfig.compressionPreset = preset
            refreshStats()
        },
        onSelectPixelFormat = { fmt ->
            outputConfig.pixelFormat = fmt
            syncUiState()
        },
        onSelectResolution = { scale ->
            editState.scalePreset = scale
            refreshStats()
        },
        onSelectAudioQuick = { mute ->
            editState.audioMode = if (mute) AudioMode.MUTE else AudioMode.KEEP
            playerController.setMute(mute)
            refreshStats()
        },
        onOutputFilenameChange = { name ->
            uiState = uiState.copy(outputFilename = name)
        },
        onExecuteOrCancel = { handleExecute() },
        onSaveResult = { handleSaveResult() },
        onShareResult = { handleShareResult() },
    )

    composeView.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
    composeView.setContent {
        VeilFrameExpressiveTheme(context = activity) {
            VideoStudioComposeScreen(
                state = uiState,
                thumbnailBitmap = thumbnailBitmapState,
                onAttachTextureView = { tv -> playerController.attachTextureView(tv) },
                formatDuration = ::formatDuration,
                callbacks = callbacks,
            )
        }
    }
    clear()
}

private fun VideoStudioController.applySocialPreset(preset: String, targetMb: Float, crf: Int) {
    outputConfig.targetPreset = preset
    outputConfig.targetMb = targetMb
    outputConfig.outputMode = VideoOutputMode.VIDEO
    outputConfig.format = "MP4"
    outputConfig.codec = "H.264"
    editState.scalePreset = "1080p (Full HD)"
    outputConfig.crf = crf
    setEncodingControlsLockedForWhatsapp(false)
}

private fun VideoStudioController.applySimpleBudgetPreset(preset: String, targetMb: Float) {
    outputConfig.targetPreset = preset
    outputConfig.targetMb = targetMb
    setEncodingControlsLockedForWhatsapp(false)
}
