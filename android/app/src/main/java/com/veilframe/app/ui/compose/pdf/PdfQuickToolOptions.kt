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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.veilframe.app.R
import com.veilframe.app.media.metadata.ImageDpiMetadata
import com.veilframe.app.pdf.PdfPagePreset
import com.veilframe.app.pdf.PdfPageSequenceParser
import com.veilframe.app.pdf.operations.ImageFormat
import com.veilframe.app.pdf.operations.PageSize
import com.veilframe.app.pdf.operations.PdfImageOutputSize
import com.veilframe.app.pdf.operations.PdfImageRasterBudget
import com.veilframe.app.pdf.ui.PdfThumbnailLoader
import com.veilframe.app.ui.compose.components.VfDpiSelectorSection
import com.veilframe.app.ui.compose.components.VfExpressiveReveal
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
        Text(stringResource(R.string.vf_pdf_compress_mode), style = MaterialTheme.typography.labelLargeEmphasized, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            FilterChip(
                selected = !state.compressImageOnly,
                onClick = { cb.onCompressImageOnlyChange(false) },
                label = { Text(stringResource(R.string.vf_pdf_compress_preserve)) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
            FilterChip(
                selected = state.compressImageOnly,
                onClick = { cb.onCompressImageOnlyChange(true) },
                label = { Text(stringResource(R.string.vf_pdf_compress_raster)) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
            Text(
                text = stringResource(if (state.compressImageOnly) R.string.vf_pdf_compress_raster_note else R.string.vf_pdf_compress_preserve_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(14.dp),
            )
        }
        val targetsSize = !state.compressImageOnly && state.compressTargetMbText.isNotBlank()
        Text(stringResource(R.string.vf_pdf_presets), style = MaterialTheme.typography.labelLargeEmphasized, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(
                stringResource(R.string.vf_pdf_preset_small) to 35f,
                stringResource(R.string.vf_pdf_preset_balanced) to 65f,
                stringResource(R.string.vf_pdf_preset_high_quality) to 85f,
            ).forEach { (label, presetQ) ->
                FilterChip(
                    selected = !targetsSize && state.compressQuality.roundToInt() == presetQ.toInt(),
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
            q <= 35 -> stringResource(R.string.vf_pdf_compress_max_pct, q)
            q <= 65 -> stringResource(R.string.vf_pdf_compress_balanced_pct, q)
            else -> stringResource(R.string.vf_pdf_compress_high_pct, q)
        }
        if (targetsSize) {
            Text(
                stringResource(R.string.vf_pdf_target_quality_auto),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            QuickSlider(stringResource(R.string.vf_pdf_image_quality), qualityLabel, state.compressQuality, 10f..95f, cb.onCompressQualityChange)
        }
        if (!state.compressImageOnly) {
            OutlinedTextField(
                value = state.compressTargetMbText,
                onValueChange = cb.onCompressTargetMbChange,
                label = { Text(stringResource(R.string.vf_pdf_target_mb_label)) },
                placeholder = { Text(stringResource(R.string.vf_pdf_target_mb_placeholder)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        OutlinedButton(
            onClick = cb.onCompareCompression,
            enabled = state.isSourceReady && !state.isExecuting,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) { Text(stringResource(R.string.vf_pdf_compare_compression)) }
        Text(
            stringResource(R.string.vf_pdf_compare_explanation),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun ImageToPdfOptionsPanel(
    state: PdfQuickToolUiState,
    cb: PdfQuickToolCallbacks,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            stringResource(R.string.vf_pdf_img_page_size),
            style = MaterialTheme.typography.labelLargeEmphasized,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(
                PageSize.A4 to "A4",
                PageSize.LETTER to "Letter",
                PageSize.LEGAL to "Legal",
                PageSize.FIT_IMAGE to stringResource(R.string.vf_pdf_img_fit_image),
            ).forEach { (sz, label) ->
                FilterChip(
                    selected = state.imageToPdfPageSize == sz,
                    onClick = { cb.onImageToPdfPageSizeChange(sz) },
                    label = { Text(label) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }
        VfDpiSelectorSection(
            label = stringResource(R.string.vf_pdf_resolution),
            selectedDpi = state.imageToPdfDpi,
            includeDefaultOption = false,
            enabled = !state.isExecuting,
            helperText = stringResource(R.string.vf_pdf_img_dpi_hint),
            onDpiSelected = { dpi -> if (dpi != null) cb.onImageToPdfDpiChange(dpi) },
        )
        QuickSlider(
            label = stringResource(R.string.vf_pdf_img_quality),
            valueText = "${state.imageToPdfQuality}%",
            value = state.imageToPdfQuality.toFloat(),
            range = 10f..100f,
            onValueChange = { cb.onImageToPdfQualityChange(it.roundToInt()) },
        )
    }
}

@Composable
internal fun PdfToImagePanel(
    state: PdfQuickToolUiState,
    thumbnailLoader: PdfThumbnailLoader,
    cb: PdfQuickToolCallbacks,
) {
    val pages = remember(state.totalPages) { (1..state.totalPages).toList() }
    val parsedManualPages = remember(state.pdfToImagePageRangesText, state.totalPages) {
        if (state.pdfToImagePageRangesText.isBlank()) emptyList()
        else PdfPageSequenceParser.parse(state.pdfToImagePageRangesText, state.totalPages)
    }
    val selectedForCheck = when {
        state.pdfToImagePageScope == PdfToImagePageScope.ALL -> null
        state.pdfToImagePageRangesText.isNotBlank() -> parsedManualPages
        else -> state.pdfToImageSelectedPages.sorted()
    }
    val effectiveSelectedCount = selectedForCheck?.size ?: state.totalPages
    val edgeLimit = PdfImageRasterBudget.maxEdge(state.pdfToImageFormat)
    val outputSizeSpec = remember(
        edgeLimit,
        state.pdfToImageSizeMode,
        state.pdfToImageScalePercent,
        state.pdfToImageMaxEdgeText,
        state.pdfToImageWidthText,
        state.pdfToImageHeightText,
        state.pdfToImageKeepAspect,
    ) {
        when (state.pdfToImageSizeMode) {
            PdfToImageSizeMode.ORIGINAL -> Result.success(PdfImageOutputSize.Original)
            PdfToImageSizeMode.SCALE_PERCENT -> Result.success(PdfImageOutputSize.ScalePercent(state.pdfToImageScalePercent))
            PdfToImageSizeMode.MAX_EDGE_PX -> {
                val edge = state.pdfToImageMaxEdgeText.trim().toIntOrNull()
                if (edge == null || edge !in 64..edgeLimit) {
                    Result.failure(IllegalArgumentException("Max edge must be 64–$edgeLimit px"))
                } else Result.success(PdfImageOutputSize.MaxEdgePx(edge))
            }
            PdfToImageSizeMode.CUSTOM_PX -> {
                val w = state.pdfToImageWidthText.trim().toIntOrNull()
                val h = state.pdfToImageHeightText.trim().toIntOrNull()
                if (w == null || h == null || w !in 16..edgeLimit || h !in 16..edgeLimit) {
                    Result.failure(IllegalArgumentException("Width and height must be 16–$edgeLimit px"))
                } else Result.success(PdfImageOutputSize.CustomPx(w, h, state.pdfToImageKeepAspect))
            }
        }
    }
    val sizePreviewResult = remember(
        state.pageBoxesPt,
        state.firstPageWidthPt,
        state.firstPageHeightPt,
        selectedForCheck,
        state.pdfToImageDpi,
        state.pdfToImageFormat,
        outputSizeSpec,
    ) {
        when {
            state.pageBoxesPt.isNotEmpty() -> {
                if (selectedForCheck != null && selectedForCheck.isEmpty()) null
                else outputSizeSpec.mapCatching { spec ->
                    PdfImageRasterBudget.validateAllSelectedPages(
                        pageBoxesPt = state.pageBoxesPt,
                        selectedPages = selectedForCheck,
                        dpi = state.pdfToImageDpi,
                        outputSize = spec,
                        fileFormat = state.pdfToImageFormat,
                    ).getOrThrow()
                }
            }
            state.firstPageWidthPt <= 0f || state.firstPageHeightPt <= 0f -> null
            else -> outputSizeSpec.mapCatching { spec ->
                PdfImageRasterBudget.resolveDimensions(
                    widthPt = state.firstPageWidthPt,
                    heightPt = state.firstPageHeightPt,
                    dpi = state.pdfToImageDpi,
                    outputSize = spec,
                    fileFormat = state.pdfToImageFormat,
                )
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.vf_pdf_image_format), style = MaterialTheme.typography.labelLargeEmphasized, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(
                ImageFormat.WEBP to stringResource(R.string.vf_pdf_format_webp),
                ImageFormat.PNG to stringResource(R.string.vf_pdf_format_png_lossless),
                ImageFormat.JPEG to stringResource(R.string.vf_pdf_format_jpeg),
            ).forEach { (fmt, label) ->
                FilterChip(
                    selected = state.pdfToImageFormat == fmt,
                    onClick = { cb.onPdfToImageFormatChange(fmt) },
                    label = { Text(label) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }

        Text(stringResource(R.string.vf_pdf_to_img_packaging), style = MaterialTheme.typography.labelLargeEmphasized, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            FilterChip(
                selected = state.pdfToImagePackaging == PdfToImagePackaging.ZIP_ARCHIVE,
                onClick = { cb.onPdfToImagePackagingChange(PdfToImagePackaging.ZIP_ARCHIVE) },
                label = { Text(stringResource(R.string.vf_pdf_to_img_zip)) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
            FilterChip(
                selected = state.pdfToImagePackaging == PdfToImagePackaging.INDIVIDUAL_IMAGES,
                onClick = { cb.onPdfToImagePackagingChange(PdfToImagePackaging.INDIVIDUAL_IMAGES) },
                label = { Text(stringResource(R.string.vf_pdf_to_img_individual)) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
        if (state.pdfToImagePackaging == PdfToImagePackaging.INDIVIDUAL_IMAGES) {
            Text(
                text = stringResource(R.string.vf_pdf_to_img_individual_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Text(stringResource(R.string.vf_pdf_to_img_pages), style = MaterialTheme.typography.labelLargeEmphasized, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            FilterChip(
                selected = state.pdfToImagePageScope == PdfToImagePageScope.ALL,
                onClick = { cb.onPdfToImagePageScopeChange(PdfToImagePageScope.ALL) },
                label = { Text(stringResource(R.string.vf_pdf_all_pages)) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
            FilterChip(
                selected = state.pdfToImagePageScope == PdfToImagePageScope.MANUAL,
                onClick = { cb.onPdfToImagePageScopeChange(PdfToImagePageScope.MANUAL) },
                label = { Text(stringResource(R.string.vf_pdf_to_img_manual)) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }

        VfExpressiveReveal(visible = state.pdfToImagePageScope == PdfToImagePageScope.MANUAL) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val rangeError = state.pdfToImagePageRangesText.isNotBlank() && parsedManualPages.isEmpty()
                OutlinedTextField(
                    value = state.pdfToImagePageRangesText,
                    onValueChange = cb.onPdfToImagePageRangesTextChange,
                    label = { Text(stringResource(R.string.vf_pdf_to_img_ranges_label)) },
                    isError = rangeError,
                    supportingText = {
                        if (rangeError) {
                            Text(stringResource(R.string.vf_pdf_to_img_ranges_error, state.totalPages))
                        } else {
                            Text(stringResource(R.string.vf_pdf_selected_of_total, state.pdfToImageSelectedPages.size, state.totalPages))
                        }
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { cb.onPdfToImageSelectPreset(PdfPagePreset.ALL.pages(state.totalPages)) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.vf_pdf_all)) }
                    TextButton(onClick = { cb.onPdfToImageSelectPreset(PdfPagePreset.ODD.pages(state.totalPages)) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.vf_pdf_odd)) }
                    TextButton(onClick = { cb.onPdfToImageSelectPreset(PdfPagePreset.EVEN.pages(state.totalPages)) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.vf_pdf_even)) }
                    TextButton(onClick = { cb.onPdfToImageSelectPreset(PdfPagePreset.CLEAR.pages(state.totalPages)) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.vf_pdf_clear)) }
                }
                PdfPageSelectionGrid(
                    uri = state.primaryPdfUri,
                    pages = pages,
                    selectedPages = state.pdfToImageSelectedPages,
                    isDeleteMode = false,
                    isReorderMode = false,
                    thumbnailLoader = thumbnailLoader,
                    onToggle = cb.onPdfToImageTogglePage,
                    onPreview = cb.onPreviewPage,
                )
            }
        }

        VfDpiSelectorSection(
            label = stringResource(R.string.vf_pdf_resolution),
            selectedDpi = state.pdfToImageDpi,
            includeDefaultOption = false,
            enabled = !state.isExecuting,
            onDpiSelected = { dpi -> if (dpi != null) cb.onPdfToImageDpiChange(dpi) },
        )

        Text(stringResource(R.string.vf_pdf_to_img_size), style = MaterialTheme.typography.labelLargeEmphasized, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(
                PdfToImageSizeMode.ORIGINAL to stringResource(R.string.vf_pdf_to_img_size_original),
                PdfToImageSizeMode.SCALE_PERCENT to stringResource(R.string.vf_pdf_to_img_size_scale),
                PdfToImageSizeMode.MAX_EDGE_PX to stringResource(R.string.vf_pdf_to_img_size_max_edge),
                PdfToImageSizeMode.CUSTOM_PX to stringResource(R.string.vf_pdf_to_img_size_custom),
            ).forEach { (mode, label) ->
                FilterChip(
                    selected = state.pdfToImageSizeMode == mode,
                    onClick = { cb.onPdfToImageSizeModeChange(mode) },
                    label = { Text(label) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }

        when (state.pdfToImageSizeMode) {
            PdfToImageSizeMode.ORIGINAL -> Unit
            PdfToImageSizeMode.SCALE_PERCENT -> {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf(25, 50, 75, 100, 150, 200).forEach { pct ->
                            FilterChip(
                                selected = state.pdfToImageScalePercent == pct,
                                onClick = { cb.onPdfToImageScalePercentChange(pct) },
                                label = { Text("$pct%") },
                                modifier = Modifier.heightIn(min = 48.dp),
                            )
                        }
                    }
                    QuickSlider(
                        label = stringResource(R.string.vf_pdf_scale),
                        valueText = "${state.pdfToImageScalePercent}%",
                        value = state.pdfToImageScalePercent.toFloat(),
                        range = 10f..400f,
                        onValueChange = { cb.onPdfToImageScalePercentChange(it.roundToInt()) },
                    )
                }
            }
            PdfToImageSizeMode.MAX_EDGE_PX -> {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf(1080, 1600, 2048, 3840).forEach { edge ->
                            FilterChip(
                                selected = state.pdfToImageMaxEdgeText == edge.toString(),
                                onClick = { cb.onPdfToImageMaxEdgeTextChange(edge.toString()) },
                                label = { Text("${edge}px") },
                                modifier = Modifier.heightIn(min = 48.dp),
                            )
                        }
                    }
                    OutlinedTextField(
                        value = state.pdfToImageMaxEdgeText,
                        onValueChange = { raw -> cb.onPdfToImageMaxEdgeTextChange(raw.filter { it.isDigit() }.take(5)) },
                        label = { Text(stringResource(R.string.vf_pdf_to_img_max_edge_label, edgeLimit)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            PdfToImageSizeMode.CUSTOM_PX -> {
                val aspect = if (state.firstPageHeightPt > 0f) state.firstPageWidthPt / state.firstPageHeightPt else 0.707f
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = state.pdfToImageWidthText,
                            onValueChange = { raw ->
                                val clean = raw.filter { it.isDigit() }.take(5)
                                cb.onPdfToImageWidthTextChange(clean)
                                if (state.pdfToImageKeepAspect) {
                                    clean.toIntOrNull()?.takeIf { it > 0 && aspect > 0f }?.let { w ->
                                        cb.onPdfToImageHeightTextChange((w / aspect).roundToInt().coerceAtLeast(1).toString())
                                    }
                                }
                            },
                            label = { Text(stringResource(R.string.vf_pdf_to_img_width_label)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = state.pdfToImageHeightText,
                            onValueChange = { raw ->
                                val clean = raw.filter { it.isDigit() }.take(5)
                                cb.onPdfToImageHeightTextChange(clean)
                                if (state.pdfToImageKeepAspect) {
                                    clean.toIntOrNull()?.takeIf { it > 0 && aspect > 0f }?.let { h ->
                                        cb.onPdfToImageWidthTextChange((h * aspect).roundToInt().coerceAtLeast(1).toString())
                                    }
                                }
                            },
                            label = { Text(stringResource(R.string.vf_pdf_to_img_height_label)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable { cb.onPdfToImageKeepAspectChange(!state.pdfToImageKeepAspect) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = state.pdfToImageKeepAspect, onCheckedChange = cb.onPdfToImageKeepAspectChange)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.vf_pdf_to_img_keep_aspect), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }

        Surface(
            color = if (sizePreviewResult?.isFailure == true) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.6f)
            else MaterialTheme.colorScheme.surfaceContainerLow,
            shape = MaterialTheme.shapes.large,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = pluralStringResource(
                        R.plurals.vf_pdf_to_image_summary,
                        effectiveSelectedCount,
                        effectiveSelectedCount,
                        state.pdfToImageFormat.extension,
                        state.pdfToImageDpi,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (sizePreviewResult?.isFailure == true) MaterialTheme.colorScheme.onErrorContainer
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                sizePreviewResult?.onSuccess { (w, h) ->
                    val mp = (w.toLong() * h) / 1_000_000.0
                    Text(
                        text = stringResource(R.string.vf_pdf_to_img_est_size, w, h, mp),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }?.onFailure { err ->
                    Text(
                        text = err.message ?: "Output size exceeds budget",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Text(
                    text = stringResource(R.string.vf_pdf_to_img_annot_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
internal fun PdfLockPanel(
    state: PdfQuickToolUiState,
    cb: PdfQuickToolCallbacks,
) {
    var showPassword by remember { mutableStateOf(false) }
    var showOwnerPassword by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(
            value = state.lockPassword,
            onValueChange = cb.onLockPasswordChange,
            label = { Text(stringResource(R.string.vf_pdf_lock_password_label_bits, state.lockKeyLength)) },
            singleLine = true,
            visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            trailingIcon = {
                IconButton(onClick = { showPassword = !showPassword }) {
                    Icon(painterResource(R.drawable.ic_visibility), stringResource(if (showPassword) R.string.vf_pdf_hide_password else R.string.vf_pdf_show_password))
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = state.lockOwnerPassword,
            onValueChange = cb.onLockOwnerPasswordChange,
            label = { Text(stringResource(R.string.vf_pdf_lock_owner_label)) },
            supportingText = { Text(stringResource(R.string.vf_pdf_lock_owner_hint)) },
            singleLine = true,
            visualTransformation = if (showOwnerPassword) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            trailingIcon = {
                IconButton(onClick = { showOwnerPassword = !showOwnerPassword }) {
                    Icon(painterResource(R.drawable.ic_visibility), stringResource(if (showOwnerPassword) R.string.vf_pdf_hide_password else R.string.vf_pdf_show_password))
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        Text(stringResource(R.string.vf_pdf_lock_cipher), style = MaterialTheme.typography.labelLargeEmphasized, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(256 to "AES-256", 128 to "AES-128").forEach { (bits, label) ->
                FilterChip(
                    selected = state.lockKeyLength == bits,
                    onClick = { cb.onLockKeyLengthChange(bits) },
                    label = { Text(label) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }
        Text(stringResource(R.string.vf_pdf_permissions), style = MaterialTheme.typography.labelLargeEmphasized, color = MaterialTheme.colorScheme.onSurfaceVariant)
        LockPermissionRow(stringResource(R.string.vf_pdf_perm_print), state.lockAllowPrint, cb.onLockAllowPrintChange)
        LockPermissionRow(stringResource(R.string.vf_pdf_perm_copy), state.lockAllowCopy, cb.onLockAllowCopyChange)
        LockPermissionRow(stringResource(R.string.vf_pdf_perm_fill_forms), state.lockAllowFillForms, cb.onLockAllowFillFormsChange)
        LockPermissionRow(stringResource(R.string.vf_pdf_perm_modify), state.lockAllowModify, cb.onLockAllowModifyChange)
        LockPermissionRow(stringResource(R.string.vf_pdf_perm_annotate), state.lockAllowAnnotate, cb.onLockAllowAnnotateChange)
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
        OutlinedTextField(value = state.metaTitle, onValueChange = cb.onMetaTitleChange, label = { Text(stringResource(R.string.vf_pdf_meta_title)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = state.metaAuthor, onValueChange = cb.onMetaAuthorChange, label = { Text(stringResource(R.string.vf_pdf_meta_author)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = state.metaSubject, onValueChange = cb.onMetaSubjectChange, label = { Text(stringResource(R.string.vf_pdf_meta_subject)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = state.metaKeywords, onValueChange = cb.onMetaKeywordsChange, label = { Text(stringResource(R.string.vf_pdf_meta_keywords)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = state.metaCreator, onValueChange = cb.onMetaCreatorChange, label = { Text(stringResource(R.string.vf_pdf_meta_creator)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = state.metaProducer, onValueChange = cb.onMetaProducerChange, label = { Text(stringResource(R.string.vf_pdf_meta_producer)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedButton(
            onClick = cb.onStripAllMetadata,
            enabled = state.isSourceReady && !state.isExecuting,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) {
            Icon(painterResource(R.drawable.ic_shield_image), null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.vf_pdf_meta_strip_all))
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
        label = { Text(stringResource(R.string.vf_pdf_html_label)) },
        placeholder = { Text(stringResource(R.string.vf_pdf_html_placeholder)) },
        minLines = 8,
        maxLines = 18,
        enabled = !state.isExecuting,
        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
        modifier = Modifier.fillMaxWidth(),
    )
    TextButton(
        onClick = cb.onPreviewHtml,
        enabled = state.htmlInput.isNotBlank() && !state.isExecuting,
        modifier = Modifier.heightIn(min = 48.dp),
    ) { Text(stringResource(R.string.vf_pdf_preview_output_first)) }
}

@Composable
internal fun PdfOfficePreviewPanel(state: PdfQuickToolUiState) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (state.officePreviewBitmap != null || state.isOfficeLoading) {
            PdfPreviewFrame(
                bitmap = state.officePreviewBitmap,
                isLoading = state.isOfficeLoading,
                caption = stringResource(R.string.vf_pdf_office_preview_caption),
                contentDescription = stringResource(R.string.vf_pdf_office_preview_cd),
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
                    text = state.officePreviewText.ifBlank { stringResource(R.string.vf_pdf_office_no_preview) },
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
                text = stringResource(R.string.vf_pdf_sign_disclaimer),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(12.dp),
            )
        }

        // Ink presets
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(
                AndroidColor.BLACK to stringResource(R.string.vf_pdf_color_black),
                0xFF1D4ED8.toInt() to stringResource(R.string.vf_pdf_color_blue),
                0xFFDC2626.toInt() to stringResource(R.string.vf_pdf_color_red),
                AndroidColor.WHITE to stringResource(R.string.vf_pdf_color_white),
            ).forEach { (colorInt, name) ->
                val inkDesc = stringResource(R.string.vf_pdf_ink_color_cd, name)
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { cb.onSignColorPreset(colorInt) }
                        .semantics { contentDescription = inkDesc },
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
                Text(stringResource(R.string.vf_pdf_clear_pad))
            }
            TextButton(onClick = cb.onSaveSignatureToLibrary, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.vf_pdf_save_to_library))
            }
            Spacer(Modifier.weight(1f))
            FilledTonalButton(onClick = cb.onOpenSignCanvasOverlay, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.vf_pdf_place_on_page))
            }
        }

        QuickSlider(stringResource(R.string.vf_pdf_opacity), "${state.signOpacity.roundToInt()}%", state.signOpacity, 10f..100f, cb.onSignOpacityChange)
        QuickSlider(stringResource(R.string.vf_pdf_stroke), String.format(java.util.Locale.US, "%.1f dp", state.signStrokeDp), state.signStrokeDp, 1f..12f, cb.onSignStrokeDpChange)
        QuickSlider(stringResource(R.string.vf_pdf_scale), "${state.signScalePercent.roundToInt()}%", state.signScalePercent, 50f..250f, cb.onSignScaleChange)

        Text(stringResource(R.string.vf_pdf_target_pages), style = MaterialTheme.typography.labelLargeEmphasized, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(
                SignPageTarget.FIRST to stringResource(R.string.vf_pdf_first),
                SignPageTarget.LAST to stringResource(R.string.vf_pdf_last),
                SignPageTarget.ALL to stringResource(R.string.vf_pdf_all),
                SignPageTarget.CUSTOM to stringResource(R.string.vf_pdf_custom),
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
                label = { Text(stringResource(R.string.vf_pdf_page_number_range, state.totalPages)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (state.signPagePreview != null || state.isSignPreviewLoading) {
            PdfPreviewFrame(
                bitmap = state.signPagePreview,
                isLoading = state.isSignPreviewLoading,
                caption = stringResource(R.string.vf_pdf_sign_pos_caption, state.signPosXPercent.roundToInt(), state.signPosYPercent.roundToInt()),
                contentDescription = stringResource(R.string.vf_pdf_sign_preview_cd),
                minHeightDp = 180,
                maxHeightDp = 280,
            )
        }
        QuickSlider(stringResource(R.string.vf_pdf_pos_horizontal), "${state.signPosXPercent.roundToInt()}%", state.signPosXPercent, 0f..100f) {
            cb.onSignPositionChange(it, state.signPosYPercent)
        }
        QuickSlider(stringResource(R.string.vf_pdf_pos_vertical), "${state.signPosYPercent.roundToInt()}%", state.signPosYPercent, 0f..100f) {
            cb.onSignPositionChange(state.signPosXPercent, it)
        }
        if (state.signMiniPreview != null && !state.signMiniPreview.isRecycled) {
            Image(
                bitmap = state.signMiniPreview.asImageBitmap(),
                contentDescription = stringResource(R.string.vf_pdf_sign_mini_cd),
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
                title = { Text(stringResource(R.string.vf_pdf_place_signature), style = MaterialTheme.typography.titleMediumEmphasized) },
                navigationIcon = {
                    IconButton(onClick = cb.onCloseSignCanvasOverlay, enabled = !isExecuting) {
                        Icon(painterResource(R.drawable.ic_close), contentDescription = stringResource(R.string.vf_pdf_cd_close_canvas))
                    }
                },
                actions = {
                    IconButton(onClick = cb.onSignCanvasPen, enabled = !isExecuting) {
                        Icon(painterResource(R.drawable.ic_sign_pdf), contentDescription = stringResource(R.string.vf_pdf_cd_draw_signature))
                    }
                    IconButton(onClick = cb.onSignCanvasCopy, enabled = !isExecuting) {
                        Icon(painterResource(R.drawable.ic_action_copy), contentDescription = stringResource(R.string.vf_pdf_cd_duplicate_signature))
                    }
                    IconButton(onClick = cb.onSignCanvasReuseSaved, enabled = !isExecuting) {
                        Icon(painterResource(R.drawable.ic_folder_open), contentDescription = stringResource(R.string.vf_pdf_cd_saved_signatures))
                    }
                    IconButton(onClick = cb.onSignCanvasManageSaved, enabled = !isExecuting) {
                        Icon(painterResource(R.drawable.ic_settings), contentDescription = stringResource(R.string.vf_pdf_cd_manage_signatures))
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
                        Text(stringResource(if (isExecuting) R.string.vf_pdf_exporting else R.string.vf_pdf_stamp_export))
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
