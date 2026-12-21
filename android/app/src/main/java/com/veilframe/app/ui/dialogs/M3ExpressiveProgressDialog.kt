package com.veilframe.app.ui.dialogs

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.Window
import com.veilframe.app.databinding.DialogM3ExpressiveProgressBinding
import androidx.core.graphics.drawable.toDrawable

/**
 * Material 3 Expressive circular progress dialog featuring a prominent animated
 * circular indicator with centered percentage display and live phase subtitles.
 */
class M3ExpressiveProgressDialog(private val context: Context) {
    private var dialog: Dialog? = null
    private var binding: DialogM3ExpressiveProgressBinding? = null
    private var startedAtMs: Long = 0L
    private var lastPercent: Int = 0
    private var lastEtaUpdateMs: Long = 0L

    val isShowing: Boolean
        get() = dialog?.isShowing == true

    fun show(
        title: String,
        initialStatus: String,
        isIndeterminate: Boolean = true,
        cancelable: Boolean = false,
        onCancel: (() -> Unit)? = null
    ) {
        dismiss()
        startedAtMs = android.os.SystemClock.elapsedRealtime()
        lastPercent = 0
        lastEtaUpdateMs = 0L
        val inflater = LayoutInflater.from(context)
        val b = DialogM3ExpressiveProgressBinding.inflate(inflater)
        binding = b

        b.tvProgressTitle.text = title
        b.tvProgressSubtitle.text = initialStatus
        b.tvProgressEta.visibility = View.INVISIBLE
        b.tvProgressEta.text = ""
        b.progressCircular.isIndeterminate = isIndeterminate
        if (!isIndeterminate) {
            b.progressCircular.progress = 0
            b.tvProgressPercent.text = "0%"
        } else {
            b.tvProgressPercent.text = ""
        }

        var cancelDispatched = false
        fun dispatchCancelOnce() {
            if (!cancelDispatched) {
                cancelDispatched = true
                onCancel?.invoke()
            }
        }

        if (onCancel != null) {
            b.btnProgressCancel.visibility = View.VISIBLE
            b.btnProgressCancel.setOnClickListener {
                dispatchCancelOnce()
                dismiss()
            }
        } else {
            b.btnProgressCancel.visibility = View.GONE
        }

        val d = Dialog(context).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setContentView(b.root)
            setCancelable(cancelable)
            setOnCancelListener {
                dispatchCancelOnce()
                this@M3ExpressiveProgressDialog.dialog = null
                this@M3ExpressiveProgressDialog.binding = null
            }
            window?.setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
            // Fix dialog width so it stays completely steady without layout jitter
            val dm = context.resources.displayMetrics
            val dialogWidth = (dm.widthPixels * 0.85f).toInt().coerceAtMost((340 * dm.density).toInt())
            window?.setLayout(dialogWidth, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        dialog = d
        d.show()
    }

    fun updateProgress(percent: Int, statusText: String? = null) {
        val b = binding ?: return
        if (b.progressCircular.isIndeterminate) {
            b.progressCircular.isIndeterminate = false
        }
        // Monotonic guard: progress must never jump backward (#32).
        val safe = maxOf(lastPercent, percent.coerceIn(0, 100))
        lastPercent = safe
        b.progressCircular.setProgressCompat(safe, true)
        b.tvProgressPercent.text = "$safe%"
        if (!statusText.isNullOrBlank()) {
            b.tvProgressSubtitle.text = statusText
        }
        val now = android.os.SystemClock.elapsedRealtime()
        val elapsedMs = now - startedAtMs
        if (safe in 5..99 && elapsedMs >= 2500L && (now - lastEtaUpdateMs) >= 1000L) {
            val estRemainSec = (((elapsedMs * (100 - safe)) / safe) / 1000L).coerceAtLeast(1L)
            b.tvProgressEta.text = if (estRemainSec >= 60L) {
                "About ${estRemainSec / 60L}m ${estRemainSec % 60L}s left"
            } else {
                "About ${estRemainSec}s left"
            }
            b.tvProgressEta.visibility = View.VISIBLE
            lastEtaUpdateMs = now
        } else if (safe == 100) {
            b.tvProgressEta.visibility = View.INVISIBLE
        }
    }

    fun updateStatus(statusText: String) {
        binding?.tvProgressSubtitle?.text = statusText
    }

    fun dismiss() {
        try {
            if (dialog?.isShowing == true) {
                dialog?.dismiss()
            }
        } catch (_: Throwable) {}
        dialog = null
        binding = null
    }
}
