package com.veilframe.app.pdf.operations

import java.io.OutputStream
import kotlin.math.max
import org.apache.poi.ss.usermodel.BorderStyle
import org.apache.poi.ss.usermodel.FillPatternType
import org.apache.poi.ss.usermodel.HorizontalAlignment
import org.apache.poi.ss.usermodel.IndexedColors
import org.apache.poi.ss.usermodel.VerticalAlignment
import org.apache.poi.xssf.usermodel.XSSFColor
import org.apache.poi.xssf.usermodel.XSSFWorkbook

/**
 * Pure Apache POI `XSSFWorkbook` exporter (zero `java.awt.*` / zero `autoSizeColumn` calls).
 * Creates one styled worksheet per detected table, an `Extracted_Text` sheet for non-table content
 * (or fallback when no tables exist), and a compact `Document_Info` sheet.
 */
object StructuredXlsxExporter {

    fun write(document: StructuredDocument, outputStream: OutputStream) {
        XSSFWorkbook().use { workbook ->
            val usedSheetNames = HashSet<String>()

            val headerFont = workbook.createFont().apply {
                bold = true
                fontHeightInPoints = 10
                color = IndexedColors.BLACK.index
            }
            val bodyFont = workbook.createFont().apply {
                fontHeightInPoints = 10
                color = IndexedColors.BLACK.index
            }
            val headerStyle = workbook.createCellStyle().apply {
                setFont(headerFont)
                setFillForegroundColor(
                    XSSFColor(byteArrayOf(0xE2.toByte(), 0xE8.toByte(), 0xF0.toByte()), null)
                )
                fillPattern = FillPatternType.SOLID_FOREGROUND
                alignment = HorizontalAlignment.LEFT
                verticalAlignment = VerticalAlignment.CENTER
                wrapText = true
                borderTop = BorderStyle.THIN
                borderBottom = BorderStyle.THIN
                borderLeft = BorderStyle.THIN
                borderRight = BorderStyle.THIN
            }
            val bodyStyle = workbook.createCellStyle().apply {
                setFont(bodyFont)
                alignment = HorizontalAlignment.LEFT
                verticalAlignment = VerticalAlignment.TOP
                wrapText = true
                borderTop = BorderStyle.THIN
                borderBottom = BorderStyle.THIN
                borderLeft = BorderStyle.THIN
                borderRight = BorderStyle.THIN
            }
            val numStyle = workbook.createCellStyle().apply {
                cloneStyleFrom(bodyStyle)
                alignment = HorizontalAlignment.RIGHT
            }

            // 1. One dedicated sheet per detected table
            val tableCountsByPage = HashMap<Int, Int>()
            for (table in document.allTables) {
                if (table.rows.isEmpty() || table.columnCount <= 0) continue
                val idx = (tableCountsByPage[table.pageNumber] ?: 0) + 1
                tableCountsByPage[table.pageNumber] = idx
                val sheetName = StructuredDocumentLayout.sanitizeExcelSheetName(
                    "P${table.pageNumber}_Table$idx",
                    usedSheetNames,
                )
                val sheet = workbook.createSheet(sheetName)
                val colMaxChars = IntArray(table.columnCount) { 8 }

                table.rows.forEachIndexed { rIdx, rowValues ->
                    val row = sheet.createRow(rIdx)
                    val isHeader = table.hasHeaderRow && rIdx == 0
                    var maxLines = 1
                    for (cIdx in 0 until table.columnCount) {
                        val raw = rowValues.getOrNull(cIdx).orEmpty()
                        val cell = row.createCell(cIdx)
                        if (isHeader) {
                            cell.setCellValue(raw)
                            cell.cellStyle = headerStyle
                        } else {
                            val num = StructuredDocumentLayout.parseCleanExcelNumber(raw)
                            if (num != null) {
                                cell.setCellValue(num)
                                cell.cellStyle = numStyle
                            } else {
                                cell.setCellValue(raw)
                                cell.cellStyle = bodyStyle
                            }
                        }
                        val lines = raw.split('\n')
                        maxLines = max(maxLines, lines.size)
                        val longest = lines.maxOfOrNull { it.length } ?: 0
                        if (longest > colMaxChars[cIdx]) colMaxChars[cIdx] = longest
                    }
                    if (isHeader) {
                        row.heightInPoints = (18f + (maxLines - 1) * 14f).coerceAtMost(96f)
                    } else if (maxLines > 1) {
                        row.heightInPoints = (15f + (maxLines - 1) * 13.5f).coerceAtMost(180f)
                    }
                }

                // Android-safe explicit widths (never invoke AWT-backed autoSizeColumn)
                for (cIdx in 0 until table.columnCount) {
                    val widthChars = colMaxChars[cIdx].coerceIn(10, 56) + 3
                    sheet.setColumnWidth(cIdx, widthChars * 256)
                }
                if (table.hasHeaderRow) {
                    sheet.createFreezePane(0, 1)
                }
                for (span in table.spans) {
                    if (span.rowSpan > 1 || span.colSpan > 1) {
                        val rEnd = (span.row + span.rowSpan - 1).coerceAtMost(table.rows.lastIndex)
                        val cEnd = (span.col + span.colSpan - 1).coerceAtMost(table.columnCount - 1)
                        if (rEnd > span.row || cEnd > span.col) {
                            sheet.addMergedRegion(
                                org.apache.poi.ss.util.CellRangeAddress(span.row, rEnd, span.col, cEnd),
                            )
                        }
                    }
                }
            }

            // 2. Extracted text sheet (always present if non-table blocks exist or no tables were found)
            val hasTextRows = document.pages.any { it.blocks.isNotEmpty() || it.rawText.isNotBlank() }
            if (hasTextRows || document.allTables.isEmpty()) {
                val textSheetName = StructuredDocumentLayout.sanitizeExcelSheetName("Extracted_Text", usedSheetNames)
                val sheet = workbook.createSheet(textSheetName)
                val headers = listOf("Page", "Type", "Text", "RotationDeg", "Source")
                val headerRow = sheet.createRow(0)
                headers.forEachIndexed { idx, h ->
                    headerRow.createCell(idx).apply {
                        setCellValue(h)
                        cellStyle = headerStyle
                    }
                }
                var rIdx = 1
                var maxTextLen = 20
                for (page in document.pages) {
                    val srcLabel = when (page.sourceKind) {
                        StructuredSourceKind.NATIVE_PDF_TEXT -> "native_pdf"
                        StructuredSourceKind.OCR_PDF_PAGE -> "ocr_pdf"
                        StructuredSourceKind.OCR_IMAGE -> "ocr_image"
                    }
                    if (page.tables.isNotEmpty()) {
                        page.tables.forEachIndexed { tIdx, table ->
                            val row = sheet.createRow(rIdx++)
                            val note = "[Table P${page.pageNumber}_Table${tIdx + 1}: ${table.rowCount}x${table.columnCount}]"
                            row.createCell(0).apply { setCellValue(page.pageNumber.toDouble()); cellStyle = numStyle }
                            row.createCell(1).apply { setCellValue("TABLE_REF"); cellStyle = bodyStyle }
                            row.createCell(2).apply { setCellValue(note); cellStyle = bodyStyle }
                            row.createCell(3).apply { setCellValue(page.rotationAppliedDegrees.toDouble()); cellStyle = numStyle }
                            row.createCell(4).apply { setCellValue(srcLabel); cellStyle = bodyStyle }
                            if (note.length > maxTextLen) maxTextLen = note.length
                        }
                    }
                    if (page.blocks.isNotEmpty()) {
                        for (block in page.blocks) {
                            val row = sheet.createRow(rIdx++)
                            row.createCell(0).apply { setCellValue(page.pageNumber.toDouble()); cellStyle = numStyle }
                            row.createCell(1).apply { setCellValue(block.kind.name); cellStyle = bodyStyle }
                            row.createCell(2).apply { setCellValue(block.text); cellStyle = bodyStyle }
                            row.createCell(3).apply { setCellValue(page.rotationAppliedDegrees.toDouble()); cellStyle = numStyle }
                            row.createCell(4).apply { setCellValue(srcLabel); cellStyle = bodyStyle }
                            if (block.text.length > maxTextLen) maxTextLen = block.text.length
                        }
                    } else if (page.rawText.isNotBlank() && page.tables.isEmpty()) {
                        for (line in page.rawText.lines().filter { it.isNotBlank() }) {
                            val row = sheet.createRow(rIdx++)
                            row.createCell(0).apply { setCellValue(page.pageNumber.toDouble()); cellStyle = numStyle }
                            row.createCell(1).apply { setCellValue("LINE"); cellStyle = bodyStyle }
                            row.createCell(2).apply { setCellValue(line.trim()); cellStyle = bodyStyle }
                            row.createCell(3).apply { setCellValue(page.rotationAppliedDegrees.toDouble()); cellStyle = numStyle }
                            row.createCell(4).apply { setCellValue(srcLabel); cellStyle = bodyStyle }
                            if (line.length > maxTextLen) maxTextLen = line.length
                        }
                    }
                }
                sheet.setColumnWidth(0, 8 * 256)
                sheet.setColumnWidth(1, 14 * 256)
                sheet.setColumnWidth(2, (maxTextLen.coerceIn(28, 72) + 3) * 256)
                sheet.setColumnWidth(3, 14 * 256)
                sheet.setColumnWidth(4, 14 * 256)
                sheet.createFreezePane(0, 1)
            }

            // 3. Compact Document_Info sheet
            val infoSheet = workbook.createSheet(
                StructuredDocumentLayout.sanitizeExcelSheetName("Document_Info", usedSheetNames)
            )
            val infoRows = mutableListOf(
                "Field" to "Value",
                "Source" to document.sourceTitle,
                "Pages Processed" to document.pages.size.toString(),
                "Tables Detected" to document.allTables.size.toString(),
                "Words Extracted" to document.wordCount.toString(),
            )
            val rotatedPages = document.pages.filter { it.rotationAppliedDegrees != 0 }
            if (rotatedPages.isNotEmpty()) {
                infoRows += "Auto-Rotated Pages" to rotatedPages.joinToString(", ") {
                    "P${it.pageNumber}=${it.rotationAppliedDegrees}deg"
                }
            }
            val noteLines = ArrayList<String>()
            noteLines.addAll(document.warnings)
            for (p in document.pages) {
                for (w in p.structuredWarnings) {
                    if (w.severity != com.veilframe.app.ocr.OcrWarningSeverity.INFO) {
                        noteLines += "P${p.pageNumber} [${w.code.name}]: ${w.message}"
                    }
                }
            }
            if (noteLines.isNotEmpty()) {
                infoRows += "Notes" to noteLines.distinct().joinToString(" | ")
            }
            infoRows.forEachIndexed { rIdx, (k, v) ->
                val row = infoSheet.createRow(rIdx)
                val style = if (rIdx == 0) headerStyle else bodyStyle
                row.createCell(0).apply { setCellValue(k); cellStyle = style }
                row.createCell(1).apply { setCellValue(v); cellStyle = style }
            }
            infoSheet.setColumnWidth(0, 22 * 256)
            infoSheet.setColumnWidth(1, 64 * 256)
            infoSheet.createFreezePane(0, 1)

            workbook.write(outputStream)
            outputStream.flush()
        }
    }
}
