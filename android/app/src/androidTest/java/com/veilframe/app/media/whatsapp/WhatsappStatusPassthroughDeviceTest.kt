package com.veilframe.app.media.whatsapp

import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Ignore
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Manual physical-device verification for WhatsApp Status Pass-Through mode against the
 * bundled Android `ffmpeg-kit` binary. Sample MP4s are not committed to the repo; replace
 * `PLACEHOLDER_INPUT_VIDEO.mp4` with a real local video and remove `@Ignore` to run.
 */
@RunWith(AndroidJUnit4::class)
class WhatsappStatusPassthroughDeviceTest {

    @Ignore("Disabled: sample MP4 is not uploaded. Replace PLACEHOLDER_INPUT_VIDEO.mp4 with a local MP4 to run manually.")
    @Test
    fun strictPassthroughProducesZeroEditListBt709FaststartMp4() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val sampleName = "PLACEHOLDER_INPUT_VIDEO.mp4"
        val internalInput = File(ctx.filesDir, sampleName)
        val externalInput = ctx.getExternalFilesDir(null)?.let { File(it, sampleName) }
        val input = listOfNotNull(internalInput, externalInput, File("/data/local/tmp/$sampleName"))
            .firstOrNull { it.isFile && it.canRead() && it.length() > 0L }
        assumeTrue(
            "Push a real MP4 to ${internalInput.absolutePath} to run this test",
            input != null,
        )
        requireNotNull(input)
        Log.i("VfWaPassthroughTest", "Using real input: ${input.absolutePath} (${input.length()} B)")
        val outDir = File(ctx.getExternalFilesDir(null) ?: ctx.cacheDir, "wa_passthrough_verify").apply {
            deleteRecursively()
            mkdirs()
        }

        // 1. FHD 1080p untrimmed Pass-Through
        val outFhd = File(outDir, "out_wa_passthrough_fhd.mp4")
        val fhdRes = WhatsappStatusMediaPipeline.processVideo(
            srcFile = input,
            outFile = outFhd,
            resolution = WhatsappStatusResolution.FHD_1080P,
            strictPassthrough = true,
        )
        assertTrue("FHD Pass-Through failed: ${fhdRes.error}", fhdRes.success)
        assertTrue("FHD output missing", outFhd.isFile && outFhd.length() > 0L)
        assertTrue("FHD exceeds 15.5 MB decimal: ${outFhd.length()}", outFhd.length() <= WhatsappStatusRateControl.WHATSAPP_STATUS_PASSTHROUGH_CEILING_BYTES)
        verifyContainerAndAndroidMetadata(outFhd, "FHD")

        // 2. HD 720p trimmed Pass-Through (exercises Stage 1 `-c copy` trim + Stage 2 mbtree/B-frames/`-use_editlist 0`)
        val outHdTrim = File(outDir, "out_wa_passthrough_hd_trim.mp4")
        val hdTrimRes = WhatsappStatusMediaPipeline.processVideo(
            srcFile = input,
            outFile = outHdTrim,
            resolution = WhatsappStatusResolution.HD_720P,
            trimStartSec = 0.5,
            trimDurationSec = 3.0,
            strictPassthrough = true,
        )
        assertTrue("HD trimmed Pass-Through failed: ${hdTrimRes.error}", hdTrimRes.success)
        assertTrue("HD trim output missing", outHdTrim.isFile && outHdTrim.length() > 0L)
        assertTrue("HD trim exceeds 15.5 MB decimal: ${outHdTrim.length()}", outHdTrim.length() <= WhatsappStatusRateControl.WHATSAPP_STATUS_PASSTHROUGH_CEILING_BYTES)
        verifyContainerAndAndroidMetadata(outHdTrim, "HD_TRIM")
    }

    private fun verifyContainerAndAndroidMetadata(file: File, tag: String) {
        val box = Mp4BoxInspector.inspect(file)
        assertTrue("$tag invalid MP4 structure", box.validStructure)
        assertFalse("$tag unexpectedly contains elst (${box.elstCount})", box.hasElst)
        assertFalse("$tag unexpectedly contains moof/mvex", box.hasMoof)
        assertTrue("$tag missing faststart (moov=${box.moovOffset}, mdat=${box.mdatOffset})", box.hasFastStart)

        val retriever = MediaMetadataRetriever()
        val bitrateStr: String?
        val durMs: Long
        try {
            retriever.setDataSource(file.absolutePath)
            bitrateStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)
            durMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } finally {
            retriever.release()
        }
        assertTrue("$tag duration invalid: $durMs ms", durMs > 500L)

        val extractor = MediaExtractor()
        var mime: String? = null
        var frameRate = -1
        var outWidth = 0
        var outHeight = 0
        try {
            extractor.setDataSource(file.absolutePath)
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val trackMime = fmt.getString(MediaFormat.KEY_MIME)
                if (trackMime?.startsWith("video/") == true) {
                    mime = trackMime
                    if (fmt.containsKey(MediaFormat.KEY_WIDTH)) outWidth = fmt.getInteger(MediaFormat.KEY_WIDTH)
                    if (fmt.containsKey(MediaFormat.KEY_HEIGHT)) outHeight = fmt.getInteger(MediaFormat.KEY_HEIGHT)
                    if (fmt.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                        frameRate = fmt.getInteger(MediaFormat.KEY_FRAME_RATE)
                    }
                    break
                }
            }
        } finally {
            extractor.release()
        }
        assertEquals("$tag expected AVC/H.264 MIME", MediaFormat.MIMETYPE_VIDEO_AVC, mime)
        if (frameRate > 0) {
            assertTrue("$tag frameRate $frameRate > 30", frameRate <= 30)
        }
        // Expects an upright portrait clip (e.g., 1920x1080 coded with -90° Display Matrix).
        assertTrue("$tag expected upright portrait output, got ${outWidth}x${outHeight}", outHeight > outWidth)
        val overallKbps = ((file.length() * 8.0) / (durMs / 1000.0) / 1000.0).toInt()
        assertTrue(
            "$tag overall bitrate ${overallKbps}k exceeds ${WhatsappStatusConstants.PASSTHROUGH_BITRATE_CLIFF_KBPS}k cliff",
            overallKbps <= WhatsappStatusConstants.PASSTHROUGH_BITRATE_CLIFF_KBPS,
        )
        Log.i(
            "VfWaPassthroughTest",
            "$tag OK ${outWidth}x${outHeight} bytes=${file.length()} durMs=$durMs overallKbps=$overallKbps mmrBitrate=$bitrateStr fps=$frameRate elst=${box.hasElst} ctts=${box.hasCtts} faststart=${box.hasFastStart}"
        )
    }
}
