package com.veilframe.app.qr.validation

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.veilframe.app.qr.QrGenerator
import com.veilframe.app.qr.QrStyle
import com.veilframe.app.qr.decoder.DecodeResult
import com.veilframe.app.qr.decoder.QrDecoder
import com.veilframe.app.qr.model.BackgroundStyle
import com.veilframe.app.qr.model.EyeStyle
import com.veilframe.app.qr.model.ImageSourceStyle
import com.veilframe.app.qr.model.ModuleStyle
import com.veilframe.app.qr.model.PaletteStyle
import com.veilframe.app.qr.model.QrDesign
import com.veilframe.app.qr.model.QrGeometry
import com.veilframe.app.qr.model.QrMatrix
import com.veilframe.app.qr.registry.QrStyleRegistry
import com.veilframe.app.qr.ui.QrStudioViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33])
class QrValidatorAndCapabilityTest {

    private fun makeMatrix(payload: String = "https://veilframe.app/qr-test"): QrMatrix {
        return QrGenerator.generateMatrix(payload)
    }

    private fun makeColorfulPhoto(size: Int = 256): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint()
        p.color = Color.rgb(190, 145, 95)
        c.drawRect(0f, 0f, size.toFloat(), size.toFloat(), p)
        p.color = Color.rgb(220, 185, 130)
        c.drawRect(0f, size * 0.5f, size.toFloat(), size.toFloat(), p)
        p.color = Color.rgb(70, 55, 45)
        c.drawCircle(size * 0.35f, size * 0.45f, size * 0.22f, p)
        return bmp
    }

    private fun withMockDecoder(expected: String, block: () -> Unit) {
        val prev = ScanabilityValidator.primaryDecoder
        try {
            ScanabilityValidator.primaryDecoder = object : QrDecoder {
                override val id: String = "MockVerifiedDecoder"
                override suspend fun decode(bitmap: Bitmap): DecodeResult =
                    DecodeResult(success = true, text = expected, decoderId = id, latencyMs = 1L)
            }
            block()
        } finally {
            ScanabilityValidator.primaryDecoder = prev
        }
    }

    @Test
    fun `image mask with transparent background and green finders passes strict validation`() {
        val payload = "https://veilframe.app/image-mask"
        val matrix = makeMatrix(payload)
        val photo = makeColorfulPhoto(256)
        val qrBmp = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        try {
            val design = QrDesign(
                style = QrStyle.IMAGE,
                palette = PaletteStyle(foreground = Color.BLACK, background = Color.TRANSPARENT),
                dataColorDark = Color.BLACK,
                dataColorLight = Color.WHITE,
                positionDarkColor = 0xFF5CB84E.toInt(),
                positionLightColor = Color.WHITE,
                imageDataScale = 0.35f,
                allowTransparent = true,
                quietZoneModules = 1,
                explicitQuietZone = 1,
                outputSize = 512,
                imageSource = ImageSourceStyle(source = com.veilframe.app.qr.model.ImageSource.Memory(photo)),
            )
            QrGenerator.renderToCanvas(matrix, design, Canvas(qrBmp))
            withMockDecoder(payload) {
                val report = runBlocking {
                    ScanabilityValidator.validateStrict(qrBmp, design, matrix, payload)
                }
                assertTrue(
                    "Transparent background must not flip polarity negative (was ${report.contrast.separation})",
                    report.contrast.separation > 0.5f,
                )
                assertTrue("Green #5CB84E finders on white ring must pass", report.finders.findersIntact)
                assertTrue("Expected scannable IMAGE QR, warnings=${report.warnings}", report.isScanReady)
            }
        } finally {
            qrBmp.recycle()
            photo.recycle()
        }
    }

    @Test
    fun `image mask with transparent light modules over midtone photo does not invert polarity`() {
        val payload = "https://veilframe.app/transparent-light"
        val matrix = makeMatrix(payload)
        val photo = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(215, 200, 175))
        }
        val qrBmp = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        try {
            val design = QrDesign(
                style = QrStyle.IMAGE,
                palette = PaletteStyle(foreground = Color.BLACK, background = Color.TRANSPARENT),
                dataColorDark = Color.BLACK,
                dataColorLight = Color.TRANSPARENT,
                positionDarkColor = 0xFF5CB84E.toInt(),
                positionLightColor = Color.WHITE,
                imageDataScale = 0.35f,
                allowTransparent = true,
                quietZoneModules = 1,
                explicitQuietZone = 1,
                outputSize = 512,
                imageSource = ImageSourceStyle(source = com.veilframe.app.qr.model.ImageSource.Memory(photo)),
            )
            QrGenerator.renderToCanvas(matrix, design, Canvas(qrBmp))
            withMockDecoder(payload) {
                val report = runBlocking {
                    ScanabilityValidator.validateStrict(qrBmp, design, matrix, payload)
                }
                assertTrue(
                    "Separation must be positive (got ${report.contrast.separation})",
                    report.contrast.separation > 0f,
                )
                assertTrue("Expected scannable report, warnings=${report.warnings}", report.isScanReady)
            }
        } finally {
            qrBmp.recycle()
            photo.recycle()
        }
    }

    @Test
    fun `inverted basic qr passes finder integrity and separator checks`() {
        val payload = "https://veilframe.app/inverted"
        val matrix = makeMatrix(payload)
        val qrBmp = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        try {
            val design = QrDesign(
                style = QrStyle.BASIC,
                palette = PaletteStyle(foreground = Color.WHITE, background = Color.BLACK),
                background = BackgroundStyle.Solid(Color.BLACK),
                eyeStyle = EyeStyle(outerColor = Color.WHITE, innerColor = Color.WHITE),
                quietZoneModules = 4,
                explicitQuietZone = 4,
                outputSize = 512,
            )
            QrGenerator.renderToCanvas(matrix, design, Canvas(qrBmp))
            withMockDecoder(payload) {
                val report = runBlocking {
                    ScanabilityValidator.validateStrict(qrBmp, design, matrix, payload)
                }
                assertTrue("Inverted finder must be intact", report.finders.findersIntact)
                assertTrue("Inverted separator must be clear", report.finders.separatorsClear)
                assertTrue("Inverted contrast must be adequate (${report.contrast.separation})", report.contrast.isContrastAdequate)
                assertTrue("Inverted QR must pass strict validation, warnings=${report.warnings}", report.isScanReady)
            }
        } finally {
            qrBmp.recycle()
        }
    }

    @Test
    fun `obstructed separator allows decoded artistic style while keeping basic strictly rejected`() {
        val payload = "https://veilframe.app/separator-gate"
        val matrix = makeMatrix(payload)
        val lineBmp = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        val basicBmp = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        try {
            val lineDesign = QrDesign(style = QrStyle.LINE, quietZoneModules = 1, explicitQuietZone = 1, outputSize = 512)
            val basicDesign = QrDesign(style = QrStyle.BASIC, quietZoneModules = 4, explicitQuietZone = 4, outputSize = 512)

            QrGenerator.renderToCanvas(matrix, lineDesign, Canvas(lineBmp))
            QrGenerator.renderToCanvas(matrix, basicDesign, Canvas(basicBmp))

            fun paintDarkSeparator(bmp: Bitmap, design: QrDesign) {
                val geom = QrGeometry(
                    matrixSize = matrix.size,
                    outputWidth = bmp.width,
                    outputHeight = bmp.height,
                    quietZoneModules = design.quietZoneModules,
                )
                val c = Canvas(bmp)
                val p = Paint().apply { color = Color.BLACK; style = Paint.Style.FILL }
                for (r in 0..7) {
                    val (cx, cy) = geom.moduleCenter(7, r)
                    c.drawRect(cx - geom.moduleSize / 2f, cy - geom.moduleSize / 2f, cx + geom.moduleSize / 2f, cy + geom.moduleSize / 2f, p)
                }
                for (col in 0..7) {
                    val (cx, cy) = geom.moduleCenter(col, 7)
                    c.drawRect(cx - geom.moduleSize / 2f, cy - geom.moduleSize / 2f, cx + geom.moduleSize / 2f, cy + geom.moduleSize / 2f, p)
                }
            }

            paintDarkSeparator(lineBmp, lineDesign)
            paintDarkSeparator(basicBmp, basicDesign)

            withMockDecoder(payload) {
                val lineReport = runBlocking { ScanabilityValidator.validateStrict(lineBmp, lineDesign, matrix, payload) }
                val basicReport = runBlocking { ScanabilityValidator.validateStrict(basicBmp, basicDesign, matrix, payload) }
                assertFalse("BASIC must remain strictly rejected when separator is obstructed", basicReport.finders.separatorsClear)
                assertFalse("BASIC must stay fail-closed", basicReport.isScanReady)
                assertTrue("Decoded artistic LINE QR must not be falsely rejected, warnings=${lineReport.warnings}", lineReport.isScanReady)
            }
        } finally {
            lineBmp.recycle()
            basicBmp.recycle()
        }
    }

    @Test
    fun `style registry and viewmodel capability mappings stay truthful`() {
        val resampleDef = QrStyleRegistry.get(QrStyle.IMAGE_RESAMPLE)
        assertFalse("IMAGE_RESAMPLE ignores dataShape and must hide it", resampleDef.supportsDataShape)

        val lineDef = QrStyleRegistry.get(QrStyle.LINE)
        assertFalse(lineDef.supportsDataShape)
        assertFalse(lineDef.supportsDataScale)
        assertFalse(lineDef.supportsTimingAndAlignment)
        assertFalse(lineDef.supportsGradients)

        val randomDef = QrStyleRegistry.get(QrStyle.RANDOM_RECTANGLE)
        assertFalse(randomDef.supportsDataShape)
        assertFalse(randomDef.supportsDataScale)
        assertFalse(randomDef.supportsFinderStyle)
        assertFalse(randomDef.supportsTimingAndAlignment)

        val vm = QrStudioViewModel(Application())
        vm.updateContent("https://veilframe.app")

        // D25 respects dataScale slider instead of ignoring it with hardcoded 1.0f.
        vm.updateStyle(QrStyle.D25)
        assertEquals(1.0f, vm.buildDesignFromState(vm.state.value).moduleStyle.scale, 0.001f)
        vm.updateDataScale(0.6f)
        assertEquals(0.6f, vm.buildDesignFromState(vm.state.value).moduleStyle.scale, 0.001f)

        // Image fine zone size setters stay synchronized with buildDesignFromState.
        vm.updateStyle(QrStyle.IMAGE)
        vm.updateImagePositionParams(Color.BLACK, Color.WHITE, 1.25f)
        vm.updateImageTimingParams(Color.BLACK, Color.WHITE, 0.70f)
        vm.updateImageAlignParams(Color.BLACK, Color.WHITE, 0.80f)
        val built = vm.buildDesignFromState(vm.state.value)
        assertEquals(1.25f, built.positionSize, 0.001f)
        assertEquals(0.70f, built.timingSize, 0.001f)
        assertEquals(0.80f, built.alignSize, 0.001f)

        // Fresh session reset clears content and restores default style.
        vm.terminateSession()
        assertEquals("", vm.state.value.content)
        assertEquals(QrStyle.BASIC, vm.state.value.style)
    }
}
