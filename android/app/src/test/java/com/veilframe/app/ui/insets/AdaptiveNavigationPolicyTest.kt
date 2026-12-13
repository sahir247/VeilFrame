package com.veilframe.app.ui.insets

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveNavigationPolicyTest {
    @Test fun measuredWidthTakesPrecedenceOverConfiguration() {
        assertFalse(AdaptiveNavigationPolicy.usesRail(1198, 0, 0, 2f, 900))
        assertTrue(AdaptiveNavigationPolicy.usesRail(1200, 0, 0, 2f, 300))
    }

    @Test fun cutoutReducesUsableWidth() {
        assertFalse(AdaptiveNavigationPolicy.usesRail(1240, 24, 24, 2f, 620))
        assertTrue(AdaptiveNavigationPolicy.usesRail(1240, 20, 20, 2f, 620))
    }

    @Test fun preLayoutFallsBackToConfiguration() {
        assertTrue(AdaptiveNavigationPolicy.usesRail(0, 0, 0, 2f, 600))
        assertFalse(AdaptiveNavigationPolicy.usesRail(0, 0, 0, 2f, 599))
    }
}
