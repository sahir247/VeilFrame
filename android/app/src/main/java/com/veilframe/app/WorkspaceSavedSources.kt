package com.veilframe.app

/** Bound only source identifiers; never truncate a list and silently restore a different batch. */
internal object WorkspaceSavedSources {
    private const val MAX_ITEMS = 128
    private const val MAX_IDENTIFIER = 2048
    private const val MAX_TOTAL_CHARS = 24_576

    fun acceptSingle(value: String): Boolean =
        value.isNotBlank() && value.length <= MAX_IDENTIFIER && value.none { it.isISOControl() }

    fun acceptList(values: List<String>): Boolean =
        values.size <= MAX_ITEMS && values.all(::acceptSingle) &&
            values.sumOf { it.length.toLong() } <= MAX_TOTAL_CHARS
}
