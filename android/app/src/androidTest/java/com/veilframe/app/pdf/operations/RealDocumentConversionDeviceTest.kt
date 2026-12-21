package com.veilframe.app.pdf.operations

import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.rendering.PDFRenderer
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.veilframe.app.cv.core.CvRuntime
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import kotlinx.coroutines.runBlocking
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.apache.poi.xwpf.usermodel.XWPFDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Physical-device verification against the user's real scanned document `IMG_20261105_181501.pdf`
 * staged privately under `filesDir/user_doc_test/`. Skipped cleanly via `assumeTrue` when absent
 * (e.g. CI emulators). Never commits private user data.
 */
@RunWith(AndroidJUnit4::class)
class RealDocumentConversionDeviceTest {

    private lateinit var targetDir: File
    private lateinit var sourcePdf: File
    private lateinit var outDir: File

    @Before
    fun setUp() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        PDFBoxResourceLoader.init(ctx)
        CvRuntime.initialize()
        targetDir = File(ctx.filesDir, "user_doc_test")
        sourcePdf = File(targetDir, "IMG_20261105_181501.pdf")
        outDir = File(targetDir, "outputs").apply { mkdirs() }
        assumeTrue("Real user PDF not staged at ${sourcePdf.absolutePath}", sourcePdf.isFile)
    }

    @Test
    fun page1Index_toExcelWordAndSearchablePdf() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val processor = PdfOcrProcessor(ctx, OcrLanguage.LATIN)
        try {
            val docResult = processor.extractStructuredDocument(
                sourceUris = listOf(Uri.fromFile(sourcePdf)),
                sourceIsImages = false,
                sourceTitle = sourcePdf.name,
                pageRange = 0..0,
                preferNativePdfText = true,
                autoRotate = true,
                autoDeskew = true,
            )
            assertTrue("extractStructuredDocument failed: ${docResult.exceptionOrNull()}", docResult.isSuccess)
            val doc = docResult.getOrThrow()
            assertEquals(1, doc.pages.size)
            val page1 = doc.pages.first()
            Log.i(TAG, "P1 size=${page1.widthPx}x${page1.heightPx} rot=${page1.rotationAppliedDegrees} skew=${page1.deskewAppliedDegrees} tables=${page1.tables.size} words=${doc.wordCount}")
            page1.tables.forEachIndexed { i, t ->
                Log.i(TAG, "P1 Table[$i] method=${t.detectionMethod} ${t.rowCount}x${t.columnCount} nonEmpty=${t.nonEmptyCellCount}")
                t.rows.take(8).forEachIndexed { r, row ->
                    Log.i(TAG, "  R$r: ${row.joinToString(" | ") { it.replace("\n", " / ") }}")
                }
            }

            // Verify XLSX export round-trip
            val xlsxFile = File(outDir, "page1_index.xlsx")
            FileOutputStream(xlsxFile).use { StructuredXlsxExporter.write(doc, it) }
            assertTrue("XLSX file empty", xlsxFile.length() > 1000L)
            FileInputStream(xlsxFile).use { fis ->
                XSSFWorkbook(fis).use { wb ->
                    Log.i(TAG, "XLSX sheets=${(0 until wb.numberOfSheets).map { wb.getSheetName(it) }}")
                    assertTrue(wb.numberOfSheets >= 2)
                }
            }

            // Verify DOCX export round-trip
            val docxFile = File(outDir, "page1_index.docx")
            FileOutputStream(docxFile).use { StructuredDocxExporter.write(doc, it) }
            assertTrue("DOCX file empty", docxFile.length() > 1000L)
            FileInputStream(docxFile).use { fis ->
                XWPFDocument(fis).use { xwpf ->
                    Log.i(TAG, "DOCX paragraphs=${xwpf.paragraphs.size} tables=${xwpf.tables.size}")
                    assertTrue(xwpf.paragraphs.isNotEmpty())
                }
            }

            // Verify PDF searchable export with table bookmark on page 1
            val searchableFile = File(outDir, "page1_index_searchable.pdf")
            val pdfRes = processor.makeSearchableWithTablesToFile(
                inputUri = Uri.fromFile(sourcePdf),
                outputFile = searchableFile,
                pageRange = 0..0,
                includeTableOutlines = true,
                autoRotate = true,
            )
            assertTrue("makeSearchableWithTablesToFile failed: ${pdfRes.errorMessage}", pdfRes.success)
            PDDocument.load(searchableFile, MemoryUsageSetting.setupTempFileOnly()).use { saved ->
                assertEquals(30, saved.numberOfPages)
                val stripper = PDFTextStripper().apply { startPage = 1; endPage = 1 }
                val layerText = stripper.getText(saved).trim()
                Log.i(TAG, "P1 Searchable PDF text chars=${layerText.length} sample=${layerText.take(240).replace("\n", " ")}")
                assertTrue("Searchable PDF page 1 text missing", layerText.length > 20)
                assertNotNull("Document outline missing", saved.documentCatalog.documentOutline)
            }
            verifyOpensInAndroidPdfRenderer(searchableFile, listOf(0, 10, 29))

            // Expect OpenCV ruled-grid table detected on Page 1 INDEX
            assertTrue("Expected at least 1 table detected on Page 1 INDEX", page1.tables.isNotEmpty())
            val mainTable = page1.tables.maxByOrNull { it.rowCount * it.columnCount }!!
            assertTrue("Expected >= 4 columns on Page 1 INDEX, got ${mainTable.columnCount}", mainTable.columnCount >= 4)
            assertTrue("Expected >= 12 rows on Page 1 INDEX, got ${mainTable.rowCount}", mainTable.rowCount >= 12)
        } finally {
            processor.close()
        }
    }

    @Test
    fun page11Sideways_autoRotatesAndExportsDocxAndSearchablePdf() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val processor = PdfOcrProcessor(ctx, OcrLanguage.LATIN)
        try {
            val res = processor.extractStructuredDocument(
                sourceUris = listOf(Uri.fromFile(sourcePdf)),
                sourceIsImages = false,
                sourceTitle = sourcePdf.name,
                pageRange = 10..10,
                preferNativePdfText = true,
                autoRotate = true,
                autoDeskew = true,
            )
            assertTrue("extractStructuredDocument P11 failed: ${res.exceptionOrNull()}", res.isSuccess)
            val doc = res.getOrThrow()
            val p11 = doc.pages.first()
            Log.i(TAG, "P11 size=${p11.widthPx}x${p11.heightPx} rot=${p11.rotationAppliedDegrees} skew=${p11.deskewAppliedDegrees} tables=${p11.tables.size} words=${doc.wordCount}")
            Log.i(TAG, "P11 text sample=${p11.rawText.take(360).replace("\n", " | ")}")

            val docxFile = File(outDir, "page11_sideways.docx")
            FileOutputStream(docxFile).use { StructuredDocxExporter.write(doc, it) }
            assertTrue(docxFile.length() > 1000L)

            val searchableFile = File(outDir, "page11_sideways_searchable.pdf")
            val pdfRes = processor.makeSearchableWithTablesToFile(
                inputUri = Uri.fromFile(sourcePdf),
                outputFile = searchableFile,
                pageRange = 10..10,
                includeTableOutlines = true,
                autoRotate = true,
            )
            assertTrue("P11 searchable PDF failed: ${pdfRes.errorMessage}", pdfRes.success)
            PDDocument.load(searchableFile, MemoryUsageSetting.setupTempFileOnly()).use { saved ->
                Log.i(TAG, "P11 saved /Rotate=${saved.getPage(10).rotation}")
            }
            assertTrue("Expected text extracted from Page 11", doc.wordCount > 10)
        } finally {
            processor.close()
        }
    }

    @Test
    fun multiImages_toSearchablePdfExcelAndWord() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val imgDir = File(targetDir, "img_inputs").apply { mkdirs() }
        val img1 = File(imgDir, "page_1.jpg")
        val img2 = File(imgDir, "page_2.jpg")
        PDDocument.load(sourcePdf, MemoryUsageSetting.setupTempFileOnly()).use { src ->
            val renderer = PDFRenderer(src)
            for ((pageIdx, outFile) in listOf(0 to img1, 1 to img2)) {
                val bmp = renderer.renderImageWithDPI(pageIdx, 150f)
                try {
                    FileOutputStream(outFile).use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                } finally {
                    bmp.recycle()
                }
            }
        }
        val uris = listOf(Uri.fromFile(img1), Uri.fromFile(img2))
        val processor = PdfOcrProcessor(ctx, OcrLanguage.LATIN)
        try {
            val structRes = processor.extractStructuredDocument(
                sourceUris = uris,
                sourceIsImages = true,
                sourceTitle = "lab_pages_1_2",
                autoRotate = true,
                autoDeskew = true,
            )
            assertTrue("Image structured OCR failed: ${structRes.exceptionOrNull()}", structRes.isSuccess)
            val doc = structRes.getOrThrow()
            assertEquals(2, doc.pages.size)
            Log.i(TAG, "Images(2): tables=${doc.allTables.size} words=${doc.wordCount}")

            val xlsxFile = File(outDir, "images_1_2.xlsx")
            FileOutputStream(xlsxFile).use { StructuredXlsxExporter.write(doc, it) }
            val docxFile = File(outDir, "images_1_2.docx")
            FileOutputStream(docxFile).use { StructuredDocxExporter.write(doc, it) }
            assertTrue(xlsxFile.length() > 1000L)
            assertTrue(docxFile.length() > 1000L)

            val searchablePdf = File(outDir, "images_1_2_searchable.pdf")
            val pdfRes = processor.imagesToSearchablePdfFile(
                imageUris = uris,
                outputFile = searchablePdf,
                includeTableOutlines = true,
                autoRotate = true,
                autoDeskew = true,
            )
            assertTrue("imagesToSearchablePdfFile failed: ${pdfRes.errorMessage}", pdfRes.success)
            PDDocument.load(searchablePdf, MemoryUsageSetting.setupTempFileOnly()).use { saved ->
                assertEquals(2, saved.numberOfPages)
                val stripper = PDFTextStripper()
                val text = stripper.getText(saved).trim()
                Log.i(TAG, "Images searchable PDF bytes=${searchablePdf.length()} textChars=${text.length}")
                assertTrue("Expected searchable text across 2 images", text.length > 40)
                val outline = saved.documentCatalog.documentOutline
                assertNotNull("Expected page/table bookmarks outline", outline)
                var count = 0
                var node = outline?.firstChild
                while (node != null) {
                    Log.i(TAG, "Outline: ${node.title} (firstChild=${node.firstChild?.title})")
                    count++
                    node = node.nextSibling
                }
                assertEquals(2, count)
                // Ensure pure opaque DCTDecode JPEG embedding (no redundant /SMask alpha plane).
                val p0Res = saved.getPage(0).resources
                for (name in p0Res.xObjectNames) {
                    val img = p0Res.getXObject(name) as? com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
                    if (img != null) {
                        assertEquals("Unexpected /SMask on opaque JPEG image $name", null, img.softMask)
                    }
                }
            }
            verifyOpensInAndroidPdfRenderer(searchablePdf, listOf(0, 1))
        } finally {
            processor.close()
        }
    }

    private fun verifyOpensInAndroidPdfRenderer(pdfFile: File, pageIndices: List<Int>) {
        android.os.ParcelFileDescriptor.open(pdfFile, android.os.ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            android.graphics.pdf.PdfRenderer(pfd).use { renderer ->
                Log.i(TAG, "PdfRenderer opened ${pdfFile.name}: pages=${renderer.pageCount}")
                for (pi in pageIndices) {
                    renderer.openPage(pi).use { page ->
                        val bmp = Bitmap.createBitmap(
                            (page.width / 2).coerceAtLeast(100),
                            (page.height / 2).coerceAtLeast(100),
                            Bitmap.Config.ARGB_8888,
                        )
                        try {
                            page.render(bmp, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            Log.i(TAG, "PdfRenderer rendered ${pdfFile.name} p${pi + 1}: ${bmp.width}x${bmp.height}")
                        } finally {
                            bmp.recycle()
                        }
                    }
                }
            }
        }
    }

    companion object {
        private const val TAG = "RealDocTest"
    }
}
