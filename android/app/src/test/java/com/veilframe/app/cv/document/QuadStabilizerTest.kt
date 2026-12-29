package com.veilframe.app.cv.document

import com.veilframe.app.cv.geometry.createQuad
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.opencv.core.Point

class QuadStabilizerTest {

    private fun sampleQuad(offset: Double = 0.0): List<Point> = listOf(
        Point(100.0 + offset, 100.0 + offset),
        Point(500.0 + offset, 100.0 + offset),
        Point(500.0 + offset, 700.0 + offset),
        Point(100.0 + offset, 700.0 + offset)
    )

    @Test
    fun testStabilizerConvergesToStableAfterSufficientHits() {
        var currentTime = 1000L
        val stabilizer = QuadStabilizer(
            alpha = 0.5f,
            stableHits = 3,
            maxConsecutiveMisses = 2,
            maxAgeMs = 500L,
            timeProvider = { currentTime }
        )

        assertEquals(QuadStabilizer.State.SEARCHING, stabilizer.state)

        // Frame 1
        val res1 = stabilizer.update(sampleQuad(0.0))
        assertNotNull(res1)
        assertEquals(QuadStabilizer.State.TRACKING, stabilizer.state)
        assertFalse(stabilizer.isPredicted)

        // Frame 2
        currentTime += 33L
        val res2 = stabilizer.update(sampleQuad(2.0))
        assertNotNull(res2)
        assertEquals(QuadStabilizer.State.TRACKING, stabilizer.state)

        // Frame 3
        currentTime += 33L
        val res3 = stabilizer.update(sampleQuad(1.0))
        assertNotNull(res3)
        assertEquals(QuadStabilizer.State.STABLE, stabilizer.state)
    }

    @Test
    fun testStabilizerBoundedMissExpiry() {
        var currentTime = 1000L
        val stabilizer = QuadStabilizer(
            stableHits = 2,
            maxConsecutiveMisses = 2,
            maxAgeMs = 300L,
            timeProvider = { currentTime }
        )

        // Acquire stable track
        stabilizer.update(sampleQuad(0.0))
        currentTime += 33L
        stabilizer.update(sampleQuad(0.0))
        assertEquals(QuadStabilizer.State.STABLE, stabilizer.state)

        // Miss 1: Within tolerance, should hold predicted quad
        currentTime += 33L
        val held1 = stabilizer.update(null)
        assertNotNull("One miss should hold smoothed quad", held1)
        assertTrue("Held quad must be flagged as predicted", stabilizer.isPredicted)
        assertEquals(QuadStabilizer.State.TRACKING, stabilizer.state)

        // Miss 2: Within tolerance
        currentTime += 33L
        val held2 = stabilizer.update(null)
        assertNotNull("Second miss within maxConsecutiveMisses holds quad", held2)
        assertTrue(stabilizer.isPredicted)

        // Miss 3: Exceeds maxConsecutiveMisses (2), should immediately reset
        currentTime += 33L
        val held3 = stabilizer.update(null)
        assertNull("Third consecutive miss must expire and reset track", held3)
        assertEquals(QuadStabilizer.State.SEARCHING, stabilizer.state)
    }

    @Test
    fun testStabilizerWallClockTimeExpiry() {
        var currentTime = 1000L
        val stabilizer = QuadStabilizer(
            stableHits = 2,
            maxConsecutiveMisses = 5,
            maxAgeMs = 200L,
            timeProvider = { currentTime }
        )

        stabilizer.update(sampleQuad(0.0))
        currentTime += 33L
        stabilizer.update(sampleQuad(0.0))

        // Miss after 500ms (exceeds maxAgeMs 200ms)
        currentTime += 500L
        val res = stabilizer.update(null)
        assertNull("Stale quad older than maxAgeMs must expire immediately", res)
        assertEquals(QuadStabilizer.State.SEARCHING, stabilizer.state)
    }

    @Test
    fun testUpdateQuadAndLerpHelpers() {
        val p1 = com.veilframe.app.cv.geometry.Point(0.0, 0.0)
        val p2 = com.veilframe.app.cv.geometry.Point(10.0, 20.0)
        val mid = lerp(p1, p2, 0.5f)
        assertEquals(5.0, mid.x, 0.001)
        assertEquals(10.0, mid.y, 0.001)

        val quad1 = createQuad(listOf(
            com.veilframe.app.cv.geometry.Point(0.0, 0.0),
            com.veilframe.app.cv.geometry.Point(100.0, 0.0),
            com.veilframe.app.cv.geometry.Point(100.0, 100.0),
            com.veilframe.app.cv.geometry.Point(0.0, 100.0)
        ))
        val quad2 = createQuad(listOf(
            com.veilframe.app.cv.geometry.Point(10.0, 10.0),
            com.veilframe.app.cv.geometry.Point(110.0, 10.0),
            com.veilframe.app.cv.geometry.Point(110.0, 110.0),
            com.veilframe.app.cv.geometry.Point(10.0, 110.0)
        ))
        val lerped = lerpQuad(quad1, quad2, 0.5f)
        assertEquals(5.0, lerped.topLeft.x, 0.001)
        assertEquals(5.0, lerped.topLeft.y, 0.001)

        val stabilizer = QuadStabilizer()
        val quadRes = stabilizer.updateQuad(quad1)
        assertNotNull(quadRes)
        val nullRes = stabilizer.updateQuad(null)
        assertNotNull(nullRes)
    }

    @Test
    fun testSingleCornerJumpResetsTrackInsteadOfAveragingOut() {
        var now = 1000L
        val stabilizer = QuadStabilizer(
            alpha = 0.24f,
            matchTolerancePx = 36.0,
            stableHits = 3,
            deadbandPx = 2.5,
            timeProvider = { now },
        )
        stabilizer.update(sampleQuad(0.0))
        now += 33L
        stabilizer.update(sampleQuad(0.0))
        now += 33L
        stabilizer.update(sampleQuad(0.0))
        assertEquals(QuadStabilizer.State.STABLE, stabilizer.state)

        // Mean corner error is 100/4 = 25px (< 36), but one corner jumped 100px (> 36).
        now += 33L
        val jumping = listOf(
            Point(100.0, 100.0),
            Point(600.0, 100.0),
            Point(500.0, 700.0),
            Point(100.0, 700.0),
        )
        stabilizer.update(jumping)
        assertEquals(QuadStabilizer.State.TRACKING, stabilizer.state)
    }

    @Test
    fun testDeadbandFreezesMicroJitterWhenLocked() {
        var now = 1000L
        val stabilizer = QuadStabilizer(
            alpha = 0.24f,
            matchTolerancePx = 36.0,
            stableHits = 2,
            deadbandPx = 2.5,
            timeProvider = { now },
        )
        val initial = stabilizer.update(sampleQuad(0.0))!!
        now += 33L
        // 1.0px shift -> hypot ~1.41px < 2.5px deadband -> corners must stay exact!
        val jittered = stabilizer.update(sampleQuad(1.0))!!
        assertEquals(QuadStabilizer.State.STABLE, stabilizer.state)
        for (i in 0 until 4) {
            assertEquals(initial[i].x, jittered[i].x, 1e-6)
            assertEquals(initial[i].y, jittered[i].y, 1e-6)
        }
    }

    @Test
    fun testSingleFrameTeleportIsRejectedAndTwoFramePanReacquires() {
        var now = 1000L
        val stabilizer = QuadStabilizer(
            alpha = 0.30f,
            stableAlpha = 0.12f,
            matchTolerancePx = 42.0,
            stableHits = 3,
            deadbandPx = 6.0,
            holdStableMisses = 1,
            outlierResetFrames = 2,
            timeProvider = { now },
        )
        stabilizer.update(sampleQuad(0.0))
        now += 33L; stabilizer.update(sampleQuad(0.0))
        now += 33L; val locked = stabilizer.update(sampleQuad(0.0))!!
        assertEquals(QuadStabilizer.State.STABLE, stabilizer.state)

        // Single-frame 90px glitch must NOT yank corners or drop STABLE!
        now += 33L
        val afterGlitch = stabilizer.update(sampleQuad(90.0))!!
        assertEquals(QuadStabilizer.State.STABLE, stabilizer.state)
        assertTrue(stabilizer.isPredicted)
        assertEquals(locked[0].x, afterGlitch[0].x, 1e-6)

        // A single missed frame keeps STABLE calmly when holdStableMisses = 1.
        now += 33L
        stabilizer.update(null)
        assertEquals(QuadStabilizer.State.STABLE, stabilizer.state)
        now += 33L
        stabilizer.update(null)
        assertEquals(QuadStabilizer.State.TRACKING, stabilizer.state)

        // Re-lock and perform a genuine 2-frame pan -> snaps cleanly to new page!
        now += 33L; stabilizer.update(sampleQuad(0.0))
        now += 33L; stabilizer.update(sampleQuad(0.0))
        now += 33L; stabilizer.update(sampleQuad(0.0))
        now += 33L; stabilizer.update(sampleQuad(180.0))
        now += 33L; val panned = stabilizer.update(sampleQuad(180.0))!!
        assertEquals(QuadStabilizer.State.TRACKING, stabilizer.state)
        assertFalse(stabilizer.isPredicted)
        assertEquals(280.0, panned[0].x, 1.0)
    }

    @Test
    fun testMaskTemporalFilterSmoothsFlickerAndResetsOnPan() {
        val filter = MaskTemporalFilter(alpha = 0.35f, resetIouThreshold = 0.55f)
        val w = 4
        val h = 4
        val base = FloatArray(16) { if (it < 8) 1f else 0f }
        val flicker = FloatArray(16) { if (it < 8) 1f else if (it == 8) 1f else 0f }
        val panned = FloatArray(16) { if (it >= 8) 1f else 0f }

        filter.smooth(base, w, h)
        val smoothed = filter.smooth(flicker, w, h)
        // High IoU (8/9 = 0.89 >= 0.55) -> damped to 0.35 instead of jumping to 1.0!
        assertEquals(0.35f, smoothed[8], 1e-4f)

        // Completely disjoint mask (IoU = 0 < 0.55) -> resets instantly with zero ghosting!
        val afterPan = filter.smooth(panned, w, h)
        assertEquals(0f, afterPan[0], 1e-4f)
        assertEquals(1f, afterPan[15], 1e-4f)
    }
}
