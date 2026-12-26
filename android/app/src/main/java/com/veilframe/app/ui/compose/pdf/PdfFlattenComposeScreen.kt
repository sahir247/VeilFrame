@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.veilframe.app.ui.compose.pdf

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.veilframe.app.R

data class PdfFlattenUiState(
    val hasDocument: Boolean = false,
    val fileName: String = "document.pdf",
    val meta: String = "",
    val summary: String = "",
    val pageIndex: Int = 0,
    val pageCount: Int = 0,
    val showAfter: Boolean = false,
    val flattenForms: Boolean = true,
    val flattenAnnotations: Boolean = true,
    val removeJavaScript: Boolean = true,
    val removeEmbeddedFiles: Boolean = false,
    val rasterizeContent: Boolean = false,
    val beforeBitmap: Bitmap? = null,
    val afterBitmap: Bitmap? = null,
    val isLoadingPreview: Boolean = false,
    val isFlattening: Boolean = false,
)

@Composable
fun PdfFlattenComposeScreen(
    state: PdfFlattenUiState,
    onBack: () -> Unit,
    onReset: () -> Unit,
    onPickPdf: () -> Unit,
    onToggleShowAfter: (Boolean) -> Unit,
    onPrevPage: () -> Unit = {},
    onNextPage: () -> Unit = {},
    onFlattenFormsChange: (Boolean) -> Unit = {},
    onFlattenAnnotationsChange: (Boolean) -> Unit = {},
    onRemoveJavaScriptChange: (Boolean) -> Unit = {},
    onRemoveEmbeddedFilesChange: (Boolean) -> Unit = {},
    onRasterizeContentChange: (Boolean) -> Unit = {},
    onExecuteFlatten: () -> Unit,
) {
    PdfWorkspaceScaffold(
        title = stringResource(R.string.vf_pdf_fl_title),
        subtitle = stringResource(R.string.vf_pdf_fl_sub),
        onBack = onBack,
        showReset = !state.isFlattening && state.hasDocument,
        onReset = onReset,
    ) { isWide ->
        val motion = MaterialTheme.motionScheme
        AnimatedContent(
            targetState = state.hasDocument,
            transitionSpec = {
                fadeIn(motion.defaultEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec())
            },
            label = "pdf_fl_mode",
        ) { hasDoc ->
            if (!hasDoc) {
                PdfEmptyPickerState(
                    iconRes = R.drawable.ic_aspect_ratio,
                    title = stringResource(R.string.vf_pdf_fl_title),
                    body = stringResource(R.string.vf_pdf_fl_empty_body),
                    primaryLabel = stringResource(R.string.vf_pdf_choose_pdf),
                    onPickPrimary = onPickPdf,
                )
            } else {
                val previewBitmap = if (state.showAfter) state.afterBitmap else state.beforeBitmap
                val caption = stringResource(if (state.showAfter) R.string.vf_pdf_fl_after else R.string.vf_pdf_fl_before)

                val previewBlock: @Composable (Modifier) -> Unit = { mod ->
                    Column(modifier = mod, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                        ) {
                            listOf(false to stringResource(R.string.vf_ds_before), true to stringResource(R.string.vf_common_after)).forEachIndexed { idx, (isAfter, label) ->
                                ToggleButton(
                                    checked = state.showAfter == isAfter,
                                    onCheckedChange = { if (it) onToggleShowAfter(isAfter) },
                                    shapes = if (idx == 0) {
                                        ButtonGroupDefaults.connectedLeadingButtonShapes()
                                    } else {
                                        ButtonGroupDefaults.connectedTrailingButtonShapes()
                                    },
                                    colors = ToggleButtonDefaults.colors(
                                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                                        contentColor = MaterialTheme.colorScheme.onSurface,
                                        checkedContainerColor = MaterialTheme.colorScheme.primary,
                                        checkedContentColor = MaterialTheme.colorScheme.onPrimary,
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .semantics { role = Role.RadioButton },
                                ) {
                                    Text(label, style = MaterialTheme.typography.labelLarge)
                                }
                            }
                        }
                        PdfPreviewFrame(
                            bitmap = previewBitmap,
                            isLoading = state.isLoadingPreview,
                            caption = caption,
                            contentDescription = caption,
                        )
                        if (state.pageCount > 1) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                IconButton(
                                    onClick = onPrevPage,
                                    enabled = !state.isFlattening && state.pageIndex > 0,
                                ) {
                                    Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = stringResource(R.string.vf_pdf_imp_prev_cd))
                                }
                                Text(
                                    text = "Page ${state.pageIndex + 1} / ${state.pageCount}",
                                    style = MaterialTheme.typography.labelLargeEmphasized.copy(fontFeatureSettings = "tnum"),
                                    modifier = Modifier.padding(horizontal = 12.dp),
                                )
                                IconButton(
                                    onClick = onNextPage,
                                    enabled = !state.isFlattening && state.pageIndex < state.pageCount - 1,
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
                            enabled = !state.isFlattening,
                        )

                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            shape = MaterialTheme.shapes.large,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.vf_pdf_fl_options),
                                    style = MaterialTheme.typography.labelLargeEmphasized,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(bottom = 4.dp),
                                )
                                FlattenSwitchRow(
                                    title = stringResource(R.string.vf_pdf_fl_opt_forms),
                                    subtitle = stringResource(R.string.vf_pdf_fl_opt_forms_sub),
                                    checked = state.flattenForms,
                                    enabled = !state.isFlattening,
                                    onCheckedChange = onFlattenFormsChange,
                                )
                                FlattenSwitchRow(
                                    title = stringResource(R.string.vf_pdf_fl_opt_annots),
                                    subtitle = stringResource(R.string.vf_pdf_fl_opt_annots_sub),
                                    checked = state.flattenAnnotations,
                                    enabled = !state.isFlattening,
                                    onCheckedChange = onFlattenAnnotationsChange,
                                )
                                FlattenSwitchRow(
                                    title = stringResource(R.string.vf_pdf_fl_opt_js),
                                    subtitle = stringResource(R.string.vf_pdf_fl_opt_js_sub),
                                    checked = state.removeJavaScript,
                                    enabled = !state.isFlattening,
                                    onCheckedChange = onRemoveJavaScriptChange,
                                )
                                FlattenSwitchRow(
                                    title = stringResource(R.string.vf_pdf_fl_opt_files),
                                    subtitle = stringResource(R.string.vf_pdf_fl_opt_files_sub),
                                    checked = state.removeEmbeddedFiles,
                                    enabled = !state.isFlattening,
                                    onCheckedChange = onRemoveEmbeddedFilesChange,
                                )
                                FlattenSwitchRow(
                                    title = stringResource(R.string.vf_pdf_fl_opt_raster),
                                    subtitle = stringResource(R.string.vf_pdf_fl_opt_raster_sub),
                                    checked = state.rasterizeContent,
                                    enabled = !state.isFlattening,
                                    onCheckedChange = onRasterizeContentChange,
                                )
                            }
                        }

                        if (state.summary.isNotBlank()) {
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                shape = MaterialTheme.shapes.large,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = state.summary,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(14.dp),
                                )
                            }
                        }

                        val hasAction = state.flattenForms || state.flattenAnnotations ||
                            state.removeJavaScript || state.removeEmbeddedFiles || state.rasterizeContent
                        Button(
                            onClick = onExecuteFlatten,
                            enabled = !state.isFlattening && !state.isLoadingPreview && hasAction,
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                        ) {
                            Icon(painterResource(R.drawable.ic_action_save), null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(if (state.isFlattening) R.string.vf_pdf_fl_flattening else R.string.vf_pdf_fl_cta))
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
                        previewBlock(Modifier.weight(1.1f))
                        controlsBlock(Modifier.weight(0.9f).verticalScroll(rememberScrollState()))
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

@Composable
private fun FlattenSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMediumEmphasized)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}
