package com.veilframe.app.ui.compose.theme

import androidx.compose.ui.graphics.Color
import com.veilframe.app.settings.ThemeSettingsManager
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

class VeilFrameContrastTest {

    private fun linearize(channel: Float): Double =
        if (channel <= 0.04045f) channel / 12.92
        else ((channel + 0.055) / 1.055).pow(2.4)

    private fun luminance(color: Color): Double =
        0.2126 * linearize(color.red) + 0.7152 * linearize(color.green) + 0.0722 * linearize(color.blue)

    private fun contrastRatio(fg: Color, bg: Color): Double {
        val l1 = luminance(fg)
        val l2 = luminance(bg)
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }

    @Test
    fun `semantic status badges meet WCAG AA 4_5 across light dark and oled`() {
        val configs = listOf(
            "Light" to resolveVeilFrameSemanticColors(night = false, amoled = false),
            "Dark" to resolveVeilFrameSemanticColors(night = true, amoled = false),
            "OLED" to resolveVeilFrameSemanticColors(night = true, amoled = true),
        )
        for ((mode, colors) in configs) {
            val checks = listOf(
                "success" to (colors.onSuccessContainer to colors.successContainer),
                "warning" to (colors.onWarningContainer to colors.warningContainer),
                "info" to (colors.onInfoContainer to colors.infoContainer),
            )
            for ((name, pair) in checks) {
                val ratio = contrastRatio(pair.first, pair.second)
                assertTrue(
                    "$mode $name badge contrast must be >= 4.5:1 (was ${"%.2f".format(ratio)}:1)",
                    ratio >= 4.5,
                )
            }
        }
    }

    @Test
    fun `all five accent palettes meet WCAG AA 4_5 for core pairs in light and dark`() {
        for (palette in ThemeSettingsManager.AccentPalette.entries) {
            for (night in listOf(false, true)) {
                val scheme = paletteColorScheme(palette, night)
                val label = "${palette.name}/${if (night) "dark" else "light"}"
                val pairs = listOf(
                    "primary" to (scheme.onPrimary to scheme.primary),
                    "primaryContainer" to (scheme.onPrimaryContainer to scheme.primaryContainer),
                    "secondary" to (scheme.onSecondary to scheme.secondary),
                    "secondaryContainer" to (scheme.onSecondaryContainer to scheme.secondaryContainer),
                    "tertiary" to (scheme.onTertiary to scheme.tertiary),
                    "tertiaryContainer" to (scheme.onTertiaryContainer to scheme.tertiaryContainer),
                )
                for ((role, pair) in pairs) {
                    val ratio = contrastRatio(pair.first, pair.second)
                    assertTrue(
                        "$label $role contrast must be >= 4.5:1 (was ${"%.2f".format(ratio)}:1)",
                        ratio >= 4.5,
                    )
                }
            }
        }
    }
}
