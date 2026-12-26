package com.veilframe.app.cv.motion

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest

class MotionLabDiskBudgetTest {
    @Test fun monitorCancelsLongRunningWorkWhenReserveDisappears() = runTest {
        var checks = 0
        var retired = false
        try {
            MotionLabDiskBudget.monitor(check = {
                if (++checks == 2) error("storage exhausted")
            }, intervalMs = 10) {
                try { delay(1000) } finally { retired = true }
            }
            throw AssertionError("Expected storage failure")
        } catch (expected: IllegalStateException) {
            org.junit.Assert.assertEquals("storage exhausted", expected.message)
        }
        assertTrue(retired)
    }

    @Test fun monitorStopsAfterSuccessfulWork() = runTest {
        var checks = 0
        val value = MotionLabDiskBudget.monitor(check = { checks++ }, intervalMs = 10) { 42 }
        org.junit.Assert.assertEquals(42, value)
        org.junit.Assert.assertEquals(2, checks)
    }

    @Test fun cancellationDuringFinalProviderReadCannotReturnSuccess() = runTest {
        val dir=kotlin.io.path.createTempDirectory("motion-stage").toFile()
        try {
            var returned=false
            var cancellationObserved=false
            val job=launch {
                val owner=kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]!!
                val input=object: java.io.InputStream() {
                    override fun read(): Int = -1
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        owner.cancel()
                        return -1
                    }
                }
                try {
                    MotionLabDiskBudget.stageInput(input,java.io.File(dir,"owned.mp4"),dir)
                    returned=true
                } catch (_: kotlinx.coroutines.CancellationException) {
                    cancellationObserved=true
                }
            }
            job.join()
            assertTrue(cancellationObserved)
            assertFalse(returned)
            assertTrue(job.isCancelled)
            assertFalse(java.io.File(dir,"owned.mp4").exists())
        } finally { dir.deleteRecursively() }
    }

    @Test fun reserveIsNonNegotiableAndOverflowSafe() {
        val reserve = MotionLabDiskBudget.RESERVED_FREE_BYTES
        assertFalse(MotionLabDiskBudget.hasHeadroom(-1))
        assertFalse(MotionLabDiskBudget.hasHeadroom(0))
        assertFalse(MotionLabDiskBudget.hasHeadroom(reserve - 1))
        assertTrue(MotionLabDiskBudget.hasHeadroom(reserve))
        assertTrue(MotionLabDiskBudget.hasHeadroom(Long.MAX_VALUE))
        assertFalse(MotionLabDiskBudget.hasHeadroom(reserve, 1))
        assertTrue(MotionLabDiskBudget.hasHeadroom(reserve + 1, 1))
        assertFalse(MotionLabDiskBudget.hasHeadroom(Long.MAX_VALUE, Long.MAX_VALUE))
    }

    @Test fun stageNeverOverwritesExistingOrOutsideWorkspacePayload() = runTest {
        val root=kotlin.io.path.createTempDirectory("stage-admission").toFile()
        try {
            val dir=java.io.File(root,"cache").apply { mkdir() }
            val outside=java.io.File(root,"outside").apply { writeText("keep") }
            val existing=java.io.File(dir,"existing").apply { writeText("keep") }
            for(file in listOf(outside,existing)) {
                try {
                    MotionLabDiskBudget.stageInput(byteArrayOf(1).inputStream(),file,dir)
                    throw AssertionError("Unsafe stage accepted")
                } catch (_: IllegalArgumentException) {}
                org.junit.Assert.assertEquals("keep",file.readText())
            }
        } finally { root.deleteRecursively() }
    }

    @Test fun failedProviderReadRetiresPartialStage() = runTest {
        val dir=kotlin.io.path.createTempDirectory("stage-fail").toFile()
        try {
            val file=java.io.File(dir,"owned.mp4")
            var reads=0
            val input=object: java.io.InputStream() {
                override fun read()=-1
                override fun read(b: ByteArray,off: Int,len: Int): Int {
                    if(reads++==0) { b[off]=1;return 1 }
                    throw java.io.IOException("provider failed")
                }
            }
            try {
                MotionLabDiskBudget.stageInput(input,file,dir)
                throw AssertionError("Failed stream accepted")
            } catch (_: java.io.IOException) {}
            assertFalse(file.exists())
        } finally { dir.deleteRecursively() }
    }

    @Test fun upfrontEstimatorRefusesJobsExceedingFreeSpaceMinusReserve() {
        val estimatedLongJobBytes = MotionLabDiskBudget.estimateJobWorkspaceBytes(
            width = 1920,
            height = 1080,
            outputFps = 60.0,
            durationMs = 3_600_000L, // 1 hour
            sourceFileBytes = 512L * 1024L * 1024L,
            hasAudio = true,
            includesInputStage = true
        )
        // Must clearly exceed 4 GiB because 1080p60 * 1h with audio coexistence + input stage cannot fit.
        assertTrue(estimatedLongJobBytes > 4L * 1024L * 1024L * 1024L)
        assertFalse(MotionLabDiskBudget.canFitJobUpfront(usableBytes = 4L * 1024L * 1024L * 1024L, estimatedJobBytes = estimatedLongJobBytes))
        assertTrue(MotionLabDiskBudget.canFitJobUpfront(usableBytes = estimatedLongJobBytes + MotionLabDiskBudget.RESERVED_FREE_BYTES, estimatedJobBytes = estimatedLongJobBytes))

        val dir = kotlin.io.path.createTempDirectory("upfront-budget").toFile()
        try {
            val tightDest = object : java.io.File(dir.absolutePath) {
                override fun getUsableSpace(): Long = 300L * 1024L * 1024L // 300 MiB total -> only 44 MiB above 256 MiB reserve
            }
            val oversizedEstimate = 60L * 1024L * 1024L
            try {
                MotionLabDiskBudget.requireUpfrontJobFit(dir, tightDest, oversizedEstimate)
                throw AssertionError("Oversized job should have been refused upfront")
            } catch (expected: IllegalStateException) {
                assertTrue(expected.message?.contains("Insufficient storage for Motion Lab") == true)
            }
            // Should succeed when estimated output fits within 300 MiB - 256 MiB = 44 MiB.
            MotionLabDiskBudget.requireUpfrontJobFit(dir, tightDest, 40L * 1024L * 1024L)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun fourKClipUsesPostScaleGeometryInsteadOf28MbpsCeiling() {
        val rawEstimate = MotionLabDiskBudget.estimateJobWorkspaceBytes(
            width = 3840,
            height = 2160,
            outputFps = 30.0,
            durationMs = 60_000L,
            sourceFileBytes = 50L * 1024L * 1024L,
            hasAudio = true,
            includesInputStage = false,
        )
        val plan = MotionLabSourceGeometry(3840, 2160, rotation = 0).plan(rife = false)
        org.junit.Assert.assertEquals(1920, plan.paddedWidth)
        org.junit.Assert.assertEquals(1080, plan.paddedHeight)
        val postScaleEstimate = MotionLabDiskBudget.estimateJobWorkspaceBytes(
            width = plan.paddedWidth,
            height = plan.paddedHeight,
            outputFps = 30.0,
            durationMs = 60_000L,
            sourceFileBytes = 50L * 1024L * 1024L,
            hasAudio = true,
            includesInputStage = false,
        )
        // 1080p30 nominal (~8.7 Mbps) must be less than half the 4K clamped 28 Mbps estimate.
        assertTrue(
            "Expected postScale ($postScaleEstimate) < raw/2 (${rawEstimate / 2})",
            postScaleEstimate < rawEstimate / 2,
        )
    }
}
