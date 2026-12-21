package com.veilframe.app.navigation

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import androidx.core.widget.NestedScrollView

/**
 * Only Home and Tools use this host. Ordinary child ownership and
 * requestDisallowInterceptTouchEvent remain governed by ViewGroup.
 */
class RootTabScrollView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.scrollViewStyle
) : NestedScrollView(context, attrs, defStyleAttr) {
    private val swipe = RootTabSwipeCoordinator(context)
    private var current: () -> ScreenState? = { null }
    private var navigate: (ScreenState) -> Unit = {}
    private var ownsTabGesture = false
    private var scrollingSelf = false

    internal fun bindTabNavigation(current: () -> ScreenState?, navigate: (ScreenState) -> Unit) {
        this.current = current
        this.navigate = navigate
    }

    internal fun resetTabGesture() {
        swipe.reset()
        ownsTabGesture = false
        scrollingSelf = false
    }

    private fun observe(event: MotionEvent): Boolean =
        swipe.handle(event, current(), this, navigate)

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) resetTabGesture()
        if (event.actionMasked == MotionEvent.ACTION_MOVE && observe(event)) {
            ownsTabGesture = true
            // Framework dispatch cancels the old child target. Release the
            // inherited scroll detector as well, without re-dispatching to children.
            val cancel = MotionEvent.obtain(event)
            try {
                cancel.action = MotionEvent.ACTION_CANCEL
                super.onInterceptTouchEvent(cancel)
            } finally {
                cancel.recycle()
            }
            return true
        }
        if (event.actionMasked != MotionEvent.ACTION_MOVE) observe(event)
        val intercepted = super.onInterceptTouchEvent(event)
        if (intercepted) swipe.reset() // vertical scroll/fling owns this sequence
        return intercepted
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (ownsTabGesture) {
            observe(event)
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) resetTabGesture()
            return true
        }
        if (observe(event)) {
            performClick()
            // No child is involved here: cancel only our own inherited scroll handler.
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
        val handled = super.onTouchEvent(event)
        scrollingSelf = handled && event.actionMasked != MotionEvent.ACTION_UP &&
            event.actionMasked != MotionEvent.ACTION_CANCEL
        return handled
    }

    override fun onDetachedFromWindow() {
        resetTabGesture()
        super.onDetachedFromWindow()
    }
}
