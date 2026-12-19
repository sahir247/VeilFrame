package com.veilframe.app.qr.scanner

import org.junit.Assert.*
import org.junit.Test

class QrGalleryRecoveryTest {
    @Test fun fullResolutionTilesOverlapAndCoverOffCenterCodes() {
        val plan = QrGalleryRecovery.plan(4000, 3000)
        assertEquals(1, plan.sample)
        assertTrue(plan.tiles.size <= 36)
        assertTrue(plan.tiles.any { it.left == 0 && it.top == 0 })
        assertTrue(plan.tiles.any { it.right == 4000 && it.bottom == 3000 })
        val row = plan.tiles.filter { it.top == 0 }.sortedBy { it.left }
        assertTrue(row.zipWithNext().all { (a,b) -> a.right > b.left })
    }
    @Test fun giantPanoramasUseBoundedOverlappingSampledTiles() {
        val plan = QrGalleryRecovery.plan(100_000, 3000)
        assertTrue(plan.sample > 1)
        assertTrue(plan.tiles.size <= 36)
        assertTrue(plan.tiles.all { (it.right.toLong()-it.left) <= 1280L*plan.sample &&
            (it.bottom.toLong()-it.top) <= 1280L*plan.sample })
        assertTrue(plan.tiles.any { it.right == 100_000 })
    }
}
