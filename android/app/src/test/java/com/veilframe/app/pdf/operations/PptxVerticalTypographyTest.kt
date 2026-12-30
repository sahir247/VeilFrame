package com.veilframe.app.pdf.operations

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.text.vertical.TextOrientation
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33, 36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PptxVerticalTypographyTest {
    private fun inkBoundsY(bmp: Bitmap): Pair<Int, Int> {
        var top = Int.MAX_VALUE
        var bottom = -1
        for (y in 0 until bmp.height) {
            for (x in 0 until bmp.width) {
                if (bmp.getPixel(x, y) != Color.WHITE) {
                    top = minOf(top, y)
                    bottom = maxOf(bottom, y)
                }
            }
        }
        return top to bottom
    }

    private fun inkBoundsX(bmp: Bitmap): Pair<Int, Int> {
        var left = Int.MAX_VALUE
        var right = -1
        for (y in 0 until bmp.height) {
            for (x in 0 until bmp.width) {
                if (bmp.getPixel(x, y) != Color.WHITE) {
                    left = minOf(left, x)
                    right = maxOf(right, x)
                }
            }
        }
        return left to right
    }

    @Test
    fun verticalJustifyDistributesWrappedColumnWithoutBreakingFinalColumn() {
        val runs = listOf(
            PptxTextLayout.Run("Alpha Beta Gamma Delta", 16f, Color.BLACK)
        )
        val justifiedBmp = Bitmap.createBitmap(260, 140, Bitmap.Config.ARGB_8888)
        val leftBmp = Bitmap.createBitmap(260, 140, Bitmap.Config.ARGB_8888)
        try {
            justifiedBmp.eraseColor(Color.WHITE)
            leftBmp.eraseColor(Color.WHITE)
            PptxVerticalText.draw(
                Canvas(justifiedBmp),
                listOf(PptxTextLayout.Paragraph(runs, alignment = "JUSTIFY")),
                10f, 10f, 240f, 120f, "TOP", rtlColumns = true
            )
            PptxVerticalText.draw(
                Canvas(leftBmp),
                listOf(PptxTextLayout.Paragraph(runs, alignment = "LEFT")),
                10f, 10f, 240f, 120f, "TOP", rtlColumns = true
            )
            val (jTop, jBottom) = inkBoundsY(justifiedBmp)
            val (_, lBottom) = inkBoundsY(leftBmp)
            assertTrue("Expected justified column top near 10px, got $jTop", jTop in 8..16)
            assertTrue(
                "Expected justified vertical extent ($jBottom) to exceed left-aligned ($lBottom)",
                jBottom > lBottom
            )
        } finally {
            justifiedBmp.recycle()
            leftBmp.recycle()
        }
    }

    @Test
    fun verticalItalicShearUnderlineStrikeSuperSubAndTateChuYokoRenderWithinBounds() {
        val runs = listOf(
            PptxTextLayout.Run("Hi", 18f, Color.BLUE, bold = true, italic = true, underline = true),
            PptxTextLayout.Run("25", 18f, Color.RED, strike = true, verticalOrientation = "combineUpright"),
            PptxTextLayout.Run("x", 16f, Color.BLACK, superscript = true),
            PptxTextLayout.Run("2", 16f, Color.BLACK, subscript = true)
        )
        val bmp = Bitmap.createBitmap(240, 260, Bitmap.Config.ARGB_8888)
        try {
            bmp.eraseColor(Color.WHITE)
            PptxVerticalText.draw(
                Canvas(bmp),
                listOf(PptxTextLayout.Paragraph(runs, alignment = "CENTER")),
                12f, 12f, 216f, 236f, "DISTRIBUTED", rtlColumns = false,
                orientation = TextOrientation.Upright
            )
            val (lx, rx) = inkBoundsX(bmp)
            assertTrue("Expected visible vertical styled glyphs, bounds=$lx..$rx", rx > lx)
        } finally {
            bmp.recycle()
        }

        val mixedJustified = Bitmap.createBitmap(260, 160, Bitmap.Config.ARGB_8888)
        try {
            mixedJustified.eraseColor(Color.WHITE)
            val mixedRuns = listOf(
                PptxTextLayout.Run("縦書 Alpha ", 18f, Color.BLACK, italic = true, underline = true),
                PptxTextLayout.Run("25", 18f, Color.RED, verticalOrientation = "combineUpright"),
                PptxTextLayout.Run(" Beta Gamma", 18f, Color.BLACK)
            )
            PptxVerticalText.draw(
                Canvas(mixedJustified),
                listOf(PptxTextLayout.Paragraph(mixedRuns, alignment = "JUSTIFY")),
                10f, 10f, 240f, 140f, "DISTRIBUTED", rtlColumns = true
            )
            val (mx1, mx2) = inkBoundsX(mixedJustified)
            assertTrue("Expected visible mixed vertical justified ink, bounds=$mx1..$mx2", mx2 > mx1)
        } finally {
            mixedJustified.recycle()
        }
    }

    @Test
    fun unbreakableOverflowStillFailsClosed() {
        val bmp = Bitmap.createBitmap(80, 32, Bitmap.Config.ARGB_8888)
        try {
            bmp.eraseColor(Color.WHITE)
            assertThrows(OfficeTextEncodingException::class.java) {
                PptxVerticalText.draw(
                    Canvas(bmp),
                    listOf(PptxTextLayout.Paragraph(listOf(PptxTextLayout.Run("Supercalifragilistic", 18f, Color.BLACK)))),
                    0f, 0f, 80f, 16f, "TOP", rtlColumns = true
                )
            }
        } finally {
            bmp.recycle()
        }
    }
    @org.junit.Test fun nativeVerticalBreaksNeverSplitMongolianSelectorsOrSurrogatePairs() {
        val source="ᠮ\u180bᠣ\u202fᠤ"
        org.junit.Assert.assertFalse(PptxVerticalText.safeVerticalBreak(source,1))
        org.junit.Assert.assertFalse(PptxVerticalText.safeVerticalBreak(source,2))
        org.junit.Assert.assertFalse(PptxVerticalText.safeVerticalBreak(source,3))
        org.junit.Assert.assertFalse(PptxVerticalText.safeVerticalBreak(source,4))
        org.junit.Assert.assertFalse(PptxVerticalText.safeVerticalBreak("😀漢",1))
        org.junit.Assert.assertTrue(PptxVerticalText.safeVerticalBreak("漢字",1))
    }
}
