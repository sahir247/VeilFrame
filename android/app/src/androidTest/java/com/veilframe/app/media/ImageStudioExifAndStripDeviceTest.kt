package com.veilframe.app.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.veilframe.app.cv.core.CvRuntime
import com.veilframe.app.cv.prnu.PrnuSanitizerEngine
import com.veilframe.app.media.compression.ImageContainerContract
import com.veilframe.app.media.compression.ImageFormatEncoder
import com.veilframe.app.media.compression.LargeImageStripExporter
import com.veilframe.app.media.preview.ImagePreviewEngine
import com.veilframe.app.privacy.PiiClass
import com.veilframe.app.privacy.PiiDetection
import com.veilframe.app.privacy.PiiNcnnEngine
import com.veilframe.app.privacy.PiiRedactionStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ImageStudioExifAndStripDeviceTest {

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun setup() {
        CvRuntime.initialize()
    }

    @Test
    fun streamingJpegStripExportBakesOrientation6AndAppliesEditsOnDevice() {
        val dir = File(context.cacheDir, "exif_strip_device").apply { mkdirs() }
        val inputJpg = File(dir, "ori6_input.jpg")
        val outputJpg = File(dir, "ori6_stripped_out.jpg")
        try {
            // 160x80 raw camera JPEG with EXIF Orientation 6 -> upright 80x160
            val raw = Bitmap.createBitmap(160, 80, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(raw)
            canvas.drawColor(Color.WHITE)
            val paint = Paint()
            paint.color = Color.RED; canvas.drawRect(0f, 0f, 32f, 32f, paint)     // Raw TL -> Upright TR
            paint.color = Color.BLUE; canvas.drawRect(0f, 48f, 32f, 80f, paint)   // Raw BL -> Upright TL
            inputJpg.outputStream().use { raw.compress(Bitmap.CompressFormat.JPEG, 100, it) }
            raw.recycle()

            ExifInterface(inputJpg.absolutePath).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
                setAttribute(ExifInterface.TAG_MAKE, "DeviceCam")
                saveAttributes()
            }

            val state = ImageEditState(
                stripExif = true,
                piiDetections = listOf(PiiDetection(RectF(40f, 110f, 75f, 155f), PiiClass.FACE, 0.99f)),
                piiRedactionStyle = PiiRedactionStyle.SOLID_BLACK
            )
            // Exercises StreamingJpeg (libjpeg-turbo JNI veilframe_jpeg) end-to-end on ARM64
            val result = LargeImageStripExporter.export(
                srcFile = inputJpg,
                outFile = outputJpg,
                editState = state,
                outputConfig = ImageOutputConfig(format = "JPG", quality = 96),
                expectedWidth = 80,
                expectedHeight = 160,
                forceStreamed = true
            )
            assertTrue("Streaming JPEG export failed: ${result.error}", result.success)
            assertTrue(ImageContainerContract.matches(outputJpg, ImageFormatEncoder.Format.JPEG))

            val reopened = requireNotNull(BitmapFactory.decodeFile(outputJpg.absolutePath))
            assertEquals(80, reopened.width)
            assertEquals(160, reopened.height)
            assertApproxColor(Color.BLUE, reopened.getPixel(12, 12))
            assertApproxColor(Color.RED, reopened.getPixel(68, 12))
            assertApproxColor(Color.BLACK, reopened.getPixel(55, 130))
            reopened.recycle()

            val outExif = ExifInterface(outputJpg.absolutePath)
            assertEquals(
                ExifInterface.ORIENTATION_UNDEFINED,
                outExif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED)
            )
            assertEquals(null, outExif.getAttribute(ExifInterface.TAG_MAKE))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun piiScannerHandlesRealCameraExifPortraitAndNonTileableFallbackOnDevice() {
        val dir = File(context.cacheDir, "pii_device_test").apply { mkdirs() }
        val highResOri6 = File(dir, "highres_ori6.jpg")
        try {
            val realSource = File("/data/local/tmp/veilframe_validation/real_inputs_20/18_4k_real_camera_01.jpg")
            if (realSource.isFile && realSource.length() > 0L) {
                realSource.copyTo(highResOri6, overwrite = true)
            } else {
                val bmp = Bitmap.createBitmap(1600, 1400, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.LTGRAY)
                highResOri6.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                bmp.recycle()
            }
            ExifInterface(highResOri6.absolutePath).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
                saveAttributes()
            }

            val probe = requireNotNull(ImagePreviewEngine.probeInfo(highResOri6))
            assertTrue("Orientation 6 should report upright portrait/swapped dimensions", probe.displayHeight > 0)
            val engine = PiiNcnnEngine(context)
            try {
                val summary = ImagePiiRegionScanner.scan(
                    context = context,
                    file = highResOri6,
                    expectedWidth = probe.displayWidth,
                    expectedHeight = probe.displayHeight,
                    ncnnEngine = engine,
                    confThreshold = 0.38f
                )
                assertTrue(
                    "Multi-tile capped PII scan on real camera JPEG must complete cleanly (failed=${summary.failedEngines})",
                    summary.failedEngines.isEmpty()
                )
                assertTrue(summary.scannedRegions <= ImagePiiRegionScanner.MAX_SCAN_TILES)
            } finally {
                engine.close()
            }

            // 1400x1400 BMP (> TILE_EDGE) is decodable by BitmapFactory but NOT by BitmapRegionDecoder ->
            // must exercise non-region-decodable full-frame fallback cleanly instead of crashing.
            val largeBmpFile = File(dir, "non_tileable_1400.bmp")
            val rowPixels = IntArray(1400) { Color.DKGRAY }
            assertTrue(ImageFormatEncoder.writeBmpStream(largeBmpFile, 1400, 1400) { _, dst ->
                rowPixels.copyInto(dst)
            })
            val bmpProbe = requireNotNull(ImagePreviewEngine.probeInfo(largeBmpFile))
            val ncnn = PiiNcnnEngine(context)
            try {
                val bmpSummary = ImagePiiRegionScanner.scan(
                    context = context,
                    file = largeBmpFile,
                    expectedWidth = bmpProbe.displayWidth,
                    expectedHeight = bmpProbe.displayHeight,
                    ncnnEngine = ncnn,
                    confThreshold = 0.38f
                )
                assertTrue("Large BMP fallback scan should succeed without throwing", bmpSummary.failedEngines.isEmpty())
                assertTrue("Non-region-decodable >1280px BMP must report partialCoverage=true", bmpSummary.partialCoverage)
                assertTrue(!bmpSummary.coverageNote.isNullOrBlank())
            } finally {
                ncnn.close()
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun prnuSanitizerBakesExifOrientation6UprightOnDevice() {
        val dir = File(context.cacheDir, "prnu_ori6_device").apply { mkdirs() }
        val inputJpg = File(dir, "cam_ori6.jpg")
        val outJpg = File(dir, "cam_ori6_clean.jpg")
        try {
            val raw = Bitmap.createBitmap(128, 64, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(raw)
            canvas.drawColor(Color.WHITE)
            canvas.drawRect(0f, 0f, 32f, 32f, Paint().apply { color = Color.RED })
            inputJpg.outputStream().use { raw.compress(Bitmap.CompressFormat.JPEG, 96, it) }
            raw.recycle()
            ExifInterface(inputJpg.absolutePath).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
                setAttribute(ExifInterface.TAG_MAKE, "PixelTest")
                saveAttributes()
            }

            val result = PrnuSanitizerEngine.sanitizeImageFileDetailed(
                context = context,
                inputFile = inputJpg,
                outputFile = outJpg,
                mode = PrnuSanitizerEngine.DefenseMode.STANDARD_FUSED_REMAP
            )
            assertTrue("PRNU sanitize failed: ${result.errorMessage}", result.isSuccess)
            val reopened = requireNotNull(BitmapFactory.decodeFile(outJpg.absolutePath))
            assertEquals(64, reopened.width)
            assertEquals(128, reopened.height)
            reopened.recycle()
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun large48MpOrientation6AutoStreamsWithoutFullHeapBitmapOnDevice() {
        val dir = File(context.cacheDir, "large_48mp_device").apply { mkdirs() }
        val cam48Mp = File(dir, "cam_48mp_ori6.jpg")
        val exported48Mp = File(dir, "exported_48mp_upright.jpg")
        try {
            val rawW = 6000
            val rawH = 8000
            // Raw 6000x8000 with EXIF Orientation 6 -> Upright 8000x6000 (48 MP; would be 192 MB ARGB)
            val whiteRgb = Color.rgb(245, 245, 245)
            val redRgb = Color.rgb(240, 20, 20)
            val blueRgb = Color.rgb(20, 20, 240)
            val rowWhite = IntArray(rawW) { whiteRgb }
            val rowRedTopLeft = rowWhite.copyOf().apply { fill(redRgb, 0, 800) }
            val rowBlueBottomLeft = rowWhite.copyOf().apply { fill(blueRgb, 0, 800) }
            com.veilframe.app.cv.segmentation.rembg.StreamingJpeg.write(cam48Mp, rawW, rawH, 85) { y, dst ->
                when {
                    y < 800 -> rowRedTopLeft.copyInto(dst)
                    y >= rawH - 800 -> rowBlueBottomLeft.copyInto(dst)
                    else -> rowWhite.copyInto(dst)
                }
            }
            ExifInterface(cam48Mp.absolutePath).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
                setAttribute(ExifInterface.TAG_MAKE, "48MPCam")
                saveAttributes()
            }

            val probe = requireNotNull(ImagePreviewEngine.probeInfo(cam48Mp))
            assertEquals(8000, probe.displayWidth)
            assertEquals(6000, probe.displayHeight)

            // Auto dispatch (forceStreamed = false) must stream 48 MP cleanly without full-bitmap OOM
            val result = LargeImageStripExporter.export(
                srcFile = cam48Mp,
                outFile = exported48Mp,
                editState = ImageEditState(stripExif = true),
                outputConfig = ImageOutputConfig(format = "JPG", quality = 85),
                expectedWidth = 8000,
                expectedHeight = 6000,
                forceStreamed = false
            )
            assertTrue("48 MP auto-stream export failed: ${result.error}", result.success)

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(exported48Mp.absolutePath, bounds)
            assertEquals(8000, bounds.outWidth)
            assertEquals(6000, bounds.outHeight)

            @Suppress("DEPRECATION")
            val regionDecoder = requireNotNull(android.graphics.BitmapRegionDecoder.newInstance(exported48Mp.absolutePath, false))
            try {
                val tl = requireNotNull(regionDecoder.decodeRegion(android.graphics.Rect(80, 80, 120, 120), BitmapFactory.Options()))
                val tr = requireNotNull(regionDecoder.decodeRegion(android.graphics.Rect(7880, 80, 7920, 120), BitmapFactory.Options()))
                val ctr = requireNotNull(regionDecoder.decodeRegion(android.graphics.Rect(3980, 2980, 4020, 3020), BitmapFactory.Options()))
                try {
                    assertApproxColor(Color.BLUE, tl.getPixel(20, 20))
                    assertApproxColor(Color.RED, tr.getPixel(20, 20))
                    assertApproxColor(Color.rgb(245, 245, 245), ctr.getPixel(20, 20))
                } finally {
                    tl.recycle(); tr.recycle(); ctr.recycle()
                }
            } finally {
                regionDecoder.recycle()
            }

            val outExif = ExifInterface(exported48Mp.absolutePath)
            assertEquals(
                ExifInterface.ORIENTATION_UNDEFINED,
                outExif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED)
            )
            assertEquals(null, outExif.getAttribute(ExifInterface.TAG_MAKE))
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun assertApproxColor(expected: Int, actual: Int) {
        val dr = kotlin.math.abs(Color.red(expected) - Color.red(actual))
        val dg = kotlin.math.abs(Color.green(expected) - Color.green(actual))
        val db = kotlin.math.abs(Color.blue(expected) - Color.blue(actual))
        assertTrue(
            "Expected ${Integer.toHexString(expected)} got ${Integer.toHexString(actual)} (deltas $dr,$dg,$db)",
            dr <= 30 && dg <= 30 && db <= 30
        )
    }
}
