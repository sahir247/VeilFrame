@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.veilframe.app.ui.compose.pdf

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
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
    val showAfter: Boolean = false,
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
                    Button(
                        onClick = onExecuteFlatten,
                        enabled = !state.isFlattening && !state.isLoadingPreview,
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
