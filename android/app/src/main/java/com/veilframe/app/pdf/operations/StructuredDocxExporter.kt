package com.veilframe.app.pdf.operations

import java.io.OutputStream
import java.math.BigInteger
import org.apache.poi.xwpf.usermodel.ParagraphAlignment
import org.apache.poi.xwpf.usermodel.XWPFDocument
import org.apache.poi.xwpf.usermodel.XWPFTable
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STBorder
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STTblWidth

/**
 * Pure Apache POI `XWPFDocument` exporter (zero `java.awt.*` dependencies — safe on Android and JVM).
 * Produces editable `.docx` files with headings, paragraphs, list items, and native bordered tables.
 */
object StructuredDocxExporter {

    fun write(document: StructuredDocument, outputStream: OutputStream) {
        XWPFDocument().use { doc ->
            try {
                doc.properties.coreProperties.title = document.sourceTitle
            } catch (_: Exception) {
                // Core properties XML is optional; document body stays valid if omitted.
            }

            if (document.pages.isEmpty()) {
                val p = doc.createParagraph()
                p.createRun().apply {
                    isItalic = true
                    setText("No readable content was extracted.")
                }
            }

            document.pages.forEachIndexed { pageIdx, page ->
                if (pageIdx > 0) {
                    val br = doc.createParagraph()
                    br.isPageBreak = true
                }

                // Subtle per-page metadata marker
                val meta = doc.createParagraph()
                meta.spacingAfter = 80
                meta.createRun().apply {
                    fontSize = 8
                    color = "64748B"
                    isItalic = true
                    val srcLabel = when (page.sourceKind) {
                        StructuredSourceKind.NATIVE_PDF_TEXT -> "embedded text"
                        StructuredSourceKind.OCR_PDF_PAGE -> "OCR"
                        StructuredSourceKind.OCR_IMAGE -> "image OCR"
                    }
                    val rot = if (page.rotationAppliedDegrees != 0) " • rotated ${page.rotationAppliedDegrees}°" else ""
                    setText("Page ${page.pageNumber} • $srcLabel$rot")
                }

                // Preserve LayoutNet learned reading order when present (multi-column pages);
                // otherwise interleave blocks and tables vertically by bounding-box top.
                val items: List<Any> = if (page.preserveLayoutOrder && page.blocks.isNotEmpty()) {
                    val ordered = ArrayList<Any>(page.blocks.size + page.tables.size)
                    val remainingTables = page.tables.toMutableList()
                    for (blk in page.blocks) {
                        val bTop = blk.bbox?.top
                        if (bTop != null) {
                            val before = remainingTables.filter { (it.bbox?.top ?: Int.MAX_VALUE) < bTop }
                            ordered.addAll(before)
                            remainingTables.removeAll(before.toSet())
                        }
                        ordered += blk
                    }
                    ordered.addAll(remainingTables)
                    ordered
                } else {
                    val paired = mutableListOf<Pair<Int, Any>>()
                    page.blocks.forEach { paired += (it.bbox?.top ?: Int.MAX_VALUE / 2) to it }
                    page.tables.forEach { paired += (it.bbox?.top ?: (Int.MAX_VALUE / 2 + 1)) to it }
                    paired.sortBy { it.first }
                    paired.map { it.second }
                }

                if (items.isEmpty() && page.rawText.isNotBlank()) {
                    val p = doc.createParagraph()
                    p.createRun().apply {
                        fontSize = 11
                        setText(page.rawText)
                    }
                } else {
                    for (item in items) {
                        when (item) {
                            is StructuredBlock -> appendBlock(doc, item)
                            is StructuredTable -> appendTable(doc, item)
                        }
                    }
                }

                if (page.warnings.isNotEmpty()) {
                    val warnP = doc.createParagraph()
                    warnP.spacingBefore = 100
                    warnP.createRun().apply {
                        fontSize = 8
                        color = "92400E"
                        isItalic = true
                        setText("Note: ${page.warnings.joinToString("; ")}")
                    }
                }
            }

            if (document.warnings.isNotEmpty()) {
                val footer = doc.createParagraph()
                footer.spacingBefore = 160
                footer.createRun().apply {
                    fontSize = 8
                    color = "64748B"
                    isItalic = true
                    setText(document.warnings.joinToString(" • "))
                }
            }

            doc.write(outputStream)
            outputStream.flush()
        }
    }

    private fun appendBlock(doc: XWPFDocument, block: StructuredBlock) {
        val p = doc.createParagraph()
        when (block.kind) {
            StructuredBlockKind.HEADING -> {
                p.spacingBefore = 160
                p.spacingAfter = 80
                p.alignment = ParagraphAlignment.LEFT
                p.createRun().apply {
                    isBold = true
                    fontSize = 15
                    color = "1E293B"
                    setText(block.text)
                }
            }
            StructuredBlockKind.SUBHEADING -> {
                p.spacingBefore = 120
                p.spacingAfter = 60
                p.createRun().apply {
                    isBold = true
                    fontSize = 12
                    color = "334155"
                    setText(block.text)
                }
            }
            StructuredBlockKind.LIST_ITEM -> {
                p.indentationLeft = 360
                p.spacingAfter = 40
                p.createRun().apply {
                    fontSize = 11
                    setText("• ${block.text}")
                }
            }
            StructuredBlockKind.PARAGRAPH -> {
                p.spacingAfter = 60
                p.createRun().apply {
                    fontSize = 11
                    color = "0F172A"
                    setText(block.text)
                }
            }
        }
    }

    private fun appendTable(doc: XWPFDocument, structured: StructuredTable) {
        val rows = structured.rows
        val colCount = structured.columnCount
        if (rows.isEmpty() || colCount <= 0) return

        val table: XWPFTable = doc.createTable(rows.size, colCount)
        val tblPr = table.ctTbl.tblPr ?: table.ctTbl.addNewTblPr()
        val tblW = tblPr.tblW ?: tblPr.addNewTblW()
        tblW.type = STTblWidth.PCT
        tblW.w = BigInteger.valueOf(5000L) // 100% width

        val borders = tblPr.tblBorders ?: tblPr.addNewTblBorders()
        listOf(
            borders.top ?: borders.addNewTop(),
            borders.bottom ?: borders.addNewBottom(),
            borders.left ?: borders.addNewLeft(),
            borders.right ?: borders.addNewRight(),
            borders.insideH ?: borders.addNewInsideH(),
            borders.insideV ?: borders.addNewInsideV(),
        ).forEach { b ->
            b.`val` = STBorder.SINGLE
            b.sz = BigInteger.valueOf(4L)
            b.space = BigInteger.ZERO
            b.color = "94A3B8"
        }

        val margins = tblPr.tblCellMar ?: tblPr.addNewTblCellMar()
        (margins.top ?: margins.addNewTop()).apply { type = STTblWidth.DXA; w = BigInteger.valueOf(60L) }
        (margins.bottom ?: margins.addNewBottom()).apply { type = STTblWidth.DXA; w = BigInteger.valueOf(60L) }
        (margins.left ?: margins.addNewLeft()).apply { type = STTblWidth.DXA; w = BigInteger.valueOf(90L) }
        (margins.right ?: margins.addNewRight()).apply { type = STTblWidth.DXA; w = BigInteger.valueOf(90L) }

        rows.forEachIndexed { rIdx, rowValues ->
            val xwpfRow = table.getRow(rIdx)
            val isHeader = structured.hasHeaderRow && rIdx == 0
            if (isHeader) {
                xwpfRow.setRepeatHeader(true)
            }
            for (cIdx in 0 until colCount) {
                val cell = xwpfRow.getCell(cIdx)
                if (isHeader) {
                    cell.color = "E2E8F0"
                }
                val p = cell.paragraphs.firstOrNull() ?: cell.addParagraph()
                p.spacingAfter = 0
                val text = rowValues.getOrNull(cIdx).orEmpty()
                val lines = text.split('\n')
                lines.forEachIndexed { lIdx, line ->
                    val run = p.createRun()
                    if (lIdx > 0) run.addBreak()
                    run.fontSize = 9
                    run.isBold = isHeader
                    run.color = "0F172A"
                    run.setText(line)
                }
            }
        }

        // Apply row/col merged spans (`gridSpan` and `vMerge`) using OOXML CT elements.
        // Sort by descending col so cell removals never shift earlier indices on the same row.
        val orderedSpans = structured.spans.sortedWith(compareBy<StructuredTableCellSpan> { it.row }.thenByDescending { it.col })
        for (span in orderedSpans) {
            val rStart = span.row.coerceIn(0, rows.lastIndex)
            val rEnd = (span.row + span.rowSpan - 1).coerceIn(rStart, rows.lastIndex)
            val cStart = span.col.coerceIn(0, colCount - 1)
            val cEnd = (span.col + span.colSpan - 1).coerceIn(cStart, colCount - 1)
            if (span.rowSpan > 1 && rEnd > rStart) {
                val topTcPr = table.getRow(rStart).getCell(cStart)?.ctTc?.let { it.tcPr ?: it.addNewTcPr() }
                if (topTcPr != null) {
                    (topTcPr.vMerge ?: topTcPr.addNewVMerge()).`val` =
                        org.openxmlformats.schemas.wordprocessingml.x2006.main.STMerge.RESTART
                }
                for (r in rStart + 1..rEnd) {
                    val contCell = table.getRow(r).getCell(cStart) ?: continue
                    val contTcPr = contCell.ctTc.let { it.tcPr ?: it.addNewTcPr() }
                    (contTcPr.vMerge ?: contTcPr.addNewVMerge()).`val` =
                        org.openxmlformats.schemas.wordprocessingml.x2006.main.STMerge.CONTINUE
                }
            }
            if (span.colSpan > 1 && cEnd > cStart) {
                for (r in rStart..rEnd) {
                    val row = table.getRow(r)
                    val firstTcPr = row.getCell(cStart)?.ctTc?.let { it.tcPr ?: it.addNewTcPr() } ?: continue
                    (firstTcPr.gridSpan ?: firstTcPr.addNewGridSpan()).`val` =
                        BigInteger.valueOf((cEnd - cStart + 1).toLong())
                    for (c in cEnd downTo cStart + 1) {
                        if (c < row.tableCells.size) row.removeCell(c)
                    }
                }
            }
        }

        // Small breathing space after table
        doc.createParagraph().spacingAfter = 80
    }
}
