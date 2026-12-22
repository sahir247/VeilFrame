@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)

package com.veilframe.app.ui.compose.pdf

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.veilframe.app.pdf.PdfPageSequenceParser
import com.veilframe.app.pdf.PdfPagePreset
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.veilframe.app.R
import com.veilframe.app.pdf.PdfQuickToolController.QuickMode
import com.veilframe.app.pdf.operations.RotationAngle
import com.veilframe.app.pdf.ui.PdfThumbnailLoader

/**
 * Pure M3 Expressive (`1.5.0-beta02`) PDF Quick Tool workspace covering all 14 modes.
 * Only hardware canvas views (`SignaturePadView`, `PdfSignCanvasView`) stay in `AndroidView`.
 */
@Composable
fun PdfQuickToolComposeScreen(
    state: PdfQuickToolUiState,
    thumbnailLoader: PdfThumbnailLoader,
    cb: PdfQuickToolCallbacks,
) {
    val needsPicker = state.mode != QuickMode.HTML_TO_PDF && !state.hasSources

    Box(modifier = Modifier.fillMaxSize()) {
        PdfWorkspaceScaffold(
            title = state.mode.title,
            subtitle = state.mode.subtitle,
            onBack = cb.onBack,
            showReset = !state.isExecuting && (state.hasSources ||
                (state.mode == QuickMode.HTML_TO_PDF && state.htmlInput.isNotBlank())),
            onReset = cb.onReset,
            bottomBar = {
                if (!needsPicker) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        tonalElevation = 2.dp,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .navigationBarsPadding()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                        ) {
                            Button(
                                onClick = cb.onExecute,
                                enabled = !state.isExecuting &&
                                    (state.mode == QuickMode.HTML_TO_PDF || state.isSourceReady) &&
                                    (state.mode != QuickMode.DELETE || state.validDeletion),
                                shapes = ButtonDefaults.shapes(),
                                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                            ) {
                                Icon(painterResource(R.drawable.ic_action_save), null, Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(if (state.isExecuting) "Processing…" else state.executeLabel)
                            }
                        }
                    }
                }
            },
        ) { _ ->
            if (needsPicker) {
                val (prompt, body, icon) = when (state.mode) {
                    QuickMode.MERGE -> Triple("Select PDFs to Merge", "Choose 2 or more PDFs to combine or interleave page by page.", R.drawable.ic_tab_bundle)
                    QuickMode.IMAGE_TO_PDF -> Triple("Select Images", "Choose one or more photos to compile into a PDF document.", R.drawable.ic_tab_image)
                    QuickMode.DOC_TO_PDF -> Triple("Select Office Document", "Pick a DOCX, XLSX, PPTX, or TXT file to convert offline.", R.drawable.ic_pdf_file)
                    QuickMode.SIGN -> Triple("Select PDF to Sign", "Pick a PDF to place a drawn visual ink stamp.", R.drawable.ic_sign_pdf)
                    else -> Triple("Select PDF Document", state.mode.subtitle, R.drawable.ic_pdf_file)
                }
                PdfEmptyPickerState(
                    iconRes = icon,
                    title = prompt,
                    body = body,
                    primaryLabel = when (state.mode) {
                        QuickMode.IMAGE_TO_PDF -> "Choose Images"
                        QuickMode.DOC_TO_PDF -> "Choose Document"
                        else -> "Choose PDF"
                    },
                    onPickPrimary = cb.onPickSources,
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (state.restoreReviewWarning) {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.6f),
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = "Restored draft no longer matches the selected source. Review and pick again.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(12.dp),
                            )
                        }
                    }

                    if (state.mode != QuickMode.HTML_TO_PDF && state.mode != QuickMode.MERGE && state.mode != QuickMode.IMAGE_TO_PDF) {
                        PdfDocumentSummaryRow(
                            fileName = state.primaryDocName,
                            meta = state.primaryDocMeta,
                            onChange = cb.onPickSources,
                            enabled = !state.isExecuting,
                        )
                    }

                    // No placeholder pages or previous document controls during inspection.
                    if (!state.isSourceReady && state.primaryPdfUri != null &&
                        state.mode != QuickMode.DOC_TO_PDF
                    ) return@Column

                    when (state.mode) {
                        QuickMode.MERGE -> PdfQuickMergePanel(state, isMergeMode = true, thumbnailLoader, cb)
                        QuickMode.IMAGE_TO_PDF -> PdfQuickMergePanel(state, isMergeMode = false, thumbnailLoader, cb)
                        QuickMode.SPLIT -> SplitModePanel(state, thumbnailLoader, cb)
                        QuickMode.COMPRESS -> PdfCompressPanel(state, cb)
                        QuickMode.ROTATE -> RotatePanel(state, thumbnailLoader, cb)
                        QuickMode.DELETE -> DeletePanel(state, thumbnailLoader, cb)
                        QuickMode.REORDER -> ReorderPanel(state, thumbnailLoader, cb)
                        QuickMode.LOCK -> PdfLockPanel(state, cb)
                        QuickMode.METADATA -> PdfMetadataPanel(state, cb)
                        QuickMode.HTML_TO_PDF -> PdfHtmlInputPanel(state, cb)
                        QuickMode.DOC_TO_PDF -> PdfOfficePreviewPanel(state)
                        QuickMode.SIGN -> PdfQuickSignPanel(state, cb)
                        QuickMode.FILL_FORMS -> Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = "Tap '${state.executeLabel}' below to inspect and edit interactive AcroForm fields.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(14.dp),
                            )
                        }
                        QuickMode.PDF_TO_IMAGE -> Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = "Exports every page of this PDF as images packed into a ZIP archive.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(14.dp),
                            )
                        }
                    }
                }
            }
        }

        if (state.showSignCanvasOverlay) {
            PdfSignCanvasOverlayScreen(isExecuting = state.isExecuting, cb = cb)
        }
    }
}

@Composable
private fun SplitModePanel(state: PdfQuickToolUiState, thumbnailLoader: PdfThumbnailLoader, cb: PdfQuickToolCallbacks) {
    val pages = remember(state.totalPages) { (1..state.totalPages).toList() }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(
                SplitMode.ALL to "All pages",
                SplitMode.SELECTED to "Selected",
                SplitMode.RANGES to "Custom ranges",
            ).forEach { (mode, label) ->
                FilterChip(
                    selected = state.splitMode == mode,
                    onClick = { cb.onSplitModeChange(mode) },
                    label = { Text(label) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }
        when (state.splitMode) {
            SplitMode.RANGES -> OutlinedTextField(
                value = state.splitRangesText,
                onValueChange = cb.onSplitRangesTextChange,
                label = { Text("Ranges (e.g. 1-2, 3-5)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            SplitMode.SELECTED -> {
                Text("${state.splitSelectedPages.size} of ${state.totalPages} selected", style = MaterialTheme.typography.labelLargeEmphasized)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { cb.onSplitSelectPreset(PdfPagePreset.ALL.pages(state.totalPages)) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("All") }
                    TextButton(onClick = { cb.onSplitSelectPreset(PdfPagePreset.ODD.pages(state.totalPages)) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Odd") }
                    TextButton(onClick = { cb.onSplitSelectPreset(PdfPagePreset.EVEN.pages(state.totalPages)) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Even") }
                    TextButton(onClick = cb.onSplitInvert, modifier = Modifier.heightIn(min = 48.dp)) { Text("Invert") }
                    TextButton(onClick = { cb.onSplitSelectPreset(PdfPagePreset.CLEAR.pages(state.totalPages)) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Clear") }
                }
            }
            SplitMode.ALL -> Text(
                "All ${state.totalPages} pages will be split into separate PDFs.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        PdfPageSelectionGrid(
            uri = state.primaryPdfUri,
            pages = pages,
            selectedPages = state.splitSelectedPages,
            isDeleteMode = false,
            isReorderMode = false,
            thumbnailLoader = thumbnailLoader,
            onToggle = cb.onSplitTogglePage,
            onPreview = cb.onPreviewPage,
        )
    }
}

@Composable
private fun RotatePanel(state: PdfQuickToolUiState, thumbnailLoader: PdfThumbnailLoader, cb: PdfQuickToolCallbacks) {
    val pages = remember(state.totalPages) { (1..state.totalPages).toList() }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Rotation angle", style = MaterialTheme.typography.labelLargeEmphasized, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(
                RotationAngle.ROTATE_90 to "90°",
                RotationAngle.ROTATE_180 to "180°",
                RotationAngle.ROTATE_270 to "270°",
            ).forEach { (angle, label) ->
                FilterChip(
                    selected = state.rotateAngle == angle,
                    onClick = { cb.onRotateAngleChange(angle) },
                    label = { Text(label) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { cb.onRotateSelectPreset(PdfPagePreset.ALL.pages(state.totalPages)) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("All") }
            TextButton(onClick = { cb.onRotateSelectPreset(PdfPagePreset.ODD.pages(state.totalPages)) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Odd") }
            TextButton(onClick = { cb.onRotateSelectPreset(PdfPagePreset.EVEN.pages(state.totalPages)) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Even") }
            TextButton(onClick = { cb.onRotateSelectPreset(PdfPagePreset.CLEAR.pages(state.totalPages)) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Clear") }
        }
        PdfPageSelectionGrid(
            uri = state.primaryPdfUri,
            pages = pages,
            selectedPages = state.rotateSelectedPages,
            isDeleteMode = false,
            isReorderMode = false,
            thumbnailLoader = thumbnailLoader,
            onToggle = cb.onRotateTogglePage,
            onPreview = cb.onPreviewPage,
        )
    }
}

@Composable
private fun DeletePanel(state: PdfQuickToolUiState, thumbnailLoader: PdfThumbnailLoader, cb: PdfQuickToolCallbacks) {
    val pages = remember(state.totalPages) { (1..state.totalPages).toList() }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            if (state.deletedPages.size == state.totalPages) "Keep at least one page in this document."
            else "Tap pages to mark for removal (${state.deletedPages.size} marked).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { cb.onDeleteSelectPreset(PdfPagePreset.ODD.pages(state.totalPages)) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Odd") }
            TextButton(onClick = { cb.onDeleteSelectPreset(PdfPagePreset.EVEN.pages(state.totalPages)) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Even") }
            TextButton(onClick = { cb.onDeleteSelectPreset(PdfPagePreset.ALL.pages(state.totalPages)) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("All") }
            TextButton(onClick = { cb.onDeleteSelectPreset(PdfPagePreset.CLEAR.pages(state.totalPages)) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Clear") }
        }
        PdfPageSelectionGrid(
            uri = state.primaryPdfUri,
            pages = pages,
            selectedPages = state.deletedPages,
            isDeleteMode = true,
            isReorderMode = false,
            thumbnailLoader = thumbnailLoader,
            onToggle = cb.onDeleteTogglePage,
            onPreview = cb.onPreviewPage,
        )
    }
}

@Composable
private fun ReorderPanel(state: PdfQuickToolUiState, thumbnailLoader: PdfThumbnailLoader, cb: PdfQuickToolCallbacks) {
    val order = remember(state.reorderMode, state.pageOrder, state.totalPages, state.manualOrderText) {
        PdfPageSequenceParser.resolveOrder(
            state.totalPages, state.pageOrder,
            state.manualOrderText.takeIf { state.reorderMode == ReorderMode.MANUAL },
        )
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            FilterChip(
                selected = state.reorderMode == ReorderMode.VISUAL,
                onClick = { cb.onReorderModeChange(ReorderMode.VISUAL) },
                label = { Text("Visual grid") },
                modifier = Modifier.heightIn(min = 48.dp),
            )
            FilterChip(
                selected = state.reorderMode == ReorderMode.MANUAL,
                onClick = { cb.onReorderModeChange(ReorderMode.MANUAL) },
                label = { Text("Manual order") },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
        if (state.reorderMode == ReorderMode.MANUAL) {
            OutlinedTextField(
                value = state.manualOrderText,
                onValueChange = cb.onManualOrderTextChange,
                label = { Text("Page sequence (e.g. 3, 1, 2)") },
                isError = order.isEmpty(),
                supportingText = {
                    if (order.isEmpty()) Text("Use unique page numbers within this document.")
                    else Text("All " + order.size + " pages will be kept. Unlisted pages follow in their current order.")
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = cb.onApplyManualOrder, modifier = Modifier.heightIn(min = 48.dp)) { Text("Apply") }
                TextButton(onClick = cb.onReversePageOrder, modifier = Modifier.heightIn(min = 48.dp)) { Text("Reverse") }
                TextButton(onClick = cb.onResetPageOrder, modifier = Modifier.heightIn(min = 48.dp)) { Text("Reset") }
                TextButton(onClick = cb.onReorderPresetOdd, modifier = Modifier.heightIn(min = 48.dp)) { Text("Odd first") }
                TextButton(onClick = cb.onReorderPresetEven, modifier = Modifier.heightIn(min = 48.dp)) { Text("Even first") }
            }
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = cb.onReversePageOrder, modifier = Modifier.heightIn(min = 48.dp)) { Text("Reverse") }
                TextButton(onClick = cb.onResetPageOrder, modifier = Modifier.heightIn(min = 48.dp)) { Text("Reset") }
                TextButton(onClick = cb.onReorderPresetOdd, modifier = Modifier.heightIn(min = 48.dp)) { Text("Odd first") }
                TextButton(onClick = cb.onReorderPresetEven, modifier = Modifier.heightIn(min = 48.dp)) { Text("Even first") }
            }
        }
        PdfPageSelectionGrid(
            uri = state.primaryPdfUri,
            pages = order,
            selectedPages = emptySet(),
            isDeleteMode = false,
            isReorderMode = true,
            thumbnailLoader = thumbnailLoader,
            onToggle = {},
            onMove = cb.onMovePageOrder,
            onPreview = cb.onPreviewPage,
        )
    }
}
