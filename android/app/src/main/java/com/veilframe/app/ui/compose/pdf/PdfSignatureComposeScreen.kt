@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.veilframe.app.ui.compose.pdf

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.veilframe.app.R
import com.veilframe.app.ui.compose.components.VfExpressiveReveal
import com.veilframe.app.ui.compose.components.VfStatusBadge
import com.veilframe.app.ui.compose.components.VfStatusTone

data class PdfSignatureCardUi(
    val signerName: String,
    val dateText: String,
    val detailsText: String,
    val statusText: String,
    val tone: VfStatusTone,
    val canTrust: Boolean,
    val hasCertificate: Boolean,
)

data class PdfSignatureUiState(
    val hasDocument: Boolean = false,
    val fileName: String = "document.pdf",
    val pageCountLabel: String = "",
    val previewBitmap: Bitmap? = null,
    val isLoading: Boolean = false,
    val statusTitle: String = "",
    val statusSubtitle: String = "",
    val statusTone: VfStatusTone = VfStatusTone.NEUTRAL,
    val verifiedBadgeText: String? = null,
    val showQuickTrustPrompt: Boolean = false,
    val canSaveValidated: Boolean = false,
    val signatures: List<PdfSignatureCardUi> = emptyList(),
)

@Composable
fun PdfSignatureComposeScreen(
    state: PdfSignatureUiState,
    onBack: () -> Unit,
    onReset: () -> Unit,
    onOpenHub: (() -> Unit)?,
    onOpenTrustStore: () -> Unit,
    onPickPdf: () -> Unit,
    onQuickTrustFirst: () -> Unit,
    onTrustSignature: (Int) -> Unit,
    onInspectCertificate: (Int) -> Unit,
    onSaveValidated: () -> Unit,
    onShareValidated: () -> Unit,
    onPrintValidated: () -> Unit,
) {
    PdfWorkspaceScaffold(
        title = stringResource(R.string.vf_pdf_sig_title),
        subtitle = stringResource(R.string.vf_pdf_sig_sub),
        onBack = onBack,
        showReset = !state.isLoading && state.hasDocument,
        onReset = onReset,
        actions = {
            IconButton(onClick = onOpenTrustStore) {
                Icon(painterResource(R.drawable.ic_certificate), contentDescription = stringResource(R.string.vf_pdf_sig_trust_cd))
            }
            if (onOpenHub != null) {
                IconButton(onClick = onOpenHub) {
                    Icon(painterResource(R.drawable.ic_pdf_file), contentDescription = stringResource(R.string.vf_pdf_sig_hub_cd))
                }
            }
        },
    ) { isWide ->
        val motion = MaterialTheme.motionScheme
        AnimatedContent(
            targetState = state.hasDocument,
            transitionSpec = {
                fadeIn(motion.defaultEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec())
            },
            label = "pdf_sig_mode",
        ) { hasDoc ->
        if (!hasDoc) {
            PdfEmptyPickerState(
                iconRes = R.drawable.ic_signature_valid,
                title = stringResource(R.string.vf_pdf_sig_empty_title),
                body = stringResource(R.string.vf_pdf_sig_empty_body),
                primaryLabel = stringResource(R.string.vf_pdf_sig_choose),
                onPickPrimary = onPickPdf,
                secondaryLabel = stringResource(R.string.vf_pdf_sig_manage_trust),
                onPickSecondary = onOpenTrustStore,
            )
        } else {
            val previewBlock: @Composable (Modifier) -> Unit = { mod ->
                PdfPreviewFrame(
                    bitmap = state.previewBitmap,
                    isLoading = state.isLoading,
                    caption = state.pageCountLabel.ifBlank { null },
                    contentDescription = stringResource(R.string.vf_pdf_sig_preview_cd),
                    modifier = mod,
                    overlay = if (!state.verifiedBadgeText.isNullOrBlank()) {
                        {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(12.dp),
                                contentAlignment = Alignment.BottomEnd,
                            ) {
                                VfStatusBadge(
                                    label = state.verifiedBadgeText,
                                    tone = VfStatusTone.SUCCESS,
                                    iconRes = R.drawable.ic_signature_valid,
                                    announceChanges = true,
                                )
                            }
                        }
                    } else null,
                )
            }

            val detailsBlock: @Composable (Modifier) -> Unit = { mod ->
                Column(modifier = mod, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    PdfDocumentSummaryRow(
                        fileName = state.fileName,
                        meta = state.pageCountLabel.ifBlank { stringResource(if (state.isLoading) R.string.vf_pdf_sig_verifying else R.string.vf_pdf_sig_ready) },
                        onChange = onPickPdf,
                        enabled = !state.isLoading,
                    )

                    VfExpressiveReveal(visible = state.statusTitle.isNotBlank()) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            shape = MaterialTheme.shapes.large,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                VfStatusBadge(
                                    label = state.statusTitle,
                                    tone = state.statusTone,
                                    iconRes = if (state.statusTone == VfStatusTone.SUCCESS) {
                                        R.drawable.ic_signature_valid
                                    } else {
                                        R.drawable.ic_info_outline
                                    },
                                    announceChanges = true,
                                )
                                Text(
                                    text = state.statusSubtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (state.showQuickTrustPrompt) {
                                    TextButton(
                                        onClick = onQuickTrustFirst,
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Icon(painterResource(R.drawable.ic_certificate), null, Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(stringResource(R.string.vf_pdf_sig_trust_signer))
                                    }
                                }
                            }
                        }
                    }

                    if (state.signatures.isNotEmpty()) {
                        Text(
                            text = stringResource(R.string.vf_pdf_sig_count, state.signatures.size),
                            style = MaterialTheme.typography.titleSmallEmphasized,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
                            state.signatures.forEachIndexed { idx, sig ->
                                SegmentedListItem(
                                    onClick = { onInspectCertificate(idx) },
                                    shapes = ListItemDefaults.segmentedShapes(idx, state.signatures.size),
                                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                                    supportingContent = {
                                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Text(
                                                text = sig.dateText,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                            Text(
                                                text = sig.detailsText,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                            VfStatusBadge(label = sig.statusText, tone = sig.tone)
                                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                TextButton(
                                                    onClick = { onInspectCertificate(idx) },
                                                    contentPadding = PaddingValues(horizontal = 8.dp),
                                                    modifier = Modifier.heightIn(min = 48.dp),
                                                ) {
                                                    Text(stringResource(R.string.vf_pdf_sig_cert))
                                                }
                                                if (sig.canTrust) {
                                                    TextButton(
                                                        onClick = { onTrustSignature(idx) },
                                                        contentPadding = PaddingValues(horizontal = 8.dp),
                                                        modifier = Modifier.heightIn(min = 48.dp),
                                                    ) {
                                                        Text(stringResource(R.string.vf_pdf_sig_trust_signer))
                                                    }
                                                }
                                            }
                                        }
                                    },
                                ) {
                                    Text(
                                        text = sig.signerName,
                                        style = MaterialTheme.typography.bodyLargeEmphasized,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                        }
                    }

                    Button(
                        onClick = onSaveValidated,
                        enabled = state.canSaveValidated && !state.isLoading,
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    ) {
                        Icon(painterResource(R.drawable.ic_action_save), null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.vf_pdf_sig_save))
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        FilledTonalButton(
                            onClick = onShareValidated,
                            enabled = state.canSaveValidated && !state.isLoading,
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        ) {
                            Icon(painterResource(R.drawable.ic_action_share), null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.vf_common_share))
                        }
                        OutlinedButton(
                            onClick = onPrintValidated,
                            enabled = state.canSaveValidated && !state.isLoading,
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        ) {
                            Icon(painterResource(R.drawable.ic_print), null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.vf_pdf_sig_print))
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
                    previewBlock(Modifier.weight(0.95f))
                    detailsBlock(Modifier.weight(1.05f).verticalScroll(rememberScrollState()))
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
                    detailsBlock(Modifier.fillMaxWidth())
                }
            }
        }
        }
    }
}
