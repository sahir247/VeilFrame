package com.veilframe.app.pdf

/** Bounded, lightweight draft; no rendered pages, passwords or export results. */
internal data class PdfPageDraft(
    val count: Int,
    val pages: List<Int>,
    val option: String = "",
    val rangeText: String = ""
) {
    /** Only known non-secret operation parameters are accepted. */
    fun hasValidOptions(mode: String): Boolean = when (mode) {
        "SPLIT" -> option in setOf("", "ALL", "SELECTED", "RANGES") && rangeText.length <= 4096
        "ROTATE" -> option in setOf("", "90", "180", "270") && rangeText.isEmpty()
        "REORDER" -> option in setOf("", "DRAG", "MANUAL") && rangeText.isEmpty()
        "DELETE" -> option.isEmpty() && rangeText.isEmpty()
        else -> false
    }

    fun matches(actualCount: Int, permutation: Boolean): Boolean =
        count in 1..10_000 && count == actualCount &&
            pages.size <= count && pages.all { it in 1..count } &&
            pages.toSet().size == pages.size && (!permutation || pages.size == count)
}
