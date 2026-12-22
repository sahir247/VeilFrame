@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)

package com.veilframe.app.ui.compose.pdf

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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.veilframe.app.R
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
    val showPageRange: Boolean = false,
    val pageRangeText: String = "",
    val engineLabel: String = "Google ML Kit (Default)",
    val scriptLabel: String = "Latin",
    val isLoading: Boolean = false,
    val loadingStatus: String = "",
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
        if (!state.hasSource) {
            PdfEmptyPickerState(
                iconRes = R.drawable.ic_toc,
                title = state.title,
                body = "Auto-orients sideways scans, prefers embedded PDF text when present, detects tables, and exports TXT, Word (.docx), Excel (.xlsx), or Searchable PDF.",
                primaryLabel = "Choose PDF",
                onPickPrimary = onPickPdf,
                secondaryLabel = "Choose Image(s)",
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
                        Text("Engine: ${state.engineLabel}")
                    }
                    OutlinedButton(
                        onClick = onChooseScript,
                        enabled = !state.isLoading,
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Script: ${state.scriptLabel}")
                    }
                }

                if (state.showPageRange) {
                    OutlinedTextField(
                        value = state.pageRangeText,
                        onValueChange = onPageRangeChange,
                        label = { Text("Optional page range (e.g. 1-3)") },
                        singleLine = true,
                        enabled = !state.isLoading,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                if (state.isLoading) {
                    VfProgressSection(
                        message = state.loadingStatus.ifBlank { "Working…" },
                        progressPercent = 0,
                        indeterminate = true,
                    )
                }

                if (!state.isLoading && state.bannerTitle != null) {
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
                                text = state.bannerTitle,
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

                if (!state.isLoading && state.hasResults) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        VfStatusBadge(
                            label = state.statsLine.ifBlank { "Extraction complete" },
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

                    // Primary export actions
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Button(
                            onClick = onSaveDocx,
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Word (.docx)")
                        }
                        Button(
                            onClick = onSaveXlsx,
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Excel (.xlsx)")
                        }
                        FilledTonalButton(
                            onClick = onSaveSearchablePdf,
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Searchable PDF")
                        }
                        FilledTonalButton(
                            onClick = onSaveTxt,
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Save TXT")
                        }
                        OutlinedButton(
                            onClick = onCopyText,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Icon(painterResource(R.drawable.ic_action_copy), null, Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Copy")
                        }
                        OutlinedButton(
                            onClick = onForceOcr,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Re-run OCR")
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
                                    text = "Detected tables (${state.tableCount})",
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
                                text = "Extracted text",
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
