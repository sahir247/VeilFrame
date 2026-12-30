package com.veilframe.app.ui.compose.rembg

import com.veilframe.app.media.BackgroundRemoverController
import com.veilframe.app.ui.compose.components.VfStatusTone
import com.veilframe.app.ui.views.BeforeAfterSplitView
import com.veilframe.app.ui.views.RefineBrushCanvasView

enum class RembgExportFormat { PNG, JPG }

enum class RembgCutoutAction {
    SAVE_AS_STICKER,
    COPY_IMAGE,
    SHARE_IMAGE,
    REPROCESS,
    EXPORT_ORIGINAL_RES,
}

data class BackgroundRemoverUiState(
    val hasSource: Boolean = false,
    val hasResult: Boolean = false,
    val isRefineMode: Boolean = false,
    val isProcessing: Boolean = false,
    val progressPercent: Int = 0,
    val progressMessage: String = "",
    val mode: BackgroundRemoverController.RembgMode = BackgroundRemoverController.RembgMode.HYBRID,
    val activeModelName: String = "Hybrid (Smart Auto)",
    val activeModelBadge: String = "Bundled Engine",
    val activeModelBadgeTone: VfStatusTone = VfStatusTone.INFO,
    val trimTransparent: Boolean = false,
    val backdropMode: BeforeAfterSplitView.BackgroundMode = BeforeAfterSplitView.BackgroundMode.TRANSPARENT_CHECKERBOARD,
    val exportFormat: RembgExportFormat = RembgExportFormat.PNG,
    val saveState: BackgroundRemoverController.SaveCutoutState = BackgroundRemoverController.SaveCutoutState.IDLE,
    val splitFraction: Float = 0.5f,
    val hasOriginalMatte: Boolean = false,
    val canExportOriginalRes: Boolean = false,
    val originalWidth: Int = 0,
    val originalHeight: Int = 0,
    val standardWidth: Int = 0,
    val standardHeight: Int = 0,
    val brushMode: RefineBrushCanvasView.BrushMode = RefineBrushCanvasView.BrushMode.ERASE,
    val brushRadiusPx: Float = 30f,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val errorText: String? = null,
)

data class BackgroundRemoverCallbacks(
    val onBack: () -> Unit,
    val onOpenModelManager: () -> Unit,
    val onOpenModelInfo: () -> Unit,
    val onPickImage: () -> Unit,
    val onSelectMode: (BackgroundRemoverController.RembgMode) -> Unit,
    val onToggleTrim: (Boolean) -> Unit,
    val onSelectBackdrop: (BeforeAfterSplitView.BackgroundMode) -> Unit,
    val onSelectExportFormat: (RembgExportFormat) -> Unit,
    val onExecuteRemoval: () -> Unit,
    val onEnterRefine: () -> Unit,
    val onSave: () -> Unit,
    val onMenuAction: (RembgCutoutAction) -> Unit,
    val onSetSplitFraction: (Float) -> Unit,
    val onResetSplitZoom: () -> Unit,
    val onSelectBrushMode: (RefineBrushCanvasView.BrushMode) -> Unit,
    val onBrushRadiusChange: (Float) -> Unit,
    val onBrushPreviewFinished: () -> Unit,
    val onRefineUndo: () -> Unit,
    val onRefineRedo: () -> Unit,
    val onRefineResetZoom: () -> Unit,
    val onRefineCancel: () -> Unit,
    val onRefineApply: () -> Unit,
    val onAttachSplitView: (BeforeAfterSplitView) -> Unit,
    val onAttachRefineCanvas: (RefineBrushCanvasView) -> Unit,
)

data class RembgModelRowUi(
    val modelId: String,
    val displayName: String,
    val description: String,
    val sizeMbFormatted: String,
    val isBundled: Boolean,
    val isReady: Boolean,
    val isActive: Boolean,
    val isDownloading: Boolean,
    val isVerifying: Boolean,
    val progressPercent: Int,
)
