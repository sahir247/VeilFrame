package com.veilframe.app.ui.views

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.util.AttributeSet
import android.view.View
import kotlin.math.hypot
import kotlin.math.min

/**
 * Modern themed overlay drawn on top of CameraX `PreviewView` to render live
 * quadrilateral document boundaries, corner L-brackets, and hands-free Auto-Scan progress fill.
 */
class DocumentQuadOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private var targetCorners: List<PointF>? = null
    private var currentCorners: MutableList<PointF> = mutableListOf()
    private var frameWidth: Int = 1
    private var frameHeight: Int = 1

    private var accentColor: Int = 0xFF60A5FA.toInt()
    private var lockedColor: Int = 0xFF22C55E.toInt()
    private var isLocked: Boolean = false
    private var autoScanProgress: Float = 0f

    private val quadStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpToPx(2.5f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val bracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpToPx(4.5f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val quadFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val progressFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val quadPath = Path()
    private val viewCorners = Array(4) { PointF() }

    /** Updates the primary theme color and locked steady color used by the overlay. */
    fun setThemeColors(primaryColor: Int, steadyColor: Int = 0xFF22C55E.toInt()) {
        if (accentColor != primaryColor || lockedColor != steadyColor) {
            accentColor = primaryColor
            lockedColor = steadyColor
            postInvalidateOnAnimation()
        }
    }

    /** Sets the hands-free Auto-Scan sweep progress (`0f..1f`) filled smoothly inside the quad. */
    fun setAutoScanState(locked: Boolean, progress: Float) {
        val clamped = progress.coerceIn(0f, 1f)
        if (isLocked != locked || autoScanProgress != clamped) {
            isLocked = locked
            autoScanProgress = clamped
            postInvalidateOnAnimation()
        }
    }

    fun setDetectedQuad(corners: List<PointF>?, sourceWidth: Int, sourceHeight: Int) {
        this.targetCorners = corners
        this.frameWidth = if (sourceWidth > 0) sourceWidth else 1
        this.frameHeight = if (sourceHeight > 0) sourceHeight else 1

        if (corners == null) {
            currentCorners.clear()
        } else if (currentCorners.isEmpty() || currentCorners.size != corners.size) {
            currentCorners.clear()
            corners.forEach { currentCorners.add(PointF(it.x, it.y)) }
        } else {
            // QuadStabilizer already smooths and applies deadband; follow snappily without
            // stacking heavy double-EMA lag, snapping flat within a 1.5px frame deadband.
            val alpha = 0.65f
            for (i in corners.indices) {
                val dx = corners[i].x - currentCorners[i].x
                val dy = corners[i].y - currentCorners[i].y
                if (hypot(dx, dy) > 1.5f) {
                    currentCorners[i].x += alpha * dx
                    currentCorners[i].y += alpha * dy
                } else {
                    currentCorners[i].x = corners[i].x
                    currentCorners[i].y = corners[i].y
                }
            }
        }
        postInvalidateOnAnimation()
    }

    /** Convenience setter accepting OpenCV Point list and optional frameId. */
    fun setCorners(
        corners: List<org.opencv.core.Point>?,
        sourceWidth: Int = frameWidth,
        sourceHeight: Int = frameHeight,
        frameId: Long = 0L,
    ) {
        val pts = corners?.map { PointF(it.x.toFloat(), it.y.toFloat()) }
        setDetectedQuad(pts, sourceWidth, sourceHeight)
    }

    fun clear() {
        targetCorners = null
        currentCorners.clear()
        autoScanProgress = 0f
        isLocked = false
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (currentCorners.size != 4) return

        val viewW = width.toFloat()
        val viewH = height.toFloat()
        if (viewW <= 0f || viewH <= 0f) return

        // CameraX PreviewView with FIT_CENTER uniformly scales the full 4:3 camera stream so
        // the live quad always aligns with the uncropped sensor FOV.
        val fw = frameWidth.toFloat().coerceAtLeast(1f)
        val fh = frameHeight.toFloat().coerceAtLeast(1f)
        val scale = minOf(viewW / fw, viewH / fh)
        val scaledW = fw * scale
        val scaledH = fh * scale
        val offsetX = (viewW - scaledW) / 2f
        val offsetY = (viewH - scaledH) / 2f

        quadPath.reset()
        var minY = Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (i in 0 until 4) {
            val c = currentCorners[i]
            val vx = c.x * scale + offsetX
            val vy = c.y * scale + offsetY
            viewCorners[i].set(vx, vy)
            if (vy < minY) minY = vy
            if (vy > maxY) maxY = vy
        }

        quadPath.moveTo(viewCorners[0].x, viewCorners[0].y)
        quadPath.lineTo(viewCorners[1].x, viewCorners[1].y)
        quadPath.lineTo(viewCorners[2].x, viewCorners[2].y)
        quadPath.lineTo(viewCorners[3].x, viewCorners[3].y)
        quadPath.close()

        val activeColor = if (isLocked || autoScanProgress > 0f) lockedColor else accentColor
        val rgb = activeColor and 0x00FFFFFF

        // 1. Subtle interior tint
        quadFillPaint.color = (if (autoScanProgress > 0f) 0x22 else 0x2A).shl(24) or rgb
        canvas.drawPath(quadPath, quadFillPaint)

        // 2. Live Auto-Scan fill sweep rising inside the clipped quad
        if (autoScanProgress > 0.005f && maxY > minY) {
            val saveCount = canvas.save()
            canvas.clipPath(quadPath)
            val fillTop = maxY - (maxY - minY) * autoScanProgress
            progressFillPaint.color = 0x55.shl(24) or rgb
            canvas.drawRect(0f, fillTop, viewW, maxY, progressFillPaint)
            canvas.restoreToCount(saveCount)
        }

        // 3. Crisp outer polygon border
        quadStrokePaint.color = 0xE6.shl(24) or rgb
        canvas.drawPath(quadPath, quadStrokePaint)

        // 4. Rounded corner L-brackets (modern viewfinder aesthetic)
        bracketPaint.color = 0xFF.shl(24) or rgb
        val targetLen = dpToPx(24f)
        for (i in 0 until 4) {
            val prev = viewCorners[(i + 3) % 4]
            val curr = viewCorners[i]
            val next = viewCorners[(i + 1) % 4]
            val prevDist = hypot(prev.x - curr.x, prev.y - curr.y).coerceAtLeast(1f)
            val nextDist = hypot(next.x - curr.x, next.y - curr.y).coerceAtLeast(1f)
            val arm1 = min(targetLen, prevDist * 0.28f)
            val arm2 = min(targetLen, nextDist * 0.28f)
            canvas.drawLine(
                curr.x, curr.y,
                curr.x + (prev.x - curr.x) * (arm1 / prevDist),
                curr.y + (prev.y - curr.y) * (arm1 / prevDist),
                bracketPaint,
            )
            canvas.drawLine(
                curr.x, curr.y,
                curr.x + (next.x - curr.x) * (arm2 / nextDist),
                curr.y + (next.y - curr.y) * (arm2 / nextDist),
                bracketPaint,
            )
        }
    }

    private fun dpToPx(dp: Float): Float = dp * resources.displayMetrics.density
}
