package com.veilframe.app.cv.motion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class MotionLabFrameSamplingTest {
    @Test fun nativeHdNeedsNoDownsample() {
        assertEquals(1920 to 1080, MotionLabFrameSampling.fitWithinMaxEdge(1920, 1080))
        assertEquals(1080 to 1920, MotionLabFrameSampling.fitWithinMaxEdge(1080, 1920))
        assertEquals(1280 to 720, MotionLabFrameSampling.fitWithinMaxEdge(1280, 720))
    }

    @Test fun oversizedClipsScaleToExact1920LongEdgeInsteadOfPowerOfTwoDrop() {
        // Prompt bug: 2000px clip must scale to 1920 long edge, not 1000
        assertEquals(1920 to 1080, MotionLabFrameSampling.fitWithinMaxEdge(2000, 1125))
        assertEquals(1920 to 1080, MotionLabFrameSampling.fitWithinMaxEdge(3840, 2160))
        assertEquals(1080 to 1920, MotionLabFrameSampling.fitWithinMaxEdge(2160, 3840))
        assertEquals(1920 to 1080, MotionLabFrameSampling.fitWithinMaxEdge(7680, 4320))
    }

    @Test fun refuseNonPositiveDimensionsAndUnboundedHugeFrames() {
        assertThrows(IllegalArgumentException::class.java) {
            MotionLabFrameSampling.fitWithinMaxEdge(0, 1080)
        }
        assertThrows(IllegalArgumentException::class.java) {
            MotionLabFrameSampling.fitWithinMaxEdge(200_000, 1080)
        }
    }
}
