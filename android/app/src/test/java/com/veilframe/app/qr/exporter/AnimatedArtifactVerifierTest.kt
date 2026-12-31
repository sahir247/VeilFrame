package com.veilframe.app.qr.exporter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AnimatedArtifactVerifierTest {
    @Test fun verificationBudgetHasOverflowSentinelAndCannotPassEmptyOrTruncatedDecode() {
        val low = AnimatedArtifactVerifier.frameLimit(512)
        val high = AnimatedArtifactVerifier.frameLimit(2048)
        assertTrue(low in 1..600)
        assertTrue(high in 1 until low)
        AnimatedArtifactVerifier.requireCompleteFrameCount(low, low)
        assertThrows(IllegalArgumentException::class.java) {
            AnimatedArtifactVerifier.requireCompleteFrameCount(low + 1, low)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AnimatedArtifactVerifier.requireCompleteFrameCount(0, low)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AnimatedArtifactVerifier.frameLimit(Int.MAX_VALUE)
        }
    }

    @Test fun partitionsHighRes90FrameAnimationIntoBoundedWindowsWithFinalSentinel() {
        val batch = AnimatedArtifactVerifier.frameLimit(2048)
        assertEquals(24, batch)
        val windows = AnimatedArtifactVerifier.buildWindows(expectedFrameCount = 90, batchLimit = batch)
        assertEquals(4, windows.size)
        assertEquals(0, windows[0].startIndex)
        assertEquals(24, windows[0].maxFramesToVerify)
        assertEquals(24, windows[0].ffmpegFrameCap)
        assertEquals("between(n,0,23)", windows[0].selectExpr)

        assertEquals(24, windows[1].startIndex)
        assertEquals("between(n,24,47)", windows[1].selectExpr)

        assertEquals(48, windows[2].startIndex)
        assertEquals("between(n,48,71)", windows[2].selectExpr)

        assertEquals(72, windows[3].startIndex)
        assertEquals(18, windows[3].maxFramesToVerify)
        assertEquals(19, windows[3].ffmpegFrameCap)
        assertEquals("gte(n,72)", windows[3].selectExpr)
        assertTrue(windows[3].isFinal)
        assertEquals(90, windows.sumOf { it.maxFramesToVerify })

        val midArgs = AnimatedArtifactVerifier.buildFfmpegArgs("in.gif", "out_%06d.png", 2048, windows[1]).toList()
        assertTrue(midArgs.contains("select='between(n,24,47)'"))
        assertTrue(midArgs.contains("passthrough"))
        assertEquals("24", midArgs[midArgs.indexOf("-frames:v") + 1])

        val finalArgs = AnimatedArtifactVerifier.buildFfmpegArgs("in.gif", "out_%06d.png", 2048, windows[3]).toList()
        assertTrue(finalArgs.contains("select='gte(n,72)'"))
        assertEquals("19", finalArgs[finalArgs.indexOf("-frames:v") + 1])

        val single = AnimatedArtifactVerifier.buildWindows(expectedFrameCount = 12, batchLimit = batch).single()
        assertEquals(null, single.selectExpr)
        assertEquals(13, single.ffmpegFrameCap)
        val singleArgs = AnimatedArtifactVerifier.buildFfmpegArgs("in.gif", "out_%06d.png", 2048, single).toList()
        assertTrue(!singleArgs.contains("-vf"))

        val singleHighRes = AnimatedArtifactVerifier.buildWindows(expectedFrameCount = 90, batchLimit = 90).single()
        assertEquals(null, singleHighRes.selectExpr)
        assertEquals(90, singleHighRes.maxFramesToVerify)
        assertEquals(91, singleHighRes.ffmpegFrameCap)
        assertTrue(singleHighRes.isFinal)

        assertThrows(IllegalArgumentException::class.java) {
            AnimatedArtifactVerifier.buildWindows(expectedFrameCount = AnimatedArtifactVerifier.MAX_FRAMES + 1, batchLimit = batch)
        }
    }
}
