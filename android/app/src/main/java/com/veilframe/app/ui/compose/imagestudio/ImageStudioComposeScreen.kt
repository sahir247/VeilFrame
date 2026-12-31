@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package com.veilframe.app.ui.compose.imagestudio

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.animation.animateContentSize
import com.veilframe.app.R
import com.veilframe.app.ui.compose.components.VfDpiSelectorSection
import com.veilframe.app.ui.compose.components.vfClearFocusOnTapOutside
import com.veilframe.app.ui.compose.components.VfExpressiveReveal
import com.veilframe.app.ui.compose.components.VfMorphingIconBadge
import com.veilframe.app.ui.compose.components.VfStatusBadge
import com.veilframe.app.ui.compose.components.VfStatusTone
import com.veilframe.app.ui.compose.components.rememberVfSliderHaptics
import com.veilframe.app.ui.compose.components.vfPressScale
import kotlin.math.abs

@Composable
internal fun ImageStudioComposeScreen(
    state: ImageStudioUiState,
    beforeBitmap: Bitmap?,
    afterBitmap: Bitmap?,
    callbacks: ImageStudioCallbacks,
) {
    val colors = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme

    Scaffold(
        modifier = Modifier.vfClearFocusOnTapOutside(),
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
                    IconButton(onClick = callbacks.onBack, modifier = Modifier.size(48.dp)) {
                        Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = stringResource(R.string.vf_common_back))
                    }
                },
                title = {
                    Column {
                        Text(
                            text = stringResource(R.string.vf_is_title),
                            style = MaterialTheme.typography.titleLargeEmphasized,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = if (state.totalCount > 1) {
                                stringResource(R.string.vf_common_n_of_m_selected, state.currentIndex + 1, state.totalCount)
                            } else {
                                stringResource(R.string.vf_is_subtitle)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                actions = {
                    if (state.hasMedia) {
                        IconButton(
                            onClick = callbacks.onAddMoreImages,
                            enabled = !state.isProcessing,
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(painterResource(R.drawable.ic_add), contentDescription = stringResource(R.string.vf_is_add_more_cd))
                        }
                        TextButton(
                            onClick = callbacks.onClearAll,
                            enabled = !state.isProcessing,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.vf_common_clear))
                        }
                    }
                },
            )
        },
        bottomBar = {
            if (state.hasMedia) {
                ImageStudioBottomDock(state = state, callbacks = callbacks)
            }
        },
    ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            val isExpanded = maxWidth >= 840.dp && state.hasMedia

            AnimatedContent(
                targetState = state.hasMedia,
                transitionSpec = {
                    (fadeIn(motion.defaultEffectsSpec()) + scaleIn(motion.defaultSpatialSpec(), initialScale = 0.96f)) togetherWith
                        (fadeOut(motion.fastEffectsSpec()) + scaleOut(motion.fastSpatialSpec(), targetScale = 0.98f))
                },
                label = "image_studio_content",
            ) { hasMedia ->
                if (!hasMedia) {
                    ImageStudioEmptyPane(
                        isLoading = state.isLoading,
                        loadingStatus = state.loadingStatus,
                        onPickImages = callbacks.onPickImages,
                    )
                } else if (isExpanded) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            ImageStudioPreviewSection(state, beforeBitmap, afterBitmap, callbacks)
                            ImageStudioBatchStrip(state, callbacks)
                        }
                        Column(
                            modifier = Modifier
                                .width(390.dp)
                                .fillMaxHeight()
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            ImageStudioToolsSection(state, callbacks)
                            ImageStudioSummarySection(state, callbacks)
                            ImageStudioOutputSection(state, callbacks)
                            Spacer(Modifier.height(8.dp))
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        ImageStudioPreviewSection(state, beforeBitmap, afterBitmap, callbacks)
                        ImageStudioBatchStrip(state, callbacks)
                        ImageStudioToolsSection(state, callbacks)
                        ImageStudioSummarySection(state, callbacks)
                        ImageStudioOutputSection(state, callbacks)
                        Spacer(Modifier.height(8.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun ImageStudioEmptyPane(
    isLoading: Boolean,
    loadingStatus: String,
    onPickImages: () -> Unit,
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
            iconRes = R.drawable.ic_tab_image,
            active = true,
            size = 88.dp,
            iconSize = 40.dp,
            inactivePolygon = MaterialShapes.Circle,
            activePolygon = MaterialShapes.Cookie9Sided,
        )
        Spacer(Modifier.height(20.dp))
        Text(
            text = stringResource(R.string.vf_is_empty_title),
            style = MaterialTheme.typography.headlineSmallEmphasized,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.vf_is_empty_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 320.dp),
        )
        Spacer(Modifier.height(24.dp))
        VfExpressiveReveal(visible = isLoading) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.widthIn(max = 260.dp).padding(bottom = 16.dp),
            ) {
                LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(loadingStatus.ifBlank { stringResource(R.string.vf_common_loading) }, style = MaterialTheme.typography.bodySmall)
            }
        }
        val pickInteraction = remember { MutableInteractionSource() }
        Button(
            onClick = onPickImages,
            enabled = !isLoading,
            shapes = ButtonDefaults.shapes(),
            interactionSource = pickInteraction,
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 14.dp),
            modifier = Modifier.heightIn(min = 52.dp).vfPressScale(pickInteraction),
        ) {
            Icon(painterResource(R.drawable.ic_add), null, Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.vf_is_choose_images))
        }
    }
}

@Composable
private fun ImageStudioPreviewSection(
    state: ImageStudioUiState,
    beforeBitmap: Bitmap?,
    afterBitmap: Bitmap?,
    callbacks: ImageStudioCallbacks,
) {
    val colors = MaterialTheme.colorScheme
    var showBefore by remember { mutableStateOf(false) }
    val activeBmp = if (showBefore) beforeBitmap else (afterBitmap ?: beforeBitmap)
    val safeBmp = remember(activeBmp) { activeBmp?.takeUnless { it.isRecycled }?.asImageBitmap() }

    Surface(
        color = colors.surfaceContainerLow,
        shape = RoundedCornerShape(22.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 190.dp, max = 340.dp)
                    .aspectRatio(4f / 3f, matchHeightConstraintsFirst = false),
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    color = colors.surfaceContainerLowest,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    if (safeBmp != null) {
                        val visualScale = if (showBefore) 1f else state.previewScale.coerceIn(0.2f, 2.5f)
                        Image(
                            bitmap = safeBmp,
                            contentDescription = stringResource(if (showBefore) R.string.vf_is_original_preview_cd else R.string.vf_is_edited_preview_cd),
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    scaleX = visualScale
                                    scaleY = visualScale
                                },
                        )
                    }
                }
                Box(modifier = Modifier.align(Alignment.TopStart).padding(8.dp)) {
                    VfStatusBadge(
                        label = stringResource(
                            if (showBefore) R.string.vf_is_original
                            else if (state.hasResult) R.string.vf_is_result
                            else R.string.vf_is_preview,
                        ),
                        tone = if (state.hasResult && !showBefore) VfStatusTone.SUCCESS else VfStatusTone.INFO,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                ToggleButton(
                    checked = showBefore,
                    onCheckedChange = { showBefore = true },
                    shapes = ButtonGroupDefaults.connectedLeadingButtonShapes(),
                    colors = ToggleButtonDefaults.colors(),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.vf_is_original), maxLines = 2, textAlign = TextAlign.Center) }
                ToggleButton(
                    checked = !showBefore,
                    onCheckedChange = { showBefore = false },
                    shapes = ButtonGroupDefaults.connectedTrailingButtonShapes(),
                    colors = ToggleButtonDefaults.colors(),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.vf_is_edited), maxLines = 2, textAlign = TextAlign.Center) }
                IconButton(
                    onClick = callbacks.onResetView,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(painterResource(R.drawable.ic_reset), contentDescription = stringResource(R.string.vf_is_reset_zoom_cd))
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = state.currentFileName,
                        style = MaterialTheme.typography.titleSmallEmphasized,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${state.beforeSizeText} → ${state.afterSizeText}",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(
                    onClick = callbacks.onRemoveCurrent,
                    enabled = !state.isProcessing,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(painterResource(R.drawable.ic_delete), contentDescription = stringResource(R.string.vf_is_remove_current_cd))
                }
            }
            if (state.comparisonRatioText.isNotBlank()) {
                Text(
                    text = state.comparisonRatioText,
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.primary,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
    }
}

@Composable
private fun ImageStudioBatchStrip(
    state: ImageStudioUiState,
    callbacks: ImageStudioCallbacks,
) {
    if (state.totalCount <= 1) return
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        IconButton(
            onClick = { callbacks.onSelectIndex(state.currentIndex - 1) },
            enabled = state.currentIndex > 0 && !state.isProcessing,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = stringResource(R.string.vf_is_prev_cd))
        }
        LazyRow(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(state.thumbnails, key = { it.index }) { thumb ->
                val selected = thumb.index == state.currentIndex
                val safeThumb = remember(thumb.previewBitmap) {
                    thumb.previewBitmap?.takeUnless { it.isRecycled }?.asImageBitmap()
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    border = if (selected) BorderStroke(2.dp, colors.primary) else null,
                    modifier = Modifier
                        .size(52.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .semantics { this.selected = selected }
                        .clickable(enabled = !state.isProcessing) { callbacks.onSelectIndex(thumb.index) },
                ) {
                    if (safeThumb != null) {
                        Image(
                            bitmap = safeThumb,
                            contentDescription = thumb.displayName,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }
        IconButton(
            onClick = { callbacks.onSelectIndex(state.currentIndex + 1) },
            enabled = state.currentIndex < state.totalCount - 1 && !state.isProcessing,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(painterResource(R.drawable.ic_arrow_forward), contentDescription = stringResource(R.string.vf_is_next_cd))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ImageStudioToolsSection(
    state: ImageStudioUiState,
    callbacks: ImageStudioCallbacks,
) {
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.vf_is_tools), style = MaterialTheme.typography.titleSmallEmphasized, color = colors.onSurface)
        val tools = listOf(
            Triple(ImageStudioTool.CROP, stringResource(R.string.vf_is_tool_crop), R.drawable.ic_crop),
            Triple(ImageStudioTool.RESIZE, stringResource(R.string.vf_is_tool_resize), R.drawable.ic_resize),
            Triple(ImageStudioTool.ROTATE, stringResource(R.string.vf_is_tool_rotate), R.drawable.ic_rotate),
            Triple(ImageStudioTool.FILTER, stringResource(R.string.vf_is_tool_filter), R.drawable.ic_color_filter),
            Triple(ImageStudioTool.BLUR, stringResource(R.string.vf_is_tool_blur), R.drawable.ic_blur),
            Triple(ImageStudioTool.WATERMARK, stringResource(R.string.vf_is_tool_text), R.drawable.ic_text),
            Triple(ImageStudioTool.EXIF, stringResource(R.string.vf_is_tool_exif), R.drawable.ic_exif),
            Triple(ImageStudioTool.PII_REDACT, stringResource(R.string.vf_is_tool_redact), R.drawable.ic_shield_image),
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            tools.forEach { (tool, label, iconRes) ->
                FilledTonalButton(
                    onClick = { callbacks.onOpenTool(tool) },
                    enabled = !state.isProcessing,
                    shapes = ButtonDefaults.shapes(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(painterResource(iconRes), contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(label, maxLines = 1)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ImageStudioSummarySection(
    state: ImageStudioUiState,
    callbacks: ImageStudioCallbacks,
) {
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.vf_common_active_edits),
                style = MaterialTheme.typography.titleSmallEmphasized,
                color = colors.onSurface,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = callbacks.onUndo,
                enabled = state.canUndo && !state.isProcessing,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(painterResource(R.drawable.ic_undo), contentDescription = stringResource(R.string.vf_is_undo_cd))
            }
            IconButton(
                onClick = callbacks.onRedo,
                enabled = state.canRedo && !state.isProcessing,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(painterResource(R.drawable.ic_redo), contentDescription = stringResource(R.string.vf_is_redo_cd))
            }
            if (state.hasEdits) {
                TextButton(
                    onClick = callbacks.onResetEditsRequested,
                    enabled = !state.isProcessing,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.vf_common_reset_edits), color = colors.error)
                }
            }
        }
        val motion = MaterialTheme.motionScheme
        AnimatedContent(
            targetState = state.editSummaryItems,
            transitionSpec = {
                fadeIn(motion.fastEffectsSpec()) togetherWith
                    fadeOut(motion.fastEffectsSpec())
            },
            label = "image_edit_summary",
            modifier = Modifier.animateContentSize(motion.defaultSpatialSpec()),
        ) { items ->
            if (items.isEmpty()) {
                Text(
                    text = stringResource(R.string.vf_is_no_edits),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            } else {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items.forEach { line ->
                        VfStatusBadge(label = line, tone = VfStatusTone.NEUTRAL)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ImageStudioOutputSection(
    state: ImageStudioUiState,
    callbacks: ImageStudioCallbacks,
) {
    val colors = MaterialTheme.colorScheme
    val qualityState = remember {
        SliderState(
            value = state.quality.toFloat().coerceIn(10f, 100f),
            steps = 89,
            trackRange = 10f..100f,
        )
    }
    LaunchedEffect(state.quality) {
        if (abs(qualityState.value - state.quality) > 0.5f) {
            qualityState.value = state.quality.toFloat().coerceIn(10f, 100f)
        }
    }
    val targetState = remember {
        SliderState(
            value = state.targetSizeKb.toFloat().coerceIn(10f, 2000f),
            trackRange = 10f..2000f,
        )
    }
    LaunchedEffect(state.targetSizeKb) {
        if (abs(targetState.value - state.targetSizeKb) > 1f) {
            targetState.value = state.targetSizeKb.toFloat().coerceIn(10f, 2000f)
        }
    }

    HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.5f))
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(stringResource(R.string.vf_is_output_section), style = MaterialTheme.typography.titleSmallEmphasized)

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            IMAGE_STUDIO_FORMATS.forEach { fmt ->
                val enabled = fmt !in state.disabledFormats && !state.isProcessing
                FilterChip(
                    selected = state.format.equals(fmt, ignoreCase = true),
                    onClick = { callbacks.onSelectFormat(fmt) },
                    enabled = enabled,
                    label = { Text(fmt, maxLines = 1) },
                )
            }
        }

        if (!state.streamConstraintNotice.isNullOrBlank()) {
            Text(
                text = state.streamConstraintNotice,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            ToggleButton(
                checked = !state.isTargetSizeMode,
                onCheckedChange = { callbacks.onSelectCompressionMode(false) },
                enabled = !state.isProcessing,
                shapes = ButtonGroupDefaults.connectedLeadingButtonShapes(),
                colors = ToggleButtonDefaults.colors(),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.vf_is_quality_pct), maxLines = 2, textAlign = TextAlign.Center) }
            ToggleButton(
                checked = state.isTargetSizeMode,
                onCheckedChange = { callbacks.onSelectCompressionMode(true) },
                enabled = !state.isProcessing,
                shapes = ButtonGroupDefaults.connectedTrailingButtonShapes(),
                colors = ToggleButtonDefaults.colors(),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.vf_is_target_size), maxLines = 2, textAlign = TextAlign.Center) }
        }

        val qualityHaptics = rememberVfSliderHaptics()
        val targetHaptics = rememberVfSliderHaptics()
        val modeMotion = MaterialTheme.motionScheme
        AnimatedContent(
            targetState = state.isTargetSizeMode,
            transitionSpec = {
                fadeIn(modeMotion.fastEffectsSpec()) togetherWith
                    fadeOut(modeMotion.fastEffectsSpec())
            },
            label = "image_compression_mode",
            modifier = Modifier.animateContentSize(modeMotion.defaultSpatialSpec()),
        ) { isTarget ->
            if (!isTarget) {
                if (!state.format.equals("PNG", ignoreCase = true)) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(modifier = Modifier.fillMaxWidth()) {
                            Text(state.qualityLabel, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                            Text(state.qualityReadout, style = MaterialTheme.typography.labelLarge, color = colors.primary)
                        }
                        Slider(
                            state = qualityState,
                            onValueChange = {
                                qualityState.value = it
                                qualityHaptics.onValueChanged(it, 10f..100f, buckets = 18)
                                callbacks.onQualityChange(it.toInt())
                            },
                            onValueChangeFinished = { qualityHaptics.reset() },
                            enabled = !state.isProcessing,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.vf_is_target_ceiling), style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                        Text(stringResource(R.string.vf_is_kb_value, state.targetSizeKb), style = MaterialTheme.typography.labelLarge, color = colors.primary)
                    }
                    Slider(
                        state = targetState,
                        onValueChange = {
                            targetState.value = it
                            targetHaptics.onValueChanged(it, 10f..2000f, buckets = 24)
                            callbacks.onTargetSizeKbChange(it.toInt())
                        },
                        onValueChangeFinished = { targetHaptics.reset() },
                        enabled = !state.isProcessing,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        IMAGE_TARGET_SIZE_PRESETS_KB.forEach { kb ->
                            FilterChip(
                                selected = state.targetSizeKb == kb,
                                onClick = { callbacks.onTargetSizeKbChange(kb) },
                                enabled = !state.isProcessing,
                                label = {
                                    Text(
                                        if (kb >= 1000) stringResource(R.string.vf_is_1mb)
                                        else stringResource(R.string.vf_is_kb_value, kb),
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }

        VfDpiSelectorSection(
            label = stringResource(R.string.vf_is_dpi_label),
            selectedDpi = state.outputDpi,
            minDpi = com.veilframe.app.media.metadata.ImageDpiMetadata.MIN_IMAGE_DPI,
            maxDpi = com.veilframe.app.media.metadata.ImageDpiMetadata.MAX_IMAGE_DPI,
            includeDefaultOption = true,
            enabled = !state.isProcessing && state.supportsDpiMetadata,
            helperText = stringResource(
                if (state.supportsDpiMetadata) R.string.vf_is_dpi_hint
                else R.string.vf_is_dpi_unsupported_hint,
            ),
            onDpiSelected = callbacks.onDpiChange,
        )

        OutlinedTextField(
            value = state.outputFilename,
            onValueChange = callbacks.onOutputFilenameChange,
            label = { Text(stringResource(R.string.vf_common_output_filename)) },
            singleLine = true,
            enabled = !state.isProcessing,
            modifier = Modifier.fillMaxWidth(),
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.vf_common_save_folder), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                Text(state.destinationName, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            TextButton(
                onClick = callbacks.onPickDestination,
                enabled = !state.isProcessing,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.vf_common_change))
            }
        }
    }
}

@Composable
private fun ImageStudioBottomDock(
    state: ImageStudioUiState,
    callbacks: ImageStudioCallbacks,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        color = colors.surfaceContainer,
        tonalElevation = 3.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            VfExpressiveReveal(visible = state.isProcessing || state.isLoading) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = (if (state.isProcessing) state.processingStatus else state.loadingStatus).ifBlank { stringResource(R.string.vf_common_processing) },
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurface,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
            if (!state.actualStatsText.isNullOrBlank() && state.hasResult && !state.isProcessing) {
                Text(
                    text = state.actualStatsText,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.primary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val dockMotion = MaterialTheme.motionScheme
            AnimatedContent(
                targetState = state.hasResult && !state.isProcessing,
                transitionSpec = {
                    (fadeIn(dockMotion.fastEffectsSpec()) + scaleIn(dockMotion.fastSpatialSpec(), 0.96f)) togetherWith
                        (fadeOut(dockMotion.fastEffectsSpec()) + scaleOut(dockMotion.fastSpatialSpec(), 0.96f))
                },
                label = "image_studio_dock",
                modifier = Modifier.animateContentSize(dockMotion.defaultSpatialSpec()),
            ) { showResultActions ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (showResultActions) {
                        val saveInteraction = remember { MutableInteractionSource() }
                        Button(
                            onClick = callbacks.onSaveResult,
                            shapes = ButtonDefaults.shapes(),
                            interactionSource = saveInteraction,
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp).vfPressScale(saveInteraction),
                        ) {
                            Icon(painterResource(R.drawable.ic_action_save), null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(if (state.totalCount > 1) R.string.vf_common_save_ellipsis else R.string.vf_common_save), maxLines = 1)
                        }
                        val shareInteraction = remember { MutableInteractionSource() }
                        OutlinedButton(
                            onClick = callbacks.onShareResult,
                            shapes = ButtonDefaults.shapes(),
                            interactionSource = shareInteraction,
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp).vfPressScale(shareInteraction),
                        ) {
                            Icon(painterResource(R.drawable.ic_action_share), null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(if (state.totalCount > 1) R.string.vf_common_share_ellipsis else R.string.vf_common_share), maxLines = 1)
                        }
                        IconButton(
                            onClick = callbacks.onExecuteOrCancel,
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(painterResource(R.drawable.ic_reset), contentDescription = stringResource(R.string.vf_common_compress_again))
                        }
                    } else {
                        val ctaInteraction = remember { MutableInteractionSource() }
                        Button(
                            onClick = callbacks.onExecuteOrCancel,
                            shapes = ButtonDefaults.shapes(),
                            colors = if (state.isProcessing) {
                                ButtonDefaults.buttonColors(containerColor = colors.error, contentColor = colors.onError)
                            } else {
                                ButtonDefaults.buttonColors()
                            },
                            interactionSource = ctaInteraction,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).vfPressScale(ctaInteraction),
                        ) {
                            Icon(
                                painterResource(if (state.isProcessing) R.drawable.ic_close else R.drawable.ic_compress),
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(state.executeLabel, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}
