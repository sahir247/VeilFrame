package com.veilframe.app.ui.insets

import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/** Shared policy for chrome selection and content reservation. Uses the current measured window. */
internal object AdaptiveNavigationPolicy {
    fun usesRail(root: View): Boolean {
        val safe = ViewCompat.getRootWindowInsets(root)?.getInsets(
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
        )
        return usesRail(root.width, safe?.left ?: 0, safe?.right ?: 0,
            root.resources.displayMetrics.density, root.resources.configuration.screenWidthDp)
    }

    fun usesRail(width: Int, left: Int, right: Int, density: Float, fallbackDp: Int): Boolean {
        if (width <= 0 || !density.isFinite() || density <= 0f) return fallbackDp >= 600
        val available = (width.toLong() - left.coerceAtLeast(0) - right.coerceAtLeast(0)).coerceAtLeast(0)
        return available >= 600.0 * density
    }
}
