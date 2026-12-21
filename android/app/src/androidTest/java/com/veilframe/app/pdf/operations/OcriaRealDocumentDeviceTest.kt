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
 * (`det -> crop -> router -> rec_latin/rec_world -> LayoutNet + TNMX E`) against the user's real
 * `IMG_20261105_181501.pdf` staged privately on device.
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
            // 1. Page 1 INDEX (PDF -> XLSX, DOCX, searchable PDF)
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
            assertTrue("OCRia P1 failed: ${p1Res.exceptionOrNull()}", p1Res.isSuccess)
            val p1Doc = p1Res.getOrThrow()
            val p1 = p1Doc.pages.first()
            Log.i(TAG, "OCRia P1 ms=${"%.1f".format(p1Ms)} conf=${p1.confidence} words=${p1Doc.wordCount} tables=${p1.tables.size} rot=${p1.rotationAppliedDegrees} skew=${p1.deskewAppliedDegrees}")
            p1.tables.forEachIndexed { idx, t ->
                Log.i(TAG, "P1 Table[$idx] method=${t.detectionMethod} ${t.rowCount}x${t.columnCount} nonEmpty=${t.nonEmptyCellCount}")
                t.rows.take(6).forEachIndexed { r, row -> Log.i(TAG, "  R$r: ${row.joinToString(" | ")}") }
            }
            Log.i(TAG, "P1 fullText:\n${p1.rawText.take(1200)}")

            val xlsx1 = File(outDir, "ocria_page1_index.xlsx")
            FileOutputStream(xlsx1).use { StructuredXlsxExporter.write(p1Doc, it) }
            FileInputStream(xlsx1).use { XSSFWorkbook(it).use { wb ->
                Log.i(TAG, "OCRia P1 XLSX sheets=${(0 until wb.numberOfSheets).map { wb.getSheetName(it) }}")
                assertTrue(wb.numberOfSheets >= 2)
            } }
            val docx1 = File(outDir, "ocria_page1_index.docx")
            FileOutputStream(docx1).use { StructuredDocxExporter.write(p1Doc, it) }
            FileInputStream(docx1).use { XWPFDocument(it).use { assertTrue(it.paragraphs.isNotEmpty()) } }

            assertTrue("Expected OCRia P1 mean conf >= 0.70, got ${p1.confidence}", (p1.confidence ?: 0f) >= 0.70f)
            assertTrue("Expected OCRia P1 words >= 60, got ${p1Doc.wordCount}", p1Doc.wordCount >= 60)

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
            assertTrue("OCRia P11 failed: ${p11Res.exceptionOrNull()}", p11Res.isSuccess)
            val p11Doc = p11Res.getOrThrow()
            val p11 = p11Doc.pages.first()
            Log.i(TAG, "OCRia P11 conf=${p11.confidence} rot=${p11.rotationAppliedDegrees} words=${p11Doc.wordCount} tables=${p11.tables.size}")
            Log.i(TAG, "OCRia P11 text=${p11.rawText.take(600).replace("\n", " | ")}")
            val docx11 = File(outDir, "ocria_page11_sideways.docx")
            FileOutputStream(docx11).use { StructuredDocxExporter.write(p11Doc, it) }
            assertEquals("Expected Page 11 auto-rotated 270°", 270, p11.rotationAppliedDegrees)

            // 2b. Page 2 (handwriting + Roll/Name) via same multi-page OCRia + PDFBox path
            val p2Res = processor.extractStructuredDocument(
                sourceUris = listOf(Uri.fromFile(sourcePdf)),
                sourceIsImages = false,
                sourceTitle = sourcePdf.name,
                pageRange = 1..1,
                preferNativePdfText = true,
                autoRotate = true,
                autoDeskew = true,
            )
            assertTrue("OCRia P2 failed: ${p2Res.exceptionOrNull()}", p2Res.isSuccess)
            val p2Doc = p2Res.getOrThrow()
            val p2 = p2Doc.pages.first()
            Log.i(TAG, "OCRia P2 conf=${p2.confidence} rot=${p2.rotationAppliedDegrees} skew=${p2.deskewAppliedDegrees} words=${p2Doc.wordCount} tables=${p2.tables.size}")
            Log.i(TAG, "OCRia P2 text=${p2.rawText.take(600).replace("\n", " | ")}")

            // 3. Multi-image (Pages 1+2 JPG rendered via PDFBox at 150 DPI, matching baseline test) -> OCRia Searchable PDF (zero /SMask + PdfRenderer)
            val imgDir = File(ctx.filesDir, "user_doc_test/img_inputs_ocria").apply { mkdirs() }
            val img1 = File(imgDir, "page_1.jpg")
            val img2 = File(imgDir, "page_2.jpg")
            Log.i(TAG, "Step 3a: loading sourcePdf for JPG export")
            PDDocument.load(sourcePdf, MemoryUsageSetting.setupTempFileOnly()).use { src ->
                val renderer = PDFRenderer(src)
                for ((idx, out) in listOf(0 to img1, 1 to img2)) {
                    Log.i(TAG, "Step 3b: rendering idx=$idx at 150f")
                    val bmp = renderer.renderImageWithDPI(idx, 150f)
                    Log.i(TAG, "Step 3c: compressing idx=$idx ${bmp.width}x${bmp.height}")
                    try {
                        val bytes = java.io.ByteArrayOutputStream().use { bos ->
                            assertTrue("compress failed for idx=$idx", bmp.compress(Bitmap.CompressFormat.JPEG, 92, bos))
                            bos.toByteArray()
                        }
                        Log.i(TAG, "Step 3d: writing idx=$idx bytes=${bytes.size}")
                        out.writeBytes(bytes)
                    } finally {
                        bmp.recycle()
                    }
                }
            }
            val searchable = File(outDir, "ocria_images_1_2_searchable.pdf")
            Log.i(TAG, "Step 3e: calling imagesToSearchablePdfFile")
            val pdfRes = processor.imagesToSearchablePdfFile(
                imageUris = listOf(Uri.fromFile(img1), Uri.fromFile(img2)),
                outputFile = searchable,
                includeTableOutlines = true,
                autoRotate = true,
                autoDeskew = true,
            )
            Log.i(TAG, "Step 3f: imagesToSearchablePdfFile ok=${pdfRes.success} err=${pdfRes.errorMessage}")
            assertTrue("OCRia searchable PDF failed: ${pdfRes.errorMessage}", pdfRes.success)
            PDDocument.load(searchable, MemoryUsageSetting.setupTempFileOnly()).use { saved ->
                assertEquals(2, saved.numberOfPages)
                val text = PDFTextStripper().getText(saved).trim()
                Log.i(TAG, "OCRia searchable PDF bytes=${searchable.length()} textChars=${text.length} sample=${text.take(300).replace("\n", " | ")}")
                assertTrue(text.length > 200)
                val p0Res = saved.getPage(0).resources
                for (name in p0Res.xObjectNames) {
                    val im = p0Res.getXObject(name) as? PDImageXObject
                    if (im != null) assertNull("Unexpected /SMask on $name", im.softMask)
                }
                assertNotNull(saved.documentCatalog.documentOutline)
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
                    Log.i(TAG, "PdfRenderer verified ocria_images_1_2_searchable.pdf (2/2 pages)")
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
