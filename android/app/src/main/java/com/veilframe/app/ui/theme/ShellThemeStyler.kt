package com.veilframe.app.ui.theme

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import com.google.android.material.color.MaterialColors
import com.google.android.material.navigation.NavigationBarView
import android.graphics.drawable.ColorDrawable
import com.veilframe.app.navigation.WorkspaceSurfaceRenderer
import com.veilframe.app.databinding.ActivityMainBinding
import com.veilframe.app.databinding.scrollHome

/** Rebind shell colors against the current Activity overlay after each inflation. */
object ShellThemeStyler {
    internal fun navigationItemTint(context: Context): ColorStateList = ColorStateList(
        arrayOf(
            intArrayOf(-android.R.attr.state_enabled),
            intArrayOf(android.R.attr.state_checked),
            intArrayOf()
        ),
        intArrayOf(
            MaterialColors.getColor(context, com.google.android.material.R.attr.colorOutline, Color.GRAY),
            MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSecondaryContainer, Color.WHITE),
            MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSurfaceVariant, Color.GRAY)
        )
    )

    /** A single opaque canvas role for the shell and root-tab pages in every palette. */
    internal fun shellCanvas(context: Context): Int = WorkspaceSurfaceRenderer.resolveOpaqueBackgroundColor(context)

    /** Real NavigationBarView binding; callable by visual Robolectric contracts. */
    internal fun styleNavigation(context: Context, nav: NavigationBarView) {
        nav.setBackgroundColor(shellCanvas(context))
        val tint = navigationItemTint(context)
        nav.setItemIconTintList(tint)
        nav.setItemTextColor(tint)
        nav.setItemActiveIndicatorColor(ColorStateList.valueOf(
            MaterialColors.getColor(context, com.google.android.material.R.attr.colorSecondaryContainer, Color.DKGRAY)
        ))
        (nav as? com.veilframe.app.ui.navigation.FluidBottomNavigationView)?.refreshThemeColor()
    }

    fun apply(activity: Activity, binding: ActivityMainBinding) {
        val canvas = shellCanvas(activity)
        activity.window.setBackgroundDrawable(ColorDrawable(canvas))
        binding.rootCoordinator.setBackgroundColor(canvas)
        binding.scrollHome.setBackgroundColor(canvas)
        binding.layoutToolsCatalogue.root.setBackgroundColor(canvas)
        binding.layoutLibrary.root.setBackgroundColor(canvas)
        val onSurface = MaterialColors.getColor(activity, com.google.android.material.R.attr.colorOnSurface, Color.WHITE)
        for (nav: NavigationBarView in listOf(binding.bottomNavigation, binding.navigationRail)) {
            styleNavigation(activity, nav)
        }
        // Rebind both shell headers as well as the dedicated Settings header
        // so neither navigation mode can show a raised/off-palette band.
        binding.appBarLayout.setBackgroundColor(canvas)
        binding.toolbarHome.setBackgroundColor(canvas)
        binding.toolbarTool.setBackgroundColor(canvas)
        binding.btnSettings.iconTint = ColorStateList.valueOf(onSurface)
        binding.btnToolSettings.iconTint = ColorStateList.valueOf(onSurface)
        binding.btnBackToHome.iconTint = ColorStateList.valueOf(onSurface)
        // The Settings sheet has its own canvas and header, including in OLED.
        binding.containerSettings.setBackgroundColor(canvas)
        binding.layoutSettingsPanel.root.setBackgroundColor(canvas)
        binding.layoutSettingsPanel.settingsHeaderBar.setBackgroundColor(canvas)
        binding.layoutSettingsPanel.tvSettingsHeaderTitle.setTextColor(onSurface)
        binding.layoutSettingsPanel.btnSettingsClose.iconTint = ColorStateList.valueOf(onSurface)
    }
}
