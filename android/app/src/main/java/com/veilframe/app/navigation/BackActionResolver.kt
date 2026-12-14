package com.veilframe.app.navigation

import android.view.View

/**
 * Unified back-action policy shared by predictive gesture start, predictive gesture commit,
 * and programmatic back button / toolbar navigation.
 */
sealed interface BackAction {
    data class WorkspacePop(val destination: ScreenState) : BackAction
    data object CloseSettings : BackAction
    data class CloseInnerTool(val screen: ScreenState, val previewView: View? = null) : BackAction
    data object NavigateMarkdownHistory : BackAction
    data class RequestExitConfirmation(val screen: ScreenState) : BackAction
    data object SystemBack : BackAction
}

/**
 * Immutable input snapshot describing the current navigation state without mutating UI views
 * or dismissing active work.
 */
data class BackResolutionInput(
    val currentScreen: ScreenState,
    val isModalConsumingBack: Boolean = false,
    val isSettingsOpen: Boolean,
    val isHandlingWorkStatePrompt: Boolean,
    val isInnerToolHandlingBack: Boolean,
    val innerToolPreviewView: View? = null,
    val isMarkdownSearchActive: Boolean,
    val isMarkdownModified: Boolean,
    val isToolWorkConfirmationRequired: Boolean,
    val hasBackStack: Boolean,
    val peekBackStack: ScreenState?,
    val workspaceOriginScreen: ScreenState
)

/**
 * Single authoritative resolver ensuring gesture preview always predicts the exact back action
 * that commit will execute.
 */
object BackActionResolver {

    fun isRootDestination(screen: ScreenState): Boolean =
        screen == ScreenState.HOME ||
            screen == ScreenState.TOOLS ||
            screen == ScreenState.LIBRARY

    fun resolveDestinationForPop(
        currentScreen: ScreenState,
        hasBackStack: Boolean,
        peekBackStack: ScreenState?,
        workspaceOriginScreen: ScreenState
    ): ScreenState = when {
        currentScreen == ScreenState.TOOLS || currentScreen == ScreenState.LIBRARY -> ScreenState.HOME
        hasBackStack && peekBackStack != null && peekBackStack != currentScreen -> peekBackStack
        workspaceOriginScreen != currentScreen -> workspaceOriginScreen
        else -> ScreenState.HOME
    }

    fun resolve(input: BackResolutionInput): BackAction = when {
        input.isSettingsOpen -> BackAction.CloseSettings
        input.isModalConsumingBack || input.isHandlingWorkStatePrompt ->
            BackAction.RequestExitConfirmation(input.currentScreen)
        input.isInnerToolHandlingBack ->
            BackAction.CloseInnerTool(input.currentScreen, input.innerToolPreviewView)
        input.currentScreen == ScreenState.MARKDOWN_VIEWER && input.isMarkdownSearchActive ->
            BackAction.NavigateMarkdownHistory
        input.currentScreen == ScreenState.MARKDOWN_VIEWER && input.isMarkdownModified ->
            BackAction.RequestExitConfirmation(ScreenState.MARKDOWN_VIEWER)
        !isRootDestination(input.currentScreen) && input.isToolWorkConfirmationRequired ->
            BackAction.RequestExitConfirmation(input.currentScreen)
        input.currentScreen != ScreenState.HOME -> {
            val destination = resolveDestinationForPop(
                currentScreen = input.currentScreen,
                hasBackStack = input.hasBackStack,
                peekBackStack = input.peekBackStack,
                workspaceOriginScreen = input.workspaceOriginScreen
            )
            BackAction.WorkspacePop(destination)
        }
        else -> BackAction.SystemBack
    }
}
