package com.veilframe.app.pdf.operations

import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font

internal data class DocxStyledSegment(
    val text: String,
    val font: PDFont,
    val width: Float,
    val colorHex: String? = null,
    val isUnderline: Boolean = false,
)

internal data class DocxStyledLine(
    val segments: List<DocxStyledSegment>,
    val totalWidth: Float,
)

internal object DocxStyledRunHelper {
    fun parseRgbHex(hex: String?): Triple<Int, Int, Int>? {
        if (hex == null || hex.length != 6) return null
        val r = hex.substring(0, 2).toIntOrNull(16) ?: return null
        val g = hex.substring(2, 4).toIntOrNull(16) ?: return null
        val b = hex.substring(4, 6).toIntOrNull(16) ?: return null
        return Triple(r, g, b)
    }

    fun setRgbOrBlack(stream: PDPageContentStream?, hex: String?) {
        val rgb = parseRgbHex(hex)
        if (rgb != null) {
            stream?.setNonStrokingColor(rgb.first, rgb.second, rgb.third)
        } else {
            stream?.setNonStrokingColor(0, 0, 0)
        }
    }

    fun setStrokeRgbOrBlack(stream: PDPageContentStream?, hex: String?) {
        val rgb = parseRgbHex(hex)
        if (rgb != null) {
            stream?.setStrokingColor(rgb.first, rgb.second, rgb.third)
        } else {
            stream?.setStrokingColor(0, 0, 0)
        }
    }

    fun wrapStyledDocxRuns(
        runs: List<OpenXmlDocumentParser.DocxRun>,
        isHeading: Boolean,
        fontSize: Float,
        maxWidth: Float,
        fontNormal: PDType1Font,
        fontBold: PDType1Font,
        visibleFonts: OfficeVisibleFonts,
    ): List<DocxStyledLine> {
        val lines = mutableListOf<DocxStyledLine>()
        val curSegments = mutableListOf<DocxStyledSegment>()
        var curLineWidth = 0f

        for (run in runs) {
            val clean = normalizeOfficeText(run.text)
            val preferred = when {
                (run.isBold || isHeading) && run.isItalic -> PDType1Font.HELVETICA_BOLD_OBLIQUE
                run.isBold || isHeading -> fontBold
                run.isItalic -> PDType1Font.HELVETICA_OBLIQUE
                else -> fontNormal
            }
            val font = visibleFonts.select(preferred, clean)
            if (clean.isEmpty()) continue

            val words = clean.split(Regex("(?<=\\s)|(?=\\s+)"))
            for (w in words) {
                if (w.isEmpty()) continue
                val wordWidth = font.getStringWidth(w) / 1000f * fontSize
                if (curLineWidth + wordWidth > maxWidth && curSegments.isNotEmpty() && w.isNotBlank()) {
                    lines.add(DocxStyledLine(curSegments.toList(), curLineWidth))
                    curSegments.clear()
                    curLineWidth = 0f
                }
                if (curSegments.isNotEmpty() &&
                    curSegments.last().font == font &&
                    curSegments.last().colorHex == run.colorHex &&
                    curSegments.last().isUnderline == run.isUnderline
                ) {
                    val prev = curSegments.removeAt(curSegments.size - 1)
                    curSegments.add(
                        DocxStyledSegment(prev.text + w, font, prev.width + wordWidth, run.colorHex, run.isUnderline),
                    )
                } else {
                    curSegments.add(DocxStyledSegment(w, font, wordWidth, run.colorHex, run.isUnderline))
                }
                curLineWidth += wordWidth
            }
        }
        if (curSegments.isNotEmpty()) {
            lines.add(DocxStyledLine(curSegments.toList(), curLineWidth))
        }
        return lines
    }
}
