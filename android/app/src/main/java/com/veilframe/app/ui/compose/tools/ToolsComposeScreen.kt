package com.veilframe.app.ui.compose.tools

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SearchBar
import androidx.compose.material3.SearchBarDefaults
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSearchBarState
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.veilframe.app.R
import com.veilframe.app.navigation.ToolOperation
import com.veilframe.app.navigation.ToolOperationRegistry
import com.veilframe.app.navigation.WorkspaceCategory
import com.veilframe.app.navigation.WorkspaceStatus
import com.veilframe.app.ui.compose.components.VfEmptyState
import com.veilframe.app.ui.compose.components.VfStatusBadge
import com.veilframe.app.ui.compose.components.VfStatusTone
import com.veilframe.app.ui.compose.components.vfPressScale

/**
 * Pure Jetpack Compose + Material 3 Expressive (`1.5.0-beta02`) Tools & Operations catalogue.
 * Driven 100% by [ToolOperationRegistry] — finds direct nested operations (e.g., PDF to Word,
 * Excel, Fill Forms, Searchable PDF, Redact) with state-based `SearchBar` and zero duplicate registries.
 */
@Composable
fun ToolsComposeScreen(
    scrollToTopSignal: Int,
    onOpenOperation: (ToolOperation) -> Unit,
) {
    val motion = MaterialTheme.motionScheme
    val searchBarState = rememberSearchBarState()
    val textFieldState = rememberTextFieldState()
    var selectedCategory by rememberSaveable { mutableStateOf<WorkspaceCategory?>(null) }
    val listState = rememberLazyListState()
    val query = textFieldState.text.toString().trim()

    LaunchedEffect(scrollToTopSignal) {
        if (scrollToTopSignal > 0) listState.animateScrollToItem(0)
    }

    val results = remember(query, selectedCategory) {
        ToolOperationRegistry.search(
            query = query,
            categoryFilter = selectedCategory,
            includeNested = query.isNotBlank(),
        )
    }
    val crossCategoryMatches = remember(query, selectedCategory, results) {
        if (query.isNotBlank() && selectedCategory != null && results.isEmpty()) {
            ToolOperationRegistry.search(query = query, categoryFilter = null, includeNested = true)
        } else {
            emptyList()
        }
    }

    BoxWithConstraints(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
    ) {
        val fontScale = LocalDensity.current.fontScale
        val useCompactList = query.isNotBlank() || fontScale >= 1.3f || maxWidth < 340.dp

        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 840.dp),
        ) {
            SearchBar(
                state = searchBarState,
                inputField = {
                    SearchBarDefaults.InputField(
                        textFieldState = textFieldState,
                        searchBarState = searchBarState,
                        onSearch = {},
                        placeholder = {
                            Text(
                                text = stringResource(R.string.vf_tools_search_placeholder),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        leadingIcon = {
                            Icon(
                                painter = painterResource(R.drawable.ic_search),
                                contentDescription = null,
                            )
                        },
                        trailingIcon = if (query.isNotEmpty()) {
                            {
                                IconButton(onClick = { textFieldState.clearText() }) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_close),
                                        contentDescription = stringResource(R.string.vf_tools_clear_search),
                                    )
                                }
                            }
                        } else null,
                    )
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            )

            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(key = "cat_all") {
                    FilterChip(
                        selected = selectedCategory == null,
                        onClick = { selectedCategory = null },
                        label = { Text(stringResource(R.string.vf_tools_filter_all), maxLines = 1) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
                items(WorkspaceCategory.entries) { category ->
                    FilterChip(
                        selected = selectedCategory == category,
                        onClick = {
                            selectedCategory = if (selectedCategory == category) null else category
                        },
                        label = { Text(stringResource(category.titleRes), maxLines = 1) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
            }

            val viewMode = when {
                results.isEmpty() -> 0
                useCompactList -> 1
                else -> 2
            }
            AnimatedContent(
                targetState = Triple(viewMode, selectedCategory, query.isNotBlank()),
                transitionSpec = {
                    fadeIn(motion.defaultEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec())
                },
                modifier = Modifier.weight(1f),
                label = "tools_results_transition",
            ) { (mode, _, isQueryActive) ->
            if (mode == 0) {
                if (crossCategoryMatches.isNotEmpty()) {
                    VfEmptyState(
                        title = stringResource(R.string.vf_tools_no_matches_in, selectedCategory?.let { stringResource(it.titleRes) }.orEmpty()),
                        body = pluralStringResource(
                            R.plurals.vf_tools_other_category_matches,
                            crossCategoryMatches.size,
                            crossCategoryMatches.size,
                        ),
                        iconRes = R.drawable.ic_search,
                        actionLabel = stringResource(R.string.vf_tools_search_all),
                        onAction = { selectedCategory = null },
                    )
                } else {
                    VfEmptyState(
                        title = stringResource(R.string.vf_tools_no_matches),
                        body = stringResource(R.string.vf_tools_no_matches_hint),
                        iconRes = R.drawable.ic_search,
                        actionLabel = stringResource(R.string.vf_tools_clear_filters),
                        onAction = {
                            selectedCategory = null
                            textFieldState.clearText()
                        },
                    )
                }
            } else if (mode == 1) {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    if (isQueryActive) {
                        itemsIndexed(items = results, key = { _, o -> o.id }) { index, op ->
                            SegmentedListItem(
                                onClick = { onOpenOperation(op) },
                                modifier = Modifier.animateItem(placementSpec = motion.defaultSpatialSpec()),
                                shapes = ListItemDefaults.segmentedShapes(index = index, count = results.size),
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
                                        painter = painterResource(op.iconRes),
                                        contentDescription = null,
                                        modifier = Modifier.size(22.dp),
                                    )
                                },
                                supportingContent = {
                                    val desc = if (op.descriptionRes != 0) stringResource(op.descriptionRes) else op.description
                                    val parent = if (op.parentLabelRes != 0) stringResource(op.parentLabelRes) else op.parentLabel
                                    Text(
                                        text = parent?.let { "$it · $desc" } ?: desc,
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                trailingContent = {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_arrow_forward),
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                },
                            ) {
                                Text(if (op.titleRes != 0) stringResource(op.titleRes) else op.title, style = MaterialTheme.typography.titleSmallEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    } else {
                        val grouped = results.groupBy { it.category }
                        WorkspaceCategory.entries.forEach { cat ->
                            val items = grouped[cat].orEmpty()
                            if (items.isNotEmpty()) {
                                item(key = "hdr_${cat.name}") {
                                    Text(
                                        text = stringResource(cat.titleRes),
                                        style = MaterialTheme.typography.labelLargeEmphasized,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(start = 4.dp, top = 14.dp, bottom = 6.dp),
                                    )
                                }
                                itemsIndexed(items = items, key = { _, o -> o.id }) { index, op ->
                                    SegmentedListItem(
                                        onClick = { onOpenOperation(op) },
                                        shapes = ListItemDefaults.segmentedShapes(index = index, count = items.size),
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
                                                painter = painterResource(op.iconRes),
                                                contentDescription = null,
                                                modifier = Modifier.size(22.dp),
                                            )
                                        },
                                        supportingContent = {
                                            Text(if (op.descriptionRes != 0) stringResource(op.descriptionRes) else op.description, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        },
                                        trailingContent = {
                                            if (op.status == WorkspaceStatus.ALPHA) {
                                                VfStatusBadge(label = stringResource(R.string.vf_tools_experimental), tone = VfStatusTone.WARNING)
                                            } else {
                                                Icon(
                                                    painter = painterResource(R.drawable.ic_arrow_forward),
                                                    contentDescription = null,
                                                    modifier = Modifier.size(18.dp),
                                                )
                                            }
                                        },
                                    ) {
                                        Text(if (op.titleRes != 0) stringResource(op.titleRes) else op.title, style = MaterialTheme.typography.titleSmallEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                    }
                    item(key = "end_pad") { Spacer(Modifier.height(16.dp)) }
                }
            } else {
                // Clean 2-column browsing grid (auto-collapses to list on 320dp or >=130% font scale).
                val grouped = results.groupBy { it.category }
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    WorkspaceCategory.entries.forEach { cat ->
                        val items = grouped[cat].orEmpty()
                        if (items.isNotEmpty()) {
                            item(key = "ghdr_${cat.name}") {
                                Text(
                                    text = stringResource(cat.titleRes),
                                    style = MaterialTheme.typography.labelLargeEmphasized,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(start = 4.dp, top = 8.dp, bottom = 2.dp),
                                )
                            }
                            items.chunked(2).forEachIndexed { rowIdx, pair ->
                                item(key = "grow_${cat.name}_$rowIdx") {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        pair.forEach { op ->
                                            ToolGridItem(
                                                op = op,
                                                modifier = Modifier.weight(1f),
                                                onClick = { onOpenOperation(op) },
                                            )
                                        }
                                        if (pair.size == 1) {
                                            Spacer(Modifier.weight(1f))
                                        }
                                    }
                                }
                            }
                        }
                    }
                    item(key = "gend_pad") { Spacer(Modifier.height(16.dp)) }
                }
            }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ToolGridItem(
    op: ToolOperation,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val badgeShape = when (op.category.ordinal % 5) {
        0 -> MaterialShapes.Cookie9Sided.toShape()
        1 -> MaterialShapes.SoftBurst.toShape()
        2 -> MaterialShapes.Clover4Leaf.toShape()
        3 -> MaterialShapes.Gem.toShape()
        else -> MaterialShapes.Sunny.toShape()
    }
    Surface(
        onClick = onClick,
        interactionSource = interactionSource,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.large,
        modifier = modifier
            .vfPressScale(interactionSource, pressedScale = 0.96f)
            .heightIn(min = 96.dp),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(40.dp)
                        .background(MaterialTheme.colorScheme.secondaryContainer, badgeShape),
                ) {
                    Icon(
                        painter = painterResource(op.iconRes),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(20.dp),
                    )
                }
                if (op.status == WorkspaceStatus.ALPHA) {
                    Text(
                        text = stringResource(R.string.vf_tools_experimental),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Text(
                text = if (op.titleRes != 0) stringResource(op.titleRes) else op.title,
                style = MaterialTheme.typography.titleSmallEmphasized,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
