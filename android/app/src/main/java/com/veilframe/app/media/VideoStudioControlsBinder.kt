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


internal fun VideoStudioController.bindWorkspaceControls() {
    binding.btnVidStudioMenu.setOnClickListener { onNavigateHome() }
    binding.btnSelectVideo.setOnClickListener { onPickVideoRequest() }
    binding.btnVidAddMore.setOnClickListener { onAddMoreVideoRequest() }
    binding.btnVidClearAll.setOnClickListener { clear() }
    binding.btnVidRemoveFile.setOnClickListener { removeCurrentItem() }

    binding.btnVidPrev.setOnClickListener {
        if (currentMediaIndex > 0) {
            selectMediaIndex(currentMediaIndex - 1)
        }
    }
    binding.btnVidNext.setOnClickListener {
        if (currentMediaIndex < selectedMediaList.size - 1) {
            selectMediaIndex(currentMediaIndex + 1)
        }
    }

    // SAF destination folder selection
    binding.tvVidDestinationPath.text = safManager.videoDestinationName
    binding.btnVidChangeDestination.setOnClickListener { onPickFolderRequest() }

    // Reset all edits button
    binding.btnVidResetAllEdits.setOnClickListener {
        val selected = currentItem ?: return@setOnClickListener
        if (isProcessing) return@setOnClickListener
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.confirm_reset_video_edits)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.ui_reset) { _, _ ->
                if (currentItem === selected && !isProcessing) resetEdits()
            }.show()
    }
    binding.btnVidResetPreview.setOnClickListener {
        playerController.pause()
        // The player clamps this to the beginning of the active trim.
        playerController.seekTo(0L)
    }

    // Player transport controls
    binding.btnPlayerPlayPause.setOnClickListener { playerController.togglePlayPause() }
    binding.btnPlayerReplay.setOnClickListener { playerController.replay() }
    binding.btnPlayerMute.setOnClickListener { toggleMute() }

    // Wire player callbacks
    playerController.onPlaybackStateChange = { isPlaying ->
        binding.btnPlayerPlayPause.setIconResource(if (isPlaying) R.drawable.ic_action_pause else R.drawable.ic_action_play)
    }

    playerController.onErrorListener = { _, _ ->
        binding.playerBufferingBar.visibility = View.GONE
        Toast.makeText(activity, "Playback warning: video preview format partially supported", Toast.LENGTH_SHORT).show()
    }

    playerController.onProgressUpdate = { posMs ->
        if (!isScrubbing) {
            val sec = posMs / 1000f
            binding.playerScrubber.value = sec.coerceIn(binding.playerScrubber.valueFrom, binding.playerScrubber.valueTo)
            binding.tvPlayerPosition.text = formatDuration(posMs)
        }
    }

    // Timeline scrubber
    binding.playerScrubber.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
        override fun onStartTrackingTouch(slider: Slider) {
            isScrubbing = true
        }
        override fun onStopTrackingTouch(slider: Slider) {
            isScrubbing = false
            val seekMs = (slider.value * 1000).toLong()
            playerController.seekTo(seekMs)
            binding.tvPlayerPosition.text = formatDuration(seekMs)
        }
    })
    binding.playerScrubber.addOnChangeListener { _, value, fromUser ->
        if (isUpdatingSlidersProgrammatically || !fromUser) return@addOnChangeListener
        val seekMs = (value * 1000).toLong()
        binding.tvPlayerPosition.text = formatDuration(seekMs)
    }

    // Output Formats
    binding.chipGroupVidFormat.setOnCheckedStateChangeListener { _, checkedIds ->
        if (checkedIds.isNotEmpty()) {
            val chip = binding.chipGroupVidFormat.findViewById<Chip>(checkedIds[0])
            val text = chip?.text?.toString() ?: "MP4"
            if (text.contains("GIF", ignoreCase = true)) {
                outputConfig.format = "GIF"
                outputConfig.outputMode = VideoOutputMode.GIF
                // WhatsApp Status is strictly H.264 MP4; if previously selected, switch to Auto (CRF)
                if (outputConfig.targetPreset == "WhatsApp Status") {
                    outputConfig.targetPreset = "Auto (Balanced CRF 28)"
                    outputConfig.targetMb = null
                    binding.chipVidPresetAuto.isChecked = true
                    binding.layoutWhatsappStatusResolution.visibility = View.GONE
                    setEncodingControlsLockedForWhatsapp(false)
                }
            } else {
                outputConfig.outputMode = VideoOutputMode.VIDEO
                outputConfig.format = when (text.take(3)) {
                    "MKV" -> "MKV"
                    "Web" -> "WebM"
                    else -> "MP4"
                }
            }
            updateUiForOutputMode()
            updateOutputFilenameExtension()
            refreshStats()
            floatingDockController.onEditApplied()
        }
    }

    // Shifted Target Size Presets in Output Section
    binding.chipGroupVidTargetPreset.setOnCheckedStateChangeListener { _, checkedIds ->
        if (checkedIds.isNotEmpty()) {
            val chip = binding.chipGroupVidTargetPreset.findViewById<Chip>(checkedIds[0])
            when (chip?.id) {
                R.id.chipVidPresetWhatsapp -> {
                    outputConfig.targetPreset = "WhatsApp Status"
                    outputConfig.targetMb = 16f
                    // WhatsApp Status requires compatible MP4 container and H.264 video codec
                    outputConfig.outputMode = VideoOutputMode.VIDEO
                    outputConfig.format = "MP4"
                    outputConfig.codec = "H.264"
                    binding.chipVidMp4.isChecked = true
                    binding.chipVidCodecH264.isChecked = true
                    editState.scalePreset = "Original (No scaling)"
                    binding.chipVidResOriginal.isChecked = true

                    binding.layoutWhatsappStatusResolution.visibility = View.VISIBLE
                    binding.tilVidCustomTargetMb.visibility = View.GONE
                    setEncodingControlsLockedForWhatsapp(true)
                    updateUiForOutputMode()
                    updateOutputFilenameExtension()
                }
                R.id.chipVidPresetInstagram -> {
                    outputConfig.targetPreset = "Instagram Story"
                    outputConfig.targetMb = 50f
                    outputConfig.outputMode = VideoOutputMode.VIDEO
                    outputConfig.format = "MP4"
                    outputConfig.codec = "H.264"
                    binding.chipVidMp4.isChecked = true
                    binding.chipVidCodecH264.isChecked = true
                    editState.scalePreset = "1080p (Full HD)"
                    binding.chipVidRes1080p.isChecked = true
                    outputConfig.crf = 20
                    binding.sliderVidQuality.value = 20f
                    binding.tvVidQualityValue.text = "CRF 20"
                    binding.layoutWhatsappStatusResolution.visibility = View.GONE
                    binding.tilVidCustomTargetMb.visibility = View.GONE
                    setEncodingControlsLockedForWhatsapp(false)
                    updateUiForOutputMode()
                    updateOutputFilenameExtension()
                }
                R.id.chipVidPresetTikTok -> {
                    outputConfig.targetPreset = "TikTok (72 MB)"
                    outputConfig.targetMb = 72f
                    outputConfig.outputMode = VideoOutputMode.VIDEO
                    outputConfig.format = "MP4"
                    outputConfig.codec = "H.264"
                    binding.chipVidMp4.isChecked = true
                    binding.chipVidCodecH264.isChecked = true
                    editState.scalePreset = "1080p (Full HD)"
                    binding.chipVidRes1080p.isChecked = true
                    outputConfig.crf = 21
                    binding.sliderVidQuality.value = 21f
                    binding.tvVidQualityValue.text = "CRF 21"
                    binding.layoutWhatsappStatusResolution.visibility = View.GONE
                    binding.tilVidCustomTargetMb.visibility = View.GONE
                    setEncodingControlsLockedForWhatsapp(false)
                    updateUiForOutputMode()
                    updateOutputFilenameExtension()
                }
                R.id.chipVidPresetYouTubeShorts -> {
                    outputConfig.targetPreset = "YouTube Shorts"
                    outputConfig.targetMb = 100f
                    outputConfig.outputMode = VideoOutputMode.VIDEO
                    outputConfig.format = "MP4"
                    outputConfig.codec = "H.264"
                    binding.chipVidMp4.isChecked = true
                    binding.chipVidCodecH264.isChecked = true
                    editState.scalePreset = "1080p (Full HD)"
                    binding.chipVidRes1080p.isChecked = true
                    outputConfig.crf = 18
                    binding.sliderVidQuality.value = 18f
                    binding.tvVidQualityValue.text = "CRF 18"
                    binding.layoutWhatsappStatusResolution.visibility = View.GONE
                    binding.tilVidCustomTargetMb.visibility = View.GONE
                    setEncodingControlsLockedForWhatsapp(false)
                    updateUiForOutputMode()
                    updateOutputFilenameExtension()
                }
                R.id.chipVidPresetTwitter -> {
                    outputConfig.targetPreset = "Twitter / X"
                    outputConfig.targetMb = 120f
                    outputConfig.outputMode = VideoOutputMode.VIDEO
                    outputConfig.format = "MP4"
                    outputConfig.codec = "H.264"
                    binding.chipVidMp4.isChecked = true
                    binding.chipVidCodecH264.isChecked = true
                    editState.scalePreset = "1080p (Full HD)"
                    binding.chipVidRes1080p.isChecked = true
                    outputConfig.crf = 21
                    binding.sliderVidQuality.value = 21f
                    binding.tvVidQualityValue.text = "CRF 21"
                    binding.layoutWhatsappStatusResolution.visibility = View.GONE
                    binding.tilVidCustomTargetMb.visibility = View.GONE
                    setEncodingControlsLockedForWhatsapp(false)
                    updateUiForOutputMode()
                    updateOutputFilenameExtension()
                }
                R.id.chipVidPresetTelegram -> {
                    outputConfig.targetPreset = "Telegram HD"
                    outputConfig.targetMb = 200f
                    outputConfig.outputMode = VideoOutputMode.VIDEO
                    outputConfig.format = "MP4"
                    outputConfig.codec = "H.264"
                    binding.chipVidMp4.isChecked = true
                    binding.chipVidCodecH264.isChecked = true
                    editState.scalePreset = "1080p (Full HD)"
                    binding.chipVidRes1080p.isChecked = true
                    outputConfig.crf = 22
                    binding.sliderVidQuality.value = 22f
                    binding.tvVidQualityValue.text = "CRF 22"
                    binding.layoutWhatsappStatusResolution.visibility = View.GONE
                    binding.tilVidCustomTargetMb.visibility = View.GONE
                    setEncodingControlsLockedForWhatsapp(false)
                    updateUiForOutputMode()
                    updateOutputFilenameExtension()
                }
                R.id.chipVidPresetDiscord -> {
                    outputConfig.targetPreset = "Discord (25 MB)"
                    outputConfig.targetMb = 25f
                    binding.layoutWhatsappStatusResolution.visibility = View.GONE
                    binding.tilVidCustomTargetMb.visibility = View.GONE
                    setEncodingControlsLockedForWhatsapp(false)
                    updateUiForOutputMode()
                }
                R.id.chipVidPresetNitro -> {
                    outputConfig.targetPreset = "Discord Nitro (50 MB)"
                    outputConfig.targetMb = 50f
                    binding.layoutWhatsappStatusResolution.visibility = View.GONE
                    binding.tilVidCustomTargetMb.visibility = View.GONE
                    setEncodingControlsLockedForWhatsapp(false)
                    updateUiForOutputMode()
                }
                R.id.chipVidPresetEmail -> {
                    outputConfig.targetPreset = "Email Attachment (8 MB)"
                    outputConfig.targetMb = 8f
                    binding.layoutWhatsappStatusResolution.visibility = View.GONE
                    binding.tilVidCustomTargetMb.visibility = View.GONE
                    setEncodingControlsLockedForWhatsapp(false)
                    updateUiForOutputMode()
                }
                R.id.chipVidPresetWeb -> {
                    outputConfig.targetPreset = "Web Stream (10 MB)"
                    outputConfig.targetMb = 10f
                    binding.layoutWhatsappStatusResolution.visibility = View.GONE
                    binding.tilVidCustomTargetMb.visibility = View.GONE
                    setEncodingControlsLockedForWhatsapp(false)
                    updateUiForOutputMode()
                }
                R.id.chipVidPresetCustom -> {
                    outputConfig.targetPreset = "Custom"
                    binding.layoutWhatsappStatusResolution.visibility = View.GONE
                    binding.tilVidCustomTargetMb.visibility = View.VISIBLE
                    val customMb = binding.etVidCustomTargetMb.text?.toString()?.toFloatOrNull()
                    outputConfig.targetMb = customMb
                    setEncodingControlsLockedForWhatsapp(false)
                    updateUiForOutputMode()
                }
                else -> {
                    outputConfig.targetPreset = "Auto (Balanced CRF 28)"
                    outputConfig.targetMb = null
                    binding.layoutWhatsappStatusResolution.visibility = View.GONE
                    binding.tilVidCustomTargetMb.visibility = View.GONE
                    setEncodingControlsLockedForWhatsapp(false)
                    updateUiForOutputMode()
                }
            }
            refreshStats()
            floatingDockController.onEditApplied()
        }
    }

    binding.chipGroupWhatsappStatusResolution.setOnCheckedStateChangeListener { _, checkedIds ->
        if (checkedIds.isNotEmpty()) {
            val resChip = binding.chipGroupWhatsappStatusResolution.findViewById<Chip>(checkedIds[0])
            outputConfig.whatsappStatusResolution = when (resChip?.id) {
                R.id.chipStatusResFhd -> com.veilframe.app.media.whatsapp.WhatsappStatusResolution.FHD_1080P
                else -> com.veilframe.app.media.whatsapp.WhatsappStatusResolution.HD_720P
            }
            refreshStats()
            floatingDockController.onEditApplied()
        }
    }

    binding.etVidCustomTargetMb.addTextChangedListener(object : android.text.TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun afterTextChanged(s: android.text.Editable?) {
            outputConfig.targetMb = s?.toString()?.toFloatOrNull()
            refreshStats()
            floatingDockController.onEditApplied()
        }
    })

    binding.chipGroupVidCodec.setOnCheckedStateChangeListener { _, checkedIds ->
        if (checkedIds.isNotEmpty()) {
            val chip = binding.chipGroupVidCodec.findViewById<Chip>(checkedIds[0])
            outputConfig.codec = when (chip?.id) {
                R.id.chipVidCodecH265 -> "H.265"
                R.id.chipVidCodecVp9 -> "VP9"
                R.id.chipVidCodecCopy -> "Stream Copy"
                else -> "H.264"
            }
            refreshStats()
            floatingDockController.onEditApplied()
        }
    }

    // In-place CRF quality slider
    binding.sliderVidQuality.addOnChangeListener { _, value, fromUser ->
        if (fromUser) {
            outputConfig.crf = value.toInt()
            binding.tvVidQualityValue.text = "CRF ${outputConfig.crf}"
            refreshStats()
            floatingDockController.onEditApplied()
        }
    }

    // Compression speed preset chips (Slow, Medium, Fast)
    binding.chipGroupVidSpeedPreset.setOnCheckedStateChangeListener { _, checkedIds ->
        if (checkedIds.isNotEmpty()) {
            val chip = binding.chipGroupVidSpeedPreset.findViewById<Chip>(checkedIds[0])
            outputConfig.compressionPreset = when (chip?.id) {
                R.id.chipVidSpeedFast -> "fast"
                R.id.chipVidSpeedMedium -> "medium"
                else -> "slow"
            }
            refreshStats()
            floatingDockController.onEditApplied()
        }
    }

    // Pixel format chips (YUV420p vs Auto)
    binding.chipGroupVidPixFmt.setOnCheckedStateChangeListener { _, checkedIds ->
        if (checkedIds.isNotEmpty()) {
            val chip = binding.chipGroupVidPixFmt.findViewById<Chip>(checkedIds[0])
            outputConfig.pixelFormat = when (chip?.id) {
                R.id.chipVidPixFmtAuto -> "auto"
                else -> "yuv420p"
            }
            floatingDockController.onEditApplied()
        }
    }

    // In-place resolution chips
    binding.chipGroupVidResolution.setOnCheckedStateChangeListener { _, checkedIds ->
        if (checkedIds.isNotEmpty()) {
            val chip = binding.chipGroupVidResolution.findViewById<Chip>(checkedIds[0])
            editState.scalePreset = when (chip?.id) {
                R.id.chipVidRes1080p -> "1080p (Full HD)"
                R.id.chipVidRes720p -> "720p (HD)"
                R.id.chipVidRes480p -> "480p (SD Compact)"
                R.id.chipVidRes360p -> "360p (Ultra Small)"
                else -> "Original (No scaling)"
            }
            refreshStats()
            updateEditSummary()
            floatingDockController.onEditApplied()
        }
    }

    // In-place audio chips
    binding.chipGroupVidAudio.setOnCheckedStateChangeListener { _, checkedIds ->
        if (checkedIds.isNotEmpty()) {
            val chip = binding.chipGroupVidAudio.findViewById<Chip>(checkedIds[0])
            editState.audioMode = if (chip?.id == R.id.chipVidAudioRemove) AudioMode.MUTE else AudioMode.KEEP
            playerController.setMute(editState.audioMode == AudioMode.MUTE)
            binding.btnPlayerMute.setIconResource(if (editState.audioMode == AudioMode.MUTE) R.drawable.ic_audio_volume_off else R.drawable.ic_audio_volume)
            refreshStats()
            updateEditSummary()
            floatingDockController.onEditApplied()
        }
    }

    // Tool buttons with origin views for transformational morphing
    binding.toolVidTrim.setOnClickListener { showTrimDialog(binding.toolVidTrim) }
    binding.toolVidScale.setOnClickListener { showScaleDialog(binding.toolVidScale) }
    binding.toolVidColor.setOnClickListener { showColorDialog(binding.toolVidColor) }
    binding.toolVidSpeed.setOnClickListener { showSpeedDialog(binding.toolVidSpeed) }
    binding.toolVidAspect.setOnClickListener { showAspectDialog(binding.toolVidAspect) }
    binding.toolVidAudio.setOnClickListener { showAudioDialog(binding.toolVidAudio) }
    binding.btnVidAutoReframe.setOnClickListener { applySmartAutoReframe() }
    binding.btnVidStabilize.setOnClickListener { toggleStabilization() }
    binding.btnVidPiiRedact.setOnClickListener { runVideoPiiRedaction() }

    // Compression execution
    binding.btnVidExecute.setOnClickListener { handleExecute() }

    // Floating Action Dock state controller initialization
    floatingDockController = FloatingDockStateController(
        dockCard = binding.cardFloatingActionDock,
        primaryButton = binding.btnFloatingExecute,
        secondaryButton = binding.btnFloatingShare,
        onPrimaryClick = {
            when (floatingDockController.currentState) {
                FloatingActionState.EMPTY -> onPickVideoRequest()
                FloatingActionState.READY -> handleExecute()
                FloatingActionState.COMPLETED -> {
                    val f = lastResultFile
                    if (f != null && f.exists()) {
                        // A destination picker is not a successful export.
                        // The picker reports success only after verified readback.
                        onExportFileRequest(f)
                    }
                }
                FloatingActionState.PROCESSING -> { /* in progress */ }
            }
        },
        onSecondaryClick = {
            val f = lastResultFile
            if (f != null && f.exists()) onShareFileRequest(f, "video/*")
        },
        onCancelClick = {
            cancelProcessing()
        }
    )

    // Result save & share
    binding.btnVidSaveResult.setOnClickListener {
        val f = lastResultFile
        if (f != null && f.exists()) onExportFileRequest(f)
    }
    binding.btnVidShareResult.setOnClickListener {
        val f = lastResultFile
        if (f != null && f.exists()) onShareFileRequest(f, "video/*")
    }

    // Attach Material 3 Expressive tactile bounce
    val interactiveControls = listOf(
        binding.toolVidTrim,
        binding.toolVidScale,
        binding.toolVidColor,
        binding.toolVidSpeed,
        binding.toolVidAspect,
        binding.toolVidAudio,
        binding.btnVidExecute,
        binding.btnFloatingExecute,
        binding.btnFloatingShare,
        binding.btnVidSaveResult,
        binding.btnVidShareResult,
        binding.btnVidResetAllEdits,
        binding.btnVidResetPreview,
        binding.btnSelectVideo,
        binding.btnVidAddMore,
        binding.btnVidClearAll,
        binding.btnVidRemoveFile,
        binding.btnPlayerPlayPause,
        binding.btnPlayerReplay,
        binding.btnPlayerMute,
        binding.btnVidAutoReframe,
        binding.btnVidStabilize,
        binding.btnVidPiiRedact
    )
    interactiveControls.forEach { v ->
        ExpressiveMotion.applyTouchBounce(v)
    }

    // Floating Action Dock scroll-merging
    val thresholdPx = MotionSpec.DOCK_THRESHOLD_DP * binding.root.resources.displayMetrics.density
    var lastScrollY = 0

    binding.scrollVideoStudio.setOnScrollChangeListener { v, _, scrollY, _, _ ->
        val diff = Math.abs(scrollY - lastScrollY)
        if (diff < MotionSpec.SCROLL_DEADZONE_PX) return@setOnScrollChangeListener
        lastScrollY = scrollY

        val child = binding.scrollVideoStudio.getChildAt(0) ?: return@setOnScrollChangeListener
        val scrollBottom = scrollY + v.height
        val totalHeight = child.height
        val distanceToBottom = totalHeight - scrollBottom

        val progress = (1.0f - (distanceToBottom / thresholdPx)).coerceIn(0.0f, 1.0f)
        ExpressiveMotion.updateDockProgress(
            floatingDock = binding.cardFloatingActionDock,
            dockedActions = binding.btnVidExecute,
            progress = progress
        )
    }
    clear()
}

