@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.veilframe.app.ui.compose.scanner

import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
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
import com.veilframe.app.R
import com.veilframe.app.ui.compose.components.VfMorphShape
import com.veilframe.app.ui.compose.components.VfMorphingIconBadge
import com.veilframe.app.ui.compose.components.vfPressScale
import com.veilframe.app.ui.views.DocumentQuadOverlayView
import androidx.graphics.shapes.Morph
import kotlin.math.roundToInt

/**
 * Fullscreen CameraX document capture screen wrapped in M3 Expressive chrome:
 * - Preserves FairScan 4:3 `FIT_CENTER` full-FOV framing via `PreviewView` in `AndroidView`
 * - Morphing stabilization status badge + animated focus ring
 * - Connected `ToggleButton` zoom presets (`0.5×` / `1×` / `2×`)
 * - Morphing shutter button (`Circle` ↔ `Cookie9Sided` on press) + animated page counter
 */
@Composable
internal fun DocumentScannerCameraScreen(
    state: DocumentScannerUiState,
    cb: DocumentScannerCallbacks,
) {
    val motion = MaterialTheme.motionScheme
    val pending = state.shutterState.pending
    val steady = state.shutterState == ScannerShutterState.READY &&
        state.stabilizerState == ScannerTrackingState.STABLE
    val status = stringResource(
        when (state.shutterState) {
            ScannerShutterState.SETTLING -> R.string.vf_ds_cam_settling
            ScannerShutterState.CAPTURING -> R.string.vf_ds_cam_capturing
            ScannerShutterState.ADDING_PAGE -> R.string.vf_ds_cam_adding_page
            ScannerShutterState.RETRY -> R.string.vf_ds_cam_retry
            ScannerShutterState.RETRY_LIGHT -> R.string.vf_ds_cam_retry_light
            else -> state.stabilizerState.labelRes
        }
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        // CameraX PreviewView (4:3 FIT_CENTER matches FairScan full-FOV framing)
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

        // Live detected quad overlay
        AndroidView(
            factory = { ctx ->
                DocumentQuadOverlayView(ctx).also(cb.onQuadOverlayReady)
            },
            modifier = Modifier.fillMaxSize(),
        )

        // Animated tap-to-focus ring
        state.focusRing?.let { event ->
            AnimatedFocusRing(event = event)
        }

        // Top overlay bar
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .background(Color.Black.copy(alpha = 0.48f))
                .padding(horizontal = 8.dp, vertical = 10.dp),
        ) {
            IconButton(onClick = cb.onCloseCamera, modifier = Modifier.size(48.dp)) {
                Icon(
                    painter = painterResource(R.drawable.ic_close),
                    contentDescription = stringResource(R.string.vf_ds_cam_close_cd),
                    tint = Color.White,
                )
            }
            Spacer(Modifier.width(4.dp))
            VfMorphingIconBadge(
                iconRes = when {
                    pending -> R.drawable.ic_camera
                    state.shutterState == ScannerShutterState.RETRY_LIGHT -> R.drawable.ic_flash_on
                    state.shutterState.retry -> R.drawable.ic_focus_ring
                    steady -> R.drawable.ic_check_circle
                    state.stabilizerState == ScannerTrackingState.TRACKING -> R.drawable.ic_search
                    else -> R.drawable.ic_crop
                },
                active = steady,
                size = 30.dp,
                iconSize = 16.dp,
                inactivePolygon = MaterialShapes.Circle,
                activePolygon = MaterialShapes.Cookie9Sided,
                activeContainerColor = Color(0xFF22C55E),
                activeContentColor = Color.Black,
                inactiveContainerColor = Color.White.copy(alpha = 0.16f),
                inactiveContentColor = Color.White,
                rotateOnActive = 15f,
            )
            Spacer(Modifier.width(8.dp))
            AnimatedContent(
                targetState = status,
                transitionSpec = {
                    fadeIn(motion.fastEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec())
                },
                modifier = Modifier
                    .weight(1f)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                label = "cam_status_text",
            ) { text ->
                Text(
                    text = text,
                    style = MaterialTheme.typography.labelLargeEmphasized,
                    color = Color.White,
                )
            }
            IconButton(onClick = cb.onFlipCamera, enabled = !pending, modifier = Modifier.size(48.dp)) {
                Icon(
                    painter = painterResource(R.drawable.ic_rotate),
                    contentDescription = stringResource(R.string.vf_ds_cam_flip_cd),
                    tint = Color.White,
                )
            }
            IconButton(onClick = cb.onToggleFlash, enabled = !pending, modifier = Modifier.size(48.dp)) {
                Icon(
                    painter = painterResource(if (state.isFlashOn) R.drawable.ic_flash_on else R.drawable.ic_flash_off),
                    contentDescription = stringResource(if (state.isFlashOn) R.string.vf_ds_cam_flash_off_cd else R.string.vf_ds_cam_flash_on_cd),
                    tint = if (state.isFlashOn) Color(0xFFFDE047) else Color.White,
                )
            }
        }

        // Connected zoom preset pills
        Row(
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 122.dp)
                .background(Color(0xCC18181B), CircleShape)
                .padding(horizontal = 6.dp, vertical = 4.dp),
        ) {
            val presets = listOf(0.5f to "0.5×", 1.0f to "1×", 2.0f to "2×")
            val activeIdx = when {
                state.zoomRatio < 0.8f -> 0
                state.zoomRatio > 1.5f -> 2
                else -> 1
            }
            presets.forEachIndexed { idx, (ratio, label) ->
                val shapes = when (idx) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    presets.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                }
                ToggleButton(
                    checked = activeIdx == idx,
                    enabled = !pending,
                    onCheckedChange = { cb.onSetZoom(ratio) },
                    shapes = shapes,
                    colors = ToggleButtonDefaults.colors(
                        containerColor = Color.Transparent,
                        contentColor = Color.White.copy(alpha = 0.78f),
                        checkedContainerColor = Color.White,
                        checkedContentColor = Color(0xFF18181B),
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMediumEmphasized.copy(fontFeatureSettings = "tnum"),
                    )
                }
            }
        }

        // Bottom camera action bar
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .background(Color.Black.copy(alpha = 0.6f))
                .padding(horizontal = 24.dp, vertical = 20.dp),
        ) {
            IconButton(onClick = cb.onImportPhotos, enabled = !pending, modifier = Modifier.size(48.dp)) {
                Icon(
                    painter = painterResource(R.drawable.ic_tab_image),
                    contentDescription = stringResource(R.string.vf_ds_import_cd),
                    tint = Color.White,
                )
            }

            MorphingShutterButton(
                shutter = state.shutterState,
                isStable = steady,
                onClick = cb.onShutter,
            )

            val doneCd = pluralStringResource(R.plurals.vf_ds_cam_done_cd, state.pageCount, state.pageCount)
            Surface(
                onClick = cb.onCloseCamera,
                // Closing via Done must never discard a still that has not reached the session.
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

@Composable
private fun MorphingShutterButton(
    shutter: ScannerShutterState,
    isStable: Boolean,
    onClick: () -> Unit,
) {
    val motion = MaterialTheme.motionScheme
    val interactionSource = remember { MutableInteractionSource() }
    val morph = remember { Morph(MaterialShapes.Circle, MaterialShapes.Cookie9Sided) }
    val captureCd = stringResource(R.string.vf_ds_cam_capture_cd)
    val shapeProgress by animateFloatAsState(
        targetValue = if (isStable) 1f else 0f,
        animationSpec = motion.defaultSpatialSpec(),
        label = "shutter_morph",
    )
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(76.dp)
            .alpha(if (shutter == ScannerShutterState.UNBOUND) 0.45f else 1f)
            .vfPressScale(interactionSource, pressedScale = 0.88f)
            .background(Color.White, VfMorphShape(morph, shapeProgress))
            .clickable(
                enabled = shutter.canCapture,
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
            )
            .semantics {
                role = Role.Button
                contentDescription = captureCd
            },
    ) {
        // Keep one animation running through metering, shutter and page handoff.
        // The live status above already announces each phase to accessibility services.
        if (shutter.pending) {
            CircularProgressIndicator(
                modifier = Modifier.size(54.dp).clearAndSetSemantics { },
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
