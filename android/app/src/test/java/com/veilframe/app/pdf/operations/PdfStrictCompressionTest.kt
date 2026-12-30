package com.veilframe.app.pdf.operations

import android.graphics.Bitmap
import android.net.Uri
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import java.io.ByteArrayOutputStream
import java.util.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], manifest = Config.NONE, application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PdfStrictCompressionTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun actualPdfCanMeetBudgetOnlyOnTheSeventhProbe() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        PDFBoxResourceLoader.init(context)
        val file = temp.newFile("photo.pdf")
        PDDocument().use { doc ->
            val page = PDPage()
            doc.addPage(page)
            val bitmap = Bitmap.createBitmap(1024, 768, Bitmap.Config.ARGB_8888)
            try {
                bitmap.setHasAlpha(false)
                val random = Random(42)
                val pixels = IntArray(bitmap.width * bitmap.height) { random.nextInt() or 0xff000000.toInt() }
                bitmap.setPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                val image = JPEGFactory.createFromImage(doc, bitmap, .94f)
                PDPageContentStream(doc, page).use { it.drawImage(image, 20f, 20f, 532f, 399f) }
                doc.save(file)
            } finally {
                bitmap.recycle()
            }
        }

        // Measure on the current codec. Exact JPEG sizes may vary across platforms.
        val engine = PdfCompressor()
        val source = Uri.fromFile(file)
        val sizes = listOf(50, 75, 88, 94, 97, 99, 100).map { intensity ->
            val stream = ByteArrayOutputStream()
            engine.compressPdf(context, source, stream, qualityPercent = intensity).getOrThrow()
            stream.size().toLong()
        }
        val target = sizes.last()
        assertTrue("First six probes must miss the target: $sizes", sizes.dropLast(1).all { it > target })
        val output = ByteArrayOutputStream()
        val result = engine.compressPdfToTargetSizeStrict(context, source, output, target).getOrThrow()
        assertEquals(target, result.compressedSize)
        assertEquals(target, output.size().toLong())
        PDDocument.load(output.toByteArray()).use { assertEquals(1, it.numberOfPages) }
    }
}
