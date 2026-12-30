package com.veilframe.app.qr.renderer

import com.veilframe.app.qr.model.AsciiGlyph
import com.veilframe.app.qr.model.QrMatrix

internal interface AsciiSurface {
    val width: Int
    val stripHeight: Int
    fun writeStrip(row: Int, pixels: IntArray)
}

/** Fixed glyphs. The two hashes share a solid sampling area at the center.
 * Drawing from the original matrix keeps all function patterns intact. */
internal class AsciiSymbols(
    private val matrix: QrMatrix,
    glyph: AsciiGlyph,
    size: Int,
) : AsciiSurface {
    private val n = matrix.size
    override val stripHeight = when {
        size < n * 8 -> 6
        size < n * 16 || n > 89 -> 12
        else -> 24
    }
    override val width = n * stripHeight

    private val stamps = (if (glyph == AsciiGlyph.PLAIN) "#" else "VFMAXE").map { symbol ->
        val step = 24 / stripHeight
        IntArray(stripHeight * stripHeight) { i ->
            val x0 = (i % stripHeight) * step
            val y0 = (i / stripHeight) * step
            var ink = 0
            for (y in y0 until y0 + step) for (x in x0 until x0 + step) {
                if (dark(symbol, x, y)) ink++
            }
            -0x1000000 or ((255 - 255 * ink / (step * step)) * 0x010101)
        }
    }

    private fun dark(symbol: Char, x: Int, y: Int): Boolean {
        if (x in 7..16 && y in 7..16) return true
        if (x !in 1..22 || y !in 1..22) return false
        if (symbol == '#') {
            val u = x % 12
            return u in 2..4 || u in 7..9 || y in 5..8 || y in 15..18
        }
        val edge = minOf(x, 23 - x)
        return when (symbol) {
            'V' -> edge in (y / 3)..(y / 3 + 6)
            'F' -> x <= 7 || y <= 6 || (x <= 19 && y in 10..15)
            'M' -> edge <= 6 || kotlin.math.abs(edge - y) < 5
            'A' -> edge in (7 - y / 3)..(13 - y / 3) || y in 13..17
            'X' -> kotlin.math.abs(edge - minOf(y, 23 - y)) <= 4
            else -> x <= 7 || y <= 6 || y >= 17 || (x <= 19 && y in 10..13)
        }
    }

    override fun writeStrip(row: Int, pixels: IntArray) {
        pixels.fill(-1)
        for (x in 0 until n) {
            if (!matrix.isDark(x, row)) continue
            val solid = matrix.isProtected(x, row)
            val stamp = stamps[(x + 3 * row) % stamps.size]
            for (y in 0 until stripHeight) {
                val dst = y * width + x * stripHeight
                if (solid) pixels.fill(-0x1000000, dst, dst + stripHeight)
                else stamp.copyInto(pixels, dst, y * stripHeight, (y + 1) * stripHeight)
            }
        }
    }
}
