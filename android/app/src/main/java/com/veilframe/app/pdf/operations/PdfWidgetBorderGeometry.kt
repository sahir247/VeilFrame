package com.veilframe.app.pdf.operations

/** Clamp independent elliptical corner radii to the rectangle before painting. */
internal object PdfWidgetBorderGeometry {
    fun radii(width: Float, height: Float, x: Float, y: Float): Pair<Float, Float> {
        require(listOf(width, height, x, y).all { it.isFinite() && it >= 0f })
        return minOf(width / 2f, x) to minOf(height / 2f, y)
    }
    /** Uniform inset whose rectangular corners lie inside the inner ellipse.
     * The outer radii are clamped before accounting for the painted border. */
    fun contentInset(width: Float, height: Float, x: Float, y: Float, border: Float): Float {
        require(border.isFinite() && border >= 0f)
        val (outerX, outerY) = radii(width, height, x, y)
        if (outerX == 0f || outerY == 0f) return border
        val rx = (outerX - border).coerceAtLeast(0f)
        val ry = (outerY - border).coerceAtLeast(0f)
        if (rx == 0f || ry == 0f) return border
        var lo = 0.0
        var hi = minOf(rx, ry).toDouble()
        repeat(32) {
            val mid = (lo + hi) / 2
            val dx = (1.0 - mid / rx).coerceAtLeast(0.0)
            val dy = (1.0 - mid / ry).coerceAtLeast(0.0)
            if (dx * dx + dy * dy > 1.0) lo = mid else hi = mid
        }
        // Round outward to keep the rectangle inside the painted corner.
        return Math.nextUp((border + hi).toFloat())
    }
}
