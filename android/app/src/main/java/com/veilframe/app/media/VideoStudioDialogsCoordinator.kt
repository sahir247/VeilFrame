package com.veilframe.app.media

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.arthenica.ffmpegkit.FFmpegKit
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.slider.Slider
import com.veilframe.app.R
import com.veilframe.app.databinding.DialogVideoAspectBinding
import com.veilframe.app.databinding.DialogVideoAudioBinding
import com.veilframe.app.databinding.DialogVideoColorBinding
import com.veilframe.app.databinding.DialogVideoScaleBinding
import com.veilframe.app.databinding.DialogVideoSpeedBinding
import com.veilframe.app.databinding.DialogVideoTrimBinding
import com.veilframe.app.databinding.LayoutVideoStudioBinding
import com.veilframe.app.media.preview.VideoColorFilterHelper
import com.veilframe.app.ui.dock.FloatingActionState
import com.veilframe.app.ui.dock.FloatingDockStateController
import com.veilframe.app.ui.motion.ExpressiveMotion
import com.veilframe.app.ui.motion.MotionSpec
import com.veilframe.app.ui.motion.MorphDialogController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.veilframe.app.privacy.PiiClass
import com.veilframe.app.privacy.PiiNcnnEngine
import com.veilframe.app.privacy.PiiRedactionDialog
import com.veilframe.app.privacy.PiiRedactableItem
import com.veilframe.app.privacy.PiiRedactionStyle
import com.veilframe.app.ui.dialogs.M3ExpressiveProgressDialog
import java.io.File
import java.util.Locale


internal fun VideoStudioController.showTrimDialog(originView: View? = null) {
    val dialogBinding = DialogVideoTrimBinding.inflate(activity.layoutInflater)
    val dialog = MaterialAlertDialogBuilder(activity).setView(dialogBinding.root).create()
    val morph = MorphDialogController()

    val trimPlayer = androidx.media3.exoplayer.ExoPlayer.Builder(activity).build()
    dialogBinding.trimPlayerView.player = trimPlayer

    val f = originalFile
    if (f != null && f.exists()) {
        val mediaItem = androidx.media3.common.MediaItem.fromUri(Uri.fromFile(f))
        trimPlayer.setMediaItem(mediaItem)
        trimPlayer.prepare()
    }

    val durSec = (editState.durationMs / 1000.0).toFloat().coerceAtLeast(1f)
    val currentStartSec = (editState.trimStartMs / 1000.0).toFloat().coerceIn(0f, durSec)
    val currentEndSec = (editState.trimEndMs / 1000.0).toFloat().coerceIn(currentStartSec, durSec)
    updateRangeSliderSafely(dialogBinding.rangeSliderTrim, 0f, durSec, currentStartSec, currentEndSec)

    dialogBinding.tvTrimStartTime.text = formatDuration(editState.trimStartMs)
    dialogBinding.tvTrimEndTime.text = formatDuration(editState.trimEndMs)
    dialogBinding.tvTrimDuration.text = formatDuration(editState.trimmedDurationMs)

    dialogBinding.tvTrimPlayheadPosition.text = formatDuration(editState.trimStartMs)

    var lastStartSec = currentStartSec
    var lastEndSec = currentEndSec

    trimPlayer.addListener(object : androidx.media3.common.Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            dialogBinding.btnTrimPlayPause.setIconResource(
                if (isPlaying) R.drawable.ic_action_pause else R.drawable.ic_action_play
            )
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            dialogBinding.trimBufferingBar.visibility =
                if (playbackState == androidx.media3.common.Player.STATE_BUFFERING) View.VISIBLE else View.GONE
        }
    })

    // Live scrub seeking to the exact frame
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

    // Play / Pause toggle with interval looping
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
            kotlinx.coroutines.delay(100L)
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
        val midStart = durSec * 0.25f
        val midEnd = durSec * 0.75f
        dialogBinding.rangeSliderTrim.values = listOf(midStart, midEnd)
        val seekMs = (midStart * 1000).toLong()
        trimPlayer.seekTo(seekMs)
        dialogBinding.tvTrimPlayheadPosition.text = formatDuration(seekMs)
    }
    dialogBinding.chipTrimFull.setOnClickListener {
        dialogBinding.rangeSliderTrim.values = listOf(0f, durSec)
        trimPlayer.seekTo(0L)
        dialogBinding.tvTrimPlayheadPosition.text = formatDuration(0L)
    }

    dialogBinding.btnTrimApply.setOnClickListener {
        morph.requestDismiss(dialog, originView, dialogBinding.root, commitAction = {
            val sSec = dialogBinding.rangeSliderTrim.values[0]
            val eSec = dialogBinding.rangeSliderTrim.values[1]
            editState.trimStartMs = (sSec * 1000).toLong()
            editState.trimEndMs = (eSec * 1000).toLong()

            binding.tvVidTrimDurationLabel.text = "Trimmed: ${formatDuration(editState.trimmedDurationMs)}"
            binding.tvPlayerTotalDuration.text = formatDuration(editState.trimEndMs)

            updateSliderSafely(
                binding.playerScrubber,
                sSec,
                eSec.coerceAtLeast(sSec + 0.1f),
                sSec
            )

            playerController.setTrimBounds(editState.trimStartMs, editState.trimEndMs)
            playerController.seekTo(editState.trimStartMs)
            refreshStats()
            updateEditSummary()
        })
    }

    dialogBinding.btnTrimReset.setOnClickListener {
        dialogBinding.rangeSliderTrim.values = listOf(0f, durSec)
        editState.trimStartMs = 0L
        editState.trimEndMs = editState.durationMs

        binding.tvVidTrimDurationLabel.text = "Trimmed: ${formatDuration(editState.durationMs)}"
        binding.tvPlayerTotalDuration.text = formatDuration(editState.durationMs)

        updateSliderSafely(
            binding.playerScrubber,
            0f,
            durSec.coerceAtLeast(0.1f),
            0f
        )

        playerController.setTrimBounds(0L, editState.durationMs)
        playerController.seekTo(0L)
        refreshStats()
        updateEditSummary()
    }

    dialogBinding.btnTrimCancel.setOnClickListener {
        morph.requestDismiss(dialog, originView, dialogBinding.root)
    }
    dialogBinding.btnTrimClose.setOnClickListener {
        morph.requestDismiss(dialog, originView, dialogBinding.root)
    }

    dialog.setOnDismissListener {
        tickerJob.cancel()
        trimPlayer.stop()
        trimPlayer.release()
        dialogBinding.trimPlayerView.player = null
    }

    morph.showMorphDialog(activity, originView, dialog, dialogBinding.root)
}

internal fun VideoStudioController.showScaleDialog(originView: View? = null) {
    val dialogBinding = DialogVideoScaleBinding.inflate(activity.layoutInflater)
    val dialog = MaterialAlertDialogBuilder(activity).setView(dialogBinding.root).create()
    val morph = MorphDialogController()

    var draftScale = editState.scalePreset

    when (draftScale) {
        "1080p (Full HD)" -> dialogBinding.chipScale1080p.isChecked = true
        "720p (HD)" -> dialogBinding.chipScale720p.isChecked = true
        "480p (SD Compact)" -> dialogBinding.chipScale480p.isChecked = true
        "360p (Ultra Small)" -> dialogBinding.chipScale360p.isChecked = true
        else -> dialogBinding.chipScaleOriginal.isChecked = true
    }

    dialogBinding.chipGroupVideoScale.setOnCheckedStateChangeListener { _, checkedIds ->
        if (checkedIds.isNotEmpty()) {
            val chip = dialogBinding.chipGroupVideoScale.findViewById<Chip>(checkedIds[0])
            draftScale = chip?.text?.toString() ?: "Original (No scaling)"
        }
    }

    dialogBinding.btnVideoScaleApply.setOnClickListener {
        morph.requestDismiss(dialog, originView, dialogBinding.root, commitAction = {
            editState.scalePreset = draftScale
            when (editState.scalePreset) {
                "1080p (Full HD)" -> binding.chipVidRes1080p.isChecked = true
                "720p (HD)" -> binding.chipVidRes720p.isChecked = true
                "480p (SD Compact)" -> binding.chipVidRes480p.isChecked = true
                "360p (Ultra Small)" -> binding.chipVidRes360p.isChecked = true
                else -> binding.chipVidResOriginal.isChecked = true
            }
            refreshStats()
            updateEditSummary()
        })
    }

    dialogBinding.btnVideoScaleReset.setOnClickListener {
        draftScale = "Original (No scaling)"
        dialogBinding.chipScaleOriginal.isChecked = true
    }

    dialogBinding.btnVideoScaleCancel.setOnClickListener {
        morph.requestDismiss(dialog, originView, dialogBinding.root)
    }
    dialogBinding.btnVideoScaleClose.setOnClickListener {
        morph.requestDismiss(dialog, originView, dialogBinding.root)
    }
    morph.showMorphDialog(activity, originView, dialog, dialogBinding.root)
}

internal fun VideoStudioController.applyColorProfile(profileId: String) {
    VideoColorFilterHelper.applyColorProfileToView(binding.videoTextureView, profileId)
    VideoColorFilterHelper.applyColorProfileToImageView(binding.imgVidPreview, profileId)
}

internal fun VideoStudioController.showColorDialog(originView: View? = null) {
    val dialogBinding = DialogVideoColorBinding.inflate(activity.layoutInflater)
    val dialog = MaterialAlertDialogBuilder(activity).setView(dialogBinding.root).create()
    val morph = MorphDialogController()

    var draftProfile = editState.colorProfile

    currentItem?.thumbnailBitmap?.let { bmp ->
        dialogBinding.imgColorPreview.setImageBitmap(bmp)
    }

    fun updateDialogPreview(profileId: String) {
        val prof = VideoColorFilterHelper.PROFILES.find { it.id.equals(profileId, ignoreCase = true) }
            ?: VideoColorFilterHelper.PROFILES.first()
        dialogBinding.tvColorBadge.text = prof.name
        dialogBinding.tvColorDescription.text = prof.description
        VideoColorFilterHelper.applyColorProfileToImageView(dialogBinding.imgColorPreview, profileId)
        applyColorProfile(profileId)
    }

    val allChips = listOf(
        dialogBinding.chipColorOriginal to "Original",
        dialogBinding.chipColorVivid to "Vivid",
        dialogBinding.chipColorHdr to "HDR Punch",
        dialogBinding.chipColorSunset to "Sunset Glow",
        dialogBinding.chipColorForest to "Forest Green",
        dialogBinding.chipColorTealOrange to "Teal & Orange",
        dialogBinding.chipColorCinematicWarm to "Cinematic Warm",
        dialogBinding.chipColorCoolBlue to "Cool Blue",
        dialogBinding.chipColorBleachBypass to "Bleach Bypass",
        dialogBinding.chipColorMoodyFilm to "Moody Film",
        dialogBinding.chipColorRetro90s to "Retro 90s",
        dialogBinding.chipColorSepia to "Sepia",
        dialogBinding.chipColorCyberpunk to "Cyberpunk",
        dialogBinding.chipColorBwClassic to "B&W Classic",
        dialogBinding.chipColorBwDramatic to "B&W Dramatic"
    )

    val allChipGroups = listOf(
        dialogBinding.chipGroupColorNatural,
        dialogBinding.chipGroupColorCinematic,
        dialogBinding.chipGroupColorVintage,
        dialogBinding.chipGroupColorMonochrome
    )

    fun selectChipForProfile(profileId: String) {
        val matchingEntry = allChips.find { it.second.equals(profileId, ignoreCase = true) }
        val targetChip = matchingEntry?.first
        for (group in allChipGroups) {
            if (targetChip == null || targetChip.parent != group) {
                group.clearCheck()
            }
        }
        for ((chip, id) in allChips) {
            chip.isChecked = id.equals(profileId, ignoreCase = true)
        }
    }

    selectChipForProfile(draftProfile)
    updateDialogPreview(draftProfile)

    for ((chip, id) in allChips) {
        chip.setOnClickListener {
            draftProfile = id
            selectChipForProfile(draftProfile)
            updateDialogPreview(draftProfile)
        }
    }

    dialogBinding.btnColorReset.setOnClickListener {
        draftProfile = "Original"
        selectChipForProfile(draftProfile)
        updateDialogPreview(draftProfile)
    }

    dialogBinding.btnColorCancel.setOnClickListener {
        applyColorProfile(editState.colorProfile)
        morph.requestDismiss(dialog, originView, dialogBinding.root)
    }

    dialogBinding.btnColorClose.setOnClickListener {
        applyColorProfile(editState.colorProfile)
        morph.requestDismiss(dialog, originView, dialogBinding.root)
    }

    dialog.setOnCancelListener {
        applyColorProfile(editState.colorProfile)
    }

    dialogBinding.btnColorApply.setOnClickListener {
        morph.requestDismiss(dialog, originView, dialogBinding.root, commitAction = {
            editState.colorProfile = draftProfile
            applyColorProfile(editState.colorProfile)
            refreshStats()
            updateEditSummary()
        })
    }

    morph.showMorphDialog(activity, originView, dialog, dialogBinding.root)
}

internal fun VideoStudioController.showSpeedDialog(originView: View? = null) {
    val dialogBinding = DialogVideoSpeedBinding.inflate(activity.layoutInflater)
    val dialog = MaterialAlertDialogBuilder(activity).setView(dialogBinding.root).create()
    val morph = MorphDialogController()

    var draftSpeed = editState.speed

    when (draftSpeed) {
        0.5f -> dialogBinding.chipSpeed05.isChecked = true
        0.75f -> dialogBinding.chipSpeed075.isChecked = true
        1.25f -> dialogBinding.chipSpeed125.isChecked = true
        1.5f -> dialogBinding.chipSpeed15.isChecked = true
        2.0f -> dialogBinding.chipSpeed20.isChecked = true
        else -> dialogBinding.chipSpeed10.isChecked = true
    }

    dialogBinding.chipGroupVideoSpeed.setOnCheckedStateChangeListener { _, checkedIds ->
        if (checkedIds.isNotEmpty()) {
            val chip = dialogBinding.chipGroupVideoSpeed.findViewById<Chip>(checkedIds[0])
            draftSpeed = when (chip?.id) {
                dialogBinding.chipSpeed05.id -> 0.5f
                dialogBinding.chipSpeed075.id -> 0.75f
                dialogBinding.chipSpeed125.id -> 1.25f
                dialogBinding.chipSpeed15.id -> 1.5f
                dialogBinding.chipSpeed20.id -> 2.0f
                else -> 1.0f
            }
        }
    }

    dialogBinding.btnVideoSpeedApply.setOnClickListener {
        morph.requestDismiss(dialog, originView, dialogBinding.root, commitAction = {
            editState.speed = draftSpeed
            binding.tvPlayerSpeedBadge.text = "${editState.speed}×"
            playerController.setSpeed(editState.speed)
            refreshStats()
            updateEditSummary()
        })
    }

    dialogBinding.btnVideoSpeedReset.setOnClickListener {
        draftSpeed = 1.0f
        dialogBinding.chipSpeed10.isChecked = true
    }

    dialogBinding.btnVideoSpeedCancel.setOnClickListener {
        morph.requestDismiss(dialog, originView, dialogBinding.root)
    }
    dialogBinding.btnVideoSpeedClose.setOnClickListener {
        morph.requestDismiss(dialog, originView, dialogBinding.root)
    }
    morph.showMorphDialog(activity, originView, dialog, dialogBinding.root)
}

internal fun VideoStudioController.showAspectDialog(originView: View? = null) {
    val dialogBinding = DialogVideoAspectBinding.inflate(activity.layoutInflater)
    val dialog = MaterialAlertDialogBuilder(activity).setView(dialogBinding.root).create()
    val morph = MorphDialogController()

    var draftAspect = editState.aspect
    var draftCustomCrop = editState.customCropPercent
    var draftRotation = editState.rotationAngle
    var draftFlipH = editState.flipH
    var draftFlipV = editState.flipV

    when {
        draftAspect.startsWith("Smart Auto-Reframe") -> dialogBinding.chipAspectAutoReframe.isChecked = true
        draftAspect == "9:16 (Reel / Shorts / TikTok)" -> dialogBinding.chipAspect916.isChecked = true
        draftAspect == "1:1 (Square Feed)" -> dialogBinding.chipAspect11.isChecked = true
        draftAspect == "16:9 (Landscape YouTube)" -> dialogBinding.chipAspect169.isChecked = true
        draftAspect in listOf("4:3 (Standard)", "4:3 (Classic)", "4:3") -> dialogBinding.chipAspect43.isChecked = true
        draftAspect in listOf("3:4 (Portrait)", "3:4") -> dialogBinding.chipAspect34.isChecked = true
        draftAspect == "Custom Crop" -> {
            dialogBinding.chipAspectCustom.isChecked = true
            dialogBinding.layoutVideoCustomCrop.visibility = View.VISIBLE
        }
        else -> dialogBinding.chipAspectOrig.isChecked = true
    }

    dialogBinding.sliderCustomCrop.value = draftCustomCrop.toFloat().coerceIn(0f, 40f)
    dialogBinding.tvCustomCropValue.text = "Crop: ${draftCustomCrop}% each side"
    dialogBinding.sliderCustomCrop.addOnChangeListener { _, value, _ ->
        draftCustomCrop = value.toInt()
        dialogBinding.tvCustomCropValue.text = "Crop: ${draftCustomCrop}% each side"
    }

    dialogBinding.chipGroupVideoAspect.setOnCheckedStateChangeListener { _, checkedIds ->
        if (checkedIds.isNotEmpty()) {
            val chip = dialogBinding.chipGroupVideoAspect.findViewById<Chip>(checkedIds[0])
            draftAspect = chip?.text?.toString() ?: "Original"
            dialogBinding.layoutVideoCustomCrop.visibility =
                if (chip?.id == R.id.chipAspectCustom) View.VISIBLE else View.GONE
        }
    }

    when (draftRotation) {
        90 -> dialogBinding.chipRotate90.isChecked = true
        180 -> dialogBinding.chipRotate180.isChecked = true
        270 -> dialogBinding.chipRotate270.isChecked = true
        else -> dialogBinding.chipRotate0.isChecked = true
    }

    dialogBinding.chipGroupVideoRotation.setOnCheckedStateChangeListener { _, checkedIds ->
        if (checkedIds.isNotEmpty()) {
            val chip = dialogBinding.chipGroupVideoRotation.findViewById<Chip>(checkedIds[0])
            draftRotation = when (chip?.id) {
                R.id.chipRotate90 -> 90
                R.id.chipRotate180 -> 180
                R.id.chipRotate270 -> 270
                else -> 0
            }
        }
    }

    dialogBinding.chipFlipH.isChecked = draftFlipH
    dialogBinding.chipFlipV.isChecked = draftFlipV

    dialogBinding.chipFlipH.setOnCheckedChangeListener { _, isChecked -> draftFlipH = isChecked }
    dialogBinding.chipFlipV.setOnCheckedChangeListener { _, isChecked -> draftFlipV = isChecked }

    dialogBinding.btnVideoAspectApply.setOnClickListener {
        val autoReframeLabel = dialogBinding.chipAspectAutoReframe.text.toString()
        if (draftAspect == autoReframeLabel || draftAspect.startsWith("Smart Auto-Reframe")) {
            editState.customCropPercent = 0
            editState.rotationAngle = draftRotation
            editState.flipH = draftFlipH
            editState.flipV = draftFlipV
            dialog.dismiss()
            applySmartAutoReframe(originView)
        } else {
            editState.aspect = draftAspect
            editState.customCropPercent = if (draftAspect == "Custom Crop") draftCustomCrop else 0
            editState.rotationAngle = draftRotation
            editState.flipH = draftFlipH
            editState.flipV = draftFlipV
            editState.dynamicCropFilter = null
            updateReframeButtonState()
            applyAspectRatioPreview()
            refreshStats()
            updateEditSummary()
            dialog.dismiss()
        }
    }

    dialogBinding.btnVideoAspectReset.setOnClickListener {
        draftAspect = "Original"
        draftCustomCrop = 0
        draftRotation = 0
        draftFlipH = false
        draftFlipV = false
        editState.dynamicCropFilter = null
        dialogBinding.chipAspectOrig.isChecked = true
        dialogBinding.layoutVideoCustomCrop.visibility = View.GONE
        dialogBinding.sliderCustomCrop.value = 0f
        dialogBinding.chipRotate0.isChecked = true
        dialogBinding.chipFlipH.isChecked = false
        dialogBinding.chipFlipV.isChecked = false
    }

    dialogBinding.btnVideoAspectCancel.setOnClickListener {
        morph.requestDismiss(dialog, originView, dialogBinding.root)
    }
    dialogBinding.btnVideoAspectClose.setOnClickListener {
        morph.requestDismiss(dialog, originView, dialogBinding.root)
    }
    morph.showMorphDialog(activity, originView, dialog, dialogBinding.root)
}


internal fun VideoStudioController.showAudioDialog(originView: View? = null) {
    val dialogBinding = DialogVideoAudioBinding.inflate(activity.layoutInflater)
    val dialog = MaterialAlertDialogBuilder(activity).setView(dialogBinding.root).create()
    val morph = MorphDialogController()

    var draftAudioMode = editState.audioMode
    var draftChannels = editState.audioChannels
    var draftVolume = editState.audioVolume

    when (draftAudioMode) {
        AudioMode.MUTE -> dialogBinding.chipAudioMute.isChecked = true
        AudioMode.COMPRESS_AAC_128K -> dialogBinding.chipAudioAac128.isChecked = true
        AudioMode.VOICE_64K -> dialogBinding.chipAudioAac64.isChecked = true
        else -> dialogBinding.chipAudioKeep.isChecked = true
    }

    dialogBinding.chipGroupVideoAudio.setOnCheckedStateChangeListener { _, checkedIds ->
        if (checkedIds.isNotEmpty()) {
            val chip = dialogBinding.chipGroupVideoAudio.findViewById<Chip>(checkedIds[0])
            draftAudioMode = AudioMode.fromLabel(chip?.text?.toString() ?: "Keep")
        }
    }

    // Channels
    when (draftChannels.lowercase()) {
        "mono" -> dialogBinding.chipAudioChanMono.isChecked = true
        "stereo" -> dialogBinding.chipAudioChanStereo.isChecked = true
        else -> dialogBinding.chipAudioChanKeep.isChecked = true
    }

    dialogBinding.chipGroupAudioChannels.setOnCheckedStateChangeListener { _, checkedIds ->
        if (checkedIds.isNotEmpty()) {
            val chip = dialogBinding.chipGroupAudioChannels.findViewById<Chip>(checkedIds[0])
            draftChannels = when (chip?.id) {
                dialogBinding.chipAudioChanMono.id -> "mono"
                dialogBinding.chipAudioChanStereo.id -> "stereo"
                else -> "keep"
            }
        }
    }

    // Volume
    dialogBinding.sliderAudioVolume.value = (draftVolume * 100f).coerceIn(0f, 200f)
    dialogBinding.tvAudioVolumeLabel.text = "${(draftVolume * 100).toInt()}%"
    dialogBinding.sliderAudioVolume.addOnChangeListener { _, value, _ ->
        draftVolume = value / 100f
        dialogBinding.tvAudioVolumeLabel.text = "${value.toInt()}%"
    }

    dialogBinding.btnVideoAudioApply.setOnClickListener {
        morph.requestDismiss(dialog, originView, dialogBinding.root, commitAction = {
            editState.audioMode = draftAudioMode
            editState.audioChannels = draftChannels
            editState.audioVolume = draftVolume

            val shouldMute = editState.audioMode == AudioMode.MUTE
            playerController.setMute(shouldMute)
            binding.btnPlayerMute.setIconResource(if (shouldMute) R.drawable.ic_audio_volume_off else R.drawable.ic_audio_volume)
            if (shouldMute) {
                binding.chipVidAudioRemove.isChecked = true
            } else {
                binding.chipVidAudioKeep.isChecked = true
            }
            refreshStats()
            updateEditSummary()
        })
    }

    dialogBinding.btnVideoAudioReset.setOnClickListener {
        draftAudioMode = AudioMode.KEEP
        draftChannels = "keep"
        draftVolume = 1.0f
        dialogBinding.chipAudioKeep.isChecked = true
        dialogBinding.chipAudioChanKeep.isChecked = true
        dialogBinding.sliderAudioVolume.value = 100f
        dialogBinding.tvAudioVolumeLabel.text = "100%"
    }

    dialogBinding.btnVideoAudioCancel.setOnClickListener {
        morph.requestDismiss(dialog, originView, dialogBinding.root)
    }
    dialogBinding.btnVideoAudioClose.setOnClickListener {
        morph.requestDismiss(dialog, originView, dialogBinding.root)
    }
    morph.showMorphDialog(activity, originView, dialog, dialogBinding.root)
}

// Helpers
