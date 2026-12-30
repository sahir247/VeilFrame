package com.veilframe.app.ui.dialogs

import android.content.Context
import android.graphics.Color
import android.os.SystemClock
import androidx.core.graphics.drawable.toDrawable
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import androidx.activity.ComponentDialog
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.veilframe.app.ui.compose.theme.VeilFrameExpressiveTheme
import com.veilframe.app.ui.compose.theme.attachVeilFrameDialogOwners

/**
 * Material 3 Expressive Compose circular progress dialog featuring an animated wavy
 * indicator, monotonic percentage readout, ETA estimate, and single-dispatch cancellation.
 */
class M3ExpressiveProgressDialog(private val context: Context) {
    private var dialog: ComponentDialog? = null
    private var startedAtMs: Long = 0L
    private var lastPercent: Int = 0
    private var lastEtaUpdateMs: Long = 0L

    private var titleState by mutableStateOf("")
    private var statusState by mutableStateOf("")
    private var etaState by mutableStateOf("")
    private var percentState by mutableIntStateOf(0)
    private var isIndeterminateState by mutableStateOf(true)
    private var hasCancelActionState by mutableStateOf(false)
    private var dispatchCancelFn: (() -> Unit)? = null

    val isShowing: Boolean
        get() = dialog?.isShowing == true

    fun show(
        title: String,
        initialStatus: String,
        isIndeterminate: Boolean = true,
        cancelable: Boolean = false,
        onCancel: (() -> Unit)? = null,
    ) {
        dismiss()
        startedAtMs = SystemClock.elapsedRealtime()
        lastPercent = 0
        lastEtaUpdateMs = 0L

        titleState = title
        statusState = initialStatus
        etaState = ""
        percentState = 0
        isIndeterminateState = isIndeterminate
        hasCancelActionState = onCancel != null

        var cancelDispatched = false
        val dispatchCancelOnce = {
            if (!cancelDispatched) {
                cancelDispatched = true
                onCancel?.invoke()
            }
        }
        dispatchCancelFn = {
            dispatchCancelOnce()
            dismiss()
        }

        val d = ComponentDialog(context).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setCancelable(cancelable)
            setOnCancelListener {
                dispatchCancelOnce()
                this@M3ExpressiveProgressDialog.dialog = null
                dispatchCancelFn = null
            }
        }
        val composeView = ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                VeilFrameExpressiveTheme(context = context) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(28.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 24.dp, vertical = 22.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                text = titleState,
                                style = MaterialTheme.typography.titleLargeEmphasized,
                                color = MaterialTheme.colorScheme.onSurface,
                                textAlign = TextAlign.Center,
                            )
                            Box(
                                modifier = Modifier.size(88.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (isIndeterminateState) {
                                    CircularWavyProgressIndicator(modifier = Modifier.size(76.dp))
                                } else {
                                    CircularWavyProgressIndicator(
                                        progress = { (percentState / 100f).coerceIn(0f, 1f) },
                                        modifier = Modifier.size(76.dp),
                                    )
                                    Text(
                                        text = "$percentState%",
                                        style = MaterialTheme.typography.titleMediumEmphasized,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                            Text(
                                text = statusState,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            )
                            if (etaState.isNotBlank()) {
                                Text(
                                    text = etaState,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                )
                            }
                            if (hasCancelActionState) {
                                OutlinedButton(
                                    onClick = { dispatchCancelFn?.invoke() },
                                    shapes = ButtonDefaults.shapes(),
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text("Cancel")
                                }
                            }
                        }
                    }
                }
            }
        }
        attachVeilFrameDialogOwners(d, context)
        d.setContentView(composeView)
        d.window?.apply {
            setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.5f)
        }
        dialog = d
        d.show()
    }

    internal fun triggerCancelButtonAction() {
        dispatchCancelFn?.invoke()
    }

    fun updateProgress(percent: Int, statusText: String? = null) {
        if (dialog == null) return
        if (isIndeterminateState) {
            isIndeterminateState = false
        }
        val safe = maxOf(lastPercent, percent.coerceIn(0, 100))
        lastPercent = safe
        percentState = safe
        if (!statusText.isNullOrBlank()) {
            statusState = statusText
        }
        val now = SystemClock.elapsedRealtime()
        val elapsedMs = now - startedAtMs
        if (safe in 5..99 && elapsedMs >= 2500L && (now - lastEtaUpdateMs) >= 1000L) {
            val estRemainSec = (((elapsedMs * (100 - safe)) / safe) / 1000L).coerceAtLeast(1L)
            etaState = if (estRemainSec >= 60L) {
                "About ${estRemainSec / 60L}m ${estRemainSec % 60L}s left"
            } else {
                "About ${estRemainSec}s left"
            }
            lastEtaUpdateMs = now
        } else if (safe == 100) {
            etaState = ""
        }
    }

    fun updateStatus(statusText: String) {
        statusState = statusText
    }

    fun dismiss() {
        try {
            if (dialog?.isShowing == true) {
                dialog?.dismiss()
            }
        } catch (_: Throwable) {}
        dialog = null
        dispatchCancelFn = null
    }
}
