package com.veilframe.app.qr.geometry

import android.graphics.Bitmap
import com.veilframe.app.qr.model.AsciiProtection
import com.veilframe.app.qr.model.AsciiGlyph
import com.veilframe.app.qr.renderer.AsciiSymbols
import com.veilframe.app.qr.model.ImageSourceStyle
import com.veilframe.app.qr.model.QrGeometry
import com.veilframe.app.qr.model.QrMatrix
import com.veilframe.app.qr.renderer.AsciiTexture
import com.veilframe.app.qr.renderer.BitmapPixelSource
import com.veilframe.app.qr.renderer.ImageScaleResolver
import com.veilframe.app.qr.renderer.PixelSource
import com.veilframe.app.qr.renderer.PreScaledPixelSource
import com.veilframe.app.qr.renderer.ResampleSubpixelEngine
import kotlin.math.roundToInt

/** Keep the source borrowed. Only the frame actually drawn needs a texture. */
internal class AsciiGridNode(
    private val matrix: QrMatrix,
    private val source: PixelSource?,
    private val style: ImageSourceStyle,
    private val protection: AsciiProtection,
    private val geometry: QrGeometry,
    private val outputSize: Int,
    private val glyph: AsciiGlyph? = null,
) : QrGeometryNode {
    fun withImage(draw: (ImageNode) -> Unit) {
        val texture = if (glyph != null) AsciiSymbols(matrix, glyph, outputSize)
            else AsciiTexture(matrix, protection, sampleTones(checkNotNull(source)), style.opacity, outputSize)
        val strip = IntArray(texture.stripHeight * texture.width)
        val bmp = Bitmap.createBitmap(texture.width, texture.width, Bitmap.Config.ARGB_8888)
        try {
            repeat(matrix.size) { y ->
                texture.writeStrip(y, strip)
                bmp.setPixels(strip, 0, texture.width, 0, y * texture.stripHeight, texture.width, texture.stripHeight)
            }
            val side = geometry.moduleSize * matrix.size
            draw(ImageNode(geometry.offsetX, geometry.offsetY, side, side, bitmap = bmp, preserveAspectRatio = "none",
                style = "image-rendering:pixelated", filterBitmap = side < texture.width))
        } finally {
            bmp.recycle()
        }
    }

    private fun sampleTones(source: PixelSource): ByteArray {
        val size = matrix.size * 3
        val scaled = when (source) {
            is BitmapPixelSource -> ImageScaleResolver.createPreScaledSource(source.bitmap, size, size, style.scaleMode)
            is PreScaledPixelSource -> if (source.width == size && source.height == size) source
                else ImageScaleResolver.createPreScaledArraySource(source, size, size, style.scaleMode)
            else -> ImageScaleResolver.createPreScaledArraySource(source, size, size, style.scaleMode)
        }
        try {
            val pixels = scaled.pixels ?: IntArray(size * size).also {
                checkNotNull(scaled.bitmap).getPixels(it, 0, size, 0, 0, size, size)
            }
            return ByteArray(size * size) { i ->
                (255 * ResampleSubpixelEngine.computeThreshold(pixels[i], style)).roundToInt().toByte()
            }
        } finally {
            if (source is BitmapPixelSource && scaled.bitmap !== source.bitmap) scaled.bitmap?.recycle()
        }
    }
}
