package com.veilframe.app.ui.compose.home

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.veilframe.app.R
import com.veilframe.app.ui.compose.components.VfMorphingIconBadge
import com.veilframe.app.ui.compose.components.vfPressScale

enum class HomeIntakeKind { PHOTO, VIDEO, DOCUMENT, MARKDOWN, PDF, OTHER }

data class HomeSuggestedAction(
    val label: String,
    @DrawableRes val iconRes: Int,
    val isPrimary: Boolean = false,
    val onClick: () -> Unit,
)

data class HomeIntakeUiState(
    val hasFile: Boolean = false,
    val isLoadingMetadata: Boolean = false,
    val kind: HomeIntakeKind = HomeIntakeKind.OTHER,
    val displayName: String = "",
    val metaLine: String = "",
    @DrawableRes val iconRes: Int = R.drawable.ic_file_pick,
    val actions: List<HomeSuggestedAction> = emptyList(),
    val moreActionsLabel: String = "More actions for this file",
)

data class HomeQuickTool(
    val id: String,
    val title: String,
    val subtitle: String,
    @DrawableRes val iconRes: Int,
    val onClick: () -> Unit,
)

/**
 * Pure Jetpack Compose + Material 3 Expressive (`1.5.0-beta02`) Home dashboard.
 * Keeps selected files persistent across Tools / Back, loads SAF metadata asynchronously,
 * avoids decorative card stacks, and omits unverified permanent status footers.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun HomeComposeScreen(
    intake: HomeIntakeUiState,
    quickTools: List<HomeQuickTool>,
    scrollToTopSignal: Int,
    onPickPhoto: () -> Unit,
    onPickVideo: () -> Unit,
    onPickDocument: () -> Unit,
    onBrowseAny: () -> Unit,
    onChangeIntakeFile: () -> Unit,
    onClearIntakeFile: () -> Unit,
    onOpenToolsForIntake: () -> Unit,
    onSeeAllTools: () -> Unit,
) {
    val scrollState = rememberScrollState()
    LaunchedEffect(scrollToTopSignal) {
        if (scrollToTopSignal > 0) scrollState.animateScrollTo(0)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 680.dp)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            // 1. Primary Task: Start with a file (single functional surface)
            val motion = MaterialTheme.motionScheme
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = MaterialTheme.shapes.extraLarge,
                modifier = Modifier
                    .fillMaxWidth()
                    .animateContentSize(animationSpec = motion.defaultSpatialSpec()),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (!intake.hasFile) {
                        Text(
                            text = stringResource(R.string.vf_home_start_with_file),
                            style = MaterialTheme.typography.titleLargeEmphasized,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        val useStackedPicker = LocalDensity.current.fontScale >= 1.5f
                        if (useStackedPicker) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                HomePickerRowButton(
                                    label = stringResource(R.string.vf_home_pick_photo),
                                    iconRes = R.drawable.ic_tab_image,
                                    onClick = onPickPhoto,
                                )
                                HomePickerRowButton(
                                    label = stringResource(R.string.vf_home_pick_video),
                                    iconRes = R.drawable.ic_tab_video,
                                    onClick = onPickVideo,
                                )
                                HomePickerRowButton(
                                    label = stringResource(R.string.vf_home_pick_document),
                                    iconRes = R.drawable.ic_pdf_file,
                                    onClick = onPickDocument,
                                )
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                HomePickerTile(
                                    label = stringResource(R.string.vf_home_pick_photo),
                                    iconRes = R.drawable.ic_tab_image,
                                    modifier = Modifier.weight(1f),
                                    onClick = onPickPhoto,
                                )
                                HomePickerTile(
                                    label = stringResource(R.string.vf_home_pick_video),
                                    iconRes = R.drawable.ic_tab_video,
                                    modifier = Modifier.weight(1f),
                                    onClick = onPickVideo,
                                )
                                HomePickerTile(
                                    label = stringResource(R.string.vf_home_pick_document),
                                    iconRes = R.drawable.ic_pdf_file,
                                    modifier = Modifier.weight(1f),
                                    onClick = onPickDocument,
                                )
                            }
                        }
                        OutlinedButton(
                            onClick = onBrowseAny,
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_folder_pick),
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.vf_home_browse_files))
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            if (intake.isLoadingMetadata) {
                                Surface(
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                    shape = MaterialShapes.Circle.toShape(),
                                    modifier = Modifier.size(52.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        LoadingIndicator(modifier = Modifier.size(26.dp))
                                    }
                                }
                            } else {
                                VfMorphingIconBadge(
                                    iconRes = intake.iconRes,
                                    active = !intake.isLoadingMetadata,
                                    size = 52.dp,
                                    iconSize = 24.dp,
                                    inactivePolygon = MaterialShapes.Circle,
                                    activePolygon = MaterialShapes.Cookie9Sided,
                                    rotateOnActive = 8f,
                                )
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = intake.displayName.ifBlank { stringResource(R.string.vf_home_loading_file) },
                                    style = MaterialTheme.typography.titleSmallEmphasized.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 2,
                                    overflow = TextOverflow.MiddleEllipsis,
                                )
                                Text(
                                    text = intake.metaLine,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            TextButton(
                                onClick = onChangeIntakeFile,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(stringResource(R.string.vf_home_change))
                            }
                            TextButton(
                                onClick = onClearIntakeFile,
                                colors = ButtonDefaults.textButtonColors(
                                    contentColor = MaterialTheme.colorScheme.error,
                                ),
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(stringResource(R.string.vf_home_remove))
                            }
                        }

                        AnimatedVisibility(
                            visible = intake.actions.isNotEmpty(),
                            enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
                            exit = shrinkVertically(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                val primary = intake.actions.firstOrNull()
                                if (primary != null) {
                                    val ctaHeight = ButtonDefaults.MediumContainerHeight
                                    Button(
                                        onClick = primary.onClick,
                                        shapes = ButtonDefaults.shapesFor(ctaHeight),
                                        contentPadding = ButtonDefaults.contentPaddingFor(ctaHeight, hasStartIcon = true),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = ctaHeight),
                                    ) {
                                        Icon(
                                            painter = painterResource(primary.iconRes),
                                            contentDescription = null,
                                            modifier = Modifier.size(ButtonDefaults.iconSizeFor(ctaHeight)),
                                        )
                                        Spacer(Modifier.size(ButtonDefaults.iconSpacingFor(ctaHeight)))
                                        Text(
                                            text = primary.label,
                                            style = ButtonDefaults.textStyleFor(ctaHeight),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                val secondary = intake.actions.drop(1)
                                if (secondary.isNotEmpty()) {
                                    FlowRow(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        secondary.forEach { action ->
                                            FilledTonalButton(
                                                onClick = action.onClick,
                                                shapes = ButtonDefaults.shapes(),
                                                modifier = Modifier.heightIn(min = 48.dp),
                                            ) {
                                                Icon(
                                                    painter = painterResource(action.iconRes),
                                                    contentDescription = null,
                                                    modifier = Modifier.size(18.dp),
                                                )
                                                Spacer(Modifier.width(6.dp))
                                                Text(action.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            }
                                        }
                                    }
                                }
                                TextButton(
                                    onClick = onOpenToolsForIntake,
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(intake.moreActionsLabel)
                                    Spacer(Modifier.width(4.dp))
                                    Icon(
                                        painter = painterResource(R.drawable.ic_arrow_forward),
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 2. Quick tools (SegmentedListItem instead of decorative card grid)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.vf_home_quick_tools),
                        style = MaterialTheme.typography.labelLargeEmphasized,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 4.dp),
                    )
                    TextButton(
                        onClick = onSeeAllTools,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.vf_home_see_all))
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
                    quickTools.forEachIndexed { index, tool ->
                        SegmentedListItem(
                            onClick = tool.onClick,
                            shapes = ListItemDefaults.segmentedShapes(index = index, count = quickTools.size),
                            colors = ListItemDefaults.segmentedColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                                selectedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                                contentColor = MaterialTheme.colorScheme.onSurface,
                                selectedContentColor = MaterialTheme.colorScheme.onSurface,
                                supportingContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                selectedSupportingContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                leadingContentColor = MaterialTheme.colorScheme.primary,
                                selectedLeadingContentColor = MaterialTheme.colorScheme.primary,
                                trailingContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                selectedTrailingContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            ),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                            leadingContent = {
                                Icon(
                                    painter = painterResource(tool.iconRes),
                                    contentDescription = null,
                                    modifier = Modifier.size(22.dp),
                                )
                            },
                            supportingContent = {
                                Text(tool.subtitle, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            },
                            trailingContent = {
                                Icon(
                                    painter = painterResource(R.drawable.ic_arrow_forward),
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                        ) {
                            Text(tool.title, style = MaterialTheme.typography.titleSmallEmphasized, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun HomePickerTile(
    label: String,
    @DrawableRes iconRes: Int,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    FilledTonalButton(
        onClick = onClick,
        interactionSource = interactionSource,
        shapes = ButtonDefaults.shapes(
            shape = MaterialTheme.shapes.large,
            pressedShape = MaterialTheme.shapes.extraLarge,
        ),
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 14.dp),
        modifier = modifier
            .vfPressScale(interactionSource, pressedScale = 0.94f)
            .heightIn(min = 76.dp),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                modifier = Modifier.size(22.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun HomePickerRowButton(
    label: String,
    @DrawableRes iconRes: Int,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    FilledTonalButton(
        onClick = onClick,
        interactionSource = interactionSource,
        shapes = ButtonDefaults.shapes(
            shape = MaterialTheme.shapes.large,
            pressedShape = MaterialTheme.shapes.extraLarge,
        ),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .vfPressScale(interactionSource, pressedScale = 0.96f)
            .heightIn(min = 52.dp),
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            modifier = Modifier.size(22.dp),
        )
        Spacer(Modifier.width(12.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}
