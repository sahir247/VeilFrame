package com.veilframe.app.cv.motion

import org.junit.Assert.assertThrows
import org.junit.Test
import java.nio.file.Files

class MotionLabSequenceVerifierTest {
    @Test fun acceptsCompleteTwoTimesSequence() {
        val directory = Files.createTempDirectory("motion-valid").toFile()
        try {
            repeat(6) { index ->
                java.io.File(directory, "o_%05d.jpg".format(index)).writeBytes(byteArrayOf(1))
            }
            MotionLabSequenceVerifier.verify(directory, 3, 2, 6)
            MotionLabSequenceVerifier.verifyPresentation(
                listOf(0L, 16_667L, 33_333L, 50_000L, 66_667L, 83_333L), 6, 60.0
            )
        } finally { directory.deleteRecursively() }
    }

    @Test fun refusesMissingFrameEvenWhenFileCountMatches() {
        val directory = Files.createTempDirectory("motion-gap").toFile()
        try {
            (0 until 6).filter { it != 3 }.plus(7).forEach {
                java.io.File(directory, "o_%05d.jpg".format(it)).writeBytes(byteArrayOf(1))
            }
            assertThrows(IllegalStateException::class.java) {
                MotionLabSequenceVerifier.verify(directory, 3, 2, 6)
            }
        } finally { directory.deleteRecursively() }
    }

    @Test fun rejectsZeroByteAndWrongFrameCounts() {
        val directory = Files.createTempDirectory("motion-empty").toFile()
        try {
            repeat(6) { java.io.File(directory, "o_%05d.jpg".format(it)).writeBytes(byteArrayOf(1)) }
            java.io.File(directory, "o_00004.jpg").writeBytes(byteArrayOf())
            assertThrows(IllegalStateException::class.java) {
                MotionLabSequenceVerifier.verify(directory, 3, 2, 6)
            }
            assertThrows(IllegalStateException::class.java) {
                MotionLabSequenceVerifier.verify(directory, 3, 2, 5)
            }
        } finally { directory.deleteRecursively() }
    }

    @Test fun rejectsJitterEvenWhenOverallDurationMatches() {
        assertThrows(IllegalStateException::class.java) {
            MotionLabSequenceVerifier.verifyPresentation(
                listOf(0L, 9_000L, 33_333L, 42_333L, 66_667L, 83_333L), 6, 60.0
            )
        }
    }

    @Test fun rejectsAccumulatedSmallTimingErrors() {
        val drift = (0L until 12L).map { it * 17_667L }
        assertThrows(IllegalStateException::class.java) {
            MotionLabSequenceVerifier.verifyPresentation(drift, 12, 60.0)
        }
    }

    @Test fun acceptsReorderedPacketsAndMicrosecondRounding() {
        MotionLabSequenceVerifier.verifyPresentation(
            listOf(100L, 25_100L, 8_433L, 16_767L, 33_433L), 5, 120.0
        )
    }

    @Test fun rejectsEncodedTemporalGapsAndFrameLoss() {
        assertThrows(IllegalStateException::class.java) {
            MotionLabSequenceVerifier.verifyPresentation(
                listOf(0L, 16_667L, 100_000L, 116_667L), 4, 60.0
            )
        }
        assertThrows(IllegalStateException::class.java) {
            MotionLabSequenceVerifier.verifyPresentation(
                listOf(0L, 16_667L, 33_333L), 4, 60.0
            )
        }
    }

    @Test fun rejectsUnsupportedCfrRatesEvenWhenTimestampToleranceCouldMaskThem() {
        for(rate in listOf(Double.MIN_VALUE,Double.MAX_VALUE,121.0,9.0)) {
            assertThrows(IllegalArgumentException::class.java) {
                MotionLabSequenceVerifier.verifyPresentation(listOf(0L,1L),2,rate)
            }
        }
    }
    @Test fun sequenceCannotSubstituteSymlinkForOwnedFrame() {
        val directory=Files.createTempDirectory("motion-link").toFile()
        try {
            repeat(4) { java.io.File(directory,"o_%05d.jpg".format(it)).writeBytes(byteArrayOf(1)) }
            val frame=java.io.File(directory,"o_00001.jpg")
            frame.delete()
            try {
                Files.createSymbolicLink(frame.toPath(),java.io.File(directory,"o_00000.jpg").toPath())
            } catch (e: java.nio.file.FileSystemException) {
                val isNonCiWindows = System.getProperty("os.name").orEmpty().startsWith("Windows", ignoreCase = true) &&
                    !System.getenv("CI").equals("true", ignoreCase = true)
                val isPrivilegeError = e.message?.contains("privilege", ignoreCase = true) == true
                if (isNonCiWindows && isPrivilegeError) {
                    org.junit.Assume.assumeNoException(
                        "Skipping symlink substitution check on unprivileged non-CI Windows host",
                        e
                    )
                }
                throw e
            }
            assertThrows(IllegalStateException::class.java) {
                MotionLabSequenceVerifier.verify(directory,2,2,4)
            }
        } finally { directory.deleteRecursively() }
    }
}
