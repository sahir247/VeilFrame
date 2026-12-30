package com.veilframe.app.pdf.operations

import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font

/** Derived per-cell graphics; no original workbook resources or bitmaps held. */
data class XlsxDataBarVisual(val start: Float, val end: Float, val rgb: Int, val showValue: Boolean,
    val borderRgb: Int? = null, val axis: Float? = null, val axisRgb: Int? = null,
    val gradient: Boolean = false)
data class XlsxIconVisual(val rgb: Int, val showValue: Boolean, val shape: String = "circle")

/** Supported subset of the Excel cell appearance contract. */
data class XlsxCellStyle(
    val bold: Boolean = false,
    val italic: Boolean = false,
    val textRgb: Int? = null,
    val fillRgb: Int? = null,
    val horizontal: String = "left",
    val borders: XlsxCellBorders = XlsxCellBorders(),
    val vertical: String = "top",
    val textRotation: Int = 0,
    val dataBar: XlsxDataBarVisual? = null,
    val icon: XlsxIconVisual? = null,
    val fontSizePt: Float? = null,
    val fontFace: String? = null,
    val wrapText: Boolean = false
) {
    internal fun font(base: PDFont): PDFont = when (fontFace?.trim()?.lowercase(java.util.Locale.ROOT)) {
        "times new roman", "times", "liberation serif", "nimbus roman" -> when {
            bold && italic -> PDType1Font.TIMES_BOLD_ITALIC
            bold -> PDType1Font.TIMES_BOLD
            italic -> PDType1Font.TIMES_ITALIC
            else -> PDType1Font.TIMES_ROMAN
        }
        "courier new", "courier", "liberation mono", "nimbus mono", "consolas" -> when {
            bold && italic -> PDType1Font.COURIER_BOLD_OBLIQUE
            bold -> PDType1Font.COURIER_BOLD
            italic -> PDType1Font.COURIER_OBLIQUE
            else -> PDType1Font.COURIER
        }
        else -> when {
            bold && italic -> PDType1Font.HELVETICA_BOLD_OBLIQUE
            bold -> PDType1Font.HELVETICA_BOLD
            italic -> PDType1Font.HELVETICA_OBLIQUE
            else -> base
        }
    }
}

/** Inline rich-text run inside a spreadsheet cell (`<is><r>` or `<sst><si><r>`). */
data class XlsxRichRun(
    val text: String,
    val bold: Boolean? = null,
    val italic: Boolean? = null,
    val fontSizePt: Float? = null,
    val textRgb: Int? = null,
    val fontFace: String? = null,
    val underline: Boolean = false,
    val strike: Boolean = false,
)

internal object XlsxRichTextLayout {
    data class Segment(
        val text: String,
        val font: PDFont,
        val sizePt: Float,
        val rgb: Int,
        val widthPt: Float,
        val underline: Boolean,
        val strike: Boolean,
    )

    data class Line(
        val segments: List<Segment>,
        val widthPt: Float,
        val maxFontSizePt: Float,
        val lineHeightPt: Float,
    )

    private fun resolveRunFont(run: XlsxRichRun, baseStyle: XlsxCellStyle, baseFont: PDFont): PDFont {
        val effStyle = baseStyle.copy(
            bold = run.bold ?: baseStyle.bold,
            italic = run.italic ?: baseStyle.italic,
            fontFace = run.fontFace ?: baseStyle.fontFace,
        )
        return effStyle.font(baseFont)
    }

    private fun measureSegmentWidth(text: String, font: PDFont, sizePt: Float): Float {
        if (text.isEmpty()) return 0f
        val clean = text.replace('\t', ' ')
        return try {
            font.getStringWidth(clean) / 1000f * sizePt
        } catch (_: Exception) {
            clean.length * 0.52f * sizePt
        }
    }

    /**
     * Wraps mixed-style rich-text runs cleanly at word boundaries across run transitions while
     * stripping a single trailing empty paragraph (e.g. Excel's trailing `\n` in rich cells).
     */
    fun layoutLines(
        runs: List<XlsxRichRun>,
        baseStyle: XlsxCellStyle,
        baseFont: PDFont,
        defaultFontSizePt: Float,
        maxWidthPt: Float,
        wrapEnabled: Boolean,
        leadingFactor: Float = 1.20f,
        blankLineFactor: Float = 0.65f,
    ): List<Line> {
        if (runs.isEmpty()) return emptyList()
        val defaultSize = baseStyle.fontSizePt ?: defaultFontSizePt
        val defaultRgb = baseStyle.textRgb ?: 0

        data class Token(
            val text: String,
            val isSpace: Boolean,
            val font: PDFont,
            val sizePt: Float,
            val rgb: Int,
            val underline: Boolean,
            val strike: Boolean,
        )

        val paragraphs = mutableListOf(mutableListOf<Token>())
        for (run in runs) {
            val font = resolveRunFont(run, baseStyle, baseFont)
            val size = run.fontSizePt ?: defaultSize
            val rgb = run.textRgb ?: defaultRgb
            val normalized = run.text.replace("\r\n", "\n").replace('\r', '\n')
            var i = 0
            while (i < normalized.length) {
                val ch = normalized[i]
                if (ch == '\n') {
                    paragraphs.add(mutableListOf())
                    i++
                    continue
                }
                val isSpace = ch == ' ' || ch == '\t'
                val start = i
                i++
                while (i < normalized.length) {
                    val next = normalized[i]
                    if (next == '\n' || (next == ' ' || next == '\t') != isSpace) break
                    i++
                }
                val piece = normalized.substring(start, i).replace('\t', ' ')
                paragraphs.last().add(Token(piece, isSpace, font, size, rgb, run.underline, run.strike))
            }
        }
        // Drop trailing blank lines emitted by trailing `\n` inside cell runs.
        while (paragraphs.size > 1 && paragraphs.last().isEmpty()) {
            paragraphs.removeAt(paragraphs.lastIndex)
        }

        fun buildLine(tokens: List<Token>): Line {
            var end = tokens.size
            while (end > 0 && tokens[end - 1].isSpace) end--
            var start = 0
            while (start < end && tokens[start].isSpace) start++
            if (start >= end) {
                return Line(emptyList(), 0f, defaultSize, defaultSize * leadingFactor)
            }
            val segments = ArrayList<Segment>(end - start)
            var totalW = 0f
            var maxSz = 0f
            for (idx in start until end) {
                val t = tokens[idx]
                val w = measureSegmentWidth(t.text, t.font, t.sizePt)
                val prev = segments.lastOrNull()
                if (prev != null && prev.font === t.font && prev.sizePt == t.sizePt &&
                    prev.rgb == t.rgb && prev.underline == t.underline && prev.strike == t.strike
                ) {
                    segments[segments.lastIndex] = prev.copy(text = prev.text + t.text, widthPt = prev.widthPt + w)
                } else {
                    segments.add(Segment(t.text, t.font, t.sizePt, t.rgb, w, t.underline, t.strike))
                }
                totalW += w
                if (t.sizePt > maxSz) maxSz = t.sizePt
            }
            val effMax = if (maxSz > 0f) maxSz else defaultSize
            return Line(segments, totalW, effMax, effMax * leadingFactor)
        }

        val lines = mutableListOf<Line>()
        val safeMaxW = maxWidthPt.coerceAtLeast(1f)
        for (tokens in paragraphs) {
            if (tokens.isEmpty()) {
                lines.add(Line(emptyList(), 0f, defaultSize, defaultSize * blankLineFactor))
                continue
            }
            if (!wrapEnabled || maxWidthPt <= 0f) {
                lines.add(buildLine(tokens))
                continue
            }
            val current = mutableListOf<Token>()
            var currentW = 0f
            for (tok in tokens) {
                val tokW = measureSegmentWidth(tok.text, tok.font, tok.sizePt)
                if (current.isEmpty() && tok.isSpace) continue
                if (current.isNotEmpty() && currentW + tokW > safeMaxW && !tok.isSpace) {
                    lines.add(buildLine(current))
                    current.clear()
                    currentW = 0f
                }
                current.add(tok)
                currentW += tokW
            }
            if (current.isNotEmpty()) lines.add(buildLine(current))
        }
        return lines
    }

    internal fun drawRichCellText(
        stream: com.tom_roush.pdfbox.pdmodel.PDPageContentStream,
        cellLeft: Float,
        cellTop: Float,
        cellW: Float,
        cellH: Float,
        runs: List<XlsxRichRun>,
        baseFont: PDFont,
        defaultFontSizePt: Float,
        style: XlsxCellStyle,
        wrapEnabled: Boolean,
    ) {
        val iconPad = if (style.icon?.let { it.shape != "none" } == true) 13f else 0f
        val lines = layoutLines(
            runs = runs,
            baseStyle = style,
            baseFont = baseFont,
            defaultFontSizePt = defaultFontSizePt,
            maxWidthPt = (cellW - 8f - iconPad).coerceAtLeast(1f),
            wrapEnabled = wrapEnabled,
        )
        if (lines.isEmpty()) return
        val totalHeight = lines.sumOf { it.lineHeightPt.toDouble() }.toFloat()
        val spareY = (cellH - 4f - totalHeight).coerceAtLeast(0f)
        val topOffset = when (style.vertical) {
            "center" -> spareY / 2f
            "bottom" -> spareY
            else -> 0f
        }
        stream.saveGraphicsState()
        try {
            stream.addRect(cellLeft + 1f, cellTop - cellH + 1f, (cellW - 2f).coerceAtLeast(1f), (cellH - 2f).coerceAtLeast(1f))
            stream.clip()
            var cursorTop = cellTop - 2f - topOffset
            for (line in lines) {
                // Use font ascent fraction (~0.90) instead of full em height so mixed-size lines
                // (e.g. 16 pt heading above 12 pt subtitle) do not collide vertically.
                val baseline = cursorTop - line.maxFontSizePt * 0.90f
                val startX = when (style.horizontal) {
                    "center" -> cellLeft + ((cellW - line.widthPt) / 2f).coerceAtLeast(2f)
                    "right" -> cellLeft + (cellW - line.widthPt - 4f).coerceAtLeast(2f)
                    else -> cellLeft + if (iconPad > 0f) 17f else 4f
                }
                var x = startX
                for (seg in line.segments) {
                    val r = seg.rgb ushr 16 and 255
                    val g = seg.rgb ushr 8 and 255
                    val b = seg.rgb and 255
                    stream.setNonStrokingColor(r, g, b)
                    stream.beginText()
                    stream.setFont(seg.font, seg.sizePt)
                    stream.newLineAtOffset(x, baseline)
                    OfficePdfSharedHelpers.showSpreadsheetText(stream, seg.text, seg.font)
                    stream.endText()
                    if (seg.underline || seg.strike) {
                        stream.setStrokingColor(r, g, b)
                        stream.setLineWidth((seg.sizePt * 0.06f).coerceAtLeast(0.4f))
                        if (seg.underline) {
                            val uy = baseline - seg.sizePt * 0.12f
                            stream.moveTo(x, uy); stream.lineTo(x + seg.widthPt, uy); stream.stroke()
                        }
                        if (seg.strike) {
                            val sy = baseline + seg.sizePt * 0.28f
                            stream.moveTo(x, sy); stream.lineTo(x + seg.widthPt, sy); stream.stroke()
                        }
                    }
                    x += seg.widthPt
                }
                cursorTop -= line.lineHeightPt
            }
        } finally {
            stream.restoreGraphicsState()
        }
    }
}

/** Only explicitly styled rows allocate a packed cell-style index array. */
data class XlsxCellStyles(
    val definitions: List<XlsxCellStyle> = listOf(XlsxCellStyle()),
    val styledRows: Map<Int, IntArray> = emptyMap(),
    val showGridLines: Boolean = true
) {
    fun at(row: Int, column: Int): XlsxCellStyle {
        val index = styledRows[row]?.getOrNull(column) ?: 0
        return definitions[index]
    }
}
