package com.veilframe.app.pdf

/** Move by position, including when the same file was picked more than once. */
internal fun <T> List<T>.movePdfItem(from: Int, to: Int): List<T> {
    if (from !in indices || to !in indices || from == to) return this
    return toMutableList().apply { add(to, removeAt(from)) }
}

internal enum class PdfPagePreset {
    ALL, ODD, EVEN, CLEAR;

    fun pages(count: Int): Set<Int> = when (this) {
        ALL -> (1..count).toSet()
        ODD -> (1..count step 2).toSet()
        EVEN -> (2..count step 2).toSet()
        CLEAR -> emptySet()
    }

    fun first(count: Int): List<Int> {
        val prefix = pages(count)
        return prefix.toList() + (1..count).filterNot { it in prefix }
    }
}
