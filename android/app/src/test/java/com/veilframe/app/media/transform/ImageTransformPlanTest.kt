package com.veilframe.app.media.transform

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import androidx.exifinterface.media.ExifInterface
import com.veilframe.app.media.ImageEditState
import com.veilframe.app.media.ImageOutputConfig
import com.veilframe.app.media.compression.ImageCompressionEngine
import com.veilframe.app.media.preview.ImagePreviewEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
class ImageTransformPlanTest {

    @Test
    fun testPassportPresetPlanEnforcement() {
        val state = ImageEditState()
        state.cropAspect = "Passport (600×600)"

        val outputConfig = ImageOutputConfig()
        outputConfig.format = "JPG"
        outputConfig.quality = 90

        val plan = ImageTransformEngine.calculateTransformPlan(
            origFullW = 4000,
            origFullH = 3000,
            state = state,
            outputConfig = outputConfig
        )

        assertEquals(600, plan.targetWidth)
        assertEquals(600, plan.targetHeight)
        assertEquals("JPG", plan.outputFormat)
        assertEquals(90, plan.quality)
        assertEquals(OrientationPolicy.NORMALIZE_EXIF, plan.orientationPolicy)
        assertEquals(MetadataPolicy.STRIP_ALL, plan.metadataPolicy)

        assertNotNull(plan.cropRect)
        val rect = plan.cropRect!!
        assertEquals(0.125f, rect.left, 0.001f)
        assertEquals(0.0f, rect.top, 0.001f)
        assertEquals(0.875f, rect.right, 0.001f)
        assertEquals(1.0f, rect.bottom, 0.001f)
        assertTrue(plan.isCropped)
        assertTrue(plan.hasGeometricTransform)
    }

    @Test
    fun testDefaultPlanNoTransform() {
        val state = ImageEditState()
        val outputConfig = ImageOutputConfig()

        val plan = ImageTransformEngine.calculateTransformPlan(
            origFullW = 1920,
            origFullH = 1080,
            state = state,
            outputConfig = outputConfig
        )

        assertEquals(1920, plan.targetWidth)
        assertEquals(1080, plan.targetHeight)
        assertEquals(0f, plan.rotationDegrees, 0.001f)
        assertEquals(false, plan.flipH)
        assertEquals(false, plan.flipV)
        assertEquals(OrientationPolicy.NORMALIZE_EXIF, plan.orientationPolicy)
    }

    @Test
    fun orientation6FixtureBakesRotatedPixelsIntoPreviewAndStrippedExport() {
        val ctx = RuntimeEnvironment.getApplication()
        val inputJpg = File(ctx.cacheDir, "exif_ori6_test.jpg")
        val outputJpg = File(ctx.cacheDir, "exif_ori6_out.jpg")
        try {
            // Raw 80x40 camera sensor JPEG with 4 distinctly colored corner blocks:
            // Raw TL=RED, TR=GREEN, BR=YELLOW, BL=BLUE
            val raw = Bitmap.createBitmap(80, 40, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(raw)
            canvas.drawColor(Color.WHITE)
            val paint = Paint()
            paint.color = Color.RED; canvas.drawRect(0f, 0f, 16f, 16f, paint)
            paint.color = Color.GREEN; canvas.drawRect(64f, 0f, 80f, 16f, paint)
            paint.color = Color.YELLOW; canvas.drawRect(64f, 24f, 80f, 40f, paint)
            paint.color = Color.BLUE; canvas.drawRect(0f, 24f, 16f, 40f, paint)

            inputJpg.outputStream().use { raw.compress(Bitmap.CompressFormat.JPEG, 100, it) }
            raw.recycle()

            ExifInterface(inputJpg.absolutePath).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
                setAttribute(ExifInterface.TAG_MAKE, "TestCamera")
                saveAttributes()
            }

            val probe = requireNotNull(ImagePreviewEngine.probeInfo(inputJpg))
            assertEquals(80, probe.rawWidth)
            assertEquals(40, probe.rawHeight)
            // Orientation 6 swaps sensor 80x40 into upright 40x80
            assertEquals(40, probe.displayWidth)
            assertEquals(80, probe.displayHeight)
            assertEquals(ExifInterface.ORIENTATION_ROTATE_90, probe.exifOrientation)

            val preview = requireNotNull(ImagePreviewEngine.decodePreviewBitmap(inputJpg, maxDim = 1280))
            assertEquals(40, preview.width)
            assertEquals(80, preview.height)
            // After 90 deg CW rotation of 80x40 -> 40x80:
            // Raw BL (BLUE) -> Upright TL (4, 4)
            // Raw TL (RED)  -> Upright TR (35, 4)
            // Raw TR (GREEN)-> Upright BR (35, 75)
            // Raw BR (YELLOW)->Upright BL (4, 75)
            assertApproxColor(Color.BLUE, preview.getPixel(4, 4))
            assertApproxColor(Color.RED, preview.getPixel(35, 4))
            assertApproxColor(Color.GREEN, preview.getPixel(35, 75))
            assertApproxColor(Color.YELLOW, preview.getPixel(4, 75))
            preview.recycle()

            val full = requireNotNull(ImagePreviewEngine.decodeFullResolutionExact(inputJpg))
            assertEquals(40, full.width)
            assertEquals(80, full.height)
            val transformed = ImageTransformEngine.transform(full, ImageEditState(), full.width, full.height, useFullRes = true)
            val result = ImageCompressionEngine.compress(
                srcFile = inputJpg,
                outFile = outputJpg,
                editState = ImageEditState(stripExif = true),
                outputConfig = ImageOutputConfig(format = "JPG", quality = 98),
                processedBitmap = transformed
            )
            assertTrue(result.success)
            if (transformed !== full) transformed.recycle()
            full.recycle()

            // Reopen raw exported JPEG with zero orientation assistance:
            // it MUST now be 40x80 physically, have upright pixel blocks, and stripped EXIF!
            val reopened = requireNotNull(BitmapFactory.decodeFile(outputJpg.absolutePath))
            assertEquals(40, reopened.width)
            assertEquals(80, reopened.height)
            assertApproxColor(Color.BLUE, reopened.getPixel(4, 4))
            assertApproxColor(Color.RED, reopened.getPixel(35, 4))
            assertApproxColor(Color.GREEN, reopened.getPixel(35, 75))
            assertApproxColor(Color.YELLOW, reopened.getPixel(4, 75))
            reopened.recycle()

            val outExif = ExifInterface(outputJpg.absolutePath)
            assertEquals(
                ExifInterface.ORIENTATION_UNDEFINED,
                outExif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED)
            )
            assertEquals(null, outExif.getAttribute(ExifInterface.TAG_MAKE))
        } finally {
            inputJpg.delete()
            outputJpg.delete()
        }
    }

    @Test
    fun allEightExifOrientationsMapBijectivelyAndAgreeBetweenMatrixAndRasterGeometry() {
        val rawW = 12
        val rawH = 8
        val raw = Bitmap.createBitmap(rawW, rawH, Bitmap.Config.ARGB_8888)
        for (y in 0 until rawH) {
            for (x in 0 until rawW) {
                raw.setPixel(x, y, Color.rgb(x * 20, y * 30, (x + y) * 10))
            }
        }
        try {
            for (ori in 1..8) {
                val oriented = ExifOrientationTransform.applyToBitmap(raw, ori, recycleSource = false)
                val geo = ExifRasterGeometry(rawW, rawH, ori)
                assertEquals(geo.width, oriented.width)
                assertEquals(geo.height, oriented.height)
                for (y in 0 until geo.height) {
                    for (x in 0 until geo.width) {
                        val rx = geo.rawX(x, y)
                        val ry = geo.rawY(x, y)
                        assertEquals(
                            "Mismatch at ori=$ori ($x,$y)->raw($rx,$ry)",
                            raw.getPixel(rx, ry),
                            oriented.getPixel(x, y)
                        )
                    }
                }
                if (oriented !== raw) oriented.recycle()
            }
        } finally {
            raw.recycle()
        }
    }

    private fun assertApproxColor(expected: Int, actual: Int) {
        val dr = kotlin.math.abs(Color.red(expected) - Color.red(actual))
        val dg = kotlin.math.abs(Color.green(expected) - Color.green(actual))
        val db = kotlin.math.abs(Color.blue(expected) - Color.blue(actual))
        assertTrue(
            "Expected ${Integer.toHexString(expected)} got ${Integer.toHexString(actual)} (deltas $dr,$dg,$db)",
            dr <= 25 && dg <= 25 && db <= 25
        )
    }
}
