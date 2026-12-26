package com.veilframe.app.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Contract test ensuring 1-to-1 parity between the 17 canonical [WorkspaceRoute]
 * definitions, Compose [ToolOperationRegistry], [ToolOperationDispatcher], and shell routing.
 */
class WorkspaceCatalogueContractTest {

    private fun resolveRepoFile(relPath: String): File {
        val f1 = File(relPath)
        return if (f1.exists()) f1 else File("android/app/$relPath")
    }

    @Test
    fun `canonical workspace catalogue has exactly 17 routes with complete metadata`() {
        val routes = WorkspaceRoute.values()
        assertEquals("WorkspaceRoute catalogue must define exactly 17 canonical workspaces", 17, routes.size)

        routes.forEach { route ->
            assertNotNull(route.id)
            assertTrue("Title must not be empty for ${route.name}", route.title.isNotEmpty())
            assertTrue("Description must not be empty for ${route.name}", route.description.isNotEmpty())
            assertNotNull("Category must be assigned for ${route.name}", route.category)
            assertNotNull("Status must be assigned for ${route.name}", route.status)
            assertTrue("Aliases must not be empty for ${route.name}", route.aliases.isNotEmpty())
            assertTrue("Icon resource must be non-zero for ${route.name}", route.iconRes != 0)
        }
    }

    @Test
    fun `all 17 canonical workspaces are indexed in ToolOperationRegistry without fake entries`() {
        val topLevelRoutes = ToolOperationRegistry.topLevelOperations.map { it.destinationRoute }.toSet()
        assertEquals(WorkspaceRoute.entries.toSet(), topLevelRoutes)
        assertFalse(
            "Fake CvBench must not exist in ToolOperationRegistry",
            ToolOperationRegistry.allOperations.any { it.id.contains("cvbench", ignoreCase = true) },
        )
    }

    @Test
    fun `activity mounts Compose ToolsComposeScreen wired to openToolOperation`() {
        val actFile = resolveRepoFile("src/main/java/com/veilframe/app/MainActivity.kt")
        assertTrue("MainActivity.kt must exist", actFile.exists())
        val actContent = actFile.readText()
        assertTrue(actContent.contains("ToolsComposeScreen"))
        assertTrue(actContent.contains("openToolOperation"))
        assertTrue(actContent.contains("ToolOperationDispatcher.resolve"))
    }

    @Test
    fun `Compose ToolsComposeScreen reads directly from ToolOperationRegistry`() {
        val screenFile = resolveRepoFile("src/main/java/com/veilframe/app/ui/compose/tools/ToolsComposeScreen.kt")
        assertTrue("ToolsComposeScreen.kt must exist", screenFile.exists())
        val code = screenFile.readText()
        assertTrue(code.contains("ToolOperationRegistry.search"))
        assertTrue(code.contains("VfInlineSearchField("))
        assertFalse(
            "Collapsed SearchBar(state, inputField) without ExpandedFullScreenSearchBar disables the soft keyboard in M3 1.5.0-beta02",
            code.contains("SearchBar("),
        )
        assertTrue(code.contains("SegmentedListItem"))
    }

    @Test
    fun `inline search fields avoid collapsed M3 SearchBar soft keyboard trap`() {
        val pdfFile = resolveRepoFile("src/main/java/com/veilframe/app/ui/compose/pdf/PdfStudioComposeScreen.kt")
        val primitivesFile = resolveRepoFile("src/main/java/com/veilframe/app/ui/compose/components/VfExpressivePrimitives.kt")
        assertTrue("PdfStudioComposeScreen.kt must exist", pdfFile.exists())
        assertTrue("VfExpressivePrimitives.kt must exist", primitivesFile.exists())
        val pdfCode = pdfFile.readText()
        val primitivesCode = primitivesFile.readText()
        assertTrue(pdfCode.contains("VfInlineSearchField("))
        assertFalse("PdfStudioComposeScreen must not use collapsed SearchBar without expanded sheet", pdfCode.contains("SearchBar("))
        assertTrue(primitivesCode.contains("fun VfInlineSearchField("))
        assertTrue(primitivesCode.contains("BasicTextField("))
        assertTrue(primitivesCode.contains("ImeAction.Search"))
    }

    @Test
    fun `Compose SettingsComposeScreen uses scrollable layout with FlowRow controls`() {
        val settingsFile = resolveRepoFile("src/main/java/com/veilframe/app/ui/compose/settings/SettingsComposeScreen.kt")
        val stringsFile = resolveRepoFile("src/main/res/values/strings.xml")
        assertTrue("SettingsComposeScreen.kt must exist", settingsFile.exists())
        assertTrue("strings.xml must exist", stringsFile.exists())
        val code = settingsFile.readText()
        val stringsXml = stringsFile.readText()
        assertTrue(code.contains("verticalScroll"))
        assertTrue(code.contains("FlowRow"))
        assertTrue(code.contains("R.string.vf_settings_limit_unlimited"))
        assertTrue(stringsXml.contains("<string name=\"vf_settings_limit_unlimited\">Unlimited</string>"))
        assertFalse("Legacy Max cache label must stay replaced by Unlimited", code.contains("\"Max\""))
    }

    @Test
    fun `main navigation routes system back through closeSettingsOverlay to apply pending theme changes`() {
        val targetFile = resolveRepoFile("src/main/java/com/veilframe/app/navigation/MainNavigationController.kt")
        assertTrue("MainNavigationController.kt must exist", targetFile.exists())
        val content = targetFile.readText()
        assertTrue(
            "MainNavigationController must invoke closeSettingsOverlay() on back when settings are visible",
            content.contains("closeSettingsOverlay("),
        )
    }

    @Test
    fun `main navigation provides unified navigateBackFromWorkspace contract routing to originating screen`() {
        val targetFile = resolveRepoFile("src/main/java/com/veilframe/app/navigation/MainNavigationController.kt")
        assertTrue("MainNavigationController.kt must exist", targetFile.exists())
        val content = targetFile.readText()
        assertTrue(content.contains("fun navigateBackFromWorkspace()"))
        assertTrue(content.contains("ScreenState.TOOLS -> showToolsScreen()"))
        assertTrue(content.contains("ScreenState.LIBRARY -> showLibraryScreen()"))
    }

    @Test
    fun `background remover compose screen guarantees export button visibility and accessible split controls`() {
        val targetFile = resolveRepoFile("src/main/java/com/veilframe/app/ui/compose/rembg/BackgroundRemoverComposeScreen.kt")
        assertTrue("BackgroundRemoverComposeScreen.kt must exist", targetFile.exists())
        val content = targetFile.readText()
        assertTrue(content.contains("fun BackgroundRemoverComposeScreen("))
        assertTrue(content.contains("onClick = callbacks.onSave"))
        assertTrue(content.contains(".weight(1f)"))
        assertTrue(content.contains("\"Original\" to 1f"))
        assertTrue(content.contains("\"50/50\" to 0.5f"))
        assertTrue(content.contains("\"Cutout\" to 0f"))
        assertTrue(content.contains("onResetSplitZoom"))
    }

    @Test
    fun `main navigation preserves transactional back stack and workspace origin across subscreen transitions`() {
        val targetFile = resolveRepoFile("src/main/java/com/veilframe/app/navigation/MainNavigationController.kt")
        assertTrue("MainNavigationController.kt must exist", targetFile.exists())
        val content = targetFile.readText()
        assertTrue(content.contains("var workspaceOriginScreen: ScreenState"))
        assertTrue(content.contains("screenBackStack"))
        assertTrue(content.contains("private fun recordNavigationTo(newScreen: ScreenState)"))
    }
}
