package com.veilframe.app.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM tests for [BackActionResolver] verifying exact action resolution parity between
 * predictive gesture preview start and committed back navigation.
 */
class BackActionResolverTest {

    private fun baseInput(
        currentScreen: ScreenState = ScreenState.HOME,
        hasBackStack: Boolean = false,
        peekBackStack: ScreenState? = null,
        workspaceOriginScreen: ScreenState = ScreenState.HOME
    ) = BackResolutionInput(
        currentScreen = currentScreen,
        isModalConsumingBack = false,
        isSettingsOpen = false,
        isHandlingWorkStatePrompt = false,
        isInnerToolHandlingBack = false,
        innerToolPreviewView = null,
        isMarkdownSearchActive = false,
        isMarkdownModified = false,
        isToolWorkConfirmationRequired = false,
        hasBackStack = hasBackStack,
        peekBackStack = peekBackStack,
        workspaceOriginScreen = workspaceOriginScreen
    )

    @Test
    fun `nested PDF flow resolves exact destination at every stack depth`() {
        // Compress/Watermark PDF -> PDF Studio
        val fromWatermark = BackActionResolver.resolve(
            baseInput(
                currentScreen = ScreenState.PDF_WATERMARK,
                hasBackStack = true,
                peekBackStack = ScreenState.PDF_STUDIO,
                workspaceOriginScreen = ScreenState.TOOLS
            )
        )
        assertEquals(BackAction.WorkspacePop(ScreenState.PDF_STUDIO), fromWatermark)

        // PDF Studio -> Tools
        val fromStudio = BackActionResolver.resolve(
            baseInput(
                currentScreen = ScreenState.PDF_STUDIO,
                hasBackStack = true,
                peekBackStack = ScreenState.TOOLS,
                workspaceOriginScreen = ScreenState.TOOLS
            )
        )
        assertEquals(BackAction.WorkspacePop(ScreenState.TOOLS), fromStudio)

        // Tools -> Home (root-tab policy)
        val fromTools = BackActionResolver.resolve(
            baseInput(
                currentScreen = ScreenState.TOOLS,
                hasBackStack = false,
                peekBackStack = null,
                workspaceOriginScreen = ScreenState.TOOLS
            )
        )
        assertEquals(BackAction.WorkspacePop(ScreenState.HOME), fromTools)

        // Home -> SystemBack (relinquishes callback to OS)
        val fromHome = BackActionResolver.resolve(
            baseInput(
                currentScreen = ScreenState.HOME,
                hasBackStack = false,
                peekBackStack = null,
                workspaceOriginScreen = ScreenState.HOME
            )
        )
        assertEquals(BackAction.SystemBack, fromHome)
    }

    @Test
    fun `empty or self-referencing tool history falls back to Home`() {
        assertEquals(BackAction.WorkspacePop(ScreenState.HOME), BackActionResolver.resolve(
            baseInput(currentScreen = ScreenState.TOOL, workspaceOriginScreen = ScreenState.TOOL)))
        assertEquals(ScreenState.HOME, BackActionResolver.resolveDestinationForPop(
            ScreenState.TOOL, true, ScreenState.TOOL, ScreenState.TOOL))
    }

    @Test
    fun `settings overlay takes priority over workspace pop and inner tool`() {
        val action = BackActionResolver.resolve(
            baseInput(
                currentScreen = ScreenState.PDF_STUDIO,
                hasBackStack = true,
                peekBackStack = ScreenState.TOOLS
            ).copy(
                isSettingsOpen = true,
                isInnerToolHandlingBack = true,
                isToolWorkConfirmationRequired = true
            )
        )
        assertEquals(BackAction.CloseSettings, action)
    }

    @Test
    fun `inner tool consumes back before workspace pop or confirmation`() {
        val action = BackActionResolver.resolve(
            baseInput(
                currentScreen = ScreenState.BACKGROUND_REMOVER,
                hasBackStack = true,
                peekBackStack = ScreenState.TOOLS
            ).copy(isInnerToolHandlingBack = true)
        )
        assertTrue(action is BackAction.CloseInnerTool)
        assertEquals(ScreenState.BACKGROUND_REMOVER, (action as BackAction.CloseInnerTool).screen)
    }

    @Test
    fun `markdown search resolves NavigateMarkdownHistory and dirty markdown requests confirmation`() {
        val searchAction = BackActionResolver.resolve(
            baseInput(
                currentScreen = ScreenState.MARKDOWN_VIEWER,
                hasBackStack = true,
                peekBackStack = ScreenState.TOOLS
            ).copy(isMarkdownSearchActive = true)
        )
        assertEquals(BackAction.NavigateMarkdownHistory, searchAction)

        val dirtyAction = BackActionResolver.resolve(
            baseInput(
                currentScreen = ScreenState.MARKDOWN_VIEWER,
                hasBackStack = true,
                peekBackStack = ScreenState.TOOLS
            ).copy(isMarkdownModified = true)
        )
        assertEquals(BackAction.RequestExitConfirmation(ScreenState.MARKDOWN_VIEWER), dirtyAction)
    }

    @Test
    fun `unsaved or processing workspace resolves RequestExitConfirmation instead of WorkspacePop`() {
        val action = BackActionResolver.resolve(
            baseInput(
                currentScreen = ScreenState.MOTION_LAB,
                hasBackStack = true,
                peekBackStack = ScreenState.TOOLS
            ).copy(isToolWorkConfirmationRequired = true)
        )
        assertEquals(BackAction.RequestExitConfirmation(ScreenState.MOTION_LAB), action)
    }
}
