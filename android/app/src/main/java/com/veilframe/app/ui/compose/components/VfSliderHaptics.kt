package com.veilframe.app.ui.compose.components

import android.view.HapticFeedbackConstants
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import kotlin.math.roundToInt

/**
 * Shared quantized haptic feedback controller for Compose sliders.
 * Emits subtle `CLOCK_TICK` pulses only when crossing discrete step buckets
 * and `CONTEXT_CLICK` when landing on range endpoints so continuous dragging
 * feels crisp without buzzing continuously.
 */
class VfSliderHapticFeedback(
    private val performTick: (isBoundary: Boolean) -> Unit,
) {
    private var lastBucket: Int = Int.MIN_VALUE

    fun onValueChanged(
        value: Float,
        valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
        buckets: Int = 20,
    ) {
        val span = (valueRange.endInclusive - valueRange.start).takeIf { it > 0f } ?: return
        val normalized = ((value - valueRange.start) / span).coerceIn(0f, 1f)
        val clampedBuckets = buckets.coerceAtLeast(1)
        val bucket = (normalized * clampedBuckets).roundToInt()
        if (lastBucket == Int.MIN_VALUE) {
            lastBucket = bucket
            return
        }
        if (bucket != lastBucket) {
            lastBucket = bucket
            performTick(bucket == 0 || bucket == clampedBuckets)
        }
    }

    fun reset() {
        lastBucket = Int.MIN_VALUE
    }
}

@Composable
fun rememberVfSliderHaptics(): VfSliderHapticFeedback {
    val view = LocalView.current
    return remember(view) {
        VfSliderHapticFeedback { isBoundary ->
            val constant = if (isBoundary) {
                HapticFeedbackConstants.CONTEXT_CLICK
            } else {
                HapticFeedbackConstants.CLOCK_TICK
            }
            view.performHapticFeedback(constant)
        }
    }
}
