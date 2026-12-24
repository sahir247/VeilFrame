package com.veilframe.app.media

import android.graphics.Color
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import androidx.activity.ComponentDialog
import androidx.core.graphics.drawable.toDrawable
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import com.veilframe.app.ui.compose.theme.VeilFrameExpressiveTheme
import com.veilframe.app.ui.compose.theme.attachVeilFrameDialogOwners
import com.veilframe.app.ui.compose.videostudio.VideoAspectDialogContent
import com.veilframe.app.ui.compose.videostudio.VideoAudioDialogContent
import com.veilframe.app.ui.compose.videostudio.VideoColorDialogContent
import com.veilframe.app.ui.compose.videostudio.VideoScaleDialogContent
import com.veilframe.app.ui.compose.videostudio.VideoSpeedDialogContent
import com.veilframe.app.ui.compose.videostudio.VideoTrimDialogContent

private fun VideoStudioController.createVideoDialog(
    content: @Composable (ComponentDialog) -> Unit,
): ComponentDialog {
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
    dlg.setOnDismissListener {
        trimPlayer.stop()
        trimPlayer.release()
    }
    dlg.show()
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
    createVideoDialog { d ->
        VideoAspectDialogContent(
            initialAspect = editState.aspect,
            initialCustomCrop = editState.customCropPercent,
            initialRotation = editState.rotationAngle,
            initialFlipH = editState.flipH,
            initialFlipV = editState.flipV,
            onApply = { aspect, customCrop, rotation, flipH, flipV ->
                if (aspect.startsWith("Smart Auto-Reframe")) {
                    editState.customCropPercent = 0
                    editState.rotationAngle = rotation
                    editState.flipH = flipH
                    editState.flipV = flipV
                    d.dismiss()
                    applySmartAutoReframe(originView)
                } else {
                    editState.aspect = aspect
                    editState.customCropPercent = if (aspect == "Custom Crop") customCrop else 0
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
    }.show()
}

internal fun VideoStudioController.showAudioDialog(@Suppress("UNUSED_PARAMETER") originView: View? = null) {
    createVideoDialog { d ->
        VideoAudioDialogContent(
            initialMode = editState.audioMode,
            initialChannels = editState.audioChannels,
            initialVolume = editState.audioVolume,
            onApply = { mode, channels, volume ->
                editState.audioMode = mode
                editState.audioChannels = channels
                editState.audioVolume = volume
                playerController.setMute(mode == AudioMode.MUTE)
                refreshStats()
                d.dismiss()
            },
            onClose = { d.dismiss() },
        )
    }.show()
}
