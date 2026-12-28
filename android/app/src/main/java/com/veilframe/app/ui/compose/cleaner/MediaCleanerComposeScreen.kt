@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package com.veilframe.app.ui.compose.cleaner

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.veilframe.app.R
import com.veilframe.app.ui.compose.components.VfExpressiveReveal
import com.veilframe.app.ui.compose.components.rememberVfSliderHaptics
import com.veilframe.app.tools.JobState
import com.veilframe.app.tools.ToolMode

enum class CleanerBadgeTone { NEUTRAL, PASS, WARN, FAIL }

data class MediaCleanerUiState(
    val mode: ToolMode = ToolMode.VIDEO_CLEANER,
    val title: String = "Video Cleaner",
    val subtitle: String = "Metadata & noise control",
    val folderPickLabel: String = "Folder",
    val filePickLabel: String = "File",
    val targetSelected: Boolean = false,
    val targetIsFolder: Boolean = false,
    val targetPath: String = "No target selected",
    val targetDetails: String = "",
    val showSlider: Boolean = true,
    val sliderLabel: String = "CRF",
    val sliderValue: Float = 23f,
    val sliderMin: Float = 18f,
    val sliderMax: Float = 36f,
    val sliderSteps: Int = 17,
    val sliderReadout: String = "23",
    val showDepthControl: Boolean = false,
    val bundleFullDepth: Boolean = true,
    val bundleCustomDepth: Int = 3,
    val presetHeader: String = "Preset",
    val presetOptions: List<String> = emptyList(),
    val selectedPresetIndex: Int = 0,
    val formatHeader: String = "Format",
    val formatOptions: List<String> = emptyList(),
    val selectedFormatIndex: Int = 0,
    val switch1Title: String = "",
    val switch1Desc: String = "",
    val switch1Checked: Boolean = true,
    val switch2Title: String = "",
    val switch2Desc: String = "",
    val switch2Checked: Boolean = false,
    val switch3Title: String = "",
    val switch3Desc: String = "",
    val switch3Checked: Boolean = true,
    val privacyBadge: String = "Standard",
    val privacyBadgeTone: CleanerBadgeTone = CleanerBadgeTone.PASS,
    val privacyImpact1: String = "",
    val privacyImpact2: String = "",
    val privacyImpact3: String = "",
    val jobState: JobState = JobState.IDLE,
    val statusMessage: String = "Ready.",
    val progressPercent: Int = 0,
    val progressIndeterminate: Boolean = false,
    val progressDetails: String = "",
    val resultName: String? = null,
    val resultDetails: String? = null,
    val resultCanPreviewMarkdown: Boolean = false,
    val outputStale: Boolean = false,
    val consoleLogs: String = "",
    val executeLabel: String = "Select target",
)

/**
 * Compact universal Compose + Material 3 Expressive (`1.5.0-beta02`) workspace shared by all four
 * utility tools: Video Cleaner, Image Cleaner, Code Bundler, and Folder Scanner.
 * Consistent compact density, one opaque surface, zero XML header/dock sync or chip-morph jitter.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MediaCleanerScreen(
    state: MediaCleanerUiState,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onPickFolder: () -> Unit,
    onPickFile: () -> Unit,
    onClearTarget: () -> Unit,
    onSelectPreset: (Int) -> Unit,
    onSelectFormat: (Int) -> Unit,
    onSliderChange: (Float) -> Unit,
    onToggleBundleFullDepth: (Boolean) -> Unit = {},
    onStepBundleDepth: (Int) -> Unit = {},
    onToggleSwitch: (index: Int, checked: Boolean) -> Unit,
    onExecute: () -> Unit,
    onSaveResult: () -> Unit,
    onShareResult: () -> Unit,
    onPreviewResult: () -> Unit = {},
) {
    val isBusy = state.jobState in setOf(
        JobState.PREPARING,
        JobState.SCANNING,
        JobState.PROCESSING,
        JobState.FINALIZING,
    )
    val isComplete = state.jobState == JobState.COMPLETE && state.resultName != null
    val hasFreshResult = isComplete && !state.outputStale
    var consoleExpanded by remember(state.mode) { mutableStateOf(false) }
    val scrollState = rememberScrollState()
    LaunchedEffect(state.mode) {
        scrollState.scrollTo(0)
    }
    val haptics = LocalHapticFeedback.current

    val statusBadgeColor = when (state.jobState) {
        JobState.COMPLETE -> MaterialTheme.colorScheme.primaryContainer
        JobState.FAILED, JobState.CANCELLED -> MaterialTheme.colorScheme.errorContainer
        JobState.PREPARING, JobState.SCANNING, JobState.PROCESSING, JobState.FINALIZING ->
            MaterialTheme.colorScheme.tertiaryContainer
        JobState.IDLE -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val statusBadgeTextColor = when (state.jobState) {
        JobState.COMPLETE -> MaterialTheme.colorScheme.onPrimaryContainer
        JobState.FAILED, JobState.CANCELLED -> MaterialTheme.colorScheme.onErrorContainer
        JobState.PREPARING, JobState.SCANNING, JobState.PROCESSING, JobState.FINALIZING ->
            MaterialTheme.colorScheme.onTertiaryContainer
        JobState.IDLE -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0, 0, 0, 0),
                title = {
                    Column {
                        Text(
                            text = state.title,
                            style = MaterialTheme.typography.titleMediumEmphasized,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = state.subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack, shapes = IconButtonDefaults.shapes()) {
                        Icon(
                            painter = painterResource(R.drawable.ic_arrow_back),
                            contentDescription = stringResource(R.string.vf_common_back),
                        )
                    }
                },
                actions = {
                    Surface(
                        color = statusBadgeColor,
                        contentColor = statusBadgeTextColor,
                        shape = MaterialTheme.shapes.extraLarge,
                    ) {
                        Text(
                            text = state.jobState.name.lowercase().replaceFirstChar { it.uppercase() },
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier
                                .padding(horizontal = 8.dp, vertical = 3.dp)
                                .semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                    IconButton(onClick = onOpenSettings, shapes = IconButtonDefaults.shapes()) {
                        Icon(
                            painter = painterResource(R.drawable.ic_settings),
                            contentDescription = stringResource(R.string.vf_cl_settings_cd),
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
            )
        },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (hasFreshResult) {
                        Button(
                            onClick = onSaveResult,
                            shapes = ButtonDefaults.shapes(),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_action_save),
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.vf_common_save), style = MaterialTheme.typography.labelLarge, maxLines = 1)
                        }
                        FilledTonalButton(
                            onClick = onShareResult,
                            shapes = ButtonDefaults.shapes(),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_action_share),
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.vf_common_share), style = MaterialTheme.typography.labelLarge, maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = onExecute,
                            shapes = ButtonDefaults.shapes(),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.vf_cl_adjust), style = MaterialTheme.typography.labelMedium, maxLines = 1)
                        }
                    } else {
                        Button(
                            onClick = onExecute,
                            shapes = ButtonDefaults.shapes(),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                            colors = if (isBusy) {
                                ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.errorContainer,
                                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                )
                            } else {
                                ButtonDefaults.buttonColors()
                            },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp),
                        ) {
                            Icon(
                                painter = painterResource(
                                    when {
                                        isBusy -> R.drawable.ic_action_clear
                                        !state.targetSelected -> R.drawable.ic_folder_pick
                                        else -> R.drawable.ic_action_play
                                    },
                                ),
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = state.executeLabel,
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(scrollState)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 1. Target Picker (compact)
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = MaterialTheme.shapes.large,
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (!state.targetSelected) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilledTonalButton(
                            onClick = onPickFolder,
                            enabled = !isBusy,
                            shapes = ButtonDefaults.shapes(),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_folder_pick),
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = state.folderPickLabel,
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Button(
                            onClick = onPickFile,
                            enabled = !isBusy,
                            shapes = ButtonDefaults.shapes(),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_file_pick),
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = state.filePickLabel,
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = state.targetPath,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.MiddleEllipsis,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = state.targetDetails,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = if (state.targetIsFolder) onPickFolder else onPickFile,
                                enabled = !isBusy,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(
                                    text = stringResource(if (state.targetIsFolder) R.string.vf_cl_change_folder else R.string.vf_common_change),
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                            TextButton(
                                onClick = onClearTarget,
                                enabled = !isBusy,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                colors = ButtonDefaults.textButtonColors(
                                    contentColor = MaterialTheme.colorScheme.error,
                                ),
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(stringResource(R.string.vf_common_clear), style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }

            // 2. Preset Selector (Compact Connected ToggleButtons)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = state.presetHeader,
                    style = MaterialTheme.typography.labelLargeEmphasized,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 2.dp),
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    state.presetOptions.forEachIndexed { index, label ->
                        val checked = state.selectedPresetIndex == index
                        ToggleButton(
                            checked = checked,
                            onCheckedChange = {
                                if (!isBusy && it) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSelectPreset(index)
                                }
                            },
                            enabled = !isBusy,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            shapes = when (index) {
                                0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                state.presetOptions.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                                else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                            },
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
                                text = label,
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            // 3. Slider (Video / Image Cleaner only)
            if (state.showSlider) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = state.sliderLabel,
                            style = MaterialTheme.typography.labelLargeEmphasized,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            shape = MaterialTheme.shapes.small,
                        ) {
                            Text(
                                text = state.sliderReadout,
                                style = MaterialTheme.typography.labelMediumEmphasized.copy(fontFeatureSettings = "tnum"),
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }
                    val sliderState = remember(state.mode, state.sliderMin, state.sliderMax, state.sliderSteps) {
                        SliderState(
                            value = state.sliderValue.coerceIn(state.sliderMin, state.sliderMax),
                            steps = state.sliderSteps,
                            trackRange = state.sliderMin..state.sliderMax,
                        )
                    }
                    LaunchedEffect(state.sliderValue) {
                        val clamped = state.sliderValue.coerceIn(state.sliderMin, state.sliderMax)
                        if (kotlin.math.abs(sliderState.value - clamped) > 0.01f) {
                            sliderState.value = clamped
                        }
                    }
                    val haptics = rememberVfSliderHaptics()
                    Slider(
                        state = sliderState,
                        onValueChange = { newValue ->
                            val clamped = newValue.coerceIn(state.sliderMin, state.sliderMax)
                            sliderState.value = clamped
                            haptics.onValueChanged(clamped, state.sliderMin..state.sliderMax, buckets = if (state.sliderSteps in 1..40) state.sliderSteps + 1 else 20)
                            if (kotlin.math.abs(clamped - state.sliderValue) > 0.01f) {
                                onSliderChange(clamped)
                            }
                        },
                        onValueChangeFinished = { haptics.reset() },
                        enabled = !isBusy,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            // 3b. Directory Depth Stepper (Code Bundler only)
            if (state.showDepthControl) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.vf_cl_dir_depth),
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = if (state.bundleFullDepth) stringResource(R.string.vf_cl_full) else stringResource(R.string.vf_cl_max_depth, state.bundleCustomDepth),
                                style = MaterialTheme.typography.labelMediumEmphasized.copy(fontFeatureSettings = "tnum"),
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(end = 8.dp),
                            )
                            Switch(
                                checked = state.bundleFullDepth,
                                onCheckedChange = { if (!isBusy) onToggleBundleFullDepth(it) },
                                enabled = !isBusy,
                            )
                        }
                        VfExpressiveReveal(visible = !state.bundleFullDepth) {
                            val decreaseDepthDesc = stringResource(R.string.vf_cl_decrease_depth_cd)
                            val increaseDepthDesc = stringResource(R.string.vf_cl_increase_depth_cd)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                OutlinedButton(
                                    onClick = { onStepBundleDepth(-1) },
                                    enabled = !isBusy && state.bundleCustomDepth > 1,
                                    shapes = ButtonDefaults.shapes(),
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .widthIn(min = 48.dp)
                                        .semantics { contentDescription = decreaseDepthDesc },
                                ) { Text("−") }
                                Text(
                                    text = "${state.bundleCustomDepth}",
                                    style = MaterialTheme.typography.titleSmallEmphasized.copy(fontFeatureSettings = "tnum"),
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                )
                                OutlinedButton(
                                    onClick = { onStepBundleDepth(1) },
                                    enabled = !isBusy && state.bundleCustomDepth < 100,
                                    shapes = ButtonDefaults.shapes(),
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .widthIn(min = 48.dp)
                                        .semantics { contentDescription = increaseDepthDesc },
                                ) { Text("+") }
                            }
                        }
                    }
                }
            }

            // 4. Format Strip (compact)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = state.formatHeader,
                    style = MaterialTheme.typography.labelLargeEmphasized,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 2.dp),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    state.formatOptions.forEachIndexed { index, label ->
                        ToggleButton(
                            checked = state.selectedFormatIndex == index,
                            onCheckedChange = { if (!isBusy && it) onSelectFormat(index) },
                            enabled = !isBusy,
                            contentPadding = PaddingValues(horizontal = 11.dp, vertical = 5.dp),
                            colors = ToggleButtonDefaults.colors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                contentColor = MaterialTheme.colorScheme.onSurface,
                                checkedContainerColor = MaterialTheme.colorScheme.primary,
                                checkedContentColor = MaterialTheme.colorScheme.onPrimary,
                            ),
                            modifier = Modifier
                                .heightIn(min = 34.dp)
                                .semantics { role = Role.RadioButton },
                        ) {
                            Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1)
                        }
                    }
                }
            }

            // 5. Options (Compact SegmentedListItem)
            val switches = listOf(
                Triple(state.switch1Title, state.switch1Desc, state.switch1Checked),
                Triple(state.switch2Title, state.switch2Desc, state.switch2Checked),
                Triple(state.switch3Title, state.switch3Desc, state.switch3Checked),
            )
            Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
                switches.forEachIndexed { index, (title, desc, checked) ->
                    SegmentedListItem(
                        checked = checked,
                        onCheckedChange = { if (!isBusy) onToggleSwitch(index + 1, it) },
                        enabled = !isBusy,
                        shapes = ListItemDefaults.segmentedShapes(index = index, count = switches.size),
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
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        supportingContent = if (desc.isNotBlank()) {
                            { Text(desc, style = MaterialTheme.typography.bodySmall) }
                        } else null,
                        trailingContent = {
                            Switch(
                                checked = checked,
                                onCheckedChange = null,
                                enabled = !isBusy,
                            )
                        },
                    ) {
                        Text(title, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }

            // 6. Concise Privacy / Mode Summary
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = MaterialTheme.shapes.large,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(if (hasFreshResult) R.string.vf_cl_applied_summary else R.string.vf_cl_planned_changes),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        com.veilframe.app.ui.compose.components.VfStatusBadge(
                            label = state.privacyBadge,
                            tone = when (state.privacyBadgeTone) {
                                CleanerBadgeTone.PASS -> com.veilframe.app.ui.compose.components.VfStatusTone.SUCCESS
                                CleanerBadgeTone.WARN -> com.veilframe.app.ui.compose.components.VfStatusTone.WARNING
                                CleanerBadgeTone.FAIL -> com.veilframe.app.ui.compose.components.VfStatusTone.ERROR
                                CleanerBadgeTone.NEUTRAL -> com.veilframe.app.ui.compose.components.VfStatusTone.NEUTRAL
                            },
                        )
                    }
                    listOf(state.privacyImpact1, state.privacyImpact2, state.privacyImpact3)
                        .filter { it.isNotBlank() }
                        .forEach { line ->
                            Text(
                                text = line,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                }
            }

            // 7. Live Progress / Status
            VfExpressiveReveal(visible = isBusy || state.jobState == JobState.FAILED || state.jobState == JobState.CANCELLED || state.progressPercent > 0) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (state.progressIndeterminate && isBusy) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                LoadingIndicator(modifier = Modifier.size(22.dp))
                                Text(
                                    text = state.statusMessage,
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                )
                            }
                        } else {
                            Text(
                                text = state.statusMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (state.jobState == JobState.FAILED) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            )
                            if (isBusy || state.progressPercent > 0) {
                                LinearWavyProgressIndicator(
                                    progress = { (state.progressPercent / 100f).coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                        if (state.progressDetails.isNotBlank()) {
                            Text(
                                text = state.progressDetails,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            // 8. Result Summary Card (or Stale-Output Warning when settings changed post-run)
            VfExpressiveReveal(visible = isComplete && state.outputStale) {
                Surface(
                    color = com.veilframe.app.ui.compose.theme.VeilFrameTheme.semantic.warningContainer,
                    contentColor = com.veilframe.app.ui.compose.theme.VeilFrameTheme.semantic.onWarningContainer,
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.vf_cl_stale_title),
                            style = MaterialTheme.typography.titleSmallEmphasized,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                        Text(
                            text = stringResource(R.string.vf_cl_stale_body, state.resultName.orEmpty()),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
            VfExpressiveReveal(visible = hasFreshResult) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = state.resultName.orEmpty(),
                            style = MaterialTheme.typography.titleSmallEmphasized,
                        )
                        Text(
                            text = state.resultDetails.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f),
                        )
                        Row(
                            modifier = Modifier.padding(top = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (state.resultCanPreviewMarkdown) {
                                OutlinedButton(
                                    onClick = onPreviewResult,
                                    shapes = ButtonDefaults.shapes(),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 38.dp),
                                ) {
                                    Text(stringResource(R.string.vf_cl_preview), style = MaterialTheme.typography.labelMedium)
                                }
                            }
                            Button(
                                onClick = onSaveResult,
                                shapes = ButtonDefaults.shapes(),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 38.dp),
                            ) {
                                Text(stringResource(R.string.vf_common_save), style = MaterialTheme.typography.labelMedium)
                            }
                            FilledTonalButton(
                                onClick = onShareResult,
                                shapes = ButtonDefaults.shapes(),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 38.dp),
                            ) {
                                Text(stringResource(R.string.vf_common_share), style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }

            // 9. Collapsible Processing Log
            if (state.consoleLogs.isNotBlank()) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.vf_cl_log),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = { consoleExpanded = !consoleExpanded },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    text = stringResource(if (consoleExpanded) R.string.vf_qr_hide else R.string.vf_qr_show),
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                        }
                        VfExpressiveReveal(visible = consoleExpanded) {
                            Text(
                                text = state.consoleLogs.takeLast(3000),
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 4.dp, bottom = 6.dp),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(6.dp))
        }
    }
}
