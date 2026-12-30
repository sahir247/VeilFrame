@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.veilframe.app.ui.compose.scanner

import android.graphics.Bitmap
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.rememberSliderState
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.graphics.shapes.Morph
import com.veilframe.app.R
import com.veilframe.app.document.ScannerThumbnailDecoder
import com.veilframe.app.ui.compose.components.VfMorphShape
import com.veilframe.app.ui.compose.components.VfMorphingIconBadge
import com.veilframe.app.ui.compose.components.vfPressScale
import com.veilframe.app.ui.views.DocumentQuadOverlayView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Fullscreen CameraX document capture screen with modern M3 Expressive viewfinder chrome:
 * - Full-FOV 4:3 `FIT_CENTER` preview with themed L-bracket quad overlay and live Auto-Scan fill sweep
 * - Calm top scrim: Close, Auto-Scan pill, 4-state Flash mode cycle (`Off`/`Auto`/`On`/`Torch`), Flip
 * - Continuous zoom slider with floating tabular readout + clamped quick presets
 * - Bottom dock: Last-page thumbnail badge + Import, morphing shutter (long-press toggles Auto), Done pill
 */
@Composable
internal fun DocumentScannerCameraScreen(
    state: DocumentScannerUiState,
    cb: DocumentScannerCallbacks,
) {
    val motion = MaterialTheme.motionScheme
    val primaryArgb = MaterialTheme.colorScheme.primary.toArgb()
    val pending = state.shutterState.pending
    val steady = state.shutterState == ScannerShutterState.READY &&
        state.stabilizerState == ScannerTrackingState.STABLE
    val statusText = stringResource(
        when {
            state.shutterState == ScannerShutterState.SETTLING -> R.string.vf_ds_cam_settling
            state.shutterState == ScannerShutterState.CAPTURING -> R.string.vf_ds_cam_capturing
            state.shutterState == ScannerShutterState.ADDING_PAGE -> R.string.vf_ds_cam_adding_page
            state.shutterState == ScannerShutterState.RETRY -> R.string.vf_ds_cam_retry
            state.shutterState == ScannerShutterState.RETRY_LIGHT -> R.string.vf_ds_cam_retry_light
            state.autoScanEnabled && state.autoScanLatched -> R.string.vf_ds_cam_auto_latched
            state.autoScanEnabled && state.autoScanProgress > 0.01f -> R.string.vf_ds_cam_auto_holding
            state.autoScanEnabled && state.autoScanWaitingFocus -> R.string.vf_ds_cam_auto_focusing
            else -> state.stabilizerState.labelRes
        },
    )
    val lastThumb = state.thumbnails.lastOrNull()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        // 1. CameraX PreviewView (4:3 FIT_CENTER preserves full sensor FOV)
        AndroidView(
            factory = { ctx ->
                PreviewView(ctx).apply {
                    implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                    scaleType = PreviewView.ScaleType.FIT_CENTER
                    cb.onCameraPreviewReady(this)
                }
            },
            modifier = Modifier.fillMaxSize(),
        )

        // 2. Live themed L-bracket quad overlay with Auto-Scan progress sweep
        AndroidView(
            factory = { ctx ->
                DocumentQuadOverlayView(ctx).also { overlay ->
                    overlay.setThemeColors(primaryArgb)
                    cb.onQuadOverlayReady(overlay)
                }
            },
            update = { overlay ->
                overlay.setThemeColors(primaryArgb)
                overlay.setAutoScanState(
                    locked = steady || state.autoScanProgress > 0.01f,
                    progress = state.autoScanProgress,
                )
            },
            modifier = Modifier.fillMaxSize(),
        )

        // 3. Animated tap-to-focus ring
        state.focusRing?.let { event ->
            AnimatedFocusRing(event = event)
        }

        // 4. Soft top scrim + uncluttered controls bar
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(Color.Black.copy(alpha = 0.72f), Color.Transparent),
                    ),
                )
                .windowInsetsPadding(WindowInsets.statusBars)
                .padding(horizontal = 8.dp, vertical = 6.dp),
        ) {
            Box(
                modifier = Modifier.fillMaxWidth(),
            ) {
                IconButton(
                    onClick = cb.onCloseCamera,
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .size(48.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_close),
                        contentDescription = stringResource(R.string.vf_ds_cam_close_cd),
                        tint = Color.White,
                    )
                }

                // Dead-center Auto-Scan toggle pill
                val autoCd = stringResource(R.string.vf_ds_cam_auto_cd)
                Surface(
                    onClick = cb.onToggleAutoScan,
                    enabled = !pending,
                    color = if (state.autoScanEnabled) {
                        Color(0xFF22C55E)
                    } else {
                        Color.White.copy(alpha = 0.16f)
                    },
                    contentColor = if (state.autoScanEnabled) Color.Black else Color.White,
                    shape = CircleShape,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .heightIn(min = 40.dp)
                        .semantics {
                            contentDescription = autoCd
                            role = Role.Switch
                        },
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .background(
                                    if (state.autoScanEnabled) Color.Black else Color.White.copy(alpha = 0.72f),
                                    CircleShape,
                                ),
                        )
                        Text(
                            text = stringResource(
                                if (state.autoScanEnabled) R.string.vf_ds_cam_auto_on
                                else R.string.vf_ds_cam_auto_off,
                            ),
                            style = MaterialTheme.typography.labelLargeEmphasized,
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.align(Alignment.CenterEnd),
                ) {
                    // 4-state Flash mode cycle (Off / Auto / On / Torch)
                    val flashCd = stringResource(state.flashMode.labelRes)
                    IconButton(
                        onClick = cb.onCycleFlashMode,
                        enabled = !pending,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                painter = painterResource(
                                    when (state.flashMode) {
                                        ScannerFlashMode.OFF -> R.drawable.ic_flash_off
                                        else -> R.drawable.ic_flash_on
                                    },
                                ),
                                contentDescription = flashCd,
                                tint = when (state.flashMode) {
                                    ScannerFlashMode.OFF -> Color.White
                                    ScannerFlashMode.AUTO -> Color(0xFF93C5FD)
                                    ScannerFlashMode.ON, ScannerFlashMode.TORCH -> Color(0xFFFDE047)
                                },
                            )
                            if (state.flashMode == ScannerFlashMode.AUTO) {
                                Text(
                                    text = "A",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFF93C5FD),
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .offset(x = 6.dp, y = 4.dp),
                                )
                            } else if (state.flashMode == ScannerFlashMode.TORCH) {
                                Text(
                                    text = "T",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFFFDE047),
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .offset(x = 6.dp, y = 4.dp),
                                )
                            }
                        }
                    }

                    IconButton(
                        onClick = cb.onFlipCamera,
                        enabled = !pending,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_rotate),
                            contentDescription = stringResource(R.string.vf_ds_cam_flip_cd),
                            tint = Color.White,
                        )
                    }
                }
            }

            Spacer(Modifier.height(6.dp))

            // Floating stabilization status pill (solid scrim + non-overlapping text swap)
            Surface(
                color = if (steady || state.autoScanProgress > 0.01f) {
                    Color(0xE614532D)
                } else {
                    Color(0xCC111114)
                },
                contentColor = Color.White,
                shape = CircleShape,
                modifier = Modifier.animateContentSize(motion.fastSpatialSpec()),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    VfMorphingIconBadge(
                        iconRes = when {
                            pending -> R.drawable.ic_camera
                            state.shutterState == ScannerShutterState.RETRY_LIGHT -> R.drawable.ic_flash_on
                            state.shutterState.retry -> R.drawable.ic_focus_ring
                            steady || state.autoScanProgress > 0.01f -> R.drawable.ic_check_circle
                            state.stabilizerState == ScannerTrackingState.TRACKING -> R.drawable.ic_search
                            else -> R.drawable.ic_crop
                        },
                        active = steady || state.autoScanProgress > 0.01f,
                        size = 24.dp,
                        iconSize = 14.dp,
                        inactivePolygon = MaterialShapes.Circle,
                        activePolygon = MaterialShapes.Cookie9Sided,
                        activeContainerColor = Color(0xFF22C55E),
                        activeContentColor = Color.Black,
                        inactiveContainerColor = Color.White.copy(alpha = 0.16f),
                        inactiveContentColor = Color.White,
                        rotateOnActive = 15f,
                    )
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelLargeEmphasized,
                        color = Color.White,
                        maxLines = 1,
                        modifier = Modifier
                            .widthIn(min = 112.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
        }

        // 5. Soft bottom scrim: zoom slider + clamped presets + shutter dock
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.78f)),
                    ),
                )
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            if (state.maxZoomRatio > state.minZoomRatio + 0.05f) {
                ZoomControlStrip(
                    zoom = state.zoomRatio,
                    minZoom = state.minZoomRatio,
                    maxZoom = state.maxZoomRatio,
                    enabled = !pending,
                    onSetZoom = cb.onSetZoom,
                )
                Spacer(Modifier.height(10.dp))
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp),
            ) {
                // Left slot: Last captured thumbnail + Import button
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.width(108.dp),
                ) {
                    IconButton(
                        onClick = cb.onImportPhotos,
                        enabled = !pending,
                        modifier = Modifier
                            .size(48.dp)
                            .background(Color.White.copy(alpha = 0.14f), CircleShape),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_tab_image),
                            contentDescription = stringResource(R.string.vf_ds_import_cd),
                            tint = Color.White,
                        )
                    }
                    AnimatedVisibility(
                        visible = lastThumb != null && state.pageCount > 0,
                        enter = fadeIn(motion.fastEffectsSpec()) + scaleIn(animationSpec = motion.fastSpatialSpec()),
                        exit = fadeOut(motion.fastEffectsSpec()) + scaleOut(animationSpec = motion.fastSpatialSpec()),
                    ) {
                        if (lastThumb != null) {
                            LastPageThumbnailBadge(
                                item = lastThumb,
                                count = state.pageCount,
                                enabled = !pending,
                                onClick = cb.onCloseCamera,
                            )
                        }
                    }
                }

                // Center slot: Morphing Shutter with Auto-Scan rotating ring + progress arc
                MorphingShutterButton(
                    shutter = state.shutterState,
                    isStable = steady,
                    autoScanEnabled = state.autoScanEnabled,
                    autoScanProgress = state.autoScanProgress,
                    onClick = cb.onShutter,
                    onLongClick = cb.onToggleAutoScan,
                )

                // Right slot: Done pill
                Box(
                    contentAlignment = Alignment.CenterEnd,
                    modifier = Modifier.width(108.dp),
                ) {
                    val doneCd = pluralStringResource(R.plurals.vf_ds_cam_done_cd, state.pageCount, state.pageCount)
                    Surface(
                        onClick = cb.onCloseCamera,
                        enabled = !pending,
                        color = if (state.pageCount > 0) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.16f),
                        contentColor = if (state.pageCount > 0) MaterialTheme.colorScheme.onPrimary else Color.White,
                        shape = CircleShape,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .semantics {
                                contentDescription = doneCd
                                liveRegion = LiveRegionMode.Polite
                            },
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_done),
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            AnimatedContent(
                                targetState = state.pageCount,
                                transitionSpec = {
                                    (fadeIn(motion.fastEffectsSpec()) + scaleIn(animationSpec = motion.fastSpatialSpec())) togetherWith
                                        (fadeOut(motion.fastEffectsSpec()) + scaleOut(animationSpec = motion.fastSpatialSpec()))
                                },
                                label = "cam_done_count",
                            ) { count ->
                                Text(
                                    text = if (count > 0) "$count" else stringResource(R.string.vf_ds_cam_done),
                                    style = MaterialTheme.typography.labelLargeEmphasized.copy(fontFeatureSettings = "tnum"),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ZoomControlStrip(
    zoom: Float,
    minZoom: Float,
    maxZoom: Float,
    enabled: Boolean,
    onSetZoom: (Float) -> Unit,
) {
    val sliderMax = maxZoom.coerceAtMost(8f).coerceAtLeast(minZoom + 0.1f)
    val clampedZoom = zoom.coerceIn(minZoom, sliderMax)
    val presets = remember(minZoom, maxZoom) {
        buildList {
            if (minZoom < 0.85f) add(minZoom to "0.5×")
            add(1f.coerceIn(minZoom, maxZoom) to "1×")
            if (maxZoom >= 1.95f) add(2f.coerceIn(minZoom, maxZoom) to "2×")
        }.distinctBy { (it.first * 10f).roundToInt() }
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
        ) {
            Surface(
                color = Color(0xCC18181B),
                contentColor = Color.White,
                shape = CircleShape,
            ) {
                Text(
                    text = stringResource(R.string.vf_ds_zoom_value, zoom),
                    style = MaterialTheme.typography.labelMediumEmphasized.copy(fontFeatureSettings = "tnum"),
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
            val sliderState = rememberSliderState(value = clampedZoom, trackRange = minZoom..sliderMax)
            LaunchedEffect(clampedZoom) {
                if (abs(sliderState.value - clampedZoom) > 0.01f) {
                    sliderState.value = clampedZoom
                }
            }
            Slider(
                state = sliderState,
                onValueChange = {
                    sliderState.value = it
                    onSetZoom(it)
                },
                enabled = enabled,
                thumb = {
                    Box(
                        modifier = Modifier
                            .size(18.dp)
                            .background(Color.White, CircleShape)
                            .border(2.dp, Color(0xFF18181B), CircleShape),
                    )
                },
                track = { s ->
                    val fraction = ((s.value - minZoom) / (sliderMax - minZoom).coerceAtLeast(0.01f)).coerceIn(0f, 1f)
                    Box(
                        contentAlignment = Alignment.CenterStart,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(20.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .background(Color.White.copy(alpha = 0.28f), CircleShape),
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(fraction)
                                .height(4.dp)
                                .background(Color.White, CircleShape),
                        )
                    }
                },
                modifier = Modifier.weight(1f),
            )
        }

        if (presets.size > 1) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .background(Color(0xCC18181B), CircleShape)
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            ) {
                val activeIdx = presets.indices.minByOrNull { abs(presets[it].first - zoom) } ?: 0
                presets.forEachIndexed { idx, (ratio, label) ->
                    val shapes = when (idx) {
                        0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                        presets.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                    }
                    ToggleButton(
                        checked = activeIdx == idx,
                        enabled = enabled,
                        onCheckedChange = { onSetZoom(ratio) },
                        shapes = shapes,
                        colors = ToggleButtonDefaults.colors(
                            containerColor = Color.Transparent,
                            contentColor = Color.White.copy(alpha = 0.78f),
                            checkedContainerColor = Color.White,
                            checkedContentColor = Color(0xFF18181B),
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        modifier = Modifier.heightIn(min = 36.dp),
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMediumEmphasized.copy(fontFeatureSettings = "tnum"),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LastPageThumbnailBadge(
    item: ScannerThumbnailUiItem,
    count: Int,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val decoded by produceState<Bitmap?>(initialValue = item.cachedBitmap, item.path, item.renderedVersion, item.cachedBitmap) {
        if (item.cachedBitmap != null && !item.cachedBitmap.isRecycled) {
            value = item.cachedBitmap
        } else if (!item.path.isNullOrBlank()) {
            value = withContext(Dispatchers.IO) { ScannerThumbnailDecoder.decode(item.path) }
        } else {
            value = null
        }
    }
    val cd = stringResource(R.string.vf_ds_cam_last_page_cd)
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(RoundedCornerShape(12.dp))
            .border(1.5.dp, Color.White, RoundedCornerShape(12.dp))
            .background(Color(0xFF18181B))
            .clickable(enabled = enabled, onClick = onClick)
            .semantics { contentDescription = cd },
    ) {
        val bmp = decoded
        if (bmp != null && !bmp.isRecycled) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Surface(
            color = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            shape = CircleShape,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(2.dp),
        ) {
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
            )
        }
    }
}

@Composable
private fun MorphingShutterButton(
    shutter: ScannerShutterState,
    isStable: Boolean,
    autoScanEnabled: Boolean,
    autoScanProgress: Float,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val motion = MaterialTheme.motionScheme
    val haptics = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val morph = remember { Morph(MaterialShapes.Circle, MaterialShapes.Cookie9Sided) }
    val captureCd = stringResource(R.string.vf_ds_cam_capture_cd)
    val shapeProgress by animateFloatAsState(
        targetValue = if (isStable || autoScanProgress > 0.01f) 1f else 0f,
        animationSpec = motion.defaultSpatialSpec(),
        label = "shutter_morph",
    )
    val infinite = rememberInfiniteTransition(label = "auto_scan_ring")
    val ringRotation by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 4800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "ring_rot",
    )
    val dashEffect = remember { PathEffect.dashPathEffect(floatArrayOf(18f, 14f), 0f) }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(90.dp),
    ) {
        // Outer dashed ring when Auto-Scan is armed, plus crisp emerald sweep arc while counting down
        if (autoScanEnabled || autoScanProgress > 0.01f) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val strokePx = 3.dp.toPx()
                val inset = strokePx / 2f
                val arcSize = Size(size.width - strokePx, size.height - strokePx)
                if (autoScanEnabled) {
                    rotate(degrees = ringRotation) {
                        drawCircle(
                            color = Color.White.copy(alpha = 0.55f),
                            radius = arcSize.minDimension / 2f,
                            style = Stroke(width = strokePx, pathEffect = dashEffect),
                        )
                    }
                }
                if (autoScanProgress > 0.01f) {
                    drawArc(
                        color = Color(0xFF22C55E),
                        startAngle = -90f,
                        sweepAngle = 360f * autoScanProgress.coerceIn(0f, 1f),
                        useCenter = false,
                        topLeft = Offset(inset, inset),
                        size = arcSize,
                        style = Stroke(width = strokePx + 1.5.dp.toPx(), cap = StrokeCap.Round),
                    )
                }
            }
        }

        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(72.dp)
                .alpha(if (shutter == ScannerShutterState.UNBOUND) 0.45f else 1f)
                .vfPressScale(interactionSource, pressedScale = 0.88f)
                .background(
                    if (autoScanProgress > 0.01f) Color(0xFFDCFCE7) else Color.White,
                    VfMorphShape(morph, shapeProgress),
                )
                .combinedClickable(
                    enabled = shutter.canCapture,
                    interactionSource = interactionSource,
                    indication = null,
                    onClick = onClick,
                    onLongClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        onLongClick()
                    },
                )
                .semantics {
                    role = Role.Button
                    contentDescription = captureCd
                },
        ) {
            if (shutter.pending) {
                CircularProgressIndicator(
                    modifier = Modifier.size(52.dp).clearAndSetSemantics { },
                    color = Color(0xFF18181B),
                    trackColor = Color.Black.copy(alpha = 0.12f),
                    strokeWidth = 3.dp,
                )
            }
            Icon(
                painter = painterResource(R.drawable.ic_camera),
                contentDescription = null,
                tint = Color(0xFF18181B),
                modifier = Modifier.size(28.dp),
            )
        }
    }
}

@Composable
private fun AnimatedFocusRing(event: FocusRingEvent) {
    val motion = MaterialTheme.motionScheme
    val scale = remember(event.id) { Animatable(1.38f) }
    val alpha = remember(event.id) { Animatable(1f) }
    val ringHalfPx = with(LocalDensity.current) { 32.dp.roundToPx() }

    LaunchedEffect(event.id) {
        scale.animateTo(1f, animationSpec = motion.fastSpatialSpec())
        alpha.animateTo(0f, animationSpec = motion.slowEffectsSpec())
    }

    Icon(
        painter = painterResource(R.drawable.ic_focus_ring),
        contentDescription = null,
        tint = Color.White,
        modifier = Modifier
            .offset { IntOffset(event.xPx.roundToInt() - ringHalfPx, event.yPx.roundToInt() - ringHalfPx) }
            .size(64.dp)
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
                this.alpha = alpha.value
            },
    )
}
