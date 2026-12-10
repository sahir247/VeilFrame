package com.veilframe.app.cv.motion

import org.junit.Assert.*
import org.junit.Test

class MotionLabTrimContractTest {
    @Test fun commandUsesAccurateDecodeAndPreservesCadence() {
        val args=MotionLabTrimContract.arguments("/tmp/input video.mp4","/tmp/output.mp4",1.25f,3.5f).toList()
        assertEquals("1.250",args[args.indexOf("-ss")+1])
        assertTrue(args.indexOf("-ss")<args.indexOf("-i"))
        assertEquals("3.500",args[args.indexOf("-t")+1])
        assertEquals("passthrough",args[args.indexOf("-fps_mode")+1])
        assertEquals("libx264",args[args.indexOf("-c:v")+1])
        assertEquals("/tmp/output.mp4",args.last())
        assertThrows(IllegalArgumentException::class.java) {
            MotionLabTrimContract.arguments("same","same",0f,1f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            MotionLabTrimContract.arguments("in","out",Float.NaN,1f)
        }
    }

    @Test fun durationGuardRejectsTruncatedAndOverlongClip() {
        MotionLabTrimContract.verifyDuration(3490,3.5f)
        assertThrows(IllegalStateException::class.java) { MotionLabTrimContract.verifyDuration(2000,3.5f) }
        assertThrows(IllegalStateException::class.java) { MotionLabTrimContract.verifyDuration(4000,3.5f) }
        assertThrows(IllegalStateException::class.java) { MotionLabTrimContract.verifyDuration(60_001,60f) }
    }
}
