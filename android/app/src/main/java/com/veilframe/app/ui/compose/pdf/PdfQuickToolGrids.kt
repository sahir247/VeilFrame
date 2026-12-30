@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)

package com.veilframe.app.ui.compose.pdf

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.veilframe.app.R
import com.veilframe.app.pdf.operations.MergePageItem
import com.veilframe.app.pdf.ui.PdfThumbnailLoader

/**
 * Replaces `item_pdf_merge_file.xml` and `item_pdf_merge_page.xml` with accessible M3 Expressive
 * Compose rows/grids providing >= 48dp Up/Down/Remove/Preview controls (zero drag-only lock-in).
 */
@Composable
internal fun PdfQuickMergePanel(
    state: PdfQuickToolUiState,
    isMergeMode: Boolean,
    thumbnailLoader: PdfThumbnailLoader,
    cb: PdfQuickToolCallbacks,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (isMergeMode) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                FilterChip(
                    selected = state.mergeMode == MergeArrangementMode.FILES,
                    onClick = { cb.onMergeModeChange(MergeArrangementMode.FILES) },
                    label = { Text(stringResource(R.string.vf_pdf_by_file)) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
                FilterChip(
                    selected = state.mergeMode == MergeArrangementMode.PAGES,
                    onClick = { cb.onMergeModeChange(MergeArrangementMode.PAGES) },
                    label = { Text(stringResource(R.string.vf_pdf_by_page)) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }

        if (!isMergeMode || state.mergeMode == MergeArrangementMode.FILES) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.vf_pdf_selected_files_count, state.mergeFiles.size),
                    style = MaterialTheme.typography.titleSmallEmphasized.copy(fontFeatureSettings = "tnum"),
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = cb.onAddMoreSources, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.vf_pdf_add))
                }
            }
            if (state.mergeFiles.size > 1) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    FilterChip(
                        selected = false,
                        onClick = cb.onReverseFiles,
                        enabled = !state.isExecuting,
                        label = { Text(stringResource(R.string.vf_pdf_reverse)) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                    FilterChip(
                        selected = false,
                        onClick = cb.onSortFilesByName,
                        enabled = state.fileNamesReady && !state.isExecuting,
                        label = { Text(stringResource(R.string.vf_pdf_sort_az)) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                    FilterChip(
                        selected = false,
                        onClick = cb.onClearFiles,
                        enabled = !state.isExecuting,
                        label = { Text(stringResource(R.string.vf_pdf_clear_all)) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
            }
            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 480.dp),
                verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
            ) {
                itemsIndexed(state.mergeFiles, key = { _, file -> file.id }) { idx, file ->
                    SegmentedListItem(
                        onClick = { cb.onPreviewPage(file.uri, 0) },
                        enabled = state.isSourceReady && !state.isExecuting,
                        shapes = ListItemDefaults.segmentedShapes(idx, state.mergeFiles.size),
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                        leadingContent = {
                            Surface(
                                color = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                shape = MaterialTheme.shapes.medium,
                                modifier = Modifier.size(36.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = "${idx + 1}",
                                        style = MaterialTheme.typography.labelLargeEmphasized.copy(fontFeatureSettings = "tnum"),
                                    )
                                }
                            }
                        },
                        supportingContent = {
                            Row(horizontalArrangement = Arrangement.spacedBy(0.dp)) {
                                IconButton(
                                    onClick = { cb.onMoveFile(idx, idx - 1) },
                                    enabled = !state.isExecuting && idx > 0,
                                ) {
                                    Icon(painterResource(R.drawable.ic_expand_less), stringResource(R.string.vf_pdf_cd_move_up, file.displayName))
                                }
                                IconButton(
                                    onClick = { cb.onMoveFile(idx, idx + 1) },
                                    enabled = !state.isExecuting && idx < state.mergeFiles.lastIndex,
                                ) {
                                    Icon(painterResource(R.drawable.ic_expand_more), stringResource(R.string.vf_pdf_cd_move_down, file.displayName))
                                }
                                IconButton(enabled = !state.isExecuting, onClick = { cb.onRemoveFile(idx) }) {
                                    Icon(
                                        painterResource(R.drawable.ic_delete),
                                        stringResource(R.string.vf_pdf_cd_remove_file),
                                        tint = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                        },
                    ) {
                        Text(
                            text = file.displayName,
                            style = MaterialTheme.typography.bodyMediumEmphasized.copy(fontFamily = FontFamily.Monospace),
                            maxLines = 1,
                            overflow = TextOverflow.MiddleEllipsis,
                        )
                    }
                }
            }
        } else {
            OutlinedTextField(
                value = state.customMergeOrderText,
                onValueChange = cb.onCustomMergeOrderTextChange,
                label = { Text(stringResource(R.string.vf_pdf_custom_merge_order)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    onClick = cb.onApplyCustomMergeOrder,
                    enabled = state.isMergePagesReady,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.vf_pdf_apply_order)) }
                TextButton(
                    onClick = cb.onResetMergeOrder,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.vf_pdf_reset_order)) }
            }
            if (!state.isMergePagesReady) {
                Text(
                    text = stringResource(R.string.vf_pdf_loading_pages),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                MergePageGrid(
                    items = state.mergePageItems,
                    thumbnailLoader = thumbnailLoader,
                    onMove = cb.onMoveMergePage,
                    onPreview = cb.onPreviewPage,
                )
            }
        }
    }
}

@Composable
private fun MergePageGrid(
    items: List<MergePageItem>,
    thumbnailLoader: PdfThumbnailLoader,
    onMove: (Int, Int) -> Unit,
    onPreview: (Uri, Int) -> Unit,
) {
    // Bounded inside the scrolling workspace. Only visible pages launch thumbnail work.
    LazyVerticalGrid(
        columns = GridCells.Adaptive(124.dp),
        modifier = Modifier.fillMaxWidth().heightIn(max = 480.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        itemsIndexed(items, key = { _, page -> page.overallPageNumber }) { globalIdx, item ->
            val source = item.sourceItem
            var thumb by remember(source.uri, source.sourceSha256, item.sourcePageIndex) { mutableStateOf<Bitmap?>(null) }
            LaunchedEffect(source.uri, source.sourceSha256, item.sourcePageIndex) {
                thumb = if (item.isImage) {
                    thumbnailLoader.loadImagePreview(source.uri, source.sourceSha256, 240)
                } else {
                    thumbnailLoader.loadPageThumbnail(source.uri, item.sourcePageIndex, 200, useCache = true)
                }
            }
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    val previewPageCd = stringResource(R.string.vf_pdf_cd_preview_page, item.overallPageNumber)
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(0.8f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                            .semantics { contentDescription = previewPageCd }
                            .clickable { onPreview(item.sourceItem.uri, item.sourcePageIndex) },
                    ) {
                        if (thumb != null && !thumb!!.isRecycled) {
                            Image(
                                bitmap = thumb!!.asImageBitmap(),
                                contentDescription = null,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            Icon(painterResource(R.drawable.ic_pdf_file), null, Modifier.size(24.dp))
                        }
                    }
                    Text(
                        text = "#${item.overallPageNumber} · p${item.sourcePageIndex + 1}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        maxLines = 1,
                    )
                    Row {
                        IconButton(
                            onClick = { onMove(globalIdx, globalIdx - 1) },
                            enabled = globalIdx > 0,
                        ) { Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.vf_pdf_cd_move_page_earlier, item.overallPageNumber), Modifier.size(18.dp)) }
                        IconButton(
                            onClick = { onMove(globalIdx, globalIdx + 1) },
                            enabled = globalIdx < items.lastIndex,
                        ) { Icon(painterResource(R.drawable.ic_arrow_forward), stringResource(R.string.vf_pdf_cd_move_page_later, item.overallPageNumber), Modifier.size(18.dp)) }
                    }
                }
            }
        }
    }
}

/**
 * Replaces `item_pdf_page_thumbnail.xml` across Split, Rotate, Delete, and Reorder modes.
 */
@Composable
internal fun PdfPageSelectionGrid(
    uri: Uri?,
    pages: List<Int>,
    selectedPages: Set<Int>,
    isDeleteMode: Boolean,
    isReorderMode: Boolean,
    thumbnailLoader: PdfThumbnailLoader,
    onToggle: (Int) -> Unit,
    onMove: ((Int, Int) -> Unit)? = null,
    onPreview: (Uri, Int) -> Unit,
    rotationDegrees: Int = 0,
) {
    // Bounded inside the scrolling workspace. Only visible pages launch thumbnail work.
    LazyVerticalGrid(
        columns = GridCells.Adaptive(108.dp),
        modifier = Modifier.fillMaxWidth().heightIn(max = 480.dp).testTag("pdf_page_grid"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        itemsIndexed(pages, key = { _, page -> page }) { globalIdx, pageNumber ->
            val marked = pageNumber in selectedPages
            val angle = if (marked) rotationDegrees else 0
            var thumb by remember(uri, pageNumber, angle) { mutableStateOf<Bitmap?>(null) }
            LaunchedEffect(uri, pageNumber, angle) {
                thumb = if (uri != null) {
                    thumbnailLoader.loadPageThumbnail(uri, pageNumber - 1, 200, useCache = true, rotationDegrees = angle)
                } else null
            }
            val borderColor = when {
                marked && isDeleteMode -> MaterialTheme.colorScheme.error
                marked -> MaterialTheme.colorScheme.primary
                else -> MaterialTheme.colorScheme.outlineVariant
            }
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                val pageDesc = stringResource(R.string.vf_pdf_cd_page, pageNumber)
                val markedDesc = stringResource(R.string.vf_pdf_marked_for_deletion)
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(0.76f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                        .border(if (marked) 2.5.dp else 1.dp, borderColor, RoundedCornerShape(12.dp))
                        .testTag("pdf_page_$pageNumber")
                        .semantics {
                            contentDescription = pageDesc
                            if (!isReorderMode) selected = marked
                            if (isDeleteMode && marked) stateDescription = markedDesc
                        }
                        .clickable {
                            if (isReorderMode) {
                                if (uri != null) onPreview(uri, pageNumber - 1)
                            } else {
                                onToggle(pageNumber)
                            }
                        },
                ) {
                    if (thumb != null && !thumb!!.isRecycled) {
                        Image(
                            bitmap = thumb!!.asImageBitmap(),
                            contentDescription = null,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Icon(painterResource(R.drawable.ic_pdf_file), null, Modifier.size(22.dp))
                    }
                    if (marked) {
                        Surface(
                            color = if (isDeleteMode) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                            contentColor = if (isDeleteMode) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onPrimary,
                            shape = CircleShape,
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(6.dp)
                                .size(24.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    painter = painterResource(if (isDeleteMode) R.drawable.ic_delete else R.drawable.ic_check_circle),
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                    Surface(
                        color = when {
                            marked && isDeleteMode -> MaterialTheme.colorScheme.error
                            marked -> MaterialTheme.colorScheme.primary
                            else -> MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        contentColor = when {
                            marked && isDeleteMode -> MaterialTheme.colorScheme.onError
                            marked -> MaterialTheme.colorScheme.onPrimary
                            else -> MaterialTheme.colorScheme.onSurface
                        },
                        shape = CircleShape,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(4.dp),
                    ) {
                        Text(
                            text = "$pageNumber",
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 1.dp),
                        )
                    }
                }
                if (isReorderMode && onMove != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        IconButton(
                            onClick = { onMove(globalIdx, globalIdx - 1) },
                            enabled = globalIdx > 0,
                            modifier = Modifier.size(48.dp),
                        ) { Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.vf_pdf_cd_move_page_earlier, pageNumber), Modifier.size(16.dp)) }
                        IconButton(
                            onClick = { onMove(globalIdx, globalIdx + 1) },
                            enabled = globalIdx < pages.lastIndex,
                            modifier = Modifier.size(48.dp),
                        ) { Icon(painterResource(R.drawable.ic_arrow_forward), stringResource(R.string.vf_pdf_cd_move_page_later, pageNumber), Modifier.size(16.dp)) }
                    }
                } else if (uri != null) {
                    TextButton(
                        onClick = { onPreview(uri, pageNumber - 1) },
                        contentPadding = PaddingValues(horizontal = 4.dp),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.vf_pdf_preview), style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}
