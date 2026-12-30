package com.veilframe.app.pdf.operations

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfTargetSearchTest {
    @Test fun whenOnlyMaximumFitsDoNotStopAtNinetyNine() {
        val attempts = mutableListOf<Int>()
        searchTargetCompression { intensity, _ ->
            attempts += intensity
            intensity == 100
        }
        assertEquals(listOf(50, 75, 88, 94, 97, 99, 100), attempts)
    }

    @Test fun searchKeepsBestFittingQualityAcrossAllMonotonicThresholds() {
        for (threshold in 0..101) {
            val tried = mutableSetOf<Int>()
            var previous = 0f
            var winner: Int? = null
            searchTargetCompression { intensity, progress ->
                assertTrue(intensity in 0..100 && tried.add(intensity))
                assertTrue(progress > previous && progress <= 1f)
                previous = progress
                if (intensity >= threshold) winner = intensity
                intensity >= threshold
            }
            assertTrue(tried.size <= 7)
            assertEquals(threshold.takeIf { it <= 100 }, winner)
        }
    }
}
