package com.veilframe.app.settings

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.content.edit
import com.veilframe.app.R

/**
 * Manages selectable Android launcher icon `<activity-alias>` entries pointing to `MainActivity`.
 *
 * All aliases share the same `MainActivity` target; `SEND`/`VIEW` filters stay directly on
 * `MainActivity` so share-sheet and file-opening behavior never depends on the chosen icon.
 * Always enables the newly selected alias before disabling the others so the app is never left
 * without an active `LAUNCHER` component.
 */
object AppIconManager {

    private const val PREFS_NAME = "veilframe_theme_prefs"
    const val KEY_APP_ICON = "app_icon_style"

    enum class AppIconStyle(
        val aliasClassName: String,
        @StringRes val labelRes: Int,
        @DrawableRes val backgroundRes: Int,
        @DrawableRes val foregroundRes: Int,
        val isDefault: Boolean = false,
    ) {
        OBSIDIAN_SIGNAL(
            aliasClassName = "com.veilframe.app.MainActivityAliasObsidian",
            labelRes = R.string.vf_settings_icon_obsidian,
            backgroundRes = R.drawable.ic_launcher_background,
            foregroundRes = R.drawable.ic_launcher_foreground,
            isDefault = true,
        ),
        BONE_SIGNAL(
            aliasClassName = "com.veilframe.app.MainActivityAliasBone",
            labelRes = R.string.vf_settings_icon_bone,
            backgroundRes = R.drawable.ic_launcher_bone_background,
            foregroundRes = R.drawable.ic_launcher_bone_foreground,
        ),
        BONE_FLOATING(
            aliasClassName = "com.veilframe.app.MainActivityAliasFloating",
            labelRes = R.string.vf_settings_icon_floating,
            backgroundRes = R.drawable.ic_launcher_floating_background,
            foregroundRes = R.drawable.ic_launcher_floating_foreground,
        ),
        BONE_VERMILION_CAP(
            aliasClassName = "com.veilframe.app.MainActivityAliasCapsule",
            labelRes = R.string.vf_settings_icon_capsule,
            backgroundRes = R.drawable.ic_launcher_capsule_background,
            foregroundRes = R.drawable.ic_launcher_capsule_foreground,
        ),
        OBSIDIAN_LEICA(
            aliasClassName = "com.veilframe.app.MainActivityAliasLeica",
            labelRes = R.string.vf_settings_icon_leica,
            backgroundRes = R.drawable.ic_launcher_leica_background,
            foregroundRes = R.drawable.ic_launcher_leica_foreground,
        ),
        OBSIDIAN_MONO(
            aliasClassName = "com.veilframe.app.MainActivityAliasMono",
            labelRes = R.string.vf_settings_icon_mono,
            backgroundRes = R.drawable.ic_launcher_mono_background,
            foregroundRes = R.drawable.ic_launcher_mono_foreground,
        ),
    }

    val DEFAULT_STYLE: AppIconStyle = AppIconStyle.OBSIDIAN_SIGNAL

    /**
     * Returns the exact component-setting updates needed to activate [target], always placing
     * the ENABLE operation first so zero enabled launcher aliases can never happen.
     */
    fun buildComponentTransitions(target: AppIconStyle): List<Pair<AppIconStyle, Int>> {
        val enable = target to PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        val disables = AppIconStyle.entries
            .filter { it != target }
            .map { it to PackageManager.COMPONENT_ENABLED_STATE_DISABLED }
        return listOf(enable) + disables
    }

    /**
     * Resolves the active icon from PackageManager state first (ground truth across launchers and
     * restored manifests), falling back to the persisted preference or [DEFAULT_STYLE].
     */
    fun resolveActiveStyle(
        enabledStates: Map<AppIconStyle, Int>,
        persistedName: String?,
    ): AppIconStyle {
        AppIconStyle.entries.firstOrNull {
            enabledStates[it] == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        }?.let { return it }

        if (!persistedName.isNullOrBlank()) {
            runCatching { AppIconStyle.valueOf(persistedName) }.getOrNull()?.let { return it }
        }

        return AppIconStyle.entries.firstOrNull {
            it.isDefault && enabledStates[it] == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
        } ?: DEFAULT_STYLE
    }

    fun getCurrentIcon(context: Context): AppIconStyle {
        val pm = context.packageManager
        val pkg = context.packageName
        val states = AppIconStyle.entries.associateWith { style ->
            pm.getComponentEnabledSetting(ComponentName(pkg, style.aliasClassName))
        }
        val persisted = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_APP_ICON, null)
        return resolveActiveStyle(states, persisted)
    }

    /**
     * Switches the launcher icon to [target]. Returns true if state changed, false if already
     * active. Uses `DONT_KILL_APP` to avoid tearing down the live UI session when supported.
     */
    fun applyIcon(context: Context, target: AppIconStyle): Boolean {
        val current = getCurrentIcon(context)
        val pm = context.packageManager
        val pkg = context.packageName

        val transitions = buildComponentTransitions(target)
        var changed = false
        for ((style, desiredState) in transitions) {
            val component = ComponentName(pkg, style.aliasClassName)
            if (pm.getComponentEnabledSetting(component) != desiredState) {
                pm.setComponentEnabledSetting(component, desiredState, PackageManager.DONT_KILL_APP)
                changed = true
            }
        }

        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit {
            putString(KEY_APP_ICON, target.name)
        }
        return changed || current != target
    }
}
