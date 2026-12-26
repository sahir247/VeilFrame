@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)

package com.veilframe.app.ui.compose.imagestudio

import android.graphics.Bitmap
import android.graphics.RectF
import android.widget.ImageView
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.veilframe.app.R
import com.veilframe.app.ui.compose.components.VfExpressiveReveal
import com.veilframe.app.ui.compose.components.rememberVfSliderHaptics
import com.veilframe.app.media.CropOverlayView
import kotlin.math.abs

private val CROP_ASPECTS = listOf("Free", "1:1", "Passport (600×600)", "4:3", "3:4", "16:9", "9:16")

@Composable
internal fun ImageDialogShell(
    title: String,
    onClose: () -> Unit,
    onReset: (() -> Unit)? = null,
    resetLabel: String = stringResource(R.string.vf_common_reset),
    applyLabel: String = stringResource(R.string.vf_common_apply),
    onApply: () -> Unit,
    content: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        color = colors.surfaceContainer,
        shape = RoundedCornerShape(28.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 20.dp),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLargeEmphasized,
                    color = colors.onSurface,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onClose, modifier = Modifier.size(48.dp)) {
                    Icon(painterResource(R.drawable.ic_close), contentDescription = stringResource(R.string.vf_common_close_named, title))
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                content()
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (onReset != null) {
                    TextButton(onClick = onReset, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(resetLabel)
                    }
                }
                Spacer(Modifier.weight(1f))
                OutlinedButton(
                    onClick = onClose,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.vf_common_cancel))
                }
                Button(
                    onClick = onApply,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(applyLabel)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ImageCropDialogContent(
    sourceBitmap: Bitmap?,
    initialAspect: String,
    initialRect: RectF?,
    onApply: (RectF, String) -> Unit,
    onClose: () -> Unit,
) {
    var aspect by remember { mutableStateOf(initialAspect) }
    var overlayRef by remember { mutableStateOf<CropOverlayView?>(null) }

    ImageDialogShell(
        title = stringResource(R.string.vf_is_crop_title),
        onClose = onClose,
        onReset = {
            aspect = "Free"
            overlayRef?.setCropAspect("Free")
        },
        onApply = {
            val rect = overlayRef?.getCropNormalized() ?: RectF(0f, 0f, 1f, 1f)
            onApply(rect, aspect)
        },
    ) {
        Text(
            text = stringResource(R.string.vf_is_crop_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 200.dp, max = 300.dp)
                .aspectRatio(4f / 3f, matchHeightConstraintsFirst = false),
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                if (sourceBitmap != null && !sourceBitmap.isRecycled) {
                    Image(
                        bitmap = sourceBitmap.asImageBitmap(),
                        contentDescription = stringResource(R.string.vf_is_crop_preview_cd),
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                    AndroidView(
                        factory = { ctx ->
                            CropOverlayView(ctx).apply {
                                overlayRef = this
                                setImageDimensions(sourceBitmap.width, sourceBitmap.height, initialRect)
                                setCropAspect(aspect)
                            }
                        },
                        update = { view ->
                            overlayRef = view
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            CROP_ASPECTS.forEach { preset ->
                FilterChip(
                    selected = aspect == preset,
                    onClick = {
                        aspect = preset
                        overlayRef?.setCropAspect(preset)
                    },
                    label = { Text(preset, maxLines = 1) },
                )
            }
        }
    }
}

@Composable
internal fun ImageResizeDialogContent(
    previewBitmap: Bitmap?,
    origW: Int,
    origH: Int,
    initialScale: Int,
    initialW: Int,
    initialH: Int,
    initialKeepAspect: Boolean,
    onDraftChanged: (scale: Int, w: Int, h: Int) -> Unit,
    onApply: (scale: Int, w: Int, h: Int, keepAspect: Boolean) -> Unit,
    onClose: () -> Unit,
) {
    val origAspect = remember(origW, origH) { origW.toDouble() / origH.coerceAtLeast(1).toDouble() }
    var scale by remember { mutableIntStateOf(initialScale.coerceIn(10, 200)) }
    var widthText by remember { mutableStateOf(initialW.toString()) }
    var heightText by remember { mutableStateOf(initialH.toString()) }
    var keepAspect by remember { mutableStateOf(initialKeepAspect) }

    val sliderState = remember {
        SliderState(value = scale.toFloat(), steps = 189, trackRange = 10f..200f)
    }

    LaunchedEffect(scale) {
        if (abs(sliderState.value - scale) > 0.5f) {
            sliderState.value = scale.toFloat()
        }
        val w = widthText.toIntOrNull()?.coerceIn(16, 16384) ?: origW
        val h = heightText.toIntOrNull()?.coerceIn(16, 16384) ?: origH
        onDraftChanged(scale, w, h)
    }

    ImageDialogShell(
        title = stringResource(R.string.vf_is_resize_title),
        onClose = onClose,
        onReset = {
            scale = 100
            widthText = origW.toString()
            heightText = origH.toString()
            keepAspect = true
            onDraftChanged(100, origW, origH)
        },
        onApply = {
            val w = widthText.toIntOrNull()?.coerceIn(16, 16384) ?: origW
            val h = heightText.toIntOrNull()?.coerceIn(16, 16384) ?: origH
            onApply(scale, w, h, keepAspect)
        },
    ) {
        VfExpressiveReveal(visible = previewBitmap != null && !previewBitmap.isRecycled) {
            if (previewBitmap != null && !previewBitmap.isRecycled) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp, max = 200.dp),
                ) {
                    Image(
                        bitmap = previewBitmap.asImageBitmap(),
                        contentDescription = stringResource(R.string.vf_is_resize_preview_cd),
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        Text(
            text = "${widthText.ifBlank { origW.toString() }} × ${heightText.ifBlank { origH.toString() }} px ($scale%)",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
        val scaleHaptics = rememberVfSliderHaptics()
        Slider(
            state = sliderState,
            onValueChange = { next ->
                sliderState.value = next
                scaleHaptics.onValueChanged(next, 10f..200f, buckets = 19)
                scale = next.toInt().coerceIn(10, 200)
                val nw = ((origW * scale) / 100).coerceIn(16, 16384)
                val nh = ((origH * scale) / 100).coerceIn(16, 16384)
                widthText = nw.toString()
                heightText = nh.toString()
            },
            onValueChangeFinished = { scaleHaptics.reset() },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedTextField(
                value = widthText,
                onValueChange = { raw ->
                    widthText = raw.filter { it.isDigit() }
                    val w = widthText.toIntOrNull()
                    if (w != null && w in 16..16384) {
                        val nh = if (keepAspect) (w / origAspect).toInt().coerceIn(16, 16384) else (heightText.toIntOrNull() ?: origH)
                        if (keepAspect) heightText = nh.toString()
                        scale = ((w.toDouble() / origW.coerceAtLeast(1)) * 100).toInt().coerceIn(10, 200)
                    }
                },
                label = { Text(stringResource(R.string.vf_is_width_px)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = heightText,
                onValueChange = { raw ->
                    heightText = raw.filter { it.isDigit() }
                    val h = heightText.toIntOrNull()
                    if (h != null && h in 16..16384) {
                        val nw = if (keepAspect) (h * origAspect).toInt().coerceIn(16, 16384) else (widthText.toIntOrNull() ?: origW)
                        if (keepAspect) widthText = nw.toString()
                        scale = ((h.toDouble() / origH.coerceAtLeast(1)) * 100).toInt().coerceIn(10, 200)
                    }
                },
                label = { Text(stringResource(R.string.vf_is_height_px)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Checkbox(checked = keepAspect, onCheckedChange = { keepAspect = it })
            Text(stringResource(R.string.vf_is_keep_aspect), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
internal fun ImageRotateDialogContent(
    previewBitmap: Bitmap?,
    initialAngle: Float,
    initialFlipH: Boolean,
    initialFlipV: Boolean,
    onDraftChanged: (angle: Float, flipH: Boolean, flipV: Boolean) -> Unit,
    onApply: (angle: Float, flipH: Boolean, flipV: Boolean) -> Unit,
    onClose: () -> Unit,
) {
    var angle by remember { mutableFloatStateOf(initialAngle.coerceIn(-180f, 180f)) }
    var flipH by remember { mutableStateOf(initialFlipH) }
    var flipV by remember { mutableStateOf(initialFlipV) }
    val sliderState = remember { SliderState(value = angle, trackRange = -180f..180f) }

    LaunchedEffect(angle, flipH, flipV) {
        if (abs(sliderState.value - angle) > 0.5f) {
            sliderState.value = angle
        }
        onDraftChanged(angle, flipH, flipV)
    }

    ImageDialogShell(
        title = stringResource(R.string.vf_is_rotate_title),
        onClose = onClose,
        onReset = {
            angle = 0f
            flipH = false
            flipV = false
        },
        onApply = { onApply(angle, flipH, flipV) },
    ) {
        VfExpressiveReveal(visible = previewBitmap != null && !previewBitmap.isRecycled) {
            if (previewBitmap != null && !previewBitmap.isRecycled) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 230.dp),
                ) {
                    Image(
                        bitmap = previewBitmap.asImageBitmap(),
                        contentDescription = stringResource(R.string.vf_is_rotate_preview_cd),
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(
                onClick = {
                    var a = angle - 90f
                    if (a < -180f) a += 360f
                    angle = a
                },
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
            ) { Text("-90°") }
            FilledTonalButton(
                onClick = {
                    var a = angle + 90f
                    if (a > 180f) a -= 360f
                    angle = a
                },
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
            ) { Text("+90°") }
        }
        Row(modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.vf_is_angle), style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
            Text("${angle.toInt()}°", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
        val angleHaptics = rememberVfSliderHaptics()
        Slider(
            state = sliderState,
            onValueChange = {
                sliderState.value = it
                angleHaptics.onValueChanged(it, sliderState.trackRange, buckets = 24)
                angle = it
            },
            onValueChangeFinished = { angleHaptics.reset() },
            modifier = Modifier.fillMaxWidth(),
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            FilterChip(
                selected = flipH,
                onClick = { flipH = !flipH },
                label = { Text(stringResource(if (flipH) R.string.vf_is_flip_h_on else R.string.vf_common_flip_h)) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
            FilterChip(
                selected = flipV,
                onClick = { flipV = !flipV },
                label = { Text(stringResource(if (flipV) R.string.vf_is_flip_v_on else R.string.vf_common_flip_v)) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
    }
}
