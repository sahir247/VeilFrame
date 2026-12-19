package com.veilframe.app.pdf.operations

/** Category-relative, left-to-right (or top-to-bottom) bar edges.
 * A gap is measured in bar widths, and overlap determines the distance
 * between adjacent series centers. Stacked series use one shared band. */
internal object SharedChartCategoryBars {
    fun band(style: XlsxCachedChart.CategoryBars?,ordinal: Int,count: Int,stacked: Boolean): Pair<Float,Float> {
        require(count in 1..6 && ordinal in 0 until count)
        val gap=style?.gapWidth ?: 150
        val overlap=style?.overlap ?: if(stacked) 100 else 0
        require(gap in 0..500 && overlap in -100..100)
        if(stacked) require(overlap==100)
        val step=if(stacked) 0.0 else 1-overlap/100.0
        val group=1+(count-1)*step
        val bar=1.0/(group+gap/100.0)
        val start=(1-bar*group)/2+ordinal*step*bar
        return start.toFloat() to (start+bar).toFloat()
    }
}
