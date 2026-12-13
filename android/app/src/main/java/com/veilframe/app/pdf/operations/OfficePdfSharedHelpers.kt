package com.veilframe.app.pdf.operations

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.RectF
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.util.Matrix
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.apache.poi.ss.usermodel.CellType

import org.apache.poi.xwpf.usermodel.XWPFDocument
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTOnOff
import org.apache.poi.xslf.usermodel.XMLSlideShow
import org.apache.poi.xslf.usermodel.XSLFSlide
import org.apache.poi.xslf.usermodel.XSLFShape
import org.apache.poi.xslf.usermodel.XSLFTextShape
import org.apache.poi.xslf.usermodel.XSLFSimpleShape
import org.apache.poi.xslf.usermodel.XSLFPictureShape
import org.apache.poi.xslf.usermodel.XSLFGroupShape
import org.apache.poi.sl.usermodel.Placeholder
import org.apache.poi.sl.usermodel.Shape
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream


internal object OfficePdfSharedHelpers {
    internal suspend fun publishOfficePdf(pdf: PDDocument, destination: File, verify: (PDDocument)->Unit = {}) {
        val expected = pdf.numberOfPages
        require(expected > 0) { "Conversion produced no pages" }
        val parent = destination.absoluteFile.parentFile ?: error("No destination directory")
        check(parent.isDirectory || parent.mkdirs()) { "Cannot create destination directory" }
        val staged = File.createTempFile("office_export_", ".pdf", parent)
        try {
            currentCoroutineContext().ensureActive()
            pdf.save(staged)
            PDDocument.load(staged).use { reopened ->
                check(reopened.numberOfPages == expected) { "Serialized Office PDF page count changed" }
                verify(reopened)
            }
            currentCoroutineContext().ensureActive()
            java.nio.file.Files.move(
                staged.toPath(), destination.absoluteFile.toPath(),
                java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING
            )
        } finally {
            staged.delete()
        }
    }


    /**
     * Greedy word wrapping routine checking exact horizontal width budget constraint.
     * Preserves explicit newlines and breaks long unbroken tokens to prevent horizontal cell overflow.
     */
    internal fun wrapText(text: String, font: PDFont, fontSize: Float, maxWidth: Float): List<String> {
        if (maxWidth <= 0f) return listOf(text)
        val rawParagraphs = text.split(Regex("\r\n|\r|\n"))
        val lines = mutableListOf<String>()

        for (paragraph in rawParagraphs) {
            if (paragraph.isEmpty()) {
                lines.add("")
                continue
            }
            val words = paragraph.split(Regex("[ \t]+"))
            var currentLine = StringBuilder()

            for (word in words) {
                if (word.isEmpty()) continue
                // If a single word exceeds maxWidth, break it into chunks so it doesn't overflow
                val cleanWord = normalizeOfficeText(word)
                val wordWidth = OfficePdfSharedHelpers.officeTextWidth(font, cleanWord, fontSize)
                if (wordWidth > maxWidth && maxWidth > 10f) {
                    if (currentLine.isNotEmpty()) {
                        lines.add(currentLine.toString())
                        currentLine = StringBuilder()
                    }
                    var remaining = word
                    while (remaining.isNotEmpty()) {
                        var low = 1
                        var high = remaining.length
                        while (low < high) {
                            val middle = low + (high - low + 1) / 2
                            val candidate = normalizeOfficeText(remaining.substring(0, middle))
                            if (OfficePdfSharedHelpers.officeTextWidth(font, candidate, fontSize) <= maxWidth) low = middle
                            else high = middle - 1
                        }
                        val chunkLen = low
                        lines.add(remaining.substring(0, chunkLen))
                        remaining = remaining.substring(chunkLen)
                    }
                    continue
                }

                val testLine = if (currentLine.isEmpty()) word else "${currentLine} $word"
                val cleanTestLine = normalizeOfficeText(testLine)
                val width = OfficePdfSharedHelpers.officeTextWidth(font, cleanTestLine, fontSize)
                if (width <= maxWidth) {
                    if (currentLine.isNotEmpty()) currentLine.append(" ")
                    currentLine.append(word)
                } else {
                    if (currentLine.isNotEmpty()) {
                        lines.add(currentLine.toString())
                    }
                    currentLine = StringBuilder(word)
                }
            }
            if (currentLine.isNotEmpty()) {
                lines.add(currentLine.toString())
            }
        }
        return if (lines.isEmpty()) listOf("") else lines
    }

    /**
     * Truncates text greedily with an ellipsis fallback to guarantee matrix visual alignment.
     */
    internal fun truncateToWidth(text: String, font: PDType1Font, fontSize: Float, maxWidth: Float): String {
        try {
            var width = (font.getStringWidth(text) / 1000f * fontSize)
            if (width <= maxWidth) return text

            var truncated = text
            while (truncated.isNotEmpty() && width > maxWidth) {
                truncated = truncated.dropLast(1)
                width = (font.getStringWidth("$truncated...") / 1000f * fontSize)
            }
            return if (truncated.isEmpty()) "" else "$truncated..."
        } catch (e: Exception) {
            return text
        }
    }

    internal fun wrapTextForCanvas(text: String, paint: Paint, maxWidth: Float): List<String> {
        val words = text.split(Regex("\\s+"))
        val lines = mutableListOf<String>()
        var currentLine = StringBuilder()

        for (word in words) {
            if (word.isEmpty()) continue
            val testLine = if (currentLine.isEmpty()) word else "${currentLine} $word"
            val width = paint.measureText(testLine)
            if (width <= maxWidth) {
                currentLine.append(if (currentLine.isEmpty()) word else " $word")
            } else {
                if (currentLine.isNotEmpty()) {
                    lines.add(currentLine.toString())
                }
                currentLine = StringBuilder(word)
            }
        }
        if (currentLine.isNotEmpty()) {
            lines.add(currentLine.toString())
        }
        return lines
    }

    /**
     * Reads a Word on/off flag (w:pageBreakBefore, w:keepNext, ...).
     * Absent w:val means ON per OOXML; 0/false/off/none mean OFF.
     */
    internal fun isOnOff(onOff: CTOnOff?): Boolean {
        if (onOff == null) return false
        return try {
            if (!onOff.isSetVal()) return true
            val v = onOff.`val`?.toString()?.lowercase() ?: return true
            v != "0" && v != "false" && v != "off" && v != "none"
        } catch (_: Exception) {
            true
        }
    }

    /** XLSX is a content-preserving export, not a best-effort text preview.
     * Unsupported visible glyphs must abort the staged PDF instead of disappearing. */
    internal fun showSpreadsheetText(
        stream: PDPageContentStream?,
        text: String,
        font: PDFont
    ) {
        if (stream == null || text.isEmpty()) return
        val normalized = text.replace('\t', ' ').replace('\r', ' ').replace('\n', ' ')
        try {
            font.encode(normalized)
            stream.showText(normalized)
        } catch (failure: IllegalArgumentException) {
            throw java.io.IOException("Spreadsheet text contains glyphs unsupported by the PDF renderer; export refused", failure)
        }
    }

    internal fun officeTextWidth(font: PDFont, text: String, size: Float): Float =
        try { font.getStringWidth(text) / 1000f * size }
        catch (failure: IllegalArgumentException) {
            throw OfficeTextEncodingException("Visible text contains unsupported glyphs; export refused", failure)
        }

    internal fun safeShowText(stream: PDPageContentStream?, text: String, font: PDFont) {
        if (text.isEmpty()) return
        val normalized = normalizeOfficeText(text)
        try {
            font.encode(normalized)
            requireNotNull(stream).showText(normalized)
        } catch (failure: IllegalArgumentException) {
            throw OfficeTextEncodingException("Visible text contains unsupported glyphs; export refused", failure)
        }
    }

}
