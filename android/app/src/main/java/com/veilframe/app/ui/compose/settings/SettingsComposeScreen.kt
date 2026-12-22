@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package com.veilframe.app.ui.compose.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.veilframe.app.R
import com.veilframe.app.settings.ThemeSettingsManager
import com.veilframe.app.storage.StorageGovernor
import com.veilframe.app.ui.compose.theme.veilFrameFontFamily

data class SettingsUiState(
    val themeMode: ThemeSettingsManager.ThemeMode = ThemeSettingsManager.ThemeMode.SYSTEM,
    val dynamicColor: Boolean = false,
    val accentPalette: ThemeSettingsManager.AccentPalette = ThemeSettingsManager.AccentPalette.MONOCHROME,
    val typographyStyle: ThemeSettingsManager.TypographyStyle = ThemeSettingsManager.TypographyStyle.SYSTEM,
    val storageLimitGb: Long = StorageGovernor.DEFAULT_LIMIT_GB,
    val cacheBytes: Long = 0L,
    val cacheSizeLabel: String = "0 B",
    val clearingCache: Boolean = false,
    val versionLabel: String = "",
    val updateStatus: String = "",
    val updateChecking: Boolean = false,
    val whatsNewHeader: String = "What's new",
    val whatsNewBody: String = "",
    val scrollRestoreY: Int = 0,
)

private data class PaletteSwatch(
    val palette: ThemeSettingsManager.AccentPalette,
    val label: String,
    val color: Color,
)

private val SWATCHES = listOf(
    PaletteSwatch(ThemeSettingsManager.AccentPalette.MONOCHROME, "Monochrome", Color(0xFF334155)),
    PaletteSwatch(ThemeSettingsManager.AccentPalette.SAGE, "Sage", Color(0xFF2E7D32)),
    PaletteSwatch(ThemeSettingsManager.AccentPalette.OCEAN, "Ocean", Color(0xFF1976D2)),
    PaletteSwatch(ThemeSettingsManager.AccentPalette.AMBER, "Amber", Color(0xFFD97706)),
    PaletteSwatch(ThemeSettingsManager.AccentPalette.VIOLET, "Violet", Color(0xFF7C3AED)),
)

/**
 * Concise, calm Material 3 Expressive Settings workspace (`1.5.0-beta02`).
 * Cuts instructional prose in favor of clean grouped controls and scannable labels.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    state: SettingsUiState,
    onClose: () -> Unit,
    onSelectTheme: (ThemeSettingsManager.ThemeMode) -> Unit,
    onToggleDynamicColor: (Boolean) -> Unit,
    onSelectPalette: (ThemeSettingsManager.AccentPalette) -> Unit,
    onSelectTypography: (ThemeSettingsManager.TypographyStyle) -> Unit,
    onSelectStorageLimit: (Long) -> Unit,
    onClearCache: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenOcrModels: () -> Unit,
    onCheckUpdates: () -> Unit,
    onRepairApp: () -> Unit,
    onTapUpdateStatus: (() -> Unit)? = null,
    onOpenUrl: (String) -> Unit,
    onShowAbout: () -> Unit,
    onScrollPositionChanged: (Int) -> Unit = {},
) {
    var whatsNewExpanded by remember { mutableStateOf(false) }
    val scrollState = rememberScrollState()

    androidx.compose.runtime.LaunchedEffect(state.scrollRestoreY) {
        if (state.scrollRestoreY > 0 && scrollState.value == 0) {
            scrollState.scrollTo(state.scrollRestoreY)
        }
    }
    androidx.compose.runtime.LaunchedEffect(scrollState) {
        androidx.compose.runtime.snapshotFlow { scrollState.value }.collect {
            onScrollPositionChanged(it)
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0, 0, 0, 0),
                title = {
                    Text(
                        text = "Settings",
                        style = MaterialTheme.typography.titleLargeEmphasized,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onClose, shapes = IconButtonDefaults.shapes()) {
                        Icon(
                            painter = painterResource(R.drawable.ic_arrow_back),
                            contentDescription = "Back",
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(scrollState),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 640.dp)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
            // APPEARANCE
            SettingsSection(title = "Appearance") {
                val modes = listOf(
                    ThemeSettingsManager.ThemeMode.SYSTEM to "System",
                    ThemeSettingsManager.ThemeMode.LIGHT to "Light",
                    ThemeSettingsManager.ThemeMode.DARK to "Dark",
                    ThemeSettingsManager.ThemeMode.AMOLED to "OLED",
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    modes.forEachIndexed { index, (mode, label) ->
                        ToggleButton(
                            checked = state.themeMode == mode,
                            onCheckedChange = { if (it) onSelectTheme(mode) },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                            shapes = when (index) {
                                0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                modes.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                                else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                            },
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
                            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
                    SegmentedListItem(
                        checked = state.dynamicColor,
                        onCheckedChange = onToggleDynamicColor,
                        shapes = ListItemDefaults.segmentedShapes(index = 0, count = 3),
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
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        trailingContent = {
                            Switch(checked = state.dynamicColor, onCheckedChange = null)
                        },
                    ) {
                        Text("Dynamic color", style = MaterialTheme.typography.bodyLarge)
                    }

                    SegmentedListItem(
                        shapes = ListItemDefaults.segmentedShapes(index = 1, count = 3),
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
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        supportingContent = {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 8.dp)
                                    .alpha(if (state.dynamicColor) 0.35f else 1f),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                SWATCHES.forEach { swatch ->
                                    val isSelected = !state.dynamicColor && state.accentPalette == swatch.palette
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .size(48.dp)
                                            .clip(CircleShape)
                                            .clickable(enabled = !state.dynamicColor) {
                                                onSelectPalette(swatch.palette)
                                            }
                                            .semantics {
                                                contentDescription = swatch.label
                                                selected = isSelected
                                            },
                                    ) {
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier
                                                .size(40.dp)
                                                .clip(CircleShape)
                                                .background(swatch.color)
                                                .then(
                                                    if (isSelected) {
                                                        Modifier.border(
                                                            width = 2.5.dp,
                                                            color = MaterialTheme.colorScheme.primary,
                                                            shape = CircleShape,
                                                        )
                                                    } else {
                                                        Modifier
                                                    },
                                                ),
                                        ) {
                                            if (isSelected) {
                                                Icon(
                                                    painter = painterResource(R.drawable.ic_done),
                                                    contentDescription = null,
                                                    tint = Color.White,
                                                    modifier = Modifier.size(18.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        },
                    ) {
                        Text("Palette", style = MaterialTheme.typography.bodyLarge)
                    }

                    SegmentedListItem(
                        shapes = ListItemDefaults.segmentedShapes(index = 2, count = 3),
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
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        supportingContent = {
                            val fonts = listOf(
                                ThemeSettingsManager.TypographyStyle.SYSTEM to "System",
                                ThemeSettingsManager.TypographyStyle.DEFAULT to "Sans",
                                ThemeSettingsManager.TypographyStyle.MONOSPACE to "Mono",
                                ThemeSettingsManager.TypographyStyle.SERIF to "Serif",
                            )
                            FlowRow(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween, Alignment.CenterHorizontally),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                fonts.forEachIndexed { index, (style, label) ->
                                    ToggleButton(
                                        checked = state.typographyStyle == style,
                                        onCheckedChange = { if (it) onSelectTypography(style) },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                        shapes = when (index) {
                                            0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                            fonts.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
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
                                            style = MaterialTheme.typography.labelMedium.copy(
                                                fontFamily = veilFrameFontFamily(style),
                                            ),
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        },
                    ) {
                        Text("Font", style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }

            // STORAGE
            SettingsSection(title = "Storage") {
                Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
                    SegmentedListItem(
                        shapes = ListItemDefaults.segmentedShapes(index = 0, count = 2),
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
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        supportingContent = {
                            val quotas = listOf(
                                StorageGovernor.LIMIT_1_GB to "1 GB",
                                StorageGovernor.LIMIT_2_GB to "2 GB",
                                StorageGovernor.LIMIT_4_GB to "4 GB",
                                StorageGovernor.LIMIT_8_GB to "8 GB",
                                StorageGovernor.LIMIT_UNLIMITED to "Unlimited",
                            )
                            FlowRow(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween, Alignment.CenterHorizontally),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                quotas.forEachIndexed { index, (gb, label) ->
                                    ToggleButton(
                                        checked = state.storageLimitGb == gb,
                                        onCheckedChange = { if (it) onSelectStorageLimit(gb) },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                        shapes = when (index) {
                                            0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                            quotas.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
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
                                        Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                                    }
                                }
                            }
                        },
                    ) {
                        Text("Cache limit", style = MaterialTheme.typography.bodyLarge)
                    }

                    SegmentedListItem(
                        onClick = onClearCache,
                        enabled = !state.clearingCache && state.cacheBytes > 0L,
                        shapes = ListItemDefaults.segmentedShapes(index = 1, count = 2),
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
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                        leadingContent = {
                            Icon(
                                painter = painterResource(R.drawable.ic_delete),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp),
                            )
                        },
                        trailingContent = {
                            Text(
                                text = if (state.clearingCache) "Clearing…" else if (state.cacheBytes > 0L) state.cacheSizeLabel else "Empty",
                                style = MaterialTheme.typography.labelMediumEmphasized.copy(fontFeatureSettings = "tnum"),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                    ) {
                        Text("Clear cache", style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }

            // ENGINE
            SettingsSection(title = "Engine") {
                Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
                    SegmentedListItem(
                        onClick = onOpenDiagnostics,
                        shapes = ListItemDefaults.segmentedShapes(index = 0, count = 2),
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
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                        leadingContent = {
                            Icon(
                                painter = painterResource(R.drawable.ic_settings),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp),
                            )
                        },
                        trailingContent = {
                            Icon(
                                painter = painterResource(R.drawable.ic_arrow_forward),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                    ) {
                        Text("Diagnostics", style = MaterialTheme.typography.bodyLarge)
                    }

                    SegmentedListItem(
                        onClick = onOpenOcrModels,
                        shapes = ListItemDefaults.segmentedShapes(index = 1, count = 2),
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
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                        leadingContent = {
                            Icon(
                                painter = painterResource(R.drawable.ic_system_update),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp),
                            )
                        },
                        trailingContent = {
                            Icon(
                                painter = painterResource(R.drawable.ic_arrow_forward),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                    ) {
                        Text("OCR models", style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }

            // APP
            SettingsSection(title = "App") {
                Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
                    SegmentedListItem(
                        shapes = ListItemDefaults.segmentedShapes(index = 0, count = 2),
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
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        supportingContent = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (state.updateChecking || state.updateStatus.isNotBlank()) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = if (onTapUpdateStatus != null) {
                                            Modifier.clickable { onTapUpdateStatus() }
                                        } else {
                                            Modifier
                                        },
                                    ) {
                                        if (state.updateChecking) {
                                            LoadingIndicator(modifier = Modifier.size(18.dp))
                                        }
                                        Text(
                                            text = state.updateStatus.ifBlank { "Checking…" },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(
                                        onClick = onRepairApp,
                                        shapes = ButtonDefaults.shapes(),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 38.dp),
                                    ) {
                                        Text("Repair", style = MaterialTheme.typography.labelLarge)
                                    }
                                    FilledTonalButton(
                                        onClick = onCheckUpdates,
                                        shapes = ButtonDefaults.shapes(),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 38.dp),
                                    ) {
                                        Text("Update", style = MaterialTheme.typography.labelLarge)
                                    }
                                }
                            }
                        },
                    ) {
                        Text(
                            text = state.versionLabel.ifBlank { "VeilFrame" },
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }

                    SegmentedListItem(
                        onClick = { whatsNewExpanded = !whatsNewExpanded },
                        shapes = ListItemDefaults.segmentedShapes(index = 1, count = 2),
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
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        trailingContent = {
                            Icon(
                                painter = painterResource(
                                    if (whatsNewExpanded) R.drawable.ic_expand_less else R.drawable.ic_expand_more,
                                ),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        supportingContent = if (whatsNewExpanded && state.whatsNewBody.isNotBlank()) {
                            {
                                Text(
                                    text = state.whatsNewBody,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 6.dp),
                                )
                            }
                        } else null,
                    ) {
                        Text(state.whatsNewHeader, style = MaterialTheme.typography.bodyLarge)
                    }
                }

                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    TextButton(onClick = { onOpenUrl("https://github.com/sahir247/VeilFrame") }) {
                        Text("GitHub", style = MaterialTheme.typography.labelMedium)
                    }
                    TextButton(onClick = { onOpenUrl("https://github.com/sahir247/VeilFrame#readme") }) {
                        Text("Docs", style = MaterialTheme.typography.labelMedium)
                    }
                    TextButton(onClick = { onOpenUrl("https://github.com/sahir247/VeilFrame/blob/main/RELEASE_NOTES.md") }) {
                        Text("Changelog", style = MaterialTheme.typography.labelMedium)
                    }
                    TextButton(onClick = onShowAbout) {
                        Text("About", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun SettingsSection(
    title: String,
    content: @Composable () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLargeEmphasized,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        content()
    }
}
