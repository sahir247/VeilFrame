package com.veilframe.app.ui.compose.components

import org.junit.Assert.assertEquals
import org.junit.Test

class VfSliderHapticsTest {
    @Test
    fun ticksOnlyOnBucketChangeAndFlagsBoundaries() {
        val events = mutableListOf<Boolean>()
        val haptics = VfSliderHapticFeedback { isBoundary -> events.add(isBoundary) }

        // First observation seeds initial bucket without buzzing
        haptics.onValueChanged(value = 50f, valueRange = 0f..100f, buckets = 10)
        assertEquals(emptyList<Boolean>(), events)

        // Small jitter inside bucket 5 emits nothing
        haptics.onValueChanged(value = 52f, valueRange = 0f..100f, buckets = 10)
        assertEquals(emptyList<Boolean>(), events)

        // Crossing into bucket 6 emits non-boundary tick
        haptics.onValueChanged(value = 61f, valueRange = 0f..100f, buckets = 10)
        assertEquals(listOf(false), events)

        // Landing on max endpoint emits boundary tick
        haptics.onValueChanged(value = 100f, valueRange = 0f..100f, buckets = 10)
        assertEquals(listOf(false, true), events)

        // Reset lets next drag start silently without stale jump tick
        haptics.reset()
        haptics.onValueChanged(value = 0f, valueRange = 0f..100f, buckets = 10)
        assertEquals(listOf(false, true), events)

        haptics.onValueChanged(value = 10f, valueRange = 0f..100f, buckets = 10)
        assertEquals(listOf(false, true, false), events)
    }
}
