@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package com.veilframe.app.ui.compose.cleaner

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.veilframe.app.R
import com.veilframe.app.tools.JobState
import com.veilframe.app.tools.ToolMode

enum class CleanerBadgeTone { NEUTRAL, PASS, WARN, FAIL }

data class MediaCleanerUiState(
    val mode: ToolMode = ToolMode.VIDEO_CLEANER,
    val title: String = "Video Cleaner",
    val subtitle: String = "Metadata & noise control",
    val folderPickLabel: String = "Batch Folder",
    val filePickLabel: String = "Single Video",
    val targetSelected: Boolean = false,
    val targetPath: String = "No file or folder selected",
    val targetDetails: String = "",
    val sliderLabel: String = "CRF compression factor",
    val sliderValue: Float = 23f,
    val sliderMin: Float = 18f,
    val sliderMax: Float = 36f,
    val sliderSteps: Int = 17,
    val sliderReadout: String = "CRF 23",
    val presetHeader: String = "Video Noise Treatment",
    val presetDesc: String = "Select temporal noise processing (not validated camera anonymity)",
    val presetOptions: List<String> = emptyList(),
    val selectedPresetIndex: Int = 0,
    val formatHeader: String = "Container Format",
    val formatDesc: String = "Output video container encoding",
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
    val privacyBadge: String = "Standard noise",
    val privacyBadgeTone: CleanerBadgeTone = CleanerBadgeTone.PASS,
    val privacyImpact1: String = "",
    val privacyImpact2: String = "",
    val privacyImpact3: String = "",
    val jobState: JobState = JobState.IDLE,
    val statusMessage: String = "Ready for execution.",
    val progressPercent: Int = 0,
    val progressIndeterminate: Boolean = false,
    val progressDetails: String = "",
    val resultName: String? = null,
    val resultDetails: String? = null,
    val consoleLogs: String = "",
    val executeLabel: String = "Select target to begin",
)

/**
 * Unified Compose + Material 3 Expressive (`1.5.0-beta02`) screen for Video Cleaner & Image Cleaner.
 * Rendered as one opaque single-sheet surface (no dual XML header/dock layout sync, no dynamic
 * chip View creation or ValueAnimator jitter on open).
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
    onToggleSwitch: (index: Int, checked: Boolean) -> Unit,
    onExecute: () -> Unit,
    onSaveResult: () -> Unit,
    onShareResult: () -> Unit,
) {
    val isBusy = state.jobState in setOf(
        JobState.PREPARING,
        JobState.SCANNING,
        JobState.PROCESSING,
        JobState.FINALIZING,
    )
    val isComplete = state.jobState == JobState.COMPLETE && state.resultName != null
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
                            style = MaterialTheme.typography.titleLargeEmphasized,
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
                            contentDescription = "Back",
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
                            style = MaterialTheme.typography.labelSmallEmphasized,
                            modifier = Modifier
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                                .semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                    IconButton(onClick = onOpenSettings, shapes = IconButtonDefaults.shapes()) {
                        Icon(
                            painter = painterResource(R.drawable.ic_settings),
                            contentDescription = "Settings",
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
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Button(
                        onClick = onExecute,
                        shapes = ButtonDefaults.shapesFor(ButtonDefaults.MediumContainerHeight),
                        contentPadding = ButtonDefaults.contentPaddingFor(
                            ButtonDefaults.MediumContainerHeight,
                            hasStartIcon = true,
                        ),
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
                            .heightIn(min = ButtonDefaults.MediumContainerHeight),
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
                            modifier = Modifier.size(ButtonDefaults.iconSizeFor(ButtonDefaults.MediumContainerHeight)),
                        )
                        Spacer(Modifier.size(ButtonDefaults.iconSpacingFor(ButtonDefaults.MediumContainerHeight)))
                        Text(
                            text = state.executeLabel,
                            style = ButtonDefaults.textStyleFor(ButtonDefaults.MediumContainerHeight),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (isComplete) {
                        FilledTonalButton(
                            onClick = onSaveResult,
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_action_save),
                                contentDescription = "Save",
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        FilledTonalButton(
                            onClick = onShareResult,
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_action_share),
                                contentDescription = "Share",
                                modifier = Modifier.size(18.dp),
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
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            // 1. Target Selection
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Target",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = MaterialTheme.shapes.largeIncreased,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (!state.targetSelected) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                text = if (state.mode == ToolMode.VIDEO_CLEANER) {
                                    "Pick a video or batch folder to strip metadata and optionally re-encode."
                                } else {
                                    "Pick an image or batch folder to strip EXIF metadata and apply optional processing."
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilledTonalButton(
                                    onClick = onPickFolder,
                                    enabled = !isBusy,
                                    shapes = ButtonDefaults.shapes(),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp),
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_folder_pick),
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(state.folderPickLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Button(
                                    onClick = onPickFile,
                                    enabled = !isBusy,
                                    shapes = ButtonDefaults.shapes(),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp),
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_file_pick),
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(state.filePickLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    } else {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = state.targetPath,
                                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.MiddleEllipsis,
                            )
                            Text(
                                text = state.targetDetails,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = onPickFile,
                                    enabled = !isBusy,
                                    shapes = ButtonDefaults.shapes(),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp),
                                ) {
                                    Text("Change")
                                }
                                TextButton(
                                    onClick = onClearTarget,
                                    enabled = !isBusy,
                                    shapes = ButtonDefaults.shapes(),
                                    colors = ButtonDefaults.textButtonColors(
                                        contentColor = MaterialTheme.colorScheme.error,
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp),
                                ) {
                                    Text("Clear")
                                }
                            }
                        }
                    }
                }
            }

            // 2. Preset Selector (Connected M3 Expressive ToggleButtons)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = state.presetHeader,
                    style = MaterialTheme.typography.titleSmallEmphasized,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
                Text(
                    text = state.presetDesc,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
                Spacer(Modifier.height(2.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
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
                            modifier = Modifier.semantics { role = Role.RadioButton },
                        ) {
                            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }

            // 3. Intensity Slider (non-deprecated SliderState overload)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = state.sliderLabel,
                        style = MaterialTheme.typography.titleSmallEmphasized,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        shape = MaterialTheme.shapes.small,
                    ) {
                        Text(
                            text = state.sliderReadout,
                            style = MaterialTheme.typography.labelLargeEmphasized.copy(fontFeatureSettings = "tnum"),
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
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
                Slider(
                    state = sliderState,
                    onValueChange = { newValue ->
                        val clamped = newValue.coerceIn(state.sliderMin, state.sliderMax)
                        sliderState.value = clamped
                        if (kotlin.math.abs(clamped - state.sliderValue) > 0.01f) {
                            onSliderChange(clamped)
                        }
                    },
                    enabled = !isBusy,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            // 4. Output Format Strip
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = state.formatHeader,
                    style = MaterialTheme.typography.titleSmallEmphasized,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    state.formatOptions.forEachIndexed { index, label ->
                        ToggleButton(
                            checked = state.selectedFormatIndex == index,
                            onCheckedChange = {
                                if (!isBusy && it) onSelectFormat(index)
                            },
                            enabled = !isBusy,
                            colors = ToggleButtonDefaults.colors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                contentColor = MaterialTheme.colorScheme.onSurface,
                                checkedContainerColor = MaterialTheme.colorScheme.primary,
                                checkedContentColor = MaterialTheme.colorScheme.onPrimary,
                            ),
                            modifier = Modifier.semantics { role = Role.RadioButton },
                        ) {
                            Text(label, maxLines = 1)
                        }
                    }
                }
            }

            // 5. Privacy Switches (SegmentedListItem)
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
                        ),
                        supportingContent = {
                            Text(desc, style = MaterialTheme.typography.bodySmall)
                        },
                        trailingContent = {
                            Switch(
                                checked = checked,
                                onCheckedChange = null,
                                enabled = !isBusy,
                            )
                        },
                    ) {
                        Text(title, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }

            // 6. Honest Privacy Impact Summary
            val badgeBg = when (state.privacyBadgeTone) {
                CleanerBadgeTone.PASS -> MaterialTheme.colorScheme.primaryContainer
                CleanerBadgeTone.WARN -> MaterialTheme.colorScheme.tertiaryContainer
                CleanerBadgeTone.FAIL -> MaterialTheme.colorScheme.errorContainer
                CleanerBadgeTone.NEUTRAL -> MaterialTheme.colorScheme.surfaceContainerHigh
            }
            val badgeFg = when (state.privacyBadgeTone) {
                CleanerBadgeTone.PASS -> MaterialTheme.colorScheme.onPrimaryContainer
                CleanerBadgeTone.WARN -> MaterialTheme.colorScheme.onTertiaryContainer
                CleanerBadgeTone.FAIL -> MaterialTheme.colorScheme.onErrorContainer
                CleanerBadgeTone.NEUTRAL -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = MaterialTheme.shapes.largeIncreased,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Privacy Impact Summary",
                            style = MaterialTheme.typography.titleSmallEmphasized,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        Surface(
                            color = badgeBg,
                            contentColor = badgeFg,
                            shape = MaterialTheme.shapes.extraLarge,
                        ) {
                            Text(
                                text = state.privacyBadge,
                                style = MaterialTheme.typography.labelSmallEmphasized,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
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
            AnimatedVisibility(visible = isBusy || state.jobState == JobState.FAILED || state.jobState == JobState.CANCELLED || state.progressPercent > 0) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = MaterialTheme.shapes.largeIncreased,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (state.progressIndeterminate && isBusy) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                LoadingIndicator(modifier = Modifier.size(28.dp))
                                Text(
                                    text = state.statusMessage,
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                )
                            }
                        } else {
                            Text(
                                text = state.statusMessage,
                                style = MaterialTheme.typography.bodyMedium,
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
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            // 8. Result Summary Card
            AnimatedVisibility(visible = isComplete) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    shape = MaterialTheme.shapes.extraLarge,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = state.resultName.orEmpty(),
                            style = MaterialTheme.typography.titleMediumEmphasized,
                        )
                        Text(
                            text = state.resultDetails.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f),
                        )
                        Row(
                            modifier = Modifier.padding(top = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = onSaveResult,
                                shapes = ButtonDefaults.shapes(),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Save Output")
                            }
                            FilledTonalButton(
                                onClick = onShareResult,
                                shapes = ButtonDefaults.shapes(),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Share")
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
                    Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Processing Log",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { consoleExpanded = !consoleExpanded }) {
                                Text(if (consoleExpanded) "Hide" else "Show")
                            }
                        }
                        AnimatedVisibility(visible = consoleExpanded) {
                            Text(
                                text = state.consoleLogs.takeLast(3000),
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 6.dp, bottom = 4.dp),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
        }
    }
}
