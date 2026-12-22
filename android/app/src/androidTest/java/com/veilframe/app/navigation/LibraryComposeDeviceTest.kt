package com.veilframe.app.navigation

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.veilframe.app.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class LibraryComposeDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun libraryOpensFiltersAndReturnsHome() {
        compose.runOnIdle { compose.activity.navigationController.showLibraryScreen() }
        compose.onNodeWithTag("library_filter_SCANS").assertIsDisplayed().performClick()
        compose.onNodeWithTag("library_filter_SCANS").assertIsSelected()
        compose.onNodeWithTag("library_filter_ALL").performClick().assertIsSelected()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(ScreenState.HOME, compose.activity.navigationController.currentScreen) }
    }
}
