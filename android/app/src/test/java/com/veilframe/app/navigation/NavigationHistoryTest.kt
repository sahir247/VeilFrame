package com.veilframe.app.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NavigationHistoryTest {
    @Test fun nestedPdfHistoryRoundTrips() {
        val history = NavigationHistory(ScreenState.PDF_QUICK_TOOL, ScreenState.PDF_STUDIO,
            ScreenState.TOOLS, listOf(ScreenState.TOOLS, ScreenState.PDF_STUDIO))
        assertEquals(history, NavigationHistory.decode(history.encode()))
    }

    @Test fun rejectsUnknownVersionRoutesAndSelfPop() {
        assertNull(NavigationHistory.decode(listOf("2", "HOME", "HOME", "HOME")))
        assertNull(NavigationHistory.decode(listOf("1", "MISSING", "HOME", "HOME")))
        assertNull(NavigationHistory.decode(listOf("1", "PDF_STUDIO", "TOOLS", "TOOLS", "PDF_STUDIO")))
        assertNull(NavigationHistory.decode(listOf("1", "PDF_STUDIO", "TOOLS", "TOOLS", "TOOLS", "TOOLS")))
        assertNull(NavigationHistory.decode(listOf("1", "PDF_STUDIO", "TOOLS", "PDF_STUDIO")))
    }
}
