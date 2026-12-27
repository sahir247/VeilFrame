package com.veilframe.app.pdf.operations

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PdfPageRasterDeviceTest {
    @Test fun clippedPdfiumBandsMatchFullRenderAcrossBothSeams() {
        val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val pdf = File.createTempFile("bands", ".pdf", dir)
        val png = File.createTempFile("bands", ".png", dir)
        val width = 2048
        val height = 2310
        try {
            val doc = PdfDocument()
            try {
                val page = doc.startPage(PdfDocument.PageInfo.Builder(width / 2, height / 2, 1).create())
                val paint = Paint()
                for (row in 0 until height / 2) {
                    paint.color = Color.rgb(row % 251, (row * 7) % 239, (row * 41) % 233)
                    page.canvas.drawRect(16f, row.toFloat(), 1008f, row + 1f, paint)
                }
                doc.finishPage(page)
                pdf.outputStream().use { doc.writeTo(it) }
            } finally {
                doc.close()
            }
            val reference = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            try {
                reference.eraseColor(Color.WHITE)
                PdfRenderer(ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY)).use { renderer ->
                    renderer.openPage(0).use { page ->
                        page.render(reference, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        PdfPageImageEncoder.write(png, ImageFormat.PNG, 144, width, height, page.width, page.height, {}) { band, matrix ->
                            assertTrue(band.height < height)
                            page.render(band, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        }
                    }
                }
                val decoded = requireNotNull(BitmapFactory.decodeFile(png.path))
                try {
                    assertNotEquals(Color.WHITE, reference.getPixel(512, 1024))
                    assertEquals(height, decoded.height)
                    assertEquals(width, decoded.width)
                    for (y in 0 until height) {
                        assertEquals("Mismatch at row $y", reference.getPixel(512, y), decoded.getPixel(512, y))
                    }
                    assertEquals(Color.WHITE, decoded.getPixel(1, 2040))
                } finally {
                    decoded.recycle()
                }
            } finally {
                reference.recycle()
            }
        } finally {
            pdf.delete()
            png.delete()
        }
    }
}
