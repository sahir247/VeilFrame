package com.veilframe.app.qr.exporter

import com.veilframe.app.qr.encoder.engine.VeilQrEncoder
import com.veilframe.app.qr.model.QrMatrix
import org.junit.Assert.*
import org.junit.Test

class QrTextTest {
    private val matrix = VeilQrEncoder.encode("VeilFrame · 東京", writeEci = true).matrix

    @Test fun unicodePreservesBothRowsAndPadsOddLastRow() {
        val text = QrText.from(matrix, QrTextFormat.UNICODE)
        assertEquals(matrix.size + 8, text.columns)
        assertEquals((matrix.size + 9) / 2, text.rows)
        assertGrid(text) { line, x, y ->
            val mask = " ▀▄█".indexOf(line[x])
            assertTrue(mask >= 0)
            mask and (1 shl (y % 2)) != 0
        }
    }

    @Test fun unicodeClipboardSurvivesTrimmingWithoutShiftingTheFirstFinder() {
        val text = QrText.from(matrix, QrTextFormat.UNICODE)
        val trimmed = text.clipboardText.trim().lines().map { it.trim() }
        assertEquals(text.rows, trimmed.size)
        assertEquals(text.plain.lines(), trimmed.map { it.removeSurrounding("\u200E") })
    }

    @Test fun pairsStayPrintableAndRichPasteKeepsTheSameText() {
        val text = QrText.from(matrix, QrTextFormat.ASCII_PAIRS)
        assertEquals(text.plain, text.clipboardText)
        assertTrue(text.plain.all { it == '@' || it == ' ' || it == '\n' })
        assertEquals((matrix.size + 8) * 2, text.columns)
        assertEquals(matrix.size + 8, text.rows)
        assertGrid(text) { line, x, _ ->
            assertEquals(line[x * 2], line[x * 2 + 1])
            line[x * 2] == '@'
        }
    }

    @Test fun denseCodesCanFallBackToPlainTextWithoutTruncation() {
        val dense = QrMatrix(177, 40) { x, y -> (x + y) % 2 == 0 }
        val text = QrText.from(dense, QrTextFormat.ASCII_PAIRS)
        assertNull(text.html())
        assertEquals(185 * 371 - 1, text.plain.length)
    }

    private fun assertGrid(text: QrText, dark: (String, Int, Int) -> Boolean) {
        val lines = text.plain.lines()
        assertEquals(text.rows, lines.size)
        assertTrue(lines.all { it.length == text.columns })
        assertEquals(text.clipboardText, text.html()!!.replace(Regex("<[^>]+>"), ""))
        val height = if (text.rows == matrix.size + 8) 1 else 2
        for (y in 0 until height * text.rows) for (x in 0 until matrix.size + 8) {
            val bit = x - 4 in 0 until matrix.size && y - 4 in 0 until matrix.size && matrix.isDark(x - 4, y - 4)
            assertEquals(bit, dark(lines[y / height], x, y))
        }
    }
}
