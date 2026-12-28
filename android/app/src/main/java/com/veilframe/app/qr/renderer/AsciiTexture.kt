package com.veilframe.app.qr.renderer

import com.veilframe.app.qr.model.AsciiProtection
import com.veilframe.app.qr.model.QrMatrix
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Three glyphs across each module. Fixed 8×8 stamps keep the artwork independent
 * of device fonts. The caller streams one row of modules at a time into a bitmap.
 */
internal class AsciiTexture(
    private val matrix: QrMatrix,
    private val protection: AsciiProtection,
    private val tones: ByteArray,
    opacity: Float,
    outputSize: Int,
) : AsciiSurface {
    private val n = matrix.size
    private val glyphSize = when {
        outputSize < n * 8 -> 2
        outputSize < n * 16 || n > 89 -> 4
        else -> 8
    }
    override val stripHeight = 3 * glyphSize
    override val width = n * stripHeight
    private val strength = opacity.coerceIn(0f, 1f) * (1f - protection.tint)

    init {
        require(tones.size == 9 * n * n)
    }

    // One table for each polarity and location within the module. Average *after*
    // covering the center, so small previews retain the correct fractional coverage.
    private val stamps = Array(18) { position ->
        val bit = if (position < 9) 255 else 0
        val col = position % 3
        val row = position % 9 / 3
        val start = (24 - protection.center) / 2
        val step = 8 / glyphSize
        Array(glyphs.size) { glyph ->
            IntArray(glyphSize * glyphSize) { i ->
                val u = (i % glyphSize) * step
                val v = (i / glyphSize) * step
                var sum = 0
                for (y in v until v + step) for (x in u until u + step) {
                    val inCenter = col * 8 + x in start until 24 - start &&
                        row * 8 + y in start until 24 - start
                    sum += when {
                        inCenter -> bit
                        glyphs[glyph][y] and (1 shl x) != 0 -> 0
                        else -> 255
                    }
                }
                val gray = (bit + (sum.toFloat() / (step * step) - bit) * strength).roundToInt()
                -0x1000000 or (gray * 0x010101)
            }
        }
    }

    override fun writeStrip(row: Int, pixels: IntArray) {
        for (column in 0 until n) {
            val dark = matrix.isDark(column, row)
            val left = column * stripHeight
            if (matrix.isProtected(column, row)) {
                val solid = if (dark) -0x1000000 else -1
                repeat(stripHeight) { y ->
                    val start = y * width + left
                    pixels.fill(solid, start, start + stripHeight)
                }
                continue
            }
            for (v in 0..2) for (u in 0..2) {
                val tone = tones[(row * 3 + v) * 3 * n + column * 3 + u].toInt() and 255
                val stamp = stamps[(if (dark) 9 else 0) + v * 3 + u][nearest[tone]]
                for (y in 0 until glyphSize) {
                    val start = y * glyphSize
                    val dest = (v * glyphSize + y) * width + left + u * glyphSize
                    stamp.copyInto(pixels, dest, start, start + glyphSize)
                }
            }
        }
    }

    companion object {
        // Row masks for space, dot, colon, dash, plus, star, O, X, #, M, @ and their inverses.
        private val glyphs = listOf(
            intArrayOf(0, 0, 0, 0, 0, 0, 0, 0),
            intArrayOf(0, 0, 0, 0, 0, 24, 24, 0),
            intArrayOf(0, 24, 24, 0, 0, 24, 24, 0),
            intArrayOf(0, 0, 0, 126, 126, 0, 0, 0),
            intArrayOf(0, 24, 24, 126, 126, 24, 24, 0),
            intArrayOf(0, 24, 90, 60, 126, 60, 90, 0),
            intArrayOf(60, 102, 66, 66, 66, 102, 60, 0),
            intArrayOf(195, 102, 60, 24, 60, 102, 195, 0),
            intArrayOf(36, 36, 126, 36, 126, 36, 36, 0),
            intArrayOf(66, 102, 126, 90, 66, 66, 66, 0),
            intArrayOf(60, 66, 90, 106, 114, 2, 60, 0),
        ).flatMap { mask -> listOf(mask, IntArray(8) { mask[it] xor 255 }) }
        private val nearest = IntArray(256) { tone ->
            glyphs.indices.minBy { i -> abs(255 * (64 - glyphs[i].sumOf { it.countOneBits() }) - 64 * tone) }
        }
    }
}
