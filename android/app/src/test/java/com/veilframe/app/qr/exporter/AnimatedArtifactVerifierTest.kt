package com.veilframe.app.qr.exporter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test fun uniformSampleIndicesGuaranteeEndpointsGapAndBudget() {
        for (n in listOf(1, 5, 8)) {
            assertEquals((0 until n).toList(), AnimatedArtifactVerifier.buildUniformSampleIndices(n))
        }
        assertEquals(6, AnimatedArtifactVerifier.buildUniformSampleIndices(30).size)
        assertEquals(6, AnimatedArtifactVerifier.buildUniformSampleIndices(60).size)
        assertEquals(8, AnimatedArtifactVerifier.buildUniformSampleIndices(90).size)
        assertEquals(10, AnimatedArtifactVerifier.buildUniformSampleIndices(120).size)
        assertEquals(16, AnimatedArtifactVerifier.buildUniformSampleIndices(600).size)

        for (n in listOf(9, 15, 30, 60, 90, 120, 180, 210, 360, 600)) {
            val idx = AnimatedArtifactVerifier.buildUniformSampleIndices(n)
            assertEquals("First frame must be included for n=$n", 0, idx.first())
            assertEquals("Last frame must be included for n=$n", n - 1, idx.last())
            assertTrue("Uniform cap exceeded for n=$n: ${idx.size}", idx.size <= AnimatedArtifactVerifier.SAMPLED_MAX_UNIFORM_FRAMES)
            val maxBlindGap = idx.zipWithNext { a, b -> b - a - 1 }.maxOrNull() ?: 0
            if (n <= 210) {
                assertTrue(
                    "Blind gap $maxBlindGap exceeds ${AnimatedArtifactVerifier.SAMPLED_MAX_STRIDE - 1} for n=$n",
                    maxBlindGap < AnimatedArtifactVerifier.SAMPLED_MAX_STRIDE,
                )
            }
        }
        val req600 = AnimatedArtifactVerifier.sampledDiskRequirement(artifactLength = 10L * 1024 * 1024, outputSize = 2048, frameCount = 600)
        assertTrue("Sampled disk budget must stay <= 512 MiB even at 2048px x 600f (got $req600)", req600 <= 512L * 1024 * 1024)
    }

    @Test fun adaptiveSampledPassAcceptsCleanRejectsDeadZonesAndProbesIsolatedBlinks() {
        val uniform = AnimatedArtifactVerifier.buildUniformSampleIndices(90)
        assertEquals(8, uniform.size)

        // 1. Clean pass -> accept immediately, zero Pass-2 probes.
        val clean = AnimatedArtifactVerifier.evaluateSampledPass(90, uniform, uniform.associateWith { true })
        assertTrue(clean.accept)
        assertFalse(clean.rejectImmediately)
        assertTrue(clean.probeIndices.isEmpty())

        // 2. All broken -> immediate reject, zero Pass-2 probes.
        val broken = AnimatedArtifactVerifier.evaluateSampledPass(90, uniform, uniform.associateWith { false })
        assertFalse(broken.accept)
        assertTrue(broken.rejectImmediately)
        assertTrue(broken.probeIndices.isEmpty())

        // 3. Consecutive sampled failures (2/8 = 25% but adjacent) -> immediate reject.
        val adjMap = uniform.associateWith { true }.toMutableMap()
        adjMap[uniform[3]] = false
        adjMap[uniform[4]] = false
        val adj = AnimatedArtifactVerifier.evaluateSampledPass(90, uniform, adjMap)
        assertFalse(adj.accept)
        assertTrue(adj.rejectImmediately)

        // 4. Loop-seam failure (frame 0 and frame 89 both fail) -> immediate reject.
        val seamMap = uniform.associateWith { true }.toMutableMap()
        seamMap[uniform.first()] = false
        seamMap[uniform.last()] = false
        val seam = AnimatedArtifactVerifier.evaluateSampledPass(90, uniform, seamMap)
        assertFalse(seam.accept)
        assertTrue(seam.rejectImmediately)

        // 5. Single isolated keyframe fail at frame 0 -> loop-wrapped probes (3 and 87).
        val blink0Map = uniform.associateWith { true }.toMutableMap()
        blink0Map[0] = false
        val blink0 = AnimatedArtifactVerifier.evaluateSampledPass(90, uniform, blink0Map)
        assertFalse(blink0.accept)
        assertFalse(blink0.rejectImmediately)
        assertEquals(listOf(3, 87), blink0.probeIndices)
        assertEquals(listOf(0), blink0.isolatedFailIndices)

        // 6. Single isolated keyframe fail in middle -> probes f-3 and f+3.
        val midF = uniform[3]
        val midMap = uniform.associateWith { true }.toMutableMap()
        midMap[midF] = false
        val mid = AnimatedArtifactVerifier.evaluateSampledPass(90, uniform, midMap)
        assertFalse(mid.accept)
        assertFalse(mid.rejectImmediately)
        assertEquals(listOf(midF - 3, midF + 3), mid.probeIndices)
    }

    @Test fun splitAndSelectArgsContainExactFrameGuards() {
        val uniform = AnimatedArtifactVerifier.buildUniformSampleIndices(90)
        val split = AnimatedArtifactVerifier.buildSplitArgs(
            artifactPath = "in.gif",
            thumbPath = "thumb.gray",
            pngPattern = "frame_%06d.png",
            outputSize = 2048,
            thumbFrameCap = 91,
            uniformIndices = uniform,
        ).toList()
        assertTrue(split.contains("-xerror"))
        assertTrue(split.contains("explode"))
        val fc = split[split.indexOf("-filter_complex") + 1]
        assertTrue(fc.contains("scale=128:128:flags=area"))
        assertTrue(fc.contains("select='eq(n,0)+"))
        assertTrue(fc.contains("eq(n,89)'"))
        assertTrue(split.contains("91"))
        assertTrue(split.contains(uniform.size.toString()))

        val probeArgs = AnimatedArtifactVerifier.buildSelectPngArgs("in.gif", "probe_%06d.png", 2048, listOf(35, 41)).toList()
        assertTrue(probeArgs.contains("select='eq(n,35)+eq(n,41)'"))
        assertEquals("2", probeArgs[probeArgs.indexOf("-frames:v") + 1])
    }
}
