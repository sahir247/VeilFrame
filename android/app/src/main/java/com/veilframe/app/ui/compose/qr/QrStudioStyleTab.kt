@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.veilframe.app.ui.compose.qr

import android.graphics.Color as AndroidColor
import androidx.compose.animation.AnimatedContent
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
import com.veilframe.app.qr.model.AsciiGlyph
import com.veilframe.app.qr.model.AsciiProtection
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun QrStyleTab(
    state: QrStudioViewModel.UiState,
    vm: QrStudioViewModel,
    actions: QrStudioActions,
    sessionEpoch: Int = 0,
    onJumpToGeometry: () -> Unit,
) {
    var imageFineZonesExpanded by remember(sessionEpoch) { mutableStateOf(false) }
    val hasSourceMedia = state.sourceImage != null || state.animatedFrames.isNotEmpty()
    val hasResampleBackdrop = state.resampleUseSourceAsBackdrop || state.resampleBackdropImage != null

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            @Composable
            fun styleChoice(style: QrStyle, label: String, ascii: Boolean = false, image: Boolean = false) {
                val selected = state.style == style && ascii == state.isAscii && image == state.isAsciiImage
                ToggleButton(
                    checked = selected,
                    onCheckedChange = { if (it) vm.updateStyle(style, ascii, image) },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    colors = ToggleButtonDefaults.colors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        checkedContainerColor = MaterialTheme.colorScheme.primary,
                        checkedContentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .semantics { role = Role.RadioButton },
                ) {
                    Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1)
                }
            }
            STYLE_ITEMS.forEach { (style, label) ->
                styleChoice(style, label)
                if (style == QrStyle.IMAGE_RESAMPLE) {
                    styleChoice(style, stringResource(R.string.vf_qr_ascii_style), ascii = true)
                    styleChoice(style, stringResource(R.string.vf_qr_ascii_image), ascii = true, image = true)
                }
            }
        }

        val styleEffectsSpec = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
        AnimatedContent(
            targetState = state.style,
            transitionSpec = { fadeIn(styleEffectsSpec) togetherWith fadeOut(styleEffectsSpec) },
            label = "qr_style_controls",
        ) { style ->
            val styleDef = QrStyleRegistry.get(style)
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    when (style) {
                        QrStyle.IMAGE -> {
                            // First-class Image Mask UX: all signature mask controls promoted right to the top!
                            QrMediaTile(
                                label = stringResource(R.string.vf_qr_lbl_source_image),
                                bitmap = state.sourceImage ?: state.animatedFrames.firstOrNull()?.bitmap,
                                isAnimated = state.animatedFrames.size > 1,
                                onPick = actions.onPickSource,
                                onRemove = actions.onRemoveSource,
                            )
                            QrSectionHeader(stringResource(R.string.vf_qr_quick_presets))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilledTonalButton(
                                    onClick = { vm.applyImageReferencePreset() },
                                    shapes = ButtonDefaults.shapes(),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                ) {
                                    Text(stringResource(R.string.vf_qr_sample_tone), maxLines = 2, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
                                }
                                OutlinedButton(
                                    onClick = { vm.applyImageStandardEfDefaults() },
                                    shapes = ButtonDefaults.shapes(),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                ) {
                                    Text(stringResource(R.string.vf_qr_default), maxLines = 2, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
                                }
                            }

                            QrSectionHeader(stringResource(R.string.vf_qr_adaptive_color))
                            QrConnectedToggleRow(
                                options = listOf(
                                    ImageColorStrategy.FIXED,
                                    ImageColorStrategy.ADAPTIVE_PALETTE,
                                    ImageColorStrategy.ADAPTIVE_CONTRAST,
                                ),
                                selected = state.imageColorStrategy,
                                labelOf = {
                                    when (it) {
                                        ImageColorStrategy.FIXED -> "Fixed"
                                        ImageColorStrategy.ADAPTIVE_PALETTE -> "Palette"
                                        ImageColorStrategy.ADAPTIVE_CONTRAST -> "Contrast"
                                    }
                                },
                                onSelect = { vm.updateImageColorStrategy(it) },
                            )

                            val lightIsTransparent = AndroidColor.alpha(state.imageDataLightColor) == 0
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                QrOptionToggleRow(
                                    title = stringResource(R.string.vf_qr_light_transparent_title),
                                    subtitle = stringResource(R.string.vf_qr_light_transparent_sub),
                                    checked = lightIsTransparent,
                                    index = 0,
                                    count = 2,
                                    onCheckedChange = { vm.updateImageDataLightTransparent(it) },
                                )
                                QrOptionToggleRow(
                                    title = stringResource(R.string.vf_qr_allow_alpha_title),
                                    subtitle = stringResource(R.string.vf_qr_allow_alpha_sub),
                                    checked = state.imageAllowTransparent,
                                    index = 1,
                                    count = 2,
                                    onCheckedChange = { vm.updateImageAllowTransparent(it) },
                                )
                            }

                            QrLabeledSlider(
                                label = stringResource(R.string.vf_qr_lbl_data_mod_scale),
                                valueText = "${(state.imageDataScale * 100).toInt()}%",
                                value = state.imageDataScale * 100f,
                                valueRange = 5f..100f,
                                steps = 18,
                                sliderKey = "img_data_scale",
                                onValueChange = { vm.updateImageDataScale(it / 100f) },
                            )
                            VfExpressiveReveal(visible = hasSourceMedia) {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    QrSourceImageAdjustments(state, vm)
                                }
                            }

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { imageFineZonesExpanded = !imageFineZonesExpanded }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = stringResource(R.string.vf_qr_fine_zones),
                                    style = MaterialTheme.typography.titleSmallEmphasized,
                                    modifier = Modifier.weight(1f),
                                )
                                Icon(
                                    painter = painterResource(if (imageFineZonesExpanded) R.drawable.ic_expand_less else R.drawable.ic_expand_more),
                                    contentDescription = null,
                                )
                            }
                            VfExpressiveReveal(visible = imageFineZonesExpanded) {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        QrColorSwatchTile(stringResource(R.string.vf_qr_lbl_data_dark), state.imageDataDarkColor, Modifier.weight(1f), onClick = {
                                            actions.onPickColor(state.imageDataDarkColor, state.imageDataLightColor, true) {
                                                vm.updateImageDataColors(it, state.imageDataLightColor)
                                            }
                                        })
                                        QrColorSwatchTile(stringResource(R.string.vf_qr_lbl_data_light), state.imageDataLightColor, Modifier.weight(1f), onClick = {
                                            actions.onPickColor(state.imageDataLightColor, state.imageDataDarkColor, false) {
                                                vm.updateImageDataColors(state.imageDataDarkColor, it)
                                            }
                                        })
                                    }
                                    QrLabeledSlider(
                                        label = stringResource(R.string.vf_qr_lbl_finder_size),
                                        valueText = String.format(Locale.US, "%.2fx", state.positionSize),
                                        value = state.positionSize.coerceIn(0.5f, 2.0f),
                                        valueRange = 0.5f..2.0f,
                                        sliderKey = "img_pos_size",
                                        onValueChange = { vm.updateImagePositionParams(state.imagePositionDarkColor, state.imagePositionLightColor, it) },
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        QrColorSwatchTile(stringResource(R.string.vf_qr_lbl_finder_dark), state.imagePositionDarkColor, Modifier.weight(1f), onClick = {
                                            actions.onPickColor(state.imagePositionDarkColor, state.imagePositionLightColor, true) {
                                                vm.updateImagePositionParams(it, state.imagePositionLightColor, state.positionSize)
                                            }
                                        })
                                        QrColorSwatchTile(stringResource(R.string.vf_qr_lbl_finder_light), state.imagePositionLightColor, Modifier.weight(1f), onClick = {
                                            actions.onPickColor(state.imagePositionLightColor, state.imagePositionDarkColor, false) {
                                                vm.updateImagePositionParams(state.imagePositionDarkColor, it, state.positionSize)
                                            }
                                        })
                                    }
                                    QrLabeledSlider(
                                        label = stringResource(R.string.vf_qr_lbl_timing_size),
                                        valueText = String.format(Locale.US, "%.2fx", state.timingSize),
                                        value = state.timingSize.coerceIn(0.5f, 2.0f),
                                        valueRange = 0.5f..2.0f,
                                        sliderKey = "img_timing_size",
                                        onValueChange = { vm.updateImageTimingParams(state.imageTimingDarkColor, state.imageTimingLightColor, it) },
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        QrColorSwatchTile(stringResource(R.string.vf_qr_lbl_timing_dark), state.imageTimingDarkColor, Modifier.weight(1f), onClick = {
                                            actions.onPickColor(state.imageTimingDarkColor, state.imageTimingLightColor, true) {
                                                vm.updateImageTimingParams(it, state.imageTimingLightColor, state.timingSize)
                                            }
                                        })
                                        QrColorSwatchTile(stringResource(R.string.vf_qr_lbl_timing_light), state.imageTimingLightColor, Modifier.weight(1f), onClick = {
                                            actions.onPickColor(state.imageTimingLightColor, state.imageTimingDarkColor, false) {
                                                vm.updateImageTimingParams(state.imageTimingDarkColor, it, state.timingSize)
                                            }
                                        })
                                    }
                                    QrLabeledSlider(
                                        label = stringResource(R.string.vf_qr_lbl_align_size),
                                        valueText = String.format(Locale.US, "%.2fx", state.alignSize),
                                        value = state.alignSize.coerceIn(0.5f, 2.0f),
                                        valueRange = 0.5f..2.0f,
                                        sliderKey = "img_align_size",
                                        onValueChange = { vm.updateImageAlignParams(state.imageAlignDarkColor, state.imageAlignLightColor, it) },
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        QrColorSwatchTile(stringResource(R.string.vf_qr_lbl_align_dark), state.imageAlignDarkColor, Modifier.weight(1f), onClick = {
                                            actions.onPickColor(state.imageAlignDarkColor, state.imageAlignLightColor, true) {
                                                vm.updateImageAlignParams(it, state.imageAlignLightColor, state.alignSize)
                                            }
                                        })
                                        QrColorSwatchTile(stringResource(R.string.vf_qr_lbl_align_light), state.imageAlignLightColor, Modifier.weight(1f), onClick = {
                                            actions.onPickColor(state.imageAlignLightColor, state.imageAlignDarkColor, false) {
                                                vm.updateImageAlignParams(state.imageAlignDarkColor, it, state.alignSize)
                                            }
                                        })
                                    }
                                }
                            }
                        }

                        QrStyle.IMAGE_FILL -> {
                            QrMediaTile(
                                label = stringResource(R.string.vf_qr_lbl_source_image),
                                bitmap = state.sourceImage ?: state.animatedFrames.firstOrNull()?.bitmap,
                                isAnimated = state.animatedFrames.size > 1,
                                onPick = actions.onPickSource,
                                onRemove = actions.onRemoveSource,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                QrColorSwatchTile(stringResource(R.string.vf_qr_lbl_fill_bg), state.imageFillBackgroundColor, Modifier.weight(1f), onClick = {
                                    actions.onPickColor(state.imageFillBackgroundColor, state.imageFillMaskColor, false) {
                                        vm.updateImageFillParams(it, state.imageFillMaskColor)
                                    }
                                })
                                QrColorSwatchTile(stringResource(R.string.vf_qr_lbl_mask_tint), state.imageFillMaskColor, Modifier.weight(1f), onClick = {
                                    actions.onPickColor(state.imageFillMaskColor, state.imageFillBackgroundColor, true) {
                                        vm.updateImageFillParams(state.imageFillBackgroundColor, it)
                                    }
                                })
                            }
                            VfExpressiveReveal(visible = hasSourceMedia) {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    QrSourceImageAdjustments(state, vm)
                                }
                            }
                        }

                        QrStyle.IMAGE_RESAMPLE -> {
                            if (state.isAsciiSymbols) {
                                val letter = stringResource(R.string.vf_qr_ascii_letter)
                                val plain = stringResource(R.string.vf_qr_ascii_plain)
                                QrConnectedToggleRow(
                                    options = AsciiGlyph.entries,
                                    selected = state.asciiGlyph,
                                    labelOf = { if (it == AsciiGlyph.LETTER) letter else plain },
                                    onSelect = vm::updateAsciiGlyph,
                                )
                                Text(stringResource(R.string.vf_qr_ascii_symbols_hint), style = MaterialTheme.typography.bodySmall)
                            } else {
                                QrMediaTile(
                                    label = stringResource(R.string.vf_qr_lbl_source_image),
                                    bitmap = state.sourceImage ?: state.animatedFrames.firstOrNull()?.bitmap,
                                    isAnimated = state.animatedFrames.size > 1,
                                    onPick = actions.onPickSource,
                                    onRemove = actions.onRemoveSource,
                                )
                                if (state.isAscii) {
                                    QrAsciiControls(state, hasSourceMedia, vm::updateAsciiProtection)
                                }
                                VfExpressiveReveal(visible = hasSourceMedia) {
                                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        QrSourceImageAdjustments(state, vm)
                                    }
                                }
                            }
                            if (!state.isAscii) {
                                QrOptionToggleRow(
                                    title = stringResource(R.string.vf_qr_use_source_backdrop),
                                    checked = state.resampleUseSourceAsBackdrop,
                                    onCheckedChange = { vm.updateResampleUseSourceAsBackdrop(it) },
                                )
                                QrMediaTile(
                                    label = stringResource(R.string.vf_qr_lbl_custom_backdrop),
                                    bitmap = state.resampleBackdropImage,
                                    onPick = actions.onPickResampleBackdrop,
                                    onRemove = actions.onRemoveResampleBackdrop,
                                )
                                VfExpressiveReveal(visible = hasResampleBackdrop) {
                                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        QrConnectedToggleRow(
                                            options = SCALE_MODES.map { it.first },
                                            selected = state.resampleBackdropScaleMode,
                                            labelOf = { m -> SCALE_MODES.first { it.first == m }.second },
                                            onSelect = { vm.updateResampleBackdropScaleMode(it) },
                                        )
                                        QrLabeledSlider(
                                            label = stringResource(R.string.vf_qr_lbl_backdrop_opacity),
                                            valueText = "${(state.resampleBackdropOpacity * 100).toInt()}%",
                                            value = state.resampleBackdropOpacity * 100f,
                                            valueRange = 0f..100f,
                                            sliderKey = "res_bd_op",
                                            onValueChange = { vm.updateResampleBackdropOpacity(it / 100f) },
                                        )
                                        QrLabeledSlider(
                                            label = stringResource(R.string.vf_qr_lbl_backdrop_radius),
                                            valueText = "${state.resampleBackdropCornerRadius.toInt()}dp",
                                            value = state.resampleBackdropCornerRadius.coerceIn(0f, 64f),
                                            valueRange = 0f..64f,
                                            sliderKey = "res_bd_rad",
                                            onValueChange = { vm.updateResampleBackdropRadius(it) },
                                        )
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (!(state.resampleColoredDither && hasSourceMedia)) {
                                        QrColorSwatchTile(
                                            label = stringResource(R.string.vf_qr_lbl_data_color),
                                            colorInt = state.resampleDataColor ?: state.foreground,
                                            modifier = Modifier.weight(1f),
                                            onClick = {
                                                actions.onPickColor(state.resampleDataColor ?: state.foreground, state.background, true) {
                                                    vm.updateResampleDataColor(it)
                                                }
                                            },
                                            onClear = if (state.resampleDataColor != null) { { vm.updateResampleDataColor(null) } } else null,
                                        )
                                    }
                                    if (hasResampleBackdrop) {
                                        QrColorSwatchTile(
                                            label = stringResource(R.string.vf_qr_lbl_backdrop_tint),
                                            colorInt = state.resampleBackdropTint ?: AndroidColor.WHITE,
                                            modifier = Modifier.weight(1f),
                                            onClick = {
                                                actions.onPickColor(state.resampleBackdropTint ?: AndroidColor.WHITE, state.foreground, false) {
                                                    vm.updateResampleBackdropTint(it)
                                                }
                                            },
                                            onClear = if (state.resampleBackdropTint != null) { { vm.updateResampleBackdropTint(null) } } else null,
                                        )
                                    }
                                }
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    QrOptionToggleRow(
                                        title = stringResource(R.string.vf_qr_colored_dither_title),
                                        subtitle = stringResource(R.string.vf_qr_colored_dither_sub),
                                        checked = state.resampleColoredDither,
                                        index = 0,
                                        count = 3,
                                        onCheckedChange = { vm.updateResampleColoredDither(it) },
                                    )
                                    QrOptionToggleRow(
                                        title = stringResource(R.string.vf_qr_floyd_title),
                                        subtitle = stringResource(R.string.vf_qr_floyd_sub),
                                        checked = state.resampleDitherMode == ResampleDitherMode.FLOYD_STEINBERG,
                                        index = 1,
                                        count = 3,
                                        onCheckedChange = {
                                            vm.updateResampleDitherMode(if (it) ResampleDitherMode.FLOYD_STEINBERG else ResampleDitherMode.STOCHASTIC_EF)
                                        },
                                    )
                                    QrOptionToggleRow(
                                        title = stringResource(R.string.vf_qr_deterministic_rng),
                                        checked = state.resampleRngMode == RngMode.DETERMINISTIC,
                                        index = 2,
                                        count = 3,
                                        onCheckedChange = {
                                            vm.updateResampleRngMode(if (it) RngMode.DETERMINISTIC else RngMode.SYSTEM_UNSEEDED)
                                        },
                                    )
                                }
                            }
                            val mods = state.resampleMinVersion * 4 + 17
                            QrLabeledSlider(
                                label = stringResource(R.string.vf_qr_lbl_min_version),
                                valueText = "V${state.resampleMinVersion} (${mods}×$mods)",
                                value = state.resampleMinVersion.coerceIn(1, 10).toFloat(),
                                valueRange = 1f..10f,
                                steps = 8,
                                sliderKey = "res_min_ver",
                                onValueChange = { vm.updateResampleMinVersion(it.toInt()) },
                            )
                            if (!state.isAscii) {
                                FilledTonalButton(
                                    onClick = { vm.randomizeResampleSeed() },
                                    shapes = ButtonDefaults.shapes(),
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                ) {
                                    Text(stringResource(R.string.vf_qr_randomize_seed))
                                }
                            }
                        }

                        QrStyle.D25 -> {
                            QrLabeledSlider(stringResource(R.string.vf_qr_lbl_body_depth), String.format(Locale.US, "%.2fx", state.d25Depth), state.d25Depth.coerceIn(0.2f, 2f), 0.2f..2f, sliderKey = "d25_d", onValueChange = { vm.updateD25Depth(it) })
                            QrLabeledSlider(stringResource(R.string.vf_qr_lbl_finder_depth), String.format(Locale.US, "%.2fx", state.d25PositionDepth), state.d25PositionDepth.coerceIn(0.2f, 2f), 0.2f..2f, sliderKey = "d25_pd", onValueChange = { vm.updateD25PositionDepth(it) })
                            QrLabeledSlider(stringResource(R.string.vf_qr_lbl_proj_angle), "${state.d25Angle.toInt()}°", state.d25Angle.coerceIn(0f, 90f), 0f..90f, sliderKey = "d25_a", onValueChange = { vm.updateD25Angle(it) })
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                QrColorSwatchTile(stringResource(R.string.vf_qr_lbl_top_face), state.d25TopColor ?: state.foreground, Modifier.weight(1f), onClick = {
                                    actions.onPickColor(state.d25TopColor ?: state.foreground, state.background, true) { vm.updateD25TopColor(it) }
                                })
                                QrColorSwatchTile(stringResource(R.string.vf_qr_lbl_left_shade), state.d25LeftColor, Modifier.weight(1f), onClick = {
                                    actions.onPickColor(state.d25LeftColor, state.background, true) { vm.updateD25Colors(it, state.d25RightColor) }
                                })
                            }
                            QrColorSwatchTile(stringResource(R.string.vf_qr_lbl_right_shade), state.d25RightColor, Modifier.fillMaxWidth(), onClick = {
                                actions.onPickColor(state.d25RightColor, state.background, true) { vm.updateD25Colors(state.d25LeftColor, it) }
                            })
                        }

                        QrStyle.LINE -> {
                            QrSectionHeader(stringResource(R.string.vf_qr_direction))
                            val dirs = listOf(
                                LineDirection.HORIZONTAL to "Horizontal",
                                LineDirection.VERTICAL to "Vertical",
                                LineDirection.CROSS to "Cross",
                                LineDirection.LOOPBACK to "Loop",
                                LineDirection.TOP_LEFT_TO_BOTTOM_RIGHT to "TL→BR",
                                LineDirection.TOP_RIGHT_TO_BOTTOM_LEFT to "TR→BL",
                                LineDirection.X to "X",
                            )
                            QrChipStrip(
                                options = dirs.map { it.first },
                                selected = state.lineDirection,
                                labelOf = { d -> dirs.firstOrNull { it.first == d }?.second ?: d.name },
                                onSelect = { vm.updateLineDirection(it) },
                            )
                            QrConnectedToggleRow(
                                options = listOf(LineVariant.CIRCUIT, LineVariant.EF),
                                selected = state.lineVariant,
                                labelOf = { if (it == LineVariant.CIRCUIT) "Circuit" else "Standard EF" },
                                onSelect = { vm.updateLineVariant(it) },
                            )
                            QrLabeledSlider(stringResource(R.string.vf_qr_lbl_thickness), String.format(Locale.US, "%.2f", state.lineThickness), state.lineThickness.coerceIn(0.1f, 1f), 0.1f..1f, sliderKey = "line_t", onValueChange = { vm.updateLineThickness(it) })
                            if (state.lineVariant == LineVariant.EF) {
                                QrOptionToggleRow(stringResource(R.string.vf_qr_accent_rings), checked = state.lineAccentRings, index = 0, count = 2, onCheckedChange = { vm.updateLineAccentRings(it) })
                                QrOptionToggleRow(stringResource(R.string.vf_qr_circuit_bridges), checked = state.lineCircuitBridges, index = 1, count = 2, onCheckedChange = { vm.updateLineCircuitBridges(it) })
                            } else {
                                Text(
                                    text = stringResource(R.string.vf_qr_circuit_auto_hint),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            QrColorSwatchTile(stringResource(R.string.vf_qr_lbl_line_color), state.lineColor ?: state.foreground, Modifier.fillMaxWidth(), onClick = {
                                actions.onPickColor(state.lineColor ?: state.foreground, state.background, true) { vm.updateLineColors(it, state.lineHorizontalColor, state.lineVerticalColor) }
                            })
                        }

                        QrStyle.DSJ -> {
                            QrLabeledSlider(stringResource(R.string.vf_qr_lbl_cross_arm), String.format(Locale.US, "%.2f", state.dsjLineSize), state.dsjLineSize.coerceIn(0.3f, 1f), 0.3f..1f, sliderKey = "dsj_l", onValueChange = { vm.updateDsjLineSize(it) })
                            QrLabeledSlider(stringResource(R.string.vf_qr_lbl_center_x_size), String.format(Locale.US, "%.2f", state.dsjXSize), state.dsjXSize.coerceIn(0.3f, 1f), 0.3f..1f, sliderKey = "dsj_x", onValueChange = { vm.updateDsjXSize(it) })
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                QrColorSwatchTile(stringResource(R.string.vf_qr_lbl_horizontal), state.dsjHorizontalColor, Modifier.weight(1f), onClick = {
                                    actions.onPickColor(state.dsjHorizontalColor, state.background, true) { vm.updateDsjColors(it, state.dsjVerticalColor, state.dsjXColor) }
                                })
                                QrColorSwatchTile(stringResource(R.string.vf_qr_lbl_vertical), state.dsjVerticalColor, Modifier.weight(1f), onClick = {
                                    actions.onPickColor(state.dsjVerticalColor, state.background, true) { vm.updateDsjColors(state.dsjHorizontalColor, it, state.dsjXColor) }
                                })
                            }
                            QrColorSwatchTile(stringResource(R.string.vf_qr_lbl_center_x), state.dsjXColor, Modifier.fillMaxWidth(), onClick = {
                                actions.onPickColor(state.dsjXColor, state.background, true) { vm.updateDsjColors(state.dsjHorizontalColor, state.dsjVerticalColor, it) }
                            })
                        }

                        QrStyle.RANDOM_RECTANGLE -> {
                            QrLabeledSlider(stringResource(R.string.vf_qr_lbl_scale_jitter), String.format(Locale.US, "%.2f", state.randomJitterScale), state.randomJitterScale.coerceIn(0f, 0.5f), 0f..0.5f, sliderKey = "rr_s", onValueChange = { vm.updateRandomJitter(it, state.randomJitterOffset, state.randomJitterColor) })
                            QrLabeledSlider(stringResource(R.string.vf_qr_lbl_offset_jitter), String.format(Locale.US, "%.2f", state.randomJitterOffset), state.randomJitterOffset.coerceIn(0f, 0.3f), 0f..0.3f, sliderKey = "rr_o", onValueChange = { vm.updateRandomJitter(state.randomJitterScale, it, state.randomJitterColor) })
                            QrLabeledSlider(stringResource(R.string.vf_qr_lbl_color_jitter), "${(state.randomJitterColor * 100).toInt()}%", state.randomJitterColor.coerceIn(0f, 1f), 0f..1f, sliderKey = "rr_c", onValueChange = { vm.updateRandomJitterColor(it) })
                            QrColorSwatchTile(stringResource(R.string.vf_qr_lbl_rect_color), state.randomRectColor ?: state.foreground, Modifier.fillMaxWidth(), onClick = {
                                actions.onPickColor(state.randomRectColor ?: state.foreground, state.background, true) { vm.updateRandomRectColor(it) }
                            })
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                OutlinedTextField(
                                    value = state.randomRectSeed.toString(),
                                    onValueChange = { it.trim().toLongOrNull()?.let(vm::updateRandomRectSeed) },
                                    label = { Text(stringResource(R.string.vf_qr_seed)) },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    singleLine = true,
                                    modifier = Modifier.weight(1f).keepQrHorizontalDrag(),
                                )
                                FilledTonalButton(onClick = { vm.randomizeRandomRectSeed() }, shapes = ButtonDefaults.shapes()) {
                                    Text(stringResource(R.string.vf_qr_shuffle))
                                }
                            }
                        }

                        QrStyle.BUBBLE -> {
                            QrOptionToggleRow(stringResource(R.string.vf_qr_ambient_bubbles), checked = state.bubbleAmbient, onCheckedChange = { vm.updateBubbleCluster(it, state.bubbleDensity) })
                            QrLabeledSlider(stringResource(R.string.vf_qr_lbl_density), "${(state.bubbleDensity * 100).toInt()}%", state.bubbleDensity.coerceIn(0.05f, 0.40f), 0.05f..0.40f, sliderKey = "bub_d", onValueChange = { vm.updateBubbleCluster(state.bubbleAmbient, it) })
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                QrColorSwatchTile(stringResource(R.string.vf_qr_lbl_outline), state.bubbleOutlineColor ?: state.foreground, Modifier.weight(1f), onClick = {
                                    actions.onPickColor(state.bubbleOutlineColor ?: state.foreground, state.background, true) { vm.updateBubbleColors(it, state.bubbleCenterColor, state.bubblePositionColor) }
                                })
                                QrColorSwatchTile(stringResource(R.string.vf_qr_lbl_center), state.bubbleCenterColor ?: state.background, Modifier.weight(1f), onClick = {
                                    actions.onPickColor(state.bubbleCenterColor ?: state.background, state.foreground, false) { vm.updateBubbleColors(state.bubbleOutlineColor, it, state.bubblePositionColor) }
                                })
                            }
                            QrColorSwatchTile(stringResource(R.string.vf_qr_lbl_finder), state.bubblePositionColor ?: state.foreground, Modifier.fillMaxWidth(), onClick = {
                                actions.onPickColor(state.bubblePositionColor ?: state.foreground, state.background, true) { vm.updateBubbleColors(state.bubbleOutlineColor, state.bubbleCenterColor, it) }
                            })
                        }

                        QrStyle.FUNCTION -> {
                            QrConnectedToggleRow(
                                options = listOf(VeilFunctionType.FADE, VeilFunctionType.CIRCLE),
                                selected = state.veilFunctionType,
                                labelOf = { if (it == VeilFunctionType.CIRCLE) "Circle" else "Fade" },
                                onSelect = { vm.updateVeilFunction(it, state.veilFunctionDataStyle) },
                            )
                            QrConnectedToggleRow(
                                options = listOf(VeilFunctionDataStyle.ROUND, VeilFunctionDataStyle.RECTANGLE),
                                selected = state.veilFunctionDataStyle,
                                labelOf = { if (it == VeilFunctionDataStyle.RECTANGLE) "Rectangle" else "Round" },
                                onSelect = { vm.updateVeilFunctionDataStyle(it) },
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                QrColorSwatchTile(stringResource(R.string.vf_qr_lbl_data), state.functionDataColor ?: state.foreground, Modifier.weight(1f), onClick = {
                                    actions.onPickColor(state.functionDataColor ?: state.foreground, state.background, true) { vm.updateFunctionColors(it, state.functionCircleColor) }
                                })
                                QrColorSwatchTile(stringResource(R.string.vf_qr_lbl_circle), state.functionCircleColor ?: state.foreground, Modifier.weight(1f), onClick = {
                                    actions.onPickColor(state.functionCircleColor ?: state.foreground, state.background, true) { vm.updateFunctionColors(state.functionDataColor, it) }
                                })
                            }
                        }

                        QrStyle.STYLE_FUNCTION -> {
                            QrChipStrip(
                                options = FunctionType.entries,
                                selected = state.paramFunctionType,
                                labelOf = { it.name.lowercase(Locale.US).replaceFirstChar { c -> c.uppercase() } },
                                onSelect = { vm.updateStyleFunctionParams(it, state.styleFunctionFrequency, state.styleFunctionAmplitude) },
                            )
                            QrLabeledSlider(stringResource(R.string.vf_qr_lbl_frequency), String.format(Locale.US, "%.2f", state.styleFunctionFrequency), state.styleFunctionFrequency.coerceIn(0.1f, 2f), 0.1f..2f, sliderKey = "sf_f", onValueChange = {
                                vm.updateStyleFunctionParams(state.paramFunctionType, it, state.styleFunctionAmplitude)
                            })
                            QrLabeledSlider(stringResource(R.string.vf_qr_lbl_amplitude), String.format(Locale.US, "%.2f", state.styleFunctionAmplitude), state.styleFunctionAmplitude.coerceIn(0.05f, 1f), 0.05f..1f, sliderKey = "sf_a", onValueChange = {
                                vm.updateStyleFunctionParams(state.paramFunctionType, state.styleFunctionFrequency, it)
                            })
                        }

                        QrStyle.CONNECTED_ORGANIC -> {
                            QrLabeledSlider(stringResource(R.string.vf_qr_lbl_line_thickness), String.format(Locale.US, "%.2f", state.connectedLineThickness), state.connectedLineThickness.coerceIn(0.05f, 1f), 0.05f..1f, sliderKey = "co_t", onValueChange = {
                                vm.updateConnectedLineThickness(it)
                            })
                        }

                        QrStyle.BASIC -> {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text(
                                    text = stringResource(R.string.vf_qr_basic_vector_hint, styleDef.displayName),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f),
                                )
                                FilledTonalButton(onClick = onJumpToGeometry, shapes = ButtonDefaults.shapes()) {
                                    Text(stringResource(R.string.vf_qr_shapes))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QrSourceImageAdjustments(
    state: QrStudioViewModel.UiState,
    vm: QrStudioViewModel,
) {
    QrSectionHeader(stringResource(R.string.vf_qr_scale_mode))
    QrConnectedToggleRow(
        options = SCALE_MODES.map { it.first },
        selected = state.sourceImageScaleMode,
        labelOf = { m -> SCALE_MODES.first { it.first == m }.second },
        onSelect = { vm.updateSourceImageScaleMode(it) },
    )
    QrLabeledSlider(stringResource(R.string.vf_qr_opacity), "${(state.sourceImageOpacity * 100).toInt()}%", state.sourceImageOpacity * 100f, 5f..100f, sliderKey = "src_op", onValueChange = { vm.updateSourceImageOpacity(it / 100f) })
    QrLabeledSlider(stringResource(R.string.vf_ds_contrast), "${(state.sourceImageContrast * 100).toInt()}%", (state.sourceImageContrast * 100f).coerceIn(-100f, 100f), -100f..100f, sliderKey = "src_co", onValueChange = { vm.updateSourceImageContrast(it / 100f) })
    QrLabeledSlider(stringResource(R.string.vf_ds_exposure), "${(state.sourceImageExposure * 100).toInt()}%", (state.sourceImageExposure * 100f).coerceIn(-100f, 100f), -100f..100f, sliderKey = "src_ex", onValueChange = { vm.updateSourceImageExposure(it / 100f) })
}


@Composable
private fun QrAsciiControls(
    state: QrStudioViewModel.UiState,
    hasSource: Boolean,
    select: (AsciiProtection) -> Unit,
) {
    val auto = stringResource(R.string.vf_qr_ascii_auto)
    val label: (AsciiProtection) -> String = {
        when (it) {
            AsciiProtection.AUTO -> auto
            AsciiProtection.THIRD -> "⅓"
            AsciiProtection.HALF -> "½"
            AsciiProtection.HALF_TINT -> "½ + 25%"
            AsciiProtection.TWO_THIRDS -> "⅔"
            AsciiProtection.TWO_THIRDS_TINT -> "⅔ + 40%"
        }
    }
    QrSectionHeader(stringResource(R.string.vf_qr_ascii_protection))
    for (options in AsciiProtection.entries.chunked(3)) {
        QrConnectedToggleRow(options, state.asciiProtection, label, select)
    }
    val report = state.scanabilityReport
    val selected = state.design?.resampleStyle?.asciiProtection
    val automatic = state.asciiProtection == AsciiProtection.AUTO
    val advice = when {
        !hasSource -> stringResource(R.string.vf_qr_ascii_source)
        !automatic -> stringResource(R.string.vf_qr_ascii_manual)
        state.content.isBlank() -> stringResource(R.string.vf_qr_ascii_auto_hint)
        state.errorMessage != null -> state.errorMessage.orEmpty()
        report == null || selected == null -> stringResource(R.string.vf_qr_ascii_trying)
        report.isScanReady && !report.validationSkipped && report.decodeResult.text == state.content ->
            stringResource(R.string.vf_qr_ascii_level, label(selected))
        else -> stringResource(R.string.vf_qr_ascii_failed)
    }
    Text(advice, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
