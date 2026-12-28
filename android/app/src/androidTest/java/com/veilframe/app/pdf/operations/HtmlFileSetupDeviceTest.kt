package com.veilframe.app.pdf.operations

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.platform.app.InstrumentationRegistry
import com.veilframe.app.R
import com.veilframe.app.html.HtmlDocument
import com.veilframe.app.html.HtmlFileSetup
import com.veilframe.app.ui.compose.theme.VeilFrameExpressiveTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class HtmlFileSetupDeviceTest {
    @get:Rule val compose = createComposeRule()

    private fun label(id: Int) = compose.onNodeWithText(
        InstrumentationRegistry.getInstrumentation().targetContext.getString(id)
    )

    @Test fun autoIsSelectedAndInternetWaitsUntilTheLocalDecision() {
        val page = HtmlDocument("""<img src="local.png"><img src="https://cdn.example.org/image.jpg">""")
        page.ensureNetworkInfo()
        val visible = mutableStateOf(true)
        val results = mutableListOf<Pair<Set<String>, Boolean?>>()
        compose.setContent {
            VeilFrameExpressiveTheme {
                if (visible.value) {
                    HtmlFileSetup(page, forceFiles = false, onCancel = { error("Unexpected cancel") }) { selected, network ->
                        results += selected.omittedFiles to network
                        visible.value = false
                    }
                }
            }
        }
        label(R.string.vf_html_auto).assertIsSelected()
        label(R.string.vf_html_net_title).assertDoesNotExist()
        label(R.string.vf_html_manual).performScrollTo().performClick().assertIsSelected()
        label(R.string.vf_html_auto).assertIsNotSelected()
        label(R.string.vf_html_pick_files).assertExists()
        label(R.string.vf_html_skip).performScrollTo().performClick()
        label(R.string.vf_html_continue_files).performClick()
        label(R.string.vf_html_files_title).assertDoesNotExist()
        label(R.string.vf_html_net_title).assertExists()
        compose.runOnIdle { assertTrue(results.isEmpty()) }
        label(R.string.vf_html_net_keep_offline).performClick()
        compose.runOnIdle { assertEquals(listOf(setOf("local.png") to false), results) }
        label(R.string.vf_html_net_title).assertDoesNotExist()
    }
}
