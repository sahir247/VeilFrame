package com.veilframe.app.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Validates the Compose Quick File Intake screen and async recommendation routing:
 * - Single intake surface with Change/Remove and primary + secondary FlowRow actions
 * - Persistent intake across Tools / Back (Audit #06 — cleared only via Remove or Change)
 * - Photo, Video, PDF, Markdown, and Office recommendations
 */
class QuickFileIntakeTest {

    private fun getFile(relPath: String): File {
        val f1 = File(relPath)
        if (f1.exists()) return f1
        val f2 = File("android/app/$relPath")
        if (f2.exists()) return f2
        val f3 = File("../$relPath")
        if (f3.exists()) return f3
        return f1
    }

    private fun getIntakeCode(): String {
        val mainActivityFile = getFile("src/main/java/com/veilframe/app/MainActivity.kt")
        val coordinatorFile = getFile("src/main/java/com/veilframe/app/ui/intake/HomeFileIntakeCoordinator.kt")
        return mainActivityFile.readText() + "\n" + coordinatorFile.readText()
    }

    @Test
    fun `compose home intake offers uniform pickers, Change, Remove, and FlowRow actions without unverified footer`() {
        val screenFile = getFile("src/main/java/com/veilframe/app/ui/compose/home/HomeComposeScreen.kt")
        val stringsFile = getFile("src/main/res/values/strings.xml")
        assertTrue("HomeComposeScreen.kt must exist", screenFile.exists())
        assertTrue("strings.xml must exist", stringsFile.exists())
        val code = screenFile.readText()
        val stringsXml = stringsFile.readText()
        assertTrue(code.contains("R.string.vf_home_pick_photo") && stringsXml.contains("<string name=\"vf_home_pick_photo\">Photo</string>"))
        assertTrue(code.contains("R.string.vf_home_pick_video") && stringsXml.contains("<string name=\"vf_home_pick_video\">Video</string>"))
        assertTrue(code.contains("R.string.vf_home_pick_document") && stringsXml.contains("<string name=\"vf_home_pick_document\">Document</string>"))
        assertTrue(code.contains("R.string.vf_home_change") && stringsXml.contains("<string name=\"vf_home_change\">Change</string>"))
        assertTrue(code.contains("R.string.vf_home_remove") && stringsXml.contains("<string name=\"vf_home_remove\">Remove</string>"))
        assertTrue(code.contains("FlowRow("))
        assertTrue(code.contains("LoadingIndicator"))
        assertFalse("Home footer claim must stay removed (Audit #19)", code.contains("SHA-256 verified"))
    }

    @Test
    fun `quick file intake routes to flagship workspaces including Remove location data for photos`() {
        val mainActivityFile = getFile("src/main/java/com/veilframe/app/MainActivity.kt")
        val code = getIntakeCode()

        assertTrue(mainActivityFile.readText().contains("homeFileIntakeCoordinator.handleHomeFileIntake(uri, source)"))
        assertTrue(code.contains("openImageStudio()") && code.contains("imageStudioController.handleImagesSelected(listOf(uri))"))
        assertTrue(code.contains("\"Remove location data\"") && code.contains("openTool(ToolMode.IMAGE_CLEANER)"))
        assertTrue(code.contains("\"Open in Video Studio\"") && code.contains("videoStudioController.handleVideosSelected(listOf(uri))"))
        assertTrue(code.contains("\"Remove Metadata\"") && code.contains("openTool(ToolMode.VIDEO_CLEANER)"))
        assertTrue(code.contains("\"Motion Lab\"") && code.contains("motionLabController.setSource(uri)"))
        assertTrue(code.contains("safStorageManager.persistReadPermission(uri)"))
        assertTrue("Intake metadata must run off main thread with token guard", code.contains("Dispatchers.IO") && code.contains("tokenGate.isCurrent"))
    }

    @Test
    fun `markdown intake provides preview, theme-matched save as pdf, and docx conversion`() {
        val code = getIntakeCode()
        assertTrue(code.contains("HomeIntakeKind.MARKDOWN"))
        assertTrue(code.contains("\"View Markdown\"") && code.contains("openMarkdownViewer(uri, displayName)"))
        assertTrue(code.contains("\"Save as PDF\"") && code.contains("showMarkdownPdfThemePopup(uri, displayName)"))
        assertTrue(code.contains("\"Save as DOCX\"") && code.contains("MarkdownDocxExporter.exportToDocx"))
    }

    @Test
    fun `pdf intake intelligently inspects cryptographic signatures and handles password protection`() {
        val code = getIntakeCode()
        assertTrue(code.contains("doc.signatureDictionaries"))
        assertTrue(code.contains("showPdfPasswordDialog") && code.contains("PdfUnlockEngine.checkEncryption(bytes)"))
        assertTrue(code.contains("\"Verify Signature\"") && code.contains("pdfSignatureController.loadPdfBytes"))
        assertTrue(code.contains("showPdfQuickToolPopup") && code.contains("showFileActionsComposeSheet"))
    }

    @Test
    fun `doc intake provides Doc to PDF recommendation with QuickTool DOC_TO_PDF`() {
        val code = getIntakeCode()
        assertTrue(code.contains("\"Doc to PDF\""))
        assertTrue(code.contains("PdfQuickToolController.QuickMode.DOC_TO_PDF"))
    }

    @Test
    fun `navigation to tools preserves Home intake file instead of silently clearing it`() {
        val navCode = getFile("src/main/java/com/veilframe/app/navigation/MainNavigationController.kt").readText()
        assertFalse("Switching tabs must NOT wipe picked Home intake (Audit #06)", navCode.contains("clearHomeFileIntake()"))
        val mainCode = getFile("src/main/java/com/veilframe/app/MainActivity.kt").readText()
        assertTrue(mainCode.contains("onClearIntakeFile = { clearHomeFileIntake() }"))
        assertTrue(mainCode.contains("onOpenToolsForIntake = homeFileIntakeCoordinator::showFileActions"))
        assertTrue(mainCode.contains("SharedSourcePickerSheet.SourceType.FILES -> launchers.launchQualityFilePicker()"))
    }
}
