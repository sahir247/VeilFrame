package com.veilframe.app.pdf.operations

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.platform.app.InstrumentationRegistry
import com.veilframe.app.pdf.ui.PdfThumbnailLoader
import com.veilframe.app.ui.compose.pdf.PdfPageSelectionGrid
import com.veilframe.app.ui.compose.pdf.PdfWorkspaceScaffold
import com.veilframe.app.ui.compose.theme.VeilFrameExpressiveTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class PdfComposeWorkspaceDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun lazyGridRetainsMarksByPageAcrossScrollAndReorder() {
        val loader = PdfThumbnailLoader(InstrumentationRegistry.getInstrumentation().targetContext)
        val pages = mutableStateOf((1..10_000).toList())
        val marked = mutableStateOf(emptySet<Int>())
        compose.setContent {
            VeilFrameExpressiveTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    PdfPageSelectionGrid(
                        uri = null, pages = pages.value, selectedPages = marked.value,
                        isDeleteMode = true, isReorderMode = false, thumbnailLoader = loader,
                        onToggle = { page -> marked.value = marked.value + page },
                        onPreview = { _, _ -> },
                    )
                }
            }
        }
        compose.onNodeWithTag("pdf_page_10000").assertDoesNotExist()
        compose.onNodeWithTag("pdf_page_grid").performScrollToIndex(9999)
        compose.onNodeWithTag("pdf_page_10000").assertIsNotSelected().performClick().assertIsSelected()
        compose.runOnIdle { pages.value = pages.value.reversed() }
        compose.onNodeWithTag("pdf_page_grid").performScrollToIndex(0)
        compose.onNodeWithTag("pdf_page_10000").assertIsSelected()
        compose.onNodeWithTag("pdf_page_9999").assertIsNotSelected()
    }

    @Test
    fun resetRequiresExplicitConfirmation() {
        var resets = 0
        compose.setContent {
            VeilFrameExpressiveTheme {
                PdfWorkspaceScaffold(
                    title = "Reorder", onBack = {}, showReset = true, onReset = { resets++ },
                ) { _ -> }
            }
        }
        compose.onNodeWithContentDescription("Reset workspace").performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertEquals(0, resets) }
        compose.onNodeWithContentDescription("Reset workspace").performClick()
        compose.onNodeWithText("Reset").performClick()
        compose.runOnIdle { assertEquals(1, resets) }
    }
}
