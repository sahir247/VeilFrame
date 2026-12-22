package com.veilframe.app.navigation

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.widget.FrameLayout
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy

/**
 * Opaque root-tab container hosting a full Jetpack Compose screen while preserving VeilFrame's
 * edge-guarded horizontal tab swipe ([RootTabSwipeCoordinator]) and predictive Back surface contract.
 */
class RootTabComposeHostView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {

    val composeView: ComposeView = ComposeView(context).apply {
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
    }

    private val swipe = RootTabSwipeCoordinator(context)
    private var current: () -> ScreenState? = { null }
    private var navigate: (ScreenState) -> Unit = {}
    private var ownsTabGesture = false
    var onScrollToTop: () -> Unit = {}

    init {
        isClickable = true
        isFocusable = true
        addView(composeView)
    }

    internal fun bindTabNavigation(current: () -> ScreenState?, navigate: (ScreenState) -> Unit) {
        this.current = current
        this.navigate = navigate
    }

    internal fun resetTabGesture() {
        swipe.reset()
        ownsTabGesture = false
    }

    fun scrollToTop() {
        onScrollToTop()
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                resetTabGesture()
                swipe.handle(event, current(), this, navigate)
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                if (swipe.handle(event, current(), this, navigate)) {
                    ownsTabGesture = true
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                swipe.handle(event, current(), this, navigate)
                resetTabGesture()
            }
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (ownsTabGesture) {
            swipe.handle(event, current(), this, navigate)
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                resetTabGesture()
                performClick()
            }
            return true
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean = super.performClick()

    override fun onDetachedFromWindow() {
        resetTabGesture()
        super.onDetachedFromWindow()
    }
}
