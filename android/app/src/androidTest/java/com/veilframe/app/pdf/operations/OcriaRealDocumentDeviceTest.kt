package com.veilframe.app.pdf.operations

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.rendering.PDFRenderer
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.veilframe.app.cv.core.CvRuntime
import com.veilframe.app.ocr.OcrBackendKind
import com.veilframe.app.ocr.OcrConfidenceRoutingPolicy
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import kotlinx.coroutines.runBlocking
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.apache.poi.xwpf.usermodel.XWPFDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Physical ARM64 verification of the full end-to-end native `OCRia-nano-v1.5.2` pipeline
 * (`det -> crop+H_inv -> strict 4-group router -> rec_latin/rec_world -> LayoutNet+TNMX E+rule snap`)
 * against `IMG_20261105_181501.pdf` staged privately on device.
 *
 * Privacy invariant: logs sanitized structural/quantitative metrics ONLY — never raw document
 * text, student names, roll numbers, or table cell strings.
 */
@RunWith(AndroidJUnit4::class)
class OcriaRealDocumentDeviceTest {

    private lateinit var sourcePdf: File
    private lateinit var modelsDir: File
    private lateinit var outDir: File

    @Before
    fun setUp() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        PDFBoxResourceLoader.init(ctx)
        CvRuntime.initialize()
        sourcePdf = File(ctx.filesDir, "user_doc_test/IMG_20261105_181501.pdf")
        modelsDir = File(ctx.filesDir, "ocria_models")
        outDir = File(ctx.filesDir, "user_doc_test/outputs_ocria").apply { mkdirs() }
        assumeTrue("Real user PDF absent", sourcePdf.isFile)
        assumeTrue("OCRia v1.5.2 models absent", File(modelsDir, "det.onnx").isFile)
    }

    @Test
    fun ocriaEndToEnd_page1_page2_page11_andSearchablePdfs(): Unit = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val processor = PdfOcrProcessor(
            context = ctx,
            language = OcrLanguage.LATIN,
            requestedBackend = OcrBackendKind.OCRIA_OPENCV51,
            ocriaModelsDir = modelsDir,
        )
        try {
            // 1. Page 1 INDEX (PDF -> XLSX, DOCX)
            val t0 = System.nanoTime()
            val p1Res = processor.extractStructuredDocument(
                sourceUris = listOf(Uri.fromFile(sourcePdf)),
                sourceIsImages = false,
                sourceTitle = sourcePdf.name,
                pageRange = 0..0,
                preferNativePdfText = true,
                autoRotate = true,
                autoDeskew = true,
            )
            val p1Ms = (System.nanoTime() - t0) / 1e6
            assertTrue("OCRia P1 failed: ${p1Res.exceptionOrNull()?.javaClass?.simpleName}", p1Res.isSuccess)
            val p1Doc = p1Res.getOrThrow()
            val p1 = p1Doc.pages.first()
            val p1Table = p1.tables.maxByOrNull { it.rowCount * it.columnCount }
            Log.i(
                TAG,
                "P1 ms=${"%.1f".format(p1Ms)} conf=${"%.3f".format(p1.confidence ?: -1f)} textWords=${p1Doc.wordCount} " +
                    "ocrWords=${p1.ocrWords.size} tables=${p1.tables.size} blocks=${p1.blocks.size} " +
                    "tbl=${p1Table?.let { "${it.rowCount}x${it.columnCount}(${it.detectionMethod},nonEmpty=${it.nonEmptyCellCount})" } ?: "none"} " +
                    "rot=${p1.rotationAppliedDegrees} skew=${"%.2f".format(p1.deskewAppliedDegrees)} " +
                    "warns=${p1.structuredWarnings.map { it.code.name }}",
            )
            assertTrue("Expected OCRia P1 mean conf >= 0.70, got ${p1.confidence}", (p1.confidence ?: 0f) >= 0.70f)
            assertTrue("Expected OCRia P1 ocrWords >= 80, got ${p1.ocrWords.size}", p1.ocrWords.size >= 80)
            assertEquals("Expected wordCount to exclude '|' separators", p1.ocrWords.count { it.text.isNotBlank() }, p1Doc.wordCount)
            assertTrue("Expected at least 1 table detected on P1", p1Table != null)
            requireNotNull(p1Table)
            assertEquals("Expected LayoutNet+TNMX provenance on P1 table", "ocria-layoutnet-tnmx", p1Table.detectionMethod)
            assertEquals("Expected 6 columns on P1 INDEX", 6, p1Table.columnCount)
            assertTrue("Expected >= 18 rows on P1 INDEX, got ${p1Table.rowCount}", p1Table.rowCount >= 18)

            // Verify expected printed header labels sit in their exact column indices (never flattened blob).
            val expectedCols = listOf(
                0 to "sl no",
                1 to "name of experiment",
                2 to "date of experiment",
                3 to "date of submission",
                4 to "marks",
                5 to "signature",
            )
            for ((colIdx, label) in expectedCols) {
                val colHeader = p1Table.rows.take(3)
                    .map { row -> row.getOrNull(colIdx).orEmpty() }
                    .joinToString(" ")
                    .replace(Regex("\\s+"), " ")
                    .lowercase()
                assertTrue("Column $colIdx missing expected header '$label'", colHeader.contains(label))
            }

            val xlsx1 = File(outDir, "ocria_page1_index.xlsx")
            FileOutputStream(xlsx1).use { StructuredXlsxExporter.write(p1Doc, it) }
            FileInputStream(xlsx1).use { fis ->
                XSSFWorkbook(fis).use { wb ->
                    assertTrue("Expected >= 3 sheets (table + text + info)", wb.numberOfSheets >= 3)
                    val s0 = wb.getSheetAt(0)
                    assertEquals("Expected 6 header cols in XLSX sheet 0", 6, s0.getRow(0)?.lastCellNum?.toInt() ?: 0)
                    assertTrue("Expected >= 18 rows in XLSX sheet 0", s0.physicalNumberOfRows >= 18)
                }
            }

            val docx1 = File(outDir, "ocria_page1_index.docx")
            FileOutputStream(docx1).use { StructuredDocxExporter.write(p1Doc, it) }
            FileInputStream(docx1).use { fis ->
                XWPFDocument(fis).use { xwpf ->
                    assertTrue("Expected paragraphs in P1 DOCX", xwpf.paragraphs.isNotEmpty())
                    assertTrue("Expected reconstructed table in P1 DOCX", xwpf.tables.isNotEmpty())
                    val docTable = xwpf.tables[0]
                    val row0GridCols = docTable.getRow(0)?.tableCells?.sumOf { cell ->
                        val tcPr = cell.ctTc.tcPr
                        if (tcPr != null && tcPr.isSetGridSpan) tcPr.gridSpan.`val`.toInt() else 1
                    } ?: 0
                    val row1GridCols = docTable.getRow(1)?.tableCells?.sumOf { cell ->
                        val tcPr = cell.ctTc.tcPr
                        if (tcPr != null && tcPr.isSetGridSpan) tcPr.gridSpan.`val`.toInt() else 1
                    } ?: 0
                    assertEquals("Expected 6 logical grid columns in P1 DOCX row 0 (with gridSpan)", 6, row0GridCols)
                    assertEquals("Expected 6 logical grid columns in P1 DOCX row 1 (with gridSpan)", 6, row1GridCols)
                    assertTrue("Expected >= 18 rows in P1 DOCX table", docTable.rows.size >= 18)
                }
            }

            // 2. Page 11 sideways landscape auto-rotation
            val p11Res = processor.extractStructuredDocument(
                sourceUris = listOf(Uri.fromFile(sourcePdf)),
                sourceIsImages = false,
                sourceTitle = sourcePdf.name,
                pageRange = 10..10,
                preferNativePdfText = true,
                autoRotate = true,
                autoDeskew = true,
            )
            assertTrue("OCRia P11 failed: ${p11Res.exceptionOrNull()?.javaClass?.simpleName}", p11Res.isSuccess)
            val p11Doc = p11Res.getOrThrow()
            val p11 = p11Doc.pages.first()
            Log.i(
                TAG,
                "P11 conf=${"%.3f".format(p11.confidence ?: -1f)} rot=${p11.rotationAppliedDegrees} " +
                    "words=${p11Doc.wordCount} tables=${p11.tables.size} blocks=${p11.blocks.size}",
            )
            assertEquals("Expected Page 11 auto-rotated 270°", 270, p11.rotationAppliedDegrees)
            assertTrue("Expected >= 40 words on upright P11, got ${p11Doc.wordCount}", p11Doc.wordCount >= 40)
            assertEquals("Expected no false table on P11", 0, p11.tables.size)
            assertTrue("Expected neural LayoutNet blocks preserved on table-free P11", p11.blocks.isNotEmpty())
            val docx11 = File(outDir, "ocria_page11_sideways.docx")
            FileOutputStream(docx11).use { StructuredDocxExporter.write(p11Doc, it) }
            assertTrue(docx11.length() > 1000L)

            // 2b. Page 2 handwriting + zero multi-script chimera hallucinations
            val p2Res = processor.extractStructuredDocument(
                sourceUris = listOf(Uri.fromFile(sourcePdf)),
                sourceIsImages = false,
                sourceTitle = sourcePdf.name,
                pageRange = 1..1,
                preferNativePdfText = true,
                autoRotate = true,
                autoDeskew = true,
            )
            assertTrue("OCRia P2 failed: ${p2Res.exceptionOrNull()?.javaClass?.simpleName}", p2Res.isSuccess)
            val p2Doc = p2Res.getOrThrow()
            val p2 = p2Doc.pages.first()
            val maxScriptsInWord = p2.ocrWords.maxOfOrNull { OcrConfidenceRoutingPolicy.distinctWorldScriptBlocks(it.text) } ?: 0
            val p2Lower = p2.rawText.lowercase()
            val hasExactRoll = p2.rawText.contains(Regex("""\b101\b"""))
            val hasExactName = p2Lower.contains("neeraj")
            Log.i(
                TAG,
                "P2 conf=${"%.3f".format(p2.confidence ?: -1f)} words=${p2Doc.wordCount} tables=${p2.tables.size} " +
                    "blocks=${p2.blocks.size} maxScriptsInWord=$maxScriptsInWord exactRoll=$hasExactRoll exactName=$hasExactName",
            )
            assertTrue("Expected >= 30 words on P2", p2Doc.wordCount >= 30)
            assertTrue("Expected P2 mean conf >= 0.75", (p2.confidence ?: 0f) >= 0.75f)
            assertTrue("Multi-script chimera detected on Latin P2: maxScripts=$maxScriptsInWord", maxScriptsInWord <= 1)
            assertTrue("Expected neural LayoutNet blocks preserved on table-free P2", p2.blocks.isNotEmpty())
            assertTrue("Expected 'roll' label on P2", p2Lower.contains("roll"))
            assertTrue("Expected 'name' label on P2", p2Lower.contains("name"))

            // 3. Multi-image (Pages 1+2 JPG at 150 DPI) -> OCRia Searchable PDF (zero /SMask + page correspondence + PdfRenderer)
            val imgDir = File(ctx.filesDir, "user_doc_test/img_inputs_ocria").apply { mkdirs() }
            val img1 = File(imgDir, "page_1.jpg")
            val img2 = File(imgDir, "page_2.jpg")
            PDDocument.load(sourcePdf, MemoryUsageSetting.setupTempFileOnly()).use { src ->
                val renderer = PDFRenderer(src)
                for ((idx, out) in listOf(0 to img1, 1 to img2)) {
                    val bmp = renderer.renderImageWithDPI(idx, 150f)
                    try {
                        val bytes = ByteArrayOutputStream().use { bos ->
                            assertTrue("compress failed for idx=$idx", bmp.compress(Bitmap.CompressFormat.JPEG, 92, bos))
                            bos.toByteArray()
                        }
                        out.writeBytes(bytes)
                    } finally {
                        bmp.recycle()
                    }
                }
            }
            val searchable = File(outDir, "ocria_images_1_2_searchable.pdf")
            val pdfRes = processor.imagesToSearchablePdfFile(
                imageUris = listOf(Uri.fromFile(img1), Uri.fromFile(img2)),
                outputFile = searchable,
                includeTableOutlines = true,
                autoRotate = true,
                autoDeskew = true,
            )
            assertTrue("OCRia searchable PDF failed: ${pdfRes.errorMessage}", pdfRes.success)
            PDDocument.load(searchable, MemoryUsageSetting.setupTempFileOnly()).use { saved ->
                assertEquals(2, saved.numberOfPages)
                val s1 = PDFTextStripper().apply { startPage = 1; endPage = 1 }.getText(saved).trim()
                val s2 = PDFTextStripper().apply { startPage = 2; endPage = 2 }.getText(saved).trim()
                Log.i(TAG, "SearchablePDF bytes=${searchable.length()} p1Chars=${s1.length} p2Chars=${s2.length}")
                assertTrue("Expected >= 300 chars on searchable PDF page 1", s1.length >= 300)
                assertTrue("Expected >= 150 chars on searchable PDF page 2", s2.length >= 150)
                assertTrue("Page 1 missing expected heading token", s1.lowercase().contains("index"))
                assertTrue("Page 2 missing expected code token", s2.lowercase().contains("student") || s2.lowercase().contains("display"))
                for (pi in 0 until saved.numberOfPages) {
                    val res = saved.getPage(pi).resources
                    for (name in res.xObjectNames) {
                        val im = res.getXObject(name) as? PDImageXObject
                        if (im != null) assertNull("Unexpected /SMask on page ${pi + 1} $name", im.softMask)
                    }
                }
                assertNotNull("Expected outline bookmarks", saved.documentCatalog.documentOutline)
            }
            ParcelFileDescriptor.open(searchable, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    assertEquals(2, renderer.pageCount)
                    for (i in 0..1) {
                        renderer.openPage(i).use { pg ->
                            val bmp = Bitmap.createBitmap((pg.width / 2).coerceAtLeast(100), (pg.height / 2).coerceAtLeast(100), Bitmap.Config.ARGB_8888)
                            try {
                                pg.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            } finally {
                                bmp.recycle()
                            }
                        }
                    }
                    Log.i(TAG, "PdfRenderer verified 2/2 pages")
                }
            }
        } finally {
            processor.close()
        }
    }

    companion object {
        private const val TAG = "OcriaRealDocTest"
    }
}
