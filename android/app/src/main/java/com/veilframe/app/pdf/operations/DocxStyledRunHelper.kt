package com.veilframe.app.pdf.operations

import android.content.Context
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font

internal data class DocxFontFamily(
    val regular: PDFont,
    val bold: PDFont,
    val italic: PDFont,
    val boldItalic: PDFont,
)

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

    fun loadDocxFontFamily(context: Context, document: PDDocument): DocxFontFamily {
        fun loadOffice(name: String, fallback: PDFont): PDFont = runCatching {
            context.assets.open("fonts/office/$name.ttf").use { PDType0Font.load(document, it) }
        }.getOrDefault(fallback)
        // Carlito is metric-compatible with Calibri (bundled under SIL OFL).
        return DocxFontFamily(
            regular = loadOffice("Carlito-Regular", PDType1Font.HELVETICA),
            bold = loadOffice("Carlito-Bold", PDType1Font.HELVETICA_BOLD),
            italic = loadOffice("Carlito-Italic", PDType1Font.HELVETICA_OBLIQUE),
            boldItalic = loadOffice("Carlito-BoldItalic", PDType1Font.HELVETICA_BOLD_OBLIQUE),
        )
    }

    private fun canEncode(font: PDFont, text: String): Boolean = try {
        font.encode(text)
        true
    } catch (_: IllegalArgumentException) {
        false
    }

    fun selectFont(
        preferred: PDFont,
        helveticaFallback: PDFont,
        text: String,
        visibleFonts: OfficeVisibleFonts,
    ): PDFont {
        val clean = normalizeOfficeText(text)
        return if (preferred is PDType0Font && canEncode(preferred, clean)) {
            preferred
        } else {
            visibleFonts.select(helveticaFallback, clean)
        }
    }

    fun wrapStyledDocxRuns(
        runs: List<OpenXmlDocumentParser.DocxRun>,
        isHeading: Boolean,
        fontSize: Float,
        maxWidth: Float,
        fontNormal: PDFont,
        fontBold: PDFont,
        visibleFonts: OfficeVisibleFonts,
        fontItalic: PDFont = PDType1Font.HELVETICA_OBLIQUE,
        fontBoldItalic: PDFont = PDType1Font.HELVETICA_BOLD_OBLIQUE,
    ): List<DocxStyledLine> {
        val lines = mutableListOf<DocxStyledLine>()
        val curSegments = mutableListOf<DocxStyledSegment>()
        var curLineWidth = 0f

        for (run in runs) {
            val clean = normalizeOfficeText(run.text)
            val preferred = when {
                run.isBold && run.isItalic -> fontBoldItalic
                run.isBold -> fontBold
                run.isItalic -> fontItalic
                else -> fontNormal
            }
            val helveticaFallback = when {
                run.isBold && run.isItalic -> PDType1Font.HELVETICA_BOLD_OBLIQUE
                run.isBold -> PDType1Font.HELVETICA_BOLD
                run.isItalic -> PDType1Font.HELVETICA_OBLIQUE
                else -> PDType1Font.HELVETICA
            }
            val font = selectFont(preferred, helveticaFallback, clean, visibleFonts)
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
