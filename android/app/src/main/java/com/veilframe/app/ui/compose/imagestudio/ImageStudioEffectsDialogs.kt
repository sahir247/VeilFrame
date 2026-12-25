@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.veilframe.app.ui.compose.imagestudio

import android.graphics.Bitmap
import androidx.core.graphics.toColorInt
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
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
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.veilframe.app.R
import com.veilframe.app.ui.compose.components.VfExpressiveReveal
import com.veilframe.app.ui.compose.components.rememberVfSliderHaptics
import com.veilframe.app.media.ImageBlurScope
import com.veilframe.app.media.ImageBlurType
import com.veilframe.app.media.preview.VideoColorFilterHelper
import com.veilframe.app.ui.views.BlurBrushCanvasView
import kotlin.math.abs

private val BG_MODES = listOf("Transparent", "Black", "White", "Blurred Fill")
private val WM_QUICK_TEXTS = listOf("CONFIDENTIAL", "DRAFT", "COPY", "DO NOT SHARE")
private val WM_POSITIONS = listOf(
    "top-left", "top-center", "top-right",
    "center-left", "center", "center-right",
    "bottom-left", "bottom-center", "bottom-right",
)
private val WM_FONTS = listOf(
    "Sans-Serif", "Bold", "Light", "Condensed",
    "Serif", "Serif Bold", "Serif Italic",
    "Monospace", "Mono Bold", "Cursive", "Casual", "Heavy Black",
)
private val WM_COLORS = listOf(
    "#FFFFFF", "#000000", "#EF4444", "#EAB308",
    "#3B82F6", "#10B981", "#06B6D4", "#D946EF",
    "#F97316", "#F59E0B", "#059669", "#14B8A6",
    "#8B5CF6", "#EC4899", "#F43F5E", "#64748B",
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ImageColorFilterDialogContent(
    previewBitmap: Bitmap?,
    initialFilter: String,
    initialBgType: String,
    onDraftChanged: (filter: String, bgType: String) -> Unit,
    onApply: (filter: String, bgType: String) -> Unit,
    onClose: () -> Unit,
) {
    var filter by remember { mutableStateOf(initialFilter) }
    var bgType by remember { mutableStateOf(initialBgType) }

    LaunchedEffect(filter, bgType) { onDraftChanged(filter, bgType) }

    ImageDialogShell(
        title = stringResource(R.string.vf_is_color_title),
        onClose = onClose,
        onReset = {
            filter = "Default"
            bgType = "Transparent"
        },
        onApply = { onApply(filter, bgType) },
    ) {
        VfExpressiveReveal(visible = previewBitmap != null && !previewBitmap.isRecycled) {
            if (previewBitmap != null && !previewBitmap.isRecycled) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 150.dp, max = 220.dp),
                ) {
                    Image(
                        bitmap = previewBitmap.asImageBitmap(),
                        contentDescription = stringResource(R.string.vf_is_color_preview_cd),
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        Text(stringResource(R.string.vf_is_filter_profile), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            VideoColorFilterHelper.PROFILES.forEach { profile ->
                val selected = filter.equals(profile.id, ignoreCase = true) ||
                    filter.equals(profile.name, ignoreCase = true) ||
                    (filter == "Default" && profile.id == "Original")
                FilterChip(
                    selected = selected,
                    onClick = { filter = if (profile.id == "Original") "Default" else profile.id },
                    label = { Text(profile.name, maxLines = 1) },
                )
            }
        }
        Text(stringResource(R.string.vf_is_backdrop_fill), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            BG_MODES.forEach { mode ->
                FilterChip(selected = bgType == mode, onClick = { bgType = mode }, label = { Text(mode, maxLines = 1) })
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ImageWatermarkDialogContent(
    previewBitmap: Bitmap?,
    initialText: String,
    initialSize: Int,
    initialPosition: String,
    initialColor: String,
    initialOpacity: Float,
    initialFont: String,
    onDraftChanged: (text: String, size: Int, pos: String, color: String, opacity: Float, font: String) -> Unit,
    onApply: (text: String, size: Int, pos: String, color: String, opacity: Float, font: String) -> Unit,
    onClose: () -> Unit,
) {
    var text by remember { mutableStateOf(initialText) }
    var size by remember { mutableIntStateOf(initialSize.coerceIn(12, 72)) }
    var position by remember { mutableStateOf(initialPosition.lowercase().replace("_", "-")) }
    var colorHex by remember { mutableStateOf(initialColor) }
    var opacity by remember { mutableFloatStateOf(if (initialOpacity > 1f) (initialOpacity / 100f).coerceIn(0.1f, 1f) else initialOpacity.coerceIn(0.1f, 1f)) }
    var font by remember { mutableStateOf(initialFont) }

    val sizeState = remember { SliderState(value = size.toFloat(), steps = 59, trackRange = 12f..72f) }
    val opacityState = remember { SliderState(value = opacity * 100f, steps = 89, trackRange = 10f..100f) }

    LaunchedEffect(text, size, position, colorHex, opacity, font) {
        onDraftChanged(text, size, position, colorHex, opacity, font)
    }

    ImageDialogShell(
        title = stringResource(R.string.vf_is_watermark_title),
        onClose = onClose,
        onReset = { text = "" },
        onApply = { onApply(text, size, position, colorHex, opacity, font) },
    ) {
        if (previewBitmap != null && !previewBitmap.isRecycled) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp, max = 200.dp),
            ) {
                Image(
                    bitmap = previewBitmap.asImageBitmap(),
                    contentDescription = stringResource(R.string.vf_is_watermark_preview_cd),
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            label = { Text(stringResource(R.string.vf_is_watermark_text)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            WM_QUICK_TEXTS.forEach { preset ->
                FilterChip(selected = text == preset, onClick = { text = preset }, label = { Text(preset, maxLines = 1) })
            }
        }
        Row(modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.vf_is_size), style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
            Text(stringResource(R.string.vf_is_pt_value, size), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
        val sizeHaptics = rememberVfSliderHaptics()
        Slider(
            state = sizeState,
            onValueChange = {
                sizeState.value = it
                sizeHaptics.onValueChanged(it, 12f..72f, buckets = 20)
                size = it.toInt()
            },
            onValueChangeFinished = { sizeHaptics.reset() },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.vf_is_opacity), style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
            Text("${(opacity * 100).toInt()}%", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
        val opacityHaptics = rememberVfSliderHaptics()
        Slider(
            state = opacityState,
            onValueChange = {
                opacityState.value = it
                opacityHaptics.onValueChanged(it, 10f..100f, buckets = 18)
                opacity = (it / 100f).coerceIn(0.1f, 1f)
            },
            onValueChangeFinished = { opacityHaptics.reset() },
            modifier = Modifier.fillMaxWidth(),
        )
        Text(stringResource(R.string.vf_is_color), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            WM_COLORS.forEach { hex ->
                val parsed = remember(hex) { Color(hex.toColorInt()) }
                val selected = colorHex.equals(hex, ignoreCase = true)
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable { colorHex = hex },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .background(parsed)
                            .border(
                                width = if (selected) 3.dp else 1.dp,
                                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                shape = CircleShape,
                            ),
                    )
                }
            }
        }
        OutlinedTextField(
            value = colorHex,
            onValueChange = { raw ->
                colorHex = raw.trim()
            },
            label = { Text(stringResource(R.string.vf_is_hex_color)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(stringResource(R.string.vf_is_position), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            WM_POSITIONS.forEach { pos ->
                FilterChip(
                    selected = position == pos,
                    onClick = { position = pos },
                    label = { Text(pos.replace("-", " "), maxLines = 1) },
                )
            }
        }
        Text(stringResource(R.string.vf_is_font_style), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            WM_FONTS.forEach { f ->
                FilterChip(selected = font.equals(f, ignoreCase = true), onClick = { font = f }, label = { Text(f, maxLines = 1) })
            }
        }
    }
}

@Composable
internal fun ImageExifDialogContent(
    initialStripExif: Boolean,
    initialMake: String,
    initialModel: String,
    initialSoftware: String,
    initialDateTime: String,
    initialGps: String,
    onApply: (stripExif: Boolean, make: String, model: String, software: String, dateTime: String, gps: String) -> Unit,
    onClose: () -> Unit,
) {
    var stripExif by remember { mutableStateOf(initialStripExif) }
    var make by remember { mutableStateOf(initialMake) }
    var model by remember { mutableStateOf(initialModel) }
    var software by remember { mutableStateOf(initialSoftware) }
    var dateTime by remember { mutableStateOf(initialDateTime) }
    var gps by remember { mutableStateOf(initialGps) }

    ImageDialogShell(
        title = stringResource(R.string.vf_is_exif_title),
        onClose = onClose,
        applyLabel = stringResource(R.string.vf_common_done),
        onApply = { onApply(stripExif, make.trim(), model.trim(), software.trim(), dateTime.trim(), gps.trim()) },
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(
                onClick = {
                    stripExif = true
                    make = ""; model = ""; software = ""; dateTime = ""; gps = ""
                },
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.vf_is_strip_all)) }
            OutlinedButton(
                onClick = { stripExif = false },
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.vf_is_preserve)) }
        }
        Text(
            text = stringResource(if (stripExif) R.string.vf_is_exif_strip_hint else R.string.vf_is_exif_preserve_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(value = make, onValueChange = { make = it }, label = { Text(stringResource(R.string.vf_is_camera_make)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = model, onValueChange = { model = it }, label = { Text(stringResource(R.string.vf_is_camera_model)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = software, onValueChange = { software = it }, label = { Text(stringResource(R.string.vf_is_software)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = dateTime, onValueChange = { dateTime = it }, label = { Text(stringResource(R.string.vf_is_date_time)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = gps, onValueChange = { gps = it }, label = { Text(stringResource(R.string.vf_is_gps)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ImageBlurDialogContent(
    previewBitmap: Bitmap?,
    selectedScope: ImageBlurScope,
    selectedType: ImageBlurType,
    selectedRadius: Int,
    hasBrushMask: Boolean,
    onScopeChange: (ImageBlurScope) -> Unit,
    onTypeChange: (ImageBlurType) -> Unit,
    onRadiusChange: (Int) -> Unit,
    onOpenBrushCanvas: (scope: ImageBlurScope, type: ImageBlurType, radius: Int) -> Unit,
    onApply: (scope: ImageBlurScope, type: ImageBlurType, radius: Int) -> Unit,
    onReset: () -> Unit,
    onClose: () -> Unit,
) {
    val sliderState = remember { SliderState(value = selectedRadius.coerceIn(5, 80).toFloat(), steps = 74, trackRange = 5f..80f) }
    LaunchedEffect(selectedRadius) {
        val target = selectedRadius.coerceIn(5, 80).toFloat()
        if (abs(sliderState.value - target) > 0.5f) {
            sliderState.value = target
        }
    }

    ImageDialogShell(
        title = stringResource(R.string.vf_is_blur_title),
        onClose = onClose,
        onReset = onReset,
        onApply = { onApply(selectedScope, selectedType, selectedRadius) },
    ) {
        VfExpressiveReveal(visible = previewBitmap != null && !previewBitmap.isRecycled) {
            if (previewBitmap != null && !previewBitmap.isRecycled) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 150.dp, max = 220.dp),
                ) {
                    Image(
                        bitmap = previewBitmap.asImageBitmap(),
                        contentDescription = stringResource(R.string.vf_is_blur_preview_cd),
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        val showBrushOption = hasBrushMask || selectedScope == ImageBlurScope.BRUSH
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            ToggleButton(
                checked = selectedScope == ImageBlurScope.BACKGROUND,
                onCheckedChange = { onScopeChange(ImageBlurScope.BACKGROUND) },
                shapes = ButtonGroupDefaults.connectedLeadingButtonShapes(),
                colors = ToggleButtonDefaults.colors(),
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.vf_is_blur_bg), maxLines = 1) }
            ToggleButton(
                checked = selectedScope == ImageBlurScope.FULL,
                onCheckedChange = { onScopeChange(ImageBlurScope.FULL) },
                shapes = if (showBrushOption) {
                    ButtonGroupDefaults.connectedMiddleButtonShapes()
                } else {
                    ButtonGroupDefaults.connectedTrailingButtonShapes()
                },
                colors = ToggleButtonDefaults.colors(),
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.vf_is_blur_full), maxLines = 1) }
            if (showBrushOption) {
                ToggleButton(
                    checked = selectedScope == ImageBlurScope.BRUSH,
                    onCheckedChange = { onScopeChange(ImageBlurScope.BRUSH) },
                    shapes = ButtonGroupDefaults.connectedTrailingButtonShapes(),
                    colors = ToggleButtonDefaults.colors(),
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.vf_is_blur_mask), maxLines = 1) }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            ImageBlurType.entries.forEach { t ->
                FilterChip(selected = selectedType == t, onClick = { onTypeChange(t) }, label = { Text(t.label, maxLines = 1) })
            }
        }
        Row(modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.vf_is_radius), style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
            Text(stringResource(R.string.vf_is_px_value, selectedRadius), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
        val radiusHaptics = rememberVfSliderHaptics()
        Slider(
            state = sliderState,
            onValueChange = {
                sliderState.value = it
                radiusHaptics.onValueChanged(it, 5f..80f, buckets = 20)
                onRadiusChange(it.toInt())
            },
            onValueChangeFinished = { radiusHaptics.reset() },
            modifier = Modifier.fillMaxWidth(),
        )
        FilledTonalButton(
            onClick = { onOpenBrushCanvas(selectedScope, selectedType, selectedRadius) },
            shapes = ButtonDefaults.shapes(),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) {
            Icon(painterResource(R.drawable.ic_brush), null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(if (hasBrushMask) R.string.vf_is_edit_mask else R.string.vf_is_paint_mask))
        }
    }
}

@Composable
internal fun BlurBrushCanvasDialogContent(
    sourceBitmap: Bitmap,
    blurredBitmap: Bitmap,
    initialMask: Bitmap?,
    onApply: (Bitmap?) -> Unit,
    onClose: () -> Unit,
) {
    var mode by remember { mutableStateOf(BlurBrushCanvasView.Mode.BLUR) }
    var radius by remember { mutableFloatStateOf(35f) }
    var canvasRef by remember { mutableStateOf<BlurBrushCanvasView?>(null) }
    val sliderState = remember { SliderState(value = radius, trackRange = 8f..120f) }

    val colors = MaterialTheme.colorScheme
    Surface(color = colors.background, modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onClose, modifier = Modifier.size(48.dp)) {
                    Icon(painterResource(R.drawable.ic_close), contentDescription = stringResource(R.string.vf_is_close_brush_cd))
                }
                Text(
                    text = stringResource(R.string.vf_is_paint_blur_title),
                    style = MaterialTheme.typography.titleMediumEmphasized,
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = { onApply(canvasRef?.getMaskBitmap()) },
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.vf_common_apply))
                }
            }
            AndroidView(
                factory = { ctx ->
                    BlurBrushCanvasView(ctx).apply {
                        canvasRef = this
                        setBitmaps(sourceBitmap, blurredBitmap, initialMask)
                        this.mode = mode
                        this.brushRadiusPx = radius
                    }
                },
                update = { view ->
                    canvasRef = view
                    view.mode = mode
                    view.brushRadiusPx = radius
                },
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
            Surface(color = colors.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        ToggleButton(
                            checked = mode == BlurBrushCanvasView.Mode.BLUR,
                            onCheckedChange = { mode = BlurBrushCanvasView.Mode.BLUR },
                            shapes = ButtonGroupDefaults.connectedLeadingButtonShapes(),
                            colors = ToggleButtonDefaults.colors(),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text(stringResource(R.string.vf_is_tool_blur)) }
                        ToggleButton(
                            checked = mode == BlurBrushCanvasView.Mode.ERASE,
                            onCheckedChange = { mode = BlurBrushCanvasView.Mode.ERASE },
                            shapes = ButtonGroupDefaults.connectedTrailingButtonShapes(),
                            colors = ToggleButtonDefaults.colors(),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text(stringResource(R.string.vf_is_erase)) }
                        Spacer(Modifier.weight(1f))
                        FilledTonalIconButton(onClick = { canvasRef?.undo() }, modifier = Modifier.size(48.dp)) {
                            Icon(painterResource(R.drawable.ic_undo), contentDescription = stringResource(R.string.vf_common_undo))
                        }
                        FilledTonalIconButton(onClick = { canvasRef?.redo() }, modifier = Modifier.size(48.dp)) {
                            Icon(painterResource(R.drawable.ic_redo), contentDescription = stringResource(R.string.vf_common_redo))
                        }
                        IconButton(onClick = { canvasRef?.clearMask() }, modifier = Modifier.size(48.dp)) {
                            Icon(painterResource(R.drawable.ic_delete), contentDescription = stringResource(R.string.vf_is_clear_mask_cd))
                        }
                        IconButton(onClick = { canvasRef?.resetZoom() }, modifier = Modifier.size(48.dp)) {
                            Icon(painterResource(R.drawable.ic_reset), contentDescription = stringResource(R.string.vf_is_reset_zoom_brush_cd))
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.vf_is_brush), style = MaterialTheme.typography.labelLarge)
                        val brushHaptics = rememberVfSliderHaptics()
                        Slider(
                            state = sliderState,
                            onValueChange = {
                                sliderState.value = it
                                brushHaptics.onValueChanged(it, 8f..120f, buckets = 22)
                                radius = it
                            },
                            onValueChangeFinished = { brushHaptics.reset() },
                            modifier = Modifier.weight(1f),
                        )
                        Text(stringResource(R.string.vf_is_px_value, radius.toInt()), style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}
