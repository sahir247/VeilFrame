@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)

package com.veilframe.app.ui.compose.pdf

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import com.veilframe.app.ui.compose.components.VfExpressiveReveal
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.veilframe.app.R
import com.veilframe.app.pdf.operations.ImageFormat
import com.veilframe.app.pdf.ui.PdfThumbnailLoader
import com.veilframe.app.ui.compose.components.VfDpiSelectorSection

data class PdfExtractPagesUiState(
    val hasDocument: Boolean = false,
    val pdfUri: Uri? = null,
    val fileName: String = "document.pdf",
    val meta: String = "",
    val totalPages: Int = 0,
    val selectedPages: Set<Int> = emptySet(),
    val rangeText: String = "",
    val isImageMode: Boolean = false,
    val imageFormat: ImageFormat = ImageFormat.WEBP,
    val dpi: Int = 150,
    val isExtracting: Boolean = false,
)

@Composable
fun PdfExtractPagesComposeScreen(
    state: PdfExtractPagesUiState,
    thumbnailLoader: PdfThumbnailLoader,
    onBack: () -> Unit,
    onReset: () -> Unit,
    onPickPdf: () -> Unit,
    onPreviewPage: (Int) -> Unit,
    onRangeTextChange: (String) -> Unit,
    onTogglePage: (Int) -> Unit,
    onSelectAll: () -> Unit,
    onDeselectAll: () -> Unit,
    onSelectPreset: (Set<Int>) -> Unit,
    onImageModeChange: (Boolean) -> Unit,
    onImageFormatChange: (ImageFormat) -> Unit,
    onDpiChange: (Int) -> Unit,
    onExecute: () -> Unit,
) {
    PdfWorkspaceScaffold(
        title = stringResource(R.string.vf_pdf_ep_title),
        subtitle = stringResource(R.string.vf_pdf_ep_sub),
        onBack = onBack,
        showReset = !state.isExtracting && state.hasDocument,
        onReset = onReset,
    ) { isWide ->
        val motion = MaterialTheme.motionScheme
        AnimatedContent(
            targetState = state.hasDocument,
            transitionSpec = {
                fadeIn(motion.defaultEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec())
            },
            label = "pdf_ep_mode",
        ) { hasDoc ->
        if (!hasDoc) {
            PdfEmptyPickerState(
                iconRes = R.drawable.ic_file_download,
                title = stringResource(R.string.vf_pdf_ep_title),
                body = stringResource(R.string.vf_pdf_ep_body),
                primaryLabel = stringResource(R.string.vf_pdf_choose_pdf),
                onPickPrimary = onPickPdf,
            )
        } else {
            val editable = state.totalPages > 0 && !state.isExtracting
            val invalidRange = state.rangeText.isNotBlank() && state.selectedPages.isEmpty()
            val controlsColumn: @Composable (Modifier) -> Unit = { mod ->
                Column(modifier = mod, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    PdfDocumentSummaryRow(
                        fileName = state.fileName,
                        meta = state.meta,
                        onChange = onPickPdf,
                        enabled = !state.isExtracting,
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.vf_pdf_selected_of_total, state.selectedPages.size, state.totalPages),
                            style = MaterialTheme.typography.titleSmallEmphasized.copy(fontFeatureSettings = "tnum"),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onSelectAll, enabled = editable, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.vf_pdf_all))
                        }
                        TextButton(onClick = onDeselectAll, enabled = editable, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.vf_pdf_ep_none))
                        }
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        FilterChip(
                            enabled = editable,
                            selected = state.selectedPages == setOf(1),
                            onClick = { if (state.totalPages >= 1) onSelectPreset(setOf(1)) },
                            label = { Text(stringResource(R.string.vf_pdf_first)) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                        FilterChip(
                            enabled = editable,
                            selected = false,
                            onClick = { onSelectPreset((1..state.totalPages step 2).toSet()) },
                            label = { Text(stringResource(R.string.vf_pdf_odd)) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                        FilterChip(
                            enabled = editable,
                            selected = false,
                            onClick = { onSelectPreset((2..state.totalPages step 2).toSet()) },
                            label = { Text(stringResource(R.string.vf_pdf_even)) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }

                    OutlinedTextField(
                        value = state.rangeText,
                        onValueChange = onRangeTextChange,
                        isError = invalidRange,
                        supportingText = if (invalidRange) {
                            { Text(stringResource(R.string.vf_pdf_to_img_ranges_error, state.totalPages)) }
                        } else null,
                        label = { Text(stringResource(R.string.vf_pdf_ep_range_label)) },
                        singleLine = true,
                        enabled = editable,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Text(
                        text = stringResource(R.string.vf_pdf_ep_output_fmt),
                        style = MaterialTheme.typography.labelLargeEmphasized,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        FilterChip(
                            enabled = editable,
                            selected = !state.isImageMode,
                            onClick = { onImageModeChange(false) },
                            label = { Text(stringResource(R.string.vf_pdf_document_label)) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                        FilterChip(
                            enabled = editable,
                            selected = state.isImageMode,
                            onClick = { onImageModeChange(true) },
                            label = { Text(stringResource(R.string.vf_pdf_images_label)) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }

                    VfExpressiveReveal(visible = state.isImageMode) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                listOf(
                                    ImageFormat.WEBP to "WebP",
                                    ImageFormat.PNG to "PNG",
                                    ImageFormat.JPEG to "JPEG",
                                ).forEach { (fmt, label) ->
                                    FilterChip(
                                        enabled = editable,
                                        selected = state.imageFormat == fmt,
                                        onClick = { onImageFormatChange(fmt) },
                                        label = { Text(label) },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    )
                                }
                            }
                            VfDpiSelectorSection(
                                label = stringResource(R.string.vf_pdf_resolution),
                                selectedDpi = state.dpi,
                                includeDefaultOption = false,
                                enabled = !state.isExtracting,
                                onDpiSelected = { dpi -> if (dpi != null) onDpiChange(dpi) },
                            )
                            Text(
                                text = stringResource(R.string.vf_pdf_to_img_annot_note),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            val extractCtaButton: @Composable (Modifier) -> Unit = { mod ->
                Button(
                    onClick = onExecute,
                    enabled = editable && state.selectedPages.isNotEmpty(),
                    shapes = ButtonDefaults.shapes(),
                    modifier = mod.fillMaxWidth().heightIn(min = 52.dp),
                ) {
                    Icon(painterResource(R.drawable.ic_action_save), null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        stringResource(
                            when {
                                state.isExtracting -> R.string.vf_pdf_ep_extracting
                                state.isImageMode -> R.string.vf_pdf_ep_cta_images
                                else -> R.string.vf_pdf_ep_cta_pdf
                            },
                        ),
                    )
                }
            }

            val pages = remember(state.totalPages) { (1..state.totalPages).toList() }
            val pageThumbnailItems: LazyGridScope.() -> Unit = {
                val uri = state.pdfUri
                items(pages, key = { it }) { pageNumber ->
                    val selected = pageNumber in state.selectedPages
                    var thumb by remember(uri, pageNumber) { mutableStateOf<Bitmap?>(null) }
                    LaunchedEffect(uri, pageNumber) {
                        thumb = if (uri != null) {
                            thumbnailLoader.loadPageThumbnail(uri, pageNumber - 1, 240, useCache = true)
                        } else null
                    }
                    val selectedBorder by animateDpAsState(
                        targetValue = if (selected) 2.5.dp else 1.dp,
                        animationSpec = motion.fastSpatialSpec(),
                        label = "ep_border",
                    )
                    val pageCd = stringResource(
                        if (selected) R.string.vf_ds_page_selected_cd else R.string.vf_ds_page_cd,
                        pageNumber,
                    )
                    Box(
                        modifier = Modifier
                            .aspectRatio(0.76f)
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerLow)
                            .border(
                                width = selectedBorder,
                                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                shape = RoundedCornerShape(14.dp),
                            )
                            .clickable(enabled = !state.isExtracting) { onTogglePage(pageNumber) },
                    ) {
                        if (thumb != null && !thumb!!.isRecycled) {
                            Image(
                                bitmap = thumb!!.asImageBitmap(),
                                contentDescription = pageCd,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            Icon(
                                painter = painterResource(R.drawable.ic_pdf_file),
                                contentDescription = pageCd,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(28.dp).align(Alignment.Center),
                            )
                        }
                        Surface(
                            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                            shape = CircleShape,
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(6.dp),
                        ) {
                            Text(
                                text = "$pageNumber",
                                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                        IconButton(
                            onClick = { onPreviewPage(pageNumber - 1) },
                            enabled = editable,
                            modifier = Modifier.align(Alignment.TopStart).size(48.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_visibility),
                                contentDescription = stringResource(R.string.vf_pdf_cd_preview_page, pageNumber),
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape)
                                    .padding(6.dp).size(20.dp),
                            )
                        }
                        if (selected) {
                            Icon(
                                painter = painterResource(R.drawable.ic_check_circle),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .size(22.dp)
                                    .align(Alignment.TopEnd)
                                    .padding(4.dp),
                            )
                        }
                    }
                }
            }

            if (isWide) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .navigationBarsPadding()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 104.dp),
                        contentPadding = PaddingValues(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1.2f).fillMaxSize(),
                        content = pageThumbnailItems,
                    )
                    Column(
                        modifier = Modifier.weight(0.8f).fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        controlsColumn(Modifier.weight(1f).verticalScroll(rememberScrollState()))
                        extractCtaButton(Modifier)
                    }
                }
            } else {
                // Single unified scroll container avoids capping controls at a fixed height
                // (which truncated WebP/PNG/JPEG + DPI chips when Images mode expanded).
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .navigationBarsPadding(),
                ) {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 104.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth().weight(1f),
                    ) {
                        item(key = "ep_controls", span = { GridItemSpan(maxLineSpan) }) {
                            controlsColumn(Modifier.fillMaxWidth().padding(bottom = 8.dp))
                        }
                        pageThumbnailItems()
                    }
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        tonalElevation = 2.dp,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Box(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                            extractCtaButton(Modifier)
                        }
                    }
                }
            }
        }
        }
    }
}
