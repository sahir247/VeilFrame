@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.veilframe.app.ui.compose.qr

import android.graphics.Color as AndroidColor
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.graphics.toColorInt
import com.veilframe.app.R
import com.veilframe.app.ui.compose.components.rememberVfSliderHaptics
import com.veilframe.app.ui.compose.components.VfStatusBadge
import com.veilframe.app.ui.compose.components.VfStatusTone
import java.util.Locale
import kotlin.math.pow
import kotlin.math.roundToInt

private val CURATED_PRESETS = listOf(
    AndroidColor.TRANSPARENT to "Transparent",
    0xFF39C5BC.toInt() to "Teal",
    AndroidColor.BLACK to "Black",
    AndroidColor.WHITE to "White",
    0xFF18181B.toInt() to "Slate",
    0xFF27272A.toInt() to "Charcoal",
    0xFF1E3A8A.toInt() to "Navy",
    0xFF2563EB.toInt() to "Royal Blue",
    0xFF0891B2.toInt() to "Cyan",
    0xFF059669.toInt() to "Emerald",
    0xFF166534.toInt() to "Forest",
    0xFFD97706.toInt() to "Amber",
    0xFFEA580C.toInt() to "Orange",
    0xFFDC2626.toInt() to "Crimson",
    0xFFE11D48.toInt() to "Rose",
    0xFF7C3AED.toInt() to "Violet",
    0xFF4F46E5.toInt() to "Indigo",
    0xFFB45309.toInt() to "Gold",
)

@Composable
fun QrColorPickerContent(
    initialColor: Int,
    contrastAgainstColor: Int,
    isForeground: Boolean,
    titleOverride: String? = null,
    subtitleOverride: String? = null,
    onDismiss: () -> Unit,
    onApply: (Int) -> Unit,
) {
    val initHsv = remember(initialColor) {
        FloatArray(3).also { AndroidColor.colorToHSV(initialColor, it) }
    }
    var hue by remember(initialColor) { mutableFloatStateOf(initHsv[0].coerceIn(0f, 359f)) }
    var sat by remember(initialColor) { mutableFloatStateOf(initHsv[1].coerceIn(0f, 1f)) }
    var value by remember(initialColor) { mutableFloatStateOf(initHsv[2].coerceIn(0f, 1f)) }
    var alpha by remember(initialColor) { mutableIntStateOf(AndroidColor.alpha(initialColor)) }

    val selectedColorInt = remember(hue, sat, value, alpha) {
        val rgb = AndroidColor.HSVToColor(floatArrayOf(hue, sat, value))
        (rgb and 0x00FFFFFF) or (alpha shl 24)
    }

    var hexText by remember(initialColor) {
        mutableStateOf(formatHex(initialColor))
    }
    var isEditingHex by remember { mutableStateOf(false) }

    LaunchedEffect(selectedColorInt) {
        if (!isEditingHex) {
            hexText = formatHex(selectedColorInt)
        }
    }

    val contrastRatio = remember(selectedColorInt, contrastAgainstColor) {
        calculateWcagContrast(selectedColorInt, contrastAgainstColor)
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(28.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 20.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 660.dp)
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = titleOverride ?: stringResource(if (isForeground) R.string.vf_qr_picker_fg_title else R.string.vf_qr_picker_bg_title),
                    style = MaterialTheme.typography.titleLargeEmphasized,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = subtitleOverride ?: stringResource(if (isForeground) R.string.vf_qr_picker_fg_sub else R.string.vf_qr_picker_bg_sub),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // Dual swatch preview + contrast badge
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SwatchTile(stringResource(R.string.vf_qr_picker_current), initialColor, Modifier.weight(1f))
                SwatchTile(stringResource(R.string.vf_qr_picker_new), selectedColorInt, Modifier.weight(1f))
            }

            val contrastTone = when {
                alpha < 128 -> VfStatusTone.INFO
                contrastRatio >= 4.5f -> VfStatusTone.SUCCESS
                contrastRatio >= 3.0f -> VfStatusTone.WARNING
                else -> VfStatusTone.ERROR
            }
            val contrastLabel = when {
                alpha == 0 -> "Transparent"
                alpha < 128 -> "Semi-transparent (${(alpha * 100f / 255f).roundToInt()}%)"
                else -> String.format(Locale.US, "Contrast %.2f:1", contrastRatio)
            }
            VfStatusBadge(
                label = contrastLabel,
                tone = contrastTone,
                iconRes = if (contrastTone == VfStatusTone.SUCCESS) R.drawable.ic_check_circle else R.drawable.ic_info_outline,
            )

            // Hex input
            OutlinedTextField(
                value = hexText,
                onValueChange = { raw ->
                    isEditingHex = true
                    val filtered = raw.uppercase(Locale.ROOT).filter { it == '#' || it in '0'..'9' || it in 'A'..'F' }.take(9)
                    hexText = filtered
                    val clean = filtered.removePrefix("#")
                    if (clean.length == 6 || clean.length == 8) {
                        runCatching { "#$clean".toColorInt() }.getOrNull()?.let { parsed ->
                            val hsv = FloatArray(3)
                            AndroidColor.colorToHSV(parsed, hsv)
                            hue = hsv[0].coerceIn(0f, 359f)
                            sat = hsv[1].coerceIn(0f, 1f)
                            value = hsv[2].coerceIn(0f, 1f)
                            if (clean.length == 8) alpha = AndroidColor.alpha(parsed)
                        }
                    }
                },
                label = { Text(stringResource(R.string.vf_qr_picker_hex)) },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier.fillMaxWidth(),
            )

            // Spectrum sliders (state-based M3 1.5.0-beta02)
            ColorGradientSliderRow(
                label = stringResource(R.string.vf_qr_picker_hue),
                valueText = "${hue.roundToInt()}°",
                value = hue,
                valueRange = 0f..359f,
                brush = Brush.horizontalGradient(
                    listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red),
                ),
                onValueChange = { isEditingHex = false; hue = it },
            )
            ColorGradientSliderRow(
                label = stringResource(R.string.vf_qr_picker_sat),
                valueText = "${(sat * 100f).roundToInt()}%",
                value = sat,
                valueRange = 0f..1f,
                brush = Brush.horizontalGradient(
                    listOf(
                        Color(AndroidColor.HSVToColor(floatArrayOf(hue, 0f, value))),
                        Color(AndroidColor.HSVToColor(floatArrayOf(hue, 1f, value))),
                    ),
                ),
                onValueChange = { isEditingHex = false; sat = it },
            )
            ColorGradientSliderRow(
                label = stringResource(R.string.vf_qr_picker_bright),
                valueText = "${(value * 100f).roundToInt()}%",
                value = value,
                valueRange = 0f..1f,
                brush = Brush.horizontalGradient(
                    listOf(Color.Black, Color(AndroidColor.HSVToColor(floatArrayOf(hue, sat, 1f)))),
                ),
                onValueChange = { isEditingHex = false; value = it },
            )
            val baseRgb = AndroidColor.HSVToColor(floatArrayOf(hue, sat, value)) and 0x00FFFFFF
            ColorGradientSliderRow(
                label = stringResource(R.string.vf_qr_opacity),
                valueText = if (alpha == 0) "0% (Transparent)" else "${(alpha * 100f / 255f).roundToInt()}%",
                value = alpha.toFloat(),
                valueRange = 0f..255f,
                brush = Brush.horizontalGradient(
                    listOf(Color(baseRgb), Color(baseRgb or (0xFF shl 24))),
                ),
                checkerboard = true,
                onValueChange = { isEditingHex = false; alpha = it.roundToInt().coerceIn(0, 255) },
            )

            // Quick swatches (48dp touch targets)
            Text(
                text = stringResource(R.string.vf_qr_picker_presets),
                style = MaterialTheme.typography.labelLargeEmphasized,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                CURATED_PRESETS.forEach { (presetInt, name) ->
                    val isSelected = selectedColorInt == presetInt
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable {
                                isEditingHex = false
                                val hsv = FloatArray(3)
                                AndroidColor.colorToHSV(presetInt, hsv)
                                hue = hsv[0].coerceIn(0f, 359f)
                                sat = hsv[1].coerceIn(0f, 1f)
                                value = hsv[2].coerceIn(0f, 1f)
                                alpha = AndroidColor.alpha(presetInt)
                            }
                            .semantics { contentDescription = name },
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .border(
                                    width = if (isSelected) 2.5.dp else 1.dp,
                                    color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                    shape = RoundedCornerShape(10.dp),
                                ),
                        ) {
                            if (AndroidColor.alpha(presetInt) < 255) {
                                QrCheckerboard(Modifier.fillMaxSize(), cellSize = 6.dp)
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(Color(presetInt)),
                            )
                        }
                    }
                }
            }

            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.vf_common_cancel))
                }
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = { onApply(selectedColorInt) },
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.vf_common_apply))
                }
            }
        }
    }
}

@Composable
private fun SwatchTile(label: String, colorInt: Int, modifier: Modifier = Modifier) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(40.dp)
                .clip(RoundedCornerShape(12.dp))
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp)),
        ) {
            if (AndroidColor.alpha(colorInt) < 255) {
                QrCheckerboard(Modifier.fillMaxSize(), cellSize = 6.dp)
            }
            Box(Modifier.fillMaxSize().background(Color(colorInt)))
        }
    }
}

@Composable
private fun ColorGradientSliderRow(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    brush: Brush,
    checkerboard: Boolean = false,
    onValueChange: (Float) -> Unit,
) {
    val sliderState = remember(valueRange) {
        SliderState(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            trackRange = valueRange,
        )
    }
    LaunchedEffect(value) {
        val clamped = value.coerceIn(valueRange.start, valueRange.endInclusive)
        if (kotlin.math.abs(sliderState.value - clamped) > 0.001f) {
            sliderState.value = clamped
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface)
            Text(
                valueText,
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.fillMaxWidth().height(48.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(14.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(7.dp)),
            ) {
                if (checkerboard) QrCheckerboard(Modifier.fillMaxSize(), cellSize = 5.dp)
                Box(Modifier.fillMaxSize().background(brush))
            }
            val haptics = rememberVfSliderHaptics()
            Slider(
                state = sliderState,
                onValueChange = { next ->
                    val clamped = next.coerceIn(valueRange.start, valueRange.endInclusive)
                    sliderState.value = clamped
                    haptics.onValueChanged(clamped, valueRange, buckets = 24)
                    onValueChange(clamped)
                },
                onValueChangeFinished = { haptics.reset() },
                colors = SliderDefaults.colors(
                    activeTrackColor = Color.Transparent,
                    inactiveTrackColor = Color.Transparent,
                    thumbColor = MaterialTheme.colorScheme.primary,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

private fun formatHex(color: Int): String = if (((color ushr 24) and 0xFF) == 255) {
    String.format(Locale.US, "#%06X", color and 0x00FFFFFF)
} else {
    String.format(Locale.US, "#%08X", color)
}

internal fun calculateWcagContrast(foreground: Int, background: Int): Float {
    fun lum(c: Int): Float {
        fun ch(v: Int): Float {
            val s = v / 255f
            return if (s <= 0.03928f) s / 12.92f else ((s + 0.055) / 1.055).pow(2.4).toFloat()
        }
        val r = (c ushr 16) and 0xFF
        val g = (c ushr 8) and 0xFF
        val b = c and 0xFF
        return 0.2126f * ch(r) + 0.7152f * ch(g) + 0.0722f * ch(b)
    }
    val l1 = lum(foreground)
    val l2 = lum(background)
    return (maxOf(l1, l2) + 0.05f) / (minOf(l1, l2) + 0.05f)
}
