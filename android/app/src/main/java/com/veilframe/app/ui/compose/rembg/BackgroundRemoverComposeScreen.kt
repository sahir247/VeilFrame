@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package com.veilframe.app.ui.compose.rembg

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.veilframe.app.R
import com.veilframe.app.ui.compose.components.VfExpressiveReveal
import com.veilframe.app.ui.compose.components.rememberVfSliderHaptics
import com.veilframe.app.media.BackgroundRemoverController
import com.veilframe.app.ui.compose.components.VfMorphingIconBadge
import com.veilframe.app.ui.compose.components.VfStatusBadge
import com.veilframe.app.ui.compose.components.vfPressScale
import com.veilframe.app.ui.views.BeforeAfterSplitView
import com.veilframe.app.ui.views.RefineBrushCanvasView
import kotlin.math.abs

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BackgroundRemoverComposeScreen(
    state: BackgroundRemoverUiState,
    sourceBitmap: Bitmap?,
    resultBitmap: Bitmap?,
    callbacks: BackgroundRemoverCallbacks,
) {
    val motion = MaterialTheme.motionScheme
    val colors = MaterialTheme.colorScheme
    val title = stringResource(if (state.isRefineMode) R.string.vf_bg_title_refine else R.string.vf_bg_title)
    val subtitle = stringResource(if (state.isRefineMode) R.string.vf_bg_sub_refine else R.string.vf_bg_sub)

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
                            contentDescription = stringResource(R.string.vf_common_back),
                        )
                    }
                },
                title = {
                    Column {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleLargeEmphasized,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                actions = {
                    if (!state.isRefineMode) {
                        IconButton(
                            onClick = callbacks.onOpenModelManager,
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_system_update),
                                contentDescription = stringResource(R.string.vf_bg_model_mgr_cd),
                            )
                        }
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
            val isExpanded = maxWidth >= 840.dp && state.hasSource && !state.isRefineMode

            AnimatedContent(
                targetState = state.hasSource,
                transitionSpec = {
                    (fadeIn(motion.defaultEffectsSpec()) + scaleIn(motion.defaultSpatialSpec(), initialScale = 0.96f)) togetherWith
                        (fadeOut(motion.fastEffectsSpec()) + scaleOut(motion.fastSpatialSpec(), targetScale = 0.98f))
                },
                label = "bg_remover_content",
            ) { hasSource ->
                if (!hasSource) {
                    EmptyBgRemoverPane(onPickImage = callbacks.onPickImage)
                } else if (isExpanded) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        BgRemoverCanvasColumn(
                            state = state,
                            sourceBitmap = sourceBitmap,
                            resultBitmap = resultBitmap,
                            callbacks = callbacks,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                        )
                        Column(
                            modifier = Modifier
                                .width(360.dp)
                                .fillMaxHeight(),
                            verticalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                BgRemoverControlsPanel(state = state, callbacks = callbacks)
                            }
                            Spacer(Modifier.height(10.dp))
                            BgRemoverActionToolbar(state = state, callbacks = callbacks)
                        }
                    }
                } else {
                    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                        val controlsMaxHeight = if (maxHeight < 520.dp) maxHeight * 0.48f else maxOf(260.dp, maxHeight * 0.44f)
                        Column(
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            BgRemoverCanvasColumn(
                                state = state,
                                sourceBitmap = sourceBitmap,
                                resultBitmap = resultBitmap,
                                callbacks = callbacks,
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp),
                            )

                            AnimatedVisibility(
                                visible = !state.isRefineMode,
                                enter = fadeIn(motion.defaultEffectsSpec()),
                                exit = fadeOut(motion.fastEffectsSpec()),
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(max = controlsMaxHeight)
                                        .verticalScroll(rememberScrollState())
                                        .padding(horizontal = 16.dp, vertical = 6.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    BgRemoverControlsPanel(state = state, callbacks = callbacks)
                                }
                            }

                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                            ) {
                                AnimatedContent(
                                    targetState = state.isRefineMode,
                                    transitionSpec = {
                                        fadeIn(motion.fastEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec())
                                    },
                                    label = "bg_toolbar_mode",
                                ) { refine ->
                                    if (refine) {
                                        BgRemoverRefineToolbar(state = state, callbacks = callbacks)
                                    } else {
                                        BgRemoverActionToolbar(state = state, callbacks = callbacks)
                                    }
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
private fun EmptyBgRemoverPane(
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
            iconRes = R.drawable.ic_portrait,
            active = true,
            size = 88.dp,
            iconSize = 40.dp,
            inactivePolygon = MaterialShapes.Circle,
            activePolygon = MaterialShapes.Cookie9Sided,
        )
        Spacer(Modifier.height(20.dp))
        Text(
            text = stringResource(R.string.vf_bg_empty_title),
            style = MaterialTheme.typography.headlineSmallEmphasized,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.vf_bg_empty_body),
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
                painter = painterResource(R.drawable.ic_tab_image),
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.vf_bg_choose_photo))
        }
    }
}

@Composable
private fun BgRemoverCanvasColumn(
    state: BackgroundRemoverUiState,
    sourceBitmap: Bitmap?,
    resultBitmap: Bitmap?,
    callbacks: BackgroundRemoverCallbacks,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Surface(
            color = colors.surfaceContainerLowest,
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                if (state.isRefineMode) {
                    AndroidView(
                        factory = { ctx ->
                            RefineBrushCanvasView(ctx).also { view ->
                                callbacks.onAttachRefineCanvas(view)
                            }
                        },
                        update = { view ->
                            callbacks.onAttachRefineCanvas(view)
                            view.brushMode = state.brushMode
                            view.brushRadiusPx = state.brushRadiusPx
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    AndroidView(
                        factory = { ctx ->
                            BeforeAfterSplitView(ctx).also { view ->
                                callbacks.onAttachSplitView(view)
                            }
                        },
                        update = { view ->
                            callbacks.onAttachSplitView(view)
                            view.backgroundMode = state.backdropMode
                            view.setBitmaps(sourceBitmap, resultBitmap)
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                // Processing overlay HUD
                androidx.compose.animation.AnimatedVisibility(
                    visible = state.isProcessing,
                    enter = fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()),
                    exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()),
                    modifier = Modifier.align(Alignment.Center),
                ) {
                    Surface(
                        color = colors.surfaceContainerHigh,
                        shape = RoundedCornerShape(20.dp),
                        tonalElevation = 6.dp,
                        shadowElevation = 6.dp,
                        modifier = Modifier
                            .widthIn(min = 240.dp, max = 300.dp)
                            .padding(16.dp),
                    ) {
                        Column(
                            modifier = Modifier.padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            LinearWavyProgressIndicator(
                                progress = { (state.progressPercent / 100f).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                text = "${state.progressPercent}%",
                                style = MaterialTheme.typography.titleMediumEmphasized,
                                color = colors.onSurface,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            )
                            if (state.progressMessage.isNotBlank()) {
                                Text(
                                    text = state.progressMessage,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }

        // #15 Accessible non-gesture controls for Before/After comparison view
        VfExpressiveReveal(visible = state.hasResult && !state.isRefineMode) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val presets = listOf(
                    "Original" to 1f,
                    "50/50" to 0.5f,
                    "Cutout" to 0f,
                )
                presets.forEachIndexed { idx, (label, fraction) ->
                    val shapes = when (idx) {
                        0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                        presets.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                    }
                    ToggleButton(
                        checked = abs(state.splitFraction - fraction) < 0.08f,
                        onCheckedChange = { callbacks.onSetSplitFraction(fraction) },
                        shapes = shapes,
                        colors = ToggleButtonDefaults.colors(),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                IconButton(
                    onClick = callbacks.onResetSplitZoom,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_reset),
                        contentDescription = stringResource(R.string.vf_bg_reset_zoom_cd),
                        tint = colors.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BgRemoverControlsPanel(
    state: BackgroundRemoverUiState,
    callbacks: BackgroundRemoverCallbacks,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.vf_bg_engine),
            style = MaterialTheme.typography.titleSmallEmphasized,
            color = colors.onSurface,
            modifier = Modifier.weight(1f),
        )
        IconButton(
            onClick = callbacks.onOpenModelInfo,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_info),
                contentDescription = stringResource(R.string.vf_bg_engine_info_cd),
                tint = colors.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }

    val modes = listOf(
        BackgroundRemoverController.RembgMode.HYBRID to "Hybrid",
        BackgroundRemoverController.RembgMode.U2NETP to "U²-Net-P",
        BackgroundRemoverController.RembgMode.MODNET to "MODNet",
        BackgroundRemoverController.RembgMode.LIFT_AND_SHIFT to "Lift & Shift",
    )
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        modes.forEach { (mode, label) ->
            FilterChip(
                selected = state.mode == mode,
                onClick = { callbacks.onSelectMode(mode) },
                label = {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium,
                    )
                },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = state.activeModelName,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        VfStatusBadge(
            label = state.activeModelBadge,
            tone = state.activeModelBadgeTone,
        )
    }

    SegmentedListItem(
        selected = state.trimTransparent,
        onClick = { callbacks.onToggleTrim(!state.trimTransparent) },
        shapes = ListItemDefaults.segmentedShapes(index = 0, count = 1),
        colors = ListItemDefaults.segmentedColors(
            containerColor = colors.surfaceContainerLow,
        ),
        trailingContent = {
            Switch(
                checked = state.trimTransparent,
                onCheckedChange = callbacks.onToggleTrim,
            )
        },
        supportingContent = {
            Text(stringResource(R.string.vf_bg_trim_desc))
        },
    ) {
        Text(stringResource(R.string.vf_bg_trim_title))
    }

    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            val backdrops = listOf(
                BeforeAfterSplitView.BackgroundMode.TRANSPARENT_CHECKERBOARD to "Clear",
                BeforeAfterSplitView.BackgroundMode.PURE_WHITE to "White",
                BeforeAfterSplitView.BackgroundMode.PURE_BLACK to "Black",
            )
            backdrops.forEachIndexed { idx, (mode, label) ->
                val shapes = when (idx) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    backdrops.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                }
                ToggleButton(
                    checked = state.backdropMode == mode,
                    onCheckedChange = { callbacks.onSelectBackdrop(mode) },
                    shapes = shapes,
                    colors = ToggleButtonDefaults.colors(),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1)
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            val formats = listOf(
                RembgExportFormat.PNG to "PNG",
                RembgExportFormat.JPG to "JPG",
            )
            formats.forEachIndexed { idx, (fmt, label) ->
                val shapes = when (idx) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    else -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                }
                ToggleButton(
                    checked = state.exportFormat == fmt,
                    onCheckedChange = { callbacks.onSelectExportFormat(fmt) },
                    shapes = shapes,
                    colors = ToggleButtonDefaults.colors(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun BgRemoverActionToolbar(
    state: BackgroundRemoverUiState,
    callbacks: BackgroundRemoverCallbacks,
) {
    val colors = MaterialTheme.colorScheme
    var menuExpanded by remember { mutableStateOf(false) }

    Surface(
        color = colors.surfaceContainerHigh,
        shape = RoundedCornerShape(28.dp),
        tonalElevation = 3.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            IconButton(
                onClick = callbacks.onPickImage,
                enabled = !state.isProcessing,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_tab_image),
                    contentDescription = stringResource(R.string.vf_bg_change_photo_cd),
                    tint = colors.onSurfaceVariant,
                )
            }

            if (!state.hasResult) {
                val execInteraction = remember { MutableInteractionSource() }
                Button(
                    onClick = callbacks.onExecuteRemoval,
                    enabled = !state.isProcessing,
                    shapes = ButtonDefaults.shapes(),
                    interactionSource = execInteraction,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .vfPressScale(execInteraction),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_eraser),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.vf_bg_execute), maxLines = 2, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
                }
            } else {
                FilledTonalButton(
                    onClick = callbacks.onEnterRefine,
                    enabled = !state.isProcessing,
                    shapes = ButtonDefaults.shapes(),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_brush),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.vf_bg_refine), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }

                val isSaving = state.saveState == BackgroundRemoverController.SaveCutoutState.SAVING
                val isSaved = state.saveState == BackgroundRemoverController.SaveCutoutState.SAVED
                val saveInteraction = remember { MutableInteractionSource() }
                Button(
                    onClick = callbacks.onSave,
                    enabled = !state.isProcessing && !isSaving,
                    shapes = ButtonDefaults.shapes(),
                    interactionSource = saveInteraction,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .vfPressScale(saveInteraction),
                ) {
                    if (isSaving) {
                        LoadingIndicator(
                            color = colors.onPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                    } else {
                        Icon(
                            painter = painterResource(if (isSaved) R.drawable.ic_done else R.drawable.ic_action_save),
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = stringResource(
                            when (state.saveState) {
                                BackgroundRemoverController.SaveCutoutState.SAVING -> R.string.vf_bg_saving
                                BackgroundRemoverController.SaveCutoutState.SAVED -> R.string.vf_bg_saved
                                else -> R.string.vf_common_save
                            },
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Box {
                    IconButton(
                        onClick = { menuExpanded = true },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_more_vert),
                            contentDescription = stringResource(R.string.vf_bg_more_cd),
                            tint = colors.onSurfaceVariant,
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.vf_bg_save_sticker)) },
                            leadingIcon = { Icon(painterResource(R.drawable.ic_sticker), null) },
                            onClick = {
                                menuExpanded = false
                                callbacks.onMenuAction(RembgCutoutAction.SAVE_AS_STICKER)
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.vf_bg_copy_image)) },
                            leadingIcon = { Icon(painterResource(R.drawable.ic_action_copy), null) },
                            onClick = {
                                menuExpanded = false
                                callbacks.onMenuAction(RembgCutoutAction.COPY_IMAGE)
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.vf_common_share)) },
                            leadingIcon = { Icon(painterResource(R.drawable.ic_action_share), null) },
                            onClick = {
                                menuExpanded = false
                                callbacks.onMenuAction(RembgCutoutAction.SHARE_IMAGE)
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.vf_bg_reprocess)) },
                            leadingIcon = { Icon(painterResource(R.drawable.ic_reset), null) },
                            onClick = {
                                menuExpanded = false
                                callbacks.onMenuAction(RembgCutoutAction.REPROCESS)
                            },
                        )
                        if (state.hasOriginalMatte) {
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = {
                                    val dims = if (state.originalWidth > 0 && state.originalHeight > 0) {
                                        " (${state.originalWidth}×${state.originalHeight})"
                                    } else ""
                                    Text(stringResource(R.string.vf_bg_export_orig, dims))
                                },
                                leadingIcon = { Icon(painterResource(R.drawable.ic_action_save), null) },
                                enabled = state.canExportOriginalRes,
                                onClick = {
                                    menuExpanded = false
                                    callbacks.onMenuAction(RembgCutoutAction.EXPORT_ORIGINAL_RES)
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BgRemoverRefineToolbar(
    state: BackgroundRemoverUiState,
    callbacks: BackgroundRemoverCallbacks,
) {
    val colors = MaterialTheme.colorScheme
    val sliderState = remember {
        SliderState(
            value = state.brushRadiusPx.coerceIn(4f, 120f),
            steps = 57,
            trackRange = 4f..120f,
        )
    }
    LaunchedEffect(state.brushRadiusPx) {
        val target = state.brushRadiusPx.coerceIn(4f, 120f)
        if (abs(sliderState.value - target) > 0.5f) {
            sliderState.value = target
        }
    }

    Surface(
        color = colors.surfaceContainerHigh,
        shape = RoundedCornerShape(24.dp),
        tonalElevation = 3.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                ToggleButton(
                    checked = state.brushMode == RefineBrushCanvasView.BrushMode.ERASE,
                    onCheckedChange = { callbacks.onSelectBrushMode(RefineBrushCanvasView.BrushMode.ERASE) },
                    shapes = ButtonGroupDefaults.connectedLeadingButtonShapes(),
                    colors = ToggleButtonDefaults.colors(),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(painterResource(R.drawable.ic_eraser), null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.vf_bg_erase), style = MaterialTheme.typography.labelMedium, maxLines = 1)
                }
                ToggleButton(
                    checked = state.brushMode == RefineBrushCanvasView.BrushMode.RESTORE,
                    onCheckedChange = { callbacks.onSelectBrushMode(RefineBrushCanvasView.BrushMode.RESTORE) },
                    shapes = ButtonGroupDefaults.connectedTrailingButtonShapes(),
                    colors = ToggleButtonDefaults.colors(),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(painterResource(R.drawable.ic_brush), null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.vf_bg_restore), style = MaterialTheme.typography.labelMedium, maxLines = 1)
                }
                Spacer(Modifier.weight(1f))
                FilledTonalIconButton(
                    onClick = callbacks.onRefineUndo,
                    enabled = state.canUndo,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(painterResource(R.drawable.ic_undo), contentDescription = stringResource(R.string.vf_bg_undo_cd), modifier = Modifier.size(18.dp))
                }
                FilledTonalIconButton(
                    onClick = callbacks.onRefineRedo,
                    enabled = state.canRedo,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(painterResource(R.drawable.ic_redo), contentDescription = stringResource(R.string.vf_bg_redo_cd), modifier = Modifier.size(18.dp))
                }
                IconButton(
                    onClick = callbacks.onRefineResetZoom,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(painterResource(R.drawable.ic_reset), contentDescription = stringResource(R.string.vf_bg_reset_brush_zoom_cd), modifier = Modifier.size(18.dp))
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_brush),
                    contentDescription = null,
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
                val haptics = rememberVfSliderHaptics()
                val brushCd = stringResource(R.string.vf_bg_brush_cd)
                Slider(
                    state = sliderState,
                    onValueChange = { next ->
                        sliderState.value = next
                        haptics.onValueChanged(next, 6f..120f, buckets = 22)
                        callbacks.onBrushRadiusChange(next)
                    },
                    onValueChangeFinished = {
                        haptics.reset()
                        callbacks.onBrushPreviewFinished()
                    },
                    modifier = Modifier
                        .weight(1f)
                        .semantics { contentDescription = brushCd },
                )
                Text(
                    text = "${sliderState.value.toInt()} px",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = callbacks.onRefineCancel,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                ) {
                    Icon(painterResource(R.drawable.ic_close), null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.vf_common_cancel))
                }
                val applyInteraction = remember { MutableInteractionSource() }
                Button(
                    onClick = callbacks.onRefineApply,
                    shapes = ButtonDefaults.shapes(),
                    interactionSource = applyInteraction,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .vfPressScale(applyInteraction),
                ) {
                    Icon(painterResource(R.drawable.ic_done), null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.vf_common_apply))
                }
            }
        }
    }
}
