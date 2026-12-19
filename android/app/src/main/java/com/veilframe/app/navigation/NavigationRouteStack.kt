package com.veilframe.app.navigation

import android.app.Activity
import com.veilframe.app.MainActivity
import com.veilframe.app.pdf.PdfQuickToolController
import com.veilframe.app.tools.ToolMode
import java.util.ArrayDeque

/** Only bounded, non-secret route-mode arguments, not mutable editor objects. */
internal data class NavigationRouteEntry(val screen: ScreenState, val mode: String? = null) {
    fun isValid(): Boolean = mode == null || when (screen) {
        ScreenState.TOOL -> ToolMode.entries.any { it.name == mode }
        ScreenState.PDF_QUICK_TOOL -> PdfQuickToolController.QuickMode.entries.any { it.name == mode }
        else -> false
    }

    fun restoreMode(activity: Activity) {
        val host = activity as? MainActivity ?: return
        when (screen) {
            ScreenState.TOOL -> mode?.let { name ->
                val tool = ToolMode.entries.firstOrNull { it.name == name } ?: return@let
                host.toolSessionManager.configureToolUI(tool)
                host.toolSessionManager.restoreToolState(host.toolSessionManager.currentState)
            }
            ScreenState.PDF_QUICK_TOOL -> mode?.let { name ->
                val quick = PdfQuickToolController.QuickMode.entries.firstOrNull { it.name == name } ?: return@let
                host.workspaceHost.getOrInflatePdfQuickTool()
                val controller = host.pdfSuiteCoordinator.quickToolController
                if (controller.currentMode != quick) controller.setMode(quick)
            }
            else -> Unit
        }
    }

    companion object {
        fun capture(activity: Activity, screen: ScreenState): NavigationRouteEntry {
            val host = activity as? MainActivity
            val mode = if (host == null) null else when (screen) {
                ScreenState.TOOL -> host.toolSessionManager.currentToolMode.name
                ScreenState.PDF_QUICK_TOOL -> if (host.pdfSuiteCoordinator.isQuickToolControllerInitialized)
                    host.pdfSuiteCoordinator.quickToolController.currentMode.name else null
                else -> null
            }
            return NavigationRouteEntry(screen, mode)
        }
    }
}

/** Captures the outgoing mode before later route configuration can overwrite it. */
internal class NavigationRouteStack {
    private val entries = ArrayDeque<NavigationRouteEntry>()
    private var current = NavigationRouteEntry(ScreenState.HOME)

    fun captureCurrent(activity: Activity, screen: ScreenState) {
        current = NavigationRouteEntry.capture(activity, screen)
    }

    fun addLast(screen: ScreenState) {
        val entry = current.takeIf { it.screen == screen } ?: NavigationRouteEntry(screen)
        if (entries.peekLast()?.screen == screen) entries.removeLast()
        entries.addLast(entry)
        // Preserve the original anchor and the newest routes within the saved-state budget.
        if (entries.size > NavigationHistory.MAX_DEPTH) {
            val anchor = entries.removeFirst()
            entries.removeFirst()
            if (entries.peekFirst()?.screen != anchor.screen) entries.addFirst(anchor)
        }
    }

    fun isNotEmpty() = entries.isNotEmpty()
    fun removeLast(): NavigationRouteEntry = entries.removeLast()
    fun peekLast(): ScreenState? = entries.peekLast()?.screen
    fun toList(): List<ScreenState> = entries.map { it.screen }
    fun clear() { entries.clear() }
    fun history(screen: ScreenState, previous: ScreenState, origin: ScreenState): NavigationHistory =
        NavigationHistory(screen, previous, origin, toList(),
            current.takeIf { it.screen == screen }?.mode, entries.map { it.mode })

    fun install(history: NavigationHistory) {
        entries.clear()
        history.stack.zip(history.stackModes).forEach { (screen, mode) ->
            entries.addLast(NavigationRouteEntry(screen, mode))
        }
        current = NavigationRouteEntry(history.current, history.currentMode)
    }
}
