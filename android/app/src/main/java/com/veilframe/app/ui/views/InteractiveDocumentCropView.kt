package com.veilframe.app.ui.views

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.core.graphics.withSave
import androidx.core.view.ViewCompat
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Interactive 4-corner document cropping view (FairScan style).
 * Displays full uncropped source photo with draggable corner handles,
 * darkened background scrim outside the selected quadrilateral, edge-gesture
 * exclusion around corners, and a 3x zoomed circular loupe over the active corner.
 */
class InteractiveDocumentCropView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var sourceBitmap: Bitmap? = null
    private var displayRotationDegrees: Int = 0
    // Corners in source bitmap pixel coordinates: [0: TL, 1: TR, 2: BR, 3: BL]
    private val corners = mutableListOf<PointF>()
    private var activeCornerIndex = -1
    private var selectedCornerIndex = -1
    private var lastTouchViewX = 0f
    private var lastTouchViewY = 0f
    private var loupeActive = false
    private var loupeCornerIndex = -1
    private var loupeHideAtUptimeMs = 0L

    /** Monotonic interaction revision; asynchronous detection must not overwrite user input. */
    var interactionRevision: Long = 0L
        private set

    var onCornerTouched: ((Int) -> Unit)? = null

    private val touchRadius = dpToPx(40f)
    private val handleOuterRadius = dpToPx(14f)
    private val handleInnerRadius = dpToPx(6f)
    private val loupeRadius = dpToPx(60f)
    private val loupeOffset = dpToPx(40f)
    private val loupeMargin = dpToPx(8f)
    private val loupeBorderWidth = dpToPx(3f)
    private val loupeZoom = 3f

    private val quadPath = Path()
    private val maskPath = Path()
    private val loupeClipPath = Path()
    private val loupeMatrix = Matrix()
    private val viewCorners = Array(4) { PointF() }
    private val exclusionRects = mutableListOf<Rect>()

    private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xAA000000.toInt() // 66% black scrim outside the quad
        style = Paint.Style.FILL
    }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF00E5FF.toInt() // Neon cyan edge line
        strokeWidth = dpToPx(2.5f)
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val loupeLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xCC00E5FF.toInt()
        strokeWidth = dpToPx(2.5f)
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val loupeBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF00E5FF.toInt()
        strokeWidth = loupeBorderWidth
        style = Paint.Style.STROKE
    }

    private val loupeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF101216.toInt()
        style = Paint.Style.FILL
    }

    private val loupeCrosshairPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xE6FFFFFF.toInt()
        strokeWidth = dpToPx(1.5f)
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val handleOuterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF00E5FF.toInt()
        style = Paint.Style.FILL
    }

    private val handleInnerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }

    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    private val imageMatrixInverse = Matrix()
    private val displayMatrix = Matrix()
    private val scratchPt = FloatArray(2)

    private val hideLoupeRunnable = Runnable {
        if (!loupeActive) {
            loupeCornerIndex = -1
            invalidate()
        }
    }

    fun setDisplayRotation(degrees: Int) {
        val norm = ((degrees % 360) + 360) % 360
        if (displayRotationDegrees == norm) return
        displayRotationDegrees = norm
        invalidate()
    }

    fun getDisplayRotation(): Int = displayRotationDegrees

    private fun updateDisplayMatrix(viewW: Float, viewH: Float, bmp: Bitmap): Boolean {
        if (viewW <= 0f || viewH <= 0f || bmp.width <= 0 || bmp.height <= 0) return false
        val bw = bmp.width.toFloat()
        val bh = bmp.height.toFloat()
        val swap = displayRotationDegrees == 90 || displayRotationDegrees == 270
        val rotW = if (swap) bh else bw
        val rotH = if (swap) bw else bh
        val scale = minOf(viewW / rotW, viewH / rotH)
        displayMatrix.reset()
        displayMatrix.postTranslate(-bw / 2f, -bh / 2f)
        if (displayRotationDegrees != 0) {
            displayMatrix.postRotate(displayRotationDegrees.toFloat())
        }
        displayMatrix.postScale(scale, scale)
        displayMatrix.postTranslate(viewW / 2f, viewH / 2f)
        displayMatrix.invert(imageMatrixInverse)
        return true
    }

    fun setSource(bitmap: Bitmap, initialCorners: List<PointF>?) {
        interactionRevision++
        this.sourceBitmap = bitmap
        corners.clear()
        if (initialCorners != null && initialCorners.size == 4) {
            initialCorners.forEach { corners.add(PointF(it.x, it.y)) }
        } else {
            // Default to inset 5% boundary
            val w = bitmap.width.toFloat()
            val h = bitmap.height.toFloat()
            corners.add(PointF(w * 0.05f, h * 0.05f)) // TL
            corners.add(PointF(w * 0.95f, h * 0.05f)) // TR
            corners.add(PointF(w * 0.95f, h * 0.95f)) // BR
            corners.add(PointF(w * 0.05f, h * 0.95f)) // BL
        }
        activeCornerIndex = -1
        loupeActive = false
        loupeCornerIndex = -1
        removeCallbacks(hideLoupeRunnable)
        invalidate()
    }

    fun getCornersInSource(): List<PointF> {
        return corners.map { PointF(it.x, it.y) }
    }

    fun setCorners(newCorners: List<PointF>) {
        if (newCorners.size == 4) {
            interactionRevision++
            corners.clear()
            newCorners.forEach { corners.add(PointF(it.x, it.y)) }
            activeCornerIndex = -1
            invalidate()
        }
    }

    fun setSelectedCorner(index: Int) {
        selectedCornerIndex = if (index in 0..3) index else -1
        invalidate()
    }

    /** Moves one corner by a normalized fraction in screen space and flashes the zoom loupe. */
    fun nudgeCorner(index: Int, dxFraction: Float, dyFraction: Float): Boolean {
        val bmp = sourceBitmap ?: return false
        if (index !in 0..3 || corners.size != 4) return false
        interactionRevision++
        selectedCornerIndex = index
        val (srcDxFrac, srcDyFrac) = when (displayRotationDegrees) {
            90 -> dyFraction to -dxFraction
            180 -> -dxFraction to -dyFraction
            270 -> -dyFraction to dxFraction
            else -> dxFraction to dyFraction
        }
        val c = corners[index]
        c.x = (c.x + bmp.width * srcDxFrac).coerceIn(0f, bmp.width.toFloat())
        c.y = (c.y + bmp.height * srcDyFrac).coerceIn(0f, bmp.height.toFloat())
        if (width > 0 && height > 0 && updateDisplayMatrix(width.toFloat(), height.toFloat(), bmp)) {
            scratchPt[0] = c.x
            scratchPt[1] = c.y
            displayMatrix.mapPoints(scratchPt)
            lastTouchViewX = scratchPt[0]
            lastTouchViewY = scratchPt[1]
        }
        showLoupeTemporarily(index)
        invalidate()
        return true
    }

    fun resetToFullImage() {
        val bmp = sourceBitmap ?: return
        interactionRevision++
        val w = bmp.width.toFloat()
        val h = bmp.height.toFloat()
        corners.clear()
        corners.add(PointF(0f, 0f))
        corners.add(PointF(w, 0f))
        corners.add(PointF(w, h))
        corners.add(PointF(0f, h))
        invalidate()
    }

    private fun showLoupeTemporarily(cornerIdx: Int) {
        removeCallbacks(hideLoupeRunnable)
        loupeCornerIndex = cornerIdx
        loupeActive = false
        loupeHideAtUptimeMs = SystemClock.uptimeMillis() + LOUPE_HOLD_MS
        postDelayed(hideLoupeRunnable, LOUPE_HOLD_MS)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(hideLoupeRunnable)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bmp = sourceBitmap ?: return
        if (bmp.isRecycled) return

        val viewW = width.toFloat()
        val viewH = height.toFloat()
        if (!updateDisplayMatrix(viewW, viewH, bmp)) return

        // Draw image
        canvas.drawBitmap(bmp, displayMatrix, bitmapPaint)

        if (corners.size != 4) return

        // Transform corners to view coordinates
        for (i in 0 until 4) {
            val c = corners[i]
            scratchPt[0] = c.x
            scratchPt[1] = c.y
            displayMatrix.mapPoints(scratchPt)
            viewCorners[i].set(scratchPt[0], scratchPt[1])
        }
        updateCornerGestureExclusion(viewW.toInt(), viewH.toInt())

        // Draw dark mask outside quad
        maskPath.reset()
        maskPath.addRect(0f, 0f, viewW, viewH, Path.Direction.CW)
        quadPath.reset()
        quadPath.moveTo(viewCorners[0].x, viewCorners[0].y)
        quadPath.lineTo(viewCorners[1].x, viewCorners[1].y)
        quadPath.lineTo(viewCorners[2].x, viewCorners[2].y)
        quadPath.lineTo(viewCorners[3].x, viewCorners[3].y)
        quadPath.close()

        canvas.withSave {
            clipOutPath(quadPath)
            drawPaint(maskPaint)
        }

        // Draw boundary stroke
        canvas.drawPath(quadPath, strokePaint)

        // Draw corner handles
        for ((idx, pt) in viewCorners.withIndex()) {
            val highlighted = idx == activeCornerIndex || idx == selectedCornerIndex
            val rOuter = if (highlighted) handleOuterRadius * 1.35f else handleOuterRadius
            val rInner = if (highlighted) handleInnerRadius * 1.35f else handleInnerRadius
            canvas.drawCircle(pt.x, pt.y, rOuter, handleOuterPaint)
            canvas.drawCircle(pt.x, pt.y, rInner, handleInnerPaint)
        }

        // Draw FairScan-style 3x circular corner magnifier loupe
        drawCornerLoupe(canvas, bmp, viewW, viewH)
    }

    private fun drawCornerLoupe(canvas: Canvas, bmp: Bitmap, viewW: Float, viewH: Float) {
        val idx = if (activeCornerIndex in 0..3) activeCornerIndex else loupeCornerIndex
        if (idx !in 0..3) return

        val now = SystemClock.uptimeMillis()
        val alphaFactor = when {
            loupeActive || activeCornerIndex in 0..3 -> 1f
            now < loupeHideAtUptimeMs -> {
                val remaining = loupeHideAtUptimeMs - now
                if (remaining < LOUPE_FADE_MS) {
                    postInvalidateOnAnimation()
                    (remaining.toFloat() / LOUPE_FADE_MS.toFloat()).coerceIn(0f, 1f)
                } else {
                    1f
                }
            }
            else -> return
        }

        val focus = viewCorners[idx]
        val anchorX = if (activeCornerIndex in 0..3) lastTouchViewX else focus.x
        val anchorY = if (activeCornerIndex in 0..3) lastTouchViewY else focus.y
        val (centerX, centerY) = computeLoupeCenterPx(
            anchorX = anchorX,
            anchorY = anchorY,
            loupeRadiusPx = loupeRadius,
            offsetPx = loupeOffset,
            marginPx = loupeMargin,
            containerWidthPx = viewW,
            containerHeightPx = viewH,
        )
        val center = PointF(centerX, centerY)

        val alphaInt = (alphaFactor * 255f).roundToInt().coerceIn(0, 255)
        loupeBgPaint.alpha = alphaInt
        loupeBorderPaint.alpha = alphaInt
        loupeLinePaint.alpha = (alphaFactor * 210f).roundToInt().coerceIn(0, 255)
        loupeCrosshairPaint.alpha = (alphaFactor * 230f).roundToInt().coerceIn(0, 255)
        bitmapPaint.alpha = alphaInt

        loupeClipPath.reset()
        loupeClipPath.addCircle(center.x, center.y, loupeRadius, Path.Direction.CW)

        canvas.withSave {
            clipPath(loupeClipPath)
            drawPaint(loupeBgPaint)

            // Same displayMatrix zoomed 3x around the exact corner, then translated into the loupe.
            loupeMatrix.set(displayMatrix)
            loupeMatrix.postScale(loupeZoom, loupeZoom, focus.x, focus.y)
            loupeMatrix.postTranslate(center.x - focus.x, center.y - focus.y)
            drawBitmap(bmp, loupeMatrix, bitmapPaint)

            // Draw magnified quad edges aligned exactly with the zoomed corner
            for (i in 0 until 4) {
                val a = viewCorners[i]
                val b = viewCorners[(i + 1) % 4]
                drawLine(
                    center.x + (a.x - focus.x) * loupeZoom,
                    center.y + (a.y - focus.y) * loupeZoom,
                    center.x + (b.x - focus.x) * loupeZoom,
                    center.y + (b.y - focus.y) * loupeZoom,
                    loupeLinePaint,
                )
            }

            // Crisp center crosshair reticle showing the exact corner placement
            val crossOuter = dpToPx(12f)
            val crossInner = dpToPx(4f)
            drawLine(center.x - crossOuter, center.y, center.x - crossInner, center.y, loupeCrosshairPaint)
            drawLine(center.x + crossInner, center.y, center.x + crossOuter, center.y, loupeCrosshairPaint)
            drawLine(center.x, center.y - crossOuter, center.x, center.y - crossInner, loupeCrosshairPaint)
            drawLine(center.x, center.y + crossInner, center.x, center.y + crossOuter, loupeCrosshairPaint)
            drawCircle(center.x, center.y, dpToPx(2f), loupeCrosshairPaint)
        }
        bitmapPaint.alpha = 255

        canvas.drawCircle(center.x, center.y, loupeRadius - loupeBorderWidth / 2f, loupeBorderPaint)
    }

    private fun updateCornerGestureExclusion(viewW: Int, viewH: Int) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || viewW <= 0 || viewH <= 0) return
        exclusionRects.clear()
        val r = touchRadius.roundToInt()
        for (c in viewCorners) {
            exclusionRects.add(
                Rect(
                    (c.x.roundToInt() - r).coerceAtLeast(0),
                    (c.y.roundToInt() - r).coerceAtLeast(0),
                    (c.x.roundToInt() + r).coerceAtMost(viewW),
                    (c.y.roundToInt() + r).coerceAtMost(viewH),
                ),
            )
        }
        ViewCompat.setSystemGestureExclusionRects(this, exclusionRects)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val bmp = sourceBitmap ?: return super.onTouchEvent(event)
        val viewW = width.toFloat()
        val viewH = height.toFloat()
        if (!updateDisplayMatrix(viewW, viewH, bmp)) return super.onTouchEvent(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val touchX = event.x
                val touchY = event.y

                var closestDist = Float.MAX_VALUE
                var closestIdx = -1
                for ((idx, corner) in corners.withIndex()) {
                    scratchPt[0] = corner.x
                    scratchPt[1] = corner.y
                    displayMatrix.mapPoints(scratchPt)
                    val dist = hypot(touchX - scratchPt[0], touchY - scratchPt[1])
                    if (dist < touchRadius && dist < closestDist) {
                        closestDist = dist
                        closestIdx = idx
                    }
                }

                if (closestIdx != -1) {
                    interactionRevision++
                    activeCornerIndex = closestIdx
                    selectedCornerIndex = closestIdx
                    loupeCornerIndex = closestIdx
                    loupeActive = true
                    lastTouchViewX = touchX
                    lastTouchViewY = touchY
                    removeCallbacks(hideLoupeRunnable)
                    onCornerTouched?.invoke(closestIdx)
                    parent?.requestDisallowInterceptTouchEvent(true)
                    invalidate()
                    return true
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (activeCornerIndex in 0..3) {
                    lastTouchViewX = event.x
                    lastTouchViewY = event.y
                    val pts = floatArrayOf(event.x, event.y)
                    imageMatrixInverse.mapPoints(pts)
                    val imgX = pts[0].coerceIn(0f, bmp.width.toFloat())
                    val imgY = pts[1].coerceIn(0f, bmp.height.toFloat())

                    interactionRevision++
                    corners[activeCornerIndex].x = imgX
                    corners[activeCornerIndex].y = imgY
                    invalidate()
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (activeCornerIndex != -1) {
                    val finishedCorner = activeCornerIndex
                    activeCornerIndex = -1
                    showLoupeTemporarily(finishedCorner)
                    parent?.requestDisallowInterceptTouchEvent(false)
                    invalidate()
                    if (event.actionMasked == MotionEvent.ACTION_UP) {
                        performClick()
                    }
                    return true
                }
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        return super.performClick()
    }

    private fun dpToPx(dp: Float): Float = dp * resources.displayMetrics.density

    internal companion object {
        private const val LOUPE_HOLD_MS = 1_100L
        private const val LOUPE_FADE_MS = 250L

        /**
         * FairScan-style loupe positioning: above the finger first; if clipped at top,
         * fall back left; if clipped at left, fall back right; always clamped inside view bounds.
         */
        internal fun computeLoupeCenterPx(
            anchorX: Float,
            anchorY: Float,
            loupeRadiusPx: Float,
            offsetPx: Float,
            marginPx: Float,
            containerWidthPx: Float,
            containerHeightPx: Float,
        ): Pair<Float, Float> {
            val minX = marginPx + loupeRadiusPx
            val maxX = (containerWidthPx - marginPx - loupeRadiusPx).coerceAtLeast(minX)
            val minY = marginPx + loupeRadiusPx
            val maxY = (containerHeightPx - marginPx - loupeRadiusPx).coerceAtLeast(minY)

            val aboveY = anchorY - offsetPx - loupeRadiusPx
            if (aboveY - loupeRadiusPx >= marginPx) {
                return anchorX.coerceIn(minX, maxX) to aboveY.coerceIn(minY, maxY)
            }
            val leftX = anchorX - offsetPx - loupeRadiusPx
            if (leftX - loupeRadiusPx >= marginPx) {
                return leftX.coerceIn(minX, maxX) to anchorY.coerceIn(minY, maxY)
            }
            val rightX = anchorX + offsetPx + loupeRadiusPx
            return rightX.coerceIn(minX, maxX) to anchorY.coerceIn(minY, maxY)
        }
    }
}
