package com.veilframe.app.ui.compose.theme

import android.content.Context
import android.content.res.Configuration
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.expressiveLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.google.android.material.color.DynamicColors
import com.veilframe.app.R
import com.veilframe.app.settings.ThemeSettingsManager
import com.veilframe.app.ui.compose.components.VfImeFocusDismissEffect

/** Reactive Compose state bridge so font switches recompose live across all Compose surfaces. */
object VeilFrameTypographyBus {
    var overrideStyle by mutableStateOf<ThemeSettingsManager.TypographyStyle?>(null)
        private set

    fun notifyChanged(style: ThemeSettingsManager.TypographyStyle) {
        overrideStyle = style
    }
}

fun veilFrameFontFamily(style: ThemeSettingsManager.TypographyStyle): FontFamily = when (style) {
    ThemeSettingsManager.TypographyStyle.SYSTEM -> FontFamily.Default
    // Montserrat Regular and Granite Fixed C Regular are single-weight (400) static TTFs;
    // declare only FontWeight.Normal so Compose can synthesize heavier weights honestly rather
    // than mapping static Regular glyphs as native Medium/SemiBold/Bold.
    ThemeSettingsManager.TypographyStyle.DEFAULT -> FontFamily(
        Font(R.font.font_sans, weight = FontWeight.Normal),
    )
    ThemeSettingsManager.TypographyStyle.MONOSPACE -> FontFamily(
        Font(R.font.font_mono, weight = FontWeight.Normal),
    )
    // Podkova is a true variable font (wght 400..800); pass explicit FontVariation axes.
    ThemeSettingsManager.TypographyStyle.SERIF -> FontFamily(
        Font(
            R.font.font_serif,
            weight = FontWeight.Normal,
            variationSettings = FontVariation.Settings(FontVariation.weight(400)),
        ),
        Font(
            R.font.font_serif,
            weight = FontWeight.Medium,
            variationSettings = FontVariation.Settings(FontVariation.weight(500)),
        ),
        Font(
            R.font.font_serif,
            weight = FontWeight.SemiBold,
            variationSettings = FontVariation.Settings(FontVariation.weight(600)),
        ),
        Font(
            R.font.font_serif,
            weight = FontWeight.Bold,
            variationSettings = FontVariation.Settings(FontVariation.weight(700)),
        ),
    )
}

/**
 * Brightness-aware semantic status color pairs guaranteed `>= 4.5:1` for small labels across
 * Light, Dark, OLED, and Dynamic themes (fixes `#12` QR Scannable / Needs fix contrast failures).
 */
@Immutable
data class VeilFrameSemanticColors(
    val successContainer: Color,
    val onSuccessContainer: Color,
    val warningContainer: Color,
    val onWarningContainer: Color,
    val infoContainer: Color,
    val onInfoContainer: Color,
)

private val LocalVeilFrameSemanticColors = staticCompositionLocalOf {
    resolveVeilFrameSemanticColors(night = false, amoled = false)
}

object VeilFrameTheme {
    val semantic: VeilFrameSemanticColors
        @Composable
        @ReadOnlyComposable
        get() = LocalVeilFrameSemanticColors.current
}

internal fun resolveVeilFrameSemanticColors(night: Boolean, amoled: Boolean): VeilFrameSemanticColors =
    if (night) {
        VeilFrameSemanticColors(
            successContainer = if (amoled) Color(0xFF0E261A) else Color(0xFF143222),
            onSuccessContainer = Color(0xFF86EFAC),
            warningContainer = if (amoled) Color(0xFF281D07) else Color(0xFF33250B),
            onWarningContainer = Color(0xFFFCD34D),
            infoContainer = if (amoled) Color(0xFF0D2136) else Color(0xFF142E49),
            onInfoContainer = Color(0xFF93C5FD),
        )
    } else {
        VeilFrameSemanticColors(
            successContainer = Color(0xFFDCFCE7),
            onSuccessContainer = Color(0xFF14532D),
            warningContainer = Color(0xFFFEF3C7),
            onWarningContainer = Color(0xFF78350F),
            infoContainer = Color(0xFFDBEAFE),
            onInfoContainer = Color(0xFF1E3A8A),
        )
    }

/**
 * VeilFrame Material 3 Expressive root theme (`androidx.compose.material3:1.5.0-beta02`).
 * Mirrors [ThemeSettingsManager] preferences verbatim: Light, Dark, AMOLED true-black,
 * Dynamic Color, all 5 custom accent palettes, and typography style selection.
 */
@Composable
fun VeilFrameExpressiveTheme(
    context: Context = LocalContext.current,
    content: @Composable () -> Unit,
) {
    val uiMode = LocalConfiguration.current.uiMode
    val night = isNightActive(context, uiMode)
    val amoled = ThemeSettingsManager.isAmoledActive(context) && night
    val scheme = remember(
        uiMode,
        ThemeSettingsManager.getThemeMode(context),
        ThemeSettingsManager.isDynamicColorEnabled(context),
        ThemeSettingsManager.getAccentPalette(context),
    ) {
        resolveVeilFrameColorScheme(context, uiMode)
    }
    val semanticColors = remember(night, amoled) {
        resolveVeilFrameSemanticColors(night = night, amoled = amoled)
    }
    val activeTypo = VeilFrameTypographyBus.overrideStyle ?: ThemeSettingsManager.getTypographyStyle(context)
    val typography = remember(activeTypo) {
        resolveVeilFrameTypography(activeTypo)
    }

    CompositionLocalProvider(LocalVeilFrameSemanticColors provides semanticColors) {
        MaterialExpressiveTheme(
            colorScheme = scheme,
            motionScheme = MotionScheme.expressive(),
            typography = typography,
            content = {
                VfImeFocusDismissEffect()
                content()
            },
        )
    }
}

/**
 * Installs Compose view-tree owners on a standalone [android.app.Dialog]'s decor view so
 * [ComposeView] attaches cleanly on device and in Robolectric tests without crashing.
 */
fun attachVeilFrameDialogOwners(dialog: android.app.Dialog, context: Context) {
    val decor = dialog.window?.decorView ?: return
    val lifecycleOwner = (context as? androidx.lifecycle.LifecycleOwner)
        ?: (dialog as? androidx.lifecycle.LifecycleOwner)
    val viewModelStoreOwner = context as? androidx.lifecycle.ViewModelStoreOwner
    val savedStateOwner = (context as? androidx.savedstate.SavedStateRegistryOwner)
        ?: (dialog as? androidx.savedstate.SavedStateRegistryOwner)
    if (lifecycleOwner != null) {
        decor.setViewTreeLifecycleOwner(lifecycleOwner)
    }
    if (viewModelStoreOwner != null) {
        decor.setViewTreeViewModelStoreOwner(viewModelStoreOwner)
    }
    if (savedStateOwner != null) {
        decor.setViewTreeSavedStateRegistryOwner(savedStateOwner)
    }
}

private fun isNightActive(context: Context, uiMode: Int): Boolean = when (ThemeSettingsManager.getThemeMode(context)) {
    ThemeSettingsManager.ThemeMode.LIGHT -> false
    ThemeSettingsManager.ThemeMode.DARK,
    ThemeSettingsManager.ThemeMode.AMOLED,
    -> true
    ThemeSettingsManager.ThemeMode.SYSTEM ->
        (uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
}

private fun resolveVeilFrameColorScheme(context: Context, uiMode: Int): ColorScheme {
    val night = isNightActive(context, uiMode)
    val amoled = ThemeSettingsManager.isAmoledActive(context)
    val dynamicEnabled = ThemeSettingsManager.isDynamicColorEnabled(context) && DynamicColors.isDynamicColorAvailable()

    val base = if (dynamicEnabled) {
        if (night) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else {
        paletteColorScheme(ThemeSettingsManager.getAccentPalette(context), night)
    }

    return if (amoled && night) {
        // True neutral carbon OLED surface ladder matching ThemeOverlay.VeilFrame.Amoled.
        base.copy(
            background = Color.Black,
            surface = Color(0xFF141417),
            surfaceVariant = Color(0xFF1E1E22),
            surfaceContainerLowest = Color.Black,
            surfaceContainerLow = Color(0xFF0C0C0E),
            surfaceContainer = Color(0xFF141417),
            surfaceContainerHigh = Color(0xFF1E1E22),
            surfaceContainerHighest = Color(0xFF28282D),
            outlineVariant = Color(0xFF2C2C32),
        )
    } else {
        base
    }
}

internal fun paletteColorScheme(
    palette: ThemeSettingsManager.AccentPalette,
    night: Boolean,
): ColorScheme {
    val neutral = if (night) {
        darkColorScheme(
            background = Color(0xFF111113),
            surface = Color(0xFF1B1B1F),
            surfaceVariant = Color(0xFF25252A),
            surfaceContainerLowest = Color(0xFF0A0A0C),
            surfaceContainerLow = Color(0xFF161619),
            surfaceContainer = Color(0xFF1B1B1F),
            surfaceContainerHigh = Color(0xFF25252A),
            surfaceContainerHighest = Color(0xFF303036),
            onSurface = Color(0xFFF4F4F5),
            onSurfaceVariant = Color(0xFFA1A1AA),
            outline = Color(0xFF52525B),
            outlineVariant = Color(0xFF3F3F46),
            error = Color(0xFFBA5D60),
            errorContainer = Color(0xFF291617),
        )
    } else {
        expressiveLightColorScheme().copy(
            background = Color(0xFFECEFF4),
            surface = Color.White,
            surfaceVariant = Color(0xFFE6EAF2),
            surfaceContainerLowest = Color.White,
            surfaceContainerLow = Color(0xFFF8F9FC),
            surfaceContainer = Color(0xFFE8ECF3),
            surfaceContainerHigh = Color(0xFFDEE3EC),
            surfaceContainerHighest = Color(0xFFD2D8E4),
            onSurface = Color(0xFF09090B),
            onSurfaceVariant = Color(0xFF52525B),
            outline = Color(0xFFA1A1AA),
            outlineVariant = Color(0xFFD4D4D8),
            error = Color(0xFFC53030),
            errorContainer = Color(0xFFFED7D7),
        )
    }

    return when (palette) {
        ThemeSettingsManager.AccentPalette.MONOCHROME -> if (night) {
            neutral.copy(
                primary = Color(0xFFE4E4E7),
                onPrimary = Color(0xFF121214),
                primaryContainer = Color(0xFF27272A),
                onPrimaryContainer = Color(0xFFF4F4F5),
                secondary = Color(0xFFA1A1AA),
                onSecondary = Color(0xFF121214),
                secondaryContainer = Color(0xFF27272A),
                onSecondaryContainer = Color(0xFFF4F4F5),
                tertiary = Color(0xFFD4D4D8),
                onTertiary = Color(0xFF121214),
                tertiaryContainer = Color(0xFF2C2C32),
                onTertiaryContainer = Color(0xFFF4F4F5),
            )
        } else {
            neutral.copy(
                primary = Color(0xFF18181B),
                onPrimary = Color.White,
                primaryContainer = Color(0xFFE4E4E7),
                onPrimaryContainer = Color(0xFF18181B),
                secondary = Color(0xFF52525B),
                onSecondary = Color(0xFFFAFAFA),
                secondaryContainer = Color(0xFFE4E4E7),
                onSecondaryContainer = Color(0xFF18181B),
                tertiary = Color(0xFF3F3F46),
                onTertiary = Color(0xFFFAFAFA),
                tertiaryContainer = Color(0xFFD4D4D8),
                onTertiaryContainer = Color(0xFF18181B),
            )
        }
        ThemeSettingsManager.AccentPalette.SAGE -> if (night) {
            neutral.copy(
                primary = Color(0xFF6AA878),
                onPrimary = Color(0xFF0D2814),
                primaryContainer = Color(0xFF1E3826),
                onPrimaryContainer = Color(0xFFDCE8DE),
                secondary = Color(0xFF9DB5A3),
                onSecondary = Color(0xFF16211A),
                secondaryContainer = Color(0xFF2A3A2E),
                onSecondaryContainer = Color(0xFFDCE8DE),
                tertiary = Color(0xFFCBB76E),
                onTertiary = Color(0xFF241D08),
                tertiaryContainer = Color(0xFF332B12),
                onTertiaryContainer = Color(0xFFEFE6C8),
            )
        } else {
            neutral.copy(
                primary = Color(0xFF2E7D32),
                onPrimary = Color.White,
                primaryContainer = Color(0xFFC8E6C9),
                onPrimaryContainer = Color(0xFF10240F),
                secondary = Color(0xFF5B7261),
                onSecondary = Color.White,
                secondaryContainer = Color(0xFFDCE8DE),
                onSecondaryContainer = Color(0xFF16211A),
                tertiary = Color(0xFF7D6B2F),
                onTertiary = Color.White,
                tertiaryContainer = Color(0xFFEFE6C8),
                onTertiaryContainer = Color(0xFF241D08),
            )
        }
        ThemeSettingsManager.AccentPalette.OCEAN -> if (night) {
            neutral.copy(
                primary = Color(0xFF7EA8D4),
                onPrimary = Color(0xFF0A1929),
                primaryContainer = Color(0xFF163050),
                onPrimaryContainer = Color(0xFFD8E3F0),
                secondary = Color(0xFF9FB4CF),
                onSecondary = Color(0xFF12203A),
                secondaryContainer = Color(0xFF2B3A52),
                onSecondaryContainer = Color(0xFFD8E3F0),
                tertiary = Color(0xFF6FC7DC),
                onTertiary = Color(0xFF0A2E36),
                tertiaryContainer = Color(0xFF123844),
                onTertiaryContainer = Color(0xFFCFF3F8),
            )
        } else {
            neutral.copy(
                primary = Color(0xFF1976D2),
                onPrimary = Color.White,
                primaryContainer = Color(0xFFBBDEFB),
                onPrimaryContainer = Color(0xFF0A1929),
                secondary = Color(0xFF51688A),
                onSecondary = Color.White,
                secondaryContainer = Color(0xFFD8E3F0),
                onSecondaryContainer = Color(0xFF12203A),
                tertiary = Color(0xFF0E7490),
                onTertiary = Color.White,
                tertiaryContainer = Color(0xFFCFF3F8),
                onTertiaryContainer = Color(0xFF0A2E36),
            )
        }
        ThemeSettingsManager.AccentPalette.AMBER -> if (night) {
            neutral.copy(
                primary = Color(0xFFD4A44C),
                onPrimary = Color(0xFF291A08),
                primaryContainer = Color(0xFF4A3010),
                onPrimaryContainer = Color(0xFFEBDFCE),
                secondary = Color(0xFFCBB493),
                onSecondary = Color(0xFF2B2013),
                secondaryContainer = Color(0xFF453A28),
                onSecondaryContainer = Color(0xFFEBDFCE),
                tertiary = Color(0xFF79C2BC),
                onTertiary = Color(0xFF10312F),
                tertiaryContainer = Color(0xFF1B4442),
                onTertiaryContainer = Color(0xFFCFE9E6),
            )
        } else {
            neutral.copy(
                primary = Color(0xFFB45309),
                onPrimary = Color.White,
                primaryContainer = Color(0xFFFDE68A),
                onPrimaryContainer = Color(0xFF291A08),
                secondary = Color(0xFF7A6248),
                onSecondary = Color.White,
                secondaryContainer = Color(0xFFEBDFCE),
                onSecondaryContainer = Color(0xFF2B2013),
                tertiary = Color(0xFF2C6E69),
                onTertiary = Color.White,
                tertiaryContainer = Color(0xFFCFE9E6),
                onTertiaryContainer = Color(0xFF10312F),
            )
        }
        ThemeSettingsManager.AccentPalette.VIOLET -> if (night) {
            neutral.copy(
                primary = Color(0xFFA78BFA),
                onPrimary = Color(0xFF1A0E33),
                primaryContainer = Color(0xFF2E1A5C),
                onPrimaryContainer = Color(0xFFE4DEF2),
                secondary = Color(0xFFB7A8DC),
                onSecondary = Color(0xFF1E1633),
                secondaryContainer = Color(0xFF3A2E5C),
                onSecondaryContainer = Color(0xFFE4DEF2),
                tertiary = Color(0xFFEF9BDD),
                onTertiary = Color(0xFF3B1130),
                tertiaryContainer = Color(0xFF5C1E4C),
                onTertiaryContainer = Color(0xFFF8D7EC),
            )
        } else {
            neutral.copy(
                primary = Color(0xFF7C3AED),
                onPrimary = Color.White,
                primaryContainer = Color(0xFFDDD6FE),
                onPrimaryContainer = Color(0xFF1A0E33),
                secondary = Color(0xFF68598C),
                onSecondary = Color.White,
                secondaryContainer = Color(0xFFE4DEF2),
                onSecondaryContainer = Color(0xFF1E1633),
                tertiary = Color(0xFFA33E8C),
                onTertiary = Color.White,
                tertiaryContainer = Color(0xFFF8D7EC),
                onTertiaryContainer = Color(0xFF3B1130),
            )
        }
    }
}

private fun resolveVeilFrameTypography(style: ThemeSettingsManager.TypographyStyle): Typography {
    val base = Typography()
    val family = veilFrameFontFamily(style)
    if (style == ThemeSettingsManager.TypographyStyle.SYSTEM) return base
    val scale = if (style == ThemeSettingsManager.TypographyStyle.MONOSPACE) 1.08f else 1.0f
    fun androidx.compose.ui.text.TextStyle.adapted() = copy(
        fontFamily = family,
        fontSize = fontSize * scale,
        lineHeight = lineHeight * scale,
    )
    return Typography(
        displayLarge = base.displayLarge.adapted(),
        displayMedium = base.displayMedium.adapted(),
        displaySmall = base.displaySmall.adapted(),
        headlineLarge = base.headlineLarge.adapted(),
        headlineMedium = base.headlineMedium.adapted(),
        headlineSmall = base.headlineSmall.adapted(),
        titleLarge = base.titleLarge.adapted(),
        titleMedium = base.titleMedium.adapted(),
        titleSmall = base.titleSmall.adapted(),
        bodyLarge = base.bodyLarge.adapted(),
        bodyMedium = base.bodyMedium.adapted(),
        bodySmall = base.bodySmall.adapted(),
        labelLarge = base.labelLarge.adapted(),
        labelMedium = base.labelMedium.adapted(),
        labelSmall = base.labelSmall.adapted(),
        displayLargeEmphasized = base.displayLargeEmphasized.adapted(),
        displayMediumEmphasized = base.displayMediumEmphasized.adapted(),
        displaySmallEmphasized = base.displaySmallEmphasized.adapted(),
        headlineLargeEmphasized = base.headlineLargeEmphasized.adapted(),
        headlineMediumEmphasized = base.headlineMediumEmphasized.adapted(),
        headlineSmallEmphasized = base.headlineSmallEmphasized.adapted(),
        titleLargeEmphasized = base.titleLargeEmphasized.adapted(),
        titleMediumEmphasized = base.titleMediumEmphasized.adapted(),
        titleSmallEmphasized = base.titleSmallEmphasized.adapted(),
        bodyLargeEmphasized = base.bodyLargeEmphasized.adapted(),
        bodyMediumEmphasized = base.bodyMediumEmphasized.adapted(),
        bodySmallEmphasized = base.bodySmallEmphasized.adapted(),
        labelLargeEmphasized = base.labelLargeEmphasized.adapted(),
        labelMediumEmphasized = base.labelMediumEmphasized.adapted(),
        labelSmallEmphasized = base.labelSmallEmphasized.adapted(),
    )
}
