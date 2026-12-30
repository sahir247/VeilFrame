package com.veilframe.app.ui.compose.videostudio

import android.graphics.Bitmap
import com.veilframe.app.media.AudioMode
import com.veilframe.app.media.VideoEditState
import com.veilframe.app.media.VideoOutputConfig
import com.veilframe.app.media.VideoOutputMode
import com.veilframe.app.media.whatsapp.WhatsappStatusResolution

data class StudioVideoThumbUi(
    val index: Int,
    val displayName: String,
    val thumbnailBitmap: Bitmap?,
)

enum class VideoStudioTool {
    TRIM,
    SCALE,
    COLOR,
    SPEED,
    ASPECT,
    AUDIO,
    EXTRACT_AUDIO,
}

data class VideoStudioUiState(
    val hasMedia: Boolean = false,
    val isLoading: Boolean = false,
    val loadingStatus: String = "",
    val isProcessing: Boolean = false,
    val processingStatus: String = "",
    val hasResult: Boolean = false,
    val totalCount: Int = 0,
    val currentIndex: Int = 0,
    val thumbnails: List<StudioVideoThumbUi> = emptyList(),
    val currentFileName: String = "",
    val currentFileDetails: String = "",
    val beforeStatsText: String = "No video selected",
    val afterStatsText: String = "Select a video to calculate",
    val actualStatsText: String? = null,
    val destinationName: String = "Default",
    val outputFilename: String = "",
    val isBuffering: Boolean = false,
    val isPlaying: Boolean = false,
    val isMuted: Boolean = false,
    val positionMs: Long = 0L,
    val totalDurationMs: Long = 0L,
    val trimStartMs: Long = 0L,
    val trimEndMs: Long = 0L,
    val trimDurationLabel: String = "00:00.0",
    val speedBadgeText: String = "1.0×",
    val showThumbnailOverlay: Boolean = false,
    val previewAspectRatio: Float = 16f / 9f,
    val previewRotationDeg: Float = 0f,
    val previewFlipH: Boolean = false,
    val previewFlipV: Boolean = false,
    val previewCropFactor: Float = 1f,
    val previewCropSpec: com.veilframe.app.media.CropSpec? = null,
    val colorProfile: String = "Original",
    val format: String = "MP4",
    val isGifMode: Boolean = false,
    val targetPreset: String = "Auto (Balanced CRF 28)",
    val customTargetMbText: String = "",
    val whatsappResolution: WhatsappStatusResolution = WhatsappStatusResolution.HD_720P,
    val isWhatsappLocked: Boolean = false,
    val codec: String = "H.264",
    val crf: Int = 28,
    val compressionPreset: String = "slow",
    val pixelFormat: String = "yuv420p",
    val scalePreset: String = "Original (No scaling)",
    val audioMode: AudioMode = AudioMode.KEEP,
    val sourceHasAudio: Boolean = true,
    val addedAudioTrackCount: Int = 0,
    val reframeButtonLabel: String = "Smart AI Auto-Reframe",
    val reframeActive: Boolean = false,
    val stabilizeButtonLabel: String = "Stabilize Footage",
    val stabilizeActive: Boolean = false,
    val piiButtonLabel: String = "Auto-Redact PII (AI)",
    val piiActive: Boolean = false,
    val editSummaryItems: List<String> = emptyList(),
    val hasEdits: Boolean = false,
    val executeLabel: String = "Select video",
)

data class VideoStudioCallbacks(
    val onBack: () -> Unit,
    val onPickVideos: () -> Unit,
    val onAddMoreVideos: () -> Unit,
    val onClearAll: () -> Unit,
    val onRemoveCurrent: () -> Unit,
    val onSelectIndex: (Int) -> Unit,
    val onPickDestination: () -> Unit,
    val onTogglePlayPause: () -> Unit,
    val onReplay: () -> Unit,
    val onToggleMute: () -> Unit,
    val onScrubStarted: () -> Unit,
    val onScrubChanged: (Long) -> Unit,
    val onScrubFinished: (Long) -> Unit,
    val onOpenTool: (VideoStudioTool) -> Unit,
    val onAutoReframe: () -> Unit,
    val onStabilize: () -> Unit,
    val onPiiRedact: () -> Unit,
    val onResetEditsRequested: () -> Unit,
    val onSelectFormat: (String) -> Unit,
    val onSelectTargetPreset: (String) -> Unit,
    val onSelectWhatsappResolution: (WhatsappStatusResolution) -> Unit,
    val onCustomTargetMbChange: (String) -> Unit,
    val onSelectCodec: (String) -> Unit,
    val onCrfChange: (Int) -> Unit,
    val onSelectSpeedPreset: (String) -> Unit,
    val onSelectPixelFormat: (String) -> Unit,
    val onSelectResolution: (String) -> Unit,
    val onSelectAudioQuick: (mute: Boolean) -> Unit,
    val onOutputFilenameChange: (String) -> Unit,
    val onExecuteOrCancel: () -> Unit,
    val onSaveResult: () -> Unit,
    val onShareResult: () -> Unit,
)

internal val VIDEO_FORMATS = listOf("MP4", "MKV", "WebM", "GIF")

internal val VIDEO_TARGET_PRESETS = listOf(
    "Auto (Balanced CRF 28)",
    "WhatsApp Status",
    "Instagram Story",
    "TikTok (72 MB)",
    "YouTube Shorts",
    "Twitter / X",
    "Telegram HD",
    "Discord (25 MB)",
    "Discord Nitro (50 MB)",
    "Email Attachment (8 MB)",
    "Web Stream (10 MB)",
    "Custom",
)

internal val VIDEO_CODECS = listOf("H.264", "H.265", "VP9", "Stream Copy")
internal val VIDEO_SPEED_PRESETS = listOf("slow" to "Slow", "medium" to "Medium", "fast" to "Fast")
internal val VIDEO_PIXEL_FORMATS = listOf("yuv420p" to "YUV420p", "auto" to "Auto")
internal val VIDEO_SCALE_PRESETS = listOf(
    "Original (No scaling)",
    "1080p (Full HD)",
    "720p (HD)",
    "480p (SD Compact)",
    "360p (Ultra Small)",
)

internal fun shortPresetLabel(preset: String): String = when (preset) {
    "Auto (Balanced CRF 28)" -> "Auto CRF"
    "WhatsApp Status" -> "WhatsApp"
    "Instagram Story" -> "Instagram"
    "TikTok (72 MB)" -> "TikTok"
    "YouTube Shorts" -> "Shorts"
    "Twitter / X" -> "X / Twitter"
    "Telegram HD" -> "Telegram"
    "Discord (25 MB)" -> "Discord"
    "Discord Nitro (50 MB)" -> "Nitro"
    "Email Attachment (8 MB)" -> "Email"
    "Web Stream (10 MB)" -> "Web"
    else -> "Custom MB"
}

internal fun shortScaleLabel(preset: String): String = when (preset) {
    "1080p (Full HD)" -> "1080p"
    "720p (HD)" -> "720p"
    "480p (SD Compact)" -> "480p"
    "360p (Ultra Small)" -> "360p"
    else -> "Original"
}

internal fun buildVideoEditSummaryItems(
    editState: VideoEditState,
    outputConfig: VideoOutputConfig,
    formatDuration: (Long) -> String,
): List<String> = buildList {
    val hasTrim = editState.trimStartMs > 0L || (editState.durationMs > 0L && editState.trimEndMs < editState.durationMs)
    if (hasTrim) {
        add("Trim: ${formatDuration(editState.trimStartMs)} → ${formatDuration(editState.trimEndMs)} (${formatDuration(editState.trimmedDurationMs)})")
    }
    if (editState.scalePreset != "Original (No scaling)" && editState.scalePreset != "Original") {
        add("Resolution: ${editState.scalePreset}")
    }
    if (editState.aspect != "Original") {
        val cropSpec = editState.customCropSpec?.takeUnless { it.isIdentity() }
        val extra = when {
            cropSpec != null -> " (${(cropSpec.widthFraction * 100f).toInt()}%×${(cropSpec.heightFraction * 100f).toInt()}%)"
            editState.aspect == "Custom Crop" -> " (${editState.customCropPercent}%)"
            editState.aspect.startsWith("Smart Auto-Reframe") ->
                if (editState.dynamicCropFilter != null) " (AI trajectory)" else " (AI tracking)"
            else -> ""
        }
        add("Aspect: ${editState.aspect}$extra")
    }
    if (editState.rotationAngle != 0 || editState.flipH || editState.flipV) {
        val parts = buildList {
            if (editState.rotationAngle != 0) add("${editState.rotationAngle}°")
            if (editState.flipH) add("Flip H")
            if (editState.flipV) add("Flip V")
        }
        add("Orientation: ${parts.joinToString(", ")}")
    }
    if (editState.speed != 1.0f) {
        add("Speed: ${editState.speed}×")
    }
    if (editState.colorProfile != "Original" && editState.colorProfile.isNotEmpty()) {
        add("Color: ${editState.colorProfile}")
    }
    if (outputConfig.outputMode == VideoOutputMode.GIF) {
        add("Mode: GIF (audio removed)")
    } else {
        if (editState.audioMode != AudioMode.KEEP || editState.audioChannels != "keep" || editState.audioVolume != 1.0f) {
            val audioLabel = when (editState.audioMode) {
                AudioMode.MUTE -> if (editState.addedAudioTracks.isNotEmpty()) "Original muted" else "Muted"
                AudioMode.COMPRESS_AAC_128K -> "AAC 128k"
                AudioMode.VOICE_64K -> "Voice 64k"
                AudioMode.HIGH_FIDELITY_256K -> "AAC 256k"
                AudioMode.KEEP -> "Keep"
            }
            val extra = buildList {
                if (editState.audioChannels != "keep") add(editState.audioChannels)
                if (editState.audioVolume != 1.0f) add("${(editState.audioVolume * 100).toInt()}%")
            }
            val suffix = if (extra.isNotEmpty()) " (${extra.joinToString(", ")})" else ""
            add("Audio: $audioLabel$suffix")
        }
        if (editState.addedAudioTracks.isNotEmpty()) {
            val activeCount = editState.addedAudioTracks.count { !it.muted }
            add("Added audio: $activeCount/${editState.addedAudioTracks.size} track(s)")
        }
    }
    if (editState.isStabilized) {
        add("EIS: ${editState.eisConfig.shortSummary()}")
    }
    if (!editState.piiRedactionFilter.isNullOrBlank() || editState.isPiiBaked) {
        val baked = if (editState.isPiiBaked) " (preview updated)" else ""
        add("AI redact: ${editState.piiRedactionSummary.ifBlank { "Active" }}$baked")
    }
}
