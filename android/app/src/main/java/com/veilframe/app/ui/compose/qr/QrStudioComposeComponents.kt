@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.veilframe.app.ui.compose.qr

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.veilframe.app.R
import com.veilframe.app.ui.compose.components.rememberVfSliderHaptics
import com.veilframe.app.ui.compose.components.vfPressScale
import java.util.Locale
import kotlin.math.abs

@Composable
internal fun QrSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLargeEmphasized,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        trailing?.invoke()
    }
}

@Composable
internal fun QrCheckerboard(
    modifier: Modifier = Modifier,
    cellSize: Dp = 8.dp,
) {
    val c1 = MaterialTheme.colorScheme.surfaceContainerHighest
    val c2 = MaterialTheme.colorScheme.surfaceContainerLow
    val density = androidx.compose.ui.platform.LocalDensity.current
    val stepPx = with(density) { cellSize.toPx().coerceAtLeast(4f).toInt() }
    val shaderBrush = remember(c1, c2, stepPx) {
        val tile = Bitmap.createBitmap(stepPx * 2, stepPx * 2, Bitmap.Config.ARGB_8888)
        val c1Argb = android.graphics.Color.argb((c1.alpha * 255).toInt(), (c1.red * 255).toInt(), (c1.green * 255).toInt(), (c1.blue * 255).toInt())
        val c2Argb = android.graphics.Color.argb((c2.alpha * 255).toInt(), (c2.red * 255).toInt(), (c2.green * 255).toInt(), (c2.blue * 255).toInt())
        val px = IntArray(tile.width * tile.height)
        for (y in 0 until tile.height) {
            val rowBlock = if (y < stepPx) 0 else 1
            val rowOffset = y * tile.width
            for (x in 0 until tile.width) {
                val colBlock = if (x < stepPx) 0 else 1
                px[rowOffset + x] = if ((rowBlock + colBlock) and 1 == 0) c1Argb else c2Argb
            }
        }
        tile.setPixels(px, 0, tile.width, 0, 0, tile.width, tile.height)
        val shader = android.graphics.BitmapShader(tile, android.graphics.Shader.TileMode.REPEAT, android.graphics.Shader.TileMode.REPEAT)
        androidx.compose.ui.graphics.ShaderBrush(shader)
    }
    Box(modifier = modifier.background(shaderBrush))
}

/**
 * Non-clipping color swatch tile displaying a live color dot (with checkerboard for alpha < 255),
 * short readable label, and tabular hex readout. Eliminates narrow button truncation.
 */
@Composable
internal fun QrColorSwatchTile(
    label: String,
    colorInt: Int,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    onClear: (() -> Unit)? = null,
) {
    val isTransparent = AndroidColor.alpha(colorInt) == 0
    val hexText = when {
        isTransparent -> "Transparent"
        AndroidColor.alpha(colorInt) < 255 -> String.format(Locale.US, "#%08X", colorInt)
        else -> String.format(Locale.US, "#%06X", 0xFFFFFF and colorInt)
    }
    val interactionSource = remember { MutableInteractionSource() }
    val borderColor by animateColorAsState(
        targetValue = if (onClear != null) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.outlineVariant,
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "qr_swatch_border",
    )
    Surface(
        onClick = onClick,
        interactionSource = interactionSource,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(16.dp),
        modifier = modifier
            .heightIn(min = 56.dp)
            .vfPressScale(interactionSource, pressedScale = 0.97f),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .border(1.dp, borderColor, CircleShape),
            ) {
                if (AndroidColor.alpha(colorInt) < 255) {
                    QrCheckerboard(modifier = Modifier.fillMaxSize(), cellSize = 5.dp)
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(colorInt)),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMediumEmphasized,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = hexText,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontFeatureSettings = "tnum",
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (onClear != null) {
                IconButton(
                    onClick = onClear,
                    shapes = IconButtonDefaults.shapes(),
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_close),
                        contentDescription = stringResource(R.string.vf_qr_reset_named_cd, label),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}

@Composable
internal fun QrLabeledSlider(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int = 0,
    enabled: Boolean = true,
    sliderKey: Any = label,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: (() -> Unit)? = null,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                shape = RoundedCornerShape(8.dp),
            ) {
                Text(
                    text = valueText,
                    style = MaterialTheme.typography.labelMediumEmphasized.copy(fontFeatureSettings = "tnum"),
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    maxLines = 1,
                )
            }
        }
        val sliderState = remember(sliderKey, valueRange, steps) {
            SliderState(
                value = value.coerceIn(valueRange.start, valueRange.endInclusive),
                steps = steps,
                trackRange = valueRange,
            )
        }
        val haptics = rememberVfSliderHaptics()
        LaunchedEffect(value) {
            val clamped = value.coerceIn(valueRange.start, valueRange.endInclusive)
            if (abs(sliderState.value - clamped) > 0.001f) {
                sliderState.value = clamped
            }
        }
        Slider(
            state = sliderState,
            onValueChange = { next ->
                val clamped = next.coerceIn(valueRange.start, valueRange.endInclusive)
                sliderState.value = clamped
                haptics.onValueChanged(clamped, valueRange, buckets = if (steps in 1..40) steps + 1 else 20)
                onValueChange(clamped)
            },
            onValueChangeFinished = {
                haptics.reset()
                onValueChangeFinished?.invoke()
            },
            enabled = enabled,
            modifier = Modifier.fillMaxWidth().testTag("qr_slider_$sliderKey").keepQrHorizontalDrag(),
        )
    }
}

/** Calm toggle row keeping its container & text neutral while the Switch indicates on/off. */
@Composable
internal fun QrOptionToggleRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    index: Int = 0,
    count: Int = 1,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    SegmentedListItem(
        checked = checked,
        onCheckedChange = onCheckedChange,
        enabled = enabled,
        shapes = ListItemDefaults.segmentedShapes(index = index, count = count),
        colors = ListItemDefaults.segmentedColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            selectedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            contentColor = MaterialTheme.colorScheme.onSurface,
            selectedContentColor = MaterialTheme.colorScheme.onSurface,
            supportingContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            selectedSupportingContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            trailingContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            selectedTrailingContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        ),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
        modifier = Modifier.heightIn(min = 48.dp),
        supportingContent = if (!subtitle.isNullOrBlank()) {
            { Text(subtitle, style = MaterialTheme.typography.bodySmall) }
        } else {
            null
        },
        trailingContent = {
            Switch(checked = checked, onCheckedChange = null, enabled = enabled, modifier = Modifier.keepQrHorizontalDrag())
        },
    ) {
        Text(title, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun <T> QrConnectedToggleRow(
    options: List<T>,
    selected: T,
    labelOf: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
    ) {
        options.forEachIndexed { index, option ->
            ToggleButton(
                checked = option == selected,
                onCheckedChange = { if (it) onSelect(option) },
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                shapes = when (index) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                },
                colors = ToggleButtonDefaults.colors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    checkedContainerColor = MaterialTheme.colorScheme.primary,
                    checkedContentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .semantics { role = Role.RadioButton },
            ) {
                Text(
                    text = labelOf(option),
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
internal fun <T> QrChipStrip(
    options: List<T>,
    selected: T,
    labelOf: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .keepQrHorizontalDrag()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        options.forEach { option ->
            ToggleButton(
                checked = option == selected,
                onCheckedChange = { if (it) onSelect(option) },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                colors = ToggleButtonDefaults.colors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    checkedContainerColor = MaterialTheme.colorScheme.primary,
                    checkedContentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .semantics { role = Role.RadioButton },
            ) {
                Text(
                    text = labelOf(option),
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
internal fun QrMediaTile(
    label: String,
    bitmap: Bitmap?,
    modifier: Modifier = Modifier,
    isAnimated: Boolean = false,
    onPick: () -> Unit,
    onRemove: () -> Unit,
) {
    val hasMedia = bitmap != null && !bitmap.isRecycled
    val imageBitmap = remember(bitmap) {
        if (hasMedia) runCatching { bitmap.asImageBitmap() }.getOrNull() else null
    }
    val interactionSource = remember { MutableInteractionSource() }
    val thumbBg by animateColorAsState(
        targetValue = if (hasMedia) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "qr_media_thumb_bg",
    )
    Surface(
        onClick = onPick,
        interactionSource = interactionSource,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(16.dp),
        modifier = modifier
            .heightIn(min = 66.dp)
            .vfPressScale(interactionSource, pressedScale = 0.97f),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(thumbBg),
            ) {
                if (imageBitmap != null) {
                    Image(
                        bitmap = imageBitmap,
                        contentDescription = label,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Icon(
                        painter = painterResource(R.drawable.ic_tab_image),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = when {
                        isAnimated -> "Animated"
                        hasMedia -> "Selected"
                        else -> "Tap to pick"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (hasMedia) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (hasMedia) {
                IconButton(
                    onClick = onRemove,
                    shapes = IconButtonDefaults.shapes(),
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_close),
                        contentDescription = stringResource(R.string.vf_qr_remove_named_cd, label),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}
