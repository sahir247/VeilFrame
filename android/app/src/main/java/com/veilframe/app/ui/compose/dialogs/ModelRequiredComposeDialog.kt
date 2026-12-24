@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.veilframe.app.ui.compose.dialogs

import android.app.Activity
import android.view.View
import androidx.appcompat.app.AlertDialog
import com.veilframe.app.ui.compose.components.VfExpressiveReveal
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.veilframe.app.R
import com.veilframe.app.ui.compose.theme.createVeilFrameComposeView
import com.veilframe.app.ui.motion.MorphDialogController

/**
 * Shared M3 Expressive (Compose `1.5.0-beta02`) dialog replacing duplicate imperative
 * `DialogModelRequiredBinding` setups in Background Remover and Image Upscaler.
 */
object ModelRequiredComposeDialog {

    class Handle internal constructor(
        val dialog: AlertDialog,
        val rootView: View,
        private val originView: View?,
        private val state: State,
    ) {
        fun showConnecting(status: String = "Connecting to download server…") {
            state.busy = true
            state.verifying = true
            state.isError = false
            state.progress = 0f
            state.statusText = status
        }

        fun updateProgress(percent: Int, status: String) {
            state.busy = true
            state.verifying = false
            state.isError = false
            state.progress = (percent / 100f).coerceIn(0f, 1f)
            state.statusText = status
        }

        fun showVerifying(status: String = "Verifying SHA-256 integrity…") {
            state.busy = true
            state.verifying = true
            state.isError = false
            state.statusText = status
        }

        fun showError(status: String) {
            state.busy = false
            state.verifying = false
            state.isError = true
            state.statusText = status
        }

        fun resetIdle() {
            state.busy = false
            state.verifying = false
            state.isError = false
            state.statusText = null
        }

        fun dismissWithMorph() {
            if (dialog.isShowing) {
                MorphDialogController.dismissWithMorph(dialog, rootView, originView)
            }
        }
    }

    internal class State {
        var busy by mutableStateOf(false)
        var verifying by mutableStateOf(false)
        var isError by mutableStateOf(false)
        var progress by mutableFloatStateOf(0f)
        var statusText by mutableStateOf<String?>(null)
    }

    fun show(
        activity: Activity,
        headerTitle: String = "AI Model Required",
        title: String,
        message: String,
        downloadLabel: String = "Download Model",
        fallbackLabel: String = "Use Built-in Lanczos",
        originView: View? = null,
        onDownloadClick: (Handle) -> Unit,
        onFallbackClick: (Handle) -> Unit,
        onDismiss: () -> Unit = {},
    ): Handle {
        val state = State()
        lateinit var handle: Handle
        val composeView = createVeilFrameComposeView(activity) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = MaterialTheme.shapes.extraLarge,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = headerTitle,
                            style = MaterialTheme.typography.titleMediumEmphasized,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            onClick = { handle.dismissWithMorph() },
                            shapes = IconButtonDefaults.shapes(),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_close),
                                contentDescription = "Close",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleLargeEmphasized,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    VfExpressiveReveal(visible = state.busy || state.statusText != null) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (state.verifying) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    LoadingIndicator(modifier = Modifier.size(28.dp))
                                    Text(
                                        text = state.statusText ?: "Verifying…",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                    )
                                }
                            } else if (state.busy) {
                                LinearWavyProgressIndicator(
                                    progress = { state.progress },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                state.statusText?.let { msg ->
                                    Text(
                                        text = msg,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                    )
                                }
                            } else if (state.statusText != null) {
                                Text(
                                    text = state.statusText.orEmpty(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (state.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(4.dp))

                    Button(
                        onClick = { onDownloadClick(handle) },
                        enabled = !state.busy,
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_system_update),
                            contentDescription = null,
                            modifier = Modifier.size(ButtonDefaults.IconSize),
                        )
                        Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                        Text(downloadLabel)
                    }

                    FilledTonalButton(
                        onClick = {
                            handle.dismissWithMorph()
                            onFallbackClick(handle)
                        },
                        enabled = !state.busy,
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text(fallbackLabel)
                    }

                    TextButton(
                        onClick = { handle.dismissWithMorph() },
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text("Cancel")
                    }
                }
            }
        }

        val dialog = MaterialAlertDialogBuilder(activity)
            .setView(composeView)
            .setCancelable(true)
            .create()
        handle = Handle(dialog = dialog, rootView = composeView, originView = originView, state = state)
        dialog.setOnDismissListener { onDismiss() }
        MorphDialogController.showWithMorph(dialog, composeView, originView)
        return handle
    }
}
