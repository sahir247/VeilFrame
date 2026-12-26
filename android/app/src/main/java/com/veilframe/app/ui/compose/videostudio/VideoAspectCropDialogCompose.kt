@file:OptIn(ExperimentalLayoutApi::class)

package com.veilframe.app.ui.compose.videostudio

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.veilframe.app.R
import com.veilframe.app.ui.compose.components.VfExpressiveReveal
import com.veilframe.app.media.CropSpec
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private val VIDEO_ASPECT_CHOICES = listOf(
    "Original",
    "Smart Auto-Reframe",
    "9:16 (Reel / Shorts / TikTok)",
    "1:1 (Square Feed)",
    "16:9 (Landscape YouTube)",
    "4:3 (Standard)",
    "3:4 (Portrait)",
    "Custom Crop",
)

private val VIDEO_ROTATIONS = listOf(0, 90, 180, 270)

internal enum class CropDragHandle {
    NONE, MOVE,
    TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT,
    TOP, BOTTOM, LEFT, RIGHT,
}

/**
 * Pure geometry helper computing the largest centered [CropSpec] matching [targetDisplayRatio]
 * inside an upright frame of size `frameWidth × frameHeight`.
 */
internal fun centeredCropSpecForAspect(
    frameWidth: Int,
    frameHeight: Int,
    targetDisplayRatio: Float?,
): CropSpec {
    if (targetDisplayRatio == null || targetDisplayRatio <= 0f || frameWidth <= 0 || frameHeight <= 0) {
        return CropSpec.FULL
    }
    val frameRatio = frameWidth.toFloat() / frameHeight.toFloat()
    return when {
        abs(frameRatio - targetDisplayRatio) < 0.005f -> CropSpec.FULL
        frameRatio > targetDisplayRatio -> {
            val wFrac = (targetDisplayRatio / frameRatio).coerceIn(0.08f, 1f)
            val insetX = ((1f - wFrac) / 2f).coerceIn(0f, 0.46f)
            CropSpec(left = insetX, top = 0f, right = 1f - insetX, bottom = 1f)
        }
        else -> {
            val hFrac = (frameRatio / targetDisplayRatio).coerceIn(0.08f, 1f)
            val insetY = ((1f - hFrac) / 2f).coerceIn(0f, 0.46f)
            CropSpec(left = 0f, top = insetY, right = 1f, bottom = 1f - insetY)
        }
    }
}

private fun targetRatioForChoice(choice: String): Float? = when {
    choice.startsWith("9:16") -> 9f / 16f
    choice.startsWith("1:1") -> 1f
    choice.startsWith("16:9") -> 16f / 9f
    choice.startsWith("4:3") -> 4f / 3f
    choice.startsWith("3:4") -> 3f / 4f
    else -> null
}

/**
 * Updates [current] in normalized display-frame coordinates (`[0..1]`) for a drag delta `(dnx, dny)`.
 * Locks display aspect ratio when [lockedDisplayRatio] is non-null (`frameRatio = effW / effH`).
 */
internal fun applyNormalizedCropDrag(
    current: CropSpec,
    handle: CropDragHandle,
    dnx: Float,
    dny: Float,
    frameRatio: Float,
    lockedDisplayRatio: Float?,
    minFrac: Float = 0.08f,
): CropSpec {
    if (handle == CropDragHandle.NONE) return current
    if (handle == CropDragHandle.MOVE) {
        val w = current.widthFraction
        val h = current.heightFraction
        val nl = (current.left + dnx).coerceIn(0f, 1f - w)
        val nt = (current.top + dny).coerceIn(0f, 1f - h)
        return CropSpec(nl, nt, (nl + w).coerceAtMost(1f), (nt + h).coerceAtMost(1f))
    }

    // Ratio in normalized space: wNorm / hNorm = lockedDisplayRatio / frameRatio
    val normRatio = if (lockedDisplayRatio != null && lockedDisplayRatio > 0f && frameRatio > 0f) {
        lockedDisplayRatio / frameRatio
    } else null

    var l = current.left
    var t = current.top
    var r = current.right
    var b = current.bottom

    if (normRatio == null) {
        when (handle) {
            CropDragHandle.TOP_LEFT -> {
                l = (l + dnx).coerceIn(0f, r - minFrac)
                t = (t + dny).coerceIn(0f, b - minFrac)
            }
            CropDragHandle.TOP_RIGHT -> {
                r = (r + dnx).coerceIn(l + minFrac, 1f)
                t = (t + dny).coerceIn(0f, b - minFrac)
            }
            CropDragHandle.BOTTOM_LEFT -> {
                l = (l + dnx).coerceIn(0f, r - minFrac)
                b = (b + dny).coerceIn(t + minFrac, 1f)
            }
            CropDragHandle.BOTTOM_RIGHT -> {
                r = (r + dnx).coerceIn(l + minFrac, 1f)
                b = (b + dny).coerceIn(t + minFrac, 1f)
            }
            CropDragHandle.TOP -> t = (t + dny).coerceIn(0f, b - minFrac)
            CropDragHandle.BOTTOM -> b = (b + dny).coerceIn(t + minFrac, 1f)
            CropDragHandle.LEFT -> l = (l + dnx).coerceIn(0f, r - minFrac)
            CropDragHandle.RIGHT -> r = (r + dnx).coerceIn(l + minFrac, 1f)
            CropDragHandle.NONE, CropDragHandle.MOVE -> Unit
        }
        return CropSpec(l, t, r, b)
    }

    // Aspect-locked resize clamped strictly inside [0..1] without distorting ratio.
    fun fitFromAnchor(anchorX: Float, anchorY: Float, rawW: Float, signX: Int, signY: Int): CropSpec {
        val maxW = if (signX < 0) anchorX else 1f - anchorX
        val maxH = if (signY < 0) anchorY else 1f - anchorY
        val maxAllowedW = min(maxW, maxH * normRatio)
        val minAllowedW = max(minFrac, minFrac * normRatio)
        val w = rawW.coerceIn(min(minAllowedW, maxAllowedW), max(minAllowedW, maxAllowedW).coerceAtMost(maxAllowedW))
        val h = (w / normRatio).coerceIn(0.01f, maxH)
        val finalW = (h * normRatio).coerceIn(0.01f, maxW)
        val nl = if (signX < 0) anchorX - finalW else anchorX
        val nr = if (signX < 0) anchorX else anchorX + finalW
        val nt = if (signY < 0) anchorY - h else anchorY
        val nb = if (signY < 0) anchorY else anchorY + h
        return CropSpec(nl.coerceIn(0f, 0.99f), nt.coerceIn(0f, 0.99f), nr.coerceIn(nl + 0.01f, 1f), nb.coerceIn(nt + 0.01f, 1f))
    }

    return when (handle) {
        CropDragHandle.TOP_LEFT -> fitFromAnchor(r, b, r - (l + dnx), -1, -1)
        CropDragHandle.TOP_RIGHT -> fitFromAnchor(l, b, (r + dnx) - l, +1, -1)
        CropDragHandle.BOTTOM_LEFT -> fitFromAnchor(r, t, r - (l + dnx), -1, +1)
        CropDragHandle.BOTTOM_RIGHT -> fitFromAnchor(l, t, (r + dnx) - l, +1, +1)
        CropDragHandle.TOP -> {
            val midX = (l + r) / 2f
            val maxW = 2f * min(midX, 1f - midX)
            val h = (b - (t + dny)).coerceIn(minFrac, min(b, maxW / normRatio))
            val w = (h * normRatio).coerceIn(0.01f, maxW)
            CropSpec((midX - w / 2f).coerceIn(0f, 1f), (b - h).coerceIn(0f, 1f), (midX + w / 2f).coerceIn(0f, 1f), b)
        }
        CropDragHandle.BOTTOM -> {
            val midX = (l + r) / 2f
            val maxW = 2f * min(midX, 1f - midX)
            val h = ((b + dny) - t).coerceIn(minFrac, min(1f - t, maxW / normRatio))
            val w = (h * normRatio).coerceIn(0.01f, maxW)
            CropSpec((midX - w / 2f).coerceIn(0f, 1f), t, (midX + w / 2f).coerceIn(0f, 1f), (t + h).coerceIn(0f, 1f))
        }
        CropDragHandle.LEFT -> {
            val midY = (t + b) / 2f
            val maxH = 2f * min(midY, 1f - midY)
            val w = (r - (l + dnx)).coerceIn(minFrac, min(r, maxH * normRatio))
            val h = (w / normRatio).coerceIn(0.01f, maxH)
            CropSpec((r - w).coerceIn(0f, 1f), (midY - h / 2f).coerceIn(0f, 1f), r, (midY + h / 2f).coerceIn(0f, 1f))
        }
        CropDragHandle.RIGHT -> {
            val midY = (t + b) / 2f
            val maxH = 2f * min(midY, 1f - midY)
            val w = ((r + dnx) - l).coerceIn(minFrac, min(1f - l, maxH * normRatio))
            val h = (w / normRatio).coerceIn(0.01f, maxH)
            CropSpec(l, (midY - h / 2f).coerceIn(0f, 1f), (l + w).coerceIn(0f, 1f), (midY + h / 2f).coerceIn(0f, 1f))
        }
        CropDragHandle.NONE, CropDragHandle.MOVE -> current
    }
}

@Composable
internal fun VideoAspectDialogContent(
    previewBitmap: Bitmap?,
    srcWidth: Int,
    srcHeight: Int,
    initialAspect: String,
    initialCropSpec: CropSpec?,
    initialCustomCropPercent: Int,
    initialRotation: Int,
    initialFlipH: Boolean,
    initialFlipV: Boolean,
    onApply: (aspect: String, cropSpec: CropSpec?, rotation: Int, flipH: Boolean, flipV: Boolean) -> Unit,
    onClose: () -> Unit,
) {
    val safeSrcW = srcWidth.coerceAtLeast(16)
    val safeSrcH = srcHeight.coerceAtLeast(16)

    var aspect by remember {
        mutableStateOf(
            when {
                initialAspect.startsWith("Smart Auto-Reframe") -> "Smart Auto-Reframe"
                initialAspect in VIDEO_ASPECT_CHOICES -> initialAspect
                initialAspect.startsWith("4:3") -> "4:3 (Standard)"
                initialAspect.startsWith("3:4") -> "3:4 (Portrait)"
                else -> "Original"
            },
        )
    }
    var rotation by remember { mutableIntStateOf(initialRotation) }
    var flipH by remember { mutableStateOf(initialFlipH) }
    var flipV by remember { mutableStateOf(initialFlipV) }

    val effW = if (rotation == 90 || rotation == 270) safeSrcH else safeSrcW
    val effH = if (rotation == 90 || rotation == 270) safeSrcW else safeSrcH

    var cropSpec by remember {
        mutableStateOf(
            when {
                initialCropSpec != null -> initialCropSpec
                initialAspect == "Custom Crop" && initialCustomCropPercent > 0 ->
                    CropSpec.fromCustomCropPercent(initialCustomCropPercent)
                else -> centeredCropSpecForAspect(effW, effH, targetRatioForChoice(aspect))
            },
        )
    }

    val safeBmp = remember(previewBitmap) {
        previewBitmap?.takeUnless { it.isRecycled }?.asImageBitmap()
    }
    val outW = ((effW * cropSpec.widthFraction).roundToInt() / 2 * 2).coerceAtLeast(2)
    val outH = ((effH * cropSpec.heightFraction).roundToInt() / 2 * 2).coerceAtLeast(2)
    val wPct = (cropSpec.widthFraction * 100f).roundToInt()
    val hPct = (cropSpec.heightFraction * 100f).roundToInt()

    VideoDialogShell(
        title = stringResource(R.string.vf_vs_aspect_title),
        onClose = onClose,
        onReset = {
            aspect = "Original"
            rotation = 0
            flipH = false
            flipV = false
            cropSpec = CropSpec.FULL
        },
        onApply = {
            val resolvedCrop = when {
                aspect == "Smart Auto-Reframe" -> null
                cropSpec.isIdentity() -> null
                else -> cropSpec
            }
            onApply(aspect, resolvedCrop, rotation, flipH, flipV)
        },
    ) {
        VideoInteractiveCropPreview(
            imageBitmap = safeBmp,
            effWidth = effW,
            effHeight = effH,
            rotationDeg = rotation.toFloat(),
            flipH = flipH,
            flipV = flipV,
            cropSpec = cropSpec,
            lockedDisplayRatio = targetRatioForChoice(aspect),
            onCropChanged = { updated ->
                if (aspect == "Original" || aspect == "Smart Auto-Reframe") {
                    aspect = "Custom Crop"
                }
                cropSpec = updated
            },
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = if (cropSpec.isIdentity()) {
                    stringResource(R.string.vf_vs_full_frame_hint, effW, effH)
                } else {
                    "${outW}×${outH} (${wPct}% × ${hPct}%)"
                },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            VfExpressiveReveal(visible = !cropSpec.isIdentity()) {
                TextButton(
                    onClick = {
                        cropSpec = centeredCropSpecForAspect(effW, effH, targetRatioForChoice(aspect))
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.vf_vs_reset_crop))
                }
            }
        }

        Text(stringResource(R.string.vf_vs_aspect_ratio), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            VIDEO_ASPECT_CHOICES.forEach { choice ->
                FilterChip(
                    selected = aspect == choice,
                    onClick = {
                        aspect = choice
                        cropSpec = when (choice) {
                            "Custom Crop" -> cropSpec
                            "Original", "Smart Auto-Reframe" -> CropSpec.FULL
                            else -> centeredCropSpecForAspect(effW, effH, targetRatioForChoice(choice))
                        }
                    },
                    label = { Text(choice) },
                )
            }
        }

        Text(stringResource(R.string.vf_vs_rotation), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            VIDEO_ROTATIONS.forEach { deg ->
                FilterChip(
                    selected = rotation == deg,
                    onClick = {
                        if (rotation != deg) {
                            val wasQuarter = rotation == 90 || rotation == 270
                            val nowQuarter = deg == 90 || deg == 270
                            rotation = deg
                            if (wasQuarter != nowQuarter) {
                                val newW = if (nowQuarter) safeSrcH else safeSrcW
                                val newH = if (nowQuarter) safeSrcW else safeSrcH
                                cropSpec = centeredCropSpecForAspect(newW, newH, targetRatioForChoice(aspect))
                            }
                        }
                    },
                    label = { Text("${deg}°") },
                )
            }
        }
        Text(stringResource(R.string.vf_vs_mirror), style = MaterialTheme.typography.labelLarge)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            FilterChip(
                selected = flipH,
                onClick = { flipH = !flipH },
                label = { Text(stringResource(R.string.vf_common_flip_h)) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
            FilterChip(
                selected = flipV,
                onClick = { flipV = !flipV },
                label = { Text(stringResource(R.string.vf_common_flip_v)) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
    }
}

@Composable
private fun VideoInteractiveCropPreview(
    imageBitmap: androidx.compose.ui.graphics.ImageBitmap?,
    effWidth: Int,
    effHeight: Int,
    rotationDeg: Float,
    flipH: Boolean,
    flipV: Boolean,
    cropSpec: CropSpec,
    lockedDisplayRatio: Float?,
    onCropChanged: (CropSpec) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val touchRadiusPx = with(density) { 28.dp.toPx() }
    val cornerLenPx = with(density) { 18.dp.toPx() }
    val cornerStrokePx = with(density) { 3.5.dp.toPx() }
    val borderStrokePx = with(density) { 2.dp.toPx() }
    val gridStrokePx = with(density) { 1.dp.toPx() }
    val dotRadiusPx = with(density) { 5.dp.toPx() }
    val frameRatio = (effWidth.toFloat() / effHeight.toFloat()).coerceIn(0.25f, 4f)

    var latestCrop by remember { mutableStateOf(cropSpec) }
    latestCrop = cropSpec
    var latestRatio by remember { mutableStateOf(lockedDisplayRatio) }
    latestRatio = lockedDisplayRatio

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .height(236.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Color.Black),
        contentAlignment = Alignment.Center,
    ) {
        val boxW = constraints.maxWidth.toFloat()
        val boxH = constraints.maxHeight.toFloat()
        val boxRatio = if (boxH > 0f) boxW / boxH else 1f
        val drawW = if (frameRatio > boxRatio) boxW else boxH * frameRatio
        val drawH = if (frameRatio > boxRatio) boxW / frameRatio else boxH
        val imgLeft = (boxW - drawW) / 2f
        val imgTop = (boxH - drawH) / 2f

        val isQuarterTurn = abs(rotationDeg - 90f) < 1f || abs(rotationDeg - 270f) < 1f
        val rawW = if (isQuarterTurn) drawH else drawW
        val rawH = if (isQuarterTurn) drawW else drawH

        if (imageBitmap != null) {
            Image(
                bitmap = imageBitmap,
                contentDescription = stringResource(R.string.vf_vs_crop_preview_cd),
                contentScale = ContentScale.FillBounds,
                modifier = Modifier
                    .size(with(density) { rawW.toDp() }, with(density) { rawH.toDp() })
                    .graphicsLayer {
                        rotationZ = rotationDeg
                        scaleX = if (flipH) -1f else 1f
                        scaleY = if (flipV) -1f else 1f
                    },
            )
        } else {
            Text(
                text = stringResource(R.string.vf_common_preview_unavailable),
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.7f),
            )
        }

        val activeHandle = remember { mutableStateOf(CropDragHandle.NONE) }

        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(frameRatio, boxW, boxH) {
                    detectDragGestures(
                        onDragStart = { pos ->
                            val c = latestCrop
                            val l = imgLeft + c.left * drawW
                            val t = imgTop + c.top * drawH
                            val r = imgLeft + c.right * drawW
                            val b = imgTop + c.bottom * drawH
                            val midX = (l + r) / 2f
                            val midY = (t + b) / 2f
                            val handle = when {
                                abs(pos.x - l) <= touchRadiusPx && abs(pos.y - t) <= touchRadiusPx -> CropDragHandle.TOP_LEFT
                                abs(pos.x - r) <= touchRadiusPx && abs(pos.y - t) <= touchRadiusPx -> CropDragHandle.TOP_RIGHT
                                abs(pos.x - l) <= touchRadiusPx && abs(pos.y - b) <= touchRadiusPx -> CropDragHandle.BOTTOM_LEFT
                                abs(pos.x - r) <= touchRadiusPx && abs(pos.y - b) <= touchRadiusPx -> CropDragHandle.BOTTOM_RIGHT
                                abs(pos.x - midX) <= touchRadiusPx && abs(pos.y - t) <= touchRadiusPx -> CropDragHandle.TOP
                                abs(pos.x - midX) <= touchRadiusPx && abs(pos.y - b) <= touchRadiusPx -> CropDragHandle.BOTTOM
                                abs(pos.x - l) <= touchRadiusPx && abs(pos.y - midY) <= touchRadiusPx -> CropDragHandle.LEFT
                                abs(pos.x - r) <= touchRadiusPx && abs(pos.y - midY) <= touchRadiusPx -> CropDragHandle.RIGHT
                                pos.x in l..r && pos.y in t..b -> CropDragHandle.MOVE
                                else -> CropDragHandle.NONE
                            }
                            activeHandle.value = handle
                            if (handle != CropDragHandle.NONE) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                        },
                        onDragEnd = { activeHandle.value = CropDragHandle.NONE },
                        onDragCancel = { activeHandle.value = CropDragHandle.NONE },
                        onDrag = { change, dragAmount ->
                            val h = activeHandle.value
                            if (h != CropDragHandle.NONE && drawW > 1f && drawH > 1f) {
                                change.consume()
                                val updated = applyNormalizedCropDrag(
                                    current = latestCrop,
                                    handle = h,
                                    dnx = dragAmount.x / drawW,
                                    dny = dragAmount.y / drawH,
                                    frameRatio = frameRatio,
                                    lockedDisplayRatio = latestRatio,
                                )
                                latestCrop = updated
                                onCropChanged(updated)
                            }
                        },
                    )
                },
        ) {
            val l = imgLeft + cropSpec.left * drawW
            val t = imgTop + cropSpec.top * drawH
            val r = imgLeft + cropSpec.right * drawW
            val b = imgTop + cropSpec.bottom * drawH
            val cw = r - l
            val ch = b - t
            val dim = Color.Black.copy(alpha = 0.58f)

            // Dim outside crop rectangle
            drawRect(dim, topLeft = Offset(0f, 0f), size = Size(size.width, t))
            drawRect(dim, topLeft = Offset(0f, b), size = Size(size.width, (size.height - b).coerceAtLeast(0f)))
            drawRect(dim, topLeft = Offset(0f, t), size = Size(l, ch))
            drawRect(dim, topLeft = Offset(r, t), size = Size((size.width - r).coerceAtLeast(0f), ch))

            // 3x3 rule-of-thirds grid
            val gridColor = Color.White.copy(alpha = 0.38f)
            drawLine(gridColor, Offset(l + cw / 3f, t), Offset(l + cw / 3f, b), gridStrokePx)
            drawLine(gridColor, Offset(l + 2f * cw / 3f, t), Offset(l + 2f * cw / 3f, b), gridStrokePx)
            drawLine(gridColor, Offset(l, t + ch / 3f), Offset(r, t + ch / 3f), gridStrokePx)
            drawLine(gridColor, Offset(l, t + 2f * ch / 3f), Offset(r, t + 2f * ch / 3f), gridStrokePx)

            // Border
            drawRect(colors.primary, topLeft = Offset(l, t), size = Size(cw, ch), style = Stroke(borderStrokePx))

            // Corner L-brackets
            val len = min(cornerLenPx, min(cw, ch) * 0.35f)
            val white = Color.White
            drawLine(white, Offset(l, t), Offset(l + len, t), cornerStrokePx, StrokeCap.Round)
            drawLine(white, Offset(l, t), Offset(l, t + len), cornerStrokePx, StrokeCap.Round)
            drawLine(white, Offset(r - len, t), Offset(r, t), cornerStrokePx, StrokeCap.Round)
            drawLine(white, Offset(r, t), Offset(r, t + len), cornerStrokePx, StrokeCap.Round)
            drawLine(white, Offset(l, b - len), Offset(l, b), cornerStrokePx, StrokeCap.Round)
            drawLine(white, Offset(l, b), Offset(l + len, b), cornerStrokePx, StrokeCap.Round)
            drawLine(white, Offset(r - len, b), Offset(r, b), cornerStrokePx, StrokeCap.Round)
            drawLine(white, Offset(r, b - len), Offset(r, b), cornerStrokePx, StrokeCap.Round)

            // Edge grab dots
            val mx = (l + r) / 2f
            val my = (t + b) / 2f
            listOf(Offset(mx, t), Offset(mx, b), Offset(l, my), Offset(r, my)).forEach { pt ->
                drawCircle(white, dotRadiusPx, pt)
                drawCircle(colors.primary, dotRadiusPx, pt, style = Stroke(borderStrokePx))
            }
        }
    }
}
