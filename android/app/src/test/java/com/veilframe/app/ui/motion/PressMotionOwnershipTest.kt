package com.veilframe.app.ui.motion

import android.animation.StateListAnimator
import android.view.MotionEvent
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class PressMotionOwnershipTest {
    @Test fun existingTouchListenerIsPreserved() {
        val view = View(RuntimeEnvironment.getApplication()).apply { isClickable = true }
        var delivered = 0
        view.setOnTouchListener { _, _ -> delivered++; true }
        VfSprings.applyTouchBounce(view)
        val down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 5f, 5f, 0)
        try { view.dispatchTouchEvent(down) } finally { down.recycle() }
        assertEquals(1, delivered)
        assertNotNull(view.stateListAnimator)
    }

    @Test fun existingNativeStateAnimatorIsPreserved() {
        val view = View(RuntimeEnvironment.getApplication()).apply { isClickable = true }
        val native = StateListAnimator()
        view.stateListAnimator = native
        VfSprings.applyTouchBounce(view)
        assertSame(native, view.stateListAnimator)
    }
}
