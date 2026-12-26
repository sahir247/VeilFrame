package com.veilframe.app.cv.document

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.veilframe.app.pdf.operations.ImageConverter
import com.veilframe.app.pdf.operations.ImageFormat
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.pow

@RunWith(AndroidJUnit4::class)
class DocumentDeepDeblurDeviceTest {
    private fun laplacianVariance(bmp: Bitmap): Double {
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        val gray = DoubleArray(w * h) { i ->
            val p = px[i]
            0.299 * ((p ushr 16) and 0xFF) + 0.587 * ((p ushr 8) and 0xFF) + 0.114 * (p and 0xFF)
        }
        var sum = 0.0
        var sumSq = 0.0
        var count = 0
        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                val i = y * w + x
                val lap = gray[i - w] + gray[i + w] + gray[i - 1] + gray[i + 1] - 4.0 * gray[i]
                sum += lap
                sumSq += lap * lap
                count++
            }
        }
        val mean = sum / count
        return (sumSq / count) - mean.pow(2.0)
    }

    private fun boxBlur(src: Bitmap, radius: Int): Bitmap {
        val w = src.width
        val h = src.height
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        val tmp = IntArray(w * h)
        val dst = IntArray(w * h)
        val div = radius * 2 + 1
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                var r = 0; var g = 0; var b = 0
                for (k in -radius..radius) {
                    val c = px[row + (x + k).coerceIn(0, w - 1)]
                    r += (c ushr 16) and 0xFF
                    g += (c ushr 8) and 0xFF
                    b += c and 0xFF
                }
                tmp[row + x] = Color.rgb(r / div, g / div, b / div)
            }
        }
        for (y in 0 until h) {
            for (x in 0 until w) {
                var r = 0; var g = 0; var b = 0
                for (k in -radius..radius) {
                    val c = tmp[(y + k).coerceIn(0, h - 1) * w + x]
                    r += (c ushr 16) and 0xFF
                    g += (c ushr 8) and 0xFF
                    b += c and 0xFF
                }
                dst[y * w + x] = Color.rgb(r / div, g / div, b / div)
            }
        }
        return Bitmap.createBitmap(dst, w, h, Bitmap.Config.ARGB_8888)
    }

    @Test
    fun deepDeblurModelLoadsAndRunsOnHardware() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue(DocumentDeepDeblurEngine.isModelAvailable(ctx))

        val sharp = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888)
        Canvas(sharp).apply {
            drawColor(Color.WHITE)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                textSize = 26f
            }
            drawText("VeilFrame Deep", 24f, 68f, paint)
            drawText("Unblur Test 1234", 24f, 128f, paint)
            drawText("0.576 / 0.322 norm", 24f, 188f, paint)
        }
        val blurred = boxBlur(sharp, radius = 3)
        try {
            val blurLap = laplacianVariance(blurred)
            val result = DocumentDeepDeblurEngine.deblurBlocking(ctx, blurred)
            assertTrue("Deep Unblur failed: ${result.exceptionOrNull()}", result.isSuccess)
            val out = result.getOrThrow()
            try {
                assertEquals(blurred.width, out.width)
                assertEquals(blurred.height, out.height)
                val outLap = laplacianVariance(out)
                Log.i(
                    "DeepDeblurDeviceTest",
                    "gpu=${DocumentDeepDeblurEngine.isGpuAccelerated} timeMs=${DocumentDeepDeblurEngine.lastInferenceTimeMs} lapBlur=$blurLap lapOut=$outLap",
                )
                assertTrue("Output variance must be positive (non-flat), got $outLap", outLap > 1.0)
            } finally {
                out.recycle()
            }
        } finally {
            blurred.recycle()
            sharp.recycle()
        }
    }

    @Test
    fun letterPdfRendersAt600DpiWithoutError() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val pdfFile = File.createTempFile("letter_600dpi_", ".pdf", ctx.cacheDir)
        try {
            val doc = PdfDocument()
            for (p in 1..2) {
                val info = PdfDocument.PageInfo.Builder(612, 792, p).create()
                val page = doc.startPage(info)
                page.canvas.drawColor(Color.WHITE)
                page.canvas.drawText("Page $p @ 600 DPI", 72f, 120f, Paint().apply { textSize = 24f; color = Color.BLACK })
                doc.finishPage(page)
            }
            pdfFile.outputStream().use { doc.writeTo(it) }
            doc.close()

            val sizes = mutableListOf<Pair<Int, Int>>()
            val res = ImageConverter().pdfToImages(
                context = ctx,
                inputUri = Uri.fromFile(pdfFile),
                format = ImageFormat.WEBP,
                dpi = 600,
                outputCallback = { _, bmp -> sizes += bmp.width to bmp.height },
            )
            assertTrue("600 DPI Letter render failed: ${res.exceptionOrNull()}", res.isSuccess)
            assertEquals(listOf(5100 to 6600, 5100 to 6600), sizes)
        } finally {
            pdfFile.delete()
        }
    }
}
