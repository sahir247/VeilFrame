package com.veilframe.app.qr

import android.graphics.Color
import com.google.zxing.BinaryBitmap
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.veilframe.app.qr.geometry.CircleNode
import com.veilframe.app.qr.geometry.IrSvgRenderer
import com.veilframe.app.qr.geometry.RectNode
import com.veilframe.app.qr.geometry.ResampleGeometryBuilder
import java.awt.Color as AwtColor
import java.awt.image.BufferedImage
import com.veilframe.app.qr.model.PaletteStyle
import com.veilframe.app.qr.model.QrDesign
import com.veilframe.app.qr.model.QrGeometry
import com.veilframe.app.qr.model.QrMatrix
import com.veilframe.app.qr.model.ResampleDitherMode
import com.veilframe.app.qr.model.ResampleStyle
import com.veilframe.app.qr.registry.QrStyleRegistry
import com.veilframe.app.qr.renderer.ArrayPixelSource
import com.veilframe.app.qr.renderer.ResampleRngMode
import com.veilframe.app.qr.renderer.ResampleSubpixelEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class ColoredDitherTest {

    private fun bt601Luma(argb: Int): Float {
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        return 0.299f * r + 0.587f * g + 0.114f * b
    }

    @Test
    fun `resample style display name is Dither`() {
        assertEquals("Dither", QrStyleRegistry.get(QrStyle.IMAGE_RESAMPLE).displayName)
    }

    @Test
    fun `colored dither propagates from QrStyleParams to QrDesign`() {
        val defaultDesign = QrDesign.fromQrStyleParams(QrStyleParams(style = QrStyle.IMAGE_RESAMPLE))
        assertFalse(defaultDesign.resampleStyle.coloredDither)

        val coloredDesign = QrDesign.fromQrStyleParams(
            QrStyleParams(style = QrStyle.IMAGE_RESAMPLE, resampleColoredDither = true)
        )
        assertTrue(coloredDesign.resampleStyle.coloredDither)
    }

    @Test
    fun `dark subpixels keep source hue while clamping BT601 luma to 80 or below`() {
        val samples = listOf(
            0xFFFFFFFF.toInt(),
            0xFFFF0000.toInt(),
            0xFF00FF00.toInt(),
            0xFF0000FF.toInt(),
            0xFFFFFF00.toInt(),
            0xFF00FFFF.toInt(),
            0xFFFF00FF.toInt(),
            0xFF102030.toInt(),
            0xFF000000.toInt(),
            0x00FF0000,
        )
        for (src in samples) {
            val dark = ResampleSubpixelEngine.colorizeDarkSubpixel(src, Color.WHITE)
            assertEquals("Output must be opaque", 0xFF, (dark ushr 24) and 0xFF)
            val luma = bt601Luma(dark)
            assertTrue("Expected luma <= 80.5 for 0x${src.toUInt().toString(16)}, got $luma", luma <= 80.5f)
        }

        // Pure red scaled by 80 / (255*0.299) keeps red strictly dominant over G and B
        val darkRed = ResampleSubpixelEngine.colorizeDarkSubpixel(0xFFFF0000.toInt(), Color.WHITE)
        assertTrue(((darkRed ushr 16) and 0xFF) > 200)
        assertEquals(0, (darkRed ushr 8) and 0xFF)
        assertEquals(0, darkRed and 0xFF)

        // Pure blue has luma 255*0.114 = 29.07 < 80 so it stays intact
        val darkBlue = ResampleSubpixelEngine.colorizeDarkSubpixel(0xFF0000FF.toInt(), Color.WHITE)
        assertEquals(0xFF0000FF.toInt(), darkBlue)
    }

    @Test
    fun `light subpixels blend 15 percent source into white maintaining at least 216 luma`() {
        val blackLight = ResampleSubpixelEngine.colorizeLightSubpixel(0xFF000000.toInt(), Color.WHITE)
        val expectedChannel = (255f * 0.85f).toInt()
        assertEquals(expectedChannel, (blackLight ushr 16) and 0xFF)
        assertEquals(expectedChannel, (blackLight ushr 8) and 0xFF)
        assertEquals(expectedChannel, blackLight and 0xFF)
        assertTrue("Expected luma >= 216, got ${bt601Luma(blackLight)}", bt601Luma(blackLight) >= 216f)

        val redLight = ResampleSubpixelEngine.colorizeLightSubpixel(0xFFFF0000.toInt(), Color.WHITE)
        assertEquals(255, (redLight ushr 16) and 0xFF)
        assertEquals(expectedChannel, (redLight ushr 8) and 0xFF)
        assertEquals(expectedChannel, redLight and 0xFF)

        // Transparent source composites cleanly over white background -> stays pure white
        val transparentLight = ResampleSubpixelEngine.colorizeLightSubpixel(0x00000000, Color.WHITE)
        assertEquals(0xFFFFFFFF.toInt(), transparentLight)
    }

    @Test
    fun `shared IR emits distinct colored dark and light subpixels matching SVG output`() {
        val matrix = QrMatrix("https://veilframe.app/color-dither", ErrorCorrectionLevel.H)
        val dim = matrix.size * 3
        val pixels = IntArray(dim * dim) { idx ->
            val x = idx % dim
            val y = idx / dim
            when {
                x < dim / 2 && y < dim / 2 -> 0xFFE63946.toInt() // Red quadrant
                x >= dim / 2 && y < dim / 2 -> 0xFF2A9D8F.toInt() // Teal quadrant
                x < dim / 2 && y >= dim / 2 -> 0xFFF4A261.toInt() // Orange quadrant
                else -> 0xFF457B9D.toInt() // Blue quadrant
            }
        }
        val pixelSource = ArrayPixelSource(dim, dim, pixels)
        val geometry = QrGeometry(
            matrixSize = matrix.size,
            outputWidth = 512,
            outputHeight = 512,
            quietZoneLeft = 1,
            quietZoneTop = 1,
            quietZoneRight = 1,
            quietZoneBottom = 1
        )
        val design = QrDesign(
            style = QrStyle.IMAGE_RESAMPLE,
            palette = PaletteStyle(foreground = Color.BLACK, background = Color.WHITE),
            resampleStyle = ResampleStyle(
                ditherMode = ResampleDitherMode.FLOYD_STEINBERG,
                coloredDither = true
            )
        )

        val ir = ResampleGeometryBuilder.generateGeometry(matrix, design, geometry, pixelSource = pixelSource)
        val rectFills = ir.rootNodes
            .filterIsInstance<RectNode>()
            .mapNotNull { it.fill as? Int }
            .toSet()

        val expectedDarkRed = ResampleSubpixelEngine.colorizeDarkSubpixel(0xFFE63946.toInt(), Color.WHITE)
        val expectedLightBlue = ResampleSubpixelEngine.colorizeLightSubpixel(0xFF457B9D.toInt(), Color.WHITE)

        assertTrue("IR should contain more than monochrome colors, found ${rectFills.size}", rectFills.size >= 6)
        assertTrue("IR should contain colored dark red", rectFills.contains(expectedDarkRed))
        assertTrue("IR should contain tinted light blue", rectFills.contains(expectedLightBlue))

        // Verify SVG renders the exact same canonical IR colors
        val svg = IrSvgRenderer.render(ir)
        val darkRedHex = String.format(Locale.US, "#%06x", expectedDarkRed and 0xFFFFFF)
        val lightBlueHex = String.format(Locale.US, "#%06x", expectedLightBlue and 0xFFFFFF)
        assertTrue("SVG must contain $darkRedHex", svg.lowercase(Locale.US).contains(darkRedHex))
        assertTrue("SVG must contain $lightBlueHex", svg.lowercase(Locale.US).contains(lightBlueHex))

        // Monochrome default must NOT emit colored fills
        val monoIr = ResampleGeometryBuilder.generateGeometry(
            matrix,
            design.copy(resampleStyle = design.resampleStyle.copy(coloredDither = false)),
            geometry,
            pixelSource = pixelSource
        )
        val monoFills = monoIr.rootNodes.filterIsInstance<RectNode>().mapNotNull { it.fill as? Int }.toSet()
        assertFalse("Monochrome IR must not contain colored dark red", monoFills.contains(expectedDarkRed))
    }

    @Test
    fun `colored dither IR rasterizes to a ZXing-decodable QR for both dither algorithms`() {
        val payload = "https://veilframe.app/color-dither-decode"
        val matrix = QrMatrix(payload, ErrorCorrectionLevel.H)
        val dim = matrix.size * 3
        val pixels = IntArray(dim * dim) { idx ->
            val x = idx % dim
            val y = idx / dim
            val r = (x * 255 / dim).coerceIn(0, 255)
            val g = (y * 255 / dim).coerceIn(0, 255)
            val b = (((x + y) * 127) / dim).coerceIn(0, 255)
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        val source = ArrayPixelSource(dim, dim, pixels)
        val size = 512
        val geometry = QrGeometry(
            matrixSize = matrix.size,
            outputWidth = size,
            outputHeight = size,
            quietZoneLeft = 2,
            quietZoneTop = 2,
            quietZoneRight = 2,
            quietZoneBottom = 2
        )

        for (mode in listOf(ResampleDitherMode.FLOYD_STEINBERG, ResampleDitherMode.STOCHASTIC_EF)) {
            val design = QrDesign(
                style = QrStyle.IMAGE_RESAMPLE,
                palette = PaletteStyle(foreground = Color.BLACK, background = Color.WHITE),
                resampleStyle = ResampleStyle(
                    seed = 42L,
                    rngMode = ResampleRngMode.DETERMINISTIC,
                    ditherMode = mode,
                    coloredDither = true
                )
            )
            val ir = ResampleGeometryBuilder.generateGeometry(matrix, design, geometry, pixelSource = source)
            val img = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
            val g2 = img.createGraphics()
            g2.color = AwtColor.WHITE
            g2.fillRect(0, 0, size, size)
            for (node in ir.rootNodes) {
                when (node) {
                    is RectNode -> {
                        val fillInt = node.fill as? Int
                        if (fillInt != null) {
                            g2.color = AwtColor(fillInt, true)
                            g2.fillRect(
                                node.x.toInt(),
                                node.y.toInt(),
                                Math.ceil(node.width.toDouble()).toInt(),
                                Math.ceil(node.height.toDouble()).toInt()
                            )
                        }
                        val strokeInt = node.stroke as? Int
                        if (strokeInt != null && node.strokeWidth > 0f) {
                            g2.color = AwtColor(strokeInt, true)
                            g2.stroke = java.awt.BasicStroke(node.strokeWidth)
                            g2.drawRect(node.x.toInt(), node.y.toInt(), node.width.toInt(), node.height.toInt())
                        }
                    }
                    is CircleNode -> {
                        val fillInt = node.fill as? Int
                        if (fillInt != null) {
                            g2.color = AwtColor(fillInt, true)
                            val d = (node.radius * 2f).toInt()
                            g2.fillOval((node.cx - node.radius).toInt(), (node.cy - node.radius).toInt(), d, d)
                        }
                    }
                    else -> Unit
                }
            }
            g2.dispose()
            val argb = img.getRGB(0, 0, size, size, null, 0, size)
            val bitmap = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(size, size, argb)))
            val decoded = MultiFormatReader().decode(bitmap)
            assertEquals("Failed to decode colored dither QR for $mode", payload, decoded.text)
        }
    }
}
