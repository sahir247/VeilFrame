package com.veilframe.app.pdf

/** Bounded, lightweight draft; no rendered pages, passwords or export results. */
internal data class PdfPageDraft(
    val count: Int,
    val pages: List<Int>,
    val option: String = "",
    val rangeText: String = "",
    val sourceHashes: List<String> = emptyList()
) {
    /** Only known non-secret operation parameters are accepted. */
    fun hasValidOptions(mode: String): Boolean = when (mode) {
        "SPLIT" -> option in setOf("", "ALL", "SELECTED", "RANGES") && rangeText.length <= 4096
        "ROTATE" -> option in setOf("", "90", "180", "270") && rangeText.isEmpty()
        "REORDER" -> option in setOf("", "DRAG", "MANUAL") && rangeText.isEmpty()
        "DELETE" -> option.isEmpty() && rangeText.isEmpty()
        "MERGE" -> option in setOf("PAGES", "FILES") && rangeText.isEmpty()
        else -> false
    }

    /** A persisted URI and equal page count alone do not identify source bytes. */
    fun matchesSources(actual: List<String>): Boolean =
        sourceHashes.size in 1..64 && sourceHashes.size == actual.size &&
            sourceHashes.all { it.length == 64 && it.all { ch -> ch in '0'..'9' || ch in 'a'..'f' } } &&
            sourceHashes == actual

    fun matches(actualCount: Int, permutation: Boolean): Boolean =
        count in 1..10_000 && count == actualCount &&
            pages.size <= count && pages.all { it in 1..count } &&
            pages.toSet().size == pages.size && (!permutation || pages.size == count)
}
