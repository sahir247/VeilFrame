package com.veilframe.app.ui.preview

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout
import kotlin.math.roundToInt

/** Shared 4:3 comparison canvas, capped to a fraction of available window height. */
class ResponsivePreviewFrame @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = View.MeasureSpec.getSize(widthMeasureSpec)
        val windowDp = resources.configuration.screenHeightDp
        if (width <= 0 || windowDp <= 0 || View.MeasureSpec.getMode(widthMeasureSpec) == View.MeasureSpec.UNSPECIFIED ||
            View.MeasureSpec.getMode(heightMeasureSpec) == View.MeasureSpec.EXACTLY) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        val windowHeight = (windowDp * resources.displayMetrics.density).roundToInt()
        val desired = comparisonPreviewHeight(width, windowHeight)
        val bounded = if (View.MeasureSpec.getMode(heightMeasureSpec) == View.MeasureSpec.AT_MOST)
            desired.coerceAtMost(View.MeasureSpec.getSize(heightMeasureSpec)) else desired
        super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(bounded, View.MeasureSpec.EXACTLY))
    }
}

internal fun comparisonPreviewHeight(widthPx: Int, windowHeightPx: Int): Int {
    if (widthPx <= 0 || windowHeightPx <= 0) return 0
    return minOf((widthPx * 0.75).roundToInt(), (windowHeightPx * 0.40).roundToInt()).coerceAtLeast(1)
}
