package com.veilframe.app.media

import android.graphics.Bitmap

/**
 * Output format mode for video/animation pipelines.
 */
enum class VideoOutputMode {
    VIDEO,
    GIF;

    companion object {
        fun fromFormat(format: String): VideoOutputMode {
            return if (format.equals("gif", ignoreCase = true)) GIF else VIDEO
        }
    }
}

/**
 * Categorized audio handling mode for video processing.
 */
enum class AudioProcessingMode {
    KEEP,
    MUTE,
    ENCODE;
}

/**
 * Spatial anchor positions for text watermark overlays.
 */
enum class WatermarkPosition(val idString: String) {
    TOP_LEFT("top-left"),
    TOP_CENTER("top-center"),
    TOP_RIGHT("top-right"),
    CENTER_LEFT("center-left"),
    CENTER("center"),
    CENTER_RIGHT("center-right"),
    BOTTOM_LEFT("bottom-left"),
    BOTTOM_CENTER("bottom-center"),
    BOTTOM_RIGHT("bottom-right");

    companion object {
        fun fromId(id: String): WatermarkPosition {
            val clean = id.lowercase().replace("_", "-")
            return entries.firstOrNull { it.idString == clean } ?: BOTTOM_RIGHT
        }
    }
}

/**
 * Canonical configuration for rendering text watermark overlays.
 */
data class TextWatermarkConfig(
    val text: String,
    val fontSizeSp: Float = 24f,
    val colorArgb: Int = 0xFFFFFFFF.toInt(),
    val position: WatermarkPosition = WatermarkPosition.BOTTOM_RIGHT,
    val opacity: Float = 1.0f
)

/**
 * Audio handling modes for video processing.
 */
enum class AudioMode {
    KEEP,
    MUTE,
    COMPRESS_AAC_128K,
    VOICE_64K,
    HIGH_FIDELITY_256K;

    val processingMode: AudioProcessingMode
        get() = when (this) {
            MUTE -> AudioProcessingMode.MUTE
            KEEP -> AudioProcessingMode.KEEP
            else -> AudioProcessingMode.ENCODE
        }

    companion object {
        fun fromLabel(label: String): AudioMode {
            return when {
                label.contains("Mute", ignoreCase = true) || label.contains("Strip", ignoreCase = true) -> MUTE
                label.contains("256", ignoreCase = true) -> HIGH_FIDELITY_256K
                label.contains("128", ignoreCase = true) -> COMPRESS_AAC_128K
                label.contains("64", ignoreCase = true) -> VOICE_64K
                else -> KEEP
            }
        }
    }
}

/**
 * Live preview state for image editing.
 * Transformations are non-destructive and strictly rendered from the original source bitmap.
 */
data class ImageEditState(
    var cropAspect: String = "Free",
    var cropLeft: Float = 0f,
    var cropTop: Float = 0f,
    var cropRight: Float = 1f,
    var cropBottom: Float = 1f,
    var resizeScale: Int = 100,
    var resizeWidth: Int = 0,
    var resizeHeight: Int = 0,
    var keepAspect: Boolean = true,
    var rotationAngle: Float = 0f,
    var flipH: Boolean = false,
    var flipV: Boolean = false,
    var filter: String = "Default",
    var bgType: String = "Transparent",
    var watermarkText: String = "",
    var watermarkPosition: String = "bottom-right",
    var watermarkSize: Int = 32,
    var watermarkColor: String = "#FFFFFF",
    var watermarkOpacity: Float = 1.0f,
    var watermarkFont: String = "Sans-Serif",
    var stripExif: Boolean = true,
    var exifMake: String = "",
    var exifModel: String = "",
    var exifSoftware: String = "",
    var exifDateTime: String = "",
    var exifGps: String = "",
    var piiDetections: List<com.veilframe.app.privacy.PiiDetection> = emptyList(),
    var piiRedactionStyle: com.veilframe.app.privacy.PiiRedactionStyle = com.veilframe.app.privacy.PiiRedactionStyle.SOLID_BLACK,
    var blurScope: ImageBlurScope = ImageBlurScope.NONE,
    var blurType: ImageBlurType = ImageBlurType.GAUSSIAN,
    var blurRadius: Int = 25,
    var blurBrushMask: Bitmap? = null,
    var blurBgSubjectCutout: Bitmap? = null
) {
    fun isCropped(): Boolean {
        return (cropAspect != "Free" && cropAspect != "Original") ||
                (cropLeft > 0.001f || cropTop > 0.001f || cropRight < 0.999f || cropBottom < 0.999f)
    }

    fun hasEdits(): Boolean {
        return isCropped() ||
                (resizeScale != 100) ||
                (resizeWidth > 0 && resizeHeight > 0) ||
                (rotationAngle != 0f) ||
                flipH ||
                flipV ||
                (filter != "Default" && filter != "None") ||
                (bgType != "Transparent") ||
                watermarkText.isNotEmpty() ||
                (!stripExif) ||
                exifMake.isNotEmpty() ||
                exifModel.isNotEmpty() ||
                exifSoftware.isNotEmpty() ||
                exifDateTime.isNotEmpty() ||
                exifGps.isNotEmpty() ||
                piiDetections.isNotEmpty() ||
                (blurScope != ImageBlurScope.NONE)
    }

    fun reset() {
        cropAspect = "Free"
        cropLeft = 0f
        cropTop = 0f
        cropRight = 1f
        cropBottom = 1f
        resizeScale = 100
        resizeWidth = 0
        resizeHeight = 0
        keepAspect = true
        rotationAngle = 0f
        flipH = false
        flipV = false
        filter = "Default"
        bgType = "Transparent"
        watermarkText = ""
        watermarkPosition = "bottom-right"
        watermarkSize = 32
        watermarkColor = "#FFFFFF"
        watermarkOpacity = 1.0f
        watermarkFont = "Sans-Serif"
        stripExif = true
        exifMake = ""
        exifModel = ""
        exifSoftware = ""
        exifDateTime = ""
        exifGps = ""
        piiDetections = emptyList()
        piiRedactionStyle = com.veilframe.app.privacy.PiiRedactionStyle.SOLID_BLACK
        blurScope = ImageBlurScope.NONE
        blurType = ImageBlurType.GAUSSIAN
        blurRadius = 25
        blurBrushMask = null
        blurBgSubjectCutout = null
    }

    fun deepCopy(): ImageEditState {
        return this.copy(
            blurBrushMask = blurBrushMask?.let { Bitmap.createBitmap(it) },
            blurBgSubjectCutout = blurBgSubjectCutout?.let { Bitmap.createBitmap(it) }
        )
    }

    /** Returns a copy with blur disabled without cloning mask or subject-cutout bitmaps. */
    fun copyWithoutBlur(): ImageEditState {
        return this.copy(
            blurScope = ImageBlurScope.NONE,
            blurBrushMask = null,
            blurBgSubjectCutout = null,
        )
    }

    fun copyFrom(other: ImageEditState) {
        cropAspect = other.cropAspect
        cropLeft = other.cropLeft
        cropTop = other.cropTop
        cropRight = other.cropRight
        cropBottom = other.cropBottom
        resizeScale = other.resizeScale
        resizeWidth = other.resizeWidth
        resizeHeight = other.resizeHeight
        keepAspect = other.keepAspect
        rotationAngle = other.rotationAngle
        flipH = other.flipH
        flipV = other.flipV
        filter = other.filter
        bgType = other.bgType
        watermarkText = other.watermarkText
        watermarkPosition = other.watermarkPosition
        watermarkSize = other.watermarkSize
        watermarkColor = other.watermarkColor
        watermarkOpacity = other.watermarkOpacity
        watermarkFont = other.watermarkFont
        stripExif = other.stripExif
        exifMake = other.exifMake
        exifModel = other.exifModel
        exifSoftware = other.exifSoftware
        exifDateTime = other.exifDateTime
        exifGps = other.exifGps
        piiDetections = other.piiDetections
        piiRedactionStyle = other.piiRedactionStyle
        blurScope = other.blurScope
        blurType = other.blurType
        blurRadius = other.blurRadius
        blurBrushMask = other.blurBrushMask?.let { Bitmap.createBitmap(it) }
        blurBgSubjectCutout = other.blurBgSubjectCutout?.let { Bitmap.createBitmap(it) }
    }
}

enum class ImageBlurScope(val label: String) {
    NONE("None"),
    BACKGROUND("Background Blur"),
    FULL("Full Photo Blur"),
    BRUSH("Manual Brush Canvas")
}

enum class ImageBlurType(val label: String) {
    GAUSSIAN("Gaussian Blur"),
    BOX("Box Blur"),
    MOSAIC("Mosaic / Pixelate"),
    GLASS("Frosted Glass"),
    MOTION("Motion Blur"),
    BOKEH("Lens Bokeh"),
    SOLID("Blackout Fill"),
    PAINT("Artistic Paint"),
    WATER("Water Splash"),
    ZOOM("Zoom Radial")
}

/**
 * Output compression parameters for image encoding.
 */
data class ImageOutputConfig(
    var format: String = "JPG",
    var quality: Int = 85,
    var compressionMode: String = "percentage", // "percentage" or "target_size"
    var targetSizeKb: Int? = null,
    var targetSizeBytes: Long? = null,
    var outputFileName: String = "",
    /** Optional physical print density (36..1200 DPI). Null keeps encoder default. */
    var dpi: Int? = null,
)

/**
 * An external audio clip layered onto the Video Studio output timeline.
 * Coordinates [startOnVideoMs] are relative to the exported (trimmed) video start.
 */
data class AudioOverlayTrack(
    val id: String,
    val uriString: String,
    val stagedFilePath: String,
    val displayName: String,
    val durationMs: Long,
    val startOnVideoMs: Long = 0L,
    val clipStartMs: Long = 0L,
    val clipEndMs: Long = durationMs,
    val volume: Float = 1.0f,
    val muted: Boolean = false,
) {
    val clipDurationMs: Long
        get() = (clipEndMs - clipStartMs).coerceAtLeast(0L)

    val endOnVideoMs: Long
        get() = startOnVideoMs + clipDurationMs
}

/**
 * Live preview and edit state for video editing.
 */
data class VideoEditState(
    var trimStartMs: Long = 0L,
    var trimEndMs: Long = 0L,
    var durationMs: Long = 0L,
    var originalWidth: Int = 1920,
    var originalHeight: Int = 1080,
    var sourceHasAudio: Boolean = true,
    var scalePreset: String = "Original (No scaling)",
    var aspect: String = "Original",
    var speed: Float = 1.0f,
    var audioMode: AudioMode = AudioMode.KEEP,
    var audioVolume: Float = 1.0f,
    var audioChannels: String = "keep", // "keep", "stereo", "mono"
    var addedAudioTracks: List<AudioOverlayTrack> = emptyList(),
    var flipH: Boolean = false,
    var flipV: Boolean = false,
    var rotationAngle: Int = 0, // 0, 90, 180, 270
    var customCropPercent: Int = 0,
    var customCropSpec: CropSpec? = null,
    var fps: Int? = null,
    var colorProfile: String = "Original",
    var dynamicCropFilter: String? = null,
    var isStabilized: Boolean = false,
    var isStabilizationBaked: Boolean = false,
    var stabilizationMarginPercent: Int = 5,
    var eisConfig: VideoEisConfig = VideoEisConfig(),
    var isPiiBaked: Boolean = false,
    var piiRedactionFilter: String? = null,
    var piiRedactionSummary: String = ""
) {
    fun hasEdits(): Boolean {
        return (trimStartMs > 0L) ||
                (durationMs > 0L && trimEndMs < durationMs) ||
                (scalePreset != "Original (No scaling)" && scalePreset != "Original") ||
                (speed != 1.0f) ||
                (aspect != "Original") ||
                (colorProfile != "Original" && colorProfile != "None") ||
                (audioMode != AudioMode.KEEP) ||
                (audioVolume != 1.0f) ||
                (audioChannels != "keep") ||
                addedAudioTracks.isNotEmpty() ||
                flipH ||
                flipV ||
                (rotationAngle != 0) ||
                (customCropPercent > 0) ||
                (customCropSpec != null && !customCropSpec!!.isIdentity()) ||
                (fps != null) ||
                (!dynamicCropFilter.isNullOrBlank()) ||
                isStabilized ||
                isPiiBaked ||
                (!piiRedactionFilter.isNullOrBlank())
    }

    fun hasVideoTransforms(): Boolean {
        return (scalePreset != "Original (No scaling)" && scalePreset != "Original") ||
                (aspect != "Original") ||
                (speed != 1.0f) ||
                (colorProfile != "Original" && colorProfile != "None") ||
                flipH ||
                flipV ||
                (rotationAngle != 0) ||
                (customCropPercent > 0) ||
                (customCropSpec != null && !customCropSpec!!.isIdentity()) ||
                (fps != null && fps!! > 0) ||
                (!dynamicCropFilter.isNullOrBlank()) ||
                isStabilized ||
                isPiiBaked ||
                (!piiRedactionFilter.isNullOrBlank())
    }

    val trimmedDurationMs: Long
        get() = (trimEndMs - trimStartMs).coerceAtLeast(0L)

    val trimStartSeconds: Double
        get() = trimStartMs / 1000.0

    val trimmedDurationSeconds: Double
        get() = trimmedDurationMs / 1000.0

    fun reset(totalDurationMs: Long = 0L) {
        trimStartMs = 0L
        trimEndMs = totalDurationMs
        durationMs = totalDurationMs
        scalePreset = "Original (No scaling)"
        aspect = "Original"
        speed = 1.0f
        colorProfile = "Original"
        audioMode = AudioMode.KEEP
        audioVolume = 1.0f
        audioChannels = "keep"
        addedAudioTracks = emptyList()
        flipH = false
        flipV = false
        rotationAngle = 0
        customCropPercent = 0
        customCropSpec = null
        fps = null
        dynamicCropFilter = null
        isStabilized = false
        isStabilizationBaked = false
        stabilizationMarginPercent = 5
        eisConfig = VideoEisConfig()
        isPiiBaked = false
        piiRedactionFilter = null
        piiRedactionSummary = ""
    }

    fun copyFrom(other: VideoEditState) {
        trimStartMs = other.trimStartMs
        trimEndMs = other.trimEndMs
        durationMs = other.durationMs
        originalWidth = other.originalWidth
        originalHeight = other.originalHeight
        sourceHasAudio = other.sourceHasAudio
        scalePreset = other.scalePreset
        aspect = other.aspect
        speed = other.speed
        audioMode = other.audioMode
        audioVolume = other.audioVolume
        audioChannels = other.audioChannels
        addedAudioTracks = other.addedAudioTracks.map { it.copy() }
        flipH = other.flipH
        flipV = other.flipV
        rotationAngle = other.rotationAngle
        customCropPercent = other.customCropPercent
        customCropSpec = other.customCropSpec
        fps = other.fps
        colorProfile = other.colorProfile
        dynamicCropFilter = other.dynamicCropFilter
        isStabilized = other.isStabilized
        isStabilizationBaked = other.isStabilizationBaked
        stabilizationMarginPercent = other.stabilizationMarginPercent
        eisConfig = other.eisConfig
        isPiiBaked = other.isPiiBaked
        piiRedactionFilter = other.piiRedactionFilter
        piiRedactionSummary = other.piiRedactionSummary
    }
}

/**
 * Output compression parameters for video encoding.
 */
data class VideoOutputConfig(
    var format: String = "MP4",
    var codec: String = "H.264",
    var crf: Int = 28,
    var targetPreset: String = "Auto (Balanced CRF 28)",
    var targetMb: Float? = null,
    var compressionPreset: String = "slow", // "slow" (Max Quality, Smaller Size), "medium" (Balanced), "fast" (Quick Export)
    var audioCodec: String = "aac",
    var audioBitrateKbps: Int? = null,
    var outputMode: VideoOutputMode = VideoOutputMode.VIDEO,
    var outputFileName: String = "",
    var whatsappStatusResolution: com.veilframe.app.media.whatsapp.WhatsappStatusResolution = com.veilframe.app.media.whatsapp.WhatsappStatusResolution.HD_720P,
    var pixelFormat: String = "yuv420p"
)
