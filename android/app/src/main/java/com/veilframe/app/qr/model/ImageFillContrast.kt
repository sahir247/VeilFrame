package com.veilframe.app.qr.model

import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.graphics.scale
import com.veilframe.app.qr.QrStyle
import com.veilframe.app.qr.image.ImageColorAnalyzer
import kotlin.math.abs
import kotlin.math.roundToInt

/** EFQRCode 7.0.3 default IMAGE_FILL overlay tint (10% black). */
const val DEFAULT_IMAGE_FILL_MASK_COLOR = 0x1A000000

private const val IMAGE_FILL_SAMPLE_SIZE = 32
private const val IMAGE_FILL_MAX_SAMPLE_FRAMES = 3
private const val IMAGE_FILL_MIN_KEEP_EF_SEPARATION = 0.50f
private const val IMAGE_FILL_TARGET_SEPARATION = 0.55f
private const val IMAGE_FILL_MAX_AUTO_TINT_ALPHA = 0xB8 // 72%

/**
 * Strengthens the default EF `0x1A000000` (10% black) IMAGE_FILL overlay tint only when
 * bright/low-contrast artwork (or dark artwork on a dark backdrop) would fail to separate
 * dark QR modules from the backdrop.
 *
 * Preserves exact EF parity when:
 * - [QrDesign.style] is not [QrStyle.IMAGE_FILL]
 * - The user explicitly customized [QrDesign.imageFillMaskColor] away from [DEFAULT_IMAGE_FILL_MASK_COLOR]
 * - The default `0x1A000000` tint already provides at least 0.50 linear luminance separation
 *   on the worst sampled tail pixel (p90 on light backdrops, p10 on dark backdrops).
 */
fun QrDesign.withReadableImageFillMask(): QrDesign {
    if (style != QrStyle.IMAGE_FILL || imageFillMaskColor != DEFAULT_IMAGE_FILL_MASK_COLOR) {
        return this
    }

    val compositedBg = compositeOverWhite(backdropStyle.color ?: palette.background)
    val bgLum = ImageColorAnalyzer.relativeLuminance(compositedBg)
    val lightBackdrop = bgLum >= 0.5f
    val overlayR = if (lightBackdrop) 0 else 255
    val overlayG = if (lightBackdrop) 0 else 255
    val overlayB = if (lightBackdrop) 0 else 255

    val fillBg = compositeOverOpaque(imageFillBackgroundColor, compositedBg)
    val worstPixel = sampleWorstTailPixel(this, fillBg, lightBackdrop)
    val wr = Color.red(worstPixel)
    val wg = Color.green(worstPixel)
    val wb = Color.blue(worstPixel)

    fun separationForAlpha(alphaInt: Int): Float {
        val alpha = alphaInt / 255f
        val r = blendChannel(wr, overlayR, alpha)
        val g = blendChannel(wg, overlayG, alpha)
        val b = blendChannel(wb, overlayB, alpha)
        return abs(bgLum - ImageColorAnalyzer.relativeLuminance(r, g, b))
    }

    if (separationForAlpha(Color.alpha(DEFAULT_IMAGE_FILL_MASK_COLOR)) >= IMAGE_FILL_MIN_KEEP_EF_SEPARATION) {
        return this
    }

    var resolvedAlpha = IMAGE_FILL_MAX_AUTO_TINT_ALPHA
    var step = 0.15f
    while (step <= 0.72f + 1e-4f) {
        val candidate = (step * 255f).roundToInt().coerceAtMost(IMAGE_FILL_MAX_AUTO_TINT_ALPHA)
        if (separationForAlpha(candidate) >= IMAGE_FILL_TARGET_SEPARATION) {
            resolvedAlpha = candidate
            break
        }
        step += 0.05f
    }

    return copy(imageFillMaskColor = Color.argb(resolvedAlpha, overlayR, overlayG, overlayB))
}

/**
 * Computes the next monotonically stronger black (on light backdrops) or white (on dark backdrops)
 * overlay tint for [QrStyle.IMAGE_FILL] Auto-Repair. Returns `null` once maximum auto-repair
 * opacity (`0xD9` / 85%) is already applied with the matching polarity.
 */
fun stepImageFillMaskColor(design: QrDesign): Int? {
    val compositedBg = compositeOverWhite(design.backdropStyle.color ?: design.palette.background)
    val lightBackdrop = ImageColorAnalyzer.relativeLuminance(compositedBg) >= 0.5f
    val targetR = if (lightBackdrop) 0 else 255
    val targetG = if (lightBackdrop) 0 else 255
    val targetB = if (lightBackdrop) 0 else 255

    val current = design.imageFillMaskColor
    val currentAlpha = Color.alpha(current)
    val sameOverlayRgb =
        Color.red(current) == targetR && Color.green(current) == targetG && Color.blue(current) == targetB

    val nextAlpha = when {
        sameOverlayRgb && currentAlpha < 0x66 -> 0x66
        sameOverlayRgb && currentAlpha < 0x80 -> 0x80
        sameOverlayRgb && currentAlpha < 0x99 -> 0x99
        sameOverlayRgb && currentAlpha < 0xBF -> 0xBF
        sameOverlayRgb && currentAlpha < 0xD9 -> 0xD9
        sameOverlayRgb -> return null
        else -> maxOf(0x80, currentAlpha).coerceAtMost(0xD9)
    }

    return Color.argb(nextAlpha, targetR, targetG, targetB)
}

private fun sampleWorstTailPixel(design: QrDesign, fillBg: Int, lightBackdrop: Boolean): Int {
    val frames = collectSampleFrames(design)
    if (frames.isEmpty()) return fillBg

    val imageOpacity = design.imageSource.opacity.coerceIn(0f, 1f)
    val bgR = Color.red(fillBg)
    val bgG = Color.green(fillBg)
    val bgB = Color.blue(fillBg)

    var worstPixel = fillBg
    var worstLum = if (lightBackdrop) -1f else 2f

    for (frame in frames) {
        val tailPixel = sampleFrameTailPixel(frame, bgR, bgG, bgB, imageOpacity, lightBackdrop)
        val tailLum = ImageColorAnalyzer.relativeLuminance(tailPixel)
        if ((lightBackdrop && tailLum > worstLum) || (!lightBackdrop && tailLum < worstLum)) {
            worstLum = tailLum
            worstPixel = tailPixel
        }
    }
    return worstPixel
}

private fun collectSampleFrames(design: QrDesign): List<Bitmap> {
    val animated = design.imageSource.animatedFrames
    if (design.imageSource.isAnimated && !animated.isNullOrEmpty()) {
        val indices = linkedSetOf(0, animated.size / 2, animated.lastIndex)
        return indices.mapNotNull { idx ->
            animated.getOrNull(idx)?.takeIf { !it.isRecycled && it.width > 0 && it.height > 0 }
        }.take(IMAGE_FILL_MAX_SAMPLE_FRAMES)
    }
    val bmp = design.imageSource.bitmap
    return if (bmp != null && !bmp.isRecycled && bmp.width > 0 && bmp.height > 0) listOf(bmp) else emptyList()
}

private fun sampleFrameTailPixel(
    frame: Bitmap,
    bgR: Int,
    bgG: Int,
    bgB: Int,
    imageOpacity: Float,
    lightBackdrop: Boolean
): Int {
    val scaled = if (frame.width > IMAGE_FILL_SAMPLE_SIZE || frame.height > IMAGE_FILL_SAMPLE_SIZE) {
        frame.scale(IMAGE_FILL_SAMPLE_SIZE, IMAGE_FILL_SAMPLE_SIZE, filter = true)
    } else {
        frame
    }
    val w = scaled.width
    val h = scaled.height
    val pixels = IntArray(w * h)
    try {
        scaled.getPixels(pixels, 0, w, 0, 0, w, h)
    } finally {
        if (scaled !== frame && !scaled.isRecycled) scaled.recycle()
    }

    val composited = IntArray(pixels.size)
    val packed = LongArray(pixels.size)
    for (i in pixels.indices) {
        val px = pixels[i]
        val srcA = (Color.alpha(px) / 255f) * imageOpacity
        val r = blendChannel(bgR, Color.red(px), srcA)
        val g = blendChannel(bgG, Color.green(px), srcA)
        val b = blendChannel(bgB, Color.blue(px), srcA)
        val rgb = Color.rgb(r, g, b)
        composited[i] = rgb
        val lumBits = java.lang.Float.floatToRawIntBits(ImageColorAnalyzer.relativeLuminance(r, g, b)).toLong() and 0xFFFFFFFFL
        packed[i] = (lumBits shl 32) or (i.toLong() and 0xFFFFFFFFL)
    }
    packed.sort()
    val percentile = if (lightBackdrop) 0.90 else 0.10
    val targetIdx = ((packed.size - 1) * percentile).roundToInt().coerceIn(0, packed.lastIndex)
    val pixelIdx = (packed[targetIdx] and 0xFFFFFFFFL).toInt()
    return composited[pixelIdx]
}

private fun compositeOverWhite(color: Int): Int = compositeOverOpaque(color, Color.WHITE)

private fun compositeOverOpaque(fg: Int, bg: Int): Int {
    val alpha = Color.alpha(fg) / 255f
    if (alpha >= 1f) return Color.rgb(Color.red(fg), Color.green(fg), Color.blue(fg))
    if (alpha <= 0f) return Color.rgb(Color.red(bg), Color.green(bg), Color.blue(bg))
    return Color.rgb(
        blendChannel(Color.red(bg), Color.red(fg), alpha),
        blendChannel(Color.green(bg), Color.green(fg), alpha),
        blendChannel(Color.blue(bg), Color.blue(fg), alpha)
    )
}

private fun blendChannel(dst: Int, src: Int, srcAlpha: Float): Int =
    (src * srcAlpha + dst * (1f - srcAlpha)).roundToInt().coerceIn(0, 255)
