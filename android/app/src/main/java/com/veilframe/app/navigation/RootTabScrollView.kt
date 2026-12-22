package com.veilframe.app.navigation

import android.animation.ValueAnimator
import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.animation.OvershootInterpolator
import androidx.core.widget.NestedScrollView
import com.veilframe.app.ui.motion.ExpressiveMotion
import kotlin.math.abs

/**
 * Only Home and Tools use this host. Preserves horizontal tab swiping via
 * [RootTabSwipeCoordinator] and adds damped elastic rubberband overscroll on
 * vertical edge pulls (even when content fits inside the viewport).
 */
class RootTabScrollView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.scrollViewStyle
) : NestedScrollView(context, attrs, defStyleAttr) {
    private val swipe = RootTabSwipeCoordinator(context)
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var current: () -> ScreenState? = { null }
    private var navigate: (ScreenState) -> Unit = {}
    private var ownsTabGesture = false
    private var scrollingSelf = false

    // Elastic rubberband state
    private var downY = 0f
    private var lastY = 0f
    private var downX = 0f
    private var overscrollOffset = 0f
    private var isRubberbanding = false
    private var springAnimator: ValueAnimator? = null

    init {
        overScrollMode = OVER_SCROLL_NEVER
    }

    internal fun bindTabNavigation(current: () -> ScreenState?, navigate: (ScreenState) -> Unit) {
        this.current = current
        this.navigate = navigate
    }

    internal fun resetTabGesture() {
        swipe.reset()
        ownsTabGesture = false
        scrollingSelf = false
        isRubberbanding = false
    }

    private fun observe(event: MotionEvent): Boolean =
        swipe.handle(event, current(), this, navigate)

    private fun maxPullPx(): Float = 160f * resources.displayMetrics.density

    private fun applyRubberbandOffset(rawOffset: Float) {
        val child = getChildAt(0) ?: return
        val maxPull = maxPullPx()
        val sign = if (rawOffset < 0f) -1f else 1f
        val magnitude = abs(rawOffset)
        // Smooth asymptotic resistance: responsive initially, firm near maxPull.
        val damped = sign * maxPull * (1f - 1f / (1f + magnitude / (maxPull * 1.4f)))
        child.translationY = damped
    }

    private fun releaseRubberband() {
        val child = getChildAt(0) ?: return
        isRubberbanding = false
        overscrollOffset = 0f
        if (abs(child.translationY) < 0.5f) {
            child.translationY = 0f
            return
        }
        springAnimator?.cancel()
        if (ExpressiveMotion.isReducedMotion(context)) {
            child.translationY = 0f
            return
        }
        val start = child.translationY
        springAnimator = ValueAnimator.ofFloat(start, 0f).apply {
            duration = 320L
            interpolator = OvershootInterpolator(0.65f)
            addUpdateListener { anim ->
                child.translationY = anim.animatedValue as Float
            }
            start()
        }
    }

    private fun canPullEdge(dy: Float): Boolean {
        val pullingDownAtTop = dy > 0f && !canScrollVertically(-1)
        val pullingUpAtBottom = dy < 0f && !canScrollVertically(1)
        return pullingDownAtTop || pullingUpAtBottom
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                springAnimator?.cancel()
                resetTabGesture()
                downX = event.x
                downY = event.y
                lastY = event.y
            }
            MotionEvent.ACTION_MOVE -> {
                if (observe(event)) {
                    ownsTabGesture = true
                    releaseRubberband()
                    val cancel = MotionEvent.obtain(event)
                    try {
                        cancel.action = MotionEvent.ACTION_CANCEL
                        super.onInterceptTouchEvent(cancel)
                    } finally {
                        cancel.recycle()
                    }
                    return true
                }
                val dx = abs(event.x - downX)
                val dy = event.y - downY
                if (abs(dy) > touchSlop && abs(dy) > dx && canPullEdge(dy)) {
                    isRubberbanding = true
                    overscrollOffset = 0f
                    lastY = event.y
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (isRubberbanding) releaseRubberband()
            }
        }
        if (event.actionMasked != MotionEvent.ACTION_MOVE) observe(event)
        val intercepted = super.onInterceptTouchEvent(event)
        if (intercepted) swipe.reset()
        return intercepted
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (ownsTabGesture) {
            observe(event)
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                resetTabGesture()
            }
            return true
        }
        if (event.actionMasked == MotionEvent.ACTION_MOVE && observe(event)) {
            performClick()
            releaseRubberband()
            if (scrollingSelf) {
                val cancel = MotionEvent.obtain(event)
                try {
                    cancel.action = MotionEvent.ACTION_CANCEL
                    super.onTouchEvent(cancel)
                } finally {
                    cancel.recycle()
                }
            }
            ownsTabGesture = true
            scrollingSelf = false
            return true
        }

        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            springAnimator?.cancel()
            downX = event.x
            downY = event.y
            lastY = event.y
            overscrollOffset = 0f
        }

        if (event.actionMasked == MotionEvent.ACTION_MOVE) {
            val stepY = event.y - lastY
            lastY = event.y
            if (isRubberbanding) {
                overscrollOffset += stepY
                applyRubberbandOffset(overscrollOffset)
                return true
            }
            val totalDy = event.y - downY
            if (abs(totalDy) > touchSlop && canPullEdge(stepY)) {
                isRubberbanding = true
                overscrollOffset = stepY
                applyRubberbandOffset(overscrollOffset)
                return true
            }
        }

        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            if (isRubberbanding) {
                releaseRubberband()
                performClick()
                return true
            }
        }

        val handled = super.onTouchEvent(event)
        scrollingSelf = handled && event.actionMasked != MotionEvent.ACTION_UP &&
            event.actionMasked != MotionEvent.ACTION_CANCEL
        return handled
    }

    override fun onDetachedFromWindow() {
        springAnimator?.cancel()
        springAnimator = null
        getChildAt(0)?.translationY = 0f
        overscrollOffset = 0f
        resetTabGesture()
        super.onDetachedFromWindow()
    }
}
