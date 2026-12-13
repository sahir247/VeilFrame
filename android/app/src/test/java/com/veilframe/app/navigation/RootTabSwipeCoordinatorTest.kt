package com.veilframe.app.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RootTabSwipeCoordinatorTest {
    @Test fun physicalRightFromHomeAndLeftFromToolsSwitchTabs() {
        assertEquals(ScreenState.TOOLS, RootTabSwipeCoordinator.targetFor(ScreenState.HOME, 100f, 10f, 72f))
        assertEquals(ScreenState.HOME, RootTabSwipeCoordinator.targetFor(ScreenState.TOOLS, -100f, -10f, 72f))
    }

    @Test fun shortVerticalDiagonalAndWrongDirectionGesturesDoNotSwitchTabs() {
        assertNull(RootTabSwipeCoordinator.targetFor(ScreenState.HOME, 40f, 0f, 72f))
        assertNull(RootTabSwipeCoordinator.targetFor(ScreenState.HOME, 100f, 110f, 72f))
        assertNull(RootTabSwipeCoordinator.targetFor(ScreenState.HOME, 100f, 80f, 72f))
        assertNull(RootTabSwipeCoordinator.targetFor(ScreenState.HOME, -100f, 0f, 72f))
        assertNull(RootTabSwipeCoordinator.targetFor(ScreenState.TOOLS, 100f, 0f, 72f))
    }

    @Test fun featureWorkspacesAndLibraryAreNotRootSwipeTargets() {
        for (screen in ScreenState.entries.filter { it != ScreenState.HOME && it != ScreenState.TOOLS }) {
            assertNull(RootTabSwipeCoordinator.targetFor(screen, 100f, 0f, 72f))
            assertNull(RootTabSwipeCoordinator.targetFor(screen, -100f, 0f, 72f))
        }
    }
}
