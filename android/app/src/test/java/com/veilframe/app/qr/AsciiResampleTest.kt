package com.veilframe.app.qr

import android.graphics.Bitmap
import com.veilframe.app.qr.decoder.DecodeResult
import com.veilframe.app.qr.decoder.QrDecoder
import com.veilframe.app.qr.decoder.ZxingQrDecoder
import com.veilframe.app.qr.error.QrError
import com.veilframe.app.qr.exporter.QrExporter
import com.veilframe.app.qr.exporter.SvgExporter
import com.veilframe.app.qr.model.QrOutputResult
import com.veilframe.app.qr.model.AsciiGlyph
import com.veilframe.app.qr.model.AsciiProtection
import com.veilframe.app.qr.model.ImageSource
import com.veilframe.app.qr.model.ImageSourceStyle
import com.veilframe.app.qr.model.QrDesign
import com.veilframe.app.qr.model.ResampleStyle
import com.veilframe.app.qr.raster.DeterministicSvgRasterizer
import com.veilframe.app.qr.renderer.ArtisticResampleProfile
import com.veilframe.app.qr.validation.ScanabilityValidator
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AsciiResampleTest {
    private val payload = "VeilFrame 47"
    private val source = Bitmap.createBitmap(93, 75, Bitmap.Config.ARGB_8888).apply {
        val pixels = IntArray(width * height) { -0x1000000 or ((it * 54321) and 0xFFFFFF) }
        setPixels(pixels, 0, width, 0, 0, width, height)
    }
    private val prior = ScanabilityValidator.primaryDecoder

    @After fun restore() {
        ScanabilityValidator.primaryDecoder = prior
        source.recycle()
    }

    private fun design(mode: AsciiProtection) = ArtisticResampleProfile.applyProfile(
        QrDesign(
            style = QrStyle.IMAGE_RESAMPLE,
            imageSource = ImageSourceStyle(source = ImageSource.Memory(source)),
            resampleStyle = ResampleStyle(asciiProtection = mode, minVersion = 6),
            outputSize = 980,
        ),
    )

    private fun decodeOn(attempt: Int): List<Bitmap> {
        val images = mutableListOf<Bitmap>()
        ScanabilityValidator.primaryDecoder = object : QrDecoder {
            override val id = "ASCII test reader"
            override suspend fun decode(bitmap: Bitmap): DecodeResult {
                images.add(bitmap)
                // A successful read of a different payload must never terminate Auto.
                return DecodeResult(true, if (images.size == attempt) payload else "different")
            }
        }
        return images
    }

    @Test fun autoStopsAtFirstExactReadAndDisposesRejectedAttempts() {
        val order = listOf(AsciiProtection.THIRD, AsciiProtection.HALF, AsciiProtection.HALF_TINT,
            AsciiProtection.TWO_THIRDS, AsciiProtection.TWO_THIRDS_TINT)
        for ((i, expected) in order.withIndex()) {
            val images = decodeOn(i + 1)
            val result = QrGenerator.generateWithResult(payload, design(AsciiProtection.AUTO)) as QrRenderResult.Success
            try {
                assertEquals(i + 1, images.size)
                assertEquals(expected, result.design.resampleStyle.asciiProtection)
                assertTrue(result.report.isScanReady)
                assertTrue(images.dropLast(1).all { it.isRecycled })
                assertFalse(images.last().isRecycled)
                assertFalse(source.isRecycled)
            } finally {
                result.bitmap?.recycle()
            }
        }
    }

    @Test fun failedManualNeverFallsBackAndExhaustedAutoStaysUnverified() {
        for (mode in AsciiProtection.entries) {
            val images = decodeOn(Int.MAX_VALUE)
            val result = QrGenerator.generateStrictWithResult(payload, design(mode)) as QrRenderResult.Success
            try {
                val auto = mode == AsciiProtection.AUTO
                assertEquals(if (auto) 5 else 1, images.size)
                assertEquals(if (auto) AsciiProtection.TWO_THIRDS_TINT else mode, result.design.resampleStyle.asciiProtection)
                assertFalse(result.report.isScanReady)
                assertFalse(result.isStrictlyVerified)
            } finally {
                result.bitmap?.recycle()
            }
        }
    }

    @Test fun autoContinuesOnlyWhenTheEncodedFileFailsVerification() = runBlocking {
        for (mode in listOf(AsciiProtection.AUTO, AsciiProtection.THIRD)) {
            val reads = mutableListOf<Bitmap>()
            val levels = mutableListOf<AsciiProtection?>()
            ScanabilityValidator.primaryDecoder = object : QrDecoder {
                override val id = "encoded JPEG mismatch"
                override suspend fun decode(bitmap: Bitmap): DecodeResult {
                    reads.add(bitmap)
                    // First render scans correctly. The first reopened JPEG does not.
                    return DecodeResult(true, if (reads.size == 2) "different" else payload)
                }
            }
            val result = QrExporter.withVerifiedOutput(
                payload, design(mode),
                render = { QrGenerator.generateStrictWithResultSuspend(payload, it) },
            ) { bitmap, verified ->
                levels.add(verified.design.resampleStyle.asciiProtection)
                QrExporter.encodeVerifiedRaster(
                    bitmap, payload, verified.design, verified.matrix, Bitmap.CompressFormat.JPEG, 95
                )
            }
            val auto = mode == AsciiProtection.AUTO
            assertEquals(auto, result.isSuccess)
            assertEquals(if (auto) 4 else 2, reads.size)
            assertEquals(AsciiProtection.THIRD, levels.first())
            if (auto) assertEquals(AsciiProtection.HALF, levels.last())
            assertTrue(reads.all { it.isRecycled })
        }
    }

    @Test fun publicationFailureDoesNotRetryWithDifferentArtwork() = runBlocking {
        val images = decodeOn(1)
        val failure = QrError.Platform.ExportUriUnavailable("out of storage")
        val result = QrExporter.withVerifiedOutput<Unit>(
            payload, design(AsciiProtection.AUTO),
            render = { QrGenerator.generateStrictWithResultSuspend(payload, it) },
        ) { _, _ -> QrOutputResult.Failure(failure) }
        assertSame(failure, result.errorOrNull())
        assertEquals(1, images.size)
        assertTrue(images.single().isRecycled)
    }

    @Test fun animatedSvgRejectsAWeakSecondFrameAndKeepsOneLevelPerTimeline() = runBlocking {
        val second = Bitmap.createBitmap(89, 80, Bitmap.Config.ARGB_8888).apply { eraseColor(-1) }
        try {
            for (mode in listOf(AsciiProtection.AUTO, AsciiProtection.THIRD)) {
                val animated = design(mode).copy(imageSource = ImageSourceStyle(
                    source = ImageSource.Animated(listOf(source, second), listOf(120, 120)),
                ))
                val matrix = QrGenerator.generateMatrix(payload, animated)
                // Only the very first frame passes. No attempt should reach publication.
                val reads = decodeOn(1)
                val result = QrExporter.saveSvgTyped(
                    org.robolectric.RuntimeEnvironment.getApplication(), matrix, animated, payload
                )
                assertTrue(result.errorOrNull() is QrError.Validation.ScanabilityFailed)
                assertEquals(if (mode == AsciiProtection.AUTO) 6 else 2, reads.size)
                assertTrue(reads.all { it.isRecycled })
                assertFalse(source.isRecycled)
                assertFalse(second.isRecycled)
            }
        } finally {
            second.recycle()
        }
    }

    @Test fun symbolsScanWithoutSourceImagesOnCanvasJpegAndSvg() = runBlocking {
        val decoder = ZxingQrDecoder()
        ScanabilityValidator.primaryDecoder = decoder
        try {
            for (glyph in AsciiGlyph.entries) {
                val design = ArtisticResampleProfile.applyProfile(QrDesign(
                    style = QrStyle.IMAGE_RESAMPLE, outputSize = 2048,
                    resampleStyle = ResampleStyle(minVersion = 6, asciiGlyph = glyph),
                ))
                assertEquals(4, design.explicitQuietZone)
                val result = QrGenerator.generateStrictWithResultSuspend(payload, design) as QrRenderResult.Success
                val bitmap = checkNotNull(result.bitmap)
                try {
                    assertTrue(QrExporter.isVerified(result.report, payload))
                    assertTrue(QrExporter.encodeVerifiedRaster(
                        bitmap, payload, result.design, result.matrix, Bitmap.CompressFormat.JPEG, 95
                    ).isSuccess)
                    val svg = SvgExporter.generateSvg(result.matrix, result.design)
                    assertNull(QrExporter.validateSvgScanability(svg, result.design, result.matrix, payload))
                } finally {
                    bitmap.recycle()
                }
            }
        } finally {
            decoder.close()
        }
    }

    @Test fun manualArtworkDecodesOnCanvasAndFromActualSvg() {
        val design = design(AsciiProtection.TWO_THIRDS_TINT)
        assertEquals(4, design.explicitQuietZone)
        val matrix = QrGenerator.generateMatrix(payload, design)
        val bitmap = checkNotNull(QrGenerator.generateBitmap(matrix, design))
        try {
            val svg = SvgExporter.generateSvg(matrix, design)
            val svgBitmap = checkNotNull(DeterministicSvgRasterizer.rasterize(svg, design.outputSize, design.outputSize))
            try {
                runBlocking {
                    ZxingQrDecoder().use { decoder ->
                        assertEquals(payload, decoder.decode(bitmap).text)
                        assertEquals(payload, decoder.decode(svgBitmap).text)
                    }
                }
            } finally {
                svgBitmap.recycle()
            }
        } finally {
            bitmap.recycle()
        }
    }
}
