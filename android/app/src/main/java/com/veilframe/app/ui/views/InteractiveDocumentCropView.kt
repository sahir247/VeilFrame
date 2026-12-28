package com.veilframe.app.ui.views

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.core.graphics.withSave
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot

/**
 * Interactive 4-corner document cropping view (FairScan style).
 * Displays full uncropped source photo with draggable corner handles and
 * darkened background scrim outside the selected quadrilateral.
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

    /** Monotonic interaction revision; asynchronous detection must not overwrite user input. */
    var interactionRevision: Long = 0L
        private set

    var onCornerTouched: ((Int) -> Unit)? = null

    private val touchRadius = dpToPx(40f)
    private val handleOuterRadius = dpToPx(14f)
    private val handleInnerRadius = dpToPx(6f)

    private val quadPath = Path()
    private val maskPath = Path()
    private val viewCorners = Array(4) { PointF() }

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

    private val handleOuterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF00E5FF.toInt()
        style = Paint.Style.FILL
    }

    private val handleInnerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }

    private val imageMatrixInverse = Matrix()
    private val displayMatrix = Matrix()
    private val scratchPt = FloatArray(2)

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

    /** Moves one corner by a normalized fraction in screen space (non-gesture `#15` support). */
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

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bmp = sourceBitmap ?: return
        if (bmp.isRecycled) return

        val viewW = width.toFloat()
        val viewH = height.toFloat()
        if (!updateDisplayMatrix(viewW, viewH, bmp)) return

        // Draw image
        canvas.drawBitmap(bmp, displayMatrix, null)

        if (corners.size != 4) return

        // Transform corners to view coordinates
        for (i in 0 until 4) {
            val c = corners[i]
            scratchPt[0] = c.x
            scratchPt[1] = c.y
            displayMatrix.mapPoints(scratchPt)
            viewCorners[i].set(scratchPt[0], scratchPt[1])
        }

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
                    onCornerTouched?.invoke(closestIdx)
                    parent?.requestDisallowInterceptTouchEvent(true)
                    invalidate()
                    return true
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (activeCornerIndex in 0..3) {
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
                    activeCornerIndex = -1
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
}
