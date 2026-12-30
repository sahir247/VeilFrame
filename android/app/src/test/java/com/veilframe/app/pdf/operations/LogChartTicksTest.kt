package com.veilframe.app.pdf.operations

import org.junit.Assert.*
import org.junit.Test

class LogChartTicksTest {
    @Test fun powersReplaceArbitraryLogQuartilesAcrossCategoricalAndScatterScale() {
        val axis = XlsxCachedChart.ValueAxis("1", "l", 1.0, 1000.0, numberFormat="0", logBase=10.0)
        val scale = SharedChartValueAxes.Scale(axis, 1.0, 0.0, 3.0)
        assertEquals(listOf("1", "10", "100", "1000"), scale.ticks().map(scale::tick))
        assertEquals(1f / 3f, scale.ticks()[1], .00001f)
        val reversed = SharedChartValueAxes.Scale(axis.copy(reversed=true), 1.0, 0.0, 3.0)
        assertEquals(listOf("1000", "100", "10", "1"), reversed.ticks().map(reversed::tick))
    }
    @Test fun partialDecadesRetainActualPowerPositions() {
        val ticks = LogChartTicks.major(10.0, kotlin.math.log10(2.0), kotlin.math.log10(500.0), false)
        assertEquals(listOf(10.0, 100.0), ticks.map { it.second })
        assertTrue(ticks.first().first > 0f)
        assertTrue(ticks.last().first < 1f)
        assertTrue(LogChartTicks.major(10.0, -100.0, 100.0, false).size <= 10)
    }
    @Test fun minorGridIsMultiplicativeAndBounded() {
        val ticks = LogChartTicks.minor(10.0, 0.0, 2.0, false)
        assertEquals(16, ticks.size)
        assertEquals(kotlin.math.log10(2.0).toFloat()/2, ticks.first(), .00001f)
        assertFalse(ticks.contains(.5f))
        val reverse = LogChartTicks.minor(10.0, 0.0, 2.0, true)
        assertEquals(1f-ticks.last(), reverse.first(), .00001f)
        assertThrows(IllegalArgumentException::class.java) { LogChartTicks.minor(10.0, 0.0, 100.0, false) }
    }
}
