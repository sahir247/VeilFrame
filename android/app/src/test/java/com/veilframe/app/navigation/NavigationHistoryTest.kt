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

    @Test fun scannerTransientScreensCollapseToRecoverableEntry() {
        val history = NavigationHistory(ScreenState.DOCUMENT_SCANNER_EDITOR, ScreenState.DOCUMENT_SCANNER_PAGES,
            ScreenState.TOOLS, listOf(ScreenState.TOOLS, ScreenState.DOCUMENT_SCANNER_ENTRY, ScreenState.DOCUMENT_SCANNER_PAGES))
        val restored = history.forRecreation()
        assertEquals(ScreenState.DOCUMENT_SCANNER_ENTRY, restored.current)
        assertEquals(listOf(ScreenState.TOOLS), restored.stack)
        assertEquals(ScreenState.TOOLS, restored.previous)
    }

    @Test fun nestedModeArgumentsRoundTripAndSurviveNormalization() {
        val history = NavigationHistory(ScreenState.PDF_QUICK_TOOL, ScreenState.PDF_STUDIO, ScreenState.TOOLS,
            listOf(ScreenState.TOOLS, ScreenState.TOOL, ScreenState.PDF_STUDIO),
            "REORDER", listOf(null, "IMAGE_CLEANER", null))
        assertEquals(history, NavigationHistory.decode(history.encode()))
        assertEquals(history, history.forRecreation())
    }

    @Test fun rejectsForeignModeAndUnknownArguments() {
        assertNull(NavigationHistory.decode(listOf("2", "PDF_QUICK_TOOL|IMAGE_CLEANER", "TOOLS", "TOOLS")))
        assertNull(NavigationHistory.decode(listOf("2", "HOME|MERGE", "TOOLS", "TOOLS")))
        assertNull(NavigationHistory.decode(listOf("2", "TOOL|MISSING", "TOOLS", "TOOLS")))
    }

    @Test fun liveHistoryRetainsAnchorAndRecentRoutesWithinSavedStateBudget() {
        val stack = NavigationRouteStack()
        stack.addLast(ScreenState.TOOLS)
        repeat(300) { index ->
            stack.addLast(if (index % 2 == 0) ScreenState.PDF_STUDIO else ScreenState.PDF_SIGNATURE)
        }
        val history = stack.history(ScreenState.PDF_QUICK_TOOL, ScreenState.PDF_SIGNATURE, ScreenState.TOOLS)
        assertEquals(ScreenState.TOOLS, history.stack.first())
        assertEquals(ScreenState.PDF_SIGNATURE, history.stack.last())
        org.junit.Assert.assertTrue(history.stack.size <= NavigationHistory.MAX_DEPTH)
        org.junit.Assert.assertTrue(history.isValid())
        assertEquals(history, NavigationHistory.decode(history.encode()))
    }

    @Test fun repeatedAdjacentRouteDoesNotInvalidateHistory() {
        val stack = NavigationRouteStack()
        stack.addLast(ScreenState.TOOLS)
        stack.addLast(ScreenState.TOOLS)
        assertEquals(listOf(ScreenState.TOOLS), stack.toList())
    }

    @Test fun oldHistoryRemainsReadable() {
        val history = NavigationHistory.decode(listOf("1", "PDF_QUICK_TOOL", "PDF_STUDIO", "TOOLS", "TOOLS", "PDF_STUDIO"))
        assertEquals(listOf(null, null), history?.stackModes)
        assertNull(history?.currentMode)
    }
}
