@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.veilframe.app.ui.compose.pdf

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.veilframe.app.R
import com.veilframe.app.pdf.PdfPageSequenceParser
import com.veilframe.app.ui.compose.components.VfExpressiveReveal
import com.veilframe.app.ui.compose.components.rememberVfSliderHaptics
import com.veilframe.app.pdf.operations.WatermarkFillPattern
import kotlin.math.abs
import kotlin.math.roundToInt

data class PdfWatermarkUiState(
    val hasDocument: Boolean = false,
    val fileName: String = "document.pdf",
    val meta: String = "",
    val pageIndicator: String = "",
    val pageIndex: Int = 0,
    val pageCount: Int = 0,
    val text: String = "CONFIDENTIAL",
    val opacityPercent: Float = 30f,
    val angleDegrees: Float = 45f,
    val fontSizePt: Float = 36f,
    val colorHex: Int = AndroidColor.DKGRAY,
    val applyToAllPages: Boolean = true,
    val pageRangeText: String = "",
    val pattern: WatermarkFillPattern = WatermarkFillPattern.FILL_DIAGONAL_LTR,
    val previewBitmap: Bitmap? = null,
    val isLoadingPreview: Boolean = false,
    val isApplying: Boolean = false,
)

@Composable
fun PdfWatermarkComposeScreen(
    state: PdfWatermarkUiState,
    onBack: () -> Unit,
    onReset: () -> Unit,
    onPickPdf: () -> Unit,
    onTextChange: (String) -> Unit,
    onOpacityChange: (Float) -> Unit,
    onAngleChange: (Float) -> Unit,
    onFontSizeChange: (Float) -> Unit,
    onPatternChange: (WatermarkFillPattern) -> Unit,
    onColorChange: (Int) -> Unit = {},
    onApplyToAllPagesChange: (Boolean) -> Unit = {},
    onPageRangeTextChange: (String) -> Unit = {},
    onPrevPage: () -> Unit = {},
    onNextPage: () -> Unit = {},
    onApplyAndExport: () -> Unit,
) {
    PdfWorkspaceScaffold(
        title = stringResource(R.string.vf_pdf_wm_title),
        subtitle = stringResource(R.string.vf_pdf_wm_sub),
        onBack = onBack,
        showReset = !state.isApplying && state.hasDocument,
        onReset = onReset,
    ) { isWide ->
        val motion = MaterialTheme.motionScheme
        AnimatedContent(
            targetState = state.hasDocument,
            transitionSpec = {
                fadeIn(motion.defaultEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec())
            },
            label = "pdf_wm_mode",
        ) { hasDoc ->
        if (!hasDoc) {
            PdfEmptyPickerState(
                iconRes = R.drawable.ic_color_filter,
                title = stringResource(R.string.vf_pdf_wm_empty_title),
                body = stringResource(R.string.vf_pdf_wm_empty_body),
                primaryLabel = stringResource(R.string.vf_pdf_choose_pdf),
                onPickPrimary = onPickPdf,
            )
        } else {
            val previewBlock: @Composable (Modifier) -> Unit = { mod ->
                Column(modifier = mod, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PdfPreviewFrame(
                        bitmap = state.previewBitmap,
                        isLoading = state.isLoadingPreview,
                        caption = state.pageIndicator.ifBlank { null },
                        contentDescription = stringResource(R.string.vf_pdf_wm_preview_cd),
                    )
                    if (state.pageCount > 1) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            IconButton(
                                onClick = onPrevPage,
                                enabled = !state.isApplying && state.pageIndex > 0,
                            ) {
                                Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = stringResource(R.string.vf_pdf_imp_prev_cd))
                            }
                            Text(
                                text = "Page ${state.pageIndex + 1} / ${state.pageCount}",
                                style = MaterialTheme.typography.labelLargeEmphasized.copy(fontFeatureSettings = "tnum"),
                                modifier = Modifier.padding(horizontal = 12.dp),
                            )
                            IconButton(
                                onClick = onNextPage,
                                enabled = !state.isApplying && state.pageIndex < state.pageCount - 1,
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
                        onChange = onPickPdf,
                        enabled = !state.isApplying,
                    )

                    OutlinedTextField(
                        value = state.text,
                        onValueChange = onTextChange,
                        label = { Text(stringResource(R.string.vf_pdf_wm_text_label)) },
                        placeholder = { Text("CONFIDENTIAL") },
                        singleLine = true,
                        enabled = !state.isApplying,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Text(
                        text = stringResource(R.string.vf_pdf_wm_pattern),
                        style = MaterialTheme.typography.labelLargeEmphasized,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        listOf(
                            WatermarkFillPattern.FILL_DIAGONAL_LTR to "Diagonal ↗",
                            WatermarkFillPattern.FILL_DIAGONAL_RTL to "Diagonal ↘",
                            WatermarkFillPattern.SINGLE_CENTER to "Center",
                            WatermarkFillPattern.FILL_HORIZONTAL to "Horizontal",
                            WatermarkFillPattern.FILL_VERTICAL to "Vertical",
                            WatermarkFillPattern.FILL_CROSS_HATCH to "Security mesh",
                        ).forEach { (pattern, label) ->
                            FilterChip(
                                selected = state.pattern == pattern,
                                onClick = { onPatternChange(pattern) },
                                enabled = !state.isApplying,
                                label = { Text(label) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            )
                        }
                    }

                    PdfLabeledSlider(
                        label = stringResource(R.string.vf_is_opacity),
                        valueText = "${state.opacityPercent.roundToInt()}%",
                        value = state.opacityPercent,
                        range = 5f..100f,
                        enabled = !state.isApplying,
                        onValueChange = onOpacityChange,
                    )
                    PdfLabeledSlider(
                        label = stringResource(R.string.vf_pdf_wm_angle),
                        valueText = "${state.angleDegrees.roundToInt()}°",
                        value = state.angleDegrees,
                        range = -90f..90f,
                        enabled = !state.isApplying,
                        onValueChange = onAngleChange,
                    )
                    PdfLabeledSlider(
                        label = stringResource(R.string.vf_pdf_wm_font_size),
                        valueText = "${state.fontSizePt.roundToInt()} pt",
                        value = state.fontSizePt,
                        range = 12f..96f,
                        enabled = !state.isApplying,
                        onValueChange = onFontSizeChange,
                    )

                    Text(
                        text = stringResource(R.string.vf_pdf_wm_color),
                        style = MaterialTheme.typography.labelLargeEmphasized,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        listOf(
                            AndroidColor.DKGRAY to "Gray",
                            AndroidColor.BLACK to "Black",
                            0xFFB91C1C.toInt() to "Red",
                            0xFF1D4ED8.toInt() to "Blue",
                            0xFF15803D.toInt() to "Green",
                        ).forEach { (colorInt, name) ->
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable(enabled = !state.isApplying) { onColorChange(colorInt) }
                                    .semantics { contentDescription = "Watermark color $name" },
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(Color(colorInt))
                                        .border(
                                            if (state.colorHex == colorInt) 2.5.dp else 1.dp,
                                            if (state.colorHex == colorInt) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                            RoundedCornerShape(10.dp),
                                        ),
                                )
                            }
                        }
                    }

                    if (state.pageCount > 1) {
                        Text(
                            text = stringResource(R.string.vf_pdf_wm_pages),
                            style = MaterialTheme.typography.labelLargeEmphasized,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            FilterChip(
                                selected = state.applyToAllPages,
                                onClick = { onApplyToAllPagesChange(true) },
                                enabled = !state.isApplying,
                                label = { Text(stringResource(R.string.vf_pdf_wm_pages_all)) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            )
                            FilterChip(
                                selected = !state.applyToAllPages,
                                onClick = { onApplyToAllPagesChange(false) },
                                enabled = !state.isApplying,
                                label = { Text(stringResource(R.string.vf_pdf_wm_pages_range)) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            )
                        }
                        VfExpressiveReveal(visible = !state.applyToAllPages) {
                            val parsed = remember(state.pageRangeText, state.pageCount) {
                                PdfPageSequenceParser.parse(state.pageRangeText, state.pageCount)
                            }
                            val rangeInvalid = state.pageRangeText.isNotBlank() && parsed.isEmpty()
                            OutlinedTextField(
                                value = state.pageRangeText,
                                onValueChange = onPageRangeTextChange,
                                label = { Text(stringResource(R.string.vf_pdf_wm_range_label)) },
                                isError = rangeInvalid,
                                supportingText = if (rangeInvalid) {
                                    { Text(stringResource(R.string.vf_pdf_wm_range_error, state.pageCount)) }
                                } else null,
                                singleLine = true,
                                enabled = !state.isApplying,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }

                    Button(
                        onClick = onApplyAndExport,
                        enabled = !state.isApplying && !state.isLoadingPreview,
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    ) {
                        Icon(painterResource(R.drawable.ic_action_save), null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(if (state.isApplying) R.string.vf_pdf_wm_applying else R.string.vf_pdf_wm_cta))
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
private fun PdfLabeledSlider(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    enabled: Boolean,
    onValueChange: (Float) -> Unit,
) {
    val sliderState = remember(range) {
        SliderState(
            value = value.coerceIn(range.start, range.endInclusive),
            trackRange = range,
        )
    }
    LaunchedEffect(value) {
        val clamped = value.coerceIn(range.start, range.endInclusive)
        if (abs(sliderState.value - clamped) > 0.1f) {
            sliderState.value = clamped
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface)
            Text(
                valueText,
                style = MaterialTheme.typography.labelMediumEmphasized.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.primary,
            )
        }
        val haptics = rememberVfSliderHaptics()
        Slider(
            state = sliderState,
            enabled = enabled,
            onValueChange = { next ->
                val clamped = next.coerceIn(range.start, range.endInclusive)
                sliderState.value = clamped
                haptics.onValueChanged(clamped, range, buckets = 20)
                onValueChange(clamped)
            },
            onValueChangeFinished = { haptics.reset() },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
