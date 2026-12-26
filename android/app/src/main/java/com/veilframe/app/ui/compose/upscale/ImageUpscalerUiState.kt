package com.veilframe.app.ui.compose.upscale

import com.veilframe.app.ui.compose.components.VfStatusTone
import com.veilframe.app.upscale.model.UpscaleModel
import com.veilframe.app.upscale.preset.UpscalePreset

data class ImageUpscalerUiState(
    val hasImage: Boolean = false,
    val isLoadingImage: Boolean = false,
    val hasResult: Boolean = false,
    val isProcessing: Boolean = false,
    val isCancelling: Boolean = false,
    val isSharing: Boolean = false,
    val isBenchmarking: Boolean = false,
    val badgeText: String = "Original",
    val badgeTone: VfStatusTone = VfStatusTone.INFO,
    val sourceInfo: String = "",
    val supportedScales: List<Int> = listOf(2, 3, 4),
    val targetScale: Int = 2,
    val targetDimensionsText: String = "",
    val progressIndeterminate: Boolean = true,
    val progressPercent: Int = 0,
    val progressStatus: String = "",
    val resultDetailsText: String = "",
    val presets: List<UpscalePreset> = emptyList(),
    val activePresetId: String = "",
    val activePresetDescription: String = "",
    val modelNameDisplay: String = "",
    val modelInstalled: Boolean = false,
    val modelStatusText: String = "",
    val modelStatusTone: VfStatusTone = VfStatusTone.SUCCESS,
    val executeLabel: String = "Upscale (2×)",
    val executeIconRes: Int = 0,
    val diagHardware: String = "",
    val diagBackend: String = "",
    val diagProfile: String = "",
    val diagThroughput: String = "Throughput: Idle",
)

data class ImageUpscalerCallbacks(
    val onBack: () -> Unit,
    val onOpenModelManager: () -> Unit,
    val onPickImage: () -> Unit,
    val onSelectScale: (Int) -> Unit,
    val onExecuteOrCancel: () -> Unit,
    val onSave: () -> Unit,
    val onShare: () -> Unit,
    val onSelectPreset: (UpscalePreset) -> Unit,
    val onOpenModelSelector: () -> Unit,
    val onRunBenchmark: () -> Unit,
)

data class UpscaleModelManagerRowUi(
    val model: UpscaleModel,
    val sizeFormatted: String,
    val isInstalled: Boolean,
    val isDownloading: Boolean,
)

data class UpscaleSelectorOptionUi(
    val model: UpscaleModel,
    val title: String,
    val subtitle: String,
    val isAlgorithmic: Boolean,
)
