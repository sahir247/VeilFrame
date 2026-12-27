package com.veilframe.app.cv.prnu

import com.veilframe.app.cv.prnu.ncnn.runVeilNetPass
import org.junit.Assert.*
import org.junit.Test

class VeilNetFallbackTest {
    @Test fun failedGpuInitializationRunsOneSmallCpuPass() {
        val events = mutableListOf<String>()
        assertTrue(runVeilNetPass(true, 1024, { gpu -> events.add("init:$gpu"); !gpu }, { events.add("release") }) {
            events.add("tile:$it")
            true
        })
        assertEquals(listOf("init:true", "release", "init:false", "tile:480"), events)
    }

    @Test fun inferenceFailureCanRetryOnceWithoutEnlargingTiles() {
        val sizes = mutableListOf<Int>()
        assertFalse(runVeilNetPass(true, 320, { true }, {}) { sizes.add(it); false })
        assertEquals(listOf(320, 320), sizes)
    }

    @Test fun failedCpuAndSuccessfulGpuNeverRetry() {
        assertFalse(runVeilNetPass(false, 480, { false }, { error("Unexpected retry") }) { error("Unavailable model") })
        assertTrue(runVeilNetPass(true, 1024, { it }, { error("Unexpected retry") }) { it == 1024 })
        assertFalse(runVeilNetPass(true, 1024, { false }, {}) { error("Unavailable model") })
    }
}
