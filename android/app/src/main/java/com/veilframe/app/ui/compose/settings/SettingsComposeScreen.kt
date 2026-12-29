@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package com.veilframe.app.ui.compose.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.annotation.StringRes
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.veilframe.app.R
import com.veilframe.app.settings.AppIconManager
import com.veilframe.app.settings.ThemeSettingsManager
import com.veilframe.app.storage.StorageGovernor
import com.veilframe.app.ui.compose.theme.veilFrameFontFamily

data class SettingsUiState(
    val themeMode: ThemeSettingsManager.ThemeMode = ThemeSettingsManager.ThemeMode.SYSTEM,
    val dynamicColor: Boolean = false,
    val accentPalette: ThemeSettingsManager.AccentPalette = ThemeSettingsManager.AccentPalette.MONOCHROME,
    val typographyStyle: ThemeSettingsManager.TypographyStyle = ThemeSettingsManager.TypographyStyle.SYSTEM,
    val appIcon: AppIconManager.AppIconStyle = AppIconManager.DEFAULT_STYLE,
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
    @StringRes val labelRes: Int,
    val color: Color,
)

private val SWATCHES = listOf(
    PaletteSwatch(ThemeSettingsManager.AccentPalette.MONOCHROME, R.string.vf_settings_palette_monochrome, Color(0xFF334155)),
    PaletteSwatch(ThemeSettingsManager.AccentPalette.SAGE, R.string.vf_settings_palette_sage, Color(0xFF2E7D32)),
    PaletteSwatch(ThemeSettingsManager.AccentPalette.OCEAN, R.string.vf_settings_palette_ocean, Color(0xFF1976D2)),
    PaletteSwatch(ThemeSettingsManager.AccentPalette.AMBER, R.string.vf_settings_palette_amber, Color(0xFFD97706)),
    PaletteSwatch(ThemeSettingsManager.AccentPalette.VIOLET, R.string.vf_settings_palette_violet, Color(0xFF7C3AED)),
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
    onSelectAppIcon: (AppIconManager.AppIconStyle) -> Unit = {},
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
                        text = stringResource(R.string.vf_settings_title),
                        style = MaterialTheme.typography.titleLargeEmphasized,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onClose, shapes = IconButtonDefaults.shapes()) {
                        Icon(
                            painter = painterResource(R.drawable.ic_arrow_back),
                            contentDescription = stringResource(R.string.vf_settings_back),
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
            SettingsSection(title = stringResource(R.string.vf_settings_section_appearance)) {
                val modes = listOf(
                    ThemeSettingsManager.ThemeMode.SYSTEM to stringResource(R.string.vf_settings_theme_system),
                    ThemeSettingsManager.ThemeMode.LIGHT to stringResource(R.string.vf_settings_theme_light),
                    ThemeSettingsManager.ThemeMode.DARK to stringResource(R.string.vf_settings_theme_dark),
                    ThemeSettingsManager.ThemeMode.AMOLED to stringResource(R.string.vf_settings_theme_oled),
                )
                ResponsiveConnectedToggleGroup(
                    options = modes,
                    selected = state.themeMode,
                    minFullWidthDp = 280.dp,
                    onSelect = onSelectTheme,
                    labelTextStyle = MaterialTheme.typography.labelLarge,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                )

                Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
                    SegmentedListItem(
                        checked = state.dynamicColor,
                        onCheckedChange = onToggleDynamicColor,
                        shapes = ListItemDefaults.segmentedShapes(index = 0, count = 4),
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
                        Text(stringResource(R.string.vf_settings_dynamic_color), style = MaterialTheme.typography.bodyLarge)
                    }

                    SegmentedListItem(
                        shapes = ListItemDefaults.segmentedShapes(index = 1, count = 4),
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
                                    val swatchLabel = stringResource(swatch.labelRes)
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
                                                contentDescription = swatchLabel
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
                        Text(stringResource(R.string.vf_settings_palette), style = MaterialTheme.typography.bodyLarge)
                    }

                    SegmentedListItem(
                        shapes = ListItemDefaults.segmentedShapes(index = 2, count = 4),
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
                                ThemeSettingsManager.TypographyStyle.SYSTEM to stringResource(R.string.vf_settings_font_system),
                                ThemeSettingsManager.TypographyStyle.DEFAULT to stringResource(R.string.vf_settings_font_sans),
                                ThemeSettingsManager.TypographyStyle.MONOSPACE to stringResource(R.string.vf_settings_font_mono),
                                ThemeSettingsManager.TypographyStyle.SERIF to stringResource(R.string.vf_settings_font_serif),
                            )
                            ResponsiveConnectedToggleGroup(
                                options = fonts,
                                selected = state.typographyStyle,
                                minFullWidthDp = 260.dp,
                                modifier = Modifier.padding(top = 8.dp),
                                onSelect = onSelectTypography,
                                labelTextStyle = MaterialTheme.typography.labelMedium,
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                fontFamilyOf = ::veilFrameFontFamily,
                            )
                        },
                    ) {
                        Text(stringResource(R.string.vf_settings_font), style = MaterialTheme.typography.bodyLarge)
                    }

                    SegmentedListItem(
                        shapes = ListItemDefaults.segmentedShapes(index = 3, count = 4),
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
                            AppIconPickerGrid(
                                selected = state.appIcon,
                                onSelect = onSelectAppIcon,
                                modifier = Modifier.padding(top = 10.dp),
                            )
                        },
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(stringResource(R.string.vf_settings_app_icon), style = MaterialTheme.typography.bodyLarge)
                            Text(
                                text = stringResource(R.string.vf_settings_app_icon_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            // STORAGE
            SettingsSection(title = stringResource(R.string.vf_settings_section_storage)) {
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
                                StorageGovernor.LIMIT_1_GB to stringResource(R.string.vf_settings_limit_1gb),
                                StorageGovernor.LIMIT_2_GB to stringResource(R.string.vf_settings_limit_2gb),
                                StorageGovernor.LIMIT_4_GB to stringResource(R.string.vf_settings_limit_4gb),
                                StorageGovernor.LIMIT_8_GB to stringResource(R.string.vf_settings_limit_8gb),
                                StorageGovernor.LIMIT_UNLIMITED to stringResource(R.string.vf_settings_limit_unlimited),
                            )
                            ResponsiveConnectedToggleGroup(
                                options = quotas,
                                selected = state.storageLimitGb,
                                minFullWidthDp = 310.dp,
                                modifier = Modifier.padding(top = 8.dp),
                                onSelect = onSelectStorageLimit,
                                labelTextStyle = MaterialTheme.typography.labelSmall,
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                weightOf = { (_, label) -> if (label.length >= 8) 1.45f else 1f },
                            )
                        },
                    ) {
                        Text(stringResource(R.string.vf_settings_cache_limit), style = MaterialTheme.typography.bodyLarge)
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
                                text = if (state.clearingCache) stringResource(R.string.vf_settings_clearing) else if (state.cacheBytes > 0L) state.cacheSizeLabel else stringResource(R.string.vf_settings_empty),
                                style = MaterialTheme.typography.labelMediumEmphasized.copy(fontFeatureSettings = "tnum"),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                    ) {
                        Text(stringResource(R.string.vf_settings_clear_cache), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }

            // ENGINE
            SettingsSection(title = stringResource(R.string.vf_settings_section_engine)) {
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
                        Text(stringResource(R.string.vf_settings_diagnostics), style = MaterialTheme.typography.bodyLarge)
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
                        Text(stringResource(R.string.vf_settings_ocr_models), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }

            // APP
            SettingsSection(title = stringResource(R.string.vf_settings_section_app)) {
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
                                            Modifier
                                                .heightIn(min = 48.dp)
                                                .clickable(role = Role.Button) { onTapUpdateStatus() }
                                        } else {
                                            Modifier
                                        },
                                    ) {
                                        if (state.updateChecking) {
                                            LoadingIndicator(modifier = Modifier.size(18.dp))
                                        }
                                        Text(
                                            text = state.updateStatus.ifBlank { stringResource(R.string.vf_settings_checking) },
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
                                            .heightIn(min = 48.dp),
                                    ) {
                                        Text(stringResource(R.string.vf_settings_repair), style = MaterialTheme.typography.labelLarge)
                                    }
                                    FilledTonalButton(
                                        onClick = onCheckUpdates,
                                        shapes = ButtonDefaults.shapes(),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp),
                                    ) {
                                        Text(stringResource(R.string.vf_settings_update), style = MaterialTheme.typography.labelLarge)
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
                        Text(stringResource(R.string.vf_settings_link_github), style = MaterialTheme.typography.labelMedium)
                    }
                    TextButton(onClick = { onOpenUrl("https://github.com/sahir247/VeilFrame#readme") }) {
                        Text(stringResource(R.string.vf_settings_link_docs), style = MaterialTheme.typography.labelMedium)
                    }
                    TextButton(onClick = { onOpenUrl("https://github.com/sahir247/VeilFrame/blob/main/RELEASE_NOTES.md") }) {
                        Text(stringResource(R.string.vf_settings_link_changelog), style = MaterialTheme.typography.labelMedium)
                    }
                    TextButton(onClick = onShowAbout) {
                        Text(stringResource(R.string.vf_settings_link_about), style = MaterialTheme.typography.labelMedium)
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> ResponsiveConnectedToggleGroup(
    options: List<Pair<T, String>>,
    selected: T,
    minFullWidthDp: androidx.compose.ui.unit.Dp,
    onSelect: (T) -> Unit,
    labelTextStyle: androidx.compose.ui.text.TextStyle,
    containerColor: Color,
    modifier: Modifier = Modifier,
    fontFamilyOf: ((T) -> androidx.compose.ui.text.font.FontFamily)? = null,
    weightOf: ((Pair<T, String>) -> Float)? = null,
) {
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val fillRow = maxWidth >= minFullWidthDp && fontScale < 1.25f
        val buttonColors = ToggleButtonDefaults.colors(
            containerColor = containerColor,
            contentColor = MaterialTheme.colorScheme.onSurface,
            checkedContainerColor = MaterialTheme.colorScheme.primary,
            checkedContentColor = MaterialTheme.colorScheme.onPrimary,
        )
        if (fillRow) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
            ) {
                options.forEachIndexed { index, pair ->
                    val (value, label) = pair
                    val w = weightOf?.invoke(pair) ?: 1f
                    ToggleButton(
                        checked = selected == value,
                        onCheckedChange = { if (it) onSelect(value) },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                        shapes = when (index) {
                            0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                            options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                            else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                        },
                        colors = buttonColors,
                        modifier = Modifier
                            .weight(w)
                            .heightIn(min = 48.dp)
                            .semantics { role = Role.RadioButton },
                    ) {
                        Text(
                            text = label,
                            style = if (fontFamilyOf != null) labelTextStyle.copy(fontFamily = fontFamilyOf(value)) else labelTextStyle,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        } else {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                options.forEachIndexed { index, (value, label) ->
                    ToggleButton(
                        checked = selected == value,
                        onCheckedChange = { if (it) onSelect(value) },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        shapes = when (index) {
                            0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                            options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                            else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                        },
                        colors = buttonColors,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .semantics { role = Role.RadioButton },
                    ) {
                        Text(
                            text = label,
                            style = if (fontFamilyOf != null) labelTextStyle.copy(fontFamily = fontFamilyOf(value)) else labelTextStyle,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AppIconPickerGrid(
    selected: AppIconManager.AppIconStyle,
    onSelect: (AppIconManager.AppIconStyle) -> Unit,
    modifier: Modifier = Modifier,
) {
    val rows = remember { AppIconManager.AppIconStyle.entries.chunked(3) }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        rows.forEach { rowItems ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                rowItems.forEach { style ->
                    val label = stringResource(style.labelRes)
                    val isSelected = selected == style
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(16.dp))
                            .selectable(
                                selected = isSelected,
                                role = Role.RadioButton,
                                onClick = { onSelect(style) },
                            )
                            .padding(vertical = 4.dp),
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(64.dp)
                                .then(
                                    if (isSelected) {
                                        Modifier.border(
                                            width = 2.5.dp,
                                            color = MaterialTheme.colorScheme.primary,
                                            shape = RoundedCornerShape(18.dp),
                                        )
                                    } else {
                                        Modifier
                                    },
                                )
                                .padding(if (isSelected) 4.dp else 2.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(RoundedCornerShape(14.dp))
                                    .border(
                                        width = 0.75.dp,
                                        color = MaterialTheme.colorScheme.outlineVariant,
                                        shape = RoundedCornerShape(14.dp),
                                    ),
                            ) {
                                Image(
                                    painter = painterResource(style.backgroundRes),
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                                Image(
                                    painter = painterResource(style.foregroundRes),
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .graphicsLayer {
                                            scaleX = 1.32f
                                            scaleY = 1.32f
                                        },
                                )
                            }
                            if (isSelected) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .size(20.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.primary)
                                        .border(1.5.dp, MaterialTheme.colorScheme.surfaceContainerLow, CircleShape),
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_done),
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onPrimary,
                                        modifier = Modifier.size(12.dp),
                                    )
                                }
                            }
                        }
                        Text(
                            text = label,
                            style = if (isSelected) {
                                MaterialTheme.typography.labelMediumEmphasized
                            } else {
                                MaterialTheme.typography.labelMedium
                            },
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.onSurface
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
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
