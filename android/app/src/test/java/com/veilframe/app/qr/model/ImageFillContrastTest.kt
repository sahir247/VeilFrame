package com.veilframe.app.qr.model

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.veilframe.app.qr.GenerationMode
import com.veilframe.app.qr.QrGenerator
import com.veilframe.app.qr.QrRenderResult
import com.veilframe.app.qr.QrStyle
import com.veilframe.app.qr.decoder.DecodeResult
import com.veilframe.app.qr.decoder.ZxingQrDecoder
import com.veilframe.app.qr.validation.AutoRepairEngine
import com.veilframe.app.qr.validation.ContrastReport
import com.veilframe.app.qr.validation.FinderIntegrityReport
import com.veilframe.app.qr.validation.LogoOcclusionReport
import com.veilframe.app.qr.validation.QuietZoneReport
import com.veilframe.app.qr.validation.RepairReason
import com.veilframe.app.qr.validation.ScanabilityReport
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImageFillContrastTest {

    private fun solidBitmap(color: Int, size: Int = 64): Bitmap {
        return Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).apply {
            Canvas(this).drawColor(color)
        }
    }

    private fun dummyReport(reasons: List<RepairReason>): ScanabilityReport = ScanabilityReport(
        isScanReady = false,
        quietZone = QuietZoneReport(hasFourModuleMargin = true, quietZoneModules = 4),
        contrast = ContrastReport(0.8f, 0.9f, 1.0f, 1.0f, 0.2f, isContrastAdequate = false),
        finders = FinderIntegrityReport(findersIntact = true, separatorsClear = true),
        logo = LogoOcclusionReport(false, 0, 0f, true),
        decodeResult = DecodeResult(success = false, error = "low contrast"),
        errorCorrection = ErrorCorrectionLevel.H,
        warnings = listOf("low contrast"),
        repairSuggestions = reasons
    )

    @Test
    fun brightWhiteImageOnWhiteBackdropAutoDarkensAndDecodes() = runBlocking {
        val whitePhoto = solidBitmap(Color.WHITE)
        val payload = "https://veilframe.app/image-fill"
        val design = QrDesign(
            style = QrStyle.IMAGE_FILL,
            outputSize = 512,
            imageSource = ImageSourceStyle(source = ImageSource.Memory(whitePhoto)),
            imageFillBackgroundColor = Color.WHITE,
            imageFillMaskColor = DEFAULT_IMAGE_FILL_MASK_COLOR
        )

        val resolved = design.withReadableImageFillMask()
        assertEquals(0x4D000000, resolved.imageFillMaskColor)
        assertEquals(
            "withReadableImageFillMask must be idempotent",
            resolved.imageFillMaskColor,
            resolved.withReadableImageFillMask().imageFillMaskColor
        )

        val result = QrGenerator.generateWithResult(payload, design, mode = GenerationMode.PARITY_EF)
        assertTrue("Expected Success but got $result", result is QrRenderResult.Success)
        val success = result as QrRenderResult.Success
        assertEquals(0x4D000000, success.design.imageFillMaskColor)
        assertTrue(
            "Expected contrast separation >= 0.50 but got ${success.report.contrast.separation}",
            success.report.contrast.separation >= 0.50f
        )

        val decoded = ZxingQrDecoder().decode(success.bitmap!!)
        assertTrue("Bright white IMAGE_FILL must decode via ZXing: ${decoded.error}", decoded.success)
        assertEquals(payload, decoded.text)
    }

    @Test
    fun darkPhotoOnWhiteBackdropPreservesExactEfDefaultMask() {
        val darkPhoto = solidBitmap(Color.rgb(16, 16, 16))
        val design = QrDesign(
            style = QrStyle.IMAGE_FILL,
            imageSource = ImageSourceStyle(source = ImageSource.Memory(darkPhoto)),
            imageFillBackgroundColor = Color.WHITE,
            imageFillMaskColor = DEFAULT_IMAGE_FILL_MASK_COLOR
        )

        val resolved = design.withReadableImageFillMask()
        assertEquals(DEFAULT_IMAGE_FILL_MASK_COLOR, resolved.imageFillMaskColor)
    }

    @Test
    fun customUserMaskColorIsNeverOverridden() {
        val whitePhoto = solidBitmap(Color.WHITE)
        val customRed = 0x33FF0000
        val customTransparent = 0x00000000

        val redDesign = QrDesign(
            style = QrStyle.IMAGE_FILL,
            imageSource = ImageSourceStyle(source = ImageSource.Memory(whitePhoto)),
            imageFillMaskColor = customRed
        )
        val transparentDesign = redDesign.copy(imageFillMaskColor = customTransparent)

        assertEquals(customRed, redDesign.withReadableImageFillMask().imageFillMaskColor)
        assertEquals(customTransparent, transparentDesign.withReadableImageFillMask().imageFillMaskColor)
    }

    @Test
    fun darkPhotoOnDarkBackdropAutoLightensTowardWhite() {
        val darkPhoto = solidBitmap(Color.rgb(8, 8, 8))
        val design = QrDesign(
            style = QrStyle.IMAGE_FILL,
            imageSource = ImageSourceStyle(source = ImageSource.Memory(darkPhoto)),
            imageFillBackgroundColor = Color.rgb(16, 16, 16),
            backdropStyle = BackdropStyle(color = Color.rgb(17, 17, 17)),
            palette = PaletteStyle(background = Color.rgb(17, 17, 17)),
            imageFillMaskColor = DEFAULT_IMAGE_FILL_MASK_COLOR
        )

        val resolved = design.withReadableImageFillMask()
        val mask = resolved.imageFillMaskColor
        assertEquals(255, Color.red(mask))
        assertEquals(255, Color.green(mask))
        assertEquals(255, Color.blue(mask))
        assertTrue("Expected lightened overlay alpha > 0x1A but got ${Color.alpha(mask)}", Color.alpha(mask) > 0x1A)
    }

    @Test
    fun animatedFramesWithBrightMiddleFrameResolveSharedReadableMask() {
        val frames = listOf(
            solidBitmap(Color.rgb(20, 20, 20)),
            solidBitmap(Color.WHITE),
            solidBitmap(Color.rgb(20, 20, 20))
        )
        val design = QrDesign(
            style = QrStyle.IMAGE_FILL,
            imageSource = ImageSourceStyle(source = ImageSource.Animated(frames, listOf(100, 100, 100))),
            imageFillBackgroundColor = Color.WHITE,
            imageFillMaskColor = DEFAULT_IMAGE_FILL_MASK_COLOR
        )

        val resolved = design.withReadableImageFillMask()
        assertEquals(0x4D000000, resolved.imageFillMaskColor)
    }

    @Test
    fun svgAndAnimatedSvgPathsApplyReadableMaskForBrightArtwork() {
        val whitePhoto = solidBitmap(Color.WHITE)
        val darkPhoto = solidBitmap(Color.rgb(16, 16, 16))
        val brightDesign = QrDesign(
            style = QrStyle.IMAGE_FILL,
            imageSource = ImageSourceStyle(source = ImageSource.Memory(whitePhoto)),
            imageFillMaskColor = DEFAULT_IMAGE_FILL_MASK_COLOR
        )
        val darkDesign = brightDesign.copy(
            imageSource = ImageSourceStyle(source = ImageSource.Memory(darkPhoto))
        )
        val brightAnim = brightDesign.copy(
            imageSource = ImageSourceStyle(
                source = ImageSource.Animated(listOf(darkPhoto, whitePhoto, darkPhoto), listOf(100, 100, 100))
            )
        )

        val brightSvg = QrGenerator.generateSvg("https://veilframe.app/", brightDesign, mode = GenerationMode.PARITY_EF)
        val darkSvg = QrGenerator.generateSvg("https://veilframe.app/", darkDesign, mode = GenerationMode.PARITY_EF)
        val brightAnimSvg = QrGenerator.generateAnimatedSvg("https://veilframe.app/", brightAnim, mode = GenerationMode.PARITY_EF)

        assertTrue("Bright static SVG should use resolved 0.302 opacity tint", brightSvg.contains("""opacity="0.302""""))
        assertTrue("Dark static SVG should keep EF 0.102 opacity tint", darkSvg.contains("""opacity="0.102""""))
        assertFalse("Bright animated SVG should not remain at 10% tint", brightAnimSvg.contains("""opacity="0.102""""))
    }

    @Test
    fun autoRepairMutatesImageFillMaskColorInsteadOfDeadFieldsAndTerminates() {
        val initial = QrDesign(
            style = QrStyle.IMAGE_FILL,
            imageFillMaskColor = DEFAULT_IMAGE_FILL_MASK_COLOR,
            dataColorDark = 0xFF123456.toInt(),
            dataColorLight = 0xFFABCDEF.toInt(),
            imageDataScale = 0.72f,
            allowTransparent = true
        )
        val report = dummyReport(listOf(RepairReason.INCREASE_CONTRAST))

        var current = initial
        val alphas = mutableListOf<Int>()
        for (i in 0 until 8) {
            val res = AutoRepairEngine.repair(current, report, "https://veilframe.app/")
            if (res.changesApplied.isEmpty()) break
            assertEquals("AutoRepair must not touch dead dataColorDark on IMAGE_FILL", 0xFF123456.toInt(), res.repairedDesign.dataColorDark)
            assertEquals("AutoRepair must not touch dead dataColorLight on IMAGE_FILL", 0xFFABCDEF.toInt(), res.repairedDesign.dataColorLight)
            assertEquals("AutoRepair must not touch dead imageDataScale on IMAGE_FILL", 0.72f, res.repairedDesign.imageDataScale)
            assertFalse(res.repairedDesign.allowTransparent)
            alphas.add(Color.alpha(res.repairedDesign.imageFillMaskColor))
            current = res.repairedDesign
        }

        assertEquals(listOf(0x66, 0x80, 0x99, 0xBF, 0xD9), alphas)
        assertNull("stepImageFillMaskColor must terminate at 0xD9", stepImageFillMaskColor(current))
        assertTrue(AutoRepairEngine.repair(current, report, "https://veilframe.app/").changesApplied.isEmpty())

        // Custom non-black/white tint terminates in one step
        val greenTint = initial.copy(imageFillMaskColor = 0xFF00FF00.toInt(), allowTransparent = false)
        val stepped = stepImageFillMaskColor(greenTint)
        assertEquals(0xD9000000.toInt(), stepped)
        assertNull(stepImageFillMaskColor(greenTint.copy(imageFillMaskColor = stepped!!)))
    }
}
