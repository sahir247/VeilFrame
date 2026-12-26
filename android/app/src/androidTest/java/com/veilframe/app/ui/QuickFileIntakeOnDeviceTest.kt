package com.veilframe.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.veilframe.app.MainActivity
import com.veilframe.app.ui.compose.home.HomeIntakeKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream

@RunWith(AndroidJUnit4::class)
class QuickFileIntakeOnDeviceTest {

    private lateinit var context: Context
    private lateinit var testImageUri: Uri
    private lateinit var testVideoUri: Uri
    private lateinit var testPdfUri: Uri
    private lateinit var testMarkdownUri: Uri

    @Before
    fun setup() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        PDFBoxResourceLoader.init(context)
        val imgFile = File(context.cacheDir, "test_intake_photo.png")
        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.DKGRAY) }
        FileOutputStream(imgFile).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        testImageUri = Uri.fromFile(imgFile)

        val vidFile = File(context.cacheDir, "test_intake_clip.mp4").apply { writeBytes(ByteArray(256)) }
        testVideoUri = Uri.fromFile(vidFile)

        val pdfFile = File(context.cacheDir, "test_intake_doc.pdf")
        PDDocument().use { document ->
            val page = PDPage()
            document.addPage(page)
            PDPageContentStream(document, page).use { content ->
                content.beginText()
                content.setFont(PDType1Font.HELVETICA_BOLD, 14f)
                content.newLineAtOffset(40f, 700f)
                content.showText("VeilFrame Compose Intake Test")
                content.endText()
            }
            FileOutputStream(pdfFile).use { document.save(it) }
        }
        testPdfUri = Uri.fromFile(pdfFile)

        val mdFile = File(context.cacheDir, "test_sample_notes.md").apply {
            writeText("# Sample Markdown\n\nVeilFrame Compose Intake Test")
        }
        testMarkdownUri = Uri.fromFile(mdFile)
    }

    private fun awaitState(
        scenario: ActivityScenario<MainActivity>,
        timeoutMs: Long = 3_000L,
        predicate: (MainActivity) -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            var matched = false
            scenario.onActivity { activity -> matched = predicate(activity) }
            if (matched) return
            Thread.sleep(25)
        }
    }

    @Test
    fun testUnmountedIntakeStateStartsEmpty() {
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        scenario.onActivity { activity ->
            assertFalse(activity.homeFileIntakeCoordinator.uiState.hasFile)
        }
        scenario.close()
    }

    @Test
    fun testImageFileIntakeRecommendsImageStudioAndLocationRemoval() {
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        scenario.onActivity { activity ->
            activity.handleHomeFileIntake(testImageUri)
        }
        awaitState(scenario) { activity ->
            val st = activity.homeFileIntakeCoordinator.uiState
            st.hasFile && !st.isLoadingMetadata && st.actions.isNotEmpty()
        }
        var labels = emptyList<String>()
        var kind: HomeIntakeKind? = null
        scenario.onActivity { activity ->
            val st = activity.homeFileIntakeCoordinator.uiState
            kind = st.kind
            labels = st.actions.map { it.label }
        }
        assertEquals(HomeIntakeKind.PHOTO, kind)
        assertTrue(labels.contains("Open in Image Studio"))
        assertTrue(labels.contains("Remove location data"))
        scenario.close()
    }

    @Test
    fun testVideoPdfMarkdownAndClearTransitions() {
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        for ((uri, expectedKind, expectedLabel) in listOf(
            Triple(testVideoUri, HomeIntakeKind.VIDEO, "Open in Video Studio"),
            Triple(testPdfUri, HomeIntakeKind.PDF, "PDF Quick Tool"),
            Triple(testMarkdownUri, HomeIntakeKind.MARKDOWN, "View Markdown"),
        )) {
            scenario.onActivity { activity -> activity.handleHomeFileIntake(uri) }
            awaitState(scenario) { activity ->
                val st = activity.homeFileIntakeCoordinator.uiState
                st.kind == expectedKind && !st.isLoadingMetadata && st.actions.isNotEmpty()
            }
            var actualKind: HomeIntakeKind? = null
            var labels = emptyList<String>()
            scenario.onActivity { activity ->
                val st = activity.homeFileIntakeCoordinator.uiState
                actualKind = st.kind
                labels = st.actions.map { it.label }
            }
            assertEquals(expectedKind, actualKind)
            assertTrue("Expected $expectedLabel in $labels", expectedLabel in labels)
        }

        scenario.onActivity { activity ->
            activity.clearHomeFileIntake()
            assertFalse(activity.homeFileIntakeCoordinator.uiState.hasFile)
        }
        scenario.close()
    }
}
