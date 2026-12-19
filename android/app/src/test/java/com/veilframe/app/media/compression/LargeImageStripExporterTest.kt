package com.veilframe.app.media.compression

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import androidx.exifinterface.media.ExifInterface
import com.veilframe.app.media.ImageEditState
import com.veilframe.app.media.ImageOutputConfig
import com.veilframe.app.privacy.PiiClass
import com.veilframe.app.privacy.PiiDetection
import com.veilframe.app.privacy.PiiRedactionStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class LargeImageStripExporterTest {

    @Test
    fun compactTargetExportFromLargeSourceHonorsExifOrientationAndEdits() {
        val ctx = RuntimeEnvironment.getApplication()
        val src = File(ctx.cacheDir, "strip_src_ori6.jpg")
        val out = File(ctx.cacheDir, "strip_out_compact.png")
        try {
            // Raw 160x80 JPEG with EXIF Orientation 6 -> display 80x160
            val raw = Bitmap.createBitmap(160, 80, Bitmap.Config.ARGB_8888)
            val c = Canvas(raw)
            c.drawColor(Color.WHITE)
            val p = Paint().apply { color = Color.RED }
            c.drawRect(0f, 0f, 40f, 40f, p) // Raw TL -> Upright TR after 90 CW
            src.outputStream().use { raw.compress(Bitmap.CompressFormat.JPEG, 100, it) }
            raw.recycle()
            ExifInterface(src.absolutePath).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
                saveAttributes()
            }

            // Redact upright TR box and resize to 40x80
            val state = ImageEditState(
                resizeWidth = 40,
                resizeHeight = 80,
                piiDetections = listOf(PiiDetection(RectF(40f, 0f, 80f, 40f), PiiClass.FACE, 0.99f)),
                piiRedactionStyle = PiiRedactionStyle.SOLID_BLACK
            )
            val res = LargeImageStripExporter.export(
                srcFile = src,
                outFile = out,
                editState = state,
                outputConfig = ImageOutputConfig(format = "PNG"),
                expectedWidth = 80,
                expectedHeight = 160
            )
            assertTrue("Expected strip export success, got ${res.error}", res.success)
            val decoded = requireNotNull(BitmapFactory.decodeFile(out.absolutePath))
            assertEquals(40, decoded.width)
            assertEquals(80, decoded.height)
            // Redacted upright TR -> (30, 10) must be black; upright BL (10, 70) stays white
            assertEquals(Color.BLACK, decoded.getPixel(30, 10))
            assertEquals(Color.WHITE, decoded.getPixel(10, 70))
            decoded.recycle()
        } finally {
            src.delete()
            out.delete()
        }
    }

    @Test
    fun streamingPngAndBmpEncodersPreserveOrientationAndRotationWithoutFullOutputAllocation() {
        val ctx = RuntimeEnvironment.getApplication()
        val src = File(ctx.cacheDir, "strip_src_ori8.png")
        val outBmp = File(ctx.cacheDir, "strip_out_direct.bmp")
        val outPng = File(ctx.cacheDir, "strip_out_direct.png")
        try {
            // 120x60 PNG (supports BitmapRegionDecoder cleanly on Robolectric)
            val raw = Bitmap.createBitmap(120, 60, Bitmap.Config.ARGB_8888)
            val c = Canvas(raw)
            c.drawColor(Color.WHITE)
            c.drawRect(0f, 0f, 30f, 30f, Paint().apply { color = Color.BLUE })
            src.outputStream().use { raw.compress(Bitmap.CompressFormat.PNG, 100, it) }
            raw.recycle()

            val geometry = LargeImageStripExporter.planGeometry(
                120, 60,
                ImageEditState(rotationAngle = 90f),
                ImageOutputConfig(format = "BMP")
            )
            assertEquals(60, geometry.outWidth)
            assertEquals(120, geometry.outHeight)

            val resBmp = LargeImageStripExporter.export(
                srcFile = src,
                outFile = outBmp,
                editState = ImageEditState(rotationAngle = 90f),
                outputConfig = ImageOutputConfig(format = "BMP"),
                expectedWidth = 120,
                expectedHeight = 60,
                forceStreamed = true
            )
            assertTrue("Expected BMP export success, got ${resBmp.error}", resBmp.success)
            assertTrue(ImageContainerContract.matches(outBmp, ImageFormatEncoder.Format.BMP))
            val reopenedBmp = requireNotNull(BitmapFactory.decodeFile(outBmp.absolutePath))
            assertEquals(60, reopenedBmp.width)
            assertEquals(120, reopenedBmp.height)
            // After 90 deg CW rotation of 120x60, TL blue rect moved to TR (45, 15)
            assertEquals(Color.BLUE, reopenedBmp.getPixel(45, 15))
            reopenedBmp.recycle()

            val resPng = LargeImageStripExporter.export(
                srcFile = src,
                outFile = outPng,
                editState = ImageEditState(rotationAngle = 90f, watermarkText = "VF"),
                outputConfig = ImageOutputConfig(format = "PNG"),
                expectedWidth = 120,
                expectedHeight = 60,
                forceStreamed = true
            )
            assertTrue("Expected PNG export success, got ${resPng.error}", resPng.success)
            assertTrue(ImageContainerContract.matches(outPng, ImageFormatEncoder.Format.PNG))
            val reopenedPng = requireNotNull(BitmapFactory.decodeFile(outPng.absolutePath))
            assertEquals(60, reopenedPng.width)
            assertEquals(120, reopenedPng.height)
            assertEquals(Color.BLUE, reopenedPng.getPixel(45, 15))
            reopenedPng.recycle()

            val outTiff = File(ctx.cacheDir, "strip_out_direct.tiff")
            try {
                assertTrue(LargeImageStripExporter.supportsDirectStreamingFormat(ImageFormatEncoder.Format.TIFF))
                val resTiff = LargeImageStripExporter.export(
                    srcFile = src,
                    outFile = outTiff,
                    editState = ImageEditState(rotationAngle = 90f, watermarkText = "VF"),
                    outputConfig = ImageOutputConfig(format = "TIFF"),
                    expectedWidth = 120,
                    expectedHeight = 60,
                    forceStreamed = true
                )
                assertTrue("Expected TIFF export success, got ${resTiff.error}", resTiff.success)
                assertTrue(ImageContainerContract.matches(outTiff, ImageFormatEncoder.Format.TIFF))
                StreamingTiff.verify(outTiff, 60, 120, expectedAlpha = true)
            } finally {
                outTiff.delete()
            }
        } finally {
            src.delete()
            outBmp.delete()
            outPng.delete()
        }
    }
}
