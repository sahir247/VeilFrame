package com.veilframe.app.pdf

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.veilframe.app.pdf.operations.EditableMetadata
import com.veilframe.app.pdf.operations.ImageFormat
import com.veilframe.app.pdf.operations.PdfSigner
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class PdfQuickHubFixesDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun initPdfBox() {
        PDFBoxResourceLoader.init(context)
    }

    @Test
    fun compressionPreviewPinsBothFilesAndCleansUpOnDismissal() = runBlocking {
        val source = File.createTempFile("preview_fixture_", ".pdf", context.cacheDir)
        try {
            createSyntheticPdf(source)
            val hash = sha256Hex(source)
            val request = QuickPdfRequest.Compress(Uri.fromFile(source), 65, false)
            val executor = PdfQuickOperationExecutor(context, PdfSigner(context))
            for (dismiss in listOf(false, true)) {
                val borrowed = mutableListOf<File>()
                val result = runCatching {
                    executor.previewCompression(request, hash) { input, bytes, output ->
                        val snapshot = File(requireNotNull(input.path))
                        assertTrue(snapshot != source && output != source)
                        assertEquals(hash, sha256Hex(snapshot))
                        assertEquals(source.length(), bytes)
                        assertTrue(output.length() in 1..bytes)
                        PDDocument.load(output).use { assertEquals(2, it.numberOfPages) }
                        borrowed.add(snapshot)
                        borrowed.add(output)
                        if (dismiss) throw kotlinx.coroutines.CancellationException("Preview dismissed")
                    }
                }
                if (dismiss) assertTrue(result.exceptionOrNull() is kotlinx.coroutines.CancellationException)
                else result.getOrThrow()
                assertEquals(2, borrowed.size)
                assertTrue(borrowed.none { it.exists() })
                assertEquals(hash, sha256Hex(source))
            }
            source.appendText("changed")
            val changed = runCatching {
                executor.previewCompression(request, hash) { _, _, _ -> error("Changed source accepted") }
            }
            assertTrue(changed.exceptionOrNull() is java.io.IOException)
        } finally {
            source.delete()
        }
    }

    @Test
    fun metadataCompressAndPdfToImagesWorkEndToEnd() = runBlocking {
        val dir = File(context.cacheDir, "pdf_hub_fixes_test_${System.nanoTime()}").apply { mkdirs() }
        val src = File(dir, "synthetic_hub_source.pdf")
        try {
            createSyntheticPdf(src)
            val hash = sha256Hex(src)
            val srcUri = Uri.fromFile(src)
            val executor = PdfQuickOperationExecutor(context, PdfSigner(context))

            // 1. Metadata save — all 6 editable fields round-trip cleanly.
            val expectedMeta = EditableMetadata(
                title = "VeilFrame Wave 20 Title",
                author = "QA Author",
                subject = "PDF Hub Verification",
                keywords = "metadata, compress, pdf-to-image",
                creator = "VeilFrame Android",
                producer = "VeilFrame PDFBox",
            )
            val metaOut = executeToFile(executor, QuickPdfRequest.Metadata(srcUri, expectedMeta), "hub", hash, dir)
            PDDocument.load(metaOut).use { doc ->
                val info = doc.documentInformation
                assertEquals(expectedMeta.title, info.title)
                assertEquals(expectedMeta.author, info.author)
                assertEquals(expectedMeta.subject, info.subject)
                assertEquals(expectedMeta.keywords, info.keywords)
                assertEquals(expectedMeta.creator, info.creator)
                assertEquals(expectedMeta.producer, info.producer)
                assertEquals(2, doc.numberOfPages)
            }

            // 2. Compress (preserve structure default) — keeps selectable text and page count.
            val compOut = executeToFile(
                executor,
                QuickPdfRequest.Compress(uri = srcUri, quality = 65, raster = false, targetSizeBytes = null),
                "hub",
                hash,
                dir,
            )
            PDDocument.load(compOut).use { doc ->
                assertEquals(2, doc.numberOfPages)
                val text = PDFTextStripper().getText(doc)
                assertTrue("Expected selectable text retained, got: $text", text.contains("Wave 20 Hub Test Page 1"))
                assertTrue("Expected page 2 text retained, got: $text", text.contains("Wave 20 Hub Test Page 2"))
            }

            // 3a. Compress target size — achievable target succeeds and retains text.
            val achievableTarget = src.length() + 50_000L
            val targetOk = executeToFile(
                executor,
                QuickPdfRequest.Compress(uri = srcUri, quality = 65, raster = false, targetSizeBytes = achievableTarget),
                "hub",
                hash,
                dir,
            )
            assertTrue("Target output ${targetOk.length()} exceeded $achievableTarget", targetOk.length() <= achievableTarget)
            PDDocument.load(targetOk).use { doc ->
                assertEquals(2, doc.numberOfPages)
                assertTrue(PDFTextStripper().getText(doc).contains("Wave 20 Hub Test Page 1"))
            }

            // 3b. Compress target size — impossibly small target surfaces honest error.
            var targetErr: Throwable? = null
            try {
                executeToFile(
                    executor,
                    QuickPdfRequest.Compress(uri = srcUri, quality = 65, raster = false, targetSizeBytes = 100L),
                    "hub",
                    hash,
                    dir,
                )
            } catch (t: Throwable) {
                targetErr = t
            }
            assertNotNull("Expected strict target-size rejection for 100 bytes", targetErr)
            assertTrue(
                "Unexpected error message: ${targetErr?.message}",
                targetErr?.message?.contains("Could not reach") == true,
            )

            // 4. PDF to Image — WebP/72 dpi, PNG/150 dpi, JPEG/300 dpi.
            val widths = mutableMapOf<Int, Int>()
            listOf(
                ImageFormat.WEBP to 72,
                ImageFormat.PNG to 150,
                ImageFormat.JPEG to 300,
            ).forEach { (fmt, dpi) ->
                val zipFile = executeToFile(
                    executor,
                    QuickPdfRequest.PdfImages(uri = srcUri, expectedPages = 2, format = fmt, dpi = dpi),
                    "hub",
                    hash,
                    dir,
                )
                assertTrue("Expected non-empty ZIP for $fmt/$dpi", zipFile.length() > 0L)
                val entries = mutableListOf<String>()
                ZipInputStream(zipFile.inputStream().buffered()).use { zis ->
                    while (true) {
                        val entry = zis.nextEntry ?: break
                        entries += entry.name
                        assertTrue("Unexpected entry ${entry.name}", entry.name.endsWith(".${fmt.extension}"))
                        val bytes = zis.readBytes()
                        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        assertNotNull("Failed to decode ${entry.name}", bmp)
                        val expectedW = (PDRectangle.LETTER.width * dpi / 72f).toInt()
                        assertTrue(
                            "Width ${bmp!!.width} for $fmt@$dpi differs too far from $expectedW",
                            abs(bmp.width - expectedW) <= 3,
                        )
                        widths[dpi] = bmp.width
                        bmp.recycle()
                    }
                }
                assertEquals("Expected 2 exported images for $fmt@$dpi", 2, entries.size)
            }
            assertTrue("Expected strictly increasing widths: $widths", widths[72]!! < widths[150]!! && widths[150]!! < widths[300]!!)
        } finally {
            dir.deleteRecursively()
        }
    }

    private suspend fun executeToFile(
        executor: PdfQuickOperationExecutor,
        request: QuickPdfRequest,
        stem: String,
        hash: String,
        dir: File,
    ): File {
        var resultFile: File? = null
        executor.execute(request, stem, hash) { success, file, displayName, handoff ->
            assertTrue("Operation failed for $displayName", success)
            val dst = File(dir, displayName)
            file.copyTo(dst, overwrite = true)
            resultFile = dst
        }
        return requireNotNull(resultFile) { "Executor did not publish an output file" }
    }

    private fun createSyntheticPdf(target: File) {
        val bmp = Bitmap.createBitmap(640, 400, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint()
        for (y in 0 until 400 step 20) {
            for (x in 0 until 640 step 20) {
                paint.color = Color.rgb((x * 255) / 640, (y * 255) / 400, ((x + y) * 180) / 1040)
                canvas.drawRect(x.toFloat(), y.toFloat(), (x + 20).toFloat(), (y + 20).toFloat(), paint)
            }
        }
        try {
            PDDocument().use { doc ->
                doc.documentInformation.title = "Initial"
                doc.documentInformation.author = "Old Author"
                val img = JPEGFactory.createFromImage(doc, bmp, 0.95f)
                for (pageNum in 1..2) {
                    val page = PDPage(PDRectangle.LETTER)
                    doc.addPage(page)
                    PDPageContentStream(doc, page).use { cs ->
                        cs.drawImage(img, 72f, 320f, 468f, 292f)
                        cs.beginText()
                        cs.setFont(PDType1Font.HELVETICA_BOLD, 16f)
                        cs.newLineAtOffset(72f, 260f)
                        cs.showText("VeilFrame Wave 20 Hub Test Page $pageNum")
                        cs.endText()
                    }
                }
                doc.save(target)
            }
        } finally {
            bmp.recycle()
        }
    }

    private fun sha256Hex(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
