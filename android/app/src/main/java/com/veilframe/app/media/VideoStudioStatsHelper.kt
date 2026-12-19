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


internal fun VideoStudioController.refreshStatsInternal() {
    if (selectedMediaList.isEmpty() || currentItem == null) {
        binding.tvVidBeforeStats.text = "No video selected"
        binding.tvVidAfterStats.text = "Select a video to calculate"
        updateEditSummaryInternal()
        return
    }

    val item = currentItem!!
    val durationSec = (editState.trimmedDurationSeconds / editState.speed).coerceAtLeast(0.1)

    val estBytes = when (outputConfig.targetPreset) {
        "WhatsApp Status", "WhatsApp (16 MB)" -> {
            val audioKbps = if (editState.audioMode == AudioMode.MUTE) 0 else 128
            val effKbps = com.veilframe.app.media.whatsapp.WhatsappStatusRateControl.effectiveMaxRate(
                outputConfig.whatsappStatusResolution,
                durationSec,
                audioKbps
            )
            val totalKbps = (effKbps * 0.85).toInt() + audioKbps
            val rawEst = ((totalKbps * 1024L / 8L) * durationSec).toLong()
            minOf(rawEst, com.veilframe.app.media.whatsapp.WhatsappStatusRateControl.WHATSAPP_STATUS_SIZE_CEILING_BYTES)
        }
        "Instagram Story" -> {
            val maxAllowedBytes = (49.0 * 1024 * 1024).toLong()
            val normalEst = calculateEstimatedBytes(durationSec)
            minOf(normalEst, maxAllowedBytes)
        }
        "TikTok (72 MB)" -> {
            val maxAllowedBytes = (70.5 * 1024 * 1024).toLong()
            val normalEst = calculateEstimatedBytes(durationSec)
            minOf(normalEst, maxAllowedBytes)
        }
        "YouTube Shorts" -> {
            val maxAllowedBytes = (98.0 * 1024 * 1024).toLong()
            val normalEst = calculateEstimatedBytes(durationSec)
            minOf(normalEst, maxAllowedBytes)
        }
        "Twitter / X" -> {
            val maxAllowedBytes = (118.0 * 1024 * 1024).toLong()
            val normalEst = calculateEstimatedBytes(durationSec)
            minOf(normalEst, maxAllowedBytes)
        }
        "Telegram HD" -> {
            val maxAllowedBytes = (196.0 * 1024 * 1024).toLong()
            val normalEst = calculateEstimatedBytes(durationSec)
            minOf(normalEst, maxAllowedBytes)
        }
        "Discord (25 MB)" -> {
            val maxAllowedBytes = (24.5 * 1024 * 1024).toLong()
            val normalEst = calculateEstimatedBytes(durationSec)
            minOf(normalEst, maxAllowedBytes)
        }
        "Discord Nitro (50 MB)" -> {
            val maxAllowedBytes = (49.0 * 1024 * 1024).toLong()
            val normalEst = calculateEstimatedBytes(durationSec)
            minOf(normalEst, maxAllowedBytes)
        }
        "Email Attachment (8 MB)" -> {
            val maxAllowedBytes = (7.8 * 1024 * 1024).toLong()
            val normalEst = calculateEstimatedBytes(durationSec)
            minOf(normalEst, maxAllowedBytes)
        }
        "Web Stream (10 MB)" -> {
            val maxAllowedBytes = (9.8 * 1024 * 1024).toLong()
            val normalEst = calculateEstimatedBytes(durationSec)
            minOf(normalEst, maxAllowedBytes)
        }
        else -> {
            if (outputConfig.targetMb != null) {
                val maxAllowedBytes = (outputConfig.targetMb!! * 0.95f * 1024 * 1024).toLong()
                val normalEst = calculateEstimatedBytes(durationSec)
                minOf(normalEst, maxAllowedBytes)
            } else {
                calculateEstimatedBytes(durationSec)
            }
        }
    }

    val formatDesc = if (outputConfig.outputMode == VideoOutputMode.GIF) "GIF (Animated)" else outputConfig.format
    binding.tvVidBeforeStats.text = "${formatBytes(item.originalBytes)} • ${formatDuration(item.durationMs)} • ${item.width}x${item.height}"
    binding.tvVidAfterStats.text = "~${formatBytes(estBytes)} • ${formatDuration(editState.trimmedDurationMs)} • $formatDesc"
    updateEditSummaryInternal()
}

internal fun VideoStudioController.calculateEstimatedBytes(durationSec: Double): Long {
    return if (outputConfig.outputMode == VideoOutputMode.GIF) {
        val gifFps = (editState.fps ?: 15).coerceIn(5, 30)
        val (w, h) = when (editState.scalePreset) {
            "1080p (Full HD)" -> 1920 to 1080
            "720p (HD)" -> 1280 to 720
            "480p (SD Compact)" -> 854 to 480
            "360p (Ultra Small)" -> 640 to 360
            else -> {
                val ow = editState.originalWidth.takeIf { it > 0 } ?: (currentItem?.width ?: 640)
                val oh = editState.originalHeight.takeIf { it > 0 } ?: (currentItem?.height ?: 360)
                ow to oh
            }
        }
        val frameCount = (durationSec * gifFps).toLong().coerceAtLeast(1)
        val bytesPerFrame = (w * h * 0.15).toLong().coerceAtLeast(1024)
        frameCount * bytesPerFrame
    } else if (outputConfig.codec == "Stream Copy" && !editState.hasVideoTransforms()) {
        val origDur = currentItem?.durationMs ?: 0L
        if (origDur > 0 && originalBytes > 0) {
            ((originalBytes.toDouble() * (editState.trimmedDurationMs.toDouble() / origDur.toDouble()))).toLong()
        } else originalBytes
    } else {
        val baseKbps = when (editState.scalePreset) {
            "1080p (Full HD)" -> 3800
            "720p (HD)" -> 2000
            "480p (SD Compact)" -> 1000
            "360p (Ultra Small)" -> 550
            else -> {
                val ow = editState.originalWidth.takeIf { it > 0 } ?: (currentItem?.width ?: 1280)
                val oh = editState.originalHeight.takeIf { it > 0 } ?: (currentItem?.height ?: 720)
                val pixels = ow * oh
                when {
                    pixels >= 1920 * 1080 -> 3800
                    pixels >= 1280 * 720 -> 2000
                    pixels >= 854 * 480 -> 1000
                    else -> 600
                }
            }
        }
        val crfFactor = Math.pow(0.89, (outputConfig.crf - 23).toDouble())
        val codecFactor = when (outputConfig.codec) {
            "H.265" -> 0.58
            "VP9" -> 0.68
            else -> 1.0
        }
        val speedPresetFactor = when (outputConfig.compressionPreset) {
            "slow" -> 0.82
            "medium" -> 1.0
            "fast" -> 1.25
            else -> 0.82
        }
        val videoKbps = (baseKbps * crfFactor * codecFactor * speedPresetFactor).coerceIn(120.0, 15000.0)
        val audioKbps = when (editState.audioMode) {
            AudioMode.MUTE -> 0
            AudioMode.VOICE_64K -> 64
            AudioMode.HIGH_FIDELITY_256K -> 256
            else -> 128
        }
        val totalKbps = videoKbps + audioKbps
        val totalBytes = ((totalKbps * 1000 / 8) * durationSec).toLong().coerceAtLeast(1024L)
        totalBytes
    }
}

internal fun VideoStudioController.updateEditSummaryInternal() {
    if (selectedMediaList.isEmpty() || currentItem == null) {
        binding.tvVidSummaryEmpty.visibility = View.VISIBLE
        binding.layoutVidSummaryDetails.visibility = View.GONE
        syncFloatingDockState()
        return
    }

    val hasEdits = editState.hasEdits() || outputConfig.outputMode == VideoOutputMode.GIF || outputConfig.targetPreset == "WhatsApp Status"
    if (!hasEdits) {
        binding.tvVidSummaryEmpty.visibility = View.VISIBLE
        binding.layoutVidSummaryDetails.visibility = View.GONE
    } else {
        binding.tvVidSummaryEmpty.visibility = View.GONE
        binding.layoutVidSummaryDetails.visibility = View.VISIBLE

        val hasTrim = editState.trimStartMs > 0L || (editState.durationMs > 0L && editState.trimEndMs < editState.durationMs)
        if (hasTrim) {
            binding.tvVidSummaryTrim.visibility = View.VISIBLE
            binding.tvVidSummaryTrim.text = "• Trim: ${formatDuration(editState.trimStartMs)} → ${formatDuration(editState.trimEndMs)} (${formatDuration(editState.trimmedDurationMs)})"
        } else {
            binding.tvVidSummaryTrim.visibility = View.GONE
        }

        if (editState.scalePreset != "Original (No scaling)" && editState.scalePreset != "Original") {
            binding.tvVidSummaryScale.visibility = View.VISIBLE
            binding.tvVidSummaryScale.text = "• Resolution: ${editState.scalePreset}"
        } else {
            binding.tvVidSummaryScale.visibility = View.GONE
        }

        if (editState.aspect != "Original") {
            binding.tvVidSummaryAspect.visibility = View.VISIBLE
            val cropInfo = when {
                editState.aspect == "Custom Crop" -> " (${editState.customCropPercent}%)"
                editState.aspect.startsWith("Smart Auto-Reframe") ->
                    if (editState.dynamicCropFilter != null) " (Dynamic AI Trajectory)" else " (AI Tracking)"
                else -> ""
            }
            binding.tvVidSummaryAspect.text = "• Aspect: ${editState.aspect}$cropInfo"
        } else {
            binding.tvVidSummaryAspect.visibility = View.GONE
        }

        if (editState.rotationAngle != 0 || editState.flipH || editState.flipV) {
            val rotParts = mutableListOf<String>()
            if (editState.rotationAngle != 0) rotParts.add("${editState.rotationAngle}°")
            if (editState.flipH) rotParts.add("Flip H")
            if (editState.flipV) rotParts.add("Flip V")
            binding.tvVidSummarySpeed.visibility = View.VISIBLE
            binding.tvVidSummarySpeed.text = "• Orientation: ${rotParts.joinToString(", ")}"
        } else if (editState.speed != 1.0f) {
            binding.tvVidSummarySpeed.visibility = View.VISIBLE
            binding.tvVidSummarySpeed.text = "• Speed: ${editState.speed}×"
        } else {
            binding.tvVidSummarySpeed.visibility = View.GONE
        }

        if (editState.colorProfile != "Original" && editState.colorProfile.isNotEmpty()) {
            binding.tvVidSummaryColor.visibility = View.VISIBLE
            binding.tvVidSummaryColor.text = "• Colour: ${editState.colorProfile}"
        } else {
            binding.tvVidSummaryColor.visibility = View.GONE
        }

        if (outputConfig.outputMode == VideoOutputMode.GIF) {
            binding.tvVidSummaryAudio.visibility = View.VISIBLE
            binding.tvVidSummaryAudio.text = "• Mode: GIF Animation (Audio removed)"
        } else if (editState.audioMode != AudioMode.KEEP) {
            binding.tvVidSummaryAudio.visibility = View.VISIBLE
            binding.tvVidSummaryAudio.text = "• Audio: ${editState.audioMode}"
        } else {
            binding.tvVidSummaryAudio.visibility = View.GONE
        }

        if (editState.isStabilized) {
            binding.tvVidSummaryStabilization.visibility = View.VISIBLE
            binding.tvVidSummaryStabilization.text = "• Stabilization: 2-Pass EIS (${editState.eisConfig.shortSummary()})"
        } else {
            binding.tvVidSummaryStabilization.visibility = View.GONE
        }

        if (!editState.piiRedactionFilter.isNullOrBlank() || editState.isPiiBaked) {
            binding.tvVidSummaryPii.visibility = View.VISIBLE
            val bakedTag = if (editState.isPiiBaked) " (Preview Updated)" else ""
            binding.tvVidSummaryPii.text = "• AI PII Redact: ${editState.piiRedactionSummary.ifBlank { "Active" }}$bakedTag"
        } else {
            binding.tvVidSummaryPii.visibility = View.GONE
        }
    }
    syncFloatingDockState()
}

internal fun VideoStudioController.resetEditsInternal() {
    val totalDur = editState.durationMs
    editState.reset(totalDur)
    outputConfig.crf = 28
    outputConfig.targetPreset = "Auto (Balanced CRF 28)"
    outputConfig.format = "MP4"
    outputConfig.outputMode = VideoOutputMode.VIDEO
    outputConfig.codec = "H.264"
    outputConfig.compressionPreset = "slow"

    val durSec = (totalDur / 1000.0).toFloat().coerceAtLeast(1f)
    updateSliderSafely(binding.playerScrubber, 0f, durSec, 0f)
    binding.tvPlayerPosition.text = "00:00.0"
    binding.tvPlayerTotalDuration.text = formatDuration(totalDur)
    binding.tvVidTrimDurationLabel.text = "Trimmed: ${formatDuration(totalDur)}"

    binding.sliderVidQuality.value = 28f
    binding.tvVidQualityValue.text = "CRF 28"
    binding.chipVidPresetAuto.isChecked = true
    binding.tilVidCustomTargetMb.visibility = View.GONE
    binding.chipVidResOriginal.isChecked = true
    binding.chipVidAudioKeep.isChecked = true
    binding.chipVidMp4.isChecked = true
    binding.chipVidCodecH264.isChecked = true
    binding.chipVidSpeedSlow.isChecked = true
    binding.tvPlayerSpeedBadge.text = "1.0×"

    playerController.setSpeed(1.0f)
    playerController.setMute(false)
    playerController.setTrimBounds(0L, totalDur)

    applyColorProfile("Original")
    updateUiForOutputMode()
    updateOutputFilenameExtension()
    updateReframeButtonState()
    updateStabilizeButtonState()
    updatePiiButtonState()
    applyAspectRatioPreview()
    refreshStatsInternal()
    updateEditSummaryInternal()
    Toast.makeText(activity, "Video trim and compression parameters reset to original", Toast.LENGTH_SHORT).show()
}

