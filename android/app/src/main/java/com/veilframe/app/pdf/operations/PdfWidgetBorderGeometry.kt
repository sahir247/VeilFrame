package com.veilframe.app.pdf.operations

/** Clamp independent elliptical corner radii to the rectangle before painting. */
internal object PdfWidgetBorderGeometry {
    fun radii(width: Float, height: Float, x: Float, y: Float): Pair<Float, Float> {
        require(listOf(width, height, x, y).all { it.isFinite() && it >= 0f })
        return minOf(width / 2f, x) to minOf(height / 2f, y)
    }
}
