package com.veilframe.app.qr.ui

import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.View
import androidx.core.graphics.withSave
import kotlin.math.min

/**
 * Semi-transparent overlay drawn on top of the CameraX preview.
 * Draws a rounded-square viewfinder with corner brackets, mirroring
 * the classic QR scanner "targeting reticle" UX pattern.
 */
class QrScanOverlayView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    private val density = context.resources.displayMetrics.density

    private val themePrimaryColor: Int = com.google.android.material.color.MaterialColors.getColor(
        context,
        androidx.appcompat.R.attr.colorPrimary,
        0xFF00BCD4.toInt()
    )

    private val dimPaint = Paint().apply { color = 0xAA000000.toInt() }
    private val holePath = Path()
    private val cornerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = themePrimaryColor
        strokeWidth = 4f * density
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val finderRect = RectF()
    private val cornerArcRect = RectF()
    private val cornerLen = 28f * density
    private val cornerRadius = 12f * density

    init {
        contentDescription = "QR code viewfinder area. Align the QR code within this frame to scan."
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.view.View"
        info.contentDescription = "QR code viewfinder area. Align the QR code within this frame to scan."
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val side = min(w, h) * 0.7f
        val cx = w / 2f; val cy = h / 2f
        finderRect.set(cx - side / 2, cy - side / 2, cx + side / 2, cy + side / 2)
        holePath.reset()
        holePath.addRoundRect(finderRect, cornerRadius, cornerRadius, Path.Direction.CW)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        // Dim overlay clipped around the viewfinder hole (avoids black box with CLEAR on HW layers)
        canvas.withSave {
            clipOutPath(holePath)
            drawPaint(dimPaint)
        }

        // Corner brackets
        val l = finderRect.left; val t = finderRect.top
        val r = finderRect.right; val b = finderRect.bottom
        val cr = cornerLen

        // Top-left
        canvas.drawLine(l, t + cr, l, t + cornerRadius, cornerPaint)
        cornerArcRect.set(l, t, l + cornerRadius * 2, t + cornerRadius * 2)
        canvas.drawArc(cornerArcRect, 180f, 90f, false, cornerPaint)
        canvas.drawLine(l + cornerRadius, t, l + cr, t, cornerPaint)

        // Top-right
        canvas.drawLine(r - cr, t, r - cornerRadius, t, cornerPaint)
        cornerArcRect.set(r - cornerRadius * 2, t, r, t + cornerRadius * 2)
        canvas.drawArc(cornerArcRect, 270f, 90f, false, cornerPaint)
        canvas.drawLine(r, t + cornerRadius, r, t + cr, cornerPaint)

        // Bottom-left
        canvas.drawLine(l, b - cr, l, b - cornerRadius, cornerPaint)
        cornerArcRect.set(l, b - cornerRadius * 2, l + cornerRadius * 2, b)
        canvas.drawArc(cornerArcRect, 90f, 90f, false, cornerPaint)
        canvas.drawLine(l + cornerRadius, b, l + cr, b, cornerPaint)

        // Bottom-right
        canvas.drawLine(r - cr, b, r - cornerRadius, b, cornerPaint)
        cornerArcRect.set(r - cornerRadius * 2, b - cornerRadius * 2, r, b)
        canvas.drawArc(cornerArcRect, 0f, 90f, false, cornerPaint)
        canvas.drawLine(r, b - cr, r, b - cornerRadius, cornerPaint)
    }
}
