package com.veilframe.app.markdown

import android.widget.EditText
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.veilframe.app.MainActivity
import com.veilframe.app.R
import com.veilframe.app.navigation.ScreenState
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MarkdownRecreationDeviceTest {
    @Test fun unsavedNewDocumentAndSelectionSurviveActivityRecreation() {
        // This test concerns draft restoration, not the first-run
        // notification permission UI. Grant the declared runtime permission
        // before launch so a system permission activity cannot pause the
        // scenario during recreation on API 33+.
        val instrumentation=androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        if(android.os.Build.VERSION.SDK_INT>=33) {
            instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName,
                android.Manifest.permission.POST_NOTIFICATIONS)
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val content = "# Draft\nবাংলা sample"
            scenario.onActivity { activity ->
                activity.navigationController.showMarkdownViewerScreen()
                activity.markdownViewerController.createNewDocument()
                activity.findViewById<EditText>(R.id.etMarkdownSource).apply {
                    setText(content)
                    setSelection(2, 5)
                }
                assertTrue(activity.markdownViewerController.isModified())
            }
            scenario.recreate()
            scenario.onActivity { activity ->
                assertEquals(ScreenState.MARKDOWN_VIEWER, activity.navigationController.currentScreen)
                val edit = activity.findViewById<EditText>(R.id.etMarkdownSource)
                assertEquals(content, edit.text.toString())
                assertEquals(2, edit.selectionStart)
                assertEquals(5, edit.selectionEnd)
                assertTrue(activity.markdownViewerController.isModified())
            }
        }
    }
}
