package com.veilframe.app.navigation

/** Small, versioned saved-state payload; no Views, bitmaps, or document resources. */
internal data class NavigationHistory(
    val current: ScreenState,
    val previous: ScreenState,
    val origin: ScreenState,
    val stack: List<ScreenState>,
    val currentMode: String? = null,
    val stackModes: List<String?> = List(stack.size) { null }
) {
    fun isValid(): Boolean =
        stack.size <= MAX_DEPTH && stackModes.size == stack.size &&
            NavigationRouteEntry(current, currentMode).isValid() &&
            stack.zip(stackModes).all { (screen, mode) -> NavigationRouteEntry(screen, mode).isValid() } &&
            origin in setOf(ScreenState.HOME, ScreenState.TOOLS, ScreenState.LIBRARY, ScreenState.TOOL) &&
            stack.lastOrNull() != current &&
            stack.zipWithNext().none { (a, b) -> a == b }

    fun forRecreation(): NavigationHistory {
        fun normalize(screen: ScreenState): ScreenState = when (screen) {
            ScreenState.DOCUMENT_SCANNER_CAMERA, ScreenState.DOCUMENT_SCANNER_PAGES,
            ScreenState.DOCUMENT_SCANNER_EDITOR, ScreenState.DOCUMENT_SCANNER_EXPORT -> ScreenState.DOCUMENT_SCANNER_ENTRY
            else -> screen
        }
        val target = normalize(current)
        val normalized = mutableListOf<NavigationRouteEntry>()
        stack.zip(stackModes).forEach { (screen, mode) ->
            val destination = normalize(screen)
            if (normalized.lastOrNull()?.screen != destination)
                normalized.add(NavigationRouteEntry(destination, mode.takeIf { destination == screen }))
        }
        while (normalized.lastOrNull()?.screen == target) normalized.removeAt(normalized.lastIndex)
        return copy(current = target, previous = normalized.lastOrNull()?.screen ?: normalize(previous),
            stack = normalized.map { it.screen }, currentMode = currentMode.takeIf { target == current },
            stackModes = normalized.map { it.mode })
    }

    private fun token(screen: ScreenState, mode: String?): String = screen.name + "|" + mode.orEmpty()

    fun encode(): ArrayList<String> {
        if (!isValid()) return arrayListOf("invalid")
        if (currentMode == null && stackModes.all { it == null })
            return arrayListOf(LEGACY, current.name, previous.name, origin.name).apply { addAll(stack.map { it.name }) }
        return arrayListOf(VERSION, token(current, currentMode), previous.name, origin.name).apply {
            addAll(stack.zip(stackModes).map { (screen, mode) -> token(screen, mode) })
        }
    }

    companion object {
        private const val LEGACY = "1"
        private const val VERSION = "2"
        internal const val MAX_DEPTH = 128
        private fun screen(name: String) = ScreenState.entries.firstOrNull { it.name == name }

        private fun entry(token: String, withMode: Boolean): NavigationRouteEntry? {
            if (token.length > 128) return null
            if (!withMode) return screen(token)?.let { NavigationRouteEntry(it) }
            val pieces = token.split('|')
            if (pieces.size != 2) return null
            val screen = screen(pieces[0]) ?: return null
            return NavigationRouteEntry(screen, pieces[1].ifEmpty { null }).takeIf { it.isValid() }
        }

        fun decode(values: List<String>?): NavigationHistory? {
            if (values == null || values.size !in 4..(MAX_DEPTH + 4) || values[0] !in setOf(LEGACY, VERSION)) return null
            val withMode = values[0] == VERSION
            val current = entry(values[1], withMode) ?: return null
            val previous = screen(values[2]) ?: return null
            val origin = screen(values[3]) ?: return null
            val stack = values.drop(4).map { entry(it, withMode) ?: return null }
            return NavigationHistory(current.screen, previous, origin, stack.map { it.screen },
                current.mode, stack.map { it.mode }).takeIf { it.isValid() }
        }
    }
}
