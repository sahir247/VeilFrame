package com.veilframe.app.ui.dialogs

import android.view.View
import com.google.android.material.snackbar.Snackbar
import java.lang.ref.WeakReference

/**
 * Centralized transient feedback helper replacing stacked raw `Toast.makeText` calls.
 * Keeps at most one active Snackbar anchored cleanly above bottom navigation or action docks
 * so notifications never pile up or block primary controls (#19, #35).
 */
object VfFeedback {
    private var activeSnackbar: WeakReference<Snackbar>? = null

    fun show(
        anchor: View,
        message: CharSequence,
        durationMs: Int = Snackbar.LENGTH_LONG,
        actionLabel: CharSequence? = null,
        onAction: (() -> Unit)? = null,
        onDismissed: ((event: Int) -> Unit)? = null,
    ): Snackbar {
        activeSnackbar?.get()?.dismiss()
        val bar = Snackbar.make(anchor, message, durationMs)
        bar.anchorView = resolveSafeAnchor(anchor)
        if (!actionLabel.isNullOrBlank() && onAction != null) {
            bar.setAction(actionLabel) { onAction() }
        }
        if (onDismissed != null) {
            bar.addCallback(object : Snackbar.Callback() {
                override fun onDismissed(transientBottomBar: Snackbar?, event: Int) {
                    onDismissed(event)
                }
            })
        }
        activeSnackbar = WeakReference(bar)
        bar.show()
        return bar
    }

    private fun resolveSafeAnchor(view: View): View? {
        val root = view.rootView ?: return null
        val dock = root.findViewById<View?>(com.veilframe.app.R.id.cardCleanerActionDock)
        if (dock != null && dock.visibility == View.VISIBLE && dock.height > 0) return dock
        val nav = root.findViewById<View?>(com.veilframe.app.R.id.bottomNavigation)
        if (nav != null && nav.visibility == View.VISIBLE && nav.height > 0) return nav
        return null
    }
}
