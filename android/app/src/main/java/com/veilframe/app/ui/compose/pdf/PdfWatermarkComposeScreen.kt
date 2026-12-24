@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.veilframe.app.ui.compose.pdf

import android.graphics.Bitmap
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.veilframe.app.R
import com.veilframe.app.ui.compose.components.rememberVfSliderHaptics
import com.veilframe.app.pdf.operations.WatermarkFillPattern
import kotlin.math.abs
import kotlin.math.roundToInt

data class PdfWatermarkUiState(
    val hasDocument: Boolean = false,
    val fileName: String = "document.pdf",
    val meta: String = "",
    val pageIndicator: String = "",
    val text: String = "CONFIDENTIAL",
    val opacityPercent: Float = 30f,
    val angleDegrees: Float = -45f,
    val fontSizePt: Float = 36f,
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
    onApplyAndExport: () -> Unit,
) {
    PdfWorkspaceScaffold(
        title = "Watermark Studio",
        subtitle = "Live preview & multi-angle security mesh",
        onBack = onBack,
        showReset = !state.isApplying && state.hasDocument,
        onReset = onReset,
    ) { isWide ->
        if (!state.hasDocument) {
            PdfEmptyPickerState(
                iconRes = R.drawable.ic_color_filter,
                title = "Watermark PDF",
                body = "Overlay custom text, diagonal stamps, or cross-hatch security meshes across every page offline.",
                primaryLabel = "Choose PDF",
                onPickPrimary = onPickPdf,
            )
        } else {
            val previewBlock: @Composable (Modifier) -> Unit = { mod ->
                PdfPreviewFrame(
                    bitmap = state.previewBitmap,
                    isLoading = state.isLoadingPreview,
                    caption = state.pageIndicator.ifBlank { null },
                    contentDescription = "Watermarked PDF page preview",
                    modifier = mod,
                )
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
                        label = { Text("Watermark text") },
                        placeholder = { Text("CONFIDENTIAL") },
                        singleLine = true,
                        enabled = !state.isApplying,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Text(
                        text = "Layout pattern",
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
                        label = "Opacity",
                        valueText = "${state.opacityPercent.roundToInt()}%",
                        value = state.opacityPercent,
                        range = 5f..100f,
                        enabled = !state.isApplying,
                        onValueChange = onOpacityChange,
                    )
                    PdfLabeledSlider(
                        label = "Angle",
                        valueText = "${state.angleDegrees.roundToInt()}°",
                        value = state.angleDegrees,
                        range = -90f..90f,
                        enabled = !state.isApplying,
                        onValueChange = onAngleChange,
                    )
                    PdfLabeledSlider(
                        label = "Font size",
                        valueText = "${state.fontSizePt.roundToInt()} pt",
                        value = state.fontSizePt,
                        range = 12f..96f,
                        enabled = !state.isApplying,
                        onValueChange = onFontSizeChange,
                    )

                    Button(
                        onClick = onApplyAndExport,
                        enabled = !state.isApplying && !state.isLoadingPreview,
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    ) {
                        Icon(painterResource(R.drawable.ic_action_save), null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(if (state.isApplying) "Applying Watermark…" else "Apply Watermark & Export")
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
