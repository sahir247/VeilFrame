@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package com.veilframe.app.ui.compose.scanner

import android.graphics.Bitmap
import android.view.MotionEvent
import android.widget.ImageView
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.snapshotFlow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberSliderState
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.veilframe.app.R
import com.veilframe.app.ui.compose.components.rememberVfSliderHaptics
import com.veilframe.app.document.ScannerThumbnailDecoder
import com.veilframe.app.ui.compose.components.VfCollapsibleSection
import com.veilframe.app.ui.compose.components.VfMorphingIconBadge
import com.veilframe.app.ui.compose.components.vfPressScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * M3 Expressive (`1.5.0-beta02`) Document Scanner workspace.
 * Showcases purposeful motion & shapes:
 * - Animated transition between empty intake, multi-page editor, and fullscreen CameraX viewfinder
 * - Hero `Cookie9Sided` empty-state badge & `SoftBurst` add-page emblem
 * - Hold-to-compare `"Before"` preview with animated pill overlay
 * - Spring-animated horizontal thumbnail strip (`animateItem` + corner/scale morph on selection)
 * - Collapsible `Fine tuning` & `Watermark` accordions with Expressive `Slider(state)` controls
 * - Floating bottom `HorizontalFloatingToolbar` with vibrant primary `Camera` FAB
 */
@Composable
fun DocumentScannerComposeScreen(
    state: DocumentScannerUiState,
    cb: DocumentScannerCallbacks,
) {
    val motion = MaterialTheme.motionScheme
    AnimatedContent(
        targetState = state.isCameraOpen,
        transitionSpec = {
            (fadeIn(motion.defaultEffectsSpec()) + scaleIn(
                initialScale = 0.96f,
                animationSpec = motion.defaultSpatialSpec(),
            )) togetherWith (fadeOut(motion.fastEffectsSpec()) + scaleOut(
                targetScale = 0.96f,
                animationSpec = motion.defaultSpatialSpec(),
            ))
        },
        modifier = Modifier
            .fillMaxSize()
            .consumeWindowInsets(WindowInsets.safeDrawing),
        label = "scanner_camera_transition",
    ) { cameraOpen ->
        if (cameraOpen) {
            DocumentScannerCameraScreen(state = state, cb = cb)
        } else {
            DocumentScannerEditorScaffold(state = state, cb = cb)
        }
    }
}

@Composable
private fun DocumentScannerEditorScaffold(
    state: DocumentScannerUiState,
    cb: DocumentScannerCallbacks,
) {
    val motion = MaterialTheme.motionScheme
    val hasPages = state.pageCount > 0
    var showMoreMenu by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }

    if (showRenameDialog) {
        RenameDocumentDialog(
            initialTitle = state.documentTitle,
            onDismiss = { showRenameDialog = false },
            onSave = { newTitle ->
                showRenameDialog = false
                cb.onRenameTitle(newTitle)
            },
        )
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0),
                title = {
                    val renameCd = stringResource(R.string.vf_ds_rename_cd)
                    Column(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(enabled = hasPages) { showRenameDialog = true }
                            .padding(horizontal = 4.dp, vertical = 2.dp)
                            .semantics {
                                if (hasPages) contentDescription = renameCd
                            },
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = if (hasPages) {
                                    state.documentTitle.ifBlank { stringResource(R.string.vf_ds_title) }
                                } else {
                                    stringResource(R.string.vf_ds_title)
                                },
                                style = MaterialTheme.typography.titleMediumEmphasized,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (hasPages) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_edit),
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                        Text(
                            text = if (hasPages) {
                                pluralStringResource(R.plurals.vf_ds_pages_ready, state.pageCount, state.pageCount)
                            } else {
                                stringResource(R.string.vf_ds_sub_empty)
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = cb.onBack) {
                        Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = stringResource(R.string.vf_common_back))
                    }
                },
                actions = {
                    AnimatedVisibility(
                        visible = hasPages,
                        enter = fadeIn(motion.fastEffectsSpec()) + scaleIn(animationSpec = motion.fastSpatialSpec()),
                        exit = fadeOut(motion.fastEffectsSpec()) + scaleOut(animationSpec = motion.fastSpatialSpec()),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = cb.onExport) {
                                Icon(painterResource(R.drawable.ic_action_save), contentDescription = stringResource(R.string.vf_ds_export_cd))
                            }
                            Box {
                                IconButton(onClick = { showMoreMenu = true }) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_more_vert),
                                        contentDescription = stringResource(R.string.vf_ds_more_cd),
                                    )
                                }
                                DropdownMenu(
                                    expanded = showMoreMenu,
                                    onDismissRequest = { showMoreMenu = false },
                                ) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.vf_ds_split_spread)) },
                                        enabled = !state.isSplittingSpread,
                                        leadingIcon = { Icon(painterResource(R.drawable.ic_split_spread), null, Modifier.size(20.dp)) },
                                        onClick = {
                                            showMoreMenu = false
                                            cb.onSplitSpread()
                                        },
                                    )
                                    if (state.pageCount > 1) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.vf_ds_apply_all)) },
                                            leadingIcon = { Icon(painterResource(R.drawable.ic_check_circle), null, Modifier.size(20.dp)) },
                                            onClick = {
                                                showMoreMenu = false
                                                cb.onApplyLookToAll()
                                            },
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.vf_ds_reset_crop_cd)) },
                                        leadingIcon = { Icon(painterResource(R.drawable.ic_reset), null, Modifier.size(20.dp)) },
                                        onClick = {
                                            showMoreMenu = false
                                            cb.onResetCrop()
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.vf_ds_dup_cd)) },
                                        leadingIcon = { Icon(painterResource(R.drawable.ic_action_copy), null, Modifier.size(20.dp)) },
                                        onClick = {
                                            showMoreMenu = false
                                            cb.onDuplicatePage()
                                        },
                                    )
                                    HorizontalDivider()
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = stringResource(R.string.vf_ds_delete_cd),
                                                color = MaterialTheme.colorScheme.error,
                                            )
                                        },
                                        leadingIcon = {
                                            Icon(
                                                painter = painterResource(R.drawable.ic_action_clear),
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.error,
                                                modifier = Modifier.size(20.dp),
                                            )
                                        },
                                        onClick = {
                                            showMoreMenu = false
                                            cb.onDeletePage()
                                        },
                                    )
                                }
                            }
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
        bottomBar = {
            // Docking the floating toolbar inside Scaffold.bottomBar guarantees the scrollable
            // editor viewport ends cleanly above it with zero overlap at any scroll position.
            AnimatedVisibility(
                visible = hasPages,
                enter = slideInVertically(motion.defaultSpatialSpec()) { it } + fadeIn(motion.defaultEffectsSpec()),
                exit = slideOutVertically(motion.fastSpatialSpec()) { it } + fadeOut(motion.fastEffectsSpec()),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.background)
                        .windowInsetsPadding(WindowInsets.navigationBars)
                        .padding(top = 8.dp, bottom = 12.dp),
                ) {
                    HorizontalFloatingToolbar(
                        expanded = true,
                        colors = FloatingToolbarDefaults.standardFloatingToolbarColors(),
                        floatingActionButton = {
                            FloatingToolbarDefaults.VibrantFloatingActionButton(
                                onClick = cb.onOpenCamera,
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_camera),
                                    contentDescription = stringResource(R.string.vf_ds_scan_another_cd),
                                )
                            }
                        },
                    ) {
                        IconButton(onClick = cb.onImportPhotos) {
                            Icon(painterResource(R.drawable.ic_tab_image), contentDescription = stringResource(R.string.vf_ds_import_cd))
                        }
                        ScannerCropButton(state.isLoadingCrop, stringResource(R.string.vf_ds_auto_crop_cd), cb.onAutoCrop)
                        IconButton(onClick = cb.onExport) {
                            Icon(painterResource(R.drawable.ic_action_save), contentDescription = stringResource(R.string.vf_ds_export))
                        }
                    }
                }
            }
        },
        modifier = Modifier.fillMaxSize(),
    ) { padding ->
        AnimatedContent(
            targetState = hasPages,
            transitionSpec = {
                (fadeIn(motion.defaultEffectsSpec()) + slideInVertically(motion.defaultSpatialSpec()) { it / 16 }) togetherWith
                    fadeOut(motion.fastEffectsSpec())
            },
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            label = "scanner_empty_to_editor",
        ) { pagesAvailable ->
            if (!pagesAvailable) {
                ScannerEmptyState(
                    onOpenCamera = cb.onOpenCamera,
                    onImportPhotos = cb.onImportPhotos,
                )
            } else {
                ScannerPageManager(state = state, cb = cb)
            }
        }
    }
}

@Composable
private fun RenameDocumentDialog(
    initialTitle: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var text by remember(initialTitle) { mutableStateOf(initialTitle) }
    val trimmed = text.trim()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.vf_ds_rename_title)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text(stringResource(R.string.vf_ds_rename_hint)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { if (trimmed.isNotEmpty()) onSave(trimmed) }),
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            Button(enabled = trimmed.isNotEmpty(), onClick = { onSave(trimmed) }) {
                Text(stringResource(R.string.vf_ds_rename_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(android.R.string.cancel))
            }
        },
    )
}

@Composable
private fun ScannerEmptyState(
    onOpenCamera: () -> Unit,
    onImportPhotos: () -> Unit,
) {
    var pulse by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { pulse = true }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 28.dp, vertical = 24.dp),
    ) {
        VfMorphingIconBadge(
            iconRes = R.drawable.ic_camera,
            active = pulse,
            size = 88.dp,
            iconSize = 36.dp,
            inactivePolygon = MaterialShapes.Circle,
            activePolygon = MaterialShapes.Cookie9Sided,
            rotateOnActive = 12f,
        )
        Spacer(Modifier.height(20.dp))
        Text(
            text = stringResource(R.string.vf_ds_empty_title),
            style = MaterialTheme.typography.headlineSmallEmphasized,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = stringResource(R.string.vf_ds_empty_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(26.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                onClick = onOpenCamera,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.heightIn(min = 52.dp),
            ) {
                Icon(painterResource(R.drawable.ic_camera), null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.vf_ds_camera), maxLines = 1)
            }
            FilledTonalButton(
                onClick = onImportPhotos,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.heightIn(min = 52.dp),
            ) {
                Icon(painterResource(R.drawable.ic_tab_image), null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.vf_ds_import), maxLines = 1)
            }
        }
    }
}

@Composable
private fun ScannerPageManager(
    state: DocumentScannerUiState,
    cb: DocumentScannerCallbacks,
) {
    val motion = MaterialTheme.motionScheme
    val thumbListState = rememberLazyListState()
    var fineTuningExpanded by remember { mutableStateOf(false) }
    var watermarkExpanded by remember { mutableStateOf(false) }

    LaunchedEffect(state.activePageIndex, state.thumbnails.size) {
        if (state.activePageIndex in state.thumbnails.indices) {
            thumbListState.animateScrollToItem(state.activePageIndex)
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val isWide = maxWidth >= 840.dp
        val bodyContent: @Composable () -> Unit = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                // Horizontal thumbnail strip with animated placement & selection morph
                LazyRow(
                    state = thumbListState,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    itemsIndexed(
                        items = state.thumbnails,
                        key = { _, item -> item.pageId },
                    ) { index, item ->
                        ScannerThumbnailTile(
                            item = item,
                            onClick = { cb.onSelectPage(index) },
                            modifier = Modifier.animateItem(
                                placementSpec = motion.defaultSpatialSpec(),
                            ),
                        )
                    }
                    item(key = "add_page_tile") {
                        ScannerAddPageTile(onClick = cb.onOpenCamera)
                    }
                }

                // Compact page operations strip (all >=48dp touch targets)
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    item {
                        ScannerOpButton(R.drawable.ic_arrow_back, stringResource(R.string.vf_ds_move_left_cd), state.canMoveLeft, cb.onMoveLeft)
                    }
                    item {
                        ScannerOpButton(R.drawable.ic_arrow_forward, stringResource(R.string.vf_ds_move_right_cd), state.canMoveRight, cb.onMoveRight)
                    }
                    item {
                        IconButton(
                            onClick = cb.onRotateLeft,
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_rotate),
                                contentDescription = stringResource(R.string.vf_ds_rotate_left_cd),
                                modifier = Modifier.graphicsLayer { scaleX = -1f },
                            )
                        }
                    }
                    item {
                        ScannerOpButton(R.drawable.ic_rotate, stringResource(R.string.vf_ds_rotate_cd), true, cb.onRotate)
                    }
                    item {
                        ScannerCropButton(state.isLoadingCrop, stringResource(R.string.vf_ds_crop_corners_cd), cb.onOpenCropEditor)
                    }
                    item {
                        if (state.isSplittingSpread) {
                            val status = stringResource(R.string.vf_ds_splitting)
                            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(22.dp).semantics { contentDescription = status },
                                    strokeWidth = 2.dp,
                                )
                            }
                        } else {
                            ScannerOpButton(
                                R.drawable.ic_split_spread,
                                stringResource(R.string.vf_ds_split_spread_cd),
                                true,
                                cb.onSplitSpread,
                            )
                        }
                    }
                    item {
                        ScannerOpButton(R.drawable.ic_reset, stringResource(R.string.vf_ds_reset_crop_cd), true, cb.onResetCrop)
                    }
                    item {
                        ScannerOpButton(R.drawable.ic_action_copy, stringResource(R.string.vf_ds_dup_cd), true, cb.onDuplicatePage)
                    }
                    item {
                        IconButton(
                            onClick = cb.onDeletePage,
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_action_clear),
                                contentDescription = stringResource(R.string.vf_ds_delete_cd),
                                tint = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }

                // Calm grouped Enhance & Filters surface (Proximity + Common Region)
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.padding(vertical = 14.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.vf_ds_filter_palette),
                                style = MaterialTheme.typography.titleSmallEmphasized,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                            if (state.pageCount > 1) {
                                TextButton(
                                    onClick = cb.onApplyLookToAll,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    modifier = Modifier.heightIn(min = 36.dp),
                                ) {
                                    Text(
                                        text = stringResource(R.string.vf_ds_apply_all),
                                        style = MaterialTheme.typography.labelLargeEmphasized,
                                    )
                                }
                            }
                        }
                        val filterListState = rememberLazyListState()
                        val selectedFilterIndex = ScannerFilterOption.entries.indexOf(state.filterOption)
                        LaunchedEffect(selectedFilterIndex, state.activePageIndex) {
                            if (selectedFilterIndex in ScannerFilterOption.entries.indices) {
                                filterListState.animateScrollToItem(selectedFilterIndex)
                            }
                        }
                        Box(modifier = Modifier.fillMaxWidth()) {
                            LazyRow(
                                state = filterListState,
                                contentPadding = PaddingValues(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                itemsIndexed(ScannerFilterOption.entries) { _, option ->
                                    FilterChip(
                                        selected = state.filterOption == option,
                                        onClick = { cb.onSelectFilter(option) },
                                        label = { Text(option.label, maxLines = 1) },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    )
                                }
                            }
                            val edgeColor = MaterialTheme.colorScheme.surfaceContainerLow
                            if (filterListState.canScrollBackward) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.CenterStart)
                                        .width(24.dp)
                                        .height(48.dp)
                                        .background(Brush.horizontalGradient(listOf(edgeColor, Color.Transparent))),
                                )
                            }
                            if (filterListState.canScrollForward) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.CenterEnd)
                                        .width(28.dp)
                                        .height(48.dp)
                                        .background(Brush.horizontalGradient(listOf(Color.Transparent, edgeColor))),
                                )
                            }
                        }
                        Column(
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                            modifier = Modifier.padding(horizontal = 16.dp),
                        ) {
                            FilterChip(
                                selected = state.generalUnblurApplied,
                                onClick = cb.onToggleGeneralUnblur,
                                label = {
                                    Text(
                                        text = stringResource(
                                            if (state.generalUnblurApplied) R.string.vf_ds_unblur_active
                                            else R.string.vf_ds_unblur,
                                        ),
                                        maxLines = 1,
                                    )
                                },
                                modifier = Modifier.heightIn(min = 48.dp),
                            )
                            Text(
                                text = stringResource(R.string.vf_ds_unblur_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                // Collapsible Fine Tuning (6 M3 Expressive Slider(state) controls)
                Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                    VfCollapsibleSection(
                        title = stringResource(R.string.vf_ds_fine_tuning),
                        summary = stringResource(R.string.vf_ds_fine_tuning_sum),
                        expanded = fineTuningExpanded,
                        onToggle = { fineTuningExpanded = !fineTuningExpanded },
                    ) {
                        FineTuningSliders(state = state, cb = cb)
                        Spacer(Modifier.height(8.dp))
                        // Secondary optional neural Deep Unblur relocated out of the main toolbar
                        Text(
                            text = stringResource(R.string.vf_ds_advanced_deblur_title),
                            style = MaterialTheme.typography.labelLargeEmphasized,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FilterChip(
                            selected = state.deepUnblurApplied,
                            enabled = !state.isDeepUnblurRunning,
                            onClick = cb.onToggleDeepUnblur,
                            leadingIcon = if (state.isDeepUnblurRunning) {
                                {
                                    CircularProgressIndicator(
                                        strokeWidth = 2.dp,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            } else null,
                            label = {
                                Text(
                                    text = stringResource(
                                        when {
                                            state.isDeepUnblurRunning -> R.string.vf_ds_deep_unblur_running
                                            state.deepUnblurApplied -> R.string.vf_ds_deep_unblur_active
                                            else -> R.string.vf_ds_deep_unblur
                                        },
                                    ),
                                    maxLines = 1,
                                )
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                        Text(
                            text = stringResource(R.string.vf_ds_deep_unblur_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                // Collapsible Watermark & Stamp
                Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                    VfCollapsibleSection(
                        title = stringResource(R.string.vf_ds_watermark),
                        summary = state.watermarkText.ifBlank { stringResource(R.string.vf_ds_watermark_sum) },
                        expanded = watermarkExpanded,
                        onToggle = { watermarkExpanded = !watermarkExpanded },
                    ) {
                        WatermarkControls(state = state, cb = cb)
                    }
                }

                Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                    TextButton(
                        onClick = cb.onResetAdjustments,
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Icon(painterResource(R.drawable.ic_reset), null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.vf_ds_reset_adj))
                    }
                }
            }
        }

        if (isWide) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(20.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 1160.dp)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                ScannerPreviewCard(
                    state = state,
                    cb = cb,
                    modifier = Modifier
                        .weight(1.15f)
                        .fillMaxSize(),
                )
                Column(
                    modifier = Modifier
                        .weight(0.95f)
                        .verticalScroll(rememberScrollState())
                        .padding(bottom = 16.dp),
                ) {
                    bodyContent()
                }
            }
        } else {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 720.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 16.dp),
            ) {
                val activeThumb = state.thumbnails.getOrNull(state.activePageIndex)?.cachedBitmap
                    ?.takeUnless { it.isRecycled }
                val activeAspect = if (activeThumb != null && activeThumb.width > 0 && activeThumb.height > 0) {
                    (activeThumb.width.toFloat() / activeThumb.height.toFloat()).coerceIn(0.75f, 1.85f)
                } else {
                    null
                }
                val previewModifier = if (activeAspect != null && activeAspect >= 1.15f) {
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .heightIn(min = 210.dp, max = 320.dp)
                        .aspectRatio(activeAspect, matchHeightConstraintsFirst = false)
                } else {
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .heightIn(min = 320.dp, max = 420.dp)
                }
                ScannerPreviewCard(
                    state = state,
                    cb = cb,
                    modifier = previewModifier,
                )
                bodyContent()
            }
        }
    }
}

@Composable
private fun ScannerPreviewCard(
    state: DocumentScannerUiState,
    cb: DocumentScannerCallbacks,
    modifier: Modifier = Modifier,
) {
    val motion = MaterialTheme.motionScheme
    val holdScale by animateFloatAsState(
        targetValue = if (state.showingBefore) 0.985f else 1f,
        animationSpec = motion.fastSpatialSpec(),
        label = "scanner_before_scale",
    )
    val pageCount = state.pageCount.coerceAtLeast(1)
    val initialPage = state.activePageIndex.coerceIn(0, pageCount - 1)
    val pagerState = rememberPagerState(initialPage = initialPage, pageCount = { pageCount })
    var zoomScale by remember { mutableFloatStateOf(1f) }
    var panOffset by remember { mutableStateOf(Offset.Zero) }
    var programmaticTarget by remember { mutableStateOf<Int?>(null) }

    // Keep pager aligned with external selection (thumbnail strip / move / add / delete)
    LaunchedEffect(state.activePageIndex, pageCount) {
        val target = state.activePageIndex.coerceIn(0, pageCount - 1)
        if (pagerState.currentPage != target) {
            programmaticTarget = target
            try {
                pagerState.animateScrollToPage(target)
            } finally {
                if (programmaticTarget == target) programmaticTarget = null
            }
        }
        zoomScale = 1f
        panOffset = Offset.Zero
    }

    // Only forward settled swipes back to the controller when no programmatic sync is in flight
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }
            .distinctUntilChanged()
            .collect { settled ->
                if (programmaticTarget != null) {
                    if (settled == programmaticTarget) programmaticTarget = null
                    return@collect
                }
                if (settled != state.activePageIndex && settled in 0 until state.pageCount) {
                    zoomScale = 1f
                    panOffset = Offset.Zero
                    cb.onSelectPage(settled)
                }
            }
    }

    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = holdScale
                scaleY = holdScale
            }
            .clip(RoundedCornerShape(24.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLowest),
    ) {
        val previewCd = stringResource(R.string.vf_ds_preview_cd)
        HorizontalPager(
            state = pagerState,
            userScrollEnabled = zoomScale <= 1.02f && !state.showingBefore,
            key = { idx -> state.thumbnails.getOrNull(idx)?.pageId ?: "page_$idx" },
            modifier = Modifier.fillMaxSize(),
        ) { pageIndex ->
            val isActive = pageIndex == state.activePageIndex
            if (isActive) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(state.activePageIndex) {
                            detectTapGestures(
                                onDoubleTap = {
                                    if (zoomScale > 1.05f) {
                                        zoomScale = 1f
                                        panOffset = Offset.Zero
                                    } else {
                                        zoomScale = 2.5f
                                    }
                                },
                            )
                        }
                        .pointerInput(state.activePageIndex, zoomScale > 1.02f) {
                            if (zoomScale > 1.02f) {
                                detectTransformGestures { _, pan, zoom, _ ->
                                    val nextZoom = (zoomScale * zoom).coerceIn(1f, 4f)
                                    val maxX = size.width * (nextZoom - 1f) * 0.5f
                                    val maxY = size.height * (nextZoom - 1f) * 0.5f
                                    zoomScale = nextZoom
                                    panOffset = if (nextZoom <= 1.02f) {
                                        Offset.Zero
                                    } else {
                                        Offset(
                                            (panOffset.x + pan.x).coerceIn(-maxX, maxX),
                                            (panOffset.y + pan.y).coerceIn(-maxY, maxY),
                                        )
                                    }
                                }
                            } else {
                                // Only intercept 2-finger pinch from 1x so single-finger swipe still drives HorizontalPager.
                                awaitEachGesture {
                                    awaitFirstDown(requireUnconsumed = false)
                                    do {
                                        val event = awaitPointerEvent()
                                        if (event.changes.count { it.pressed } >= 2) {
                                            val zoom = event.calculateZoom()
                                            if (zoom > 1.02f) {
                                                zoomScale = (zoomScale * zoom).coerceIn(1f, 4f)
                                                event.changes.forEach { it.consume() }
                                            }
                                        }
                                    } while (event.changes.any { it.pressed })
                                }
                            }
                        }
                        .graphicsLayer {
                            scaleX = zoomScale
                            scaleY = zoomScale
                            translationX = panOffset.x
                            translationY = panOffset.y
                        },
                ) {
                    AndroidView(
                        factory = { ctx ->
                            ImageView(ctx).apply {
                                scaleType = ImageView.ScaleType.FIT_CENTER
                                contentDescription = previewCd
                                cb.onPreviewImageReady(this)
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            } else {
                // Neighbor preview keeps swipe transitions instantaneous
                val thumbItem = state.thumbnails.getOrNull(pageIndex)
                val neighborBmp by produceState<Bitmap?>(
                    initialValue = thumbItem?.cachedBitmap,
                    thumbItem?.path,
                    thumbItem?.renderedVersion,
                    thumbItem?.cachedBitmap,
                ) {
                    val item = thumbItem
                    value = when {
                        item?.cachedBitmap != null && !item.cachedBitmap.isRecycled -> item.cachedBitmap
                        item?.path?.isNotBlank() == true -> withContext(Dispatchers.IO) {
                            ScannerThumbnailDecoder.decode(item.path)
                        }
                        else -> null
                    }
                }
                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                    val bmp = neighborBmp?.takeUnless { it.isRecycled }
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = stringResource(R.string.vf_ds_page_cd, pageIndex + 1),
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(24.dp))
                    }
                }
            }
        }

        // Reset zoom badge while zoomed in
        AnimatedVisibility(
            visible = zoomScale > 1.05f,
            enter = fadeIn(motion.fastEffectsSpec()) + scaleIn(animationSpec = motion.fastSpatialSpec()),
            exit = fadeOut(motion.fastEffectsSpec()) + scaleOut(animationSpec = motion.fastSpatialSpec()),
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(12.dp),
        ) {
            Surface(
                onClick = {
                    zoomScale = 1f
                    panOffset = Offset.Zero
                },
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f),
                contentColor = MaterialTheme.colorScheme.onSurface,
                shape = CircleShape,
            ) {
                Text(
                    text = stringResource(R.string.vf_ds_zoom_value, zoomScale),
                    style = MaterialTheme.typography.labelMediumEmphasized.copy(fontFeatureSettings = "tnum"),
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }

        // Hold-to-compare "Before" pill badge
        AnimatedVisibility(
            visible = state.showingBefore,
            enter = fadeIn(motion.fastEffectsSpec()) + scaleIn(animationSpec = motion.fastSpatialSpec()),
            exit = fadeOut(motion.fastEffectsSpec()) + scaleOut(animationSpec = motion.fastSpatialSpec()),
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(12.dp),
        ) {
            Surface(
                color = MaterialTheme.colorScheme.inverseSurface,
                contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                shape = CircleShape,
            ) {
                Text(
                    text = stringResource(R.string.vf_ds_before),
                    style = MaterialTheme.typography.labelMediumEmphasized,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }

        // Page indicator pill badge (plus rotation angle when rotated)
        if (state.pageIndicator.isNotBlank() || state.rotationDegrees != 0) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.92f),
                contentColor = MaterialTheme.colorScheme.onSurface,
                shape = CircleShape,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(12.dp),
            ) {
                val badgeText = when {
                    state.pageIndicator.isNotBlank() && state.rotationDegrees != 0 ->
                        "${state.pageIndicator} · ${stringResource(R.string.vf_ds_angle_deg, state.rotationDegrees)}"
                    state.rotationDegrees != 0 ->
                        stringResource(R.string.vf_ds_angle_deg, state.rotationDegrees)
                    else -> state.pageIndicator
                }
                Text(
                    text = badgeText,
                    style = MaterialTheme.typography.labelMediumEmphasized,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }

        // Press-and-hold pill to view original ("Before") only while held — a short tap never toggles.
        val holdLabel = stringResource(R.string.vf_ds_hold_before)
        Surface(
            color = if (state.showingBefore) {
                MaterialTheme.colorScheme.inverseSurface
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f)
            },
            contentColor = if (state.showingBefore) {
                MaterialTheme.colorScheme.inverseOnSurface
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            shape = CircleShape,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(8.dp)
                .heightIn(min = 48.dp)
                .clip(CircleShape)
                .pointerInput(Unit) {
                    detectTapGestures(
                        onPress = {
                            cb.onPreviewCompare(true)
                            try {
                                tryAwaitRelease()
                            } finally {
                                cb.onPreviewCompare(false)
                            }
                        },
                    )
                }
                .semantics {
                    contentDescription = holdLabel
                    customActions = listOf(
                        CustomAccessibilityAction(holdLabel) {
                            cb.onPreviewCompare(!state.showingBefore)
                            true
                        },
                    )
                },
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Text(
                    text = holdLabel,
                    style = MaterialTheme.typography.labelMediumEmphasized,
                )
            }
        }
    }
}

@Composable
private fun ScannerThumbnailTile(
    item: ScannerThumbnailUiItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val motion = MaterialTheme.motionScheme
    val interactionSource = remember { MutableInteractionSource() }
    val corner by animateDpAsState(
        targetValue = if (item.selected) 18.dp else 10.dp,
        animationSpec = motion.fastSpatialSpec(),
        label = "thumb_corner",
    )
    val borderWidth by animateDpAsState(
        targetValue = if (item.selected) 2.5.dp else 0.dp,
        animationSpec = motion.fastSpatialSpec(),
        label = "thumb_border",
    )
    val scale by animateFloatAsState(
        targetValue = if (item.selected) 1.04f else 1f,
        animationSpec = motion.defaultSpatialSpec(),
        label = "thumb_scale",
    )
    val decoded by produceState<Bitmap?>(initialValue = item.cachedBitmap, item.path, item.renderedVersion, item.cachedBitmap) {
        if (item.cachedBitmap != null && !item.cachedBitmap.isRecycled) {
            value = item.cachedBitmap
        } else if (!item.path.isNullOrBlank()) {
            value = withContext(Dispatchers.IO) { ScannerThumbnailDecoder.decode(item.path) }
        } else {
            value = null
        }
    }

    val shape = RoundedCornerShape(corner)
    val pageCd = stringResource(
        if (item.selected) R.string.vf_ds_page_selected_cd else R.string.vf_ds_page_cd,
        item.index + 1,
    )
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .width(64.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .vfPressScale(interactionSource)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .then(
                if (item.selected) Modifier.border(borderWidth, MaterialTheme.colorScheme.primary, shape)
                else Modifier,
            )
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
            )
            .semantics {
                role = Role.Button
                contentDescription = pageCd
            },
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth()
                .height(60.dp)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        ) {
            val bmp = decoded?.takeUnless { it.isRecycled }
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    painter = painterResource(R.drawable.ic_camera),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        Text(
            text = "${item.index + 1}",
            style = MaterialTheme.typography.labelSmallEmphasized,
            color = if (item.selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(vertical = 3.dp),
        )
    }
}

@Composable
private fun ScannerAddPageTile(onClick: () -> Unit) {
    val interactionSource = remember { MutableInteractionSource() }
    val scanAnotherCd = stringResource(R.string.vf_ds_scan_another_cd)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier
            .size(width = 64.dp, height = 82.dp)
            .vfPressScale(interactionSource)
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
            )
            .semantics {
                role = Role.Button
                contentDescription = scanAnotherCd
            },
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(34.dp)
                .background(MaterialTheme.colorScheme.primaryContainer, MaterialShapes.SoftBurst.toShape()),
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_camera),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(18.dp),
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = stringResource(R.string.vf_ds_add),
            style = MaterialTheme.typography.labelSmallEmphasized,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

@Composable
private fun ScannerCropButton(loading: Boolean, label: String, onClick: () -> Unit) {
    if (loading) {
        val status = stringResource(R.string.vf_ds_crop_loading)
        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(
                modifier = Modifier.size(22.dp).semantics { contentDescription = status },
                strokeWidth = 2.dp,
            )
        }
    } else {
        ScannerOpButton(R.drawable.ic_crop, label, true, onClick)
    }
}

@Composable
private fun ScannerOpButton(
    @DrawableRes iconRes: Int,
    description: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(48.dp),
    ) {
        Icon(painter = painterResource(iconRes), contentDescription = description)
    }
}

@Composable
private fun FineTuningSliders(
    state: DocumentScannerUiState,
    cb: DocumentScannerCallbacks,
) {
    val exp = rememberSliderState(value = state.exposureStops, trackRange = -2f..2f, steps = 39)
    val con = rememberSliderState(value = state.contrast, trackRange = 0.5f..2f, steps = 29)
    val sat = rememberSliderState(value = state.saturation, trackRange = 0f..2f, steps = 39)
    val wrm = rememberSliderState(value = state.warmth, trackRange = -1f..1f, steps = 19)
    val shp = rememberSliderState(value = state.sharpen, trackRange = 0f..2f, steps = 19)
    val den = rememberSliderState(value = state.denoise, trackRange = 0f..10f, steps = 9)

    LaunchedEffect(state.exposureStops, state.contrast, state.saturation, state.warmth, state.sharpen, state.denoise, state.activePageIndex) {
        exp.value = state.exposureStops
        con.value = state.contrast
        sat.value = state.saturation
        wrm.value = state.warmth
        shp.value = state.sharpen
        den.value = state.denoise
    }

    fun commit() = cb.onCommitAdjustments(exp.value, con.value, sat.value, wrm.value, shp.value, den.value)

    LabeledExpressiveSlider(stringResource(R.string.vf_ds_exposure), "%.1f EV".format(exp.value), exp, onFinished = ::commit)
    LabeledExpressiveSlider(stringResource(R.string.vf_ds_contrast), "%.2f×".format(con.value), con, onFinished = ::commit)
    LabeledExpressiveSlider(stringResource(R.string.vf_ds_saturation), "%.2f×".format(sat.value), sat, onFinished = ::commit)
    LabeledExpressiveSlider(stringResource(R.string.vf_ds_warmth), "%.1f".format(wrm.value), wrm, onFinished = ::commit)
    LabeledExpressiveSlider(stringResource(R.string.vf_ds_sharpness), "%.1f".format(shp.value), shp, onFinished = ::commit)
    LabeledExpressiveSlider(stringResource(R.string.vf_ds_denoise), "%.0f".format(den.value), den, onFinished = ::commit)
}

@Composable
private fun WatermarkControls(
    state: DocumentScannerUiState,
    cb: DocumentScannerCallbacks,
) {
    val sizeSlider = rememberSliderState(value = state.watermarkSize, trackRange = 12f..72f, steps = 29)
    val opacitySlider = rememberSliderState(value = state.watermarkOpacity, trackRange = 10f..100f, steps = 17)

    LaunchedEffect(state.watermarkSize, state.watermarkOpacity, state.activePageIndex) {
        sizeSlider.value = state.watermarkSize
        opacitySlider.value = state.watermarkOpacity
    }

    fun commit(text: String = state.watermarkText, pos: ScannerWmPosition = state.watermarkPosition) =
        cb.onCommitWatermark(text, pos, sizeSlider.value, opacitySlider.value)

    OutlinedTextField(
        value = state.watermarkText,
        onValueChange = cb.onWatermarkTextChange,
        label = { Text(stringResource(R.string.vf_is_watermark_text)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.Characters,
            imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onDone = { commit() }),
        modifier = Modifier.fillMaxWidth(),
    )

    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        val presets = listOf("CONFIDENTIAL", "COPY", "DRAFT", "DO NOT SHARE")
        itemsIndexed(presets) { _, label ->
            AssistChip(
                onClick = {
                    commit(text = label)
                },
                label = { Text(label, maxLines = 1) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
    }

    Text(
        text = "Position",
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        itemsIndexed(ScannerWmPosition.entries) { _, pos ->
            FilterChip(
                selected = state.watermarkPosition == pos,
                onClick = { commit(pos = pos) },
                label = { Text(pos.label, maxLines = 1) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
    }

    LabeledExpressiveSlider(stringResource(R.string.vf_is_size), "${sizeSlider.value.toInt()} pt", sizeSlider, onFinished = { commit() })
    LabeledExpressiveSlider(stringResource(R.string.vf_is_opacity), "${opacitySlider.value.toInt()}%", opacitySlider, onFinished = { commit() })
}

@Composable
private fun LabeledExpressiveSlider(
    label: String,
    valueText: String,
    sliderState: androidx.compose.material3.SliderState,
    onFinished: () -> Unit,
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = valueText,
                style = MaterialTheme.typography.labelSmallEmphasized.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.primary,
            )
        }
        val haptics = rememberVfSliderHaptics()
        Slider(
            state = sliderState,
            onValueChange = {
                sliderState.value = it
                haptics.onValueChanged(it, sliderState.trackRange, buckets = 20)
            },
            onValueChangeFinished = {
                haptics.reset()
                onFinished()
            },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
