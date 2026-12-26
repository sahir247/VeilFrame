package com.veilframe.app.ui.navigation

import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.view.ContextThemeWrapper
import com.google.android.material.color.MaterialColors
import com.veilframe.app.R
import com.veilframe.app.ui.theme.ShellThemeStyler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class FluidBottomNavigationViewTest {

    private fun themed(overlay: Int): ContextThemeWrapper =
        ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_VeilFrame).also {
            it.theme.applyStyle(overlay, true)
        }

    @Test
    @Config(qualifiers = "night")
    fun constructsSafelyAndRetainsThemedIndicatorColor() {
        val oled = themed(R.style.ThemeOverlay_VeilFrame_Amoled)
        val nav = FluidBottomNavigationView(oled)
        nav.inflateMenu(R.menu.bottom_nav_menu)
        ShellThemeStyler.styleNavigation(oled, nav)

        val expected = MaterialColors.getColor(
            oled,
            com.google.android.material.R.attr.colorSecondaryContainer,
            Color.MAGENTA,
        )
        assertEquals(expected, nav.itemActiveIndicatorColor!!.defaultColor)

        nav.selectedItemId = R.id.nav_home
        nav.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(1080, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(240, android.view.View.MeasureSpec.AT_MOST),
        )
        nav.layout(0, 0, nav.measuredWidth, nav.measuredHeight)
        nav.draw(Canvas())

        nav.selectedItemId = R.id.nav_library
        nav.draw(Canvas())
        assertEquals(R.id.nav_library, nav.selectedItemId)
    }

    @Test
    @Config(qualifiers = "night")
    fun tabChangeStartsTravelingWithoutTeleportingOnSameSizeRelayout() {
        val oled = themed(R.style.ThemeOverlay_VeilFrame_Amoled)
        val nav = FluidBottomNavigationView(oled)
        nav.inflateMenu(R.menu.bottom_nav_menu)
        ShellThemeStyler.styleNavigation(oled, nav)
        nav.selectedItemId = R.id.nav_home

        val wSpec = android.view.View.MeasureSpec.makeMeasureSpec(1080, android.view.View.MeasureSpec.EXACTLY)
        val hSpec = android.view.View.MeasureSpec.makeMeasureSpec(240, android.view.View.MeasureSpec.AT_MOST)
        val shadowActivity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        shadowActivity.setContentView(nav)
        nav.measure(wSpec, hSpec)
        nav.layout(0, 0, nav.measuredWidth, nav.measuredHeight)
        val homeCenterX = nav.currentIndicatorCenterX()

        // Selecting Library must keep indicator starting at Home and launch springs
        // even when BottomNavigationView triggers a same-size label-swap layout pass.
        nav.selectedItemId = R.id.nav_library
        nav.requestLayout()
        nav.layout(0, 0, nav.measuredWidth, nav.measuredHeight)
        val startCenterX = nav.currentIndicatorCenterX()
        assertEquals(homeCenterX, startCenterX, 1f)
        org.junit.Assert.assertTrue("Expected traveling springs to be running after tab switch", nav.isIndicatorAnimating())
    }

    @Test
    @Config(qualifiers = "night")
    fun rebindingPaletteUpdatesStoredIndicatorColor() {
        val ocean = themed(R.style.ThemeOverlay_VeilFrame_Palette_Ocean)
        val oled = themed(R.style.ThemeOverlay_VeilFrame_Amoled)
        val nav = FluidBottomNavigationView(ocean)
        ShellThemeStyler.styleNavigation(ocean, nav)
        val oceanColor = nav.itemActiveIndicatorColor!!.defaultColor

        ShellThemeStyler.styleNavigation(oled, nav)
        val oledColor = nav.itemActiveIndicatorColor!!.defaultColor
        assertEquals(
            MaterialColors.getColor(
                oled,
                com.google.android.material.R.attr.colorSecondaryContainer,
                Color.MAGENTA,
            ),
            oledColor,
        )
        assertNotEquals(oceanColor, oledColor)

        nav.itemActiveIndicatorColor = ColorStateList.valueOf(Color.CYAN)
        assertEquals(Color.CYAN, nav.itemActiveIndicatorColor!!.defaultColor)
    }
}
