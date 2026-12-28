package com.veilframe.app.pdf.operations

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.veilframe.app.html.HtmlDocument
import com.veilframe.app.html.HtmlPdfRenderer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class HtmlRenderingDeviceTest {
    @Test fun localScriptAndStylesReachDistinctPdfPages() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("vf-html", ".pdf", context.cacheDir)
        try {
            // Keep the script after a large embedded payload, like an offline QR gallery.
            val html = """<!doctype html><link rel="stylesheet" href="assets/paper.css"><body>
                <!--${"x".repeat(4_850_000)}-->
                <script>
                  for (const c of ['red', 'lime', 'blue']) {
                    const block = document.createElement('div')
                    block.style.backgroundColor = c
                    document.body.appendChild(block)
                  }
                </script></body>"""
            val css = "body{margin:0}div{height:260px}div+div{break-before:page}"
            val document = HtmlDocument(html, "demo.htm",
                mapOf("paper.css" to HtmlDocument.Resource("text/css", css.toByteArray())))
            val result = file.outputStream().use {
                HtmlPdfRenderer.convert(context, document, it, 595, 842) {}.getOrThrow()
            }
            assertEquals(3, result.pageCount)
            PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)).use { pdf ->
                assertEquals(3, pdf.pageCount)
                listOf(Color.RED, Color.GREEN, Color.BLUE).forEachIndexed { index, expected ->
                    pdf.openPage(index).use { page ->
                        val bitmap = Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888)
                        try {
                            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            assertEquals("Wrong content on page ${index + 1}", expected, bitmap.getPixel(80, 80))
                            assertEquals(Color.WHITE, bitmap.getPixel(80, 350))
                        } finally {
                            bitmap.recycle()
                        }
                    }
                }
            }
        } finally {
            file.delete()
        }
    }

    @Test fun refusesTruncatedOutput() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val output = java.io.ByteArrayOutputStream()
        val result = HtmlToPdfConverter().convertHtmlToPdf(
            context, "<!doctype html><div style='height:65000px'>First page</div>", output)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("50 pages"))
        assertEquals(0, output.size())
    }
}
