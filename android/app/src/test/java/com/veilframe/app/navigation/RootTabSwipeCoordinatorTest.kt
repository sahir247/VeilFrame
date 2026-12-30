package com.veilframe.app.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RootTabSwipeCoordinatorTest {
    @Test fun ltrSwipeMatchesBottomNavbarOrder() {
        // Finger swipes left (dx < 0) to advance Home -> Tools -> Library
        assertEquals(ScreenState.TOOLS, RootTabSwipeCoordinator.targetFor(ScreenState.HOME, -100f, 10f, 72f))
        assertEquals(ScreenState.LIBRARY, RootTabSwipeCoordinator.targetFor(ScreenState.TOOLS, -100f, -10f, 72f))
        assertNull(RootTabSwipeCoordinator.targetFor(ScreenState.LIBRARY, -100f, 0f, 72f))
        // Finger swipes right (dx > 0) to move back Library -> Tools -> Home
        assertEquals(ScreenState.TOOLS, RootTabSwipeCoordinator.targetFor(ScreenState.LIBRARY, 100f, 10f, 72f))
        assertEquals(ScreenState.HOME, RootTabSwipeCoordinator.targetFor(ScreenState.TOOLS, 100f, -10f, 72f))
        assertNull(RootTabSwipeCoordinator.targetFor(ScreenState.HOME, 100f, 0f, 72f))
    }

    @Test fun rtlSwipeMirrorsBottomNavbarOrder() {
        assertEquals(ScreenState.TOOLS, RootTabSwipeCoordinator.targetFor(ScreenState.HOME, 100f, 0f, 72f, isRtl = true))
        assertEquals(ScreenState.LIBRARY, RootTabSwipeCoordinator.targetFor(ScreenState.TOOLS, 100f, 0f, 72f, isRtl = true))
        assertNull(RootTabSwipeCoordinator.targetFor(ScreenState.LIBRARY, 100f, 0f, 72f, isRtl = true))
        assertEquals(ScreenState.TOOLS, RootTabSwipeCoordinator.targetFor(ScreenState.LIBRARY, -100f, 0f, 72f, isRtl = true))
        assertEquals(ScreenState.HOME, RootTabSwipeCoordinator.targetFor(ScreenState.TOOLS, -100f, 0f, 72f, isRtl = true))
        assertNull(RootTabSwipeCoordinator.targetFor(ScreenState.HOME, -100f, 0f, 72f, isRtl = true))
    }

    @Test fun shortVerticalDiagonalAndWrongDirectionGesturesDoNotSwitchTabs() {
        assertNull(RootTabSwipeCoordinator.targetFor(ScreenState.HOME, -40f, 0f, 72f))
        assertNull(RootTabSwipeCoordinator.targetFor(ScreenState.HOME, -100f, 110f, 72f))
        assertNull(RootTabSwipeCoordinator.targetFor(ScreenState.HOME, -100f, 80f, 72f))
        assertNull(RootTabSwipeCoordinator.targetFor(ScreenState.HOME, 100f, 0f, 72f))
        assertNull(RootTabSwipeCoordinator.targetFor(ScreenState.LIBRARY, -100f, 0f, 72f))
    }

    @Test fun featureWorkspacesAreNotRootSwipeTargets() {
        val rootTabs = setOf(ScreenState.HOME, ScreenState.TOOLS, ScreenState.LIBRARY)
        for (screen in ScreenState.entries.filterNot { it in rootTabs }) {
            assertNull(RootTabSwipeCoordinator.targetFor(screen, 100f, 0f, 72f))
            assertNull(RootTabSwipeCoordinator.targetFor(screen, -100f, 0f, 72f))
        }
    }
}
