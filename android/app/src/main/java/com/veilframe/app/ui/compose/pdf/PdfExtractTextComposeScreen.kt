@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)

package com.veilframe.app.ui.compose.pdf

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.veilframe.app.R
import com.veilframe.app.ui.compose.components.VfDpiSelectorSection
import com.veilframe.app.ui.compose.components.VfExpressiveReveal
import com.veilframe.app.ui.compose.components.VfProgressSection
import com.veilframe.app.ui.compose.components.VfStatusBadge
import com.veilframe.app.ui.compose.components.VfStatusTone

data class PdfExtractTextUiState(
    val title: String = "Extract Text & OCR",
    val subtitle: String = "PDF or images to TXT, Word, Excel, or Searchable PDF",
    val hasSource: Boolean = false,
    val sourceIsImages: Boolean = false,
    val sourceDisplayName: String = "",
    val sourceMeta: String = "",
    val previewBitmap: Bitmap? = null,
    val previewPageIndex: Int = 0,
    val previewPageCount: Int = 0,
    val isLoadingPreview: Boolean = false,
    val ocrDpi: Int? = null,
    val showPageRange: Boolean = false,
    val pageRangeText: String = "",
    val engineLabel: String = "Google ML Kit (Default)",
    val scriptLabel: String = "Latin",
    val isLoading: Boolean = false,
    val loadingStatus: String = "",
    val progressPercent: Int = 0,
    val bannerTitle: String? = null,
    val bannerBody: String = "",
    val bannerActionLabel: String = "Run OCR",
    val hasResults: Boolean = false,
    val statsLine: String = "",
    val warningsText: String = "",
    val tableCount: Int = 0,
    val tablePreview: String = "",
    val extractedText: String = "",
)

@Composable
fun PdfExtractTextComposeScreen(
    state: PdfExtractTextUiState,
    onBack: () -> Unit,
    onReset: () -> Unit,
    onPickPdf: () -> Unit,
    onPickImages: () -> Unit,
    onChangeSource: () -> Unit,
    onChooseEngine: () -> Unit,
    onChooseScript: () -> Unit,
    onOcrDpiChange: (Int?) -> Unit = {},
    onPrevPreviewPage: () -> Unit = {},
    onNextPreviewPage: () -> Unit = {},
    onPageRangeChange: (String) -> Unit,
    onRunPrimaryOcr: () -> Unit,
    onForceOcr: () -> Unit,
    onCopyText: () -> Unit,
    onSaveTxt: () -> Unit,
    onSaveDocx: () -> Unit,
    onSaveXlsx: () -> Unit,
    onSaveSearchablePdf: () -> Unit,
) {
    PdfWorkspaceScaffold(
        title = state.title,
        subtitle = state.subtitle,
        onBack = onBack,
        showReset = !state.isLoading && state.hasSource,
        onReset = onReset,
    ) { _ ->
        val motion = MaterialTheme.motionScheme
        AnimatedContent(
            targetState = state.hasSource,
            transitionSpec = {
                fadeIn(motion.defaultEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec())
            },
            label = "pdf_ext_mode",
        ) { hasSource ->
            if (!hasSource) {
                PdfEmptyPickerState(
                    iconRes = R.drawable.ic_toc,
                    title = state.title,
                    body = stringResource(R.string.vf_pdf_ext_body),
                    primaryLabel = stringResource(R.string.vf_pdf_choose_pdf),
                    onPickPrimary = onPickPdf,
                    secondaryLabel = stringResource(R.string.vf_pdf_ext_choose_images),
                    onPickSecondary = onPickImages,
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .navigationBarsPadding()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    PdfDocumentSummaryRow(
                        fileName = state.sourceDisplayName,
                        meta = state.sourceMeta,
                        onChange = onChangeSource,
                        enabled = !state.isLoading,
                    )

                    if (state.previewBitmap != null || state.isLoadingPreview) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            PdfPreviewFrame(
                                bitmap = state.previewBitmap,
                                isLoading = state.isLoadingPreview,
                                caption = if (state.previewPageCount > 0) {
                                    "Page ${state.previewPageIndex + 1} of ${state.previewPageCount}"
                                } else null,
                                contentDescription = stringResource(R.string.vf_pdf_ext_preview_cd),
                                minHeightDp = 160,
                                maxHeightDp = 260,
                            )
                            if (state.previewPageCount > 1) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center,
                                ) {
                                    IconButton(
                                        onClick = onPrevPreviewPage,
                                        enabled = !state.isLoading && state.previewPageIndex > 0,
                                    ) {
                                        Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = stringResource(R.string.vf_pdf_ext_prev_page_cd))
                                    }
                                    Text(
                                        text = "Page ${state.previewPageIndex + 1} / ${state.previewPageCount}",
                                        style = MaterialTheme.typography.labelLargeEmphasized.copy(fontFeatureSettings = "tnum"),
                                        modifier = Modifier.padding(horizontal = 12.dp),
                                    )
                                    IconButton(
                                        onClick = onNextPreviewPage,
                                        enabled = !state.isLoading && state.previewPageIndex < state.previewPageCount - 1,
                                    ) {
                                        Icon(painterResource(R.drawable.ic_arrow_forward), contentDescription = stringResource(R.string.vf_pdf_ext_next_page_cd))
                                    }
                                }
                            }
                        }
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        OutlinedButton(
                            onClick = onChooseEngine,
                            enabled = !state.isLoading,
                            contentPadding = PaddingValues(horizontal = 12.dp),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.vf_pdf_ext_engine, state.engineLabel))
                        }
                        OutlinedButton(
                            onClick = onChooseScript,
                            enabled = !state.isLoading,
                            contentPadding = PaddingValues(horizontal = 12.dp),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.vf_pdf_ext_script, state.scriptLabel))
                        }
                    }

                    VfExpressiveReveal(visible = !state.sourceIsImages) {
                        VfDpiSelectorSection(
                            label = stringResource(R.string.vf_pdf_ext_ocr_dpi),
                            selectedDpi = state.ocrDpi,
                            presets = listOf(150, 200, 300),
                            minDpi = 36,
                            maxDpi = 360,
                            includeDefaultOption = true,
                            enabled = !state.isLoading,
                            helperText = stringResource(R.string.vf_pdf_ext_ocr_dpi_hint),
                            onDpiSelected = onOcrDpiChange,
                        )
                    }

                    VfExpressiveReveal(visible = state.showPageRange) {
                        OutlinedTextField(
                            value = state.pageRangeText,
                            onValueChange = onPageRangeChange,
                            label = { Text(stringResource(R.string.vf_pdf_ext_range_label)) },
                            singleLine = true,
                            enabled = !state.isLoading,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    VfExpressiveReveal(visible = state.isLoading) {
                        VfProgressSection(
                            message = state.loadingStatus.ifBlank { stringResource(R.string.vf_pdf_ext_working) },
                            progressPercent = state.progressPercent,
                            indeterminate = state.progressPercent <= 0,
                        )
                    }

                    VfExpressiveReveal(visible = !state.isLoading && state.bannerTitle != null) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            shape = MaterialTheme.shapes.large,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = state.bannerTitle.orEmpty(),
                                    style = MaterialTheme.typography.titleMediumEmphasized,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = state.bannerBody,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Button(
                                    onClick = onRunPrimaryOcr,
                                    shapes = ButtonDefaults.shapes(),
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                ) {
                                    Text(state.bannerActionLabel)
                                }
                            }
                        }
                    }

                    VfExpressiveReveal(visible = !state.isLoading && state.hasResults) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                VfStatusBadge(
                                    label = state.statsLine.ifBlank { stringResource(R.string.vf_pdf_ext_complete) },
                                    tone = VfStatusTone.SUCCESS,
                                    iconRes = R.drawable.ic_check_circle,
                                )
                            }

                            if (state.warningsText.isNotBlank()) {
                                Surface(
                                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
                                    shape = MaterialTheme.shapes.medium,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        text = state.warningsText,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                        modifier = Modifier.padding(12.dp),
                                    )
                                }
                            }

                            // Equal-emphasis export actions (avoids competing primary buttons)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                FilledTonalButton(
                                    onClick = onSaveDocx,
                                    shapes = ButtonDefaults.shapes(),
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(stringResource(R.string.vf_pdf_ext_word))
                                }
                                FilledTonalButton(
                                    onClick = onSaveXlsx,
                                    shapes = ButtonDefaults.shapes(),
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(stringResource(R.string.vf_pdf_ext_excel))
                                }
                                FilledTonalButton(
                                    onClick = onSaveSearchablePdf,
                                    shapes = ButtonDefaults.shapes(),
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(stringResource(R.string.vf_pdf_ext_searchable))
                                }
                                FilledTonalButton(
                                    onClick = onSaveTxt,
                                    shapes = ButtonDefaults.shapes(),
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(stringResource(R.string.vf_pdf_ext_save_txt))
                                }
                                OutlinedButton(
                                    onClick = onCopyText,
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Icon(painterResource(R.drawable.ic_action_copy), null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(stringResource(R.string.vf_pdf_ext_copy))
                                }
                                OutlinedButton(
                                    onClick = onForceOcr,
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(stringResource(R.string.vf_pdf_ext_rerun))
                                }
                            }

                            if (state.tablePreview.isNotBlank()) {
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    shape = MaterialTheme.shapes.large,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(
                                        modifier = Modifier.padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            text = stringResource(R.string.vf_pdf_ext_tables, state.tableCount),
                                            style = MaterialTheme.typography.titleSmallEmphasized,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                        SelectionContainer {
                                            Text(
                                                text = state.tablePreview,
                                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            }

                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                shape = MaterialTheme.shapes.large,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = stringResource(R.string.vf_pdf_ext_extracted),
                                        style = MaterialTheme.typography.titleSmallEmphasized,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    SelectionContainer {
                                        Text(
                                            text = state.extractedText,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
