package com.veilframe.app.pdf.operations

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.veilframe.app.html.HtmlDocument
import com.veilframe.app.html.HtmlNetworkBlockedException
import com.veilframe.app.html.HtmlPdfRenderer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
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
                            val actual = bitmap.getPixel(80, 80)
                            val maxDelta = maxOf(
                                kotlin.math.abs(Color.red(expected) - Color.red(actual)),
                                kotlin.math.abs(Color.green(expected) - Color.green(actual)),
                                kotlin.math.abs(Color.blue(expected) - Color.blue(actual)),
                            )
                            assertTrue(
                                "Wrong content on page ${index + 1}: expected=0x${Integer.toHexString(expected)} actual=0x${Integer.toHexString(actual)} maxDelta=$maxDelta",
                                maxDelta <= 2,
                            )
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

    @Test fun scriptsOffExportsStaticFallbackWithoutRunningScript() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("vf-html-noscript", ".pdf", context.cacheDir)
        try {
            val html = """<!doctype html><body style="margin:0">
                <div style="height:260px;background:blue"></div>
                <img src="data:image/gif;base64,R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7"
                     onload="document.querySelector('div').style.background='red'">
                <script>document.querySelector('div').style.background='red'</script></body>"""
            val document = HtmlDocument(html, "noscript.html")
            file.outputStream().use {
                HtmlPdfRenderer.convert(context, document, it, 595, 842, scripts = false) {}.getOrThrow()
            }
            PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)).use { pdf ->
                pdf.openPage(0).use { page ->
                    val bitmap = Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888)
                    try {
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        assertEquals(Color.BLUE, bitmap.getPixel(80, 80))
                    } finally {
                        bitmap.recycle()
                    }
                }
            }
        } finally {
            file.delete()
        }
    }

    @Test fun explicitlySkippedFilesAndOfflineChoiceStillExportButUnexpectedMissingFilesFail() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val page = HtmlDocument("""<p>Keep this text</p><link rel="stylesheet" href="theme.css">
            <img src="local/photo.jpg"><img src="https://blocked.example.com/pixel.png">""")
        page.ensureNetworkInfo()
        val output = ByteArrayOutputStream()
        val result = HtmlPdfRenderer.convert(context, page.withoutMissingFiles(), output, 595, 842,
            allowNetwork = false, omitRemote = true).getOrThrow()
        assertEquals(1, result.pageCount)
        assertTrue(output.size() > 0)
        val incomplete = ByteArrayOutputStream()
        val error = HtmlPdfRenderer.convert(context, page, incomplete, 595, 842,
            allowNetwork = false, omitRemote = true)
        assertTrue(error.isFailure)
        assertEquals(0, incomplete.size())
    }

    @Test fun offlineModeReportsBlockedExternalHost() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val output = ByteArrayOutputStream()
        val html = """<!doctype html><body><img src="https://blocked.example.com/pixel.png"><p>Hello</p></body>"""
        val result = HtmlPdfRenderer.convert(
            context = context,
            document = HtmlDocument(html, "external.html"),
            output = output,
            width = 595,
            height = 842,
            allowNetwork = false,
        ) {}
        val err = result.exceptionOrNull()
        assertTrue("Expected HtmlNetworkBlockedException, got $err", err is HtmlNetworkBlockedException)
        assertTrue((err as HtmlNetworkBlockedException).hosts.contains("blocked.example.com"))
        assertEquals(0, output.size())
    }

    @Test fun refusesTruncatedOutput() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val output = ByteArrayOutputStream()
        val result = HtmlToPdfConverter().convertHtmlToPdf(
            context, "<!doctype html><div style='height:65000px'>First page</div>", output)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("50 pages"))
        assertEquals(0, output.size())
    }
}
