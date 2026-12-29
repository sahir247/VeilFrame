package com.veilframe.app.cv.document

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BookGutterSplitterTest {

    @Test
    fun locatesLowestEnergyValleyInsideMiddleBand() {
        val width = 200
        val energy = FloatArray(width) { x ->
            when {
                x in 92..108 -> 5f // Quiet vertical book gutter around x = 100
                x in 0..10 || x in 190..199 -> 1f // Darker outer borders outside [0.25w, 0.75w] must be ignored
                else -> 100f
            }
        }
        val result = BookGutterSplitter.findGutterColumn(energy, minPageWidthRatio = 0.20f, smoothRadius = 5)
        assertTrue(result.canSplit)
        assertTrue("Expected gutter near 100, got ${result.gutterX}", result.gutterX in 94..106)
        assertNotNull(result.leftPage)
        assertNotNull(result.rightPage)
        assertEquals(result.gutterX, result.leftPage!!.width)
        assertEquals(width - result.gutterX, result.rightPage!!.width)
    }

    @Test
    fun rejectsNoiseSpikeAndKeepsSingleWideFold() {
        val width = 200
        val energy = FloatArray(width) { 80f }
        energy[65] = 0f // Single-pixel dip
        for (x in 115..140) energy[x] = 10f // True wide fold valley
        val result = BookGutterSplitter.findGutterColumn(energy, smoothRadius = 10)
        assertTrue(result.canSplit)
        assertTrue("Expected smoothed valley around 120..135, got ${result.gutterX}", result.gutterX in 118..138)
    }

    @Test
    fun refusesTinyOrInvalidInputs() {
        assertFalse(BookGutterSplitter.findGutterColumn(FloatArray(0)).canSplit)
        assertFalse(BookGutterSplitter.findGutterColumn(FloatArray(3) { 1f }).canSplit)
    }

    @Test
    fun respectsMinPageWidthRatio() {
        val energy = FloatArray(200) { x -> if (x == 52) 0f else 100f }
        val rejected = BookGutterSplitter.findGutterColumn(energy, minPageWidthRatio = 0.30f, smoothRadius = 2)
        assertFalse(rejected.canSplit)
        val accepted = BookGutterSplitter.findGutterColumn(energy, minPageWidthRatio = 0.20f, smoothRadius = 2)
        assertTrue(accepted.canSplit)
    }
}
