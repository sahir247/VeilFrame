@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.veilframe.app.ui.compose.qr

import android.graphics.Color as AndroidColor
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import com.veilframe.app.ui.compose.components.VfExpressiveReveal
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.veilframe.app.R
import com.veilframe.app.qr.GenerationMode
import com.veilframe.app.qr.QrStyle
import com.veilframe.app.qr.model.ErrorCorrectionChoice
import com.veilframe.app.qr.model.FinderStyle
import com.veilframe.app.qr.model.FunctionType
import com.veilframe.app.qr.model.GradientType
import com.veilframe.app.qr.model.ImageColorStrategy
import com.veilframe.app.qr.model.ImageScaleMode
import com.veilframe.app.qr.model.LineDirection
import com.veilframe.app.qr.model.LineVariant
import com.veilframe.app.qr.model.LogoShape
import com.veilframe.app.qr.model.ModuleShape
import com.veilframe.app.qr.model.QrPresetFormatter
import com.veilframe.app.qr.model.ResampleDitherMode
import com.veilframe.app.qr.model.VeilFunctionDataStyle
import com.veilframe.app.qr.model.VeilFunctionType
import com.veilframe.app.qr.registry.QrStyleRegistry
import com.veilframe.app.qr.renderer.RngMode
import com.veilframe.app.qr.ui.QrStudioViewModel
import java.util.Locale

@Composable
internal fun QrColorsMediaTab(
    state: QrStudioViewModel.UiState,
    vm: QrStudioViewModel,
    actions: QrStudioActions,
) {
    val styleDef = QrStyleRegistry.get(state.style)
    val hasAnyAnim = (!state.isAsciiSymbols && state.animatedFrames.size > 1) || state.logoAnimatedFrames.size > 1
    // Image Mask drives data/finder colors via its own promoted controls inside the Style tab.
    val showForegroundSwatch = styleDef.supportsForegroundColor && state.style != QrStyle.IMAGE
    val showMediaRow = styleDef.supportsSourceImage || styleDef.supportsBackgroundImage || styleDef.supportsBackdropCard

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (state.isAscii) {
            Text(stringResource(if (state.isAsciiSymbols) R.string.vf_qr_ascii_symbols_hint else R.string.vf_qr_ascii_palette), style = MaterialTheme.typography.bodySmall)
        } else {
            QrSectionHeader(stringResource(R.string.vf_qr_palette))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (showForegroundSwatch) {
                    QrColorSwatchTile(
                        label = stringResource(R.string.vf_qr_foreground),
                        colorInt = state.foreground,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            actions.onPickColor(state.foreground, state.background, true) { vm.updateForeground(it) }
                        },
                    )
                }
                QrColorSwatchTile(
                    label = stringResource(R.string.vf_qr_background),
                    colorInt = state.background,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        actions.onPickColor(state.background, state.foreground, false) { vm.updateBackground(it) }
                    },
                )
            }
        }
        if (state.style == QrStyle.IMAGE || state.style == QrStyle.IMAGE_FILL) {
            Text(
                text = stringResource(
                    if (state.style == QrStyle.IMAGE) R.string.vf_qr_image_mask_color_hint else R.string.vf_qr_image_fill_color_hint,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (styleDef.supportsGradients) {
            QrSectionHeader(
                title = stringResource(R.string.vf_qr_gradient),
                trailing = if (state.gradientType != GradientType.NONE) {
                    {
                        TextButton(onClick = { vm.updateGradient(null, null, GradientType.NONE) }) { Text(stringResource(R.string.vf_common_clear)) }
                    }
                } else null,
            )
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    QrConnectedToggleRow(
                        options = listOf(GradientType.NONE, GradientType.LINEAR, GradientType.RADIAL, GradientType.SWEEP),
                        selected = state.gradientType,
                        labelOf = { it.name.lowercase(Locale.US).replaceFirstChar { c -> c.uppercase() } },
                        onSelect = { vm.updateGradient(state.gradientStart, state.gradientEnd, it) },
                    )
                    VfExpressiveReveal(visible = state.gradientType != GradientType.NONE) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            QrColorSwatchTile(stringResource(R.string.vf_qr_lbl_start), state.gradientStart ?: state.foreground, Modifier.weight(1f), onClick = {
                                actions.onPickColor(state.gradientStart ?: state.foreground, state.background, true) {
                                    vm.updateGradient(it, state.gradientEnd ?: state.foreground, state.gradientType)
                                }
                            })
                            QrColorSwatchTile(stringResource(R.string.vf_qr_lbl_end), state.gradientEnd ?: state.foreground, Modifier.weight(1f), onClick = {
                                actions.onPickColor(state.gradientEnd ?: state.foreground, state.background, true) {
                                    vm.updateGradient(state.gradientStart ?: state.foreground, it, state.gradientType)
                                }
                            })
                        }
                    }
                }
            }
        }

        QrSectionHeader(stringResource(R.string.vf_qr_media_assets))
        val hasPrimaryMedia = state.logo != null || state.logoAnimatedFrames.isNotEmpty() ||
            state.sourceImage != null || state.animatedFrames.isNotEmpty()
        if (hasPrimaryMedia) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                QrMediaTile(
                    label = stringResource(R.string.vf_qr_lbl_logo),
                    bitmap = state.logo ?: state.logoAnimatedFrames.firstOrNull(),
                    modifier = Modifier.fillMaxWidth(),
                    isAnimated = state.logoAnimatedFrames.size > 1,
                    onPick = actions.onPickLogo,
                    onRemove = actions.onRemoveLogo,
                )
                if (!state.isAsciiSymbols && styleDef.supportsSourceImage) {
                    QrMediaTile(
                        label = stringResource(R.string.vf_qr_lbl_source),
                        bitmap = state.sourceImage ?: state.animatedFrames.firstOrNull()?.bitmap,
                        modifier = Modifier.fillMaxWidth(),
                        isAnimated = state.animatedFrames.size > 1,
                        onPick = actions.onPickSource,
                        onRemove = actions.onRemoveSource,
                    )
                }
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                QrMediaTile(
                    label = stringResource(R.string.vf_qr_lbl_logo),
                    bitmap = state.logo ?: state.logoAnimatedFrames.firstOrNull(),
                    modifier = Modifier.weight(1f),
                    isAnimated = state.logoAnimatedFrames.size > 1,
                    onPick = actions.onPickLogo,
                    onRemove = actions.onRemoveLogo,
                )
                if (!state.isAsciiSymbols && styleDef.supportsSourceImage) {
                    QrMediaTile(
                        label = stringResource(R.string.vf_qr_lbl_source),
                        bitmap = state.sourceImage ?: state.animatedFrames.firstOrNull()?.bitmap,
                        modifier = Modifier.weight(1f),
                        isAnimated = state.animatedFrames.size > 1,
                        onPick = actions.onPickSource,
                        onRemove = actions.onRemoveSource,
                    )
                }
            }
        }
        if (showMediaRow && !state.isAscii && (styleDef.supportsBackgroundImage || styleDef.supportsBackdropCard)) {
            val hasSecondaryMedia = state.backgroundImage != null || state.backdropImage != null
            if (hasSecondaryMedia) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (styleDef.supportsBackgroundImage) {
                        QrMediaTile(
                            label = stringResource(R.string.vf_qr_lbl_bg_photo),
                            bitmap = state.backgroundImage,
                            modifier = Modifier.fillMaxWidth(),
                            isAnimated = false,
                            onPick = actions.onPickBgPhoto,
                            onRemove = actions.onRemoveBgPhoto,
                        )
                    }
                    if (styleDef.supportsBackdropCard) {
                        QrMediaTile(
                            label = stringResource(R.string.vf_qr_lbl_backdrop),
                            bitmap = state.backdropImage,
                            modifier = Modifier.fillMaxWidth(),
                            isAnimated = false,
                            onPick = actions.onPickBackdrop,
                            onRemove = actions.onRemoveBackdrop,
                        )
                    }
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (styleDef.supportsBackgroundImage) {
                        QrMediaTile(
                            label = stringResource(R.string.vf_qr_lbl_bg_photo),
                            bitmap = state.backgroundImage,
                            modifier = Modifier.weight(1f),
                            isAnimated = false,
                            onPick = actions.onPickBgPhoto,
                            onRemove = actions.onRemoveBgPhoto,
                        )
                    }
                    if (styleDef.supportsBackdropCard) {
                        QrMediaTile(
                            label = stringResource(R.string.vf_qr_lbl_backdrop),
                            bitmap = state.backdropImage,
                            modifier = Modifier.weight(1f),
                            isAnimated = false,
                            onPick = actions.onPickBackdrop,
                            onRemove = actions.onRemoveBackdrop,
                        )
                    }
                }
            }
        }

        AnimatedVisibility(visible = state.logo != null || state.logoAnimatedFrames.isNotEmpty()) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    QrSectionHeader(stringResource(R.string.vf_qr_logo_settings))
                    QrConnectedToggleRow(
                        options = listOf(LogoShape.SQUIRCLE, LogoShape.CIRCLE, LogoShape.SQUARE),
                        selected = state.logoShape,
                        labelOf = { it.name.lowercase(Locale.US).replaceFirstChar { c -> c.uppercase() } },
                        onSelect = { vm.updateLogoShape(it) },
                    )
                    QrLabeledSlider(stringResource(R.string.vf_is_size), "${(state.logoFraction * 100).toInt()}%", state.logoFraction * 100f, 10f..33f, sliderKey = "logo_sz", onValueChange = { vm.updateLogoFraction(it / 100f) })
                    QrLabeledSlider(stringResource(R.string.vf_qr_opacity), "${(state.logoAlpha * 100).toInt()}%", state.logoAlpha * 100f, 10f..100f, sliderKey = "logo_op", onValueChange = { vm.updateLogoAlpha(it / 100f) })
                    QrLabeledSlider(stringResource(R.string.vf_qr_lbl_border_width), "${state.logoBorderWidth.toInt()}dp", state.logoBorderWidth.coerceIn(0f, 32f), 0f..32f, sliderKey = "logo_bw", onValueChange = { vm.updateLogoBorderWidth(it) })
                    QrColorSwatchTile(stringResource(R.string.vf_qr_lbl_border_color), state.logoBorderColor ?: state.background, Modifier.fillMaxWidth(), onClick = {
                        actions.onPickColor(state.logoBorderColor ?: state.background, state.foreground, false) { vm.updateLogoBorderColor(it) }
                    })
                    QrConnectedToggleRow(
                        options = SCALE_MODES.map { it.first },
                        selected = state.logoScaleMode,
                        labelOf = { m -> SCALE_MODES.first { it.first == m }.second },
                        onSelect = { vm.updateLogoScaleMode(it) },
                    )
                }
            }
        }

        VfExpressiveReveal(visible = styleDef.supportsBackgroundImage && state.backgroundImage != null) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    QrLabeledSlider(stringResource(R.string.vf_qr_lbl_bg_photo_opacity), "${(state.backgroundImageAlpha * 100).toInt()}%", state.backgroundImageAlpha * 100f, 5f..100f, sliderKey = "bg_op", onValueChange = { vm.updateBackgroundImageAlpha(it / 100f) })
                }
            }
        }

        if (styleDef.supportsBackdropCard) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    QrSectionHeader(stringResource(R.string.vf_qr_backdrop_frame))
                    QrColorSwatchTile(
                        label = stringResource(R.string.vf_qr_lbl_frame_color),
                        colorInt = state.backdropColor ?: state.background,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            actions.onPickColor(state.backdropColor ?: state.background, state.foreground, false) { vm.updateBackdropColor(it) }
                        },
                        onClear = if (state.backdropColor != null) { { vm.updateBackdropColor(null) } } else null,
                    )
                    QrLabeledSlider(stringResource(R.string.vf_qr_lbl_corner_radius), "${state.backdropCornerRadius.toInt()}dp", state.backdropCornerRadius.coerceIn(0f, 64f), 0f..64f, sliderKey = "bd_rad", onValueChange = { vm.updateBackdropRadius(it) })
                    if (state.backdropImage != null) {
                        QrLabeledSlider(stringResource(R.string.vf_qr_lbl_image_opacity), "${(state.backdropImageAlpha * 100).toInt()}%", state.backdropImageAlpha * 100f, 0f..100f, sliderKey = "bd_op", onValueChange = { vm.updateBackdropImageAlpha(it / 100f) })
                        QrConnectedToggleRow(
                            options = SCALE_MODES.map { it.first },
                            selected = state.backdropImageScaleMode,
                            labelOf = { m -> SCALE_MODES.first { it.first == m }.second },
                            onSelect = { vm.updateBackdropScaleMode(it) },
                        )
                    }
                }
            }
        }

        QrSectionHeader(stringResource(R.string.vf_qr_motion_section))
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier.fillMaxWidth().keepQrHorizontalDrag(),
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!state.isAsciiSymbols && styleDef.supportsAnimatedSource) {
                        FilledTonalButton(
                            onClick = actions.onPickAnimatedSource,
                            shapes = ButtonDefaults.shapes(),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        ) {
                            Text(
                                stringResource(R.string.vf_qr_anim_source),
                                maxLines = 2,
                                textAlign = TextAlign.Center,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    FilledTonalButton(
                        onClick = actions.onPickAnimatedLogo,
                        shapes = ButtonDefaults.shapes(),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    ) {
                        Text(
                            stringResource(R.string.vf_qr_anim_logo),
                            maxLines = 2,
                            textAlign = TextAlign.Center,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (hasAnyAnim) {
                    TextButton(
                        onClick = actions.onClearAnimation,
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    ) { Text(stringResource(R.string.vf_qr_clear_anim)) }
                }
                QrLabeledSlider(
                    label = stringResource(R.string.vf_qr_lbl_max_frames),
                    valueText = "${state.maxAnimationFrames}f",
                    value = state.maxAnimationFrames.toFloat().coerceIn(12f, 360f),
                    valueRange = 12f..360f,
                    sliderKey = "anim_max_f",
                    onValueChange = { vm.updateMaxAnimationFrames(it.toInt()) },
                    onValueChangeFinished = actions.onReimportAnimatedMediaForLimit,
                )
                val verifyLimit = com.veilframe.app.qr.exporter.AnimatedArtifactVerifier.frameLimit(state.outputSize)
                val maxTotalFrames = com.veilframe.app.qr.exporter.AnimatedArtifactVerifier.MAX_FRAMES
                val sampledMin = com.veilframe.app.qr.exporter.AnimatedArtifactVerifier.SAMPLED_MIN_UNIFORM_FRAMES
                val sampledMax = com.veilframe.app.qr.exporter.AnimatedArtifactVerifier.SAMPLED_MAX_UNIFORM_FRAMES
                val estMiB = if (state.verifyAllAnimationFrames) {
                    ((minOf(state.maxAnimationFrames, verifyLimit).coerceAtLeast(1) + 1L) *
                        com.veilframe.app.qr.exporter.AnimatedArtifactVerifier.bytesPerFrame(state.outputSize)) / (1024L * 1024L)
                } else {
                    com.veilframe.app.qr.exporter.AnimatedArtifactVerifier.sampledDiskRequirement(
                        0L,
                        state.outputSize,
                        state.maxAnimationFrames.coerceAtLeast(1),
                    ) / (1024L * 1024L)
                }
                QrOptionToggleRow(
                    title = "Verify every frame",
                    subtitle = "Slower; default stream-checks all frames, decodes $sampledMin–$sampledMax keyframes, and probes brief blips",
                    checked = state.verifyAllAnimationFrames,
                    onCheckedChange = vm::updateVerifyAllAnimationFrames,
                )
                val note = buildString {
                    append(
                        when {
                            !styleDef.supportsAnimatedSource && state.animatedFrames.size > 1 ->
                                "${styleDef.displayName} uses animated Logo only; switch to Image Mask, Fill, or Dither for full-canvas video."
                            !styleDef.supportsAnimatedSource ->
                                "Animated Logo works on all styles. Pick Image Mask / Fill / Dither for video backdrops."
                            hasAnyAnim ->
                                "Loaded ${maxOf(state.animatedFrames.size, state.logoAnimatedFrames.size)} frame(s) (${state.previewAnimatedFrames.size} in preview loop)."
                            else -> "Import a GIF, WebP, or short video to loop inside the QR code."
                        }
                    )
                    if (state.verifyAllAnimationFrames) {
                        append("\nAt ${state.outputSize}px, full verification checks up to $maxTotalFrames frame(s) in batches of $verifyLimit (~${estMiB} MiB temp space).")
                    } else {
                        append("\nAt ${state.outputSize}px, sampled verification stream-checks all frames (≤$maxTotalFrames) and decodes $sampledMin–$sampledMax keyframes (≤0.93s gap at 15 fps, ~${estMiB} MiB temp space).")
                    }
                }
                Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun QrGeometryTab(
    state: QrStudioViewModel.UiState,
    vm: QrStudioViewModel,
    actions: QrStudioActions,
) {
    val styleDef = QrStyleRegistry.get(state.style)
    val supportsPositionSize = state.style != QrStyle.D25 &&
        state.style != QrStyle.IMAGE_FILL &&
        state.style != QrStyle.RANDOM_RECTANGLE
    val showDataSection = styleDef.supportsDataShape || styleDef.supportsDataScale
    val showFinderSection = styleDef.supportsFinderStyle || styleDef.supportsFinderColors || supportsPositionSize
    val showShapesCard = showDataSection || showFinderSection || styleDef.supportsTimingAndAlignment

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                QrSectionHeader(stringResource(R.string.vf_qr_output_res))
                QrConnectedToggleRow(
                    options = listOf(256, 512, 1024, 2048, 4096),
                    selected = state.outputSize,
                    labelOf = { "${it}" },
                    onSelect = { vm.updateOutputSize(it) },
                )
                QrSectionHeader(stringResource(R.string.vf_qr_ec))
                QrConnectedToggleRow(
                    options = listOf(
                        ErrorCorrectionChoice.AUTO,
                        ErrorCorrectionChoice.L,
                        ErrorCorrectionChoice.M,
                        ErrorCorrectionChoice.Q,
                        ErrorCorrectionChoice.H,
                    ),
                    selected = state.ecChoice,
                    labelOf = { if (it == ErrorCorrectionChoice.AUTO) "Auto" else it.name },
                    onSelect = { vm.updateErrorCorrection(it) },
                )
                QrSectionHeader(stringResource(R.string.vf_qr_engine_profile))
                QrConnectedToggleRow(
                    options = listOf(GenerationMode.PARITY_EF, GenerationMode.SAFE, GenerationMode.ARTISTIC_ENGINE),
                    selected = state.generationMode,
                    labelOf = {
                        when (it) {
                            GenerationMode.PARITY_EF -> "Default"
                            GenerationMode.SAFE -> "Safe"
                            GenerationMode.ARTISTIC_ENGINE -> "Artistic"
                        }
                    },
                    onSelect = { vm.updateGenerationMode(it) },
                )
                Text(
                    text = stringResource(R.string.vf_qr_default_profile_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier.fillMaxWidth().keepQrHorizontalDrag(),
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val effQz = vm.resolveEffectiveQuietZone()
                QrLabeledSlider(
                    label = stringResource(R.string.vf_qr_lbl_quiet_zone),
                    valueText = if (state.quietZoneChoice != null) "${state.quietZoneChoice} mod" else "$effQz mod (auto)",
                    value = effQz.toFloat().coerceIn(0f, 10f),
                    valueRange = 0f..10f,
                    steps = 9,
                    enabled = !state.useAsymmetricQuietZone,
                    sliderKey = "qz_all",
                    onValueChange = { vm.updateQuietZone(it.toInt()) },
                )
                QrOptionToggleRow(
                    title = stringResource(R.string.vf_qr_asym_margins),
                    checked = state.useAsymmetricQuietZone,
                    onCheckedChange = { vm.updateAsymmetricQuietZone(it, state.quietZoneLeft, state.quietZoneTop, state.quietZoneRight, state.quietZoneBottom) },
                )
                VfExpressiveReveal(visible = state.useAsymmetricQuietZone) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        QrLabeledSlider(stringResource(R.string.vf_qr_lbl_left), String.format(Locale.US, "%.1f", state.quietZoneLeft), state.quietZoneLeft, 0f..10f, sliderKey = "qz_l", onValueChange = { vm.updateAsymmetricQuietZone(true, it, state.quietZoneTop, state.quietZoneRight, state.quietZoneBottom) })
                        QrLabeledSlider(stringResource(R.string.vf_qr_lbl_top), String.format(Locale.US, "%.1f", state.quietZoneTop), state.quietZoneTop, 0f..10f, sliderKey = "qz_t", onValueChange = { vm.updateAsymmetricQuietZone(true, state.quietZoneLeft, it, state.quietZoneRight, state.quietZoneBottom) })
                        QrLabeledSlider(stringResource(R.string.vf_qr_lbl_right), String.format(Locale.US, "%.1f", state.quietZoneRight), state.quietZoneRight, 0f..10f, sliderKey = "qz_r", onValueChange = { vm.updateAsymmetricQuietZone(true, state.quietZoneLeft, state.quietZoneTop, it, state.quietZoneBottom) })
                        QrLabeledSlider(stringResource(R.string.vf_qr_lbl_bottom), String.format(Locale.US, "%.1f", state.quietZoneBottom), state.quietZoneBottom, 0f..10f, sliderKey = "qz_b", onValueChange = { vm.updateAsymmetricQuietZone(true, state.quietZoneLeft, state.quietZoneTop, state.quietZoneRight, it) })
                    }
                }
            }
        }

        if (state.isAscii) {
            Text(stringResource(if (state.isAsciiSymbols) R.string.vf_qr_ascii_symbols_hint else R.string.vf_qr_ascii_shapes), style = MaterialTheme.typography.bodySmall)
        } else if (showShapesCard) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (showDataSection) {
                        QrSectionHeader(stringResource(R.string.vf_qr_data_modules))
                        if (styleDef.supportsDataShape) {
                            QrChipStrip(MODULE_SHAPES.map { it.first }, state.dataShape, { s -> MODULE_SHAPES.first { it.first == s }.second }, { vm.updateDataShape(it) })
                        }
                        if (styleDef.supportsDataScale) {
                            QrLabeledSlider(stringResource(R.string.vf_qr_lbl_data_scale), "${(state.dataScale * 100).toInt()}%", state.dataScale.coerceIn(0.1f, 1f) * 100f, 10f..100f, sliderKey = "data_sc", onValueChange = { vm.updateDataScale(it / 100f) })
                        }
                    }

                    if (showFinderSection) {
                        QrSectionHeader(stringResource(R.string.vf_qr_finder_patterns))
                        if (styleDef.supportsFinderStyle) {
                            QrChipStrip(FINDER_STYLES.map { it.first }, state.finderStyle, { s -> FINDER_STYLES.first { it.first == s }.second }, { vm.updateFinderStyle(it) })
                        }
                        if (supportsPositionSize) {
                            QrLabeledSlider(stringResource(R.string.vf_qr_lbl_finder_size), "${(state.positionSize * 100).toInt()}%", state.positionSize.coerceIn(0.5f, 1.5f) * 100f, 50f..150f, sliderKey = "pos_sc", onValueChange = { vm.updatePositionSize(it / 100f) })
                        }
                        if (styleDef.supportsFinderColors) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                QrColorSwatchTile(stringResource(R.string.vf_qr_lbl_outer), state.finderOuterColor ?: state.foreground, Modifier.weight(1f), onClick = {
                                    actions.onPickColor(state.finderOuterColor ?: state.foreground, state.background, true) { vm.updateFinderColors(it, state.finderInnerColor) }
                                }, onClear = if (state.finderOuterColor != null) { { vm.updateFinderColors(null, state.finderInnerColor) } } else null)
                                QrColorSwatchTile(stringResource(R.string.vf_qr_lbl_inner), state.finderInnerColor ?: state.foreground, Modifier.weight(1f), onClick = {
                                    actions.onPickColor(state.finderInnerColor ?: state.foreground, state.background, true) { vm.updateFinderColors(state.finderOuterColor, it) }
                                }, onClear = if (state.finderInnerColor != null) { { vm.updateFinderColors(state.finderOuterColor, null) } } else null)
                            }
                        }
                    }

                    if (styleDef.supportsTimingAndAlignment) {
                        QrSectionHeader(stringResource(R.string.vf_qr_timing_pattern))
                        QrChipStrip(MODULE_SHAPES.map { it.first }, state.timingShape, { s -> MODULE_SHAPES.first { it.first == s }.second }, { vm.updateTimingShape(it) })
                        QrLabeledSlider(stringResource(R.string.vf_qr_lbl_timing_size), "${(state.timingSize * 100).toInt()}%", state.timingSize.coerceIn(0.2f, 1.5f) * 100f, 20f..150f, sliderKey = "tim_sc", onValueChange = { vm.updateTimingSize(it / 100f) })
                        QrColorSwatchTile(stringResource(R.string.vf_qr_lbl_timing_color), state.timingColor ?: state.foreground, Modifier.fillMaxWidth(), onClick = {
                            actions.onPickColor(state.timingColor ?: state.foreground, state.background, true) { vm.updateTimingColor(it) }
                        }, onClear = if (state.timingColor != null) { { vm.updateTimingColor(null) } } else null)
                        QrOptionToggleRow(stringResource(R.string.vf_qr_timing_white_only), checked = state.timingOnlyWhite, onCheckedChange = { vm.updateTimingOnlyWhite(it) })

                        QrSectionHeader(stringResource(R.string.vf_qr_align_pattern))
                        QrChipStrip(MODULE_SHAPES.map { it.first }, state.alignShape, { s -> MODULE_SHAPES.first { it.first == s }.second }, { vm.updateAlignShape(it) })
                        QrLabeledSlider(stringResource(R.string.vf_qr_lbl_align_size), "${(state.alignSize * 100).toInt()}%", state.alignSize.coerceIn(0.2f, 1.5f) * 100f, 20f..150f, sliderKey = "aln_sc", onValueChange = { vm.updateAlignSize(it / 100f) })
                        QrColorSwatchTile(stringResource(R.string.vf_qr_lbl_align_color), state.alignmentColor ?: state.foreground, Modifier.fillMaxWidth(), onClick = {
                            actions.onPickColor(state.alignmentColor ?: state.foreground, state.background, true) { vm.updateAlignmentColor(it) }
                        }, onClear = if (state.alignmentColor != null) { { vm.updateAlignmentColor(null) } } else null)
                        QrOptionToggleRow(stringResource(R.string.vf_qr_align_white_only), checked = state.alignOnlyWhite, onCheckedChange = { vm.updateAlignOnlyWhite(it) })
                    }
                }
            }
        } else {
            Text(
                text = stringResource(R.string.vf_qr_style_in_tab_hint, styleDef.displayName),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
    }
}

@Composable
internal fun QrExportTab(
    state: QrStudioViewModel.UiState,
    actions: QrStudioActions,
) {
    val styleDef = QrStyleRegistry.get(state.style)
    val hasContent = state.content.isNotBlank()
    val canExport = hasContent && !state.isRenderingPreview && !state.isExporting &&
        (!state.isAsciiImage || state.sourceImage != null || state.animatedFrames.isNotEmpty())
    val hasAnim = (!state.isAsciiSymbols && styleDef.supportsAnimatedSource && state.animatedFrames.size > 1) ||
        (styleDef.supportsAnimatedLogo && state.logoAnimatedFrames.size > 1)

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = stringResource(R.string.vf_qr_preview_export_hint, state.outputSize),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val containsCredentials = (state.content.startsWith("WIFI:") && state.content.contains(";P:")) ||
                    state.content.startsWith("otpauth://")
                if (containsCredentials) {
                    com.veilframe.app.ui.compose.components.VfStatusBadge(
                        label = stringResource(R.string.vf_qr_credentials_warning),
                        tone = com.veilframe.app.ui.compose.components.VfStatusTone.WARNING,
                        iconRes = R.drawable.ic_info_outline,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = actions.onSavePng,
                        enabled = canExport,
                        shapes = ButtonDefaults.shapes(),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    ) {
                        Icon(painterResource(R.drawable.ic_action_save), null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.vf_qr_save_png), maxLines = 2, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
                    }
                    FilledTonalButton(
                        onClick = actions.onShare,
                        enabled = canExport,
                        shapes = ButtonDefaults.shapes(),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    ) {
                        Icon(painterResource(R.drawable.ic_action_share), null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.vf_common_share), maxLines = 2, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = actions.onSaveSvg, enabled = canExport, shapes = ButtonDefaults.shapes(), contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp), modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                        Text("SVG", maxLines = 1)
                    }
                    OutlinedButton(onClick = actions.onSaveJpeg, enabled = canExport, shapes = ButtonDefaults.shapes(), contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp), modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                        Text("JPEG", maxLines = 1)
                    }
                    OutlinedButton(onClick = actions.onSavePdf, enabled = canExport, shapes = ButtonDefaults.shapes(), contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp), modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                        Text("PDF", maxLines = 1)
                    }
                }
            }
        }

        VfExpressiveReveal(visible = hasAnim) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    QrSectionHeader(stringResource(R.string.vf_qr_anim_export))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = actions.onSaveGif, enabled = canExport, shapes = ButtonDefaults.shapes(), contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp), modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                            Text("GIF", maxLines = 1)
                        }
                        FilledTonalButton(onClick = actions.onSaveVideo, enabled = canExport, shapes = ButtonDefaults.shapes(), contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp), modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.vf_qr_video), maxLines = 1)
                        }
                        FilledTonalButton(onClick = actions.onSaveAnimatedSvg, enabled = canExport, shapes = ButtonDefaults.shapes(), contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp), modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.vf_qr_anim_svg), maxLines = 1)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}
