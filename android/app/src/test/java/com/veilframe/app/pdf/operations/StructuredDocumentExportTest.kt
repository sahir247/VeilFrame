package com.veilframe.app.pdf.operations

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.apache.poi.ss.usermodel.CellType
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.apache.poi.xwpf.usermodel.XWPFDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StructuredDocumentExportTest {

    @Test
    fun parsePageRange_handlesValidAndInvalidInputs() {
        assertEquals(0..29, StructuredDocumentLayout.parsePageRange("", 30).getOrThrow())
        assertEquals(0..29, StructuredDocumentLayout.parsePageRange("all", 30).getOrThrow())
        assertEquals(0..0, StructuredDocumentLayout.parsePageRange("1", 30).getOrThrow())
        assertEquals(9..14, StructuredDocumentLayout.parsePageRange("10 - 15", 30).getOrThrow())
        assertTrue(StructuredDocumentLayout.parsePageRange("0", 30).isFailure)
        assertTrue(StructuredDocumentLayout.parsePageRange("5-3", 30).isFailure)
        assertTrue(StructuredDocumentLayout.parsePageRange("31", 30).isFailure)
        assertTrue(StructuredDocumentLayout.parsePageRange("abc", 30).isFailure)
    }

    @Test
    fun detectDominantQuadrantCorrection_detectsRotatedPagesAndIgnoresStrayLabel() {
        val upright = listOf(
            StructuredLineSample("JIS College of Engineering", 100f, 100f, 400f, 102f),
            StructuredLineSample("Department of CST", 120f, 130f, 380f, 130f),
        )
        assertEquals(0, StructuredDocumentLayout.detectDominantQuadrantCorrection(upright))

        // Text running downward (page rotated 90 CW like IMG_20261105_181501.pdf page 11) -> rotate 270 CW
        val sidewaysRight = listOf(
            StructuredLineSample("JIS COLLEGE OF ENGINEERING", 750f, 100f, 750f, 460f),
            StructuredLineSample("public static void main", 620f, 100f, 620f, 420f),
            StructuredLineSample("System.out.println", 580f, 100f, 580f, 360f),
        )
        assertEquals(270, StructuredDocumentLayout.detectDominantQuadrantCorrection(sidewaysRight))

        // Text running upward -> rotate 90 CW
        val sidewaysLeft = listOf(
            StructuredLineSample("Header Line One", 100f, 500f, 100f, 150f),
            StructuredLineSample("Body Line Two", 140f, 500f, 140f, 180f),
        )
        assertEquals(90, StructuredDocumentLayout.detectDominantQuadrantCorrection(sidewaysLeft))

        // Upside down -> rotate 180
        val upsideDown = listOf(
            StructuredLineSample("Hello World Header", 500f, 400f, 120f, 400f),
            StructuredLineSample("Second line content", 480f, 360f, 140f, 360f),
        )
        assertEquals(180, StructuredDocumentLayout.detectDominantQuadrantCorrection(upsideDown))

        // One short vertical margin note must NOT rotate a normal upright page
        val mostlyUpright = upright + listOf(
            StructuredLineSample("NOTE", 20f, 100f, 20f, 160f),
        )
        assertEquals(0, StructuredDocumentLayout.detectDominantQuadrantCorrection(mostlyUpright))
    }

    @Test
    fun clusterLinePeaks_mergesThickRulesAndSeparatesRows() {
        val proj = IntArray(100)
        proj[10] = 200; proj[11] = 250; proj[12] = 190
        proj[45] = 210; proj[46] = 240
        proj[80] = 230
        val peaks = StructuredDocumentLayout.clusterLinePeaks(proj, threshold = 100, minGapPx = 10)
        assertEquals(3, peaks.size)
        assertEquals(11, peaks[0])
        assertTrue(peaks[1] in 45..46)
        assertEquals(80, peaks[2])
    }

    @Test
    fun mapWordsToRuledGrid_assignsExactCellsAndKeepsEmptyMarksColumn() {
        val grid = RuledTableGrid(
            colEdges = listOf(100, 200, 500, 620, 720),
            rowEdges = listOf(100, 140, 180, 220),
            bbox = OcrBoundingBox(100, 100, 720, 220),
        )
        val words = listOf(
            OcrWord("SL", OcrBoundingBox(110, 110, 140, 130), 0.99f),
            OcrWord("NO", OcrBoundingBox(145, 110, 180, 130), 0.99f),
            OcrWord("Name", OcrBoundingBox(220, 110, 290, 130), 0.99f),
            OcrWord("Date", OcrBoundingBox(515, 110, 580, 130), 0.99f),
            OcrWord("Marks", OcrBoundingBox(635, 110, 705, 130), 0.99f),
            OcrWord("01", OcrBoundingBox(125, 150, 155, 170), 0.95f),
            OcrWord("Object", OcrBoundingBox(215, 146, 290, 160), 0.92f),
            OcrWord("Program", OcrBoundingBox(215, 162, 310, 176), 0.90f),
            OcrWord("10/08/26", OcrBoundingBox(515, 150, 600, 170), 0.93f),
            OcrWord("02", OcrBoundingBox(125, 190, 155, 210), 0.95f),
            OcrWord("Constructor", OcrBoundingBox(215, 190, 340, 210), 0.91f),
            OcrWord("17/08/26", OcrBoundingBox(515, 190, 600, 210), 0.94f),
        )
        val table = TableGridExtractor.mapWordsToRuledGrid(grid, words, pageNumber = 1)
        assertEquals(3, table.rowCount)
        assertEquals(4, table.columnCount)
        assertEquals(listOf("SL NO", "Name", "Date", "Marks"), table.rows[0])
        assertEquals("01", table.rows[1][0])
        assertEquals("Object\nProgram", table.rows[1][1])
        assertEquals("10/08/26", table.rows[1][2])
        assertEquals("", table.rows[1][3]) // header-only Marks column preserved
    }

    @Test
    fun buildBorderlessTable_detectsAlignedColumnsAndRejectsProse() {
        val alignedWords = listOf(
            OcrWord("Item", OcrBoundingBox(20, 20, 60, 38), 0.9f),
            OcrWord("Qty", OcrBoundingBox(240, 20, 275, 38), 0.9f),
            OcrWord("Price", OcrBoundingBox(400, 20, 450, 38), 0.9f),
            OcrWord("Pen", OcrBoundingBox(20, 60, 55, 78), 0.9f),
            OcrWord("10", OcrBoundingBox(242, 60, 265, 78), 0.9f),
            OcrWord("5.50", OcrBoundingBox(402, 60, 445, 78), 0.9f),
            OcrWord("Book", OcrBoundingBox(20, 100, 68, 118), 0.9f),
            OcrWord("2", OcrBoundingBox(242, 100, 256, 118), 0.9f),
            OcrWord("120", OcrBoundingBox(402, 100, 438, 118), 0.9f),
        )
        val table = StructuredDocumentLayout.buildBorderlessTable(alignedWords, pageNumber = 1)
        assertNotNull(table)
        assertEquals(3, table!!.rowCount)
        assertEquals(3, table.columnCount)
        assertEquals("Book", table.rows[2][0])
        assertEquals("120", table.rows[2][2])

        val prose = listOf(
            OcrWord("This", OcrBoundingBox(20, 20, 55, 38), 0.9f),
            OcrWord("is", OcrBoundingBox(62, 20, 78, 38), 0.9f),
            OcrWord("ordinary", OcrBoundingBox(85, 20, 155, 38), 0.9f),
            OcrWord("text", OcrBoundingBox(162, 20, 195, 38), 0.9f),
        )
        assertNull(StructuredDocumentLayout.buildBorderlessTable(prose, pageNumber = 1))
    }

    @Test
    fun sanitizeSheetNameAndExcelNumbers_preserveIdsAndDates() {
        val used = HashSet<String>()
        val n1 = StructuredDocumentLayout.sanitizeExcelSheetName("Page:1/Table*?[LongNameExceedingLimit]", used)
        val n2 = StructuredDocumentLayout.sanitizeExcelSheetName("Page:1/Table*?[LongNameExceedingLimit]", used)
        assertTrue(n1.length <= 31 && n2.length <= 31)
        assertFalse(n1 == n2)
        assertFalse(n1.any { it in "\\/?*[]:" })

        assertNull(StructuredDocumentLayout.parseCleanExcelNumber("01"))
        assertNull(StructuredDocumentLayout.parseCleanExcelNumber("10/08/26"))
        assertNull(StructuredDocumentLayout.parseCleanExcelNumber("1234567890123456"))
        assertEquals(42.0, StructuredDocumentLayout.parseCleanExcelNumber("42"))
        assertEquals(125.5, StructuredDocumentLayout.parseCleanExcelNumber("125.50"))
        assertEquals(0.0, StructuredDocumentLayout.parseCleanExcelNumber("0"))
    }

    @Test
    fun xlsxAndDocxExporters_produceValidOfficeArchivesWithoutAwt() {
        val sampleTable = StructuredTable(
            rows = listOf(
                listOf("SL NO", "Name of Experiment", "Date", "Score"),
                listOf("01", "Object basic program", "10/08/26", "95"),
                listOf("02", "Default constructor\nline 2", "17/08/26", "88.5"),
            ),
            hasHeaderRow = true,
            bbox = OcrBoundingBox(100, 200, 900, 600),
            detectionMethod = "opencv-ruled-grid",
            pageNumber = 1,
        )
        val doc = StructuredDocument(
            sourceTitle = "lab_record.pdf",
            pages = listOf(
                StructuredPage(
                    pageNumber = 1,
                    widthPx = 1200,
                    heightPx = 1600,
                    rotationAppliedDegrees = 0,
                    sourceKind = StructuredSourceKind.OCR_PDF_PAGE,
                    blocks = listOf(
                        StructuredBlock(StructuredBlockKind.HEADING, "JIS College of Engineering", OcrBoundingBox(200, 80, 800, 120)),
                        StructuredBlock(StructuredBlockKind.PARAGRAPH, "Department of CST", OcrBoundingBox(250, 130, 750, 160)),
                    ),
                    tables = listOf(sampleTable),
                    rawText = "JIS College of Engineering\nDepartment of CST",
                    warnings = listOf("Verify handwriting visually"),
                ),
            ),
            sourceIsImages = false,
            residualPiiGuaranteedAbsent = false,
            warnings = listOf("Automated OCR output"),
        )

        // Round-trip XLSX via Apache POI XSSFWorkbook
        val xlsxBytes = ByteArrayOutputStream().use { out ->
            StructuredXlsxExporter.write(doc, out)
            out.toByteArray()
        }
        assertTrue(xlsxBytes.size > 1000)
        XSSFWorkbook(ByteArrayInputStream(xlsxBytes)).use { wb ->
            val tableSheet = wb.getSheet("P1_Table1")
            assertNotNull(tableSheet)
            assertEquals("SL NO", tableSheet.getRow(0).getCell(0).stringCellValue)
            assertEquals(CellType.STRING, tableSheet.getRow(1).getCell(0).cellType)
            assertEquals("01", tableSheet.getRow(1).getCell(0).stringCellValue)
            assertEquals(CellType.STRING, tableSheet.getRow(1).getCell(2).cellType)
            assertEquals("10/08/26", tableSheet.getRow(1).getCell(2).stringCellValue)
            assertEquals(CellType.NUMERIC, tableSheet.getRow(1).getCell(3).cellType)
            assertEquals(95.0, tableSheet.getRow(1).getCell(3).numericCellValue, 0.001)
            assertTrue(tableSheet.getColumnWidth(1) > 12 * 256)
            assertNotNull(wb.getSheet("Extracted_Text"))
            assertNotNull(wb.getSheet("Document_Info"))
        }

        // Round-trip DOCX via Apache POI XWPFDocument
        val docxBytes = ByteArrayOutputStream().use { out ->
            StructuredDocxExporter.write(doc, out)
            out.toByteArray()
        }
        assertTrue(docxBytes.size > 1000)
        XWPFDocument(ByteArrayInputStream(docxBytes)).use { xwpf ->
            val allText = xwpf.paragraphs.joinToString("\n") { it.text }
            assertTrue(allText.contains("JIS College of Engineering"))
            assertEquals(1, xwpf.tables.size)
            val tbl = xwpf.tables[0]
            assertEquals(3, tbl.numberOfRows)
            assertEquals("SL NO", tbl.getRow(0).getCell(0).text)
            assertEquals("01", tbl.getRow(1).getCell(0).text)
            assertTrue(tbl.getRow(2).getCell(1).text.contains("Default constructor"))
            assertEquals("88.5", tbl.getRow(2).getCell(3).text)

            // Verify explicit page geometry, fixed table layout, proportional tblGrid/gridCol,
            // tcW, single line spacing, and right-aligned numeric cells (prevents wide gaps).
            val sectPr = xwpf.document.body.sectPr
            assertNotNull("Expected explicit sectPr", sectPr)
            assertTrue("Expected positive page width", sectPr.pgSz.w.toString().toLong() > 10000L)

            val tblPr = tbl.ctTbl.tblPr
            assertEquals(
                org.openxmlformats.schemas.wordprocessingml.x2006.main.STTblWidth.DXA,
                tblPr.tblW.type,
            )
            assertEquals(
                org.openxmlformats.schemas.wordprocessingml.x2006.main.STTblLayoutType.FIXED,
                tblPr.tblLayout.type,
            )
            val gridCols = tbl.ctTbl.tblGrid.gridColList
            assertEquals(4, gridCols.size)
            assertTrue(
                "Long description column must be wider than short SL NO column",
                gridCols[1].w.toString().toLong() > gridCols[0].w.toString().toLong(),
            )
            assertEquals(tblPr.tblW.w.toString().toLong(), gridCols.sumOf { it.w.toString().toLong() })

            val numCellP = tbl.getRow(2).getCell(3).paragraphs.first()
            assertEquals(org.apache.poi.xwpf.usermodel.ParagraphAlignment.RIGHT, numCellP.alignment)
            assertEquals(0, numCellP.spacingBefore)
            assertEquals(0, numCellP.spacingAfter)
            assertEquals(240L, numCellP.ctp.pPr.spacing.line.toString().toLong())
        }
    }
}
