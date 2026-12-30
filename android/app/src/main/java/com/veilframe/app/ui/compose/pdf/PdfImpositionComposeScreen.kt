@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)

package com.veilframe.app.ui.compose.pdf

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.veilframe.app.R
import com.veilframe.app.pdf.imposition.BindingDirection
import com.veilframe.app.pdf.imposition.BleedMethod
import com.veilframe.app.pdf.imposition.CardMode
import com.veilframe.app.pdf.imposition.FitMode
import com.veilframe.app.pdf.imposition.NUpLayoutMode
import com.veilframe.app.pdf.imposition.PaperPreset
import com.veilframe.app.pdf.imposition.ZineType
import com.veilframe.app.ui.compose.components.VfDpiSelectorSection
import com.veilframe.app.ui.compose.components.VfExpressiveReveal
import com.veilframe.app.ui.compose.components.rememberVfSliderHaptics
import kotlin.math.abs
import kotlin.math.roundToInt

enum class ImpositionSchemeOption(val label: String) {
    BOOKLET("Booklet"),
    TWO_UP("2-Up"),
    FOUR_UP("4-Up"),
    CUSTOM_GRID("Custom Grid"),
    CUT_STACK("Cut & Stack"),
    CARDS("Cards"),
    MINI_ZINE("Mini-Zine"),
    CROP_RESIZE("Crop & Resize"),
    BLEED_MARKS("Bleed & Marks"),
}

enum class ImpositionOrientationOption(val labelRes: Int) {
    AUTO(R.string.vf_pdf_imp_orient_auto),
    PORTRAIT(R.string.vf_pdf_imp_orient_portrait),
    LANDSCAPE(R.string.vf_pdf_imp_orient_landscape),
}

enum class ImpositionOutputMode {
    VECTOR,
    RASTER_LOSSLESS,
    RASTER_JPEG,
}

data class PdfImpositionUiState(
    val hasDocument: Boolean = false,
    val fileName: String = "document.pdf",
    val meta: String = "",
    val scheme: ImpositionSchemeOption = ImpositionSchemeOption.BOOKLET,
    val paperPreset: PaperPreset = PaperPreset.A4,
    val customWidthMmText: String = "210",
    val customHeightMmText: String = "297",
    val orientation: ImpositionOrientationOption = ImpositionOrientationOption.AUTO,
    val fitMode: FitMode = FitMode.FIT,
    val autoRotateToFit: Boolean = true,
    val gridCols: Int = 2,
    val gridRows: Int = 2,
    val cutStackMode: NUpLayoutMode = NUpLayoutMode.CUT_STACK_LTR,
    val bindingDirection: BindingDirection = BindingDirection.LEFT_WESTERN,
    val signatureSize: Int = 0,
    val cardMode: CardMode = CardMode.SEQUENTIAL,
    val zineType: ZineType = ZineType.ONE_SHEET_8PAGE,
    val cropLeftPctText: String = "0",
    val cropTopPctText: String = "0",
    val cropRightPctText: String = "0",
    val cropBottomPctText: String = "0",
    val marginMmText: String = "10",
    val gutterXMmText: String = "5",
    val gutterYMmText: String = "5",
    val bleedMmText: String = "3",
    val bleedMethod: BleedMethod = BleedMethod.WHITE_BORDER,
    val drawGuides: Boolean = true,
    val showRegistrationTargets: Boolean = false,
    val showSafeZones: Boolean = false,
    val showPageNumbers: Boolean = false,
    val exportDpi: Int = 300,
    val outputMode: ImpositionOutputMode = ImpositionOutputMode.RASTER_LOSSLESS,
    val useJpeg: Boolean = false,
    val jpegQuality: Int = 90,
    val planTitle: String = "",
    val planDetails: String = "",
    val sheetIndicator: String = "",
    val sheetCount: Int = 0,
    val sheetIndex: Int = 0,
    val previewBitmap: Bitmap? = null,
    val isLoadingPreview: Boolean = false,
    val isGenerating: Boolean = false,
)

data class PdfImpositionCallbacks(
    val onBack: () -> Unit,
    val onReset: () -> Unit,
    val onPickPdf: () -> Unit,
    val onSchemeChange: (ImpositionSchemeOption) -> Unit,
    val onPaperPresetChange: (PaperPreset) -> Unit,
    val onCustomWidthMmChange: (String) -> Unit,
    val onCustomHeightMmChange: (String) -> Unit,
    val onOrientationChange: (ImpositionOrientationOption) -> Unit,
    val onFitModeChange: (FitMode) -> Unit,
    val onAutoRotateChange: (Boolean) -> Unit,
    val onGridColsChange: (Int) -> Unit,
    val onGridRowsChange: (Int) -> Unit,
    val onCutStackModeChange: (NUpLayoutMode) -> Unit,
    val onBindingDirectionChange: (BindingDirection) -> Unit,
    val onSignatureSizeChange: (Int) -> Unit,
    val onCardModeChange: (CardMode) -> Unit,
    val onZineTypeChange: (ZineType) -> Unit,
    val onCropChange: (left: String, top: String, right: String, bottom: String) -> Unit,
    val onMarginMmChange: (String) -> Unit,
    val onGutterXMmChange: (String) -> Unit,
    val onGutterYMmChange: (String) -> Unit,
    val onBleedMmChange: (String) -> Unit,
    val onBleedMethodChange: (BleedMethod) -> Unit,
    val onDrawGuidesChange: (Boolean) -> Unit,
    val onRegistrationTargetsChange: (Boolean) -> Unit,
    val onSafeZonesChange: (Boolean) -> Unit,
    val onShowPageNumbersChange: (Boolean) -> Unit,
    val onExportDpiChange: (Int) -> Unit,
    val onOutputModeChange: (ImpositionOutputMode) -> Unit = {},
    val onUseJpegChange: (Boolean) -> Unit,
    val onJpegQualityChange: (Int) -> Unit,
    val onPrevSheet: () -> Unit,
    val onNextSheet: () -> Unit,
    val onGenerate: () -> Unit,
)

@Composable
fun PdfImpositionComposeScreen(
    state: PdfImpositionUiState,
    callbacks: PdfImpositionCallbacks,
) {
    var advancedExpanded by rememberSaveable { mutableStateOf(false) }
    var exportExpanded by rememberSaveable { mutableStateOf(false) }

    PdfWorkspaceScaffold(
        title = stringResource(R.string.vf_pdf_imp_title),
        subtitle = stringResource(R.string.vf_pdf_imp_sub),
        onBack = callbacks.onBack,
        showReset = !state.isGenerating && state.hasDocument,
        onReset = callbacks.onReset,
    ) { isWide ->
        val motion = MaterialTheme.motionScheme
        AnimatedContent(
            targetState = state.hasDocument,
            transitionSpec = {
                fadeIn(motion.defaultEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec())
            },
            label = "pdf_imp_mode",
        ) { hasDoc ->
            if (!hasDoc) {
                PdfEmptyPickerState(
                    iconRes = R.drawable.ic_print,
                    title = stringResource(R.string.vf_pdf_imp_empty_title),
                    body = stringResource(R.string.vf_pdf_imp_empty_body),
                    primaryLabel = stringResource(R.string.vf_pdf_choose_pdf),
                    onPickPrimary = callbacks.onPickPdf,
                )
            } else {
                val previewBlock: @Composable (Modifier) -> Unit = { mod ->
                    Column(modifier = mod, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        PdfPreviewFrame(
                            bitmap = state.previewBitmap,
                            isLoading = state.isLoadingPreview,
                            caption = state.sheetIndicator.ifBlank { null },
                            contentDescription = state.sheetIndicator.ifBlank { stringResource(R.string.vf_pdf_imp_preview_cd) },
                        )
                        if (state.sheetCount > 0) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                IconButton(
                                    onClick = callbacks.onPrevSheet,
                                    enabled = state.sheetIndex > 0,
                                ) {
                                    Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = stringResource(R.string.vf_pdf_imp_prev_cd))
                                }
                                Text(
                                    text = stringResource(R.string.vf_pdf_imp_sheet_of, state.sheetIndex + 1, state.sheetCount),
                                    style = MaterialTheme.typography.labelLargeEmphasized.copy(fontFeatureSettings = "tnum"),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.padding(horizontal = 12.dp),
                                )
                                IconButton(
                                    onClick = callbacks.onNextSheet,
                                    enabled = state.sheetIndex < state.sheetCount - 1,
                                ) {
                                    Icon(painterResource(R.drawable.ic_arrow_forward), contentDescription = stringResource(R.string.vf_pdf_imp_next_cd))
                                }
                            }
                        }
                    }
                }

                val controlsBlock: @Composable (Modifier) -> Unit = { mod ->
                    Column(modifier = mod, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        PdfDocumentSummaryRow(
                            fileName = state.fileName,
                            meta = state.meta,
                            onChange = callbacks.onPickPdf,
                            enabled = !state.isGenerating,
                        )

                        SectionLabel(stringResource(R.string.vf_pdf_imp_scheme))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            ImpositionSchemeOption.entries.forEach { scheme ->
                                FilterChip(
                                    selected = state.scheme == scheme,
                                    onClick = { callbacks.onSchemeChange(scheme) },
                                    enabled = !state.isGenerating,
                                    label = { Text(scheme.label, maxLines = 1) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                )
                            }
                        }

                        // Scheme-specific primary controls
                        ModeSpecificSection(state = state, callbacks = callbacks)

                        if (state.scheme != ImpositionSchemeOption.BLEED_MARKS) {
                            SectionLabel(stringResource(R.string.vf_pdf_imp_paper))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                listOf(
                                    PaperPreset.A3 to "A3",
                                    PaperPreset.A4 to "A4",
                                    PaperPreset.A5 to "A5",
                                    PaperPreset.LETTER to "Letter",
                                    PaperPreset.LEGAL to "Legal",
                                    PaperPreset.TABLOID to "Tabloid",
                                    PaperPreset.CUSTOM to "Custom",
                                ).forEach { (preset, label) ->
                                    FilterChip(
                                        selected = state.paperPreset == preset,
                                        onClick = { callbacks.onPaperPresetChange(preset) },
                                        enabled = !state.isGenerating,
                                        label = { Text(label, maxLines = 1) },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    )
                                }
                            }
                            VfExpressiveReveal(visible = state.paperPreset == PaperPreset.CUSTOM) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    DecimalMmField(
                                        label = stringResource(R.string.vf_pdf_imp_custom_w_mm),
                                        value = state.customWidthMmText,
                                        enabled = !state.isGenerating,
                                        onValueChange = callbacks.onCustomWidthMmChange,
                                        modifier = Modifier.weight(1f),
                                    )
                                    DecimalMmField(
                                        label = stringResource(R.string.vf_pdf_imp_custom_h_mm),
                                        value = state.customHeightMmText,
                                        enabled = !state.isGenerating,
                                        onValueChange = callbacks.onCustomHeightMmChange,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }

                            val showOrientation = !(state.scheme == ImpositionSchemeOption.MINI_ZINE &&
                                state.zineType == ZineType.ONE_SHEET_8PAGE)
                            if (showOrientation) {
                                SectionLabel(stringResource(R.string.vf_pdf_imp_orientation))
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    ImpositionOrientationOption.entries.forEach { option ->
                                        FilterChip(
                                            selected = state.orientation == option,
                                            onClick = { callbacks.onOrientationChange(option) },
                                            enabled = !state.isGenerating,
                                            label = { Text(stringResource(option.labelRes), maxLines = 1) },
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        )
                                    }
                                }
                            }
                        }

                        // Collapsible Advanced Layout & Print Marks
                        CollapsibleSectionCard(
                            title = stringResource(R.string.vf_pdf_imp_advanced_title),
                            summary = buildMarksSummary(state),
                            expanded = advancedExpanded,
                            onToggle = { advancedExpanded = !advancedExpanded },
                        ) {
                            AdvancedLayoutAndMarksSection(state = state, callbacks = callbacks)
                        }

                        // Collapsible Export DPI & Output Mode
                        val exportSummary = when (state.outputMode) {
                            ImpositionOutputMode.VECTOR -> "Vector • Keeps text"
                            ImpositionOutputMode.RASTER_JPEG -> "${state.exportDpi} DPI • JPEG ${state.jpegQuality}%"
                            ImpositionOutputMode.RASTER_LOSSLESS -> "${state.exportDpi} DPI • Lossless"
                        }
                        CollapsibleSectionCard(
                            title = stringResource(R.string.vf_pdf_imp_export_title),
                            summary = exportSummary,
                            expanded = exportExpanded,
                            onToggle = { exportExpanded = !exportExpanded },
                        ) {
                            val bleedAllowsVector = state.bleedMethod == BleedMethod.WHITE_BORDER ||
                                (state.bleedMmText.toFloatOrNull() ?: 0f) <= 0.01f
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                SectionLabel(stringResource(R.string.vf_pdf_imp_encoding))
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    FilterChip(
                                        selected = state.outputMode == ImpositionOutputMode.VECTOR,
                                        onClick = { callbacks.onOutputModeChange(ImpositionOutputMode.VECTOR) },
                                        enabled = !state.isGenerating && bleedAllowsVector,
                                        label = { Text(stringResource(R.string.vf_pdf_imp_vector)) },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    )
                                    FilterChip(
                                        selected = state.outputMode == ImpositionOutputMode.RASTER_LOSSLESS,
                                        onClick = { callbacks.onOutputModeChange(ImpositionOutputMode.RASTER_LOSSLESS) },
                                        enabled = !state.isGenerating,
                                        label = { Text(stringResource(R.string.vf_pdf_imp_lossless)) },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    )
                                    FilterChip(
                                        selected = state.outputMode == ImpositionOutputMode.RASTER_JPEG,
                                        onClick = { callbacks.onOutputModeChange(ImpositionOutputMode.RASTER_JPEG) },
                                        enabled = !state.isGenerating,
                                        label = { Text(stringResource(R.string.vf_pdf_imp_jpeg)) },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    )
                                }
                                if (!bleedAllowsVector) {
                                    Text(
                                        text = stringResource(R.string.vf_pdf_imp_vector_bleed_warn),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                VfExpressiveReveal(visible = state.outputMode != ImpositionOutputMode.VECTOR) {
                                    VfDpiSelectorSection(
                                        label = stringResource(R.string.vf_pdf_imp_dpi_label),
                                        selectedDpi = state.exportDpi,
                                        includeDefaultOption = false,
                                        enabled = !state.isGenerating,
                                        helperText = stringResource(R.string.vf_pdf_imp_dpi_hint),
                                        onDpiSelected = { dpi -> if (dpi != null) callbacks.onExportDpiChange(dpi) },
                                    )
                                }
                                VfExpressiveReveal(visible = state.outputMode == ImpositionOutputMode.RASTER_JPEG) {
                                    val range = 40f..100f
                                    val sliderState = remember(range) {
                                        SliderState(
                                            value = state.jpegQuality.toFloat().coerceIn(range.start, range.endInclusive),
                                            trackRange = range,
                                        )
                                    }
                                    LaunchedEffect(state.jpegQuality) {
                                        val clamped = state.jpegQuality.toFloat().coerceIn(range.start, range.endInclusive)
                                        if (abs(sliderState.value - clamped) > 0.1f) {
                                            sliderState.value = clamped
                                        }
                                    }
                                    val haptics = rememberVfSliderHaptics()
                                    Column {
                                        Text(
                                            text = stringResource(R.string.vf_pdf_imp_jpeg_quality, state.jpegQuality),
                                            style = MaterialTheme.typography.labelLarge,
                                        )
                                        Slider(
                                            state = sliderState,
                                            enabled = !state.isGenerating,
                                            onValueChange = { next ->
                                                val clamped = next.coerceIn(range.start, range.endInclusive)
                                                sliderState.value = clamped
                                                haptics.onValueChanged(clamped, range, buckets = 20)
                                                callbacks.onJpegQualityChange(clamped.roundToInt())
                                            },
                                            onValueChangeFinished = { haptics.reset() },
                                        )
                                    }
                                }
                                Text(
                                    text = stringResource(
                                        if (state.outputMode == ImpositionOutputMode.VECTOR) {
                                            R.string.vf_pdf_imp_vector_note
                                        } else {
                                            R.string.vf_pdf_imp_raster_note
                                        },
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        VfExpressiveReveal(visible = state.planTitle.isNotBlank()) {
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                shape = MaterialTheme.shapes.large,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(state.planTitle, style = MaterialTheme.typography.titleSmallEmphasized)
                                    Text(
                                        state.planDetails,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }

                        Button(
                            onClick = callbacks.onGenerate,
                            enabled = !state.isGenerating && state.sheetCount > 0,
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                        ) {
                            Icon(painterResource(R.drawable.ic_action_save), null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(if (state.isGenerating) R.string.vf_pdf_imp_generating else R.string.vf_pdf_imp_cta))
                        }
                    }
                }

                if (isWide) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .navigationBarsPadding()
                            .padding(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(20.dp),
                    ) {
                        previewBlock(Modifier.weight(1f))
                        controlsBlock(Modifier.weight(1f).verticalScroll(rememberScrollState()))
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .navigationBarsPadding()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        previewBlock(Modifier.fillMaxWidth())
                        controlsBlock(Modifier.fillMaxWidth())
                    }
                }
            }
        }
    }
}

@Composable
private fun ModeSpecificSection(
    state: PdfImpositionUiState,
    callbacks: PdfImpositionCallbacks,
) {
    when (state.scheme) {
        ImpositionSchemeOption.BOOKLET -> {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionLabel(stringResource(R.string.vf_pdf_imp_binding))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    listOf(
                        BindingDirection.LEFT_WESTERN to "Left",
                        BindingDirection.RIGHT_RTL to "Right (RTL)",
                        BindingDirection.TOP_CALENDAR to "Top Calendar",
                        BindingDirection.BOTTOM_FLIPBOOK to "Bottom Flip",
                    ).forEach { (dir, label) ->
                        FilterChip(
                            selected = state.bindingDirection == dir,
                            onClick = { callbacks.onBindingDirectionChange(dir) },
                            enabled = !state.isGenerating,
                            label = { Text(label, maxLines = 1) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                }
                SectionLabel(stringResource(R.string.vf_pdf_imp_signature))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    listOf(0, 4, 8, 16, 32).forEach { sig ->
                        FilterChip(
                            selected = state.signatureSize == sig,
                            onClick = { callbacks.onSignatureSizeChange(sig) },
                            enabled = !state.isGenerating,
                            label = { Text(if (sig == 0) stringResource(R.string.vf_pdf_imp_sig_single) else "$sig pg") },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                }
            }
        }

        ImpositionSchemeOption.CUSTOM_GRID -> {
            GridStepperRow(
                cols = state.gridCols,
                rows = state.gridRows,
                enabled = !state.isGenerating,
                onColsChange = callbacks.onGridColsChange,
                onRowsChange = callbacks.onGridRowsChange,
            )
        }

        ImpositionSchemeOption.CUT_STACK -> {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SectionLabel(stringResource(R.string.vf_pdf_imp_cut_stack_dir))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = state.cutStackMode == NUpLayoutMode.CUT_STACK_LTR,
                        onClick = { callbacks.onCutStackModeChange(NUpLayoutMode.CUT_STACK_LTR) },
                        enabled = !state.isGenerating,
                        label = { Text("LTR") },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                    FilterChip(
                        selected = state.cutStackMode == NUpLayoutMode.CUT_STACK_RTL,
                        onClick = { callbacks.onCutStackModeChange(NUpLayoutMode.CUT_STACK_RTL) },
                        enabled = !state.isGenerating,
                        label = { Text("RTL") },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
            }
        }

        ImpositionSchemeOption.CARDS -> {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionLabel(stringResource(R.string.vf_pdf_imp_card_mode))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    listOf(
                        CardMode.SEQUENTIAL to "Sequential",
                        CardMode.REPEAT to "Repeat",
                        CardMode.DUPLEX to "Duplex",
                    ).forEach { (mode, label) ->
                        FilterChip(
                            selected = state.cardMode == mode,
                            onClick = { callbacks.onCardModeChange(mode) },
                            enabled = !state.isGenerating,
                            label = { Text(label) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                }
                GridStepperRow(
                    cols = state.gridCols,
                    rows = state.gridRows,
                    enabled = !state.isGenerating,
                    onColsChange = callbacks.onGridColsChange,
                    onRowsChange = callbacks.onGridRowsChange,
                )
            }
        }

        ImpositionSchemeOption.MINI_ZINE -> {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SectionLabel(stringResource(R.string.vf_pdf_imp_zine_type))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = state.zineType == ZineType.ONE_SHEET_8PAGE,
                        onClick = { callbacks.onZineTypeChange(ZineType.ONE_SHEET_8PAGE) },
                        enabled = !state.isGenerating,
                        label = { Text("8-Page Mini-Zine") },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                    FilterChip(
                        selected = state.zineType == ZineType.CUT_STACK_FOLD,
                        onClick = { callbacks.onZineTypeChange(ZineType.CUT_STACK_FOLD) },
                        enabled = !state.isGenerating,
                        label = { Text("Cut-Stack-Fold") },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
            }
        }

        ImpositionSchemeOption.CROP_RESIZE -> {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionLabel(stringResource(R.string.vf_pdf_imp_crop_margins))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DecimalMmField(
                        label = stringResource(R.string.vf_pdf_imp_crop_left),
                        value = state.cropLeftPctText,
                        enabled = !state.isGenerating,
                        onValueChange = { callbacks.onCropChange(it, state.cropTopPctText, state.cropRightPctText, state.cropBottomPctText) },
                        modifier = Modifier.weight(1f),
                    )
                    DecimalMmField(
                        label = stringResource(R.string.vf_pdf_imp_crop_top),
                        value = state.cropTopPctText,
                        enabled = !state.isGenerating,
                        onValueChange = { callbacks.onCropChange(state.cropLeftPctText, it, state.cropRightPctText, state.cropBottomPctText) },
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DecimalMmField(
                        label = stringResource(R.string.vf_pdf_imp_crop_right),
                        value = state.cropRightPctText,
                        enabled = !state.isGenerating,
                        onValueChange = { callbacks.onCropChange(state.cropLeftPctText, state.cropTopPctText, it, state.cropBottomPctText) },
                        modifier = Modifier.weight(1f),
                    )
                    DecimalMmField(
                        label = stringResource(R.string.vf_pdf_imp_crop_bottom),
                        value = state.cropBottomPctText,
                        enabled = !state.isGenerating,
                        onValueChange = { callbacks.onCropChange(state.cropLeftPctText, state.cropTopPctText, state.cropRightPctText, it) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        ImpositionSchemeOption.BLEED_MARKS -> {
            BleedControls(state = state, callbacks = callbacks)
        }

        else -> Unit
    }
}

@Composable
private fun AdvancedLayoutAndMarksSection(
    state: PdfImpositionUiState,
    callbacks: PdfImpositionCallbacks,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (state.scheme != ImpositionSchemeOption.BLEED_MARKS) {
            SectionLabel(stringResource(R.string.vf_pdf_imp_fit_mode))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                listOf(
                    FitMode.FIT to "Fit",
                    FitMode.FILL to "Fill",
                    FitMode.STRETCH to "Stretch",
                    FitMode.CENTER to "Center",
                ).forEach { (fit, label) ->
                    FilterChip(
                        selected = state.fitMode == fit,
                        onClick = { callbacks.onFitModeChange(fit) },
                        enabled = !state.isGenerating,
                        label = { Text(label) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
            }
            if (state.scheme in setOf(
                    ImpositionSchemeOption.TWO_UP,
                    ImpositionSchemeOption.FOUR_UP,
                    ImpositionSchemeOption.CUSTOM_GRID,
                    ImpositionSchemeOption.CUT_STACK,
                )
            ) {
                MarkSwitchRow(
                    title = stringResource(R.string.vf_pdf_imp_auto_rotate),
                    subtitle = stringResource(R.string.vf_pdf_imp_auto_rotate_sub),
                    checked = state.autoRotateToFit,
                    enabled = !state.isGenerating,
                    onCheckedChange = callbacks.onAutoRotateChange,
                )
            }
            DecimalMmField(
                label = stringResource(R.string.vf_pdf_imp_margin_mm),
                value = state.marginMmText,
                enabled = !state.isGenerating,
                onValueChange = callbacks.onMarginMmChange,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DecimalMmField(
                    label = stringResource(R.string.vf_pdf_imp_gutter_x_mm),
                    value = state.gutterXMmText,
                    enabled = !state.isGenerating,
                    onValueChange = callbacks.onGutterXMmChange,
                    modifier = Modifier.weight(1f),
                )
                DecimalMmField(
                    label = stringResource(R.string.vf_pdf_imp_gutter_y_mm),
                    value = state.gutterYMmText,
                    enabled = !state.isGenerating,
                    onValueChange = callbacks.onGutterYMmChange,
                    modifier = Modifier.weight(1f),
                )
            }
            BleedControls(state = state, callbacks = callbacks)
        }

        MarkSwitchRow(
            title = stringResource(R.string.vf_pdf_imp_guides_title),
            subtitle = stringResource(R.string.vf_pdf_imp_guides_sub),
            checked = state.drawGuides,
            enabled = !state.isGenerating,
            onCheckedChange = callbacks.onDrawGuidesChange,
        )
        MarkSwitchRow(
            title = stringResource(R.string.vf_pdf_imp_reg_targets_title),
            subtitle = stringResource(R.string.vf_pdf_imp_reg_targets_sub),
            checked = state.showRegistrationTargets,
            enabled = !state.isGenerating,
            onCheckedChange = callbacks.onRegistrationTargetsChange,
        )
        MarkSwitchRow(
            title = stringResource(R.string.vf_pdf_imp_safe_zones_title),
            subtitle = stringResource(R.string.vf_pdf_imp_safe_zones_sub),
            checked = state.showSafeZones,
            enabled = !state.isGenerating,
            onCheckedChange = callbacks.onSafeZonesChange,
        )
        MarkSwitchRow(
            title = stringResource(R.string.vf_pdf_imp_page_nums_title),
            subtitle = stringResource(R.string.vf_pdf_imp_page_nums_sub),
            checked = state.showPageNumbers,
            enabled = !state.isGenerating,
            onCheckedChange = callbacks.onShowPageNumbersChange,
        )
    }
}

@Composable
private fun BleedControls(
    state: PdfImpositionUiState,
    callbacks: PdfImpositionCallbacks,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        DecimalMmField(
            label = stringResource(R.string.vf_pdf_imp_bleed_mm),
            value = state.bleedMmText,
            enabled = !state.isGenerating,
            onValueChange = callbacks.onBleedMmChange,
            modifier = Modifier.fillMaxWidth(),
        )
        SectionLabel(stringResource(R.string.vf_pdf_imp_bleed_method))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            listOf(
                BleedMethod.WHITE_BORDER to "White border",
                BleedMethod.EXTEND_EDGE to "Extend edge",
                BleedMethod.MIRROR_EDGE to "Mirror edge",
            ).forEach { (method, label) ->
                FilterChip(
                    selected = state.bleedMethod == method,
                    onClick = { callbacks.onBleedMethodChange(method) },
                    enabled = !state.isGenerating,
                    label = { Text(label) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }
    }
}

@Composable
private fun GridStepperRow(
    cols: Int,
    rows: Int,
    enabled: Boolean,
    onColsChange: (Int) -> Unit,
    onRowsChange: (Int) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        IntStepper(
            label = stringResource(R.string.vf_pdf_imp_grid_cols),
            value = cols,
            range = 1..6,
            enabled = enabled,
            onValueChange = onColsChange,
            modifier = Modifier.weight(1f),
        )
        IntStepper(
            label = stringResource(R.string.vf_pdf_imp_grid_rows),
            value = rows,
            range = 1..6,
            enabled = enabled,
            onValueChange = onRowsChange,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun IntStepper(
    label: String,
    value: Int,
    range: IntRange,
    enabled: Boolean,
    onValueChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            IconButton(
                onClick = { if (value > range.first) onValueChange(value - 1) },
                enabled = enabled && value > range.first,
            ) {
                Text("-", style = MaterialTheme.typography.titleLarge)
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(value.toString(), style = MaterialTheme.typography.titleMediumEmphasized)
            }
            IconButton(
                onClick = { if (value < range.last) onValueChange(value + 1) },
                enabled = enabled && value < range.last,
            ) {
                Text("+", style = MaterialTheme.typography.titleLarge)
            }
        }
    }
}

@Composable
private fun CollapsibleSectionCard(
    title: String,
    summary: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    content: @Composable () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .clickable(onClick = onToggle)
                    .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.bodyMediumEmphasized)
                    Text(
                        summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = onToggle, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(if (expanded) R.string.vf_pdf_imp_show_less else R.string.vf_pdf_imp_show_more))
                }
            }
            VfExpressiveReveal(visible = expanded) {
                Column(modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp)) {
                    content()
                }
            }
        }
    }
}

@Composable
private fun MarkSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMediumEmphasized)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

@Composable
private fun DecimalMmField(
    label: String,
    value: String,
    enabled: Boolean,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    OutlinedTextField(
        value = value,
        onValueChange = { raw ->
            val filtered = raw.filter { it.isDigit() || it == '.' }.take(6)
            onValueChange(filtered)
        },
        label = { Text(label, maxLines = 1) },
        singleLine = true,
        enabled = enabled,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = modifier,
    )
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLargeEmphasized,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private fun buildMarksSummary(state: PdfImpositionUiState): String = buildList {
    add(state.fitMode.name.lowercase().replaceFirstChar { it.uppercase() })
    if (state.drawGuides) add("Crop/Fold")
    if (state.showRegistrationTargets) add("Reg targets")
    if (state.showSafeZones) add("Safe zones")
    if (state.showPageNumbers) add("Page #")
}.joinToString(" • ")
