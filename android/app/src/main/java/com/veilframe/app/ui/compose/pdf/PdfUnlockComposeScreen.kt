@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.veilframe.app.ui.compose.pdf

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.veilframe.app.R
import com.veilframe.app.ui.compose.components.VfExpressiveReveal
import com.veilframe.app.ui.compose.components.VfStatusBadge
import com.veilframe.app.ui.compose.components.VfStatusTone

data class PdfUnlockUiState(
    val hasDocument: Boolean = false,
    val fileName: String = "document.pdf",
    val pageCountLabel: String = "",
    val securityDetails: String = "",
    val sizeDetails: String = "",
    val previewBitmap: Bitmap? = null,
    val isLoading: Boolean = false,
    val isUnlocked: Boolean = false,
)

@Composable
fun PdfUnlockComposeScreen(
    state: PdfUnlockUiState,
    onBack: () -> Unit,
    onReset: () -> Unit,
    onOpenHub: (() -> Unit)?,
    onPickPdf: () -> Unit,
    onSave: () -> Unit,
    onShare: () -> Unit,
    onPrint: () -> Unit,
) {
    PdfWorkspaceScaffold(
        title = stringResource(R.string.vf_pdf_ul_title),
        subtitle = stringResource(R.string.vf_pdf_ul_sub),
        onBack = onBack,
        showReset = !state.isLoading && state.hasDocument,
        onReset = onReset,
        actions = {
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
            label = "pdf_ul_mode",
        ) { hasDoc ->
        if (!hasDoc) {
            PdfEmptyPickerState(
                iconRes = R.drawable.ic_lock_open,
                title = stringResource(R.string.vf_pdf_ul_empty_title),
                body = stringResource(R.string.vf_pdf_ul_empty_body),
                primaryLabel = stringResource(R.string.vf_pdf_choose_pdf),
                onPickPrimary = onPickPdf,
            )
        } else {
            val unlockScale by animateFloatAsState(
                targetValue = if (state.isUnlocked) 1f else 0.5f,
                animationSpec = motion.defaultSpatialSpec(),
                label = "unlockScale",
            )
            val unlockAlpha by animateFloatAsState(
                targetValue = if (state.isUnlocked) 1f else 0f,
                animationSpec = motion.defaultEffectsSpec(),
                label = "unlockAlpha",
            )
            val unlockRot by animateFloatAsState(
                targetValue = if (state.isUnlocked) 0f else -24f,
                animationSpec = motion.defaultSpatialSpec(),
                label = "unlockRotation",
            )

            val previewBlock: @Composable (Modifier) -> Unit = { mod ->
                PdfPreviewFrame(
                    bitmap = state.previewBitmap,
                    isLoading = state.isLoading,
                    caption = state.pageCountLabel.ifBlank { null },
                    contentDescription = stringResource(R.string.vf_pdf_ul_preview_cd),
                    modifier = mod,
                )
            }
            val controlsBlock: @Composable (Modifier) -> Unit = { mod ->
                Column(modifier = mod, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    PdfDocumentSummaryRow(
                        fileName = state.fileName,
                        meta = state.pageCountLabel.ifBlank { stringResource(if (state.isLoading) R.string.vf_pdf_ul_decrypting else R.string.vf_pdf_sig_ready) },
                        onChange = onPickPdf,
                        enabled = !state.isLoading,
                    )
                    VfExpressiveReveal(visible = state.isUnlocked) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            shape = MaterialTheme.shapes.large,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_lock_open),
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier
                                            .size(28.dp)
                                            .scale(unlockScale)
                                            .alpha(unlockAlpha)
                                            .rotate(unlockRot),
                                    )
                                    VfStatusBadge(
                                        label = stringResource(R.string.vf_pdf_ul_removed),
                                        tone = VfStatusTone.SUCCESS,
                                        iconRes = R.drawable.ic_check_circle,
                                        announceChanges = true,
                                    )
                                }
                                if (state.securityDetails.isNotBlank()) {
                                    Text(
                                        text = state.securityDetails,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                                if (state.sizeDetails.isNotBlank()) {
                                    Text(
                                        text = state.sizeDetails,
                                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }

                    Button(
                        onClick = onSave,
                        enabled = state.isUnlocked && !state.isLoading,
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    ) {
                        Icon(painterResource(R.drawable.ic_action_save), null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.vf_pdf_ul_save))
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        FilledTonalButton(
                            onClick = onShare,
                            enabled = state.isUnlocked && !state.isLoading,
                            shapes = ButtonDefaults.shapes(),
                            contentPadding = PaddingValues(horizontal = 12.dp),
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        ) {
                            Icon(painterResource(R.drawable.ic_action_share), null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.vf_common_share))
                        }
                        OutlinedButton(
                            onClick = onPrint,
                            enabled = state.isUnlocked && !state.isLoading,
                            shapes = ButtonDefaults.shapes(),
                            contentPadding = PaddingValues(horizontal = 12.dp),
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
