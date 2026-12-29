package com.veilframe.app.settings

import android.content.pm.PackageManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppIconManagerTest {

    @Test
    fun defaultStyle_isObsidianSignal() {
        assertEquals(AppIconManager.AppIconStyle.OBSIDIAN_SIGNAL, AppIconManager.DEFAULT_STYLE)
        assertEquals(1, AppIconManager.AppIconStyle.entries.count { it.isDefault })
        assertTrue(AppIconManager.DEFAULT_STYLE.isDefault)
    }

    @Test
    fun allAliasesAndResources_areUnique() {
        val styles = AppIconManager.AppIconStyle.entries
        assertEquals(6, styles.size)
        assertEquals(styles.size, styles.map { it.aliasClassName }.toSet().size)
        assertEquals(styles.size, styles.map { it.labelRes }.toSet().size)
        assertEquals(styles.size, styles.map { it.foregroundRes }.toSet().size)
    }

    @Test
    fun buildComponentTransitions_enablesTargetFirstBeforeDisablingOthers() {
        AppIconManager.AppIconStyle.entries.forEach { target ->
            val transitions = AppIconManager.buildComponentTransitions(target)
            assertEquals(AppIconManager.AppIconStyle.entries.size, transitions.size)
            assertEquals(target, transitions.first().first)
            assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, transitions.first().second)
            assertTrue(
                transitions.drop(1).all {
                    it.first != target && it.second == PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                },
            )
        }
    }

    @Test
    fun resolveActiveStyle_prefersEnabledComponentThenPersistedThenDefault() {
        val defaultStates = AppIconManager.AppIconStyle.entries.associateWith {
            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
        }
        assertEquals(
            AppIconManager.AppIconStyle.OBSIDIAN_SIGNAL,
            AppIconManager.resolveActiveStyle(defaultStates, persistedName = null),
        )
        assertEquals(
            AppIconManager.AppIconStyle.BONE_FLOATING,
            AppIconManager.resolveActiveStyle(defaultStates, persistedName = AppIconManager.AppIconStyle.BONE_FLOATING.name),
        )

        val boneEnabled = defaultStates.toMutableMap().apply {
            this[AppIconManager.AppIconStyle.BONE_SIGNAL] = PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        }
        assertEquals(
            AppIconManager.AppIconStyle.BONE_SIGNAL,
            AppIconManager.resolveActiveStyle(boneEnabled, persistedName = AppIconManager.AppIconStyle.OBSIDIAN_LEICA.name),
        )
    }
}
