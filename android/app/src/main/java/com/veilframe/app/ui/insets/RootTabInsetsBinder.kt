package com.veilframe.app.ui.insets

import android.view.View
import android.view.ViewGroup
import com.veilframe.app.databinding.ActivityMainBinding
import com.veilframe.app.databinding.scrollHome

/** Root pages keep full opaque surfaces for predictive back; their content reserves
 * measured navigation chrome, including while the destination is only a preview. */
internal class RootTabInsetsBinder(private val binding: ActivityMainBinding) {
    private val density = binding.root.resources.displayMetrics.density
    private var top = 0
    private var bottom = 0
    private var left = 0
    private var right = 0
    private var ime = 0
    private var railWidth = 0
    private var barHeight = 0
    private var appBarHeight = 0
    private var hasInsets = false

    init {
        val listener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> apply() }
        binding.navigationRail.addOnLayoutChangeListener(listener)
        binding.bottomNavigation.addOnLayoutChangeListener(listener)
        binding.appBarLayout.addOnLayoutChangeListener(listener)
        binding.rootCoordinator.addOnLayoutChangeListener(listener)
    }

    fun update(top: Int, bottom: Int, left: Int, right: Int, ime: Int) {
        this.top = top
        this.bottom = bottom
        this.left = left
        this.right = right
        this.ime = ime
        hasInsets = true
        apply()
    }

    private fun apply() {
        if (!hasInsets) return
        val rail = binding.navigationRail
        val bar = binding.bottomNavigation
        if (rail.visibility == View.VISIBLE && rail.width > 0) railWidth = rail.width
        if (bar.visibility == View.VISIBLE && bar.height > 0) barHeight = bar.height
        if (binding.appBarLayout.visibility == View.VISIBLE && binding.appBarLayout.height > 0) {
            appBarHeight = binding.appBarLayout.height
        }
        val useRail = AdaptiveNavigationPolicy.usesRail(binding.rootCoordinator.width, left, right, density,
            binding.root.resources.configuration.screenWidthDp)
        val rtl = binding.root.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val startInset = if (rtl) right else left
        val fallback = (80f * density).toInt()
        val space = RootTabChromeSpace.calculate(
            useRail, rtl, left, right, bottom, ime,
            railWidth.takeIf { it > 0 } ?: (fallback + startInset),
            barHeight.takeIf { it > 0 } ?: (fallback + bottom)
        )
        val lp = rail.layoutParams as? ViewGroup.MarginLayoutParams
        // Rail sits below the shared header, so its top system inset is disabled in XML.
        val desiredTop = appBarHeight.takeIf { it > 0 } ?: ((56f * density).toInt() + top)
        if (lp != null && lp.topMargin != desiredTop) {
            lp.topMargin = desiredTop
            rail.layoutParams = lp
        }
        for (root in listOf(binding.scrollHome, binding.layoutToolsCatalogue.root, binding.layoutLibrary.root)) {
            WorkspaceInsets.apply(root, top, space.bottom, 0, space.left, space.right,
                WorkspaceInsets.SCROLLED_APPBAR.copy(padLeft = true, padRight = true))
        }
    }
}

internal data class RootTabChromeSpace(val left: Int, val right: Int, val bottom: Int) {
    companion object {
        fun calculate(rail: Boolean, rtl: Boolean, left: Int, right: Int,
            bottom: Int, ime: Int, railWidth: Int, barHeight: Int): RootTabChromeSpace =
            RootTabChromeSpace(
                if (rail && !rtl) maxOf(left, railWidth) else left,
                if (rail && rtl) maxOf(right, railWidth) else right,
                maxOf(bottom, ime, if (rail) 0 else barHeight)
            )
    }
}
