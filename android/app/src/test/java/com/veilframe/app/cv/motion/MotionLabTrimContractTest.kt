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
        assertEquals("1:1000000",args[args.indexOf("-enc_time_base")+1])
        assertTrue("0:a?" in args)
        assertTrue(args[args.indexOf("-vf")+1].contains("settb=1/1000000,showinfo=checksum=0"))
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
        MotionLabTrimContract.verifyDuration(60_001,60f)
        assertThrows(IllegalStateException::class.java) { MotionLabTrimContract.verifyDuration(2000,3.5f) }
        assertThrows(IllegalStateException::class.java) { MotionLabTrimContract.verifyDuration(4000,3.5f) }
        assertThrows(IllegalStateException::class.java) {
            MotionLabTrimContract.verifyDuration(
                com.veilframe.app.cv.motion.MotionLabTimingContract.MAX_DURATION_MS + 1L,
                com.veilframe.app.cv.motion.MotionLabTimingContract.MAX_DURATION_MS / 1000f
            )
        }
    }

    @Test fun trimCadenceGuardRejectsShiftedFramesAndMissingAudioTracks() {
        val log="""config in time_base: 1/1000000, frame_rate: 25/1
n: 0 pts: 5000 pts_time:0.005
n: 1 pts: 75000 pts_time:0.075
n: 2 pts: 90000 pts_time:0.09"""
        val pts=listOf(5000L,75000L,90000L)
        MotionLabTrimContract.verifyCadence(log,pts,2,2)
        assertThrows(java.io.IOException::class.java) {
            MotionLabTrimContract.verifyCadence(log,listOf(5000L,74000L,90000L),2,2)
        }
        assertThrows(IllegalStateException::class.java) {
            MotionLabTrimContract.verifyCadence(log,pts,2,1)
        }
        assertThrows(IllegalStateException::class.java) {
            MotionLabTrimContract.verifyCadence(log,pts.reversed(),2,2)
        }
    }
}
