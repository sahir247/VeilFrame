package com.veilframe.app.navigation

/** Small, versioned saved-state payload; no Views, bitmaps, or document resources. */
internal data class NavigationHistory(
    val current: ScreenState,
    val previous: ScreenState,
    val origin: ScreenState,
    val stack: List<ScreenState>
) {
    fun isValid(): Boolean =
        stack.size <= MAX_DEPTH &&
            origin in setOf(ScreenState.HOME, ScreenState.TOOLS, ScreenState.LIBRARY, ScreenState.TOOL) &&
            stack.lastOrNull() != current &&
            stack.zipWithNext().none { (a, b) -> a == b }

    fun encode(): ArrayList<String> = arrayListOf(VERSION, current.name, previous.name, origin.name).apply {
        if (isValid()) addAll(stack.map { it.name })
        else add("invalid")
    }

    companion object {
        private const val VERSION = "1"
        private const val MAX_DEPTH = 128

        fun decode(values: List<String>?): NavigationHistory? {
            if (values == null || values.size !in 4..(MAX_DEPTH + 4) || values[0] != VERSION) return null
            val screens = values.drop(1).map { name ->
                ScreenState.entries.firstOrNull { it.name == name } ?: return null
            }
            return NavigationHistory(screens[0], screens[1], screens[2], screens.drop(3)).takeIf { it.isValid() }
        }
    }
}
