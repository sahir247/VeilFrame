package com.veilframe.app.pdf.operations

import android.graphics.Bitmap
import androidx.core.graphics.scale
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.RectF
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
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


internal object DocxToPdfRenderer {

    /**
     * Converts a DOCX Word file paragraph-by-paragraph to an A4 PDF with dynamic line-wrapping and pagination.
     */
    internal suspend fun convertDocxToPdf(docxFile: File, pdfFile: File, context: android.content.Context) = withContext(Dispatchers.IO) {
        try {
            convertDocxViaOpenXml(docxFile, pdfFile, context)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (unsupportedText: OfficeTextEncodingException) {
            throw unsupportedText
        } catch (primary: Exception) {
            // Each renderer publishes only its verified staged PDF. Keep any prior destination intact.
            android.util.Log.w("OfficeConverter", "OpenXML DOCX conversion failed; trying POI", primary)
            try {
                convertDocxToPdfInternal(docxFile, pdfFile, context)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (secondary: Exception) {
                secondary.addSuppressed(primary)
                throw java.io.IOException("DOCX conversion failed; text-only export would lose formatting.", secondary)
            } catch (unsupported: LinkageError) {
                unsupported.addSuppressed(primary)
                throw java.io.IOException("DOCX fallback renderer unavailable; no faithful PDF was produced.", unsupported)
            }
        }
    }

    /**
     * Converts a DOCX file with rich formatting (headings, paragraph spacing, bullets, alignment, tables)
     * using the pure-Kotlin OpenXML parser, guaranteeing zero POI/AWT crashes on Android.
     */
    internal suspend fun convertDocxViaOpenXml(docxFile: File, pdfFile: File, context: android.content.Context) = withContext(Dispatchers.IO) {
        PDFBoxResourceLoader.init(context)
        val doc = OpenXmlDocumentParser.parseDocx(docxFile)
        if (doc.nodes.isEmpty()) {
            throw IllegalStateException("Empty or unreadable DOCX document")
        }

        val pdf = PDDocument()
        val shaped = OfficeShapedText(context,pdf)
        val job = currentCoroutineContext()
        var contentStream: PDPageContentStream? = null
        try {

        val pageBounds = if (doc.pageWidthPt != null && doc.pageHeightPt != null) {
            PDRectangle(doc.pageWidthPt, doc.pageHeightPt)
        } else {
            PDRectangle.A4
        }
        val marginLeft = doc.marginLeftPt ?: 50f
        val marginRight = doc.marginRightPt ?: 50f
        val marginTop = doc.marginTopPt ?: 50f
        val marginBottom = doc.marginBottomPt ?: 50f
        val margin = marginLeft
        val printableWidth = (pageBounds.width - marginLeft - marginRight).coerceAtLeast(72f)

        val docxFonts = DocxStyledRunHelper.loadDocxFontFamily(context, pdf)
        val fontNormal = docxFonts.regular
        val fontBold = docxFonts.bold
        val visibleFonts = OfficeVisibleFonts(context, pdf)

        var currentPage = PDPage(pageBounds)
        pdf.addPage(currentPage)
        contentStream = PDPageContentStream(pdf, currentPage)

        var yPosition = pageBounds.height - marginTop

        try {
            for (node in doc.nodes) {
                currentCoroutineContext().ensureActive()
                when (node) {
                    is OpenXmlDocumentParser.DocxNode.ParagraphNode -> {
                        val p = node.paragraph
                        val isHeading = p.isHeading
                        val fontSize = p.runs.firstOrNull { it.text.isNotBlank() }?.fontSizePt ?: when (p.headingLevel) {
                            1 -> 18f
                            2 -> 15f
                            3 -> 13f
                            else -> 10.5f
                        }
                        val leading = fontSize * doc.defaultLineSpacingMult.coerceIn(1.0f, 2.0f)

                        // Paragraph spacing before
                        yPosition -= p.spaceBeforePt

                        val indentPt = when {
                            p.leftIndentPt > 0f -> p.leftIndentPt.coerceAtMost(printableWidth * 0.5f)
                            p.isBullet -> (18f + p.listLevel * 18f).coerceAtMost(printableWidth * 0.5f)
                            else -> 0f
                        }
                        val hangPt = if (p.isBullet) (if (p.hangingIndentPt > 0f) p.hangingIndentPt else 12f).coerceAtMost(indentPt) else 0f
                        val textWidth = (printableWidth - indentPt).coerceAtLeast(36f)
                        val textLeft = margin + indentPt
                        val effectiveRuns = if (p.isBullet) {
                            listOf(OpenXmlDocumentParser.DocxRun(text = "•  ", isBold = false)) + p.runs
                        } else {
                            p.runs
                        }

                        if (effectiveRuns.any { needsOfficeShaping(it.text) }) {
                            val block = shaped.prepare(effectiveRuns,isHeading,fontSize,textWidth,p.alignment)
                            for (index in 0 until block.lines) {
                                job.ensureActive()
                                val h = block.lineHeight(index)
                                require(h <= pageBounds.height - marginTop - marginBottom) { "Shaped line exceeds page height" }
                                if (yPosition - h < marginBottom) {
                                    contentStream?.close()
                                    currentPage = PDPage(pageBounds)
                                    pdf.addPage(currentPage)
                                    contentStream = PDPageContentStream(pdf,currentPage)
                                    yPosition = pageBounds.height - marginTop
                                }
                                shaped.drawLine(currentPage,requireNotNull(contentStream),block,index,textLeft,yPosition)
                                yPosition -= h
                            }
                        } else if (p.runs.any { it.text.isNotBlank() }) {
                            val styledLines = DocxStyledRunHelper.wrapStyledDocxRuns(
                                runs = p.runs,
                                isHeading = isHeading,
                                fontSize = fontSize,
                                maxWidth = textWidth,
                                fontNormal = fontNormal,
                                fontBold = fontBold,
                                visibleFonts = visibleFonts,
                                fontItalic = docxFonts.italic,
                                fontBoldItalic = docxFonts.boldItalic,
                            )

                            styledLines.forEachIndexed { lineIdx, line ->
                                if (yPosition - leading < marginBottom) {
                                    contentStream?.close()
                                    currentPage = PDPage(pageBounds)
                                    pdf.addPage(currentPage)
                                    contentStream = PDPageContentStream(pdf, currentPage)
                                    yPosition = pageBounds.height - marginTop
                                }

                                val xOffset = when (p.alignment) {
                                    "center" -> textLeft + ((textWidth - line.totalWidth) / 2f).coerceAtLeast(0f)
                                    "right" -> textLeft + (textWidth - line.totalWidth).coerceAtLeast(0f)
                                    else -> textLeft
                                }
                                val baselineY = yPosition - fontSize
                                if (p.isBullet && lineIdx == 0) {
                                    val bulletFont = visibleFonts.select(PDType1Font.HELVETICA, "•")
                                    contentStream?.beginText()
                                    contentStream?.setNonStrokingColor(0f, 0f, 0f)
                                    contentStream?.setFont(bulletFont, fontSize)
                                    contentStream?.newLineAtOffset(margin + (indentPt - hangPt).coerceAtLeast(0f), baselineY)
                                    OfficePdfSharedHelpers.safeShowText(contentStream, "•", bulletFont)
                                    contentStream?.endText()
                                }

                                var segX = xOffset
                                for (seg in line.segments) {
                                    contentStream?.beginText()
                                    DocxStyledRunHelper.setRgbOrBlack(contentStream, seg.colorHex)
                                    contentStream?.setFont(seg.font, fontSize)
                                    contentStream?.newLineAtOffset(segX, baselineY)
                                    OfficePdfSharedHelpers.safeShowText(contentStream, seg.text, seg.font)
                                    contentStream?.endText()
                                    if (seg.isUnderline && seg.text.isNotBlank()) {
                                        val uy = baselineY - fontSize * 0.14f
                                        DocxStyledRunHelper.setStrokeRgbOrBlack(contentStream, seg.colorHex)
                                        contentStream?.setLineWidth((fontSize * 0.055f).coerceAtLeast(0.5f))
                                        contentStream?.moveTo(segX, uy)
                                        contentStream?.lineTo(segX + seg.width, uy)
                                        contentStream?.stroke()
                                    }
                                    segX += seg.width
                                }
                                contentStream?.setNonStrokingColor(0f, 0f, 0f)

                                yPosition -= leading
                            }
                        }

                        // Paragraph spacing after
                        yPosition -= p.spaceAfterPt
                    }
                    is OpenXmlDocumentParser.DocxNode.TableNode -> {
                        val table = node.table
                        val rows = table.rows
                        if (rows.isEmpty()) continue

                        val richRows: List<List<OpenXmlDocumentParser.DocxTableCell>> =
                            if (table.cellGrid.size == rows.size) {
                                table.cellGrid
                            } else {
                                rows.map { r -> r.map { OpenXmlDocumentParser.DocxTableCell(it) } }
                            }
                        val numCols = maxOf(
                            table.gridColWidthsDxa.size,
                            richRows.maxOfOrNull { r -> r.sumOf { it.gridSpan.coerceAtLeast(1) } } ?: 1,
                        ).coerceAtLeast(1)

                        val rawColWidthsPt: List<Float> = when {
                            table.gridColWidthsDxa.isNotEmpty() -> {
                                val mapped = table.gridColWidthsDxa.map { it / 20f }.filter { it > 0f }
                                if (mapped.size >= numCols) {
                                    mapped.take(numCols)
                                } else {
                                    val fallback = if (mapped.isNotEmpty()) mapped.average().toFloat() else (printableWidth / numCols)
                                    mapped + List(numCols - mapped.size) { fallback }
                                }
                            }
                            richRows.firstOrNull()?.let { r ->
                                r.all { it.gridSpan == 1 && (it.widthDxa ?: 0) > 0 } && r.size == numCols
                            } == true -> richRows.first().map { (it.widthDxa ?: 1440) / 20f }
                            else -> List(numCols) { printableWidth / numCols }
                        }
                        val totalRawPt = rawColWidthsPt.sum()
                        val colScale = if (totalRawPt > printableWidth && totalRawPt > 0f) printableWidth / totalRawPt else 1f
                        val colWidthsPt = rawColWidthsPt.map { it * colScale }

                        fun spannedWidth(startCol: Int, span: Int): Float {
                            var w = 0f
                            for (i in startCol until (startCol + span).coerceAtMost(colWidthsPt.size)) {
                                w += colWidthsPt[i]
                            }
                            return w.coerceAtLeast(12f)
                        }
                        fun colOffset(startCol: Int): Float {
                            var x = margin
                            for (i in 0 until startCol.coerceAtMost(colWidthsPt.size)) x += colWidthsPt[i]
                            return x
                        }
                        fun isContinuedBelow(rowIdx: Int, targetCol: Int): Boolean {
                            val nextRow = richRows.getOrNull(rowIdx + 1) ?: return false
                            var cursor = 0
                            for (nextCell in nextRow) {
                                val span = nextCell.gridSpan.coerceAtLeast(1)
                                if (cursor == targetCol) return nextCell.vMerge == "continue"
                                cursor += span
                            }
                            return false
                        }

                        yPosition -= 8f

                        for ((rowIdx, rCells) in richRows.withIndex()) {
                            val cellStartCols = IntArray(rCells.size)
                            val cellWidths = FloatArray(rCells.size)
                            var colCursor = 0
                            for (ci in rCells.indices) {
                                val span = rCells[ci].gridSpan.coerceAtLeast(1)
                                cellStartCols[ci] = colCursor
                                cellWidths[ci] = spannedWidth(colCursor, span)
                                colCursor += span
                            }

                            val rowShaped = Array(rCells.size) { c ->
                                val cell = rCells[c]
                                val value = if (cell.vMerge == "continue") "" else cell.text
                                if (value.isNotBlank() && needsOfficeShaping(value)) {
                                    shaped.prepare(value, 9f, (cellWidths[c] - 8f).coerceAtLeast(8f))
                                } else {
                                    null
                                }
                            }
                            val rowFonts = Array(rCells.size) { c ->
                                val cell = rCells[c]
                                val value = if (cell.vMerge == "continue") "" else cell.text
                                val baseFont = if (cell.isBold) fontBold else fontNormal
                                val helvFallback = if (cell.isBold) PDType1Font.HELVETICA_BOLD else PDType1Font.HELVETICA
                                if (rowShaped[c] == null) DocxStyledRunHelper.selectFont(baseFont, helvFallback, value, visibleFonts) else baseFont
                            }
                            val rowLines = Array(rCells.size) { c ->
                                val cell = rCells[c]
                                val cellText = if (cell.vMerge == "continue") "" else cell.text
                                if (rowShaped[c] == null && cellText.isNotBlank()) {
                                    OfficePdfSharedHelpers.wrapText(cellText, rowFonts[c], 9f, (cellWidths[c] - 8f).coerceAtLeast(8f))
                                } else {
                                    emptyList()
                                }
                            }
                            val maxLines = rowLines.maxOfOrNull { it.size } ?: 1
                            val cellParaPad = doc.defaultTableCellSpaceAfterPt.coerceIn(0f, 8f)
                            val dynamicRowHeight = maxOf(
                                (11f + 6f + cellParaPad).coerceAtLeast(20f),
                                maxLines * 12f + 8f + (if (maxLines == 1) cellParaPad * 0.5f else 0f),
                                (rowShaped.maxOfOrNull { it?.height ?: 0f } ?: 0f) + 8f,
                            )
                            require(dynamicRowHeight <= pageBounds.height - marginTop - marginBottom) { "Table row exceeds printable page height" }

                            if (yPosition - dynamicRowHeight < marginBottom) {
                                contentStream?.close()
                                currentPage = PDPage(pageBounds)
                                pdf.addPage(currentPage)
                                contentStream = PDPageContentStream(pdf, currentPage)
                                yPosition = pageBounds.height - marginTop
                            }

                            for (c in rCells.indices) {
                                val cell = rCells[c]
                                val cellX = colOffset(cellStartCols[c])
                                val cw = cellWidths[c]
                                val drawTop = cell.vMerge != "continue"
                                val drawBottom = !isContinuedBelow(rowIdx, cellStartCols[c])

                                // Cell background shading (honoring w:tcPr/w:shd fill).
                                val fillHex = cell.fillHex
                                if (fillHex != null && fillHex.length == 6) {
                                    DocxStyledRunHelper.setRgbOrBlack(contentStream, fillHex)
                                    contentStream?.addRect(cellX, yPosition - dynamicRowHeight, cw, dynamicRowHeight)
                                    contentStream?.fill()
                                    contentStream?.setNonStrokingColor(0, 0, 0)
                                }

                                // Cell grid border honoring tblBorders, gridSpan, and vMerge continuation edges.
                                val bRgb = DocxStyledRunHelper.parseRgbHex(table.borderColorHex)
                                if (bRgb != null) {
                                    contentStream?.setStrokingColor(bRgb.first, bRgb.second, bRgb.third)
                                } else {
                                    contentStream?.setStrokingColor(200, 200, 200)
                                }
                                contentStream?.setLineWidth(table.borderWidthPt ?: 0.5f)
                                if (drawTop) {
                                    contentStream?.moveTo(cellX, yPosition)
                                    contentStream?.lineTo(cellX + cw, yPosition)
                                }
                                contentStream?.moveTo(cellX + cw, yPosition)
                                contentStream?.lineTo(cellX + cw, yPosition - dynamicRowHeight)
                                if (drawBottom) {
                                    contentStream?.moveTo(cellX + cw, yPosition - dynamicRowHeight)
                                    contentStream?.lineTo(cellX, yPosition - dynamicRowHeight)
                                }
                                contentStream?.moveTo(cellX, yPosition - dynamicRowHeight)
                                contentStream?.lineTo(cellX, yPosition)
                                contentStream?.stroke()

                                val block = rowShaped[c]
                                if (block != null) {
                                    var lineTop = yPosition - 4f
                                    for (index in 0 until block.lines) {
                                        job.ensureActive()
                                        shaped.drawLine(currentPage, requireNotNull(contentStream), block, index, cellX + 4f, lineTop)
                                        lineTop -= block.lineHeight(index)
                                    }
                                    continue
                                }
                                val lines = rowLines[c]
                                var textY = yPosition - 4f - 9f
                                for (lText in lines) {
                                    contentStream?.beginText()
                                    DocxStyledRunHelper.setRgbOrBlack(contentStream, cell.textColorHex)
                                    contentStream?.setFont(rowFonts[c], 9f)
                                    contentStream?.newLineAtOffset(cellX + 4f, textY)
                                    OfficePdfSharedHelpers.safeShowText(contentStream, lText, rowFonts[c])
                                    contentStream?.endText()
                                    textY -= 12f
                                }
                                contentStream?.setNonStrokingColor(0, 0, 0)
                            }
                            yPosition -= dynamicRowHeight
                        }
                        yPosition -= 8f
                    }
                }
            }
        } finally {
            contentStream?.close()
        }

        shaped.append { job.ensureActive() }
        OfficePdfSharedHelpers.publishOfficePdf(pdf,pdfFile) { shaped.verify(it) { job.ensureActive() } }
        } finally {
            try { shaped.close() } finally { pdf.close() }
        }
    }

    private suspend fun convertDocxToPdfInternal(docxFile: File, pdfFile: File, context: android.content.Context) = withContext(Dispatchers.IO) {
        // Enforce PDFBox resource loading setup
        PDFBoxResourceLoader.init(context)

        var docxStream: FileInputStream? = null
        var docx: XWPFDocument? = null
        var pdf: PDDocument? = null
        var contentStream: PDPageContentStream? = null

        try {
            docxStream = FileInputStream(docxFile)
            docx = XWPFDocument(docxStream)
            pdf = PDDocument()

            val fontNormal = PDType1Font.HELVETICA
            val fontBold = PDType1Font.HELVETICA_BOLD
            val fontSizeNormal = 11f
            val fontSizeHeading = 15f
            val leadingNormal = fontSizeNormal * 1.25f
            val leadingHeading = fontSizeHeading * 1.25f

            // Page geometry comes from the document's own section properties
            // (Letter vs A4, narrow vs normal margins) so converter pagination
            // matches the viewer/print layout instead of assuming A4/50pt.
            var pageBounds = PDRectangle.A4
            var marginLeft = 50f
            var marginRight = 50f
            var marginTop = 50f
            var marginBottom = 50f
            try {
                val sectPr = docx.document.body.sectPr
                val pgSz = sectPr?.pgSz
                val wPt = pgSz?.w?.toString()?.toFloatOrNull()?.div(20f)
                val hPt = pgSz?.h?.toString()?.toFloatOrNull()?.div(20f)
                if (wPt != null && hPt != null && wPt > 0 && hPt > 0) {
                    pageBounds = PDRectangle(wPt, hPt)
                }
                fun twipsToPt(v: Any?): Float? =
                    v?.toString()?.toFloatOrNull()?.takeIf { it >= 0 }?.div(20f)
                twipsToPt(sectPr?.pgMar?.left)?.let { marginLeft = it }
                twipsToPt(sectPr?.pgMar?.right)?.let { marginRight = it }
                twipsToPt(sectPr?.pgMar?.top)?.let { marginTop = it }
                twipsToPt(sectPr?.pgMar?.bottom)?.let { marginBottom = it }
            } catch (_: Exception) { }
            val printableWidth = pageBounds.width - marginLeft - marginRight

            var currentPage = PDPage(pageBounds)
            pdf.addPage(currentPage)
            contentStream = PDPageContentStream(pdf, currentPage)

            var yPosition = pageBounds.height - marginTop
            // Numbered-list counters per numbering id (decimal lists)
            val listCounters = mutableMapOf<String, Int>()

            for (bodyElement in docx.bodyElements) {
                if (bodyElement is org.apache.poi.xwpf.usermodel.XWPFTable) {
                    // Real column widths from the table grid (dxa -> pt), scaled
                    // to the printable width only if the table is wider. Falls
                    // back to equal split when the grid is absent.
                    val gridCols: List<Float> = try {
                        bodyElement.ctTbl.tblGrid?.getGridColList()
                            ?.mapNotNull { it.w?.toString()?.toFloatOrNull()?.div(20f) }
                            ?.filter { it > 0 } ?: emptyList()
                    } catch (_: Exception) { emptyList() }
                    val gridTotal = gridCols.sum()
                    val gridScale = if (gridTotal > printableWidth && gridTotal > 0) {
                        printableWidth / gridTotal
                    } else {
                        1f
                    }
                    fun spannedWidth(startCol: Int, span: Int): Float {
                        if (gridCols.isEmpty()) return printableWidth
                        var w = 0f
                        for (i in startCol until (startCol + span).coerceAtMost(gridCols.size)) {
                            w += gridCols[i] * gridScale
                        }
                        return if (w > 0) w else printableWidth
                    }
                    for (row in bodyElement.rows) {
                        val cells = row.tableCells
                        val cellCount = cells.size
                        if (cellCount == 0) continue
                        val equalColWidth = printableWidth / cellCount.toFloat()
                        // X offsets per cell, honoring gridSpan merges
                        val cellXList = mutableListOf<Float>()
                        val cellWList = mutableListOf<Float>()
                        var colCursor = 0
                        var xCursorT = marginLeft
                        for (cell in cells) {
                            val span = try {
                                cell.ctTc.tcPr?.gridSpan?.`val`?.toInt() ?: 1
                            } catch (_: Exception) { 1 }
                            val w = if (gridCols.isNotEmpty()) {
                                spannedWidth(colCursor, span.coerceAtLeast(1))
                            } else {
                                equalColWidth * span.coerceAtLeast(1)
                            }
                            cellXList.add(xCursorT)
                            cellWList.add(w)
                            xCursorT += w
                            colCursor += span.coerceAtLeast(1)
                        }

                        // Store lines of text for each cell
                        class CellLine(val text: String, val font: PDType1Font, val fontSize: Float, val leading: Float, val colorHex: String?)
                        val cellLinesList = mutableListOf<List<CellLine>>()
                        var maxCellHeight = 0f

                        for ((cellIndex, cell) in cells.withIndex()) {
                            val cellWrapWidth = (cellWList.getOrNull(cellIndex) ?: equalColWidth) - 10f
                            val lines = mutableListOf<CellLine>()
                            for (para in cell.paragraphs) {
                                val isHeading = para.styleID?.lowercase()?.contains("heading") == true ||
                                        // getFontSize() returns whole points
                                        (para.runs.firstOrNull()?.fontSize ?: 0) > 14

                                for (run in para.runs) {
                                    val font = when {
                                        run.isBold && run.isItalic -> PDType1Font.HELVETICA_BOLD_OBLIQUE
                                        run.isBold || isHeading -> PDType1Font.HELVETICA_BOLD
                                        run.isItalic -> PDType1Font.HELVETICA_OBLIQUE
                                        else -> PDType1Font.HELVETICA
                                    }
                                    val fontSizeHalfPoints = run.fontSize
                                    // getFontSize() already returns whole points
                                    val fontSize = if (fontSizeHalfPoints > 0) (fontSizeHalfPoints.toFloat()) else (if (isHeading) fontSizeHeading else fontSizeNormal)
                                    // Word single spacing ~= 1.15; 1.2 keeps converter
                                    // pagination aligned with the viewer/print layout
                                    val leading = fontSize * 1.2f
                                    val runText = run.getText(0) ?: ""
                                    if (runText.isNotEmpty()) {
                                        val wrapped = OfficePdfSharedHelpers.wrapText(runText, font, fontSize, cellWrapWidth)
                                        for (line in wrapped) {
                                            lines.add(CellLine(line, font, fontSize, leading, run.color))
                                        }
                                    }
                                }
                            }
                            val cellHeight = lines.sumOf { it.leading.toDouble() }.toFloat()
                            if (cellHeight > maxCellHeight) {
                                maxCellHeight = cellHeight
                            }
                            cellLinesList.add(lines)
                        }

                        // Check page bound break for the entire row height
                        if (yPosition - maxCellHeight < marginBottom) {
                            contentStream?.close()
                            currentPage = PDPage(pageBounds)
                            pdf.addPage(currentPage)
                            contentStream = PDPageContentStream(pdf, currentPage)
                            yPosition = pageBounds.height - marginTop
                        }

                        val startY = yPosition
                        var rowBottomY = startY - maxCellHeight
                        if (maxCellHeight == 0f) {
                            rowBottomY = startY - 15f
                        }

                        for (cellIdx in 0 until cellCount) {
                            val cellX = cellXList.getOrNull(cellIdx) ?: (marginLeft + cellIdx * equalColWidth)
                            val cellW = cellWList.getOrNull(cellIdx) ?: equalColWidth
                            val lines = cellLinesList[cellIdx]
                            var currentCellY = startY

                            // Cell background shading (e.g. header rows), read
                            // from the cell properties — absent means no fill.
                            try {
                                val fill = cells[cellIdx].color?.uppercase()
                                if (fill != null && fill.length == 6 && fill != "FFFFFF" && fill != "AUTO") {
                                    contentStream?.setNonStrokingColor(
                                        fill.substring(0, 2).toInt(16),
                                        fill.substring(2, 4).toInt(16),
                                        fill.substring(4, 6).toInt(16)
                                    )
                                    contentStream?.addRect(cellX, rowBottomY, cellW, startY - rowBottomY)
                                    contentStream?.fill()
                                    contentStream?.setNonStrokingColor(0, 0, 0)
                                }
                            } catch (_: Exception) { }

                            for (line in lines) {
                                currentCellY -= line.leading
                                val sanitizedLine = normalizeOfficeText(line.text)
                                contentStream?.beginText()
                                DocxStyledRunHelper.setRgbOrBlack(contentStream, line.colorHex)
                                contentStream?.setFont(line.font, line.fontSize)
                                contentStream?.newLineAtOffset(cellX + 5f, currentCellY)
                                OfficePdfSharedHelpers.safeShowText(contentStream, sanitizedLine, line.font)
                                contentStream?.endText()
                            }

                            // Draw borders for this cell
                            contentStream?.setStrokingColor(200, 200, 200)
                            contentStream?.setLineWidth(0.5f)
                            contentStream?.moveTo(cellX, startY)
                            contentStream?.lineTo(cellX + cellW, startY)
                            contentStream?.lineTo(cellX + cellW, rowBottomY)
                            contentStream?.lineTo(cellX, rowBottomY)
                            contentStream?.lineTo(cellX, startY)
                            contentStream?.stroke()
                        }

                        yPosition = rowBottomY
                    }
                }

                if (bodyElement is org.apache.poi.xwpf.usermodel.XWPFParagraph) {
                    val paragraph = bodyElement
                    val isHeading = paragraph.styleID?.lowercase()?.contains("heading") == true ||
                            (paragraph.runs.firstOrNull()?.fontSize ?: 0) > 14

                    var xCursor = marginLeft

                    // Check if paragraph needs a page break before starting if yPosition is too low
                    if (yPosition - 15f < marginBottom) {
                        contentStream?.close()
                        currentPage = PDPage(pageBounds)
                        pdf.addPage(currentPage)
                        contentStream = PDPageContentStream(pdf, currentPage)
                        yPosition = pageBounds.height - marginTop
                    }

                    // Explicit Word page break before this paragraph (w:pPr/w:pageBreakBefore):
                    // half-filled pages intentionally continued on the next page must not
                    // flow on from the half page.
                    val pageBreakBefore = try {
                        OfficePdfSharedHelpers.isOnOff(paragraph.ctp?.pPr?.pageBreakBefore)
                    } catch (_: Exception) { false }
                    if (pageBreakBefore && yPosition < pageBounds.height - marginTop - 0.5f) {
                        contentStream?.close()
                        currentPage = PDPage(pageBounds)
                        pdf.addPage(currentPage)
                        contentStream = PDPageContentStream(pdf, currentPage)
                        yPosition = pageBounds.height - marginTop
                    }

                    val maxRunSize = paragraph.runs.mapNotNull { run ->
                        try { run.fontSize } catch (_: Exception) { null }
                    }.filter { it > 0 }.maxOrNull()?.toFloat()
                        ?: if (isHeading) fontSizeHeading else fontSizeNormal

                    // Check if paragraph has text or images
                    val hasTextOrImage = paragraph.runs.any { (it.getText(0) ?: "").isNotEmpty() || it.embeddedPictures.isNotEmpty() }
                    if (!hasTextOrImage) {
                        val blankRule = try { paragraph.spacingLineRule?.name } catch (_: Exception) { null }
                        val blankBetween = try { paragraph.spacingBetween } catch (_: Exception) { -1.0 }
                        // OOXML units: EXACT/AT_LEAST w:line is twips (1/20pt),
                        // AUTO w:line is 240ths of a line (240 = single).
                        val blankLeading = when {
                            blankRule == "EXACT" && blankBetween > 0 -> (blankBetween / 20f).toFloat()
                            blankRule == "AT_LEAST" && blankBetween > 0 ->
                                maxOf(maxRunSize * 1.15f, (blankBetween / 20f).toFloat())
                            blankBetween > 0 -> (maxRunSize * (blankBetween / 240f)).toFloat()
                            else -> maxRunSize * 1.15f
                        }
                        val blankBefore = try { paragraph.spacingBefore } catch (_: Exception) { -1 }
                        if (blankBefore > 0 && yPosition < pageBounds.height - marginTop - 0.5f) {
                            yPosition -= blankBefore / 20f
                        }
                        if (yPosition - blankLeading < marginBottom) {
                            contentStream?.close()
                            currentPage = PDPage(pageBounds)
                            pdf.addPage(currentPage)
                            contentStream = PDPageContentStream(pdf, currentPage)
                            yPosition = pageBounds.height - marginTop
                        } else {
                            yPosition -= blankLeading
                        }
                        val blankAfter = try { paragraph.spacingAfter } catch (_: Exception) { -1 }
                        if (blankAfter > 0) yPosition -= blankAfter / 20f
                        xCursor = marginLeft
                        continue
                    }

                    // ---- Paragraph layout: alignment, indents, bullets ----
                    // Words are buffered per line and then emitted, so CENTER /
                    // RIGHT / JUSTIFY and bullet hanging indents can be honored
                    // (the viewer already renders all of these).
                    val alignName = try { paragraph.alignment?.name } catch (_: Exception) { null }
                    val isCenter = alignName == "CENTER"
                    val isRight = alignName == "RIGHT"
                    val isJustify = alignName == "BOTH" || alignName == "JUSTIFY" || alignName == "DISTRIBUTE"
                    val leftIndentPts = (try { paragraph.indentationLeft } catch (_: Exception) { 0 }) / 20f
                    val firstLineExtraPts = (try { paragraph.indentationFirstLine } catch (_: Exception) { 0 }) / 20f
                    val rightIndentPts = (try { paragraph.indentationRight } catch (_: Exception) { 0 }) / 20f
                    val rightEdge = pageBounds.width - marginRight - rightIndentPts
                    val spacingRule = try { paragraph.spacingLineRule?.name } catch (_: Exception) { null }
                    val spacingLineVal = try { paragraph.spacingBetween } catch (_: Exception) { -1.0 }
                    // OOXML units: EXACT/AT_LEAST w:line is twips (1/20pt),
                    // AUTO w:line is 240ths of a line (240 = single).
                    val paraLeading = when {
                        spacingRule == "EXACT" && spacingLineVal > 0 ->
                            (spacingLineVal / 20f).toFloat()
                        spacingRule == "AT_LEAST" && spacingLineVal > 0 ->
                            maxOf(maxRunSize * 1.15f, (spacingLineVal / 20f).toFloat())
                        spacingLineVal > 0 ->
                            (maxRunSize * (spacingLineVal / 240f)).toFloat()
                        else -> maxRunSize * 1.15f
                    }
                    // Gap after the paragraph honors spacing-after (twips);
                    // headings keep a readable minimum.
                    val afterPts = try { paragraph.spacingAfter } catch (_: Exception) { -1 }
                    val paraGap = when {
                        afterPts > 0 -> afterPts / 20f
                        isHeading -> 8f
                        else -> 2f
                    }
                    val beforePts = try { paragraph.spacingBefore } catch (_: Exception) { -1 }
                    if (beforePts > 0 && yPosition < pageBounds.height - marginTop - 0.5f) {
                        yPosition -= beforePts / 20f
                    }
                    // List bullet / number label (hanging indent keeps wrapped
                    // lines aligned with the first line's text)
                    var bulletLabel: String? = null
                    var textStartX = marginLeft + leftIndentPts
                    try {
                        val numId = paragraph.numID
                        if (numId != null) {
                            val fmt = try { paragraph.numFmt } catch (_: Exception) { null } ?: "bullet"
                            bulletLabel = if (fmt.contains("bullet", ignoreCase = true)) {
                                "•"
                            } else {
                                val key = numId.toString()
                                val n = (listCounters[key] ?: 0) + 1
                                listCounters[key] = n
                                "$n."
                            }
                            textStartX = marginLeft + leftIndentPts + 18f
                        }
                    } catch (_: Exception) { bulletLabel = null }

                    class PenWord(
                        val text: String,
                        val font: PDType1Font,
                        val size: Float,
                        val colorHex: String?,
                        val width: Float,
                        val isSpace: Boolean
                    )
                    val lineBuf = mutableListOf<PenWord>()
                    var isFirstLine = true
                    var lineStartX = textStartX + firstLineExtraPts
                    xCursor = lineStartX

                    fun newPage() {
                        contentStream?.close()
                        currentPage = PDPage(pageBounds)
                        pdf.addPage(currentPage)
                        contentStream = PDPageContentStream(pdf, currentPage)
                        yPosition = pageBounds.height - marginTop
                    }

                    fun drawWordAt(text: String, font: PDType1Font, size: Float, colorHex: String?, x: Float, y: Float) {
                        contentStream?.beginText()
                        DocxStyledRunHelper.setRgbOrBlack(contentStream, colorHex)
                        contentStream?.setFont(font, size)
                        contentStream?.newLineAtOffset(x, y)
                        OfficePdfSharedHelpers.safeShowText(contentStream, text, font)
                        contentStream?.endText()
                    }

                    fun emitLine(lastOfPara: Boolean) {
                        // Drop edge whitespace for measuring/drawing
                        var start = 0
                        var end = lineBuf.size
                        while (start < end && lineBuf[start].isSpace) start++
                        while (end > start && lineBuf[end - 1].isSpace) end--
                        if (start >= end) {
                            lineBuf.clear()
                            lineStartX = textStartX
                            xCursor = textStartX
                            isFirstLine = false
                            return
                        }
                        val words = lineBuf.subList(start, end)
                        val lineWidth = words.sumOf { it.width.toDouble() }.toFloat()
                        var x = when {
                            isCenter -> lineStartX + ((rightEdge - lineStartX - lineWidth) / 2f).coerceAtLeast(0f)
                            isRight -> (rightEdge - lineWidth).coerceAtLeast(lineStartX)
                            else -> lineStartX
                        }
                        var extraPerGap = 0f
                        if (isJustify && !lastOfPara) {
                            val gaps = words.count { it.isSpace }
                            if (gaps > 0) {
                                extraPerGap = ((rightEdge - lineStartX - lineWidth) / gaps.toFloat()).coerceAtLeast(0f)
                            }
                        }
                        if (yPosition - paraLeading < marginBottom) {
                            newPage()
                        }
                        if (isFirstLine && bulletLabel != null) {
                            val bFont = words.firstOrNull()?.font ?: PDType1Font.HELVETICA
                            val bSize = words.firstOrNull()?.size ?: paraLeading
                            drawWordAt(bulletLabel!!, bFont, bSize, null, lineStartX - 13f, yPosition)
                        }
                        for (w in words) {
                            if (!w.isSpace) {
                                drawWordAt(w.text, w.font, w.size, w.colorHex, x, yPosition)
                            }
                            x += w.width + if (w.isSpace) extraPerGap else 0f
                        }
                        yPosition -= paraLeading
                        lineBuf.clear()
                        isFirstLine = false
                        lineStartX = textStartX
                        xCursor = textStartX
                    }

                    for (run in paragraph.runs) {
                        // Explicit Word page break inside a run (<w:br w:type="page"/>):
                        // flush the current line and continue on a fresh page.
                        val runHasPageBreak = try {
                            run.ctr?.brList?.any {
                                it.type?.toString()?.equals("page", ignoreCase = true) == true
                            } == true
                        } catch (_: Exception) { false }
                        if (runHasPageBreak) {
                            if (lineBuf.isNotEmpty()) {
                                emitLine(false)
                            }
                            newPage()
                        }
                        // Check for images
                        val pictures = run.embeddedPictures
                        if (pictures.isNotEmpty()) {
                            for (pic in pictures) {
                                try {
                                    val picData = pic.pictureData.data
                                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                                    BitmapFactory.decodeByteArray(picData, 0, picData.size, bounds)
                                    val srcW = bounds.outWidth
                                    val srcH = bounds.outHeight
                                    if (srcW > 0 && srcH > 0) {
                                        var targetWidth = Math.min(printableWidth, srcW.toFloat())
                                        var targetHeight = (targetWidth / srcW.toFloat()) * srcH.toFloat()
                                        // Clamp images taller than one page
                                        val maxImageHeight = pageBounds.height - marginTop - marginBottom
                                        if (targetHeight > maxImageHeight) {
                                            targetWidth = (targetWidth * maxImageHeight / targetHeight)
                                            targetHeight = maxImageHeight
                                        }
                                        // Subsample huge photos at decode time to avoid unbounded full-res allocations
                                        val reqW = (targetWidth * 1.5f).toInt().coerceAtLeast(1)
                                        val reqH = (targetHeight * 1.5f).toInt().coerceAtLeast(1)
                                        var sample = 1
                                        while ((srcW / (sample * 2)) >= reqW && (srcH / (sample * 2)) >= reqH) {
                                            sample *= 2
                                        }
                                        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
                                        val decoded = BitmapFactory.decodeByteArray(picData, 0, picData.size, decodeOpts)
                                        if (decoded != null) {
                                            // Downscale remaining excess to print size before embedding
                                            val bitmap = if (decoded.width > targetWidth * 1.5f) {
                                                val scaled = decoded.scale(
                                                    targetWidth.toInt().coerceAtLeast(1),
                                                    targetHeight.toInt().coerceAtLeast(1)
                                                )
                                                decoded.recycle()
                                                scaled
                                            } else {
                                                decoded
                                            }

                                            try {
                                                if (lineBuf.isNotEmpty()) {
                                                    emitLine(false)
                                                }

                                                if (yPosition - targetHeight < marginBottom) {
                                                    newPage()
                                                }

                                                val pdImage = LosslessFactory.createFromImage(pdf, bitmap)
                                                contentStream?.drawImage(pdImage, marginLeft, yPosition - targetHeight, targetWidth, targetHeight)
                                                yPosition -= targetHeight
                                            } finally {
                                                if (!bitmap.isRecycled) bitmap.recycle()
                                            }
                                        }
                                    }
                                } catch (e: Exception) {
                                    android.util.Log.w("OfficeConverter", "Skipping unreadable embedded DOCX image", e)
                                }
                            }
                        }

                        // Check for text
                        val runText = run.getText(0) ?: ""
                        if (runText.isNotEmpty()) {
                            val fontSizeHalfPoints = run.fontSize
                            // getFontSize() already returns whole points
                            val actualFontSize = if (fontSizeHalfPoints > 0) (fontSizeHalfPoints.toFloat()) else (if (isHeading) fontSizeHeading else fontSizeNormal)
                            // Word single spacing ~= 1.15; 1.2 keeps converter
                            // pagination aligned with the viewer/print layout
                            val leading = actualFontSize * 1.2f
                            val font = when {
                                run.isBold && run.isItalic -> PDType1Font.HELVETICA_BOLD_OBLIQUE
                                run.isBold -> PDType1Font.HELVETICA_BOLD
                                run.isItalic -> PDType1Font.HELVETICA_OBLIQUE
                                else -> PDType1Font.HELVETICA
                            }

                            // Split runText into words and buffer them; lines are
                            // emitted with alignment/justification applied
                            val words = runText.split(Regex("(?<=\\s)|(?=\\s)"))
                            for (word in words) {
                                if (word.isEmpty()) continue
                                val isSpace = word.isBlank()
                                val sanitizedWord = normalizeOfficeText(word)
                                val emitText = if (isSpace) " " else sanitizedWord
                                if (!isSpace && emitText.isEmpty()) continue
                                val wordWidth = OfficePdfSharedHelpers.officeTextWidth(font, emitText, actualFontSize)

                                if (!isSpace && xCursor + wordWidth > rightEdge && lineBuf.any { !it.isSpace }) {
                                    emitLine(false)
                                }
                                lineBuf.add(PenWord(emitText, font, actualFontSize, run.color, wordWidth, isSpace))
                                xCursor += wordWidth
                            }
                        }
                    }

                if (lineBuf.isNotEmpty()) {
                    emitLine(true)
                }
                yPosition -= paraGap
                    // Next paragraph always starts at the left margin (prevents
                    // mid-line continuation that wasted vertical space / pages)
                    xCursor = marginLeft
                }
            }

            contentStream?.close()
            contentStream = null

            OfficePdfSharedHelpers.publishOfficePdf(pdf, pdfFile)

        } finally {
            try {
                contentStream?.close()
            } catch (e: Exception) {
                android.util.Log.w("OfficeConverter", "Failed closing DOCX PDF content stream", e)
            }
            try {
                pdf?.close()
            } catch (e: Exception) {
                android.util.Log.w("OfficeConverter", "Failed closing DOCX PDF document", e)
            }
            try {
                docx?.close()
            } catch (e: Exception) {
                android.util.Log.w("OfficeConverter", "Failed closing XWPFDocument", e)
            }
            try {
                docxStream?.close()
            } catch (e: Exception) {
                android.util.Log.w("OfficeConverter", "Failed closing DOCX input stream", e)
            }
        }
    }

}
