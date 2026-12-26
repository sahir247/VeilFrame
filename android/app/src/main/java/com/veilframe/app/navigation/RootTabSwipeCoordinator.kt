package com.veilframe.app.navigation

import android.content.Context
import android.graphics.Rect
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.SeekBar
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.slider.RangeSlider
import com.google.android.material.slider.Slider
import kotlin.math.abs

/**
 * Root-tab horizontal swipe gesture (Home ↔ Tools ↔ Library), matching bottom-navbar order
 * and standard Android ViewPager2 direction, independent of system edge back gestures.
 */
internal class RootTabSwipeCoordinator(context: Context) {
    private val accessibility = context.getSystemService(AccessibilityManager::class.java)
    private val density = context.resources.displayMetrics.density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val commitDistance = maxOf(72f * density, slop * 4f)
    private val flingVelocityPxPerSec = 400f * density
    private val edgeGuard = 24f * density
    private var origin: ScreenState? = null
    private var downX = 0f
    private var downY = 0f
    private var claimed = false
    private var rejected = false
    private var velocityTracker: VelocityTracker? = null

    companion object {
        internal fun attachToRecyclerView(
            recyclerView: androidx.recyclerview.widget.RecyclerView,
            current: () -> ScreenState?,
            navigate: (ScreenState) -> Unit,
        ) {
            val swipe = RootTabSwipeCoordinator(recyclerView.context)
            var ownsSwipe = false
            recyclerView.addOnItemTouchListener(object : androidx.recyclerview.widget.RecyclerView.OnItemTouchListener {
                override fun onInterceptTouchEvent(rv: androidx.recyclerview.widget.RecyclerView, e: MotionEvent): Boolean {
                    if (e.actionMasked == MotionEvent.ACTION_DOWN) {
                        ownsSwipe = false
                        swipe.reset()
                    }
                    val handled = swipe.handle(e, current(), rv, navigate)
                    if (handled && e.actionMasked == MotionEvent.ACTION_MOVE) {
                        ownsSwipe = true
                        return true
                    }
                    return false
                }

                override fun onTouchEvent(rv: androidx.recyclerview.widget.RecyclerView, e: MotionEvent) {
                    swipe.handle(e, current(), rv, navigate)
                    if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) {
                        ownsSwipe = false
                        swipe.reset()
                    }
                }

                override fun onRequestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
                    if (disallowIntercept && !ownsSwipe) swipe.reset()
                }
            })
            recyclerView.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = Unit
                override fun onViewDetachedFromWindow(v: View) {
                    ownsSwipe = false
                    swipe.reset()
                }
            })
        }

        /**
         * Physical finger direction matching bottom navbar order (Home | Tools | Library).
         * In LTR: swipe left (`dx < 0`) moves forward to the right tab; swipe right (`dx > 0`)
         * moves back to the left tab. In RTL the horizontal mapping is mirrored.
         */
        internal fun targetFor(
            screen: ScreenState,
            dx: Float,
            dy: Float,
            minimum: Float,
            isRtl: Boolean = false
        ): ScreenState? {
            if (abs(dx) < minimum || abs(dx) <= abs(dy) * 1.5f) return null
            val forward = if (isRtl) dx > 0f else dx < 0f
            return when (screen) {
                ScreenState.HOME -> if (forward) ScreenState.TOOLS else null
                ScreenState.TOOLS -> if (forward) ScreenState.LIBRARY else ScreenState.HOME
                ScreenState.LIBRARY -> if (!forward) ScreenState.TOOLS else null
                else -> null
            }
        }
    }

    fun reset() {
        origin = null
        claimed = false
        rejected = false
        velocityTracker?.recycle()
        velocityTracker = null
    }

    /** Return true only for a sequence owned by the scoped host. ViewGroup cancels its child. */
    fun handle(
        event: MotionEvent,
        screen: ScreenState?,
        content: View,
        navigate: (ScreenState) -> Unit
    ): Boolean {
        val isRtl = content.layoutDirection == View.LAYOUT_DIRECTION_RTL
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                reset()
                if (accessibility?.isTouchExplorationEnabled == true) return false
                if (!content.isShown || screen !in setOf(ScreenState.HOME, ScreenState.TOOLS, ScreenState.LIBRARY)) return false
                val x = event.rawX
                val y = event.rawY
                if (!contains(content, x, y)) return false
                val window = content.rootView
                val position = IntArray(2)
                window.getLocationOnScreen(position)
                val gestures = ViewCompat.getRootWindowInsets(window)?.getInsets(WindowInsetsCompat.Type.systemGestures())
                val left = position[0] + maxOf(edgeGuard, (gestures?.left ?: 0).toFloat())
                val right = position[0] + window.width - maxOf(edgeGuard, (gestures?.right ?: 0).toFloat())
                if (x <= left || x >= right || protectedChildAt(content, x, y)) return false
                origin = screen
                downX = x
                downY = y
                velocityTracker = VelocityTracker.obtain().apply { addMovement(event) }
                return false
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> {
                rejected = true
                return claimed
            }
            MotionEvent.ACTION_CANCEL -> {
                val consumed = claimed
                reset()
                return consumed
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                val start = origin ?: return false
                velocityTracker?.addMovement(event)
                val dx = event.rawX - downX
                val dy = event.rawY - downY
                if (screen != start || event.pointerCount != 1) rejected = true
                if (!claimed && !rejected && event.actionMasked == MotionEvent.ACTION_MOVE) {
                    if (abs(dy) >= slop && abs(dy) >= abs(dx)) {
                        rejected = true
                    } else if (targetFor(start, dx, dy, slop * 2f, isRtl) != null) {
                        claimed = true
                    }
                }
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    val consumed = claimed
                    var target: ScreenState? = null
                    if (claimed && !rejected) {
                        target = targetFor(start, dx, dy, commitDistance, isRtl)
                        if (target == null) {
                            velocityTracker?.computeCurrentVelocity(1000)
                            val vx = velocityTracker?.xVelocity ?: 0f
                            val sameDirection = (vx > 0f && dx > 0f) || (vx < 0f && dx < 0f)
                            if (sameDirection && abs(vx) >= flingVelocityPxPerSec) {
                                target = targetFor(start, dx, dy, slop * 2f, isRtl)
                            }
                        }
                    }
                    reset()
                    if (target != null) navigate(target)
                    return consumed
                }
                return claimed
            }
            else -> return claimed
        }
    }

    private fun contains(view: View, x: Float, y: Float): Boolean {
        if (!view.isShown) return false
        val rect = Rect()
        if (!view.getGlobalVisibleRect(rect)) return false
        val location = IntArray(2)
        view.rootView.getLocationOnScreen(location)
        rect.offset(location[0], location[1])
        return rect.contains(x.toInt(), y.toInt())
    }

    private fun protectedChildAt(view: View, x: Float, y: Float): Boolean {
        if (!contains(view, x, y)) return false
        if (view is HorizontalScrollView || view is EditText || view is SeekBar ||
            view is Slider || view is RangeSlider ||
            view.canScrollHorizontally(-1) || view.canScrollHorizontally(1)) return true
        if (view is ViewGroup) {
            for (i in view.childCount - 1 downTo 0) {
                if (protectedChildAt(view.getChildAt(i), x, y)) return true
            }
        }
        return false
    }
}
