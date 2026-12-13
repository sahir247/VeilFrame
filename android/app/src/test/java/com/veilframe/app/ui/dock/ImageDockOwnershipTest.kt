package com.veilframe.app.ui.dock

import org.junit.Assert.assertEquals
import org.junit.Test

class ImageDockOwnershipTest {
    @Test fun emptyAlwaysOffersPicker() {
        for (bottom in listOf(false, true)) {
            assertEquals(ImageDockOwnership(true, false, false), imageDockOwnership(FloatingActionState.EMPTY, bottom))
        }
    }
    @Test fun readyAndProcessingHaveExactlyOneExecuteOrCancelOwner() {
        for (state in listOf(FloatingActionState.READY, FloatingActionState.PROCESSING)) {
            assertEquals(ImageDockOwnership(true, false, false), imageDockOwnership(state, false))
            assertEquals(ImageDockOwnership(false, true, false), imageDockOwnership(state, true))
        }
    }
    @Test fun completedPreservesReprocessAndSwitchesResultActions() {
        assertEquals(ImageDockOwnership(true, true, false), imageDockOwnership(FloatingActionState.COMPLETED, false))
        assertEquals(ImageDockOwnership(false, true, true), imageDockOwnership(FloatingActionState.COMPLETED, true))
    }
}
