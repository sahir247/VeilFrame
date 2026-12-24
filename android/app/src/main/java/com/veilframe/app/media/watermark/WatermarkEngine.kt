package com.veilframe.app.media.watermark

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import com.veilframe.app.media.ImageEditState
import androidx.core.graphics.toColorInt

/**
 * Dedicated engine for text watermark rendering.
 * Supports all 9 spatial anchor positions, custom colors, opacity, and typography.
 */
object WatermarkEngine {

    internal data class PreparedWatermark(
        val text: String,
        val paint: Paint,
        val baselineX: Float,
        val baselineY: Float
    )

    internal fun prepareWatermark(canvasWidth: Int, canvasHeight: Int, state: ImageEditState): PreparedWatermark? {
        if (state.watermarkText.isBlank() || canvasWidth <= 0 || canvasHeight <= 0) return null
        val scale = (canvasWidth.toFloat() / 1000f).coerceIn(0.5f, 4.0f)
        val fontSizePx = state.watermarkSize.toFloat() * scale
        val normOpacity = if (state.watermarkOpacity > 1.0f) {
            (state.watermarkOpacity / 100f).coerceIn(0.05f, 1.0f)
        } else {
            state.watermarkOpacity.coerceIn(0.05f, 1.0f)
        }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = parseColor(state.watermarkColor)
            alpha = (normOpacity * 255f).toInt().coerceIn(0, 255)
            textSize = fontSizePx
            style = Paint.Style.FILL
            typeface = resolveTypeface(state.watermarkFont)
            setShadowLayer(4f * scale, 2f * scale, 2f * scale, Color.argb((normOpacity * 160f).toInt(), 0, 0, 0))
        }
        val text = state.watermarkText
        val textWidth = textPaint.measureText(text)
        val textBounds = Rect()
        textPaint.getTextBounds(text, 0, text.length, textBounds)
        val textHeight = textBounds.height().toFloat()
        val margin = 28f * scale
        val (x, y) = computeCoordinates(
            position = state.watermarkPosition,
            canvasWidth = canvasWidth.toFloat(),
            canvasHeight = canvasHeight.toFloat(),
            textWidth = textWidth,
            textHeight = textHeight,
            margin = margin
        )
        return PreparedWatermark(text, textPaint, x, y)
    }

    fun applyWatermark(src: Bitmap, state: ImageEditState): Bitmap {
        if (state.watermarkText.isBlank()) return src
        val prepared = checkNotNull(prepareWatermark(src.width, src.height, state)) {
            "Cannot watermark an empty image"
        }
        val config = src.config?.takeUnless { it == Bitmap.Config.HARDWARE } ?: Bitmap.Config.ARGB_8888
        val stamped = checkNotNull(src.copy(config, true)) { "Unable to allocate watermarked image" }
        try {
            Canvas(stamped).drawText(prepared.text, prepared.baselineX, prepared.baselineY, prepared.paint)
            return stamped
        } catch (failure: Throwable) {
            stamped.recycle()
            throw failure
        }
    }

    fun computeCoordinates(
        position: String,
        canvasWidth: Float,
        canvasHeight: Float,
        textWidth: Float,
        textHeight: Float,
        margin: Float
    ): Pair<Float, Float> {
        val clean = position.lowercase().replace("_", "-")
        return when (clean) {
            "top-left" -> margin to (margin + textHeight)
            "top-center" -> ((canvasWidth - textWidth) / 2f) to (margin + textHeight)
            "top-right" -> (canvasWidth - textWidth - margin) to (margin + textHeight)
            "center-left" -> margin to ((canvasHeight + textHeight) / 2f)
            "center" -> ((canvasWidth - textWidth) / 2f) to ((canvasHeight + textHeight) / 2f)
            "center-right" -> (canvasWidth - textWidth - margin) to ((canvasHeight + textHeight) / 2f)
            "bottom-left" -> margin to (canvasHeight - margin)
            "bottom-center" -> ((canvasWidth - textWidth) / 2f) to (canvasHeight - margin)
            "bottom-right" -> (canvasWidth - textWidth - margin) to (canvasHeight - margin)
            else -> (canvasWidth - textWidth - margin) to (canvasHeight - margin)
        }
    }

    private fun parseColor(colorStr: String): Int {
        val clean = colorStr.trim().lowercase()
        return try {
            when (clean) {
                "white" -> Color.WHITE
                "black" -> Color.BLACK
                "red" -> "#EF4444".toColorInt()
                "yellow" -> "#EAB308".toColorInt()
                "blue" -> "#3B82F6".toColorInt()
                "green" -> "#10B981".toColorInt()
                "cyan" -> "#06B6D4".toColorInt()
                "magenta" -> "#D946EF".toColorInt()
                "orange" -> "#F97316".toColorInt()
                "gold" -> "#F59E0B".toColorInt()
                "emerald" -> "#059669".toColorInt()
                "teal" -> "#14B8A6".toColorInt()
                "violet" -> "#8B5CF6".toColorInt()
                "pink" -> "#EC4899".toColorInt()
                "coral" -> "#F43F5E".toColorInt()
                "slate" -> "#64748B".toColorInt()
                else -> {
                    val hex = if (colorStr.startsWith("#")) colorStr else "#$colorStr"
                    hex.toColorInt()
                }
            }
        } catch (_: Exception) {
            Color.WHITE
        }
    }

    private fun resolveTypeface(fontName: String): Typeface {
        val clean = fontName.trim().lowercase()
        return when (clean) {
            "bold", "heavy" -> Typeface.DEFAULT_BOLD
            "light" -> Typeface.create("sans-serif-light", Typeface.NORMAL)
            "thin" -> Typeface.create("sans-serif-thin", Typeface.NORMAL)
            "condensed" -> Typeface.create("sans-serif-condensed", Typeface.NORMAL)
            "condensed bold" -> Typeface.create("sans-serif-condensed", Typeface.BOLD)
            "serif" -> Typeface.SERIF
            "serif bold" -> Typeface.create(Typeface.SERIF, Typeface.BOLD)
            "serif italic" -> Typeface.create(Typeface.SERIF, Typeface.ITALIC)
            "monospace", "mono" -> Typeface.MONOSPACE
            "mono bold", "monospace bold" -> Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            "cursive", "script" -> Typeface.create("cursive", Typeface.NORMAL)
            "casual" -> Typeface.create("casual", Typeface.NORMAL)
            "black", "heavy black" -> Typeface.create("sans-serif-black", Typeface.NORMAL)
            else -> Typeface.SANS_SERIF
        }
    }
}
