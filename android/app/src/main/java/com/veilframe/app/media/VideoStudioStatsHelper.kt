package com.veilframe.app.media

import android.widget.Toast
import com.veilframe.app.media.whatsapp.WhatsappStatusRateControl

internal fun VideoStudioController.refreshStatsInternal() {
    val item = currentItem
    if (selectedMediaList.isEmpty() || item == null) {
        beforeStatsCache = "No video selected"
        afterStatsCache = "Select a video to calculate"
        syncUiState()
        return
    }

    val durationSec = (editState.trimmedDurationSeconds / editState.speed).coerceAtLeast(0.1)

    val hasActiveAddedAudio = editState.addedAudioTracks.any { !it.muted }
    val estBytes = when (outputConfig.targetPreset) {
        "WhatsApp Status", "WhatsApp (16 MB)" -> {
            val audioKbps = if (editState.audioMode == AudioMode.MUTE && !hasActiveAddedAudio) 0 else 128
            val effKbps = WhatsappStatusRateControl.effectiveMaxRate(
                resolution = outputConfig.whatsappStatusResolution,
                durationSec = durationSec,
                audioKbps = audioKbps,
                strictPassthrough = true,
            )
            val totalKbps = (effKbps * 0.85).toInt() + audioKbps
            val rawEst = ((totalKbps * 1000L / 8L) * durationSec).toLong()
            minOf(rawEst, WhatsappStatusRateControl.sizeCeilingBytes(true))
        }
        "Instagram Story" -> minOf(calculateEstimatedBytes(durationSec), (49.0 * 1024 * 1024).toLong())
        "TikTok (72 MB)" -> minOf(calculateEstimatedBytes(durationSec), (70.5 * 1024 * 1024).toLong())
        "YouTube Shorts" -> minOf(calculateEstimatedBytes(durationSec), (98.0 * 1024 * 1024).toLong())
        "Twitter / X" -> minOf(calculateEstimatedBytes(durationSec), (118.0 * 1024 * 1024).toLong())
        "Telegram HD" -> minOf(calculateEstimatedBytes(durationSec), (196.0 * 1024 * 1024).toLong())
        "Discord (25 MB)" -> minOf(calculateEstimatedBytes(durationSec), (24.5 * 1024 * 1024).toLong())
        "Discord Nitro (50 MB)" -> minOf(calculateEstimatedBytes(durationSec), (49.0 * 1024 * 1024).toLong())
        "Email Attachment (8 MB)" -> minOf(calculateEstimatedBytes(durationSec), (7.8 * 1024 * 1024).toLong())
        "Web Stream (10 MB)" -> minOf(calculateEstimatedBytes(durationSec), (9.8 * 1024 * 1024).toLong())
        else -> {
            val targetMb = outputConfig.targetMb
            if (targetMb != null) {
                minOf(calculateEstimatedBytes(durationSec), (targetMb * 0.95f * 1024 * 1024).toLong())
            } else {
                calculateEstimatedBytes(durationSec)
            }
        }
    }

    val formatDesc = if (outputConfig.outputMode == VideoOutputMode.GIF) "GIF (Animated)" else outputConfig.format
    beforeStatsCache = "${formatBytes(item.originalBytes)} • ${formatDuration(item.durationMs)} • ${item.width}×${item.height}"
    afterStatsCache = "~${formatBytes(estBytes)} • ${formatDuration(editState.trimmedDurationMs)} • $formatDesc"
    syncUiState()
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
    } else if (outputConfig.codec == "Stream Copy" && !editState.hasVideoTransforms() && editState.addedAudioTracks.isEmpty()) {
        val origDur = currentItem?.durationMs ?: 0L
        if (origDur > 0 && originalBytes > 0) {
            (originalBytes.toDouble() * (editState.trimmedDurationMs.toDouble() / origDur.toDouble())).toLong()
        } else originalBytes
    } else {
        val ow = editState.originalWidth.takeIf { it > 0 } ?: (currentItem?.width ?: 1280)
        val oh = editState.originalHeight.takeIf { it > 0 } ?: (currentItem?.height ?: 720)
        val srcPixels = (ow.toLong() * oh.toLong()).coerceAtLeast(1L)
        val (tw, th) = when (editState.scalePreset) {
            "1080p (Full HD)" -> 1920 to 1080
            "720p (HD)" -> 1280 to 720
            "480p (SD Compact)" -> 854 to 480
            "360p (Ultra Small)" -> 640 to 360
            else -> ow to oh
        }
        val targetPixels = (tw.toLong() * th.toLong()).coerceAtLeast(1L)
        val resFallbackKbps = when {
            targetPixels >= 1920L * 1080L -> 3800.0
            targetPixels >= 1280L * 720L -> 2000.0
            targetPixels >= 854L * 480L -> 1000.0
            else -> 600.0
        }
        val origDurSec = (currentItem?.durationMs ?: 0L) / 1000.0
        val sourceTotalKbps = if (origDurSec > 0.2 && originalBytes > 0L) {
            (originalBytes * 8.0) / 1000.0 / origDurSec
        } else 0.0
        val baseKbps = if (sourceTotalKbps > 150.0) {
            // Anchor to actual source video bitrate scaled by pixel ratio (subtract ~128 kbps audio).
            val srcVideoKbps = (sourceTotalKbps - 128.0).coerceAtLeast(120.0)
            val pixelScale = Math.pow(targetPixels.toDouble() / srcPixels.toDouble(), 0.78)
            minOf(resFallbackKbps * 2.2, srcVideoKbps * pixelScale)
        } else {
            resFallbackKbps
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
        val videoKbps = (baseKbps * crfFactor * codecFactor * speedPresetFactor).coerceIn(120.0, 25000.0)
        val hasActiveAddedAudio = editState.addedAudioTracks.any { !it.muted }
        val audioKbps = when {
            editState.audioMode == AudioMode.MUTE && !hasActiveAddedAudio -> 0
            editState.audioMode == AudioMode.VOICE_64K -> 64
            editState.audioMode == AudioMode.HIGH_FIDELITY_256K -> 256
            else -> 128
        }
        ((videoKbps + audioKbps) * 1000 / 8 * durationSec).toLong().coerceAtLeast(1024L)
    }
}

internal fun VideoStudioController.resetEditsInternal() {
    val totalDur = editState.durationMs
    editState.reset(totalDur)
    outputConfig.crf = 28
    outputConfig.targetPreset = "Auto (Balanced CRF 28)"
    outputConfig.targetMb = null
    outputConfig.format = "MP4"
    outputConfig.outputMode = VideoOutputMode.VIDEO
    outputConfig.codec = "H.264"
    outputConfig.compressionPreset = "slow"
    customTargetMbText = ""
    activeColorPreviewOverride = null

    playerController.setSpeed(1.0f)
    playerController.setMute(false)
    playerController.setTrimBounds(0L, totalDur)
    uiState = uiState.copy(positionMs = 0L)

    updateUiForOutputMode()
    updateOutputFilenameExtension()
    applyAspectRatioPreview()
    refreshStatsInternal()
    retireUnreferencedAudioFiles()
    Toast.makeText(activity, "Video trim and compression parameters reset to original", Toast.LENGTH_SHORT).show()
}
