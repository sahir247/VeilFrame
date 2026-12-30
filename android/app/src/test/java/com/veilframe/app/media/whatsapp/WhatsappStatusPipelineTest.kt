package com.veilframe.app.media.whatsapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class WhatsappStatusPipelineTest {

    @Test
    fun testRateControlExactValues() {
        val hd = WhatsappStatusResolution.HD_720P
        val fhd = WhatsappStatusResolution.FHD_1080P

        assertEquals(1900, WhatsappStatusRateControl.baseMaxRate(hd))
        assertEquals(3800, WhatsappStatusRateControl.baseMaxRate(fhd))

        // 4.0s (<6s) -> base / 2
        assertEquals(950, WhatsappStatusRateControl.calculateBufSize(1900, 4.0))
        assertEquals(1900, WhatsappStatusRateControl.calculateBufSize(3800, 4.0))

        // 8.0s (6-11s) -> base / 1.5
        assertEquals(1266, WhatsappStatusRateControl.calculateBufSize(1900, 8.0))
        assertEquals(2533, WhatsappStatusRateControl.calculateBufSize(3800, 8.0))

        // 14.0s (11-16s) -> base
        assertEquals(1900, WhatsappStatusRateControl.calculateBufSize(1900, 14.0))
        assertEquals(3800, WhatsappStatusRateControl.calculateBufSize(3800, 14.0))

        // 20.0s (>=16s) -> base * 1.5
        assertEquals(2850, WhatsappStatusRateControl.calculateBufSize(1900, 20.0))
        assertEquals(5700, WhatsappStatusRateControl.calculateBufSize(3800, 20.0))
    }

    @Test
    fun testRateControlExactBoundaries() {
        val base = 1900

        // Boundary: 5.999s vs 6.000s
        assertEquals(950, WhatsappStatusRateControl.calculateBufSize(base, 5.999))
        assertEquals(1266, WhatsappStatusRateControl.calculateBufSize(base, 6.000))

        // Boundary: 10.999s vs 11.000s
        assertEquals(1266, WhatsappStatusRateControl.calculateBufSize(base, 10.999))
        assertEquals(1900, WhatsappStatusRateControl.calculateBufSize(base, 11.000))

        // Boundary: 15.999s vs 16.000s
        assertEquals(1900, WhatsappStatusRateControl.calculateBufSize(base, 15.999))
        assertEquals(2850, WhatsappStatusRateControl.calculateBufSize(base, 16.000))
    }

    @Test
    fun testStage1ArgumentConstruction() {
        val src = File("input.mp4")
        val temp = File("temp_inter.mp4")

        val args = WhatsappStatusCommandBuilder.buildStage1Arguments(
            srcFile = src,
            tempIntermediateFile = temp,
            trimStartSec = 2.5,
            trimDurationSec = 10.0
        )

        val joined = args.joinToString(" ")
        assertTrue(joined.contains("-y"))
        assertTrue(joined.contains("-ss 2.500"))
        assertTrue(joined.contains("-t 10.000"))
        assertTrue(joined.contains("-i ${src.absolutePath}"))
        assertTrue(joined.contains("-map 0:v:0"))
        assertTrue(joined.contains("-map 0:a?"))
        assertTrue(joined.contains("-c copy"))
        assertTrue(joined.contains("-movflags +faststart"))
        assertTrue(joined.endsWith(temp.absolutePath))
    }

    @Test
    fun testStage2ArgumentConstructionAndRateControlPlacement() {
        val temp = File("temp_inter.mp4")
        val out = File("final_status.mp4")
        val filterGraph = "scale=720:1280:force_original_aspect_ratio=increase,crop=720:1280,format=yuv420p[vout]"

        val baseMaxRate = 1900
        val durationBufSize = 1266

        val args = WhatsappStatusCommandBuilder.buildStage2Arguments(
            tempIntermediateFile = temp,
            outFile = out,
            filterGraph = filterGraph,
            baseMaxRateKbps = baseMaxRate,
            bufSizeKbps = durationBufSize,
            isMuted = false
        )

        val joined = args.joinToString(" ")

        // Crucial requirement: -maxrate gets base, -bufsize gets duration calculated
        assertTrue("Expected -maxrate 1900k", joined.contains("-maxrate 1900k"))
        assertTrue("Expected -bufsize 1266k", joined.contains("-bufsize 1266k"))
        assertFalse("Calculated bufsize must NOT be in -maxrate", joined.contains("-maxrate 1266k"))

        // Standard properties
        assertTrue(joined.contains("-c:v libx264"))
        assertTrue(joined.contains("-preset veryfast"))
        assertTrue(joined.contains("-crf 23"))
        assertTrue(joined.contains("-x264-params no-mbtree=1"))
        assertTrue(joined.contains("-r 29.97"))
        assertTrue(joined.contains("-c:a aac"))
        assertTrue(joined.contains("-ar 44100"))
        assertTrue(joined.contains("-b:a 128k"))
        assertTrue(joined.contains("-color_primaries bt709"))
        assertTrue(joined.contains("-color_trc bt709"))
        assertTrue(joined.contains("-colorspace bt709"))
        assertTrue(joined.contains("-movflags +faststart"))
        assertTrue(joined.contains("-map [vout]"))
        assertTrue(joined.contains("-map 0:a?"))
    }

    @Test
    fun testResolutionCrfAndPureStatusTuning() {
        assertEquals(23, WhatsappStatusResolution.HD_720P.crf)
        assertEquals(20, WhatsappStatusResolution.FHD_1080P.crf)
        assertEquals("veryfast", WhatsappStatusConstants.PRESET)
        assertEquals("no-mbtree=1", WhatsappStatusConstants.X264_PARAMS)

        val temp = File("temp_inter.mp4")
        val out = File("final_fhd_status.mp4")
        val filterGraph = "[0:v]format=yuv420p[vout]"

        val fhdArgs = WhatsappStatusCommandBuilder.buildStage2Arguments(
            tempIntermediateFile = temp,
            outFile = out,
            filterGraph = filterGraph,
            baseMaxRateKbps = 3800,
            bufSizeKbps = 5700,
            crf = WhatsappStatusResolution.FHD_1080P.crf
        )
        val fhdJoined = fhdArgs.joinToString(" ")
        assertTrue(fhdJoined.contains("-crf 20"))
        assertTrue(fhdJoined.contains("-preset veryfast"))
        assertTrue(fhdJoined.contains("-x264-params no-mbtree=1"))

        val photoArgs = WhatsappStatusCommandBuilder.buildPhotoStatusArguments(
            inputImageFile = File("photo.jpg"),
            outFile = File("photo_out.mp4"),
            filterGraph = "scale=720:1280:force_original_aspect_ratio=increase,crop=720:1280,format=yuv420p"
        )
        val photoJoined = photoArgs.joinToString(" ")
        assertTrue(photoJoined.contains("-preset veryfast"))
        assertTrue(photoJoined.contains("-x264-params no-mbtree=1"))
    }

    @Test
    fun testStage2MuteOmission() {
        val temp = File("temp_inter.mp4")
        val out = File("final_status_muted.mp4")
        val filterGraph = "[0:v]format=yuv420p[vout]"

        val args = WhatsappStatusCommandBuilder.buildStage2Arguments(
            tempIntermediateFile = temp,
            outFile = out,
            filterGraph = filterGraph,
            baseMaxRateKbps = 3800,
            bufSizeKbps = 5700,
            isMuted = true
        )

        val joined = args.joinToString(" ")
        assertTrue(joined.contains("-an"))
        assertFalse(joined.contains("-map 0:a?"))
        assertFalse(joined.contains("-b:a 128k"))
    }

    @Test
    fun testBoundedDimensionsOriginalAspect() {
        // 16:9 Landscape
        val hd169 = WhatsappStatusResolution.HD_720P.calculateBoundedDimensions(1920, 1080, "Original")
        assertEquals(1280 to 720, hd169)
        val fhd169 = WhatsappStatusResolution.FHD_1080P.calculateBoundedDimensions(1920, 1080, "Original")
        assertEquals(1920 to 1080, fhd169)

        // 9:16 Portrait
        val hd916 = WhatsappStatusResolution.HD_720P.calculateBoundedDimensions(1080, 1920, "Original")
        assertEquals(720 to 1280, hd916)
        val fhd916 = WhatsappStatusResolution.FHD_1080P.calculateBoundedDimensions(1080, 1920, "Original")
        assertEquals(1080 to 1920, fhd916)

        // 1:1 Square
        val hd11 = WhatsappStatusResolution.HD_720P.calculateBoundedDimensions(1080, 1080, "Original")
        assertEquals(720 to 720, hd11)
        val fhd11 = WhatsappStatusResolution.FHD_1080P.calculateBoundedDimensions(1080, 1080, "Original")
        assertEquals(1080 to 1080, fhd11)

        // 4:5 Portrait
        val hd45 = WhatsappStatusResolution.HD_720P.calculateBoundedDimensions(1080, 1350, "Original")
        assertEquals(720 to 900, hd45)
        val fhd45 = WhatsappStatusResolution.FHD_1080P.calculateBoundedDimensions(1080, 1350, "Original")
        assertEquals(1080 to 1350, fhd45)

        // 4:3 Landscape
        val hd43 = WhatsappStatusResolution.HD_720P.calculateBoundedDimensions(1440, 1080, "Original")
        assertEquals(960 to 720, hd43)
        val fhd43 = WhatsappStatusResolution.FHD_1080P.calculateBoundedDimensions(1440, 1080, "Original")
        assertEquals(1440 to 1080, fhd43)

        // Arbitrary resolution (1437x891): must produce even dimensions strictly within bounds
        val hdArb = WhatsappStatusResolution.HD_720P.calculateBoundedDimensions(1437, 891, "Original")
        assertEquals(1160 to 720, hdArb)
        assertEquals(0, hdArb.first % 2)
        assertEquals(0, hdArb.second % 2)
        assertTrue(hdArb.first <= 1280 && hdArb.second <= 720)

        val fhdArb = WhatsappStatusResolution.FHD_1080P.calculateBoundedDimensions(1437, 891, "Original")
        assertEquals(1742 to 1080, fhdArb)
        assertEquals(0, fhdArb.first % 2)
        assertEquals(0, fhdArb.second % 2)
        assertTrue(fhdArb.first <= 1920 && fhdArb.second <= 1080)
    }

    @Test
    fun testFilterGraphSdrAndHdr() {
        // SDR HD with Original aspect: preserves DAR, no crop
        val sdrHd = WhatsappStatusFilterGraphBuilder.buildVideoFilterGraph(
            resolution = WhatsappStatusResolution.HD_720P,
            isHdr = false,
            aspect = "Original",
            srcWidth = 1920,
            srcHeight = 1080
        )
        assertTrue(sdrHd.contains("setsar=1"))
        assertTrue(sdrHd.contains("scale=1280:720"))
        assertFalse(sdrHd.contains("crop="))
        assertTrue(sdrHd.contains("format=yuv420p[vout]"))
        assertFalse(sdrHd.contains("zscale"))

        // SDR FHD with explicit 9:16 aspect: crops to 9:16 then scales
        val sdrFhd916 = WhatsappStatusFilterGraphBuilder.buildVideoFilterGraph(
            resolution = WhatsappStatusResolution.FHD_1080P,
            isHdr = false,
            aspect = "9:16",
            srcWidth = 1920,
            srcHeight = 1080
        )
        assertTrue(sdrFhd916.contains("setsar=1"))
        assertTrue(sdrFhd916.contains("crop="))
        assertTrue(sdrFhd916.contains("scale=1080:1920"))
        assertTrue(sdrFhd916.contains("format=yuv420p[vout]"))

        // HDR
        val hdr = WhatsappStatusFilterGraphBuilder.buildVideoFilterGraph(
            resolution = WhatsappStatusResolution.HD_720P,
            isHdr = true,
            aspect = "Original",
            srcWidth = 1920,
            srcHeight = 1080
        )
        assertTrue(hdr.contains("zscale=t=linear:npl=100"))
        assertTrue(hdr.contains("format=gbrpf32le"))
        assertTrue(hdr.contains("zscale=p=bt709"))
        assertTrue(hdr.contains("tonemap=tonemap=hable:desat=0"))
        assertTrue(hdr.contains("zscale=t=bt709:m=bt709:r=tv"))
        assertTrue(hdr.contains("setsar=1"))
        assertTrue(hdr.contains("scale=1280:720"))
    }

    @Test
    fun testPhotoToStatusFilterAndCommand() {
        val img = File("photo.jpg")
        val out = File("status_photo.mp4")
        val filter = WhatsappStatusFilterGraphBuilder.buildPhotoStatusFilterGraph(WhatsappStatusResolution.HD_720P)

        val args = WhatsappStatusCommandBuilder.buildPhotoStatusArguments(
            inputImageFile = img,
            outFile = out,
            filterGraph = filter
        )

        val joined = args.joinToString(" ")
        assertTrue(joined.contains("-loop 1"))
        assertTrue(joined.contains("-t 5.0"))
        assertTrue(joined.contains("-c:v libx264"))
        assertTrue(joined.contains("-crf 23"))
        assertTrue(joined.contains("-maxrate 1600k"))
        assertTrue(joined.contains("-bufsize 1600k"))
        assertTrue(joined.contains("-r 29.97"))
        assertTrue(joined.contains("-movflags +faststart"))
    }

    @Test
    fun test16MibSizeCeilingAndRateControl() {
        val ceilingBytes = WhatsappStatusRateControl.WHATSAPP_STATUS_SIZE_CEILING_BYTES
        assertEquals(16L * 1024L * 1024L, ceilingBytes)

        val ceilingKbps30s = WhatsappStatusRateControl.sizeCeilingKbps(30.0)
        assertTrue(ceilingKbps30s in 4000..4500)

        val effectiveHd = WhatsappStatusRateControl.effectiveMaxRate(WhatsappStatusResolution.HD_720P, 30.0)
        assertEquals(1900, effectiveHd)

        val retryRate = WhatsappStatusRateControl.retryRate(1900, 18L * 1024 * 1024)
        assertTrue(retryRate < 1900)
        assertTrue(retryRate >= 100)
    }

    @Test
    fun testAspectRatioResolver() {
        val spec169 = AspectRatioResolver.resolve(1920, 1080)
        assertEquals(16, spec169.numerator)
        assertEquals(9, spec169.denominator)
        assertFalse(spec169.isPortrait)

        val spec916 = AspectRatioResolver.resolve(1080, 1920)
        assertEquals(9, spec916.numerator)
        assertEquals(16, spec916.denominator)
        assertTrue(spec916.isPortrait)

        val spec11 = AspectRatioResolver.resolve(720, 720)
        assertEquals(1, spec11.numerator)
        assertEquals(1, spec11.denominator)

        val specSar = AspectRatioResolver.resolve(1440, 1080, sarNum = 4, sarDen = 3)
        assertEquals(16, specSar.numerator)
        assertEquals(9, specSar.denominator)
    }

    @Test
    fun testOutputValidatorBoundedDarAndSizeCeiling() {
        val spec = WhatsappStatusValidationSpec(
            expectedWidth = 1280,
            expectedHeight = 720,
            targetAspect = "Original",
            sourceWidth = 1920,
            sourceHeight = 1080,
            maxSizeBytes = WhatsappStatusRateControl.WHATSAPP_STATUS_SIZE_CEILING_BYTES
        )

        val validResult = WhatsappStatusOutputValidator.validate(
            actualWidth = 1280,
            actualHeight = 720,
            fileSizeBytes = 10L * 1024 * 1024,
            spec = spec
        )
        assertTrue(validResult.isValid)

        val oversizedResult = WhatsappStatusOutputValidator.validate(
            actualWidth = 1280,
            actualHeight = 720,
            fileSizeBytes = 17L * 1024 * 1024,
            spec = spec
        )
        assertFalse(oversizedResult.isValid)
        assertTrue(oversizedResult.error?.contains("exceeds 16 MiB") == true)

        val oddResult = WhatsappStatusOutputValidator.validate(
            actualWidth = 1281,
            actualHeight = 720,
            fileSizeBytes = 5L * 1024 * 1024,
            spec = spec
        )
        assertFalse(oddResult.isValid)

        val distortedResult = WhatsappStatusOutputValidator.validate(
            actualWidth = 1000,
            actualHeight = 720,
            fileSizeBytes = 5L * 1024 * 1024,
            spec = spec
        )
        assertFalse(distortedResult.isValid)
    }

    @Test
    fun testStage2FallbackTrimArguments() {
        val temp = File("input.mp4")
        val out = File("out.mp4")
        val filter = "scale=1280:720,format=yuv420p[vout]"

        val args = WhatsappStatusCommandBuilder.buildStage2Arguments(
            tempIntermediateFile = temp,
            outFile = out,
            filterGraph = filter,
            baseMaxRateKbps = 1900,
            bufSizeKbps = 1900,
            trimStartSec = 3.0,
            trimDurationSec = 15.0
        )

        val joined = args.joinToString(" ")
        assertTrue(joined.contains("-ss 3.000"))
        assertTrue(joined.contains("-t 15.000"))
    }

    @Test
    fun testSarGeometryAdjustment() {
        // Anamorphic video: 1440x1080 stored with SAR 4:3 (display DAR 16:9 -> 1920x1080)
        val filterWithSar = WhatsappStatusFilterGraphBuilder.buildVideoFilterGraph(
            resolution = WhatsappStatusResolution.HD_720P,
            srcWidth = 1440,
            srcHeight = 1080,
            aspect = "Original",
            sar = 4.0 / 3.0
        )
        // With SAR 4:3, display width is 1920, so HD 720p Original bounds scale to 1280x720
        assertTrue("Filter should scale to 1280:720 with SAR 4:3", filterWithSar.contains("scale=1280:720"))
        assertTrue(filterWithSar.contains("setsar=1"))

        // Without SAR adjustment (square 1:1 pixels), 1440x1080 remains 4:3 and scales to 960x720
        val filterWithoutSar = WhatsappStatusFilterGraphBuilder.buildVideoFilterGraph(
            resolution = WhatsappStatusResolution.HD_720P,
            srcWidth = 1440,
            srcHeight = 1080,
            aspect = "Original",
            sar = 1.0
        )
        assertTrue("Filter should scale to 960:720 with SAR 1.0", filterWithoutSar.contains("scale=960:720"))
    }

    @Test
    fun testAudioBitsDoublePrecision() {
        // Test with fractional duration to verify floating-point accuracy
        val ceiling14_5 = WhatsappStatusRateControl.sizeCeilingKbps(14.5, audioKbps = 128)
        val ceiling30_0 = WhatsappStatusRateControl.sizeCeilingKbps(30.0, audioKbps = 128)

        assertTrue(ceiling14_5 > ceiling30_0)
        assertTrue(ceiling14_5 > 8000)
        assertTrue(ceiling30_0 in 4000..4500)
    }

    @Test
    fun testStrictPassthroughRateControlAndDecimalCeiling() {
        assertEquals(15_500_000L, WhatsappStatusRateControl.sizeCeilingBytes(strictPassthrough = true))
        assertTrue(WhatsappStatusRateControl.sizeCeilingBytes(true) < WhatsappStatusConstants.DECIMAL_MB_16_LIMIT_BYTES)
        assertEquals(1650, WhatsappStatusRateControl.baseMaxRate(WhatsappStatusResolution.HD_720P, strictPassthrough = true))
        assertEquals(2400, WhatsappStatusRateControl.baseMaxRate(WhatsappStatusResolution.FHD_1080P, strictPassthrough = true))

        // Pass-Through mode uses 1.5x bufsize to feed MB-tree + B-frames without short-clip VBV cliff overshoot
        assertEquals(3600, WhatsappStatusRateControl.calculateBufSize(2400, 20.0, strictPassthrough = true))
        assertEquals(2475, WhatsappStatusRateControl.calculateBufSize(1650, 5.0, strictPassthrough = true))

        // 15.6 MB exceeds decimal 15.5 MB Pass-Through ceiling, even though it fits inside 16 MiB Classic
        assertTrue(WhatsappStatusRateControl.exceedsSizeCeiling(15_600_000L, strictPassthrough = true))
        assertFalse(WhatsappStatusRateControl.exceedsSizeCeiling(15_600_000L, strictPassthrough = false))
        assertFalse(WhatsappStatusRateControl.exceedsSizeCeiling(15_400_000L, strictPassthrough = true))

        // 60s FHD Pass-Through must clamp well under 2400k to stay within 15.5 MB decimal
        val eff60s = WhatsappStatusRateControl.effectiveMaxRate(
            WhatsappStatusResolution.FHD_1080P,
            durationSec = 60.0,
            audioKbps = 128,
            strictPassthrough = true,
        )
        assertTrue("Expected clamped 60s rate < 2000k, got $eff60s", eff60s in 1700..1950)

        val retried = WhatsappStatusRateControl.retryRate(2400, 16_500_000L, safetyFactor = 0.92, strictPassthrough = true)
        assertTrue("Expected retry rate < 2100k, got $retried", retried in 1700..2100)
    }

    @Test
    fun testAutoRotatedDisplayGeometryPreventsPortraitSquish() {
        val rot270 = WhatsappStatusMediaPipeline.resolveAutoRotatedDisplayGeometry(1920, 1080, 270, 1.0)
        assertEquals(Triple(1080, 1920, 1.0), rot270)
        val rot90 = WhatsappStatusMediaPipeline.resolveAutoRotatedDisplayGeometry(1920, 1080, -90, 1.0)
        assertEquals(Triple(1080, 1920, 1.0), rot90)
        val rotAnamorphic = WhatsappStatusMediaPipeline.resolveAutoRotatedDisplayGeometry(1440, 1080, 90, 4.0 / 3.0)
        assertEquals(1080, rotAnamorphic.first)
        assertEquals(1440, rotAnamorphic.second)
        assertEquals(0.75, rotAnamorphic.third, 0.0001)
        val rot0 = WhatsappStatusMediaPipeline.resolveAutoRotatedDisplayGeometry(1920, 1080, 0, 1.0)
        assertEquals(Triple(1920, 1080, 1.0), rot0)
        val portraitFilter = WhatsappStatusFilterGraphBuilder.buildVideoFilterGraph(
            resolution = WhatsappStatusResolution.FHD_1080P,
            srcWidth = rot270.first,
            srcHeight = rot270.second,
            aspect = "Original",
        )
        assertTrue("Expected upright scale=1080:1920, got $portraitFilter", portraitFilter.contains("scale=1080:1920"))
    }

    @Test
    fun testStrictPassthroughStage2AndPhotoArguments() {
        val temp = File("temp_inter.mp4")
        val out = File("final_passthrough.mp4")
        val filterGraph = "[0:v]format=yuv420p[vout]"

        val stage2Args = WhatsappStatusCommandBuilder.buildStage2Arguments(
            tempIntermediateFile = temp,
            outFile = out,
            filterGraph = filterGraph,
            baseMaxRateKbps = 2400,
            bufSizeKbps = 3600,
            strictPassthrough = true,
        ).joinToString(" ")

        assertTrue(stage2Args.contains("-preset medium"))
        assertTrue(stage2Args.contains("-crf 18"))
        assertFalse("B-frames must stay enabled (no -bf 0)", stage2Args.contains("-bf 0"))
        assertTrue(stage2Args.contains("-use_editlist 0"))
        assertTrue(stage2Args.contains("-x264-params ${WhatsappStatusConstants.PASSTHROUGH_X264_PARAMS}"))
        assertFalse("MB-tree must stay enabled (no no-mbtree=1)", stage2Args.contains("no-mbtree=1"))
        assertTrue(stage2Args.contains("colorprim=bt709:transfer=bt709:colormatrix=bt709:aq-mode=2"))
        assertTrue(stage2Args.contains("-maxrate 2400k"))
        assertTrue(stage2Args.contains("-bufsize 3600k"))
        assertTrue(stage2Args.contains("-movflags +faststart"))
        assertTrue(stage2Args.contains("-pix_fmt yuv420p"))

        val photoArgs = WhatsappStatusCommandBuilder.buildPhotoStatusArguments(
            inputImageFile = File("photo.jpg"),
            outFile = File("photo_passthrough.mp4"),
            filterGraph = "scale=720:1280,format=yuv420p",
            strictPassthrough = true,
        ).joinToString(" ")

        assertTrue(photoArgs.contains("-preset medium"))
        assertTrue(photoArgs.contains("-crf 18"))
        assertFalse("B-frames must stay enabled for Photo-to-Status Pass-Through", photoArgs.contains("-bf 0"))
        assertTrue(photoArgs.contains("-use_editlist 0"))
        assertTrue(photoArgs.contains("-pix_fmt yuv420p"))
        assertTrue(photoArgs.contains("-maxrate 1500k"))
        assertTrue(photoArgs.contains("-bufsize 2250k"))
        assertTrue(photoArgs.contains("-x264-params ${WhatsappStatusConstants.PASSTHROUGH_X264_PARAMS}"))
    }

    @Test
    fun testOutputValidatorHonorsCustomMaxSizeBytesDecimalCeiling() {
        val spec = WhatsappStatusValidationSpec(
            expectedWidth = 1080,
            expectedHeight = 1920,
            targetAspect = "Original",
            sourceWidth = 1080,
            sourceHeight = 1920,
            maxSizeBytes = WhatsappStatusRateControl.WHATSAPP_STATUS_PASSTHROUGH_CEILING_BYTES,
            requireZeroEditList = true,
        )

        val ok = WhatsappStatusOutputValidator.validate(1080, 1920, 15_400_000L, spec)
        assertTrue(ok.isValid)

        val over = WhatsappStatusOutputValidator.validate(1080, 1920, 15_600_000L, spec)
        assertFalse(over.isValid)
        assertTrue("Expected 15.5 MB warning, got: ${over.error}", over.error?.contains("15.5 MB") == true)
    }

    @Test
    fun testMp4BoxInspectorDetectsElstCttsMoofAndFaststart() {
        fun box(type: String, payload: ByteArray): ByteArray {
            val size = 8 + payload.size
            val out = ByteArray(size)
            out[0] = ((size ushr 24) and 0xFF).toByte()
            out[1] = ((size ushr 16) and 0xFF).toByte()
            out[2] = ((size ushr 8) and 0xFF).toByte()
            out[3] = (size and 0xFF).toByte()
            val tb = type.toByteArray(Charsets.ISO_8859_1)
            System.arraycopy(tb, 0, out, 4, 4)
            System.arraycopy(payload, 0, out, 8, payload.size)
            return out
        }

        fun concat(vararg parts: ByteArray): ByteArray {
            val total = parts.sumOf { it.size }
            val out = ByteArray(total)
            var off = 0
            for (p in parts) {
                System.arraycopy(p, 0, out, off, p.size)
                off += p.size
            }
            return out
        }

        val tmpDir = kotlin.io.path.createTempDirectory("vf_mp4_inspector_").toFile()
        try {
            val clean = File(tmpDir, "clean.mp4")
            clean.writeBytes(
                concat(
                    box("ftyp", ByteArray(8)),
                    box("moov", box("trak", box("mdia", box("minf", box("stbl", box("stsd", ByteArray(4))))))),
                    box("mdat", ByteArray(16)),
                ),
            )
            val cleanReport = Mp4BoxInspector.inspect(clean)
            assertTrue(cleanReport.validStructure)
            assertFalse(cleanReport.hasElst)
            assertFalse(cleanReport.hasCtts)
            assertFalse(cleanReport.hasMoof)
            assertTrue(cleanReport.hasFastStart)

            val withElst = File(tmpDir, "elst.mp4")
            withElst.writeBytes(
                concat(
                    box("ftyp", ByteArray(8)),
                    box(
                        "moov",
                        box(
                            "trak",
                            concat(
                                box("edts", box("elst", ByteArray(12))),
                                box("mdia", box("minf", box("stbl", box("ctts", ByteArray(12))))),
                            ),
                        ),
                    ),
                    box("mdat", ByteArray(16)),
                ),
            )
            val elstReport = Mp4BoxInspector.inspect(withElst)
            assertTrue(elstReport.validStructure)
            assertTrue(elstReport.hasElst)
            assertTrue(elstReport.hasCtts)
            assertEquals(1, elstReport.elstCount)
            assertEquals(1, elstReport.cttsCount)

            val nonFaststart = File(tmpDir, "late_moov.mp4")
            nonFaststart.writeBytes(
                concat(
                    box("ftyp", ByteArray(8)),
                    box("mdat", ByteArray(16)),
                    box("moov", box("trak", ByteArray(8))),
                ),
            )
            val lateReport = Mp4BoxInspector.inspect(nonFaststart)
            assertTrue(lateReport.validStructure)
            assertFalse(lateReport.hasFastStart)

            val frag = File(tmpDir, "frag.mp4")
            frag.writeBytes(
                concat(
                    box("ftyp", ByteArray(8)),
                    box("moov", box("mvex", ByteArray(8))),
                    box("moof", ByteArray(8)),
                    box("mdat", ByteArray(8)),
                ),
            )
            val fragReport = Mp4BoxInspector.inspect(frag)
            assertTrue(fragReport.validStructure)
            assertTrue(fragReport.hasMoof)
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
