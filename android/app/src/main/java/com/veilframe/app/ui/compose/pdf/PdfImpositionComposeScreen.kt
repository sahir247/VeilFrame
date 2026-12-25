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
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.veilframe.app.R
import com.veilframe.app.pdf.imposition.PaperPreset
import com.veilframe.app.ui.compose.components.VfExpressiveReveal

enum class ImpositionSchemeOption(val label: String) {
    BOOKLET("Booklet"),
    TWO_UP("2-Up"),
    FOUR_UP("4-Up"),
    CUT_STACK("Cut & Stack"),
    MINI_ZINE("Mini-Zine"),
}

data class PdfImpositionUiState(
    val hasDocument: Boolean = false,
    val fileName: String = "document.pdf",
    val meta: String = "",
    val scheme: ImpositionSchemeOption = ImpositionSchemeOption.BOOKLET,
    val paperPreset: PaperPreset = PaperPreset.A4,
    val drawGuides: Boolean = true,
    val planTitle: String = "",
    val planDetails: String = "",
    val sheetIndicator: String = "",
    val sheetCount: Int = 0,
    val sheetIndex: Int = 0,
    val previewBitmap: Bitmap? = null,
    val isLoadingPreview: Boolean = false,
    val isGenerating: Boolean = false,
)

@Composable
fun PdfImpositionComposeScreen(
    state: PdfImpositionUiState,
    onBack: () -> Unit,
    onReset: () -> Unit,
    onPickPdf: () -> Unit,
    onSchemeChange: (ImpositionSchemeOption) -> Unit,
    onPaperPresetChange: (PaperPreset) -> Unit,
    onDrawGuidesChange: (Boolean) -> Unit,
    onPrevSheet: () -> Unit,
    onNextSheet: () -> Unit,
    onGenerate: () -> Unit,
) {
    PdfWorkspaceScaffold(
        title = stringResource(R.string.vf_pdf_imp_title),
        subtitle = stringResource(R.string.vf_pdf_imp_sub),
        onBack = onBack,
        showReset = !state.isGenerating && state.hasDocument,
        onReset = onReset,
    ) { isWide ->
        val motion = MaterialTheme.motionScheme
        AnimatedContent(
            targetState = state.hasDocument,
            transitionSpec = {
                fadeIn(motion.defaultEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec())
            },
            label = "pdf_imp_mode",
        ) { hasDoc ->
        if (!hasDoc) {
            PdfEmptyPickerState(
                iconRes = R.drawable.ic_print,
                title = stringResource(R.string.vf_pdf_imp_empty_title),
                body = stringResource(R.string.vf_pdf_imp_empty_body),
                primaryLabel = stringResource(R.string.vf_pdf_choose_pdf),
                onPickPrimary = onPickPdf,
            )
        } else {
            val previewBlock: @Composable (Modifier) -> Unit = { mod ->
                Column(modifier = mod, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PdfPreviewFrame(
                        bitmap = state.previewBitmap,
                        isLoading = state.isLoadingPreview,
                        caption = state.sheetIndicator.ifBlank { null },
                        contentDescription = state.sheetIndicator.ifBlank { stringResource(R.string.vf_pdf_imp_preview_cd) },
                    )
                    if (state.sheetCount > 0) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            IconButton(
                                onClick = onPrevSheet,
                                enabled = state.sheetIndex > 0,
                            ) {
                                Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = stringResource(R.string.vf_pdf_imp_prev_cd))
                            }
                            Text(
                                text = stringResource(R.string.vf_pdf_imp_sheet_of, state.sheetIndex + 1, state.sheetCount),
                                style = MaterialTheme.typography.labelLargeEmphasized.copy(fontFeatureSettings = "tnum"),
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(horizontal = 12.dp),
                            )
                            IconButton(
                                onClick = onNextSheet,
                                enabled = state.sheetIndex < state.sheetCount - 1,
                            ) {
                                Icon(painterResource(R.drawable.ic_arrow_forward), contentDescription = stringResource(R.string.vf_pdf_imp_next_cd))
                            }
                        }
                    }
                }
            }

            val controlsBlock: @Composable (Modifier) -> Unit = { mod ->
                Column(modifier = mod, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    PdfDocumentSummaryRow(
                        fileName = state.fileName,
                        meta = state.meta,
                        onChange = onPickPdf,
                        enabled = !state.isGenerating,
                    )

                    Text(
                        text = stringResource(R.string.vf_pdf_imp_scheme),
                        style = MaterialTheme.typography.labelLargeEmphasized,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        ImpositionSchemeOption.entries.forEach { scheme ->
                            FilterChip(
                                selected = state.scheme == scheme,
                                onClick = { onSchemeChange(scheme) },
                                enabled = !state.isGenerating,
                                label = { Text(scheme.label) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            )
                        }
                    }

                    Text(
                        text = stringResource(R.string.vf_pdf_imp_paper),
                        style = MaterialTheme.typography.labelLargeEmphasized,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        listOf(
                            PaperPreset.A4 to "A4",
                            PaperPreset.LETTER to "Letter",
                            PaperPreset.LEGAL to "Legal",
                        ).forEach { (preset, label) ->
                            FilterChip(
                                selected = state.paperPreset == preset,
                                onClick = { onPaperPresetChange(preset) },
                                enabled = !state.isGenerating,
                                label = { Text(label) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            )
                        }
                    }

                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = MaterialTheme.shapes.large,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(stringResource(R.string.vf_pdf_imp_guides_title), style = MaterialTheme.typography.bodyMediumEmphasized)
                                Text(
                                    stringResource(R.string.vf_pdf_imp_guides_sub),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = state.drawGuides,
                                onCheckedChange = onDrawGuidesChange,
                                enabled = !state.isGenerating,
                            )
                        }
                    }

                    VfExpressiveReveal(visible = state.planTitle.isNotBlank()) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            shape = MaterialTheme.shapes.large,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(state.planTitle, style = MaterialTheme.typography.titleSmallEmphasized)
                                Text(
                                    state.planDetails,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }

                    Button(
                        onClick = onGenerate,
                        enabled = !state.isGenerating && state.sheetCount > 0,
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    ) {
                        Icon(painterResource(R.drawable.ic_action_save), null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(if (state.isGenerating) R.string.vf_pdf_imp_generating else R.string.vf_pdf_imp_cta))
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
                    previewBlock(Modifier.weight(1f))
                    controlsBlock(Modifier.weight(1f).verticalScroll(rememberScrollState()))
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .navigationBarsPadding()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    previewBlock(Modifier.fillMaxWidth())
                    controlsBlock(Modifier.fillMaxWidth())
                }
            }
        }
        }
    }
}
