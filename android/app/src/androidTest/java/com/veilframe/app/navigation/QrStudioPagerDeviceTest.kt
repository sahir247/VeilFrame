package com.veilframe.app.navigation

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import com.veilframe.app.MainActivity
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class QrStudioPagerDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Before fun openStudio() {
        compose.runOnIdle { compose.activity.navigationController.showQrStudioScreen() }
        tab("CONTENT").assertIsSelected()
    }

    private fun tab(name: String) = compose.onNodeWithTag("qr_tab_$name")

    private fun turnPage(forward: Boolean) {
        // Begin in the page padding so the swipe can cross controls without starting on one.
        compose.onNodeWithTag("qr_studio_pager").performTouchInput {
            val left = Offset(6f, center.y)
            val right = Offset(width - 6f, center.y)
            if (forward) swipe(right, left) else swipe(left, right)
        }
    }

    @Test fun pagesFollowSwipesAndTapsInBothDirections() {
        for (name in listOf("STYLE", "COLORS", "GEOMETRY", "EXPORT")) {
            turnPage(forward = true)
            tab(name).assertIsSelected()
        }
        turnPage(forward = false)
        tab("GEOMETRY").assertIsSelected()
        tab("STYLE").performScrollTo().performClick().assertIsSelected()
        turnPage(forward = false)
        tab("CONTENT").assertIsSelected()
    }

    @Test fun fieldsAndChipEdgesKeepDragsLocalAndReleaseTheNextGesture() {
        compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("qr_studio_pager")))
            .performTouchInput { swipeLeft() }
        tab("CONTENT").assertIsSelected()
        // The second drag reaches the end even on a narrow screen.
        repeat(2) {
            compose.onNodeWithTag("qr_presets").performTouchInput { swipeLeft() }
            tab("CONTENT").assertIsSelected()
        }
        turnPage(forward = true)
        tab("STYLE").assertIsSelected()
    }

    @Test fun sliderMovesInBothDirectionsWithoutChangingPage() {
        tab("GEOMETRY").performScrollTo().performClick()
        val slider = compose.onNodeWithTag("qr_slider_qz_all").performScrollTo()
        fun quietZone() = compose.runOnIdle {
            compose.activity.qrStudioController.vm.resolveEffectiveQuietZone()
        }
        val initial = quietZone()

        slider.performTouchInput { swipeRight(startX = width * 0.15f, endX = width * 0.85f) }
        tab("GEOMETRY").assertIsSelected()
        val high = quietZone()
        assertTrue("Dragging the slider right must increase its value", high > initial)
        slider.performTouchInput { swipeLeft(startX = width * 0.85f, endX = width * 0.15f) }
        tab("GEOMETRY").assertIsSelected()
        assertTrue("Dragging the slider left must decrease its value", quietZone() < high)
        turnPage(forward = true)
        tab("EXPORT").assertIsSelected()
    }
}
