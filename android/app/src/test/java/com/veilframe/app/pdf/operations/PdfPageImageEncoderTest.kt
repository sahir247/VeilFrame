package com.veilframe.app.pdf.operations

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.exifinterface.media.ExifInterface
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.veilframe.app.media.metadata.ImageDpiMetadata
import kotlinx.coroutines.runBlocking
import java.io.DataInputStream
import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], manifest = Config.NONE, application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PdfPageImageEncoderTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun inspectionKeepsFractionalPointsAndRotatedCropBoxes() = runBlocking {
        val doc = PDDocument()
        LoadedMergePdf(doc, "fixture").use { source ->
            val crop = PDRectangle(595.25f, 841.75f)
            doc.addPage(PDPage(crop))
            doc.addPage(PDPage(crop).apply { rotation = 90 })
            val boxes = source.pageBoxes()
            assertEquals(listOf(595.25f to 841.75f, 841.75f to 595.25f), boxes)
            assertEquals(7015 to 4961, PdfImageRasterBudget.validateAllSelectedPages(
                boxes, listOf(2), 600, PdfImageOutputSize.Original, ImageFormat.PNG,
            ).getOrThrow())
        }
    }

    @Test fun pngUsesOneBandWithExactRowsAtSeamsAndPreservesDpi() {
        val file = temp.newFile("page.png")
        val width = 2048
        val height = 2310
        var renders = 0
        var band: Bitmap? = null
        val paint = Paint().apply { isAntiAlias = false }
        PdfPageImageEncoder.write(file, ImageFormat.PNG, 600, width, height, width / 2, height / 2, {}) { bitmap, transform ->
            renders++
            if (band == null) band = bitmap
            assertSame(band, bitmap)
            assertTrue(bitmap.allocationByteCount <= 8 * 1024 * 1024)
            val canvas = Canvas(bitmap)
            canvas.concat(requireNotNull(transform))
            // Each two-pixel line encodes the absolute page row. A repeated, skipped,
            // or incorrectly scaled partial band will corrupt the decoded sequence.
            repeat(height / 2) { y ->
                paint.color = Color.rgb(y and 255, y shr 8, 0)
                canvas.drawRect(0f, y.toFloat(), width / 2f, y + 1f, paint)
            }
        }
        assertTrue(renders > 1)
        assertTrue(requireNotNull(band).isRecycled)
        val image = requireNotNull(file.inputStream().use { BitmapFactory.decodeStream(it) })
        try {
            assertEquals(width, image.width)
            assertEquals(height, image.height)
            repeat(height) { y ->
                val row = y / 2
                assertEquals("row $y", Color.rgb(row and 255, row shr 8, 0), image.getPixel(width - 1, y))
            }
        } finally {
            image.recycle()
        }
        DataInputStream(file.inputStream()).use { input ->
            input.skipBytes(8)
            while (true) {
                val length = input.readInt()
                val type = input.readInt()
                if (type == 0x70485973) { // pHYs
                    assertEquals(ImageDpiMetadata.pixelsPerMeter(600), input.readInt())
                    assertEquals(ImageDpiMetadata.pixelsPerMeter(600), input.readInt())
                    assertEquals(1, input.readUnsignedByte())
                    break
                }
                input.skipBytes(length + 4)
            }
        }
    }

    @Test fun cancellationReleasesTheBandBeforeAnotherPageCanStart() {
        var band: Bitmap? = null
        assertThrows(CancellationException::class.java) {
            PdfPageImageEncoder.write(temp.newFile(), ImageFormat.PNG, 600, 6600, 10200, 792, 1224,
                checkpoint = { if (band != null) throw CancellationException() },
            ) { bitmap, _ -> band = bitmap }
        }
        assertTrue(requireNotNull(band).isRecycled)
    }

    @Test fun webpRemainsWebpWithDensityInTheStagedFile() {
        val file = temp.newFile("page.webp")
        PdfPageImageEncoder.write(file, ImageFormat.WEBP, 300, 200, 256, 100, 128, {}) { bitmap, transform ->
            assertEquals(null, transform)
            bitmap.eraseColor(Color.GREEN)
        }
        val exif = ExifInterface(file)
        assertEquals(300.0, exif.getAttributeDouble(ExifInterface.TAG_X_RESOLUTION, 0.0), 0.01)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        file.inputStream().use { BitmapFactory.decodeStream(it, null, bounds) }
        assertEquals("image/webp", bounds.outMimeType)
        assertEquals(200, bounds.outWidth)
        assertEquals(256, bounds.outHeight)
    }
}
