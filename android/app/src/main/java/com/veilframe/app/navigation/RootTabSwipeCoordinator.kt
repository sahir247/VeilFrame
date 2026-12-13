package com.veilframe.app.navigation

import android.content.Context
import android.graphics.Rect
import android.view.MotionEvent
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

/** Root-tab gesture, independent of the system edge back gesture and tool navigation stack. */
internal class RootTabSwipeCoordinator(context: Context) {
    private val accessibility = context.getSystemService(AccessibilityManager::class.java)
    private val density = context.resources.displayMetrics.density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val commitDistance = maxOf(72f * density, slop * 4f)
    private val edgeGuard = 24f * density
    private var origin: ScreenState? = null
    private var downX = 0f
    private var downY = 0f
    private var claimed = false
    private var rejected = false

    companion object {
        /** Physical finger direction: right from Home, left from Tools. */
        internal fun targetFor(screen: ScreenState, dx: Float, dy: Float, minimum: Float): ScreenState? {
            if (abs(dx) < minimum || abs(dx) <= abs(dy) * 1.5f) return null
            return when {
                screen == ScreenState.HOME && dx > 0f -> ScreenState.TOOLS
                screen == ScreenState.TOOLS && dx < 0f -> ScreenState.HOME
                else -> null
            }
        }
    }

    fun reset() {
        origin = null
        claimed = false
        rejected = false
    }

    /** Return true only for a sequence we own; cancel the child exactly once before claiming it. */
    fun handle(
        event: MotionEvent,
        screen: ScreenState,
        content: View?,
        chrome: List<View>,
        cancelChild: () -> Unit,
        navigate: (ScreenState) -> Unit
    ): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                reset()
                if (accessibility?.isTouchExplorationEnabled == true) return false
                if (content == null || !content.isShown || screen !in setOf(ScreenState.HOME, ScreenState.TOOLS)) return false
                val x = event.rawX
                val y = event.rawY
                if (!contains(content, x, y) || chrome.any { contains(it, x, y) }) return false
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
                val dx = event.rawX - downX
                val dy = event.rawY - downY
                if (screen != start || content == null || event.pointerCount != 1) rejected = true
                if (!claimed && !rejected && event.actionMasked == MotionEvent.ACTION_MOVE) {
                    if (abs(dy) >= slop && abs(dy) >= abs(dx)) {
                        rejected = true
                    } else if (targetFor(start, dx, dy, slop * 2f) != null) {
                        claimed = true
                        cancelChild()
                    }
                }
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    val consumed = claimed
                    val target = if (claimed && !rejected) targetFor(start, dx, dy, commitDistance) else null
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
