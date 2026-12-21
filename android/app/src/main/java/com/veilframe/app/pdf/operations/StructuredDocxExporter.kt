package com.veilframe.app.pdf.operations

import java.io.OutputStream
import java.math.BigInteger
import kotlin.math.max
import kotlin.math.roundToInt
import org.apache.poi.xwpf.usermodel.ParagraphAlignment
import org.apache.poi.xwpf.usermodel.XWPFDocument
import org.apache.poi.xwpf.usermodel.XWPFParagraph
import org.apache.poi.xwpf.usermodel.XWPFTable
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTcPr
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STBorder
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STLineSpacingRule
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STMerge
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STTblLayoutType
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STTblWidth
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STVerticalJc

/**
 * Pure Apache POI `XWPFDocument` exporter (zero `java.awt.*` dependencies — safe on Android and JVM).
 * Produces editable `.docx` files with headings, paragraphs, list items, and compact fixed-grid
 * bordered tables using content-proportional column widths (`tblGrid` + `gridCol` + `tcW`).
 */
object StructuredDocxExporter {

    private const val PAGE_WIDTH_DXA = 12240L   // US Letter 8.5 in
    private const val PAGE_HEIGHT_DXA = 15840L  // US Letter 11 in
    private const val PAGE_MARGIN_DXA = 720L    // 0.5 in
    private const val USABLE_WIDTH_DXA = PAGE_WIDTH_DXA - (PAGE_MARGIN_DXA * 2L) // 10800 dxa (7.5 in)
    private const val MIN_COL_WIDTH_DXA = 540L  // ~0.375 in
    private const val CHAR_WIDTH_DXA = 115L     // ~9pt Calibri average char advance + comfort slack
    private const val CELL_PADDING_TOTAL_DXA = 240L
    private const val FONT_BODY = "Calibri"
    private val MULTI_SPACE = Regex(" {3,}")

    fun write(document: StructuredDocument, outputStream: OutputStream) {
        XWPFDocument().use { doc ->
            try {
                doc.properties.coreProperties.title = document.sourceTitle
            } catch (_: Exception) {
                // Core properties XML is optional; document body stays valid if omitted.
            }

            // Explicit page geometry so Word/LibreOffice/Google Docs share identical table widths.
            val sectPr = doc.document.body.let { it.sectPr ?: it.addNewSectPr() }
            (sectPr.pgSz ?: sectPr.addNewPgSz()).apply {
                w = BigInteger.valueOf(PAGE_WIDTH_DXA)
                h = BigInteger.valueOf(PAGE_HEIGHT_DXA)
            }
            (sectPr.pgMar ?: sectPr.addNewPgMar()).apply {
                top = BigInteger.valueOf(PAGE_MARGIN_DXA)
                bottom = BigInteger.valueOf(PAGE_MARGIN_DXA)
                left = BigInteger.valueOf(PAGE_MARGIN_DXA)
                right = BigInteger.valueOf(PAGE_MARGIN_DXA)
            }

            if (document.pages.isEmpty()) {
                val p = doc.createParagraph()
                p.createRun().apply {
                    fontFamily = FONT_BODY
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
                meta.spacingBefore = 0
                meta.spacingAfter = 80
                meta.createRun().apply {
                    fontFamily = FONT_BODY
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
                    p.spacingBefore = 0
                    p.spacingAfter = 60
                    p.createRun().apply {
                        fontFamily = FONT_BODY
                        fontSize = 10
                        setText(page.rawText.replace("\r\n", "\n").replace('\r', '\n'))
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
                        fontFamily = FONT_BODY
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
                    fontFamily = FONT_BODY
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
                    fontFamily = FONT_BODY
                    isBold = true
                    fontSize = 15
                    color = "1E293B"
                    setText(block.text)
                }
            }
            StructuredBlockKind.SUBHEADING -> {
                p.spacingBefore = 120
                p.spacingAfter = 60
                p.alignment = ParagraphAlignment.LEFT
                p.createRun().apply {
                    fontFamily = FONT_BODY
                    isBold = true
                    fontSize = 12
                    color = "334155"
                    setText(block.text)
                }
            }
            StructuredBlockKind.LIST_ITEM -> {
                p.indentationLeft = 360
                p.spacingBefore = 0
                p.spacingAfter = 40
                p.alignment = ParagraphAlignment.LEFT
                p.createRun().apply {
                    fontFamily = FONT_BODY
                    fontSize = 10
                    setText("• ${block.text}")
                }
            }
            StructuredBlockKind.PARAGRAPH -> {
                p.spacingBefore = 0
                p.spacingAfter = 60
                p.alignment = ParagraphAlignment.LEFT
                p.createRun().apply {
                    fontFamily = FONT_BODY
                    fontSize = 10
                    color = "0F172A"
                    setText(block.text)
                }
            }
        }
    }

    private fun computeColumnWidthsDxa(rows: List<List<String>>, colCount: Int): LongArray {
        val maxChars = IntArray(colCount) { 4 }
        for (row in rows) {
            for (cIdx in 0 until colCount) {
                val raw = row.getOrNull(cIdx).orEmpty().replace("\r\n", "\n").replace('\r', '\n')
                val longest = raw.split('\n').maxOfOrNull { line ->
                    MULTI_SPACE.replace(line.trim(), " ").length
                } ?: 0
                if (longest > maxChars[cIdx]) maxChars[cIdx] = longest
            }
        }

        val preferred = LongArray(colCount) { c ->
            (maxChars[c].coerceIn(4, 48).toLong() * CHAR_WIDTH_DXA + CELL_PADDING_TOTAL_DXA)
                .coerceAtLeast(MIN_COL_WIDTH_DXA)
        }
        val totalPreferred = preferred.sum()
        if (totalPreferred <= USABLE_WIDTH_DXA) {
            // Keep compact tables tight to their real content instead of stretching columns apart.
            return preferred
        }

        // Fit proportionally into USABLE_WIDTH_DXA using sqrt damping so long prose cells stay readable
        // without crushing short ID/number columns.
        val weights = DoubleArray(colCount) { c -> kotlin.math.sqrt(preferred[c].toDouble()) }
        val weightSum = weights.sum().coerceAtLeast(1.0)
        val widths = LongArray(colCount) { c ->
            ((weights[c] / weightSum) * USABLE_WIDTH_DXA).roundToInt().toLong()
                .coerceAtLeast(MIN_COL_WIDTH_DXA)
        }
        // Correct rounding drift on the widest column so tblGrid sums accurately to USABLE_WIDTH_DXA.
        val drift = USABLE_WIDTH_DXA - widths.sum()
        if (drift != 0L) {
            var widest = 0
            for (c in 1 until colCount) if (widths[c] > widths[widest]) widest = c
            widths[widest] = (widths[widest] + drift).coerceAtLeast(MIN_COL_WIDTH_DXA)
        }
        return widths
    }

    private fun appendTable(doc: XWPFDocument, structured: StructuredTable) {
        val rows = structured.rows
        val colCount = structured.columnCount
        if (rows.isEmpty() || colCount <= 0) return

        val colWidths = computeColumnWidthsDxa(rows, colCount)
        val totalTableWidthDxa = colWidths.sum()

        // Resolve non-overlapping 2D occupancy metadata for merged spans so multi-row + multi-col
        // merges never shift cell indices on later rows.
        val originGrid = Array(rows.size) { arrayOfNulls<Pair<Int, Int>>(colCount) } // rowSpan to colSpan
        val coveredBy = Array(rows.size) { arrayOfNulls<Pair<Int, Int>>(colCount) }   // origin row to col
        for (span in structured.spans) {
            val rStart = span.row.coerceIn(0, rows.lastIndex)
            val rEnd = (span.row + span.rowSpan - 1).coerceIn(rStart, rows.lastIndex)
            val cStart = span.col.coerceIn(0, colCount - 1)
            val cEnd = (span.col + span.colSpan - 1).coerceIn(cStart, colCount - 1)
            if (coveredBy[rStart][cStart] != null) continue
            var conflict = false
            for (r in rStart..rEnd) {
                for (c in cStart..cEnd) {
                    if (r == rStart && c == cStart) continue
                    if (coveredBy[r][c] != null || originGrid[r][c] != null) {
                        conflict = true
                        break
                    }
                }
                if (conflict) break
            }
            if (conflict) continue
            val rs = rEnd - rStart + 1
            val cs = cEnd - cStart + 1
            if (rs > 1 || cs > 1) {
                originGrid[rStart][cStart] = rs to cs
                for (r in rStart..rEnd) {
                    for (c in cStart..cEnd) {
                        if (r != rStart || c != cStart) coveredBy[r][c] = rStart to cStart
                    }
                }
            }
        }

        val table: XWPFTable = doc.createTable(rows.size, colCount)
        val ctTbl = table.ctTbl
        val tblPr = ctTbl.tblPr ?: ctTbl.addNewTblPr()
        (tblPr.tblW ?: tblPr.addNewTblW()).apply {
            type = STTblWidth.DXA
            w = BigInteger.valueOf(totalTableWidthDxa)
        }
        (tblPr.tblLayout ?: tblPr.addNewTblLayout()).apply {
            type = STTblLayoutType.FIXED
        }

        // Explicit <w:tblGrid><w:gridCol/></w:tblGrid> matching computed DXA column widths.
        val tblGrid = ctTbl.tblGrid ?: ctTbl.addNewTblGrid()
        while (tblGrid.sizeOfGridColArray() > 0) tblGrid.removeGridCol(0)
        for (w in colWidths) {
            tblGrid.addNewGridCol().w = BigInteger.valueOf(w)
        }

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
        (margins.top ?: margins.addNewTop()).apply { type = STTblWidth.DXA; w = BigInteger.valueOf(50L) }
        (margins.bottom ?: margins.addNewBottom()).apply { type = STTblWidth.DXA; w = BigInteger.valueOf(50L) }
        (margins.left ?: margins.addNewLeft()).apply { type = STTblWidth.DXA; w = BigInteger.valueOf(80L) }
        (margins.right ?: margins.addNewRight()).apply { type = STTblWidth.DXA; w = BigInteger.valueOf(80L) }

        for (rIdx in rows.indices) {
            val rowValues = rows[rIdx]
            val xwpfRow = table.getRow(rIdx)
            val isHeader = structured.hasHeaderRow && rIdx == 0
            if (isHeader) xwpfRow.setRepeatHeader(true)

            val ctTr = xwpfRow.ctRow
            // Rebuild row cells deterministically so horizontal merges keep exact grid alignment.
            for (cIdx in 0 until colCount) {
                val origSpan = originGrid[rIdx][cIdx]
                val cover = coveredBy[rIdx][cIdx]
                val cell = xwpfRow.getCell(cIdx) ?: continue
                val tcPr: CTTcPr = cell.ctTc.let { it.tcPr ?: it.addNewTcPr() }

                val spanCols = when {
                    origSpan != null -> origSpan.second
                    cover != null -> originGrid[cover.first][cover.second]?.second ?: 1
                    else -> 1
                }
                val isHorizContinuation = cover != null && cover.first == rIdx && cover.second < cIdx
                val isVertContinuation = cover != null && cover.first < rIdx && cover.second == cIdx
                val isSubContinuation = cover != null && cover.first < rIdx && cover.second < cIdx
                if (isHorizContinuation || isSubContinuation) continue

                val cellWidth = (cIdx until (cIdx + spanCols).coerceAtMost(colCount)).sumOf { colWidths[it] }
                (tcPr.tcW ?: tcPr.addNewTcW()).apply {
                    type = STTblWidth.DXA
                    w = BigInteger.valueOf(cellWidth)
                }
                (tcPr.vAlign ?: tcPr.addNewVAlign()).`val` =
                    if (isHeader) STVerticalJc.CENTER else STVerticalJc.TOP
                if (isHeader) cell.color = "E2E8F0"

                if (spanCols > 1) {
                    (tcPr.gridSpan ?: tcPr.addNewGridSpan()).`val` = BigInteger.valueOf(spanCols.toLong())
                }
                if (origSpan != null && origSpan.first > 1) {
                    (tcPr.vMerge ?: tcPr.addNewVMerge()).`val` = STMerge.RESTART
                } else if (isVertContinuation) {
                    (tcPr.vMerge ?: tcPr.addNewVMerge()).`val` = STMerge.CONTINUE
                    val emptyP = cell.paragraphs.firstOrNull() ?: cell.addParagraph()
                    compactCellParagraph(emptyP, ParagraphAlignment.LEFT)
                    continue
                }

                val rawText = rowValues.getOrNull(cIdx).orEmpty().replace("\r\n", "\n").replace('\r', '\n')
                val numeric = !isHeader && StructuredDocumentLayout.parseCleanExcelNumber(rawText.trim()) != null
                val align = if (numeric) ParagraphAlignment.RIGHT else ParagraphAlignment.LEFT
                val lines = rawText.split('\n')

                // Emit one compact <w:p> per line (never <w:br/>) so viewers cannot justify-stretch lines.
                lines.forEachIndexed { lIdx, rawLine ->
                    val p = if (lIdx == 0) {
                        cell.paragraphs.firstOrNull() ?: cell.addParagraph()
                    } else {
                        cell.addParagraph()
                    }
                    compactCellParagraph(p, align)
                    val normalizedLine = MULTI_SPACE.replace(rawLine.trim(), " ")
                    val tabParts = normalizedLine.split('\t')
                    tabParts.forEachIndexed { tIdx, segment ->
                        val run = p.createRun()
                        if (tIdx > 0) run.addTab()
                        run.fontFamily = FONT_BODY
                        run.fontSize = 9
                        run.isBold = isHeader
                        run.color = "0F172A"
                        run.setText(segment)
                    }
                }
            }

            // Drop horizontally covered <w:tc> elements in descending index order for this row only.
            for (cIdx in colCount - 1 downTo 0) {
                val cover = coveredBy[rIdx][cIdx]
                if (cover != null && cover.second < cIdx && cIdx < ctTr.sizeOfTcArray()) {
                    ctTr.removeTc(cIdx)
                }
            }
        }

        // Small breathing space after table
        doc.createParagraph().apply {
            spacingBefore = 0
            spacingAfter = 80
        }
    }

    private fun compactCellParagraph(p: XWPFParagraph, align: ParagraphAlignment) {
        p.alignment = align
        p.spacingBefore = 0
        p.spacingAfter = 0
        val pPr = p.ctp.let { it.pPr ?: it.addNewPPr() }
        (pPr.spacing ?: pPr.addNewSpacing()).apply {
            before = BigInteger.ZERO
            after = BigInteger.ZERO
            line = BigInteger.valueOf(240L) // Single 1.0x line spacing
            lineRule = STLineSpacingRule.AUTO
        }
    }
}
