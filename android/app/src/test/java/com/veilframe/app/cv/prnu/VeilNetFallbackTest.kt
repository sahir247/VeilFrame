package com.veilframe.app.cv.prnu

import com.veilframe.app.cv.prnu.ncnn.runVeilNetPass
import org.junit.Assert.*
import org.junit.Test

class VeilNetFallbackTest {
    @Test fun failedGpuInitializationRunsOneSmallCpuPass() {
        val events = mutableListOf<String>()
        assertTrue(
            runVeilNetPass(
                useGpu = true,
                coreSize = 1024,
                initialize = { gpu -> events.add("init:$gpu"); !gpu },
                isGpuActive = { false },
                releaseGpu = { events.add("release") },
            ) {
                events.add("tile:$it")
                true
            },
        )
        assertEquals(listOf("init:true", "release", "init:false", "tile:480"), events)
    }

    @Test fun inferenceFailureCanRetryOnceWithoutEnlargingTiles() {
        val sizes = mutableListOf<Int>()
        assertFalse(
            runVeilNetPass(
                useGpu = true,
                coreSize = 320,
                initialize = { true },
                isGpuActive = { true },
                releaseGpu = {},
            ) { sizes.add(it); false },
        )
        assertEquals(listOf(320, 320), sizes)
    }

    @Test fun silentNativeCpuFallbackDoesNotRetryCpuTwice() {
        val events = mutableListOf<String>()
        assertFalse(
            runVeilNetPass(
                useGpu = true,
                coreSize = 1024,
                initialize = { gpu -> events.add("init:$gpu"); true },
                isGpuActive = { false },
                releaseGpu = { events.add("release") },
            ) {
                events.add("run:$it")
                false
            },
        )
        assertEquals(listOf("init:true", "run:1024"), events)
    }

    @Test fun failedCpuAndSuccessfulGpuNeverRetry() {
        assertFalse(runVeilNetPass(false, 480, { false }, { false }, { error("Unexpected retry") }) { error("Unavailable model") })
        assertTrue(runVeilNetPass(true, 1024, { it }, { true }, { error("Unexpected retry") }) { it == 1024 })
        assertFalse(runVeilNetPass(true, 1024, { false }, { false }, {}) { error("Unavailable model") })
    }
}
