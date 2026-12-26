package com.veilframe.app.validation

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.veilframe.app.cv.core.CvRuntime
import com.veilframe.app.media.ImageEditState
import com.veilframe.app.media.ImageOutputConfig
import com.veilframe.app.media.ImagePiiRegionScanner
import com.veilframe.app.media.compression.ImageContainerContract
import com.veilframe.app.media.compression.ImageFormatEncoder
import com.veilframe.app.media.compression.LargeImageStripExporter
import com.veilframe.app.media.compression.StreamingTiff
import com.veilframe.app.media.preview.ImagePreviewEngine
import com.veilframe.app.pdf.operations.OfficeConverter
import com.veilframe.app.pdf.operations.PptxTextLayout
import com.veilframe.app.privacy.PiiNcnnEngine
import com.veilframe.app.privacy.VideoMetadataSanitizer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileInputStream
import kotlin.math.abs

/**
 * End-to-end physical-device validation using real camera photos, real camera video,
 * and real user Office documents (zero synthetic media inputs).
 */
@RunWith(AndroidJUnit4::class)
class RealMediaEndToEndDeviceTest {

    companion object {
        private const val TAG = "VeilFrame.RealMediaE2E"
        private val REAL_DIR = File("/data/local/tmp/veilframe_validation/real_camera")
        private val REAL_50MP_PHOTO = File(REAL_DIR, "IMG20260417234514.jpg")
        private val REAL_ORI6_PHOTO = File(REAL_DIR, "image_ori6_real.jpg")
        private val REAL_VIDEO = File(REAL_DIR, "VID20260620000550.mp4")
        private val REAL_DOCX = File(REAL_DIR, "Resume_Draft.docx")
        private val REAL_XLSX = File(REAL_DIR, "GMSPP9459J_ITR_Status.xlsx")
    }

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun evidenceDir(): File =
        File(requireNotNull(context.getExternalFilesDir(null)), "real_io_evidence").apply { mkdirs() }

    @Before
    fun setUp() {
        CvRuntime.requireAvailable()
    }

    @Test
    fun real50MpCameraPhotoExportsValidDeflateTiffAndStrippedJpegWithoutOom() {
        assertTrue("Missing real 50 MP camera photo: ${REAL_50MP_PHOTO.absolutePath}", REAL_50MP_PHOTO.isFile)
        val probe = requireNotNull(ImagePreviewEngine.probeInfo(REAL_50MP_PHOTO))
        assertEquals(8192, probe.displayWidth)
        assertEquals(6144, probe.displayHeight)
        assertTrue(LargeImageStripExporter.supportsDirectStreamingFormat(ImageFormatEncoder.Format.TIFF))
        assertFalse(LargeImageStripExporter.supportsDirectStreamingFormat(ImageFormatEncoder.Format.WEBP))

        val outDir = evidenceDir()
        val outTiff = File(outDir, "IMG20260417234514_50mp_out.tiff")
        val outJpg = File(outDir, "IMG20260417234514_50mp_out.jpg")
        outTiff.delete()
        outJpg.delete()

        val tTiff0 = System.currentTimeMillis()
        val tiffRes = LargeImageStripExporter.export(
            srcFile = REAL_50MP_PHOTO,
            outFile = outTiff,
            editState = ImageEditState(stripExif = true),
            outputConfig = ImageOutputConfig(format = "TIFF"),
            expectedWidth = 8192,
            expectedHeight = 6144
        )
        val tTiffMs = System.currentTimeMillis() - tTiff0
        assertTrue("50 MP TIFF streaming export failed: ${tiffRes.error}", tiffRes.success)
        assertTrue("50 MP TIFF must exist", outTiff.isFile && outTiff.length() > 10_000_000L)
        StreamingTiff.verify(outTiff, 8192, 6144, expectedAlpha = true)

        val tJpg0 = System.currentTimeMillis()
        val jpgRes = LargeImageStripExporter.export(
            srcFile = REAL_50MP_PHOTO,
            outFile = outJpg,
            editState = ImageEditState(stripExif = true),
            outputConfig = ImageOutputConfig(format = "JPG", quality = 92),
            expectedWidth = 8192,
            expectedHeight = 6144
        )
        val tJpgMs = System.currentTimeMillis() - tJpg0
        assertTrue("50 MP JPEG streaming export failed: ${jpgRes.error}", jpgRes.success)
        assertTrue(ImageContainerContract.matches(outJpg, ImageFormatEncoder.Format.JPEG))

        val outExif = ExifInterface(outJpg.absolutePath)
        assertEquals(null, outExif.getAttribute(ExifInterface.TAG_MAKE))
        assertEquals(null, outExif.getAttribute(ExifInterface.TAG_MODEL))
        assertEquals(null, outExif.getAttribute(ExifInterface.TAG_DATETIME))
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(outJpg.absolutePath, bounds)
        assertEquals(8192, bounds.outWidth)
        assertEquals(6144, bounds.outHeight)

        Log.i(
            TAG,
            "REAL_50MP input=${REAL_50MP_PHOTO.length()}B (${probe.displayWidth}x${probe.displayHeight}) -> " +
                "tiff=${outTiff.length()}B (${tTiffMs}ms), jpg=${outJpg.length()}B (${tJpgMs}ms)"
        )
    }

    @Test
    fun realOrientation6PhonePhotoBakesUprightAndScansPii() {
        assertTrue("Missing real Ori-6 photo: ${REAL_ORI6_PHOTO.absolutePath}", REAL_ORI6_PHOTO.isFile)
        val inExif = ExifInterface(REAL_ORI6_PHOTO.absolutePath)
        assertEquals(
            ExifInterface.ORIENTATION_ROTATE_90,
            inExif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        )
        val probe = requireNotNull(ImagePreviewEngine.probeInfo(REAL_ORI6_PHOTO))
        assertEquals(1440, probe.displayWidth)
        assertEquals(1920, probe.displayHeight)

        val engine = PiiNcnnEngine(context)
        val scanSummary = try {
            ImagePiiRegionScanner.scan(
                context = context,
                file = REAL_ORI6_PHOTO,
                expectedWidth = probe.displayWidth,
                expectedHeight = probe.displayHeight,
                ncnnEngine = engine,
                confThreshold = 0.38f
            )
        } finally {
            engine.close()
        }
        assertTrue("PII scan reported failed engines: ${scanSummary.failedEngines}", scanSummary.failedEngines.isEmpty())

        val outFile = File(evidenceDir(), "image_ori6_upright_out.jpg")
        outFile.delete()
        val res = LargeImageStripExporter.export(
            srcFile = REAL_ORI6_PHOTO,
            outFile = outFile,
            editState = ImageEditState(stripExif = true),
            outputConfig = ImageOutputConfig(format = "JPG", quality = 94),
            expectedWidth = 1440,
            expectedHeight = 1920,
            forceStreamed = true
        )
        assertTrue("Real Ori-6 export failed: ${res.error}", res.success)

        val decodedBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(outFile.absolutePath, decodedBounds)
        assertEquals("Pixels must be baked upright portrait width=1440", 1440, decodedBounds.outWidth)
        assertEquals("Pixels must be baked upright portrait height=1920", 1920, decodedBounds.outHeight)

        val outExif = ExifInterface(outFile.absolutePath)
        assertEquals(
            ExifInterface.ORIENTATION_UNDEFINED,
            outExif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED)
        )
        assertEquals(null, outExif.getAttribute(ExifInterface.TAG_MAKE))
        assertEquals(null, outExif.getAttribute(ExifInterface.TAG_MODEL))

        Log.i(
            TAG,
            "REAL_ORI6 input=${REAL_ORI6_PHOTO.length()}B raw=1920x1440 ori=6 (${inExif.getAttribute(ExifInterface.TAG_MODEL)}) -> " +
                "out=${outFile.length()}B decoded=${decodedBounds.outWidth}x${decodedBounds.outHeight} ori=0 tiles=${scanSummary.scannedRegions} detections=${scanSummary.detections.size}"
        )
    }

    @Test
    fun realCameraVideoHardwareMediaCodecPrnuSanitizesAndStripsMetadata() {
        assertTrue("Missing real camera video: ${REAL_VIDEO.absolutePath}", REAL_VIDEO.isFile)

        val outDir = evidenceDir()
        val outKeepAudio = File(outDir, "VID20260620000550_hw_prnu_audio.mp4").apply { delete() }
        val outMuted = File(outDir, "VID20260620000550_hw_prnu_muted.mp4").apply { delete() }

        val tAudio0 = System.currentTimeMillis()
        val resKeepAudio = VideoMetadataSanitizer.cleanVideoDetailed(
            inputPath = REAL_VIDEO.absolutePath,
            outputPath = outKeepAudio.absolutePath,
            noiseLevel = "medium",
            scrubAudio = false,
            stripExif = true
        )
        val tAudioMs = System.currentTimeMillis() - tAudio0
        assertTrue("HW PRNU sanitize (keep audio) failed: ${resKeepAudio.errorMessage}", resKeepAudio.isSuccess)
        assertTrue(
            "Expected hardware MediaCodec backend (c2.* / OMX.*) on device, got ${resKeepAudio.encoderBackend}",
            resKeepAudio.encoderBackend?.let {
                it != "ffmpeg-sw" && (it.startsWith("c2.") || it.startsWith("OMX."))
            } == true
        )
        assertTrue(outKeepAudio.isFile && outKeepAudio.length() > 100_000L)

        val tMuted0 = System.currentTimeMillis()
        val resMuted = VideoMetadataSanitizer.cleanVideoDetailed(
            inputPath = REAL_VIDEO.absolutePath,
            outputPath = outMuted.absolutePath,
            noiseLevel = "medium",
            scrubAudio = true,
            stripExif = true
        )
        val tMutedMs = System.currentTimeMillis() - tMuted0
        assertTrue("HW PRNU sanitize (muted) failed: ${resMuted.errorMessage}", resMuted.isSuccess)
        assertTrue(
            "Expected hardware MediaCodec backend on muted pass, got ${resMuted.encoderBackend}",
            resMuted.encoderBackend?.let {
                it != "ffmpeg-sw" && (it.startsWith("c2.") || it.startsWith("OMX."))
            } == true
        )
        assertTrue(outMuted.isFile && outMuted.length() > 100_000L)

        val srcInfo = inspectVideo(REAL_VIDEO)
        val audioOutInfo = inspectVideo(outKeepAudio)
        val mutedOutInfo = inspectVideo(outMuted)

        assertEquals("Upright width mismatch", 480, audioOutInfo.displayWidth)
        assertEquals("Upright height mismatch", 720, audioOutInfo.displayHeight)
        assertTrue("Audio track must be preserved when scrubAudio=false", audioOutInfo.hasAudio)
        assertFalse("Audio track must be removed when scrubAudio=true", mutedOutInfo.hasAudio)
        assertTrue(
            "Duration drift exceeded 500ms: src=${srcInfo.durationMs} out=${audioOutInfo.durationMs}",
            abs(srcInfo.durationMs - audioOutInfo.durationMs) <= 500L
        )
        assertEquals(null, audioOutInfo.dateMetadata)

        Log.i(
            TAG,
            "REAL_VIDEO_PRNU input=${REAL_VIDEO.length()}B ${srcInfo.displayWidth}x${srcInfo.displayHeight} dur=${srcInfo.durationMs}ms -> " +
                "backend=${resKeepAudio.encoderBackend} audioOut=${outKeepAudio.length()}B (${tAudioMs}ms, dur=${audioOutInfo.durationMs}ms) " +
                "mutedOut=${outMuted.length()}B (${tMutedMs}ms, dur=${mutedOutInfo.durationMs}ms)"
        )
    }

    @Test
    fun realDeviceOfficeDocsConvertAndInitBundledFontsCleanly(): Unit = runBlocking {
        PDFBoxResourceLoader.init(context.applicationContext)
        PptxTextLayout.initPlatformFonts(context)
        assertTrue("Missing real DOCX: ${REAL_DOCX.absolutePath}", REAL_DOCX.isFile)
        assertTrue("Missing real XLSX: ${REAL_XLSX.absolutePath}", REAL_XLSX.isFile)

        val outDir = evidenceDir()
        val outDocxPdf = File(outDir, "Resume_Draft_out.pdf").apply { delete() }
        val outXlsxPdf = File(outDir, "GMSPP9459J_ITR_Status_out.pdf").apply { delete() }

        val converter = OfficeConverter()
        converter.convertDocxToPdf(REAL_DOCX, outDocxPdf, context)
        assertTrue("Converted DOCX PDF must exist", outDocxPdf.isFile && outDocxPdf.length() > 0L)
        val docxPages = PDDocument.load(outDocxPdf).use { it.numberOfPages }
        assertTrue("Converted DOCX PDF must have pages", docxPages > 0)

        converter.convertXlsxToPdf(REAL_XLSX, outXlsxPdf, context)
        assertTrue("Converted XLSX PDF must exist", outXlsxPdf.isFile && outXlsxPdf.length() > 0L)
        val xlsxPages = PDDocument.load(outXlsxPdf).use { it.numberOfPages }
        assertTrue("Converted XLSX PDF must have pages", xlsxPages > 0)

        Log.i(
            TAG,
            "REAL_OFFICE docx=${REAL_DOCX.length()}B->${outDocxPdf.length()}B ($docxPages pp), " +
                "xlsx=${REAL_XLSX.length()}B->${outXlsxPdf.length()}B ($xlsxPages pp)"
        )
    }

    private data class VideoInfo(
        val displayWidth: Int,
        val displayHeight: Int,
        val durationMs: Long,
        val hasAudio: Boolean,
        val dateMetadata: String?
    )

    private fun inspectVideo(file: File): VideoInfo {
        val extractor = MediaExtractor()
        var displayW = 0
        var displayH = 0
        var dur = 0L
        var hasAudio = false
        try {
            FileInputStream(file).use { extractor.setDataSource(it.fd) }
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/") && displayW == 0) {
                    val w = fmt.getInteger(MediaFormat.KEY_WIDTH)
                    val h = fmt.getInteger(MediaFormat.KEY_HEIGHT)
                    val rot = if (fmt.containsKey(MediaFormat.KEY_ROTATION)) fmt.getInteger(MediaFormat.KEY_ROTATION) else 0
                    if (rot == 90 || rot == 270 || rot == -90 || rot == -270) {
                        displayW = h; displayH = w
                    } else {
                        displayW = w; displayH = h
                    }
                    if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                        dur = fmt.getLong(MediaFormat.KEY_DURATION) / 1000L
                    }
                } else if (mime.startsWith("audio/")) {
                    hasAudio = true
                }
            }
        } finally {
            extractor.release()
        }

        val date: String? = if (file.absolutePath.startsWith(context.filesDir.parent ?: "/data/user")) {
            val retriever = MediaMetadataRetriever()
            try {
                FileInputStream(file).use { retriever.setDataSource(it.fd) }
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)
            } catch (_: Throwable) {
                null
            } finally {
                runCatching { retriever.release() }
            }
        } else {
            null
        }
        return VideoInfo(displayW, displayH, dur, hasAudio, date)
    }
}
