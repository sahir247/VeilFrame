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


/**
 * Offline-first Office document (Word, Excel, PowerPoint, Text) to PDF conversion facade.
 * Delegates rendering across [DocxToPdfRenderer], [XlsxToPdfRenderer], and [PptxToPdfRenderer]
 * while preserving the public API and configurable layout overrides.
 */
class OfficeConverter {

    var maxPdfPageHeightOverride: Float? = null
    var maxPdfPageWidthOverride: Float? = null
    var forceExportStrategy: ExportStrategy? = null
    var repeatFrozenColumnsInTiling: Boolean = false

    /** Stage, reopen and verify page count before atomically replacing the caller's destination. */
    internal suspend fun publishOfficePdf(pdf: PDDocument, destination: File, verify: (PDDocument) -> Unit = {}) =
        OfficePdfSharedHelpers.publishOfficePdf(pdf, destination, verify)

    /**
     * Resilient offline text and structure extractor from .docx (OpenXML ZIP container).
     * Bypasses POI/AWT dependencies completely, ensuring zero crashes on Android runtime.
     */
    fun extractDocxTextViaZip(docxFile: File): String {
        val sb = StringBuilder()
        try {
            java.util.zip.ZipInputStream(FileInputStream(docxFile)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    if (entry.name == "word/document.xml") {
                        val xmlContent = readBoundedZipEntryText(zis, MAX_DOCX_PREVIEW_XML_BYTES)
                        val pRegex = Regex("<w:p[ >](.*?)</w:p>")
                        val tRegex = Regex("<w:t[^>]*>(.*?)</w:t>")
                        val matches = pRegex.findAll(xmlContent)
                        for (pMatch in matches) {
                            val pXml = pMatch.value
                            val tMatches = tRegex.findAll(pXml)
                            val pText = tMatches.map { it.groupValues[1] }
                                .joinToString("")
                                .replace("&amp;", "&")
                                .replace("&lt;", "<")
                                .replace("&gt;", ">")
                                .replace("&quot;", "\"")
                                .replace("&apos;", "'")
                            if (pText.isNotBlank()) {
                                sb.append(pText).append("\n\n")
                            }
                        }
                        break
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("OfficeConverter", "DOCX zip preview extraction failed", e)
        }
        return sb.toString()
    }

    private fun readBoundedZipEntryText(zis: java.util.zip.ZipInputStream, maxBytes: Long): String {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val read = zis.read(buf)
            if (read < 0) break
            total += read
            if (total > maxBytes) {
                throw java.io.IOException("ZIP entry exceeds ${maxBytes / (1024 * 1024)} MB preview limit")
            }
            out.write(buf, 0, read)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    companion object {
        private const val MAX_DOCX_PREVIEW_XML_BYTES = 16L * 1024L * 1024L
    }


    /**
     * Converts a DOCX Word file paragraph-by-paragraph to an A4 PDF with dynamic line-wrapping and pagination.
     */
    suspend fun convertDocxToPdf(docxFile: File, pdfFile: File, context: android.content.Context) =
        DocxToPdfRenderer.convertDocxToPdf(docxFile, pdfFile, context)

    suspend fun convertDocxViaOpenXml(docxFile: File, pdfFile: File, context: android.content.Context) =
        DocxToPdfRenderer.convertDocxViaOpenXml(docxFile, pdfFile, context)

    suspend fun convertXlsxToPdf(
        xlsxFile: File,
        pdfFile: File,
        context: android.content.Context,
        savedPrintLayout: Boolean = false
    ) = XlsxToPdfRenderer.convertXlsxToPdf(this, xlsxFile, pdfFile, context, savedPrintLayout)

    data class PicCrop(val l: Float = 0f, val t: Float = 0f, val r: Float = 0f, val b: Float = 0f)

    suspend fun renderPptxToBitmaps(pptxFile: File, targetWidth: Int = 1920): List<Bitmap> =
        PptxToPdfRenderer.renderPptxToBitmaps(pptxFile, targetWidth)

    suspend fun convertPptxToPdf(
        pptxFile: File,
        pdfFile: File,
        renderMode: String,
        context: android.content.Context
    ) = PptxToPdfRenderer.convertPptxToPdf(pptxFile, pdfFile, renderMode, context)

    /**
     * Converts a plain text or RTF/markdown file line-by-line to an A4 PDF with automatic word wrap and pagination.
     */
    suspend fun convertTextToPdf(textFile: File, pdfFile: File, context: android.content.Context) = withContext(Dispatchers.IO) {
        PDFBoxResourceLoader.init(context)
        var pdf: PDDocument? = null
        var contentStream: PDPageContentStream? = null
        var shapeOwner: OfficeShapedText? = null

        try {
            pdf = PDDocument()
            val pageBounds = PDRectangle.A4
            val margin = 50f
            val printableWidth = pageBounds.width - (2 * margin)

            val fonts = OfficeVisibleFonts(context, pdf)
            val shaped = OfficeShapedText(context,pdf).also { shapeOwner = it }
            val fontSize = 11f
            val leading = fontSize * 1.3f
            val job = currentCoroutineContext()

            var currentPage = PDPage(pageBounds)
            pdf.addPage(currentPage)
            contentStream = PDPageContentStream(pdf, currentPage)
            var yPosition = pageBounds.height - margin

            java.nio.file.Files.newBufferedReader(textFile.toPath(), Charsets.UTF_8).useLines { lines ->
                lines.forEach { rawLine ->
                    job.ensureActive()
                    require(rawLine.length <= 16384) { "Text line exceeds the PDF layout budget" }
                    val line = normalizeOfficeText(rawLine)
                    if (needsOfficeShaping(line)) {
                        val block = shaped.prepare(line,fontSize,printableWidth)
                        for (index in 0 until block.lines) {
                            job.ensureActive()
                            val h = block.lineHeight(index)
                            if (yPosition-h<margin) {
                                contentStream?.close()
                                currentPage = PDPage(pageBounds)
                                pdf.addPage(currentPage)
                                contentStream = PDPageContentStream(pdf,currentPage)
                                yPosition = pageBounds.height-margin
                            }
                            shaped.drawLine(currentPage,requireNotNull(contentStream),block,index,margin,yPosition)
                            yPosition -= h
                        }
                        return@forEach
                    }
                    val font = fonts.select(PDType1Font.HELVETICA, line)
                    val wrapped = OfficePdfSharedHelpers.wrapText(line, font, fontSize, printableWidth)
                    for (part in wrapped) {
                        job.ensureActive()
                        if (yPosition < margin + leading) {
                            contentStream?.close()
                            currentPage = PDPage(pageBounds)
                            pdf.addPage(currentPage)
                            contentStream = PDPageContentStream(pdf, currentPage)
                            yPosition = pageBounds.height - margin
                        }
                        if (part.isNotEmpty()) {
                            contentStream?.beginText()
                            contentStream?.setFont(font, fontSize)
                            contentStream?.newLineAtOffset(margin, yPosition)
                            OfficePdfSharedHelpers.safeShowText(contentStream, part, font)
                            contentStream?.endText()
                        }
                        yPosition -= leading
                    }
                }
            }

            contentStream?.close()
            contentStream = null
            shaped.append { job.ensureActive() }
            OfficePdfSharedHelpers.publishOfficePdf(pdf,pdfFile) { shaped.verify(it) { job.ensureActive() } }
        } finally {
            try { contentStream?.close() } catch (_: Exception) {}
            try { shapeOwner?.close() } finally { try { pdf?.close() } catch (_: Exception) {} }
        }
    }
}
