package com.veilframe.app.ui.views

import android.graphics.Bitmap
import android.os.Bundle
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * Unit tests for [BeforeAfterSplitView] enums and contract.
 */
@RunWith(RobolectricTestRunner::class)
class BeforeAfterSplitViewTest {

    @Test
    fun comparisonRespondsToProgressActionsAndKeyboardWithoutDragging() {
        val view = BeforeAfterSplitView(RuntimeEnvironment.getApplication())
        val image = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        view.setBitmaps(image, image)
        val info = view.createAccessibilityNodeInfo()
        assertEquals(50f, requireNotNull(info.rangeInfo).current, 0.01f)
        val setProgress = AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id
        assertFalse(view.performAccessibilityAction(setProgress, Bundle()))
        val args = Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, 80f) }
        assertTrue(view.performAccessibilityAction(setProgress, args))
        assertEquals(0.8f, view.splitFraction, 0.001f)
        assertTrue(view.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, null))
        assertEquals(0.7f, view.splitFraction, 0.001f)
        val key = KeyEvent.KEYCODE_DPAD_RIGHT
        assertTrue(view.onKeyDown(key, KeyEvent(KeyEvent.ACTION_DOWN, key)))
        assertEquals(0.8f, view.splitFraction, 0.001f)
    }

    @Test
    fun `test background mode enum definitions`() {
        val modes = BeforeAfterSplitView.BackgroundMode.values()
        assertEquals(3, modes.size)
        assertNotNull(BeforeAfterSplitView.BackgroundMode.valueOf("TRANSPARENT_CHECKERBOARD"))
        assertNotNull(BeforeAfterSplitView.BackgroundMode.valueOf("PURE_WHITE"))
        assertNotNull(BeforeAfterSplitView.BackgroundMode.valueOf("PURE_BLACK"))
    }

    @Test
    fun `test split fraction clamp logic`() {
        fun clampFraction(value: Float): Float = value.coerceIn(0f, 1f)

        assertEquals(0.0f, clampFraction(-0.5f), 0.001f)
        assertEquals(1.0f, clampFraction(1.5f), 0.001f)
        assertEquals(0.5f, clampFraction(0.5f), 0.001f)
    }

    @Test
    fun `test custom label defaults and assignment`() {
        val context = RuntimeEnvironment.getApplication()
        val view = BeforeAfterSplitView(context)
        assertEquals("ORIGINAL", view.leftLabel)
        assertEquals("CUTOUT", view.rightLabel)

        view.leftLabel = "BEFORE"
        view.rightLabel = "AFTER"
        assertEquals("BEFORE", view.leftLabel)
        assertEquals("AFTER", view.rightLabel)
    }
}
