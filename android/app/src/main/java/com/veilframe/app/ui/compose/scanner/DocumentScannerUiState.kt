package com.veilframe.app.ui.compose.scanner

import android.graphics.Bitmap
import android.widget.ImageView
import androidx.camera.view.PreviewView
import com.veilframe.app.cv.document.DocumentScanner
import com.veilframe.app.cv.document.QuadStabilizer
import com.veilframe.app.ui.views.DocumentQuadOverlayView

enum class ScannerFilterOption(
    val id: String,
    val label: String,
    val mode: DocumentScanner.DocumentMode,
    val preset: String = "None",
) {
    ORIGINAL("original", "Original", DocumentScanner.DocumentMode.ORIGINAL),
    ENHANCED("enhanced", "Enhanced", DocumentScanner.DocumentMode.ENHANCED),
    BW("bw", "B&W", DocumentScanner.DocumentMode.BLACK_AND_WHITE),
    GRAYSCALE("grayscale", "Grayscale", DocumentScanner.DocumentMode.GRAYSCALE),
    RECEIPT("receipt", "Receipt", DocumentScanner.DocumentMode.RECEIPT),
    ID_DOC("id_doc", "ID Doc", DocumentScanner.DocumentMode.ID_DOCUMENT),
    SEPIA("sepia", "Sepia", DocumentScanner.DocumentMode.ORIGINAL, "Sepia"),
    VINTAGE("vintage", "Vintage", DocumentScanner.DocumentMode.ORIGINAL, "Vintage"),
    COOL("cool", "Cool", DocumentScanner.DocumentMode.ORIGINAL, "Cool"),
    WARM("warm", "Warm", DocumentScanner.DocumentMode.ORIGINAL, "Warm"),
    ;

    companion object {
        fun fromPage(mode: DocumentScanner.DocumentMode, preset: String): ScannerFilterOption = when (preset) {
            "Sepia" -> SEPIA
            "Vintage" -> VINTAGE
            "Cool" -> COOL
            "Warm" -> WARM
            else -> when (mode) {
                DocumentScanner.DocumentMode.ORIGINAL -> ORIGINAL
                DocumentScanner.DocumentMode.BLACK_AND_WHITE -> BW
                DocumentScanner.DocumentMode.GRAYSCALE -> GRAYSCALE
                DocumentScanner.DocumentMode.RECEIPT -> RECEIPT
                DocumentScanner.DocumentMode.ID_DOCUMENT -> ID_DOC
                else -> ENHANCED
            }
        }
    }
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
    val pageCount: Int = 0,
    val activePageIndex: Int = 0,
    val pageIndicator: String = "",
    val showingBefore: Boolean = false,
    val canMoveLeft: Boolean = false,
    val canMoveRight: Boolean = false,
    val isBusy: Boolean = false,
    val thumbnails: List<ScannerThumbnailUiItem> = emptyList(),
    val filterOption: ScannerFilterOption = ScannerFilterOption.ENHANCED,
    val exposureStops: Float = 0f,
    val contrast: Float = 1f,
    val saturation: Float = 1f,
    val warmth: Float = 0f,
    val sharpen: Float = 0f,
    val denoise: Float = 0f,
    val watermarkText: String = "",
    val watermarkPosition: ScannerWmPosition = ScannerWmPosition.BOTTOM_RIGHT,
    val watermarkSize: Float = 28f,
    val watermarkOpacity: Float = 60f,
    // Camera overlay state
    val shutterEnabled: Boolean = false,
    val isFlashOn: Boolean = false,
    val zoomRatio: Float = 1f,
    val stabilizerState: QuadStabilizer.State = QuadStabilizer.State.SEARCHING,
    val cameraStatusText: String = "Align document inside frame",
    val focusRing: FocusRingEvent? = null,
)

class DocumentScannerCallbacks(
    val onBack: () -> Unit,
    val onExport: () -> Unit,
    val onOpenCamera: () -> Unit,
    val onImportPhotos: () -> Unit,
    val onAutoCrop: () -> Unit,
    val onSelectPage: (Int) -> Unit,
    val onMoveLeft: () -> Unit,
    val onMoveRight: () -> Unit,
    val onRotate: () -> Unit,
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
    val onPreviewImageReady: (ImageView) -> Unit,
    // Camera callbacks
    val onCloseCamera: () -> Unit,
    val onToggleFlash: () -> Unit,
    val onFlipCamera: () -> Unit,
    val onShutter: () -> Unit,
    val onSetZoom: (Float) -> Unit,
    val onCameraPreviewReady: (PreviewView) -> Unit,
    val onQuadOverlayReady: (DocumentQuadOverlayView) -> Unit,
)
