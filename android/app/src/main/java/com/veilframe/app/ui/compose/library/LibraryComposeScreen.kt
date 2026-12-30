@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package com.veilframe.app.ui.compose.library

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.veilframe.app.R
import com.veilframe.app.ui.compose.components.VfConfirmDialog
import com.veilframe.app.ui.compose.components.VfEmptyState
import com.veilframe.app.ui.compose.components.VfStatusBadge
import com.veilframe.app.ui.compose.components.VfStatusTone
import com.veilframe.app.ui.library.LibraryThumbnailLoader
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class LibraryFilter(val label: String, @androidx.annotation.StringRes val labelRes: Int) {
    ALL("All", R.string.vf_lib_filter_all),
    SCANS("Scans", R.string.vf_lib_filter_scans),
    IMAGES("Images", R.string.vf_lib_filter_images),
    VIDEOS("Videos", R.string.vf_lib_filter_videos),
    DOCUMENTS("Documents", R.string.vf_lib_filter_documents),
    QR("QR", R.string.vf_lib_filter_qr),
}

data class LibraryScanRow(
    val sessionId: String,
    val title: String,
    val subtitle: String,
    val updatedAt: Long,
    val thumbnailPath: String? = null,
)

data class LibraryExportRow(
    val identity: String,
    val file: File?,
    val contentUri: Uri?,
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val sizeLabel: String,
    val modifiedAt: Long,
    val isQrExport: Boolean,
)

data class PendingSessionUndo(
    val sessionId: String,
    val title: String,
)

data class LibraryUiState(
    val activeFilter: LibraryFilter = LibraryFilter.ALL,
    val scans: List<LibraryScanRow> = emptyList(),
    val exports: List<LibraryExportRow> = emptyList(),
    val hasAnyExportsUnfiltered: Boolean = false,
    val hasAnyScansUnfiltered: Boolean = false,
    val indexIncomplete: Boolean = false,
    val pendingUndos: List<PendingSessionUndo> = emptyList(),
    val isLoading: Boolean = false,
)

/**
 * Pure Jetpack Compose + Material 3 Expressive (`1.5.0-beta02`) Library screen.
 * - Derived from ONE immutable snapshot (no stranded headings or resurrected pending deletes).
 * - Durable Undo bar decoupled from Snackbar dismissal (`#03`).
 * - Export row tap inspects details in a sheet (or right-hand pane at >=840dp) before Share (`#09`, `#18`).
 * - Explicit >=48dp Share and trash Delete targets (no ambiguous `X`).
 */
@Composable
fun LibraryComposeScreen(
    state: LibraryUiState,
    scrollToTopSignal: Int,
    onSelectFilter: (LibraryFilter) -> Unit,
    onResumeScan: (String) -> Unit,
    onRequestDeleteScan: (LibraryScanRow) -> Unit,
    onUndoDeleteScan: () -> Unit,
    onShareExport: (LibraryExportRow) -> Unit,
    onDeleteExport: (LibraryExportRow) -> Unit,
    onExploreTools: () -> Unit,
) {
    val listState = rememberLazyListState()
    var inspectedExport by remember { mutableStateOf<LibraryExportRow?>(null) }
    var confirmDeleteExport by remember { mutableStateOf<LibraryExportRow?>(null) }

    LaunchedEffect(scrollToTopSignal) {
        if (scrollToTopSignal > 0) listState.animateScrollToItem(0)
    }

    // Drop inspection if item was deleted/filtered away.
    LaunchedEffect(state.exports) {
        val current = inspectedExport ?: return@LaunchedEffect
        if (state.exports.none { it.identity == current.identity }) inspectedExport = null
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val motion = MaterialTheme.motionScheme
        val dualPane = maxWidth >= 840.dp

        Row(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            ) {
                // Filter strip
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(LibraryFilter.entries) { filter ->
                        FilterChip(
                            selected = state.activeFilter == filter,
                            onClick = { onSelectFilter(filter) },
                            label = { Text(stringResource(filter.labelRes), maxLines = 1) },
                            modifier = Modifier.heightIn(min = 48.dp).testTag("library_filter_" + filter.name),
                        )
                    }
                }

                // Partial index disclosure
                AnimatedVisibility(
                    visible = state.indexIncomplete,
                    enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
                    exit = shrinkVertically(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
                ) {
                    Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                        VfStatusBadge(
                            label = stringResource(R.string.vf_lib_index_incomplete),
                            tone = VfStatusTone.WARNING,
                            iconRes = R.drawable.ic_info_outline,
                            announceChanges = true,
                        )
                    }
                }

                // Durable Undo banner (independent of Snackbar timeout/replacement — Audit #03)
                AnimatedVisibility(
                    visible = state.pendingUndos.isNotEmpty(),
                    enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
                    exit = shrinkVertically(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
                ) {
                    val latest = state.pendingUndos.lastOrNull()
                    if (latest != null) {
                        Surface(
                            color = MaterialTheme.colorScheme.inverseSurface,
                            contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                            shape = MaterialTheme.shapes.large,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = if (state.pendingUndos.size == 1) {
                                        stringResource(R.string.vf_lib_removed_single, latest.title.take(24))
                                    } else {
                                        pluralStringResource(R.plurals.vf_lib_removed_multiple, state.pendingUndos.size, state.pendingUndos.size)
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .weight(1f)
                                        .semantics { liveRegion = LiveRegionMode.Polite },
                                )
                                TextButton(
                                    onClick = onUndoDeleteScan,
                                    colors = ButtonDefaults.textButtonColors(
                                        contentColor = MaterialTheme.colorScheme.inversePrimary,
                                    ),
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(stringResource(if (state.pendingUndos.size > 1) R.string.vf_lib_undo_all else R.string.vf_lib_undo))
                                }
                            }
                        }
                    }
                }

                val isLoadingInitial = state.isLoading && state.scans.isEmpty() && state.exports.isEmpty()
                val isEmpty = state.scans.isEmpty() && state.exports.isEmpty() && !state.isLoading
                if (isLoadingInitial) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        LoadingIndicator()
                    }
                } else if (isEmpty) {
                    val nothingAtAll = !state.hasAnyExportsUnfiltered && !state.hasAnyScansUnfiltered
                    val locale = LocalConfiguration.current.locales[0] ?: Locale.ROOT
                    VfEmptyState(
                        title = when {
                            nothingAtAll -> stringResource(R.string.vf_lib_empty_title)
                            state.activeFilter == LibraryFilter.ALL -> stringResource(R.string.vf_lib_empty_title)
                            else -> stringResource(R.string.vf_lib_empty_filter_title, stringResource(state.activeFilter.labelRes).lowercase(locale))
                        },
                        body = if (nothingAtAll) {
                            stringResource(R.string.vf_lib_empty_body)
                        } else {
                            stringResource(R.string.vf_lib_empty_filter_body)
                        },
                        iconRes = if (nothingAtAll) R.drawable.ic_tab_folder else R.drawable.ic_info_outline,
                        actionLabel = stringResource(if (nothingAtAll) R.string.vf_lib_explore_tools else R.string.vf_lib_show_all),
                        onAction = {
                            if (nothingAtAll) onExploreTools() else onSelectFilter(LibraryFilter.ALL)
                        },
                    )
                } else {
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        if (state.scans.isNotEmpty()) {
                            item(key = "heading_scans") {
                                Text(
                                    text = stringResource(R.string.vf_lib_heading_scans),
                                    style = MaterialTheme.typography.labelLargeEmphasized,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(start = 4.dp, top = 4.dp, bottom = 6.dp),
                                )
                            }
                            itemsIndexed(
                                items = state.scans,
                                key = { _, s -> "scan_${s.sessionId}" },
                            ) { index, scan ->
                                SegmentedListItem(
                                    onClick = { onResumeScan(scan.sessionId) },
                                    modifier = Modifier.animateItem(placementSpec = motion.defaultSpatialSpec()),
                                    shapes = ListItemDefaults.segmentedShapes(index = index, count = state.scans.size),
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
                                    contentPadding = PaddingValues(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                                    leadingContent = {
                                        LibraryScanThumbnail(
                                            thumbnailPath = scan.thumbnailPath,
                                            fallbackIconRes = R.drawable.ic_pdf_file,
                                        )
                                    },
                                    supportingContent = {
                                        Text(
                                            text = scan.subtitle,
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                    trailingContent = {
                                        val deleteScanCd = stringResource(R.string.vf_lib_cd_delete_scan, scan.title)
                                        IconButton(
                                            onClick = { onRequestDeleteScan(scan) },
                                            shapes = IconButtonDefaults.shapes(),
                                            modifier = Modifier
                                                .size(48.dp)
                                                .semantics {
                                                    contentDescription = deleteScanCd
                                                },
                                        ) {
                                            Icon(
                                                painter = painterResource(R.drawable.ic_delete),
                                                contentDescription = null,
                                                modifier = Modifier.size(20.dp),
                                            )
                                        }
                                    },
                                ) {
                                    Text(
                                        text = scan.title,
                                        style = MaterialTheme.typography.titleSmallEmphasized,
                                        maxLines = 1,
                                        overflow = TextOverflow.MiddleEllipsis,
                                    )
                                }
                            }
                        }

                        if (state.exports.isNotEmpty()) {
                            item(key = "heading_exports") {
                                Text(
                                    text = stringResource(R.string.vf_lib_heading_exports),
                                    style = MaterialTheme.typography.labelLargeEmphasized,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(
                                        start = 4.dp,
                                        top = if (state.scans.isNotEmpty()) 18.dp else 4.dp,
                                        bottom = 6.dp,
                                    ),
                                )
                            }
                            itemsIndexed(
                                items = state.exports,
                                key = { _, it -> "exp_${it.identity}" },
                            ) { index, item ->
                                SegmentedListItem(
                                    onClick = { inspectedExport = item },
                                    modifier = Modifier.animateItem(placementSpec = motion.defaultSpatialSpec()),
                                    shapes = ListItemDefaults.segmentedShapes(index = index, count = state.exports.size),
                                    colors = ListItemDefaults.segmentedColors(
                                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                                        selectedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                                        contentColor = MaterialTheme.colorScheme.onSurface,
                                        selectedContentColor = MaterialTheme.colorScheme.onSurface,
                                        supportingContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        selectedSupportingContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        leadingContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        selectedLeadingContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        trailingContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        selectedTrailingContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    ),
                                    contentPadding = PaddingValues(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                                    leadingContent = {
                                        LibraryExportThumbnail(
                                            item = item,
                                            fallbackIconRes = exportIconFor(item),
                                        )
                                    },
                                    supportingContent = {
                                        Text(
                                            text = "${item.sizeLabel} · ${formatShortDate(item.modifiedAt)}",
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                    trailingContent = {
                                        val shareCd = stringResource(R.string.vf_lib_cd_share, item.displayName)
                                        val deleteCd = stringResource(R.string.vf_lib_cd_delete, item.displayName)
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            IconButton(
                                                onClick = { onShareExport(item) },
                                                shapes = IconButtonDefaults.shapes(),
                                                modifier = Modifier
                                                    .size(48.dp)
                                                    .semantics {
                                                        contentDescription = shareCd
                                                    },
                                            ) {
                                                Icon(
                                                    painter = painterResource(R.drawable.ic_action_share),
                                                    contentDescription = null,
                                                    modifier = Modifier.size(20.dp),
                                                )
                                            }
                                            IconButton(
                                                onClick = { confirmDeleteExport = item },
                                                shapes = IconButtonDefaults.shapes(),
                                                modifier = Modifier
                                                    .size(48.dp)
                                                    .semantics {
                                                        contentDescription = deleteCd
                                                    },
                                            ) {
                                                Icon(
                                                    painter = painterResource(R.drawable.ic_delete),
                                                    contentDescription = null,
                                                    modifier = Modifier.size(20.dp),
                                                )
                                            }
                                        }
                                    },
                                ) {
                                    Text(
                                        text = item.displayName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.MiddleEllipsis,
                                    )
                                }
                            }
                        }

                        item(key = "bottom_spacer") {
                            Spacer(Modifier.height(16.dp))
                        }
                    }
                }
            }

            if (dualPane) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier
                        .width(340.dp)
                        .fillMaxHeight()
                        .padding(16.dp),
                    shape = MaterialTheme.shapes.extraLarge,
                ) {
                    val selected = inspectedExport
                    if (selected == null) {
                        VfEmptyState(
                            title = stringResource(R.string.vf_lib_select_export_title),
                            body = stringResource(R.string.vf_lib_select_export_body),
                            iconRes = R.drawable.ic_visibility,
                        )
                    } else {
                        ExportInspectionPanel(
                            item = selected,
                            onShare = { onShareExport(selected) },
                            onDelete = { confirmDeleteExport = selected },
                        )
                    }
                }
            }
        }

        if (!dualPane && inspectedExport != null) {
            val selected = inspectedExport!!
            ModalBottomSheet(
                onDismissRequest = { inspectedExport = null },
            ) {
                ExportInspectionPanel(
                    item = selected,
                    onShare = {
                        inspectedExport = null
                        onShareExport(selected)
                    },
                    onDelete = {
                        inspectedExport = null
                        confirmDeleteExport = selected
                    },
                    modifier = Modifier
                        .navigationBarsPadding()
                        .padding(bottom = 16.dp),
                )
            }
        }
    }

    confirmDeleteExport?.let { target ->
        VfConfirmDialog(
            title = stringResource(R.string.vf_lib_delete_dialog_title),
            body = stringResource(R.string.vf_lib_delete_dialog_body, target.displayName),
            confirmLabel = stringResource(R.string.vf_lib_delete),
            dismissLabel = stringResource(R.string.vf_lib_cancel),
            destructive = true,
            onConfirm = {
                confirmDeleteExport = null
                onDeleteExport(target)
            },
            onDismiss = { confirmDeleteExport = null },
        )
    }
}

@Composable
private fun ExportInspectionPanel(
    item: LibraryExportRow,
    onShare: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val preview by produceState<Bitmap?>(initialValue = null, key1 = item.identity) {
        value = LibraryThumbnailLoader.loadForExport(
            context = context,
            identity = item.identity,
            file = item.file,
            contentUri = item.contentUri,
            mimeType = item.mimeType,
            maxEdgePx = 480,
        )
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val loaded = preview
        if (loaded != null && !loaded.isRecycled) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(160.dp)
                    .clip(MaterialTheme.shapes.large)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    bitmap = loaded.asImageBitmap(),
                    contentDescription = item.displayName,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        } else {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                shape = MaterialShapes.SoftBurst.toShape(),
                modifier = Modifier.size(56.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        painter = painterResource(exportIconFor(item)),
                        contentDescription = null,
                        modifier = Modifier.size(26.dp),
                    )
                }
            }
        }
        Text(
            text = item.displayName,
            style = MaterialTheme.typography.titleMediumEmphasized.copy(fontFamily = FontFamily.Monospace),
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = "${item.mimeType} · ${item.sizeLabel}",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = stringResource(R.string.vf_lib_saved_date, formatShortDate(item.modifiedAt)),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = onShare,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
            ) {
                Icon(painterResource(R.drawable.ic_action_share), null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.vf_lib_share))
            }
            OutlinedButton(
                onClick = onDelete,
                shapes = ButtonDefaults.shapes(),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Icon(painterResource(R.drawable.ic_delete), null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.vf_lib_delete))
            }
        }
    }
}

@Composable
private fun LibraryScanThumbnail(
    thumbnailPath: String?,
    fallbackIconRes: Int,
) {
    val bmp by produceState<Bitmap?>(initialValue = null, key1 = thumbnailPath) {
        value = LibraryThumbnailLoader.loadForPath(thumbnailPath, maxEdgePx = 160)
    }
    LibraryThumbBox(bitmap = bmp, fallbackIconRes = fallbackIconRes)
}

@Composable
private fun LibraryExportThumbnail(
    item: LibraryExportRow,
    fallbackIconRes: Int,
) {
    val context = LocalContext.current
    val bmp by produceState<Bitmap?>(initialValue = null, key1 = item.identity) {
        value = LibraryThumbnailLoader.loadForExport(
            context = context,
            identity = item.identity,
            file = item.file,
            contentUri = item.contentUri,
            mimeType = item.mimeType,
            maxEdgePx = 160,
        )
    }
    LibraryThumbBox(bitmap = bmp, fallbackIconRes = fallbackIconRes)
}

@Composable
private fun LibraryThumbBox(
    bitmap: Bitmap?,
    fallbackIconRes: Int,
) {
    Box(
        modifier = Modifier
            .size(44.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null && !bitmap.isRecycled) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(
                painter = painterResource(fallbackIconRes),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

private fun exportIconFor(item: LibraryExportRow): Int = when {
    item.isQrExport -> R.drawable.ic_tool_qr
    item.mimeType.startsWith("image/") -> R.drawable.ic_tab_image
    item.mimeType.startsWith("video/") -> R.drawable.ic_tab_video
    item.mimeType == "application/pdf" -> R.drawable.ic_pdf_file
    else -> R.drawable.ic_file_pick
}

@Composable
private fun formatShortDate(millis: Long): String {
    if (millis <= 0L) return stringResource(R.string.vf_lib_unknown_date)
    val locale = LocalConfiguration.current.locales[0] ?: Locale.ROOT
    val formatter = remember(locale) { SimpleDateFormat("d MMM · HH:mm", locale) }
    return formatter.format(Date(millis))
}
