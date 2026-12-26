package com.veilframe.app.ui.compose.imagestudio

import android.graphics.Bitmap
import com.veilframe.app.media.ImageEditState
import com.veilframe.app.media.ImageOutputConfig

data class StudioThumbUi(
    val index: Int,
    val displayName: String,
    val previewBitmap: Bitmap?,
)

enum class ImageStudioTool {
    CROP,
    RESIZE,
    ROTATE,
    FILTER,
    BLUR,
    WATERMARK,
    EXIF,
    PII_REDACT,
}

data class ImageStudioUiState(
    val hasMedia: Boolean = false,
    val isLoading: Boolean = false,
    val loadingStatus: String = "",
    val isProcessing: Boolean = false,
    val processingStatus: String = "",
    val hasResult: Boolean = false,
    val totalCount: Int = 0,
    val currentIndex: Int = 0,
    val thumbnails: List<StudioThumbUi> = emptyList(),
    val currentFileName: String = "",
    val currentFileSpecs: String = "",
    val beforeSizeText: String = "",
    val afterSizeText: String = "",
    val comparisonRatioText: String = "",
    val actualStatsText: String? = null,
    val destinationName: String = "Default",
    val outputFilename: String = "",
    val format: String = "JPG",
    val disabledFormats: Set<String> = emptySet(),
    val isTargetSizeMode: Boolean = false,
    val quality: Int = 85,
    val qualityLabel: String = "Quality",
    val qualityReadout: String = "85%",
    val targetSizeKb: Int = 250,
    val outputDpi: Int? = null,
    val supportsDpiMetadata: Boolean = true,
    val previewScale: Float = 1f,
    val editSummaryItems: List<String> = emptyList(),
    val hasEdits: Boolean = false,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val executeLabel: String = "Compress",
    val streamConstraintNotice: String? = null,
)

data class ImageStudioCallbacks(
    val onBack: () -> Unit,
    val onPickImages: () -> Unit,
    val onAddMoreImages: () -> Unit,
    val onClearAll: () -> Unit,
    val onRemoveCurrent: () -> Unit,
    val onSelectIndex: (Int) -> Unit,
    val onPickDestination: () -> Unit,
    val onOpenTool: (ImageStudioTool) -> Unit,
    val onResetView: () -> Unit,
    val onUndo: () -> Unit = {},
    val onRedo: () -> Unit = {},
    val onResetEditsRequested: () -> Unit,
    val onSelectFormat: (String) -> Unit,
    val onSelectCompressionMode: (targetSize: Boolean) -> Unit,
    val onQualityChange: (Int) -> Unit,
    val onTargetSizeKbChange: (Int) -> Unit,
    val onDpiChange: (Int?) -> Unit = {},
    val onOutputFilenameChange: (String) -> Unit,
    val onExecuteOrCancel: () -> Unit,
    val onSaveResult: () -> Unit,
    val onShareResult: () -> Unit,
)

internal fun buildImageEditSummaryItems(state: ImageEditState): List<String> = buildList {
    if (state.isCropped() || (state.cropAspect != "Free" && state.cropAspect != "Original")) {
        add("Crop: ${state.cropAspect}")
    }
    val flipStr = when {
        state.flipH && state.flipV -> "Flip H+V"
        state.flipH -> "Flip H"
        state.flipV -> "Flip V"
        else -> null
    }
    if (state.rotationAngle != 0f || flipStr != null) {
        val parts = buildList {
            if (state.rotationAngle != 0f) add("Rotate ${state.rotationAngle.toInt()}°")
            if (flipStr != null) add(flipStr)
        }
        add(parts.joinToString(" · "))
    }
    if (state.watermarkText.isNotEmpty()) {
        add("Watermark: \"${state.watermarkText}\"")
    }
    if (state.resizeScale != 100 || state.resizeWidth > 0) {
        if (state.resizeWidth > 0 && state.resizeHeight > 0) {
            add("Resize: ${state.resizeWidth}×${state.resizeHeight} px")
        } else {
            add("Resize: ${state.resizeScale}%")
        }
    }
    if (state.filter != "Default" && state.filter != "None") {
        add("Filter: ${state.filter}")
    }
    if (state.bgType != "Transparent") {
        add("Backdrop: ${state.bgType}")
    }
    val hasExifEdits = !state.stripExif || state.exifMake.isNotEmpty() ||
        state.exifModel.isNotEmpty() || state.exifSoftware.isNotEmpty() ||
        state.exifDateTime.isNotEmpty() || state.exifGps.isNotEmpty()
    if (hasExifEdits) {
        add(if (state.stripExif) "EXIF: Scrubbed" else "EXIF: Custom metadata")
    }
    if (state.piiDetections.isNotEmpty()) {
        add("AI redact: ${state.piiDetections.size} (${state.piiRedactionStyle.label})")
    }
    if (state.blurScope != com.veilframe.app.media.ImageBlurScope.NONE) {
        val brush = if (state.blurScope == com.veilframe.app.media.ImageBlurScope.BRUSH) " · Brush mask" else ""
        add("Blur: ${state.blurScope.label} · ${state.blurType.label} (r=${state.blurRadius})$brush")
    }
}

internal val IMAGE_STUDIO_FORMATS = listOf("JPG", "PNG", "WEBP", "HEIF", "HEIC", "AVIF", "BMP", "TIFF", "GIF")
internal val IMAGE_TARGET_SIZE_PRESETS_KB = listOf(50, 100, 250, 500, 1000)

internal fun isQualityAdjustable(config: ImageOutputConfig): Boolean =
    !config.format.equals("PNG", ignoreCase = true) && config.compressionMode != "target_size"
