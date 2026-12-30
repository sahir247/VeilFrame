package com.veilframe.app.markdown

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.veilframe.app.MainActivity
import com.veilframe.app.navigation.ScreenState
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MarkdownRecreationDeviceTest {
    @Test fun unsavedNewDocumentAndSelectionSurviveActivityRecreation() {
        val instrumentation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            instrumentation.targetContext.checkSelfPermission(
                android.Manifest.permission.POST_NOTIFICATIONS,
            ) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            instrumentation.uiAutomation.grantRuntimePermission(
                instrumentation.targetContext.packageName,
                android.Manifest.permission.POST_NOTIFICATIONS,
            )
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val content = "# Draft\nবাংলা sample"
            scenario.onActivity { activity ->
                activity.navigationController.showMarkdownViewerScreen()
                activity.markdownViewerController.createNewDocument()
                activity.markdownViewerController.setEditorContentForTest(content, 2, 5)
                assertTrue(activity.markdownViewerController.isModified())
            }
            scenario.recreate()
            scenario.onActivity { activity ->
                assertEquals(ScreenState.MARKDOWN_VIEWER, activity.navigationController.currentScreen)
                val draft = activity.markdownViewerController.snapshotDraft()
                assertNotNull(draft)
                assertEquals(content, draft!!.content)
                assertEquals(2, draft.selectionStart)
                assertEquals(5, draft.selectionEnd)
                assertTrue(activity.markdownViewerController.isModified())
            }
        }
    }
}
