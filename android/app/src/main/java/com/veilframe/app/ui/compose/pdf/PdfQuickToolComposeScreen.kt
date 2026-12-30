@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)

package com.veilframe.app.ui.compose.pdf

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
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
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.veilframe.app.pdf.PdfPageSequenceParser
import com.veilframe.app.pdf.PdfPagePreset
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.veilframe.app.R
import com.veilframe.app.pdf.PdfQuickToolController.QuickMode
import com.veilframe.app.pdf.operations.RotationAngle
import com.veilframe.app.pdf.ui.PdfThumbnailLoader
import com.veilframe.app.ui.compose.components.VfExpressiveReveal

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
        val resolvedExecuteLabel = if (state.executeLabel == state.mode.buttonText) {
            stringResource(state.mode.buttonTextRes)
        } else {
            state.executeLabel
        }
        val resolvedSubtitle = if (state.mode == QuickMode.LOCK) {
            "AES-${state.lockKeyLength} encryption & permissions"
        } else {
            stringResource(state.mode.subtitleRes)
        }
        PdfWorkspaceScaffold(
            title = stringResource(state.mode.titleRes),
            subtitle = resolvedSubtitle,
            onBack = cb.onBack,
            showReset = !state.isExecuting && (state.hasSources ||
                (state.mode == QuickMode.HTML_TO_PDF && (state.hasHtml || state.htmlLoading))),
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
                                    (if (state.mode == QuickMode.HTML_TO_PDF) state.hasHtml else state.isSourceReady) &&
                                    (state.mode != QuickMode.DELETE || state.validDeletion) &&
                                    (state.mode != QuickMode.ROTATE || state.validRotation),
                                shapes = ButtonDefaults.shapes(),
                                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                            ) {
                                Icon(painterResource(R.drawable.ic_action_save), null, Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(if (state.isExecuting) stringResource(R.string.vf_pdf_processing) else resolvedExecuteLabel)
                            }
                        }
                    }
                }
            },
        ) { _ ->
            val motion = MaterialTheme.motionScheme
            AnimatedContent(
                targetState = needsPicker,
                transitionSpec = {
                    fadeIn(motion.defaultEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec())
                },
                label = "pdf_quick_mode",
            ) { showPicker ->
            if (showPicker) {
                val (prompt, body, icon) = when (state.mode) {
                    QuickMode.MERGE -> Triple(stringResource(R.string.vf_pdf_pick_merge_title), stringResource(R.string.vf_pdf_pick_merge_body), R.drawable.ic_tab_bundle)
                    QuickMode.IMAGE_TO_PDF -> Triple(stringResource(R.string.vf_pdf_pick_images_title), stringResource(R.string.vf_pdf_pick_images_body), R.drawable.ic_tab_image)
                    QuickMode.DOC_TO_PDF -> Triple(stringResource(R.string.vf_pdf_pick_office_title), stringResource(R.string.vf_pdf_pick_office_body), R.drawable.ic_pdf_file)
                    QuickMode.SIGN -> Triple(stringResource(R.string.vf_pdf_pick_sign_title), stringResource(R.string.vf_pdf_pick_sign_body), R.drawable.ic_sign_pdf)
                    else -> Triple(stringResource(R.string.vf_pdf_pick_default_title), stringResource(state.mode.subtitleRes), R.drawable.ic_pdf_file)
                }
                PdfEmptyPickerState(
                    iconRes = icon,
                    title = prompt,
                    body = body,
                    primaryLabel = when (state.mode) {
                        QuickMode.IMAGE_TO_PDF -> stringResource(R.string.vf_pdf_choose_images)
                        QuickMode.DOC_TO_PDF -> stringResource(R.string.vf_pdf_choose_document)
                        else -> stringResource(R.string.vf_pdf_choose_pdf)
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
                    VfExpressiveReveal(visible = state.restoreReviewWarning) {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.6f),
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = stringResource(R.string.vf_pdf_restore_warning),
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

                    // Show explicit inspection progress instead of leaving a blank pane.
                    if (!state.isSourceReady && state.primaryPdfUri != null &&
                        state.mode != QuickMode.DOC_TO_PDF
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            LoadingIndicator(modifier = Modifier.size(40.dp))
                            Text(
                                text = stringResource(R.string.vf_pdf_inspecting_source),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        return@Column
                    }

                    val previewSource = when (state.mode) {
                        QuickMode.COMPRESS, QuickMode.LOCK, QuickMode.METADATA -> true
                        QuickMode.PDF_TO_IMAGE -> state.pdfToImagePageScope == PdfToImagePageScope.ALL
                        else -> false
                    }
                    if (previewSource && state.isSourceReady) {
                        state.primaryPdfUri?.let { uri ->
                            TextButton(onClick = { cb.onPreviewPage(uri, 0) }, enabled = !state.isExecuting,
                                modifier = Modifier.heightIn(min = 48.dp)) {
                                Text(stringResource(R.string.vf_pdf_preview_source_first))
                            }
                        }
                    }
                    when (state.mode) {
                        QuickMode.MERGE -> PdfQuickMergePanel(state, isMergeMode = true, thumbnailLoader, cb)
                        QuickMode.IMAGE_TO_PDF -> {
                            PdfQuickMergePanel(state, isMergeMode = false, thumbnailLoader, cb)
                            ImageToPdfOptionsPanel(state, cb)
                        }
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
                                text = stringResource(R.string.vf_pdf_fill_forms_hint, resolvedExecuteLabel),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(14.dp),
                            )
                        }
                        QuickMode.PDF_TO_IMAGE -> PdfToImagePanel(state, thumbnailLoader, cb)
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
                SplitMode.ALL to stringResource(R.string.vf_pdf_all_pages),
                SplitMode.SELECTED to stringResource(R.string.vf_pdf_selected),
                SplitMode.RANGES to stringResource(R.string.vf_pdf_custom_ranges),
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
                label = { Text(stringResource(R.string.vf_pdf_ranges_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            SplitMode.SELECTED -> {
                Text(stringResource(R.string.vf_pdf_selected_of_total, state.splitSelectedPages.size, state.totalPages), style = MaterialTheme.typography.labelLargeEmphasized)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { cb.onSplitSelectPreset(PdfPagePreset.ALL.pages(state.totalPages)) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.vf_pdf_all)) }
                    TextButton(onClick = { cb.onSplitSelectPreset(PdfPagePreset.ODD.pages(state.totalPages)) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.vf_pdf_odd)) }
                    TextButton(onClick = { cb.onSplitSelectPreset(PdfPagePreset.EVEN.pages(state.totalPages)) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.vf_pdf_even)) }
                    TextButton(onClick = cb.onSplitInvert, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.vf_pdf_invert)) }
                    TextButton(onClick = { cb.onSplitSelectPreset(PdfPagePreset.CLEAR.pages(state.totalPages)) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.vf_pdf_clear)) }
                }
            }
            SplitMode.ALL -> Text(
                pluralStringResource(R.plurals.vf_pdf_split_all_hint, state.totalPages, state.totalPages),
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
        Text(stringResource(R.string.vf_pdf_rotation_angle), style = MaterialTheme.typography.labelLargeEmphasized, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
            TextButton(onClick = { cb.onRotateSelectPreset(PdfPagePreset.ALL.pages(state.totalPages)) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.vf_pdf_all)) }
            TextButton(onClick = { cb.onRotateSelectPreset(PdfPagePreset.ODD.pages(state.totalPages)) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.vf_pdf_odd)) }
            TextButton(onClick = { cb.onRotateSelectPreset(PdfPagePreset.EVEN.pages(state.totalPages)) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.vf_pdf_even)) }
            TextButton(onClick = { cb.onRotateSelectPreset(PdfPagePreset.CLEAR.pages(state.totalPages)) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.vf_pdf_clear)) }
        }
        Text(
            text = if (state.validRotation) stringResource(R.string.vf_pdf_selected_of_total, state.rotateSelectedPages.size, state.totalPages)
                else stringResource(R.string.vf_pdf_rotate_select_pages),
            style = MaterialTheme.typography.bodyMedium,
        )
        PdfPageSelectionGrid(
            uri = state.primaryPdfUri,
            pages = pages,
            rotationDegrees = state.rotateAngle.degrees,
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
            if (state.deletedPages.size == state.totalPages) stringResource(R.string.vf_pdf_delete_min_one)
            else stringResource(R.string.vf_pdf_delete_marked_hint, state.deletedPages.size),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { cb.onDeleteSelectPreset(PdfPagePreset.ODD.pages(state.totalPages)) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.vf_pdf_odd)) }
            TextButton(onClick = { cb.onDeleteSelectPreset(PdfPagePreset.EVEN.pages(state.totalPages)) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.vf_pdf_even)) }
            TextButton(onClick = { cb.onDeleteSelectPreset(PdfPagePreset.ALL.pages(state.totalPages)) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.vf_pdf_all)) }
            TextButton(onClick = { cb.onDeleteSelectPreset(PdfPagePreset.CLEAR.pages(state.totalPages)) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.vf_pdf_clear)) }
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
                label = { Text(stringResource(R.string.vf_pdf_visual_grid)) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
            FilterChip(
                selected = state.reorderMode == ReorderMode.MANUAL,
                onClick = { cb.onReorderModeChange(ReorderMode.MANUAL) },
                label = { Text(stringResource(R.string.vf_pdf_manual_order)) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
        if (state.reorderMode == ReorderMode.MANUAL) {
            OutlinedTextField(
                value = state.manualOrderText,
                onValueChange = cb.onManualOrderTextChange,
                label = { Text(stringResource(R.string.vf_pdf_page_sequence_label)) },
                isError = order.isEmpty(),
                supportingText = {
                    if (order.isEmpty()) Text(stringResource(R.string.vf_pdf_page_sequence_error))
                    else Text(pluralStringResource(R.plurals.vf_pdf_page_sequence_ok, order.size, order.size))
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = cb.onApplyManualOrder, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.vf_pdf_apply)) }
                TextButton(onClick = cb.onReversePageOrder, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.vf_pdf_reverse)) }
                TextButton(onClick = cb.onResetPageOrder, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.vf_pdf_reset)) }
                TextButton(onClick = cb.onReorderPresetOdd, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.vf_pdf_odd_first)) }
                TextButton(onClick = cb.onReorderPresetEven, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.vf_pdf_even_first)) }
            }
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = cb.onReversePageOrder, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.vf_pdf_reverse)) }
                TextButton(onClick = cb.onResetPageOrder, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.vf_pdf_reset)) }
                TextButton(onClick = cb.onReorderPresetOdd, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.vf_pdf_odd_first)) }
                TextButton(onClick = cb.onReorderPresetEven, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.vf_pdf_even_first)) }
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
