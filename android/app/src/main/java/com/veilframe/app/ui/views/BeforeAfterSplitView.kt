package com.veilframe.app.ui.views

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.os.Bundle
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.GestureDetector
import androidx.core.graphics.scale
import com.veilframe.app.R
import kotlin.math.roundToInt
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.animation.OvershootInterpolator
import kotlin.math.abs
import androidx.core.graphics.createBitmap

/**
 * Interactive Before / After Split-View Comparison Slider:
 * - Dual-layer rendering: original image on the left, cutout/processed image on the right
 * - Alpha transparency checkerboard pattern rendered beneath the processed cutout
 * - Central vertical divider line with a >=48dp touch handle
 * - Interactive left/right drag-to-compare with haptic feedback at 0%, 50%, 100%
 * - Synchronized dual pan & pinch-to-zoom across both layers
 * - Spring / overshoot animated settling on reset
 */
class BeforeAfterSplitView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var beforeBitmap: Bitmap? = null
    private var afterBitmap: Bitmap? = null
    private var beforeSource: Bitmap? = null
    private var afterSource: Bitmap? = null

    enum class BackgroundMode {
        TRANSPARENT_CHECKERBOARD,
        PURE_WHITE,
        PURE_BLACK
    }

    var backgroundMode: BackgroundMode = BackgroundMode.TRANSPARENT_CHECKERBOARD
        set(value) {
            field = value
            postInvalidateOnAnimation()
        }

    // Split position fraction: 0.0f (all after) to 1.0f (all before)
    var splitFraction: Float = 0.5f
        set(value) {
            if (!value.isFinite()) return
            val clamped = value.coerceIn(0f, 1f)
            if (field != clamped) {
                field = clamped
                postInvalidateOnAnimation()
                val percent = (clamped * 100).roundToInt()
                if (percent != announcedPercent) {
                    announcedPercent = percent
                    stateDescription = context.getString(R.string.comparison_original_visible, percent)
                }
            }
        }

    private var announcedPercent = 50

    // Transform parameters (shared pan & zoom)
    private var scaleFactor = 1.0f
    private var focusX = 0f
    private var focusY = 0f
    private var translationX = 0f
    private var translationY = 0f

    // Rendering Paints
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        strokeWidth = dpToPx(3f)
        style = Paint.Style.STROKE
        setShadowLayer(dpToPx(4f), 0f, 0f, 0x88000000.toInt())
    }
    private val handleCirclePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
        setShadowLayer(dpToPx(6f), 0f, dpToPx(2f), 0xAA000000.toInt())
    }
    private val handleBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF2D68FF.toInt() // VeilFrame accent blue
        style = Paint.Style.STROKE
        strokeWidth = dpToPx(2.5f)
    }
    private val handleIconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1C1B1F.toInt()
        style = Paint.Style.FILL
        textSize = dpToPx(12f)
        textAlign = Paint.Align.CENTER
    }
    private val badgeBackgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x99000000.toInt()
        style = Paint.Style.FILL
    }
    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = dpToPx(11f)
        isFakeBoldText = true
        textAlign = Paint.Align.CENTER
    }
    private val checkerDarkPaint = Paint().apply { color = 0xFF222226.toInt() }
    private val checkerLightPaint = Paint().apply { color = 0xFF2E2E34.toInt() }
    private val whitePaint = Paint().apply { color = Color.WHITE; style = Paint.Style.FILL }
    private val blackPaint = Paint().apply { color = Color.BLACK; style = Paint.Style.FILL }
    private var checkerShader: BitmapShader? = null
    private val checkerPaint = Paint()
    private val dstRect = RectF()
    private val badgeRect = RectF()

    var leftLabel: String = "ORIGINAL"
        set(value) { field = value; postInvalidateOnAnimation() }
    var rightLabel: String = "CUTOUT"
        set(value) { field = value; postInvalidateOnAnimation() }

    private var resetAnimator: ValueAnimator? = null

    // Touch state
    private var isDraggingDivider = false
    private val touchTargetRadius = dpToPx(28f) // >= 56dp diameter touch target
    private var lastHapticMilestone = 1 // 0 = 0%, 1 = 50%, 2 = 100%

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val prevScale = scaleFactor
            scaleFactor = (scaleFactor * detector.scaleFactor).coerceIn(0.8f, 5.0f)
            val factor = scaleFactor / prevScale
            translationX += (detector.focusX - width / 2f) * (1f - factor)
            translationY += (detector.focusY - height / 2f) * (1f - factor)
            focusX = detector.focusX
            focusY = detector.focusY
            clampTranslations()
            postInvalidateOnAnimation()
            return true
        }
    })

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            if (!isDraggingDivider) {
                parent?.requestDisallowInterceptTouchEvent(true)
                translationX -= distanceX
                translationY -= distanceY
                clampTranslations()
                postInvalidateOnAnimation()
                return true
            }
            return false
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            resetViewAnimated()
            return true
        }
    })

    init {
        isFocusable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = context.getString(R.string.comparison_slider)
        stateDescription = context.getString(R.string.comparison_original_visible, announcedPercent)
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if (afterBitmap == null) return
        info.className = android.widget.SeekBar::class.java.name
        info.rangeInfo = AccessibilityNodeInfo.RangeInfo(
            AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_PERCENT, 0f, 100f, splitFraction * 100f,
        )
        if (!isEnabled) return
        info.isScrollable = true
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS)
        if (splitFraction < 1f) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        if (splitFraction > 0f) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(
            AccessibilityNodeInfo.ACTION_CLICK, context.getString(R.string.ui_reset_view),
        ))
        info.isClickable = true
    }

    private fun adjustSplit(value: Float): Boolean {
        if (!value.isFinite()) return false
        resetAnimator?.cancel()
        splitFraction = value
        return true
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        if (isEnabled && afterBitmap != null) {
            when (action) {
                AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id -> {
                    val percent = arguments?.getFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, Float.NaN)
                        ?: return false
                    return adjustSplit(percent / 100f)
                }
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> return adjustSplit(splitFraction + 0.1f)
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> return adjustSplit(splitFraction - 0.1f)
                AccessibilityNodeInfo.ACTION_CLICK -> return performClick()
            }
        }
        return super.performAccessibilityAction(action, arguments)
    }

    override fun performClick(): Boolean {
        if (!isEnabled || afterBitmap == null) return super.performClick()
        super.performClick()
        resetViewAnimated()
        return true
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (isEnabled && afterBitmap != null) {
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> return adjustSplit(splitFraction - 0.1f)
                KeyEvent.KEYCODE_DPAD_RIGHT -> return adjustSplit(splitFraction + 0.1f)
                KeyEvent.KEYCODE_MOVE_HOME -> return adjustSplit(0f)
                KeyEvent.KEYCODE_MOVE_END -> return adjustSplit(1f)
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_DPAD_CENTER -> return performClick()
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    fun setBitmaps(before: Bitmap?, after: Bitmap?) {
        if (beforeSource !== before || beforeBitmap?.isRecycled == true ||
            (before != null && beforeBitmap == null)) {
            beforeSource = before
            beforeBitmap = displayPreview(before)
        }
        if (afterSource !== after || afterBitmap?.isRecycled == true ||
            (after != null && afterBitmap == null)) {
            afterSource = after
            afterBitmap = displayPreview(after)
        }
        resetAnimator?.cancel()
        resetTransform()
        splitFraction = 0.5f
        postInvalidateOnAnimation()
    }

    /** Only display copies are reduced. The caller retains source/export ownership.
     * Do not explicitly recycle published previews: hardware display lists may still reference them. */
    private fun displayPreview(bitmap: Bitmap?): Bitmap? {
        if(bitmap == null || bitmap.isRecycled) return null
        for(edge in listOf(2048,1024,512,256)) {
            val (w,h)=previewDimensions(bitmap.width,bitmap.height,edge)
            if(w==bitmap.width && h==bitmap.height && bitmap.allocationByteCount<=8*1024*1024 &&
                bitmap.config!=Bitmap.Config.HARDWARE) return bitmap
            try {
                val scaled=bitmap.scale(w,h)
                if(scaled.config!=Bitmap.Config.HARDWARE) return scaled
                // Hardware-only bitmaps are not guaranteed to be drawable on software canvases.
                val software=scaled.copy(Bitmap.Config.ARGB_8888,false)
                if(scaled!==bitmap) scaled.recycle()
                if(software!=null) return software
            } catch (_: OutOfMemoryError) { /* retry with fewer pixels */ }
            catch (_: IllegalArgumentException) { /* retry with fewer pixels */ }
        }
        return null
    }

    companion object {
        internal fun previewDimensions(width: Int,height: Int,edge: Int=2048): Pair<Int,Int> {
            require(width>0 && height>0 && edge>0)
            val factor=minOf(1.0,edge.toDouble()/maxOf(width,height),
                kotlin.math.sqrt(2_000_000.0/(width.toDouble()*height)))
            return maxOf(1,(width*factor).toInt()) to maxOf(1,(height*factor).toInt())
        }
    }

    fun resetViewAnimated() {
        resetAnimator?.cancel()
        val startFraction = splitFraction
        val startScale = scaleFactor
        val startTransX = translationX
        val startTransY = translationY

        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 350
            interpolator = OvershootInterpolator(1.2f)
            addUpdateListener { animator ->
                val f = animator.animatedValue as Float
                splitFraction = startFraction + (0.5f - startFraction) * f
                scaleFactor = startScale + (1.0f - startScale) * f
                translationX = startTransX + (0f - startTransX) * f
                translationY = startTransY + (0f - startTransY) * f
                postInvalidateOnAnimation()
            }
        }
        resetAnimator = anim
        anim.start()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        resetAnimator?.cancel()
        resetAnimator = null
    }

    private fun resetTransform() {
        scaleFactor = 1.0f
        translationX = 0f
        translationY = 0f
    }

    private fun clampTranslations() {
        val maxTransX = (width * (scaleFactor - 1f) / 2f + dpToPx(100f)).coerceAtLeast(0f)
        val maxTransY = (height * (scaleFactor - 1f) / 2f + dpToPx(100f)).coerceAtLeast(0f)
        translationX = translationX.coerceIn(-maxTransX, maxTransX)
        translationY = translationY.coerceIn(-maxTransY, maxTransY)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)

        if (afterBitmap == null) {
            return true
        }

        val splitX = width * splitFraction
        val handleY = height / 2f

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                resetAnimator?.cancel()
                val dx = event.x - splitX
                val dy = event.y - handleY
                // If user touched within the handle area or within 48dp of the divider line
                if (abs(dx) <= touchTargetRadius * 1.5f || (dx * dx + dy * dy <= touchTargetRadius * touchTargetRadius * 4)) {
                    isDraggingDivider = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    return true
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (isDraggingDivider) {
                    isDraggingDivider = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (isDraggingDivider) {
                    val newFraction = (event.x / width).coerceIn(0.01f, 0.99f)
                    splitFraction = newFraction

                    // Haptic feedback at milestones (0%, 50%, 100%)
                    val milestone = when {
                        newFraction < 0.08f -> 0
                        abs(newFraction - 0.5f) < 0.04f -> 1
                        newFraction > 0.92f -> 2
                        else -> -1
                    }
                    if (milestone != -1 && milestone != lastHapticMilestone) {
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        lastHapticMilestone = milestone
                    } else if (milestone == -1) {
                        lastHapticMilestone = -1
                    }

                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (isDraggingDivider) {
                    isDraggingDivider = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                    postInvalidateOnAnimation()
                    return true
                }
            }
        }

        return true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val splitX = w * splitFraction

        // Compute destination bounds maintaining aspect ratio
        val refBmp = beforeBitmap?.takeUnless { it.isRecycled } ?: afterBitmap?.takeUnless { it.isRecycled }
        if (refBmp != null) {
            val bmpW = refBmp.width.toFloat()
            val bmpH = refBmp.height.toFloat()
            val scale = (w / bmpW).coerceAtMost(h / bmpH) * scaleFactor
            val drawW = bmpW * scale
            val drawH = bmpH * scale
            val left = (w - drawW) / 2f + translationX
            val top = (h - drawH) / 2f + translationY
            dstRect.set(left, top, left + drawW, top + drawH)

            if (afterBitmap == null) {
                if (beforeBitmap != null && beforeBitmap?.isRecycled == false) {
                    canvas.drawBitmap(beforeBitmap!!, null, dstRect, bitmapPaint)
                }
                return
            }

            // 1. Draw Checkerboard background for transparent areas on the After side (splitX to w)
            canvas.save()
            canvas.clipRect(splitX, 0f, w, h)
            drawCheckerboard(canvas, dstRect)
            canvas.restore()

            // 2. Draw "Before" image clipped to [0, 0, splitX, h]
            if (beforeBitmap?.isRecycled == false && splitX > 0f) {
                canvas.save()
                canvas.clipRect(0f, 0f, splitX, h)
                canvas.drawBitmap(beforeBitmap!!, null, dstRect, bitmapPaint)
                canvas.restore()
            }

            // 3. Draw "After" image clipped to [splitX, 0, w, h]
            if (afterBitmap?.isRecycled == false && splitX < w) {
                canvas.save()
                canvas.clipRect(splitX, 0f, w, h)
                canvas.drawBitmap(afterBitmap!!, null, dstRect, bitmapPaint)
                canvas.restore()
            }
        }

        // 4. Draw Vertical Divider Line
        canvas.drawLine(splitX, 0f, splitX, h, linePaint)

        // 5. Draw Circular Drag Handle at (splitX, h / 2)
        val handleY = h / 2f
        val handleRadius = dpToPx(20f)
        canvas.drawCircle(splitX, handleY, handleRadius, handleCirclePaint)
        canvas.drawCircle(splitX, handleY, handleRadius, handleBorderPaint)

        // Draw left/right arrows inside handle "◀ ▶"
        val fontMetrics = handleIconPaint.fontMetrics
        val textBaseline = handleY - (fontMetrics.descent + fontMetrics.ascent) / 2f
        canvas.drawText("◀ ▶", splitX, textBaseline, handleIconPaint)

        // 6. Draw Subtle Floating Badges ("BEFORE" on left, "AFTER" on right)
        drawBadge(canvas, leftLabel, dpToPx(16f), dpToPx(24f))
        drawBadge(canvas, rightLabel, w - dpToPx(76f), dpToPx(24f))
    }

    private fun getOrCreateCheckerShader(): BitmapShader {
        val existing = checkerShader
        if (existing != null) return existing
        val checkSize = dpToPx(10f).toInt().coerceAtLeast(1)
        val tileBmp = createBitmap(checkSize * 2, checkSize * 2, Bitmap.Config.ARGB_8888)
        val tileCanvas = Canvas(tileBmp)
        tileCanvas.drawRect(0f, 0f, checkSize.toFloat(), checkSize.toFloat(), checkerDarkPaint)
        tileCanvas.drawRect(checkSize.toFloat(), checkSize.toFloat(), (checkSize * 2).toFloat(), (checkSize * 2).toFloat(), checkerDarkPaint)
        tileCanvas.drawRect(checkSize.toFloat(), 0f, (checkSize * 2).toFloat(), checkSize.toFloat(), checkerLightPaint)
        tileCanvas.drawRect(0f, checkSize.toFloat(), checkSize.toFloat(), (checkSize * 2).toFloat(), checkerLightPaint)
        val shader = BitmapShader(tileBmp, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        checkerShader = shader
        checkerPaint.shader = shader
        return shader
    }

    private fun drawCheckerboard(canvas: Canvas, bounds: RectF) {
        val startX = bounds.left.coerceAtLeast(0f)
        val endX = bounds.right.coerceAtMost(width.toFloat())
        val startY = bounds.top.coerceAtLeast(0f)
        val endY = bounds.bottom.coerceAtMost(height.toFloat())
        if (startX >= endX || startY >= endY) return

        when (backgroundMode) {
            BackgroundMode.PURE_WHITE -> {
                canvas.drawRect(startX, startY, endX, endY, whitePaint)
            }
            BackgroundMode.PURE_BLACK -> {
                canvas.drawRect(startX, startY, endX, endY, blackPaint)
            }
            BackgroundMode.TRANSPARENT_CHECKERBOARD -> {
                getOrCreateCheckerShader()
                canvas.drawRect(startX, startY, endX, endY, checkerPaint)
            }
        }
    }

    private fun drawBadge(canvas: Canvas, text: String, x: Float, y: Float) {
        val badgeW = dpToPx(60f)
        val badgeH = dpToPx(22f)
        badgeRect.set(x, y, x + badgeW, y + badgeH)
        canvas.drawRoundRect(badgeRect, dpToPx(11f), dpToPx(11f), badgeBackgroundPaint)

        val fontMetrics = badgeTextPaint.fontMetrics
        val textY = badgeRect.centerY() - (fontMetrics.descent + fontMetrics.ascent) / 2f
        canvas.drawText(text, badgeRect.centerX(), textY, badgeTextPaint)
    }

    private fun dpToPx(dp: Float): Float {
        return dp * resources.displayMetrics.density
    }
}
