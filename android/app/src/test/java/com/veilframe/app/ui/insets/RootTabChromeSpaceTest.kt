package com.veilframe.app.ui.insets

import org.junit.Assert.assertEquals
import org.junit.Test

class RootTabChromeSpaceTest {
    @Test fun bottomBarIncludesInsetWithoutDoubleCounting() {
        assertEquals(RootTabChromeSpace(8, 12, 100),
            RootTabChromeSpace.calculate(false, false, 8, 12, 20, 0, 80, 100))
    }
    @Test fun railReservesPhysicalStartAndIme() {
        assertEquals(RootTabChromeSpace(92, 12, 300),
            RootTabChromeSpace.calculate(true, false, 8, 12, 20, 300, 92, 100))
        assertEquals(RootTabChromeSpace(8, 92, 20),
            RootTabChromeSpace.calculate(true, true, 8, 12, 20, 0, 92, 100))
    }
}
