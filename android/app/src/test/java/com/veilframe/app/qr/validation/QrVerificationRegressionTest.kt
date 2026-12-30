package com.veilframe.app.qr.validation

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import com.veilframe.app.qr.decoder.DecodeResult
import com.veilframe.app.qr.decoder.QrDecoder
import com.veilframe.app.qr.decoder.ZxingQrDecoder
import com.veilframe.app.qr.model.LogoShape
import com.veilframe.app.qr.model.LogoStyle
import com.veilframe.app.qr.model.QrDesign
import com.veilframe.app.qr.model.QrMatrix
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33])
class QrVerificationRegressionTest {
    private val payload = "QR"

    // Deliberately control the decoder for negative tests. A successful read
    // alone must not override real damage or a weak palette at export.
    private val matchingDecoder = object : QrDecoder {
        override val id = "matching"
        override suspend fun decode(bitmap: Bitmap) = DecodeResult(true, payload, decoderId = id)
    }

    private fun verify(
        version: Int,
        side: Int,
        fraction: Float = 0f,
        level: ErrorCorrectionLevel = ErrorCorrectionLevel.H,
        dark: Int = Color.BLACK,
        decoder: QrDecoder = matchingDecoder,
    ): ScanabilityReport {
        val encoded = Encoder.encode(payload, level, mapOf(EncodeHintType.QR_VERSION to version)).matrix
        val n = encoded.width
        val matrix = QrMatrix(n, version, level) { x, y -> encoded[x, y].toInt() == 1 }
        val logo = if (fraction > 0f) Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.WHITE)
        } else null
        val design = QrDesign(
            quietZoneModules = 4,
            logo = logo?.let { LogoStyle(bitmap = it, scaleFraction = fraction, shape = LogoShape.CIRCLE) },
        )
        val radius = n * fraction / 2f
        val pixels = IntArray(side * side) { i ->
            val x = (i % side + 0.5f) * (n + 8) / side - 4f
            val y = (i / side + 0.5f) * (n + 8) / side - 4f
            val dx = x - n / 2f
            val dy = y - n / 2f
            when {
                x < 0 || y < 0 || x >= n || y >= n -> Color.WHITE
                dx * dx + dy * dy < radius * radius -> Color.WHITE
                matrix.isDark(x.toInt(), y.toInt()) -> dark
                else -> Color.WHITE
            }
        }
        val bitmap = Bitmap.createBitmap(pixels, side, side, Bitmap.Config.ARGB_8888)
        val previous = ScanabilityValidator.primaryDecoder
        return try {
            ScanabilityValidator.primaryDecoder = decoder
            runBlocking { ScanabilityValidator.validateStrict(bitmap, design, matrix, payload) }
        } finally {
            ScanabilityValidator.primaryDecoder = previous
            bitmap.recycle()
            logo?.recycle()
        }
    }

    @Test fun denseBlackAndWhiteModulesRetainContrastAtFractionalPixelPitch() {
        val result = verify(15, 256, decoder = ZxingQrDecoder())
        assertEquals(payload, result.decodeResult.text)
        assertTrue(result.warnings.toString(), result.isStrictlyCompliant)
        assertTrue(result.contrast.isContrastAdequate)
        assertFalse(result.warnings.any { it.contains("Low luminance") })
    }

    @Test fun aDecodedCenterAlignmentMarkerIsNotFinderDamage() {
        val result = verify(7, 530, 0.20f, decoder = ZxingQrDecoder())
        assertEquals(payload, result.decodeResult.text)
        assertTrue(result.logo.hasAlignmentOverlap)
        assertFalse(result.logo.hasProtectedOverlap)
        assertTrue(result.warnings.toString(), result.isStrictlyCompliant)
        assertFalse(RepairReason.REDUCE_LOGO_SIZE in result.repairSuggestions)
    }

    @Test fun circularLogoDoesNotCoverFormatBitsInEmptyCornersOfItsBounds() {
        val result = verify(1, 290, 0.20f)
        assertTrue(result.warnings.toString(), result.isStrictlyCompliant)
        assertFalse(result.logo.hasProtectedOverlap)
    }

    @Test fun aMatchingDecodeDoesNotBypassContrastOrLogoLimits() {
        val pale = verify(3, 370, dark = Color.rgb(245, 245, 245))
        assertFalse(pale.isScanReady)
        assertTrue(RepairReason.INCREASE_CONTRAST in pale.repairSuggestions)
        val excessive = verify(7, 530, 0.33f, level = ErrorCorrectionLevel.L)
        assertFalse(excessive.logo.isWithinErrorCorrectionCapacity)
        assertFalse(excessive.isScanReady)
        val formatDamage = verify(1, 290, 0.33f)
        assertTrue(formatDamage.logo.hasProtectedOverlap)
        assertFalse(formatDamage.isScanReady)
    }
}
