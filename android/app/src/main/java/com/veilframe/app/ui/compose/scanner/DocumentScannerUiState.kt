package com.veilframe.app.ui.compose.scanner

import android.graphics.Bitmap
import android.widget.ImageView
import androidx.annotation.StringRes
import androidx.camera.view.PreviewView
import com.veilframe.app.R
import com.veilframe.app.ui.views.DocumentQuadOverlayView

enum class ScannerFilterOption(
    val id: String,
    val label: String,
    val preset: String = "None",
) {
    ORIGINAL("original", "Original"),
    CRISP("crisp", "Crisp"),
    SHARP_TEXT("sharp_text", "Sharp"),
    INK_SAVING("ink_saving", "Ink Saver"),
    ENHANCED("enhanced", "Enhanced"),
    BW("bw", "B&W"),
    GRAYSCALE("grayscale", "Grayscale"),
    RECEIPT("receipt", "Receipt"),
    ID_DOC("id_doc", "ID Doc"),
    WHITEBOARD("whiteboard", "Whiteboard"),
    SEPIA("sepia", "Sepia", "Sepia"),
    VINTAGE("vintage", "Vintage", "Vintage"),
    COOL("cool", "Cool", "Cool"),
    WARM("warm", "Warm", "Warm"),
}

enum class ScannerShutterState(val pending: Boolean) {
    UNBOUND(false),
    READY(false),
    SETTLING(true),
    CAPTURING(true),
    ADDING_PAGE(true),
    RETRY(false),
    RETRY_LIGHT(false);

    val retry: Boolean get() = this == RETRY || this == RETRY_LIGHT
    val canCapture: Boolean get() = this == READY || retry
}

enum class ScannerTrackingState(@StringRes val labelRes: Int) {
    SEARCHING(R.string.vf_ds_cam_align),
    TRACKING(R.string.vf_ds_cam_tracking),
    STABLE(R.string.vf_ds_cam_steady),
}

enum class ScannerFlashMode(@StringRes val labelRes: Int) {
    OFF(R.string.vf_ds_flash_off),
    AUTO(R.string.vf_ds_flash_auto),
    ON(R.string.vf_ds_flash_on),
    TORCH(R.string.vf_ds_flash_torch),
    ;

    fun next(): ScannerFlashMode = entries[(ordinal + 1) % entries.size]
}

enum class ScannerWmPosition(val id: String, val label: String) {
    BOTTOM_RIGHT("bottom-right", "Bottom right"),
    CENTER("center", "Center"),
    TOP_RIGHT("top-right", "Top right"),
    TOP_LEFT("top-left", "Top left"),
    BOTTOM_LEFT("bottom-left", "Bottom left"),
    ;

    companion object {
        fun fromValue(value: String): ScannerWmPosition =
            entries.firstOrNull { it.id.equals(value, ignoreCase = true) } ?: BOTTOM_RIGHT
    }
}

data class ScannerThumbnailUiItem(
    val sessionId: String,
    val pageId: String,
    val index: Int,
    val selected: Boolean,
    val renderedVersion: Long,
    val persistedVersion: Long,
    val cachedBitmap: Bitmap?,
    val path: String?,
)

data class FocusRingEvent(
    val id: Long,
    val xPx: Float,
    val yPx: Float,
)

data class DocumentScannerUiState(
    val isCameraOpen: Boolean = false,
    val documentTitle: String = "Scanned Document",
    val pageCount: Int = 0,
    val activePageIndex: Int = 0,
    val pageIndicator: String = "",
    val showingBefore: Boolean = false,
    val canMoveLeft: Boolean = false,
    val canMoveRight: Boolean = false,
    val rotationDegrees: Int = 0,
    val isBusy: Boolean = false,
    val isLoadingCrop: Boolean = false,
    val isSplittingSpread: Boolean = false,
    val thumbnails: List<ScannerThumbnailUiItem> = emptyList(),
    val filterOption: ScannerFilterOption = ScannerFilterOption.ORIGINAL,
    val exposureStops: Float = 0f,
    val contrast: Float = 1f,
    val saturation: Float = 1f,
    val warmth: Float = 0f,
    val sharpen: Float = 0f,
    val denoise: Float = 0f,
    val generalUnblurApplied: Boolean = false,
    val deepUnblurApplied: Boolean = false,
    val isDeepUnblurRunning: Boolean = false,
    val watermarkText: String = "",
    val watermarkPosition: ScannerWmPosition = ScannerWmPosition.BOTTOM_RIGHT,
    val watermarkSize: Float = 28f,
    val watermarkOpacity: Float = 60f,
    // Camera overlay state
    val shutterState: ScannerShutterState = ScannerShutterState.UNBOUND,
    val isFlashOn: Boolean = false,
    val flashMode: ScannerFlashMode = ScannerFlashMode.OFF,
    val autoScanEnabled: Boolean = false,
    val autoScanProgress: Float = 0f,
    val autoScanWaitingFocus: Boolean = false,
    val autoScanLatched: Boolean = false,
    val minZoomRatio: Float = 1f,
    val maxZoomRatio: Float = 4f,
    val zoomRatio: Float = 1f,
    val stabilizerState: ScannerTrackingState = ScannerTrackingState.SEARCHING,
    val focusRing: FocusRingEvent? = null,
)

class DocumentScannerCallbacks(
    val onBack: () -> Unit,
    val onRenameTitle: (String) -> Unit = {},
    val onExport: () -> Unit,
    val onOpenCamera: () -> Unit,
    val onImportPhotos: () -> Unit,
    val onAutoCrop: () -> Unit,
    val onSelectPage: (Int) -> Unit,
    val onMoveLeft: () -> Unit,
    val onMoveRight: () -> Unit,
    val onRotate: () -> Unit,
    val onRotateLeft: () -> Unit = {},
    val onSplitSpread: () -> Unit = {},
    val onApplyLookToAll: () -> Unit = {},
    val onOpenCropEditor: () -> Unit,
    val onResetCrop: () -> Unit,
    val onDuplicatePage: () -> Unit,
    val onDeletePage: () -> Unit,
    val onPreviewCompare: (Boolean) -> Unit,
    val onSelectFilter: (ScannerFilterOption) -> Unit,
    val onCommitAdjustments: (
        exposure: Float,
        contrast: Float,
        saturation: Float,
        warmth: Float,
        sharpen: Float,
        denoise: Float,
    ) -> Unit,
    val onWatermarkTextChange: (String) -> Unit,
    val onCommitWatermark: (
        text: String,
        position: ScannerWmPosition,
        size: Float,
        opacityPercent: Float,
    ) -> Unit,
    val onResetAdjustments: () -> Unit,
    val onToggleGeneralUnblur: () -> Unit = {},
    val onToggleDeepUnblur: () -> Unit = {},
    val onPreviewImageReady: (ImageView) -> Unit,
    // Camera callbacks
    val onCloseCamera: () -> Unit,
    val onToggleFlash: () -> Unit,
    val onCycleFlashMode: () -> Unit = onToggleFlash,
    val onToggleAutoScan: () -> Unit = {},
    val onFlipCamera: () -> Unit,
    val onShutter: () -> Unit,
    val onSetZoom: (Float) -> Unit,
    val onCameraPreviewReady: (PreviewView) -> Unit,
    val onQuadOverlayReady: (DocumentQuadOverlayView) -> Unit,
)
