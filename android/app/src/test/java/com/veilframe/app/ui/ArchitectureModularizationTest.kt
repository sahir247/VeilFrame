package com.veilframe.app.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Validates architectural refactoring, size reduction, class deduplication,
 * and UI theme tone adaptability across VeilFrame components.
 */
class ArchitectureModularizationTest {

    @Test
    fun `pdf studio and tools compose screens use dynamic colorPrimary and single operation registry`() {
        val pdfStudioCompose = File("src/main/java/com/veilframe/app/ui/compose/pdf/PdfStudioComposeScreen.kt").let {
            if (it.exists()) it else File("android/app/src/main/java/com/veilframe/app/ui/compose/pdf/PdfStudioComposeScreen.kt")
        }
        assertTrue("PdfStudioComposeScreen.kt must exist", pdfStudioCompose.exists())
        val pdfContent = pdfStudioCompose.readText()
        assertTrue(
            "PdfStudioComposeScreen must consume ToolOperationRegistry",
            pdfContent.contains("ToolOperationRegistry")
        )
        assertTrue(
            "PdfStudioComposeScreen must use MaterialTheme.colorScheme",
            pdfContent.contains("MaterialTheme.colorScheme.primary")
        )
        assertFalse("PdfStudioComposeScreen must not hardcode vf_primary", pdfContent.contains("@color/vf_primary"))

        val legacyPdfXml = File("src/main/res/layout/layout_pdf_studio.xml").let {
            if (it.exists()) it else File("android/app/src/main/res/layout/layout_pdf_studio.xml")
        }
        assertFalse("Retired layout_pdf_studio.xml must be deleted", legacyPdfXml.exists())

        val composeTools = File("src/main/java/com/veilframe/app/ui/compose/tools/ToolsComposeScreen.kt").let {
            if (it.exists()) it else File("android/app/src/main/java/com/veilframe/app/ui/compose/tools/ToolsComposeScreen.kt")
        }
        assertTrue(composeTools.readText().contains("MaterialTheme.colorScheme.primary"))
    }

    @Test
    fun `neural pipelines use NCNN and do not retain legacy OnnxSessionManager`() {
        // RembgSessionManager class must exist in segmentation.rembg
        val rembgClass = try {
            Class.forName("com.veilframe.app.cv.segmentation.rembg.RembgSessionManager")
        } catch (_: ClassNotFoundException) {
            null
        }
        assertNotNull("RembgSessionManager class must exist in com.veilframe.app.cv.segmentation.rembg", rembgClass)

        // Upscale does not use ONNX at all (strictly native NCNN / RealSR)
        val upscaleClass = try {
            Class.forName("com.veilframe.app.upscale.inference.OnnxSessionManager")
        } catch (_: ClassNotFoundException) {
            null
        }
        assertNull("Upscale must not have OnnxSessionManager (strictly native NCNN/RealSR)", upscaleClass)

        // Verify OnnxSessionManager.kt has been purged from source
        val rembgFile = File("src/main/java/com/veilframe/app/cv/segmentation/rembg/OnnxSessionManager.kt")
        val altRembgFile =
            File("android/app/src/main/java/com/veilframe/app/cv/segmentation/rembg/OnnxSessionManager.kt")
        val targetFile = if (rembgFile.exists()) rembgFile else altRembgFile
        assertFalse("rembg/OnnxSessionManager.kt must be purged", targetFile.exists())
    }

    @Test
    fun `test DeterministicSvgRasterizer aliases production class without duplicate implementation`() {
        val testRasterizer = File("src/test/java/com/veilframe/app/qr/DeterministicSvgRasterizer.kt")
        val altTestRasterizer = File("android/app/src/test/java/com/veilframe/app/qr/DeterministicSvgRasterizer.kt")
        val targetFile = if (testRasterizer.exists()) testRasterizer else altTestRasterizer
        assertTrue("test DeterministicSvgRasterizer.kt must exist", targetFile.exists())

        val content = targetFile.readText()
        assertTrue(
            "Test DeterministicSvgRasterizer must typealias to canonical production class",
            content.contains("typealias DeterministicSvgRasterizer = com.veilframe.app.qr.raster.DeterministicSvgRasterizer")
        )
    }

    @Test
    fun `main activity delegates to modular coordinators and maintains optimal file size`() {
        val actFile = File("src/main/java/com/veilframe/app/MainActivity.kt")
        val altActFile = File("android/app/src/main/java/com/veilframe/app/MainActivity.kt")
        val targetFile = if (actFile.exists()) actFile else altActFile
        assertTrue("MainActivity.kt must exist", targetFile.exists())

        val content = targetFile.readText()

        // Verifies delegation to Compose tabs and extracted coordinators
        assertTrue("MainActivity must wire ToolsComposeScreen", content.contains("ToolsComposeScreen"))
        assertTrue("MainActivity must wire HomeComposeScreen", content.contains("HomeComposeScreen"))
        assertTrue("MainActivity must wire LibraryComposeScreen", content.contains("LibraryComposeScreen"))
        assertTrue(
            "MainActivity must wire LibraryCoordinator",
            content.contains("libraryCoordinator = LibraryCoordinator")
        )
        assertTrue(
            "MainActivity must wire SettingsOverlayCoordinator",
            content.contains("settingsOverlayCoordinator = SettingsOverlayCoordinator")
        )
        assertTrue(
            "MainActivity must wire MainDialogHelper",
            content.contains("MainDialogHelper.showDiagnosticsDialog")
        )

        // Size check: Monolithic activity was 2,490 -> 2,014 lines; decomposed into shell coordinators (< 1,000 lines).
        val lineCount = content.lines().size
        assertTrue(
            "MainActivity line count ($lineCount) must remain below 1,000 lines after decomposition",
            lineCount < 1000
        )

        listOf(
            "src/main/java/com/veilframe/app/MainActivityStateCoordinator.kt",
            "src/main/java/com/veilframe/app/workspace/MainWorkspaceRegistry.kt",
            "src/main/java/com/veilframe/app/tools/BundleReviewDialogCoordinator.kt",
            "src/main/java/com/veilframe/app/tools/ToolTargetSelectionCoordinator.kt",
            "src/main/java/com/veilframe/app/ui/MainShellUiBinder.kt"
        ).forEach { rel ->
            val f = File(rel)
            val altF = File("android/$rel")
            assertTrue("Extracted coordinator $rel must exist", f.exists() || altF.exists())
        }
    }

    @Test
    fun `main navigation controller delegates predictive back and remains under 1000 lines`() {
        val navFile = File("src/main/java/com/veilframe/app/navigation/MainNavigationController.kt")
        val altNavFile = File("android/app/src/main/java/com/veilframe/app/navigation/MainNavigationController.kt")
        val targetFile = if (navFile.exists()) navFile else altNavFile
        assertTrue("MainNavigationController.kt must exist", targetFile.exists())

        val content = targetFile.readText()
        assertTrue(
            "MainNavigationController must delegate predictive back visuals to PredictiveBackCoordinator",
            content.contains("PredictiveBackCoordinator")
        )
        val lineCount = content.lines().size
        assertTrue(
            "MainNavigationController line count ($lineCount) must remain below 1,000 lines",
            lineCount < 1000
        )

        val predFile = File("src/main/java/com/veilframe/app/navigation/PredictiveBackCoordinator.kt")
        val altPredFile = File("android/app/src/main/java/com/veilframe/app/navigation/PredictiveBackCoordinator.kt")
        assertTrue("PredictiveBackCoordinator.kt must exist", predFile.exists() || altPredFile.exists())
    }

    @Test
    fun `dead QrStudioFragment is removed and notification deep links use non-exported trampoline`() {
        val deadFrag = File("src/main/java/com/veilframe/app/qr/ui/QrStudioFragment.kt")
        val altDeadFrag = File("android/app/src/main/java/com/veilframe/app/qr/ui/QrStudioFragment.kt")
        assertFalse("Duplicate unused QrStudioFragment.kt must be removed", deadFrag.exists() || altDeadFrag.exists())

        val deadXml = File("src/main/res/layout/fragment_qr_studio.xml")
        val altDeadXml = File("android/app/src/main/res/layout/fragment_qr_studio.xml")
        assertFalse("Unused fragment_qr_studio.xml must be removed", deadXml.exists() || altDeadXml.exists())

        val manifestFile =
            File("src/main/AndroidManifest.xml").let { if (it.exists()) it else File("android/app/src/main/AndroidManifest.xml") }
        val manifest = manifestFile.readText()
        assertTrue(manifest.contains("android:name=\".navigation.InternalNotificationActivity\""))
        assertTrue(manifest.contains("android:exported=\"false\""))

        val handlerFile = File("src/main/java/com/veilframe/app/navigation/MainActivityIntentHandler.kt")
            .let { if (it.exists()) it else File("android/app/src/main/java/com/veilframe/app/navigation/MainActivityIntentHandler.kt") }
        assertTrue(handlerFile.readText().contains("InternalNavigationToken.matches(intent)"))
    }

    @Test
    fun `office qr and video monoliths are decomposed under 1000 lines behind facades`() {
        val requiredFiles = listOf(
            "src/main/java/com/veilframe/app/pdf/operations/OfficeConverter.kt",
            "src/main/java/com/veilframe/app/pdf/operations/OfficePdfSharedHelpers.kt",
            "src/main/java/com/veilframe/app/pdf/operations/DocxToPdfRenderer.kt",
            "src/main/java/com/veilframe/app/pdf/operations/XlsxToPdfRenderer.kt",
            "src/main/java/com/veilframe/app/pdf/operations/XlsxChartPdfRenderer.kt",
            "src/main/java/com/veilframe/app/pdf/operations/PptxShapeGeometryHelper.kt",
            "src/main/java/com/veilframe/app/pdf/operations/PptxToPdfRenderer.kt",
            "src/main/java/com/veilframe/app/qr/ui/QrStudioController.kt",
            "src/main/java/com/veilframe/app/qr/ui/QrStudioScannerCoordinator.kt",
            "src/main/java/com/veilframe/app/ui/compose/qr/QrStudioComposeScreen.kt",
            "src/main/java/com/veilframe/app/ui/compose/qr/QrStudioComposeComponents.kt",
            "src/main/java/com/veilframe/app/ui/compose/qr/QrStudioContentTab.kt",
            "src/main/java/com/veilframe/app/ui/compose/qr/QrStudioStyleTab.kt",
            "src/main/java/com/veilframe/app/ui/compose/qr/QrStudioConfigTabs.kt",
            "src/main/java/com/veilframe/app/media/VideoStudioController.kt",
            "src/main/java/com/veilframe/app/media/VideoStudioControlsBinder.kt",
            "src/main/java/com/veilframe/app/media/VideoStudioStatsHelper.kt",
            "src/main/java/com/veilframe/app/media/VideoStudioExportExecutor.kt",
            "src/main/java/com/veilframe/app/media/VideoStudioDialogsCoordinator.kt",
            "src/main/java/com/veilframe/app/media/VideoStudioAiEffectsCoordinator.kt"
        )
        for (rel in requiredFiles) {
            val file = File(rel).let { if (it.exists()) it else File("android/$rel") }
            assertTrue("Decomposed file $rel must exist", file.exists())
            val lines = file.readLines().size
            assertTrue("File $rel has $lines lines (must stay < 1,000 lines)", lines < 1000)
        }
    }
}
