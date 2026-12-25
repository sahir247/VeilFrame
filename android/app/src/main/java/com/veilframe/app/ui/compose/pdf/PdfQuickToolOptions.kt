@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.veilframe.app.ui.compose.pdf

import android.graphics.Color as AndroidColor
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.veilframe.app.R
import com.veilframe.app.pdf.operations.ImageFormat
import com.veilframe.app.ui.compose.components.rememberVfSliderHaptics
import com.veilframe.app.pdf.ui.PdfSignCanvasView
import com.veilframe.app.pdf.ui.SignaturePadView
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
internal fun PdfCompressPanel(
    state: PdfQuickToolUiState,
    cb: PdfQuickToolCallbacks,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Compression mode", style = MaterialTheme.typography.labelLargeEmphasized, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            FilterChip(
                selected = !state.compressImageOnly,
                onClick = { cb.onCompressImageOnlyChange(false) },
                label = { Text("Preserve structure") },
                modifier = Modifier.heightIn(min = 48.dp),
            )
            FilterChip(
                selected = state.compressImageOnly,
                onClick = { cb.onCompressImageOnlyChange(true) },
                label = { Text("Image-only (raster)") },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
            Text(
                text = if (state.compressImageOnly) {
                    "Image-only output: text, vectors, forms, links, attachments and interactive content are lost. Confirmation required before export."
                } else {
                    "Optimizes eligible images; retains page drawing commands and document structure. Size reduction is not guaranteed."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(14.dp),
            )
        }
        Text("Presets", style = MaterialTheme.typography.labelLargeEmphasized, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf("Small" to 35f, "Balanced" to 65f, "High quality" to 85f).forEach { (label, presetQ) ->
                FilterChip(
                    selected = state.compressTargetMbText.isBlank() && abs(state.compressQuality - presetQ) < 1f,
                    onClick = {
                        cb.onCompressTargetMbChange("")
                        cb.onCompressQualityChange(presetQ)
                    },
                    label = { Text(label) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }
        val q = state.compressQuality.roundToInt()
        val qualityLabel = when {
            q <= 35 -> "Maximum compression ($q%)"
            q <= 65 -> "Balanced ($q%)"
            else -> "High quality ($q%)"
        }
        QuickSlider("Image quality", qualityLabel, state.compressQuality, 10f..95f, cb.onCompressQualityChange)
        if (!state.compressImageOnly) {
            OutlinedTextField(
                value = state.compressTargetMbText,
                onValueChange = cb.onCompressTargetMbChange,
                label = { Text("Optional target size (MB)") },
                placeholder = { Text("e.g. 2.0 (leave blank to use quality)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
internal fun PdfToImagePanel(
    state: PdfQuickToolUiState,
    cb: PdfQuickToolCallbacks,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Image format", style = MaterialTheme.typography.labelLargeEmphasized, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(
                ImageFormat.WEBP to "WebP",
                ImageFormat.PNG to "PNG (Lossless)",
                ImageFormat.JPEG to "JPEG",
            ).forEach { (fmt, label) ->
                FilterChip(
                    selected = state.pdfToImageFormat == fmt,
                    onClick = { cb.onPdfToImageFormatChange(fmt) },
                    label = { Text(label) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }
        Text("Resolution", style = MaterialTheme.typography.labelLargeEmphasized, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(72 to "72 dpi (Screen)", 150 to "150 dpi (Balanced)", 300 to "300 dpi (Print)").forEach { (dpi, label) ->
                FilterChip(
                    selected = state.pdfToImageDpi == dpi,
                    onClick = { cb.onPdfToImageDpiChange(dpi) },
                    label = { Text(label) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
            Text(
                text = "Exports all ${state.totalPages} page(s) as .${state.pdfToImageFormat.extension} at ${state.pdfToImageDpi} dpi inside a ZIP archive.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(14.dp),
            )
        }
    }
}

@Composable
internal fun PdfLockPanel(
    state: PdfQuickToolUiState,
    cb: PdfQuickToolCallbacks,
) {
    var showPassword by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(
            value = state.lockPassword,
            onValueChange = cb.onLockPasswordChange,
            label = { Text("Encryption password (256-bit AES)") },
            singleLine = true,
            visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            trailingIcon = {
                IconButton(onClick = { showPassword = !showPassword }) {
                    Icon(painterResource(R.drawable.ic_visibility), if (showPassword) "Hide password" else "Show password")
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        Text("Permissions", style = MaterialTheme.typography.labelLargeEmphasized, color = MaterialTheme.colorScheme.onSurfaceVariant)
        LockPermissionRow("Allow printing", state.lockAllowPrint, cb.onLockAllowPrintChange)
        LockPermissionRow("Allow copying text & images", state.lockAllowCopy, cb.onLockAllowCopyChange)
        LockPermissionRow("Allow filling forms & edits", state.lockAllowFillForms, cb.onLockAllowFillFormsChange)
        LockPermissionRow("Allow annotations & comments", state.lockAllowAnnotate, cb.onLockAllowAnnotateChange)
    }
}

@Composable
private fun LockPermissionRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable { onChange(!checked) }
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = onChange)
        Spacer(Modifier.width(8.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun PdfMetadataPanel(
    state: PdfQuickToolUiState,
    cb: PdfQuickToolCallbacks,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (state.metaDocInfoSummary.isNotBlank()) {
            Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = state.metaDocInfoSummary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }
        OutlinedTextField(value = state.metaTitle, onValueChange = cb.onMetaTitleChange, label = { Text("Title") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = state.metaAuthor, onValueChange = cb.onMetaAuthorChange, label = { Text("Author") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = state.metaSubject, onValueChange = cb.onMetaSubjectChange, label = { Text("Subject") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = state.metaKeywords, onValueChange = cb.onMetaKeywordsChange, label = { Text("Keywords") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = state.metaCreator, onValueChange = cb.onMetaCreatorChange, label = { Text("Creator application") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = state.metaProducer, onValueChange = cb.onMetaProducerChange, label = { Text("PDF producer") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedButton(
            onClick = cb.onStripAllMetadata,
            enabled = state.isSourceReady && !state.isExecuting,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) {
            Icon(painterResource(R.drawable.ic_shield_image), null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Strip all PDF metadata & export")
        }
    }
}

@Composable
internal fun PdfHtmlInputPanel(
    state: PdfQuickToolUiState,
    cb: PdfQuickToolCallbacks,
) {
    OutlinedTextField(
        value = state.htmlInput,
        onValueChange = cb.onHtmlInputChange,
        label = { Text("HTML markup") },
        placeholder = { Text("<h1>Title</h1><p>Content…</p>") },
        minLines = 8,
        maxLines = 18,
        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
internal fun PdfOfficePreviewPanel(state: PdfQuickToolUiState) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (state.officePreviewBitmap != null || state.isOfficeLoading) {
            PdfPreviewFrame(
                bitmap = state.officePreviewBitmap,
                isLoading = state.isOfficeLoading,
                caption = "Content sample, not final PDF layout",
                contentDescription = "Office document sample preview",
                minHeightDp = 180,
                maxHeightDp = 300,
            )
        }
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (state.officeSummary.isNotBlank()) {
                    Text(state.officeSummary, style = MaterialTheme.typography.labelLargeEmphasized)
                }
                Text(
                    text = state.officePreviewText.ifBlank { "No text preview available." },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
internal fun PdfQuickSignPanel(
    state: PdfQuickToolUiState,
    cb: PdfQuickToolCallbacks,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
            Text(
                text = "Draws a visual ink stamp on the PDF. This is not a cryptographic digital signature.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(12.dp),
            )
        }

        // Ink presets
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(
                AndroidColor.BLACK to "Black",
                0xFF1D4ED8.toInt() to "Blue",
                0xFFDC2626.toInt() to "Red",
                AndroidColor.WHITE to "White",
            ).forEach { (colorInt, name) ->
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { cb.onSignColorPreset(colorInt) }
                        .semantics { contentDescription = "Ink color $name" },
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(colorInt))
                            .border(
                                if (state.signColor == colorInt) 2.5.dp else 1.dp,
                                if (state.signColor == colorInt) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                RoundedCornerShape(10.dp),
                            ),
                    )
                }
            }
            OutlinedButton(onClick = cb.onPickCustomSignColor, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(String.format("#%06X", state.signColor and 0xFFFFFF))
            }
        }

        // Embedded SignaturePadView (hardware drawing canvas)
        Surface(
            color = Color.White,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(170.dp)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp)),
        ) {
            AndroidView(
                factory = { ctx ->
                    SignaturePadView(ctx).also { pad ->
                        cb.onSignPadReady(pad)
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = cb.onClearSignaturePad, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Clear pad")
            }
            TextButton(onClick = cb.onSaveSignatureToLibrary, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Save to library")
            }
            Spacer(Modifier.weight(1f))
            FilledTonalButton(onClick = cb.onOpenSignCanvasOverlay, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Place on page")
            }
        }

        QuickSlider("Opacity", "${state.signOpacity.roundToInt()}%", state.signOpacity, 10f..100f, cb.onSignOpacityChange)
        QuickSlider("Stroke", String.format(java.util.Locale.US, "%.1f dp", state.signStrokeDp), state.signStrokeDp, 1f..12f, cb.onSignStrokeDpChange)
        QuickSlider("Scale", "${state.signScalePercent.roundToInt()}%", state.signScalePercent, 50f..250f, cb.onSignScaleChange)

        Text("Target pages", style = MaterialTheme.typography.labelLargeEmphasized, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(
                SignPageTarget.FIRST to "First",
                SignPageTarget.LAST to "Last",
                SignPageTarget.ALL to "All",
                SignPageTarget.CUSTOM to "Custom",
            ).forEach { (target, label) ->
                FilterChip(
                    selected = state.signPageTarget == target,
                    onClick = { cb.onSignPageTargetChange(target) },
                    label = { Text(label) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }
        if (state.signPageTarget == SignPageTarget.CUSTOM) {
            OutlinedTextField(
                value = state.signCustomPageText,
                onValueChange = cb.onSignCustomPageTextChange,
                label = { Text("Page number (1–${state.totalPages})") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (state.signPagePreview != null || state.isSignPreviewLoading) {
            PdfPreviewFrame(
                bitmap = state.signPagePreview,
                isLoading = state.isSignPreviewLoading,
                caption = "X: ${state.signPosXPercent.roundToInt()}% · Y: ${state.signPosYPercent.roundToInt()}% · Tap 'Place on page' to position directly",
                contentDescription = "Signature target page preview",
                minHeightDp = 180,
                maxHeightDp = 280,
            )
        }
        QuickSlider("Horizontal position", "${state.signPosXPercent.roundToInt()}%", state.signPosXPercent, 0f..100f) {
            cb.onSignPositionChange(it, state.signPosYPercent)
        }
        QuickSlider("Vertical position", "${state.signPosYPercent.roundToInt()}%", state.signPosYPercent, 0f..100f) {
            cb.onSignPositionChange(state.signPosXPercent, it)
        }
        if (state.signMiniPreview != null && !state.signMiniPreview.isRecycled) {
            Image(
                bitmap = state.signMiniPreview.asImageBitmap(),
                contentDescription = "Current signature preview",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.White),
            )
        }
    }
}

@Composable
internal fun PdfSignCanvasOverlayScreen(
    isExecuting: Boolean,
    cb: PdfQuickToolCallbacks,
) {
    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            TopAppBar(
                windowInsets = WindowInsets(0),
                title = { Text("Place signature", style = MaterialTheme.typography.titleMediumEmphasized) },
                navigationIcon = {
                    IconButton(onClick = cb.onCloseSignCanvasOverlay, enabled = !isExecuting) {
                        Icon(painterResource(R.drawable.ic_close), contentDescription = "Close placement canvas")
                    }
                },
                actions = {
                    IconButton(onClick = cb.onSignCanvasPen, enabled = !isExecuting) {
                        Icon(painterResource(R.drawable.ic_sign_pdf), contentDescription = "Draw signature")
                    }
                    IconButton(onClick = cb.onSignCanvasCopy, enabled = !isExecuting) {
                        Icon(painterResource(R.drawable.ic_action_copy), contentDescription = "Duplicate selected signature")
                    }
                    IconButton(onClick = cb.onSignCanvasReuseSaved, enabled = !isExecuting) {
                        Icon(painterResource(R.drawable.ic_folder_open), contentDescription = "Saved signatures")
                    }
                    IconButton(onClick = cb.onSignCanvasManageSaved, enabled = !isExecuting) {
                        Icon(painterResource(R.drawable.ic_settings), contentDescription = "Manage saved signatures")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            )
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                AndroidView(
                    factory = { ctx -> PdfSignCanvasView(ctx).also(cb.onSignCanvasReady) },
                    modifier = Modifier.fillMaxSize(),
                )
                if (isExecuting) {
                    LoadingIndicator(modifier = Modifier.size(40.dp).align(Alignment.Center))
                }
            }
            Surface(color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
                Box(modifier = Modifier.padding(16.dp)) {
                    Button(
                        onClick = cb.onSignCanvasExport,
                        enabled = !isExecuting,
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    ) {
                        Icon(painterResource(R.drawable.ic_action_save), null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(if (isExecuting) "Exporting…" else "Stamp & Export PDF")
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickSlider(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
) {
    val sliderState = remember(range) { SliderState(value = value.coerceIn(range.start, range.endInclusive), trackRange = range) }
    LaunchedEffect(value) {
        val clamped = value.coerceIn(range.start, range.endInclusive)
        if (abs(sliderState.value - clamped) > 0.1f) sliderState.value = clamped
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.labelLarge)
            Text(valueText, style = MaterialTheme.typography.labelMediumEmphasized.copy(fontFeatureSettings = "tnum"), color = MaterialTheme.colorScheme.primary)
        }
        val haptics = rememberVfSliderHaptics()
        Slider(
            state = sliderState,
            onValueChange = { next ->
                val clamped = next.coerceIn(range.start, range.endInclusive)
                sliderState.value = clamped
                haptics.onValueChanged(clamped, range, buckets = 20)
                onValueChange(clamped)
            },
            onValueChangeFinished = { haptics.reset() },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
