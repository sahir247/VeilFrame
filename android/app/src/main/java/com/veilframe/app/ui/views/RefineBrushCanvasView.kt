package com.veilframe.app.ui.views

import android.animation.ValueAnimator
import com.veilframe.app.media.refine.BrushReplayJournal
import com.veilframe.app.media.refine.CutoutStroke
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import androidx.core.graphics.withMatrix
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.max
import kotlin.math.min
import androidx.core.graphics.createBitmap

/**
 * Interactive Picsart-style Brush & Eraser Refinement Canvas:
 * - Direct unconditional pixel editing:
 *   - ERASE: sets alpha = 0 (removes leftover background residue unconditionally).
 *   - RESTORE: replaces the affected pixel with aligned source-preview color and source alpha.
 * - Zero neural inference overhead: runs at 60 FPS, 0 ms model latency, 0 extra model heap.
 * - Pixel-perfect zoom & pan up to 10x using 2-finger pinch/pan or pan mode.
 * - Real-time brush size preview overlay with inner & outer circles showing exact stroke thickness with zero flicker.
 * - Multi-level Undo / Redo history.
 */
class RefineBrushCanvasView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class BrushMode {
        ERASE,   // Remove unwanted background residue (sets alpha = 0)
        RESTORE  // Restore aligned source pixels, including source alpha
    }

    var brushMode: BrushMode = BrushMode.ERASE
        set(value) {
            field = value
            updatePaints()
            invalidate()
        }

    // Brush radius in image bitmap pixels
    var brushRadiusPx: Float = 30f
        set(value) {
            field = value.coerceIn(4f, 250f)
            updatePaints()
            invalidate()
        }

    private var sourceBitmap: Bitmap? = null
    private var workingCutoutBitmap: Bitmap? = null
    private var workingCanvas: Canvas? = null

    // Transformation Matrix (Pan & Zoom)
    private val viewMatrix = Matrix()
    private val inverseMatrix = Matrix()
    private var scaleFactor = 1.0f
    private var translationX = 0f
    private var translationY = 0f

    // Gesture Detectors
    private lateinit var scaleDetector: ScaleGestureDetector
    private lateinit var gestureDetector: GestureDetector

    // Touch & Stroke Path Tracking
    private val strokePath = Path()
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var isMultiTouch = false
    private var isDrawing = false
    private var hasPendingDot = false
    private var pendingDotX = 0f
    private var pendingDotY = 0f
    private var hasMultiTouchMid = false
    private var multiTouchLastX = 0f
    private var multiTouchLastY = 0f

    // Paints
    private val erasePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    }

    private val eraseCirclePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    }

    private val restorePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC)
    }

    private val restoreCirclePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        style = Paint.Style.FILL
        xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC)
    }

    private val checkerboardPaint = Paint().apply {
        shader = createCheckerboardShader()
    }

    private val displayPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val cursorStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpToPx(1.5f)
    }

    // Brush Preview Cursor (follows current touch)
    private var cursorX = -1f
    private var cursorY = -1f
    private var showCursor = false

    // Floating Center Stroke Thickness HUD (triggered by slider)
    private var isHudActive = false
    private var hudAlpha = 0f
    private var hudRadiusViewPx = 0f
    private val hudHandler = Handler(Looper.getMainLooper())
    private val hideHudRunnable = Runnable {
        animateHudAlpha(0f)
    }

    private val hudOuterCirclePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.WHITE
        strokeWidth = dpToPx(2.5f)
        setShadowLayer(dpToPx(4f), 0f, 0f, 0x88000000.toInt())
    }

    private val hudInnerCirclePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x552D68FF.toInt() // Semi-transparent VeilFrame accent blue
    }

    // Undo / Redo Stack (snapshots of workingCutoutBitmap)
    private val undoStack = mutableListOf<Bitmap>()
    private val redoStack = mutableListOf<Bitmap>()
    private val MAX_HISTORY_STEPS = 6
    private var historyLimit = MAX_HISTORY_STEPS
    private var committedEdits = 0
    private var droppedEdits = 0
    private var strokeChanged = false
    private val replayJournal = BrushReplayJournal()
    private var replayAdmissionReported=false
    internal fun replaySnapshot(): List<CutoutStroke> = replayJournal.snapshot()
    val hasEdits: Boolean get() = committedEdits > 0 || strokeChanged

    // At most 64 MiB of owned brush working/history/result allocations, with
    // at least one undo step. Existing controller/source bitmaps are separate.
    fun canEdit(cutout: Bitmap): Boolean = historyCapacity(cutout.width, cutout.height) >= 2

    internal fun historyCapacity(width: Int, height: Int): Int {
        if (width <= 0 || height <= 0) return 0
        val bytes = width.toLong() * height * 4
        val heapBudget = minOf(64L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 4)
        return (heapBudget / bytes - 2L).coerceIn(0L, MAX_HISTORY_STEPS.toLong()).toInt()
    }

    var onHistoryChangedListener: ((canUndo: Boolean, canRedo: Boolean) -> Unit)? = null

    init {
        setLayerType(LAYER_TYPE_HARDWARE, null)
        initDetectors()
        updatePaints()
    }

    private fun initDetectors() {
        scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            private var lastFocusX = 0f
            private var lastFocusY = 0f

            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                lastFocusX = detector.focusX
                lastFocusY = detector.focusY
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val factor = detector.scaleFactor
                val newScale = (scaleFactor * factor).coerceIn(0.5f, 10.0f)
                val focusX = detector.focusX
                val focusY = detector.focusY

                // Account for scale around focus point
                translationX += (focusX - translationX) * (1 - newScale / scaleFactor)
                translationY += (focusY - translationY) * (1 - newScale / scaleFactor)
                scaleFactor = newScale

                // Account for focus point movement (simultaneous 2-finger pan while pinching)
                translationX += (focusX - lastFocusX)
                translationY += (focusY - lastFocusY)
                lastFocusX = focusX
                lastFocusY = focusY

                clampTranslations()
                updateViewMatrix()
                invalidate()
                return true
            }
        })

        gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onScroll(
                e1: MotionEvent?,
                e2: MotionEvent,
                distanceX: Float,
                distanceY: Float
            ): Boolean {
                if (isMultiTouch && !scaleDetector.isInProgress) {
                    translationX -= distanceX
                    translationY -= distanceY
                    clampTranslations()
                    updateViewMatrix()
                    invalidate()
                    return true
                }
                return false
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (scaleFactor > 1.2f) {
                    resetViewAnimated()
                } else {
                    zoomToAnimated(3.0f, e.x, e.y)
                }
                return true
            }
        })
    }

    fun setBitmaps(source: Bitmap, cutout: Bitmap) {
        require(canEdit(cutout)) { "Cutout exceeds brush history memory budget" }
        cleanup()
        sourceBitmap = source
        historyLimit = historyCapacity(cutout.width, cutout.height)
        val copy = checkNotNull(cutout.copy(Bitmap.Config.ARGB_8888, true))
        workingCutoutBitmap = copy
        workingCanvas = Canvas(copy)

        // Map the entire untrimmed result to the entire source, including the
        // common case where the display preview has lower resolution.
        val shader = BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        shader.setLocalMatrix(Matrix().apply {
            setScale(cutout.width.toFloat() / source.width, cutout.height.toFloat() / source.height)
        })
        restorePaint.shader = shader
        restoreCirclePaint.shader = shader

        undoStack.add(checkNotNull(copy.copy(Bitmap.Config.ARGB_8888, false)))
        notifyHistoryChanged()

        resetView()
        invalidate()
    }

    fun getRefinedBitmap(): Bitmap? {
        return workingCutoutBitmap?.copy(Bitmap.Config.ARGB_8888, true)
    }

    private fun updatePaints() {
        erasePaint.strokeWidth = brushRadiusPx * 2f
        restorePaint.strokeWidth = brushRadiusPx * 2f
    }

    private fun updateViewMatrix() {
        viewMatrix.reset()
        viewMatrix.postScale(scaleFactor, scaleFactor)
        viewMatrix.postTranslate(translationX, translationY)
        viewMatrix.invert(inverseMatrix)
    }

    private fun clampTranslations() {
        val bmp = workingCutoutBitmap ?: return
        val viewW = width.toFloat()
        val viewH = height.toFloat()
        if (viewW <= 0f || viewH <= 0f) return

        val scaledW = bmp.width * scaleFactor
        val scaledH = bmp.height * scaleFactor

        val marginX = dpToPx(80f)
        val marginY = dpToPx(80f)

        val minX = if (scaledW > viewW) viewW - scaledW - marginX else (viewW - scaledW) / 2f - marginX
        val maxX = if (scaledW > viewW) marginX else (viewW - scaledW) / 2f + marginX

        val minY = if (scaledH > viewH) viewH - scaledH - marginY else (viewH - scaledH) / 2f - marginY
        val maxY = if (scaledH > viewH) marginY else (viewH - scaledH) / 2f + marginY

        translationX = translationX.coerceIn(minX, maxX)
        translationY = translationY.coerceIn(minY, maxY)
    }

    fun resetView() {
        val bmp = workingCutoutBitmap ?: return
        val viewW = width.toFloat()
        val viewH = height.toFloat()
        if (viewW <= 0 || viewH <= 0) return

        val bmpW = bmp.width.toFloat()
        val bmpH = bmp.height.toFloat()

        val scaleX = viewW / bmpW
        val scaleY = viewH / bmpH
        scaleFactor = min(scaleX, scaleY) * 0.95f

        translationX = (viewW - bmpW * scaleFactor) / 2f
        translationY = (viewH - bmpH * scaleFactor) / 2f

        updateViewMatrix()
        invalidate()
    }

    fun resetViewAnimated() {
        val bmp = workingCutoutBitmap ?: return
        val viewW = width.toFloat()
        val viewH = height.toFloat()
        if (viewW <= 0 || viewH <= 0) return

        val bmpW = bmp.width.toFloat()
        val bmpH = bmp.height.toFloat()

        val targetScale = min(viewW / bmpW, viewH / bmpH) * 0.95f
        val targetTransX = (viewW - bmpW * targetScale) / 2f
        val targetTransY = (viewH - bmpH * targetScale) / 2f

        animateToTransform(targetScale, targetTransX, targetTransY)
    }

    fun zoomToAnimated(targetScale: Float, focusX: Float, focusY: Float) {
        val clampedScale = targetScale.coerceIn(0.5f, 10.0f)
        val targetTransX = focusX - (focusX - translationX) * (clampedScale / scaleFactor)
        val targetTransY = focusY - (focusY - translationY) * (clampedScale / scaleFactor)
        animateToTransform(clampedScale, targetTransX, targetTransY)
    }

    private fun animateToTransform(targetScale: Float, targetTransX: Float, targetTransY: Float) {
        val startScale = scaleFactor
        val startTransX = translationX
        val startTransY = translationY

        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 240L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                val f = it.animatedValue as Float
                scaleFactor = startScale + (targetScale - startScale) * f
                translationX = startTransX + (targetTransX - startTransX) * f
                translationY = startTransY + (targetTransY - startTransY) * f
                clampTranslations()
                updateViewMatrix()
                invalidate()
            }
        }
        anim.start()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        resetView()
    }

    // -------------------------------------------------------------
    // Touch & Drawing Engine
    // -------------------------------------------------------------

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        // Prevent parent UI (ScrollViews, CoordinatorLayouts) from stealing canvas brush gestures
        parent?.requestDisallowInterceptTouchEvent(true)

        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)

        if (event.pointerCount >= 2 || event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
            // Two or more fingers present: strictly pan/zoom, completely suppress eraser or restore actions
            if (strokeChanged) saveUndoState()
            isDrawing = false
            hasPendingDot = false
            strokePath.reset()
            isMultiTouch = true
            showCursor = false

            val midX = (event.getX(0) + event.getX(1)) / 2f
            val midY = (event.getY(0) + event.getY(1)) / 2f

            if (event.actionMasked == MotionEvent.ACTION_MOVE && hasMultiTouchMid) {
                if (!scaleDetector.isInProgress) {
                    val dx = midX - multiTouchLastX
                    val dy = midY - multiTouchLastY
                    translationX += dx
                    translationY += dy
                    clampTranslations()
                    updateViewMatrix()
                }
            }
            multiTouchLastX = midX
            multiTouchLastY = midY
            hasMultiTouchMid = true

            invalidate()
            return true
        }

        if (event.actionMasked == MotionEvent.ACTION_POINTER_UP) {
            hasMultiTouchMid = false
            isMultiTouch = true // Remain locked in multi-touch mode until all fingers are lifted
            isDrawing = false
            hasPendingDot = false
            showCursor = false
            invalidate()
            return true
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                isMultiTouch = false
                isDrawing = true
                cursorX = event.x
                cursorY = event.y
                showCursor = true

                val bmpPt = mapScreenToBitmap(event.x, event.y)
                strokePath.reset()
                strokePath.moveTo(bmpPt.x, bmpPt.y)
                lastTouchX = bmpPt.x
                lastTouchY = bmpPt.y
                pendingDotX = bmpPt.x
                pendingDotY = bmpPt.y
                hasPendingDot = true

                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                cursorX = event.x
                cursorY = event.y

                if (isDrawing && !isMultiTouch) {
                    showCursor = true
                    val bmpPt = mapScreenToBitmap(event.x, event.y)
                    val dist = kotlin.math.hypot((bmpPt.x - pendingDotX).toDouble(), (bmpPt.y - pendingDotY).toDouble()).toFloat()

                    if (dist > 3f || !hasPendingDot) {
                        hasPendingDot = false
                        val midX = (lastTouchX + bmpPt.x) / 2f
                        val midY = (lastTouchY + bmpPt.y) / 2f
                        strokePath.quadTo(lastTouchX, lastTouchY, midX, midY)

                        applyStrokeSegment(lastTouchX, lastTouchY, bmpPt.x, bmpPt.y)
                        lastTouchX = bmpPt.x
                        lastTouchY = bmpPt.y
                        invalidate()
                    }
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                if (!isMultiTouch) {
                    if (hasPendingDot && isDrawing && event.actionMasked == MotionEvent.ACTION_UP) {
                        // A cancelled tap must not unexpectedly erase a pixel.
                        applyStrokeSegment(pendingDotX, pendingDotY, pendingDotX, pendingDotY)
                    }
                    if (strokeChanged) saveUndoState()
                }
                strokePath.reset()
                isDrawing = false
                hasPendingDot = false
                isMultiTouch = false
                hasMultiTouchMid = false
                showCursor = false
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun applyStrokeSegment(x1: Float, y1: Float, x2: Float, y2: Float) {
        val canvas = workingCanvas ?: return
        if (!listOf(x1, y1, x2, y2).all { it.isFinite() }) return
        val bitmap = workingCutoutBitmap ?: return
        if (!replayJournal.append(CutoutStroke(bitmap.width, bitmap.height, x1, y1, x2, y2,
            brushRadiusPx, brushMode == BrushMode.RESTORE))) {
            // Do not paint an operation that cannot be replayed at original resolution.
            if(!replayAdmissionReported) {
                replayAdmissionReported=true
                android.widget.Toast.makeText(context,"Brush memory exhausted. Apply current edits before continuing.",android.widget.Toast.LENGTH_LONG).show()
            }
            return
        }
        strokeChanged = true

        if (x1 == x2 && y1 == y2) {
            // Draw circle dot at single tap
            val circlePaint = if (brushMode == BrushMode.ERASE) eraseCirclePaint else restoreCirclePaint
            canvas.drawCircle(x1, y1, brushRadiusPx, circlePaint)
        } else {
            val strokePaint = if (brushMode == BrushMode.ERASE) erasePaint else restorePaint
            canvas.drawLine(x1, y1, x2, y2, strokePaint)
        }
    }

    /**
     * Applies a stroke directly in bitmap coordinates and commits it to the undo stack.
     */
    fun applyStrokeDirect(x1: Float, y1: Float, x2: Float, y2: Float) {
        applyStrokeSegment(x1, y1, x2, y2)
        saveUndoState()
        invalidate()
    }

    private fun mapScreenToBitmap(screenX: Float, screenY: Float): PointF {
        val pts = floatArrayOf(screenX, screenY)
        inverseMatrix.mapPoints(pts)
        return PointF(pts[0], pts[1])
    }

    // -------------------------------------------------------------
    // Real-Time Stroke Thickness HUD (Dual Circle, Zero Flicker)
    // -------------------------------------------------------------

    /**
     * Shows a real-time HUD circle preview in the center of the canvas.
     * @param radiusImagePx Brush radius in bitmap coordinates.
     * @param keepVisible If true (user dragging slider), stays visible continuously.
     *                    If false (user tapped slider once), fades out after 1.0 second.
     */
    fun showStrokePreview(radiusImagePx: Float, keepVisible: Boolean) {
        hudHandler.removeCallbacks(hideHudRunnable)
        hudRadiusViewPx = radiusImagePx * scaleFactor
        isHudActive = true

        if (hudAlpha < 1.0f) {
            animateHudAlpha(1.0f)
        } else {
            invalidate()
        }

        if (!keepVisible) {
            hudHandler.postDelayed(hideHudRunnable, 1000L)
        }
    }

    /**
     * Hides the real-time HUD with smooth fade-out.
     */
    fun hideStrokePreview() {
        hudHandler.removeCallbacks(hideHudRunnable)
        hudHandler.postDelayed(hideHudRunnable, 1000L)
    }

    private fun animateHudAlpha(target: Float) {
        val anim = ValueAnimator.ofFloat(hudAlpha, target).apply {
            duration = 180L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                hudAlpha = it.animatedValue as Float
                if (hudAlpha <= 0.01f && target == 0f) {
                    isHudActive = false
                }
                invalidate()
            }
        }
        anim.start()
    }

    // -------------------------------------------------------------
    // Canvas Drawing
    // -------------------------------------------------------------

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val bmp = workingCutoutBitmap ?: return

        // 1. Draw Checkerboard Background behind the cutout
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), checkerboardPaint)

        // 2. Draw Transformed Working Cutout
        canvas.withMatrix(viewMatrix) {
            drawBitmap(bmp, 0f, 0f, displayPaint)
        }

        // 3. Draw Touch Cursor Overlay (Circle under user finger)
        if (showCursor && cursorX >= 0 && cursorY >= 0) {
            val cursorRadius = brushRadiusPx * scaleFactor
            cursorStrokePaint.color = if (brushMode == BrushMode.ERASE) 0xFFFF5252.toInt() else 0xFF4CAF50.toInt()
            canvas.drawCircle(cursorX, cursorY, cursorRadius, cursorStrokePaint)
        }

        // 4. Draw Floating Center Stroke Thickness HUD (Inner & Outer Circle)
        if (isHudActive && hudAlpha > 0f) {
            val cx = width / 2f
            val cy = height / 2f

            hudOuterCirclePaint.alpha = (hudAlpha * 240).toInt()
            hudInnerCirclePaint.alpha = (hudAlpha * 120).toInt()

            // Outer circle shows max edge reach
            canvas.drawCircle(cx, cy, hudRadiusViewPx, hudOuterCirclePaint)
            // Inner circle shows solid core density (70% radius)
            canvas.drawCircle(cx, cy, hudRadiusViewPx * 0.70f, hudInnerCirclePaint)
        }
    }

    // -------------------------------------------------------------
    // Undo / Redo Engine
    // -------------------------------------------------------------

    private fun saveUndoState() {
        val current = workingCutoutBitmap ?: return
        if (!strokeChanged) return
        // Release redo and the evicted snapshot before allocating the new one.
        clearRedoStack()
        if (undoStack.size >= historyLimit) {
            undoStack.removeAt(0).recycle()
            droppedEdits++
        }
        undoStack.add(checkNotNull(current.copy(Bitmap.Config.ARGB_8888, false)))
        committedEdits++
        replayJournal.commit()
        strokeChanged = false
        notifyHistoryChanged()
    }

    fun canUndo(): Boolean = undoStack.size > 1
    fun canRedo(): Boolean = redoStack.isNotEmpty()

    private fun finishBrushBeforeHistoryChange() {
        if (strokeChanged) saveUndoState()
        isDrawing = false
        hasPendingDot = false
        strokePath.reset()
        showCursor = false
    }

    fun undo() {
        finishBrushBeforeHistoryChange()
        if (!canUndo()) return
        val current = undoStack.removeAt(undoStack.lastIndex)
        redoStack.add(current)
        committedEdits = maxOf(droppedEdits, committedEdits - 1)
        replayJournal.undo()

        val previous = undoStack.last()
        workingCutoutBitmap?.recycle()
        val restored = previous.copy(Bitmap.Config.ARGB_8888, true)
        workingCutoutBitmap = restored
        workingCanvas = Canvas(restored)

        notifyHistoryChanged()
        invalidate()
    }

    fun redo() {
        finishBrushBeforeHistoryChange()
        if (!canRedo()) return
        val next = redoStack.removeAt(redoStack.lastIndex)
        undoStack.add(next)
        committedEdits++
        replayJournal.redo()

        workingCutoutBitmap?.recycle()
        val restored = next.copy(Bitmap.Config.ARGB_8888, true)
        workingCutoutBitmap = restored
        workingCanvas = Canvas(restored)

        notifyHistoryChanged()
        invalidate()
    }

    private fun clearRedoStack() {
        for (b in redoStack) b.recycle()
        redoStack.clear()
    }

    private fun clearHistory() {
        for (b in undoStack) b.recycle()
        undoStack.clear()
        clearRedoStack()
        notifyHistoryChanged()
    }

    private fun notifyHistoryChanged() {
        onHistoryChangedListener?.invoke(canUndo(), canRedo())
    }

    fun cleanup() {
        clearHistory()
        workingCutoutBitmap?.recycle()
        workingCutoutBitmap = null
        workingCanvas = null
        sourceBitmap = null
        restorePaint.shader = null
        restoreCirclePaint.shader = null
        hudHandler.removeCallbacks(hideHudRunnable)
        committedEdits = 0
        droppedEdits = 0
        replayJournal.clear()
        replayAdmissionReported=false
        strokeChanged = false
        isDrawing = false
        hasPendingDot = false
        isMultiTouch = false
        hasMultiTouchMid = false
        showCursor = false
        invalidate()
    }

    private fun createCheckerboardShader(): Shader {
        val size = dpToPx(16f).toInt().coerceAtLeast(8)
        val bitmap = createBitmap(size * 2, size * 2, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val p1 = Paint().apply { color = 0xFF2A2A30.toInt() }
        val p2 = Paint().apply { color = 0xFF1E1E24.toInt() }

        canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), p1)
        canvas.drawRect(size.toFloat(), 0f, (size * 2).toFloat(), size.toFloat(), p2)
        canvas.drawRect(0f, size.toFloat(), size.toFloat(), (size * 2).toFloat(), p2)
        canvas.drawRect(size.toFloat(), size.toFloat(), (size * 2).toFloat(), (size * 2).toFloat(), p1)

        return BitmapShader(bitmap, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    }

    private fun dpToPx(dp: Float): Float = dp * resources.displayMetrics.density
}
