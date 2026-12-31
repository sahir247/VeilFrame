@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package com.veilframe.app.ui.compose.motion

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import com.veilframe.app.ui.compose.components.VfExpressiveReveal
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.veilframe.app.R
import com.veilframe.app.media.MotionLabController.MotionMethod
import com.veilframe.app.ui.compose.components.VfMorphingIconBadge
import com.veilframe.app.ui.compose.components.VfStatusBadge
import com.veilframe.app.ui.compose.components.VfStatusTone

data class MotionRateChipUi(
    val label: String = "",
    val enabled: Boolean = true,
)

data class MotionLabUiState(
    val hasSource: Boolean = false,
    val readingSource: Boolean = false,
    val sourceSummary: String = "",
    val method: MotionMethod = MotionMethod.RIFE,
    val isTargetCfr: Boolean = true,
    val multiplier: Int = 2,
    val cfrChip: MotionRateChipUi = MotionRateChipUi("", true),
    val x2Chip: MotionRateChipUi = MotionRateChipUi("", true),
    val x4Chip: MotionRateChipUi = MotionRateChipUi("", true),
    val activeModelName: String = "",
    val activeModelDetails: String = "",
    val activeModelReady: Boolean = false,
    val isBusy: Boolean = false,
    val showProgress: Boolean = false,
    val progressIndeterminate: Boolean = true,
    val progressPercent: Int = 0,
    val statusText: String = "",
    val hasResult: Boolean = false,
    val savingResult: Boolean = false,
    val resultInfo: String = "",
)

class MotionLabCallbacks(
    val onBack: () -> Unit,
    val onPickVideo: () -> Unit,
    val onTrimVideo: () -> Unit,
    val onSelectMethod: (MotionMethod) -> Unit,
    val onSelectCfr: () -> Unit,
    val onSelect2x: () -> Unit,
    val onSelect4x: () -> Unit,
    val onOpenModels: () -> Unit,
    val onPrimaryAction: () -> Unit,
    val onDiscardResult: () -> Unit,
    val onSaveResult: () -> Unit,
    val onPreviewSource: () -> Unit,
    val onPreviewResult: () -> Unit,
)

/**
 * M3 Expressive (`1.5.0-beta02`) Motion Lab workspace.
 * - Progress indicator sits strictly above the dual Interpolate / Cancel button
 * - Connected `ToggleButton`s preserve target frame rate across method switches
 * - Spring `AnimatedVisibility` reveals RIFE model row, progress, and completed result
 */
@Composable
fun MotionLabComposeScreen(
    state: MotionLabUiState,
    cb: MotionLabCallbacks,
) {
    val motion = MaterialTheme.motionScheme

    Scaffold(
        modifier = Modifier.consumeWindowInsets(WindowInsets.safeDrawing),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0),
                title = {
                    Column {
                        Text(
                            text = stringResource(R.string.vf_ml_title),
                            style = MaterialTheme.typography.titleLargeEmphasized,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = stringResource(R.string.vf_ml_sub),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = cb.onBack) {
                        Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = stringResource(R.string.vf_common_back))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
    ) { padding ->
        BoxWithConstraints(
            contentAlignment = Alignment.TopCenter,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            val isWide = maxWidth >= 840.dp
            val sourceAndMethod: @Composable () -> Unit = {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    SourceVideoSection(state = state, cb = cb)
                    MethodSection(state = state, cb = cb)
                }
            }
            val rateAndExecution: @Composable () -> Unit = {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    TargetRateSection(state = state, cb = cb)

                    // Progress sits strictly ABOVE the dual Interpolate / Cancel action button
                    AnimatedVisibility(
                        visible = state.showProgress || state.statusText.isNotBlank(),
                        enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
                        exit = shrinkVertically(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
                    ) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            shape = MaterialTheme.shapes.large,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.padding(14.dp),
                            ) {
                                if (state.showProgress) {
                                    if (state.progressIndeterminate) {
                                        LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
                                    } else {
                                        LinearWavyProgressIndicator(
                                            progress = { (state.progressPercent / 100f).coerceIn(0f, 1f) },
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }
                                }
                                if (state.statusText.isNotBlank()) {
                                    Text(
                                        text = state.statusText,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                    )
                                }
                            }
                        }
                    }

                    // Dual Interpolate / Cancel action (hidden once Result card appears)
                    AnimatedVisibility(
                        visible = !state.hasResult,
                        enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
                        exit = shrinkVertically(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
                    ) {
                        val ctaHeight = ButtonDefaults.MediumContainerHeight
                        Button(
                            onClick = cb.onPrimaryAction,
                            enabled = state.isBusy || (state.hasSource && !state.readingSource),
                            shapes = ButtonDefaults.shapesFor(ctaHeight),
                            colors = if (state.isBusy) {
                                ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.errorContainer,
                                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                )
                            } else {
                                ButtonDefaults.buttonColors()
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = ctaHeight),
                        ) {
                            AnimatedContent(
                                targetState = state.isBusy,
                                transitionSpec = {
                                    fadeIn(motion.fastEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec())
                                },
                                label = "motion_cta_label",
                            ) { busy ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(
                                        painter = painterResource(if (busy) R.drawable.ic_close else R.drawable.ic_speed),
                                        contentDescription = null,
                                        modifier = Modifier.size(20.dp),
                                    )
                                    Text(
                                        text = stringResource(if (busy) R.string.vf_common_cancel else R.string.vf_ml_interpolate),
                                        style = ButtonDefaults.textStyleFor(ctaHeight),
                                    )
                                }
                            }
                        }
                    }

                    // Completed Result Card
                    AnimatedVisibility(
                        visible = state.hasResult,
                        enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
                        exit = shrinkVertically(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
                    ) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            shape = RoundedCornerShape(24.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.padding(18.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    VfMorphingIconBadge(
                                        iconRes = R.drawable.ic_check_circle,
                                        active = state.hasResult,
                                        size = 44.dp,
                                        iconSize = 22.dp,
                                        inactivePolygon = MaterialShapes.Circle,
                                        activePolygon = MaterialShapes.Cookie9Sided,
                                        rotateOnActive = 10f,
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = stringResource(R.string.vf_ml_result_ready),
                                            style = MaterialTheme.typography.titleMediumEmphasized,
                                        )
                                        Text(
                                            text = state.resultInfo,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                        )
                                    }
                                }
                                FilledTonalButton(
                                    onClick = cb.onPreviewResult,
                                    enabled = !state.readingSource && !state.isBusy,
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                ) {
                                    Text(stringResource(R.string.vf_ml_preview_result))
                                }
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    TextButton(
                                        onClick = cb.onDiscardResult,
                                        enabled = !state.readingSource && !state.savingResult,
                                        colors = ButtonDefaults.textButtonColors(
                                            contentColor = MaterialTheme.colorScheme.error,
                                        ),
                                        modifier = Modifier
                                            .weight(0.8f)
                                            .heightIn(min = 48.dp),
                                    ) {
                                        Text(stringResource(R.string.vf_ml_discard), maxLines = 1)
                                    }
                                    Button(
                                        onClick = cb.onSaveResult,
                                        enabled = !state.readingSource && !state.savingResult,
                                        shapes = ButtonDefaults.shapes(),
                                        modifier = Modifier
                                            .weight(1.3f)
                                            .heightIn(min = 48.dp),
                                    ) {
                                        Icon(painterResource(R.drawable.ic_action_save), null, Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(stringResource(if (state.savingResult) R.string.vf_ml_saving else R.string.vf_common_save_video), maxLines = 1)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (isWide) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                    verticalAlignment = Alignment.Top,
                    modifier = Modifier
                        .fillMaxSize()
                        .widthIn(max = 1120.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) { sourceAndMethod() }
                    Column(modifier = Modifier.weight(1f)) { rateAndExecution() }
                }
            } else {
                Column(
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .widthIn(max = 720.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    sourceAndMethod()
                    rateAndExecution()
                    Spacer(Modifier.height(16.dp))
                }
            }
        }
    }
}

@Composable
private fun SourceVideoSection(
    state: MotionLabUiState,
    cb: MotionLabCallbacks,
) {
    val motion = MaterialTheme.motionScheme
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(24.dp),
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(motion.defaultSpatialSpec()),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(16.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                VfMorphingIconBadge(
                    iconRes = R.drawable.ic_tab_video,
                    active = state.hasSource,
                    size = 48.dp,
                    iconSize = 22.dp,
                    inactivePolygon = MaterialShapes.Circle,
                    activePolygon = MaterialShapes.Cookie9Sided,
                    rotateOnActive = 8f,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.vf_ml_source_video),
                        style = MaterialTheme.typography.titleSmallEmphasized,
                    )
                    Text(
                        text = if (state.readingSource) stringResource(R.string.vf_ml_reading)
                        else state.sourceSummary.ifBlank { stringResource(R.string.vf_ml_no_video_selected) },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.MiddleEllipsis,
                    )
                }
            }
            if (state.readingSource) {
                LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
            } else if (state.hasSource) {
                TextButton(
                    onClick = cb.onPreviewSource,
                    enabled = !state.isBusy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.vf_ml_preview_source)) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                FilledTonalButton(
                    onClick = cb.onPickVideo,
                    enabled = !state.isBusy,
                    shapes = ButtonDefaults.shapes(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                ) {
                    Icon(painterResource(R.drawable.ic_tab_video), null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(if (state.hasSource) R.string.vf_ml_change_video else R.string.vf_ml_select_video), maxLines = 2, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
                }
                VfExpressiveReveal(visible = state.hasSource) {
                    OutlinedButton(
                        onClick = cb.onTrimVideo,
                        enabled = !state.isBusy && !state.readingSource,
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Icon(painterResource(R.drawable.ic_trim), null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.vf_ml_trim), maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun MethodSection(
    state: MotionLabUiState,
    cb: MotionLabCallbacks,
) {
    val motion = MaterialTheme.motionScheme
    val fontScale = LocalDensity.current.fontScale
    val stackLargeType = fontScale >= 1.4f
    val methods = listOf(
        MotionMethod.RIFE to stringResource(R.string.vf_ml_method_rife),
        MotionMethod.DIS to stringResource(R.string.vf_ml_method_dis),
        MotionMethod.FARNEBACK to stringResource(R.string.vf_ml_method_quality),
    )
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = stringResource(R.string.vf_ml_method),
            style = MaterialTheme.typography.labelLargeEmphasized,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        if (stackLargeType) {
            Column(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                methods.forEachIndexed { idx, (method, label) ->
                    val shape = when (idx) {
                        0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                        methods.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                    }
                    ToggleButton(
                        checked = state.method == method,
                        enabled = !state.isBusy,
                        onCheckedChange = { checked -> if (checked) cb.onSelectMethod(method) },
                        shapes = shape,
                        colors = ToggleButtonDefaults.colors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            checkedContainerColor = MaterialTheme.colorScheme.primary,
                            checkedContentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        } else {
            Row(
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                methods.forEachIndexed { idx, (method, label) ->
                    val shape = when (idx) {
                        0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                        methods.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                    }
                    ToggleButton(
                        checked = state.method == method,
                        enabled = !state.isBusy,
                        onCheckedChange = { checked -> if (checked) cb.onSelectMethod(method) },
                        shapes = shape,
                        colors = ToggleButtonDefaults.colors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            checkedContainerColor = MaterialTheme.colorScheme.primary,
                            checkedContentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                        contentPadding = PaddingValues(horizontal = 8.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) {
                        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = state.method == MotionMethod.RIFE,
            enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
            exit = shrinkVertically(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
        ) {
            Surface(
                onClick = { if (!state.isBusy) cb.onOpenModels() },
                enabled = !state.isBusy,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (stackLargeType) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_speed),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(22.dp),
                            )
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = state.activeModelName,
                                    style = MaterialTheme.typography.titleSmallEmphasized,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                VfStatusBadge(
                                    label = stringResource(if (state.activeModelReady) R.string.vf_ml_ready else R.string.vf_ml_download_needed),
                                    tone = if (state.activeModelReady) VfStatusTone.SUCCESS else VfStatusTone.WARNING,
                                )
                                if (state.activeModelDetails.isNotBlank()) {
                                    Text(
                                        text = state.activeModelDetails,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 3,
                                    )
                                }
                            }
                        }
                        FilledTonalButton(
                            onClick = cb.onOpenModels,
                            enabled = !state.isBusy,
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.vf_ml_models), maxLines = 1)
                        }
                    }
                } else {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_speed),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp),
                        )
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = state.activeModelName,
                                style = MaterialTheme.typography.titleSmallEmphasized,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            VfStatusBadge(
                                label = stringResource(if (state.activeModelReady) R.string.vf_ml_ready else R.string.vf_ml_download_needed),
                                tone = if (state.activeModelReady) VfStatusTone.SUCCESS else VfStatusTone.WARNING,
                            )
                            if (state.activeModelDetails.isNotBlank()) {
                                Text(
                                    text = state.activeModelDetails,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                )
                            }
                        }
                        FilledTonalButton(
                            onClick = cb.onOpenModels,
                            enabled = !state.isBusy,
                            shapes = ButtonDefaults.shapes(),
                            contentPadding = PaddingValues(horizontal = 12.dp),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.vf_ml_models), maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TargetRateSection(
    state: MotionLabUiState,
    cb: MotionLabCallbacks,
) {
    val activeIdx = when {
        !state.isTargetCfr && state.multiplier == 4 -> 2
        !state.isTargetCfr && state.multiplier == 2 -> 1
        else -> 0
    }
    val chips = listOf(
        state.cfrChip to cb.onSelectCfr,
        state.x2Chip to cb.onSelect2x,
        state.x4Chip to cb.onSelect4x,
    )
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = stringResource(R.string.vf_ml_target_fps),
            style = MaterialTheme.typography.labelLargeEmphasized,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            chips.forEachIndexed { idx, (spec, onClick) ->
                ToggleButton(
                    checked = activeIdx == idx,
                    enabled = spec.enabled && !state.isBusy,
                    onCheckedChange = { checked -> if (checked) onClick() },
                    shapes = when (idx) {
                        0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                        chips.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                    },
                    colors = ToggleButtonDefaults.colors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        checkedContainerColor = MaterialTheme.colorScheme.primary,
                        checkedContentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Text(spec.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
