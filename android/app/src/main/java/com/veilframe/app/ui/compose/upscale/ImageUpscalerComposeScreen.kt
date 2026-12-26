@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package com.veilframe.app.ui.compose.upscale

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.veilframe.app.R
import com.veilframe.app.ui.compose.components.VfCollapsibleSection
import com.veilframe.app.ui.compose.components.VfMorphingIconBadge
import com.veilframe.app.ui.compose.components.VfStatusBadge
import com.veilframe.app.ui.compose.components.VfStatusTone
import com.veilframe.app.ui.compose.components.vfPressScale

@Composable
internal fun ImageUpscalerComposeScreen(
    state: ImageUpscalerUiState,
    previewBitmap: Bitmap?,
    callbacks: ImageUpscalerCallbacks,
) {
    val colors = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    var advancedExpanded by rememberSaveable { mutableStateOf(false) }
    var diagExpanded by rememberSaveable { mutableStateOf(false) }

    Scaffold(
        containerColor = colors.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0, 0, 0, 0),
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = colors.background,
                    titleContentColor = colors.onSurface,
                    navigationIconContentColor = colors.onSurface,
                    actionIconContentColor = colors.onSurface,
                ),
                navigationIcon = {
                    IconButton(
                        onClick = callbacks.onBack,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_arrow_back),
                            contentDescription = stringResource(R.string.vf_up_back_cd),
                        )
                    }
                },
                title = {
                    Column {
                        Text(
                            text = stringResource(R.string.vf_up_title),
                            style = MaterialTheme.typography.titleLargeEmphasized,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = stringResource(R.string.vf_up_sub),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = callbacks.onOpenModelManager,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_system_update),
                            contentDescription = stringResource(R.string.vf_up_mgr_cd),
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            val isExpanded = maxWidth >= 840.dp && (state.hasImage || state.isLoadingImage)
            val showWorkspace = state.hasImage || state.isLoadingImage || state.isProcessing || state.isCancelling

            AnimatedContent(
                targetState = showWorkspace,
                transitionSpec = {
                    (fadeIn(motion.defaultEffectsSpec()) + scaleIn(motion.defaultSpatialSpec(), initialScale = 0.96f)) togetherWith
                        (fadeOut(motion.fastEffectsSpec()) + scaleOut(motion.fastSpatialSpec(), targetScale = 0.98f))
                },
                label = "upscaler_content",
            ) { hasWorkspace ->
                if (!hasWorkspace) {
                    UpscalerEmptyState(onPickImage = callbacks.onPickImage)
                } else if (isExpanded) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        UpscalerPreviewPane(
                            state = state,
                            previewBitmap = previewBitmap,
                            onChangeImage = callbacks.onPickImage,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                        )
                        Column(
                            modifier = Modifier
                                .width(380.dp)
                                .fillMaxHeight()
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            UpscalerControlsBody(
                                state = state,
                                callbacks = callbacks,
                                advancedExpanded = advancedExpanded,
                                onToggleAdvanced = { advancedExpanded = !advancedExpanded },
                                diagExpanded = diagExpanded,
                                onToggleDiag = { diagExpanded = !diagExpanded },
                            )
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        UpscalerPreviewPane(
                            state = state,
                            previewBitmap = previewBitmap,
                            onChangeImage = callbacks.onPickImage,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        UpscalerControlsBody(
                            state = state,
                            callbacks = callbacks,
                            advancedExpanded = advancedExpanded,
                            onToggleAdvanced = { advancedExpanded = !advancedExpanded },
                            diagExpanded = diagExpanded,
                            onToggleDiag = { diagExpanded = !diagExpanded },
                        )
                        Spacer(Modifier.height(12.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun UpscalerEmptyState(
    onPickImage: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        VfMorphingIconBadge(
            iconRes = R.drawable.ic_resize,
            active = true,
            size = 88.dp,
            iconSize = 40.dp,
            inactivePolygon = MaterialShapes.Circle,
            activePolygon = MaterialShapes.Cookie9Sided,
        )
        Spacer(Modifier.height(20.dp))
        Text(
            text = stringResource(R.string.vf_up_empty_title),
            style = MaterialTheme.typography.headlineSmallEmphasized,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.vf_up_empty_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 320.dp),
        )
        Spacer(Modifier.height(24.dp))
        val pickInteraction = remember { MutableInteractionSource() }
        Button(
            onClick = onPickImage,
            shapes = ButtonDefaults.shapes(),
            interactionSource = pickInteraction,
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 14.dp),
            modifier = Modifier
                .heightIn(min = 52.dp)
                .vfPressScale(pickInteraction),
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_add),
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.vf_up_choose_image))
        }
    }
}

@Composable
private fun UpscalerPreviewPane(
    state: ImageUpscalerUiState,
    previewBitmap: Bitmap?,
    onChangeImage: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val safeImageBitmap = remember(previewBitmap) {
        previewBitmap?.takeUnless { it.isRecycled }?.asImageBitmap()
    }
    Surface(
        color = colors.surfaceContainerLow,
        shape = RoundedCornerShape(22.dp),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 200.dp, max = 380.dp)
                    .aspectRatio(4f / 3f, matchHeightConstraintsFirst = false),
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    color = colors.surfaceContainerLowest,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    if (safeImageBitmap != null) {
                        Image(
                            bitmap = safeImageBitmap,
                            contentDescription = stringResource(R.string.vf_up_preview_cd),
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else if (state.isLoadingImage) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            LinearWavyProgressIndicator(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 32.dp),
                            )
                        }
                    }
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(10.dp),
                ) {
                    VfStatusBadge(
                        label = state.badgeText,
                        tone = state.badgeTone,
                        announceChanges = true,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = state.sourceInfo.ifBlank { stringResource(R.string.vf_up_loading_meta) },
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = onChangeImage,
                    enabled = !state.isProcessing && !state.isCancelling,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.vf_common_change))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UpscalerControlsBody(
    state: ImageUpscalerUiState,
    callbacks: ImageUpscalerCallbacks,
    advancedExpanded: Boolean,
    onToggleAdvanced: () -> Unit,
    diagExpanded: Boolean,
    onToggleDiag: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme

    // Scale Factor Section
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.vf_up_scale_factor),
            style = MaterialTheme.typography.titleSmallEmphasized,
            color = colors.onSurface,
        )
        val scales = state.supportedScales.ifEmpty { listOf(2, 3, 4) }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            scales.forEachIndexed { idx, scale ->
                val shapes = when {
                    scales.size == 1 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    idx == 0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    idx == scales.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                }
                ToggleButton(
                    checked = state.targetScale == scale,
                    onCheckedChange = { callbacks.onSelectScale(scale) },
                    enabled = !state.isProcessing && !state.isCancelling,
                    shapes = shapes,
                    colors = ToggleButtonDefaults.colors(),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                ) {
                    Text("${scale}×", maxLines = 1)
                }
            }
        }
        if (state.targetDimensionsText.isNotBlank()) {
            Text(
                text = state.targetDimensionsText,
                style = MaterialTheme.typography.labelLarge,
                color = colors.primary,
            )
        }
    }

    // Progress indicator strictly above primary action
    AnimatedVisibility(
        visible = state.isProcessing || state.isCancelling,
        enter = fadeIn(motion.defaultEffectsSpec()),
        exit = fadeOut(motion.fastEffectsSpec()),
    ) {
        Surface(
            color = colors.surfaceContainer,
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = state.progressStatus.ifBlank { stringResource(R.string.vf_up_preparing) },
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.onSurface,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                if (state.progressIndeterminate) {
                    LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
                } else {
                    LinearWavyProgressIndicator(
                        progress = { (state.progressPercent / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }

    // Primary Execute / Cancel action (tonal once result Save is primary)
    val ctaInteraction = remember { MutableInteractionSource() }
    val executeIcon = state.executeIconRes.takeIf { it != 0 } ?: R.drawable.ic_resize
    if (state.isProcessing || state.isCancelling) {
        Button(
            onClick = callbacks.onExecuteOrCancel,
            enabled = !state.isCancelling,
            shapes = ButtonDefaults.shapes(),
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.error,
                contentColor = colors.onError,
            ),
            interactionSource = ctaInteraction,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .vfPressScale(ctaInteraction),
        ) {
            Icon(painter = painterResource(executeIcon), contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(state.executeLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    } else if (state.hasResult) {
        FilledTonalButton(
            onClick = callbacks.onExecuteOrCancel,
            shapes = ButtonDefaults.shapes(),
            interactionSource = ctaInteraction,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .vfPressScale(ctaInteraction),
        ) {
            Icon(painter = painterResource(executeIcon), contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(state.executeLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    } else {
        Button(
            onClick = callbacks.onExecuteOrCancel,
            shapes = ButtonDefaults.shapes(),
            interactionSource = ctaInteraction,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .vfPressScale(ctaInteraction),
        ) {
            Icon(painter = painterResource(executeIcon), contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(state.executeLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }

    // Result actions (Save is sole Primary CTA when result exists)
    AnimatedVisibility(
        visible = state.hasResult && !state.isProcessing,
        enter = fadeIn(motion.defaultEffectsSpec()),
        exit = fadeOut(motion.fastEffectsSpec()),
    ) {
        Surface(
            color = colors.surfaceContainerLow,
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = state.resultDetailsText,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurface,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val saveInteraction = remember { MutableInteractionSource() }
                    Button(
                        onClick = callbacks.onSave,
                        shapes = ButtonDefaults.shapes(),
                        interactionSource = saveInteraction,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .vfPressScale(saveInteraction),
                    ) {
                        Icon(painterResource(R.drawable.ic_action_save), null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.vf_common_save), maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = callbacks.onShare,
                        enabled = !state.isSharing,
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) {
                        Icon(painterResource(R.drawable.ic_action_share), null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(if (state.isSharing) R.string.vf_up_preparing_share else R.string.vf_common_share), maxLines = 1)
                    }
                }
            }
        }
    }

    HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.5f))

    // Advanced Settings & Model Disclosure
    VfCollapsibleSection(
        title = stringResource(R.string.vf_up_adv_title),
        summary = stringResource(R.string.vf_up_adv_sum),
        expanded = advancedExpanded,
        onToggle = onToggleAdvanced,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                text = stringResource(R.string.vf_up_preset),
                style = MaterialTheme.typography.labelLarge,
                color = colors.onSurfaceVariant,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                state.presets.forEach { preset ->
                    FilterChip(
                        selected = preset.id == state.activePresetId,
                        onClick = { callbacks.onSelectPreset(preset) },
                        enabled = !state.isProcessing && !state.isCancelling,
                        label = { Text(preset.name, maxLines = 1) },
                    )
                }
            }
            if (state.activePresetDescription.isNotBlank()) {
                Text(
                    text = state.activePresetDescription,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }

            HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.4f))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.vf_up_ai_model),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurfaceVariant,
                    )
                    Text(
                        text = state.modelNameDisplay,
                        style = MaterialTheme.typography.titleSmallEmphasized,
                        color = colors.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                TextButton(
                    onClick = callbacks.onOpenModelSelector,
                    enabled = !state.isProcessing && !state.isCancelling,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.vf_up_change_model))
                }
            }
            VfStatusBadge(
                label = state.modelStatusText,
                tone = state.modelStatusTone,
            )

            VfCollapsibleSection(
                title = stringResource(R.string.vf_up_diag_title),
                summary = null,
                expanded = diagExpanded,
                onToggle = onToggleDiag,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = state.diagHardware,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = colors.onSurfaceVariant,
                    )
                    Text(
                        text = state.diagBackend,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = colors.onSurfaceVariant,
                    )
                    Text(
                        text = state.diagProfile,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = colors.onSurfaceVariant,
                    )
                    Text(
                        text = state.diagThroughput,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = colors.primary,
                    )
                    Spacer(Modifier.height(6.dp))
                    FilledTonalButton(
                        onClick = callbacks.onRunBenchmark,
                        enabled = !state.isBenchmarking && !state.isProcessing,
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(if (state.isBenchmarking) R.string.vf_up_checking else R.string.vf_up_run_calib))
                    }
                }
            }
        }
    }
}
