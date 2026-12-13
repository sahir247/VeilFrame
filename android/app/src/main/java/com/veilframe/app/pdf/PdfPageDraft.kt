package com.veilframe.app.pdf

/** Bounded, lightweight draft; no rendered pages, passwords or export results. */
internal data class PdfPageDraft(val count: Int, val pages: List<Int>) {
    fun matches(actualCount: Int, permutation: Boolean): Boolean =
        count in 1..10_000 && count == actualCount &&
            pages.size <= count && pages.all { it in 1..count } &&
            pages.toSet().size == pages.size && (!permutation || pages.size == count)
}
