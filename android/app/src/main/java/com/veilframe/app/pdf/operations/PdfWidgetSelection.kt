package com.veilframe.app.pdf.operations

/** Resolve choice selection by saved value, using /I only to disambiguate matching options. */
internal object PdfWidgetSelection {
    fun combStart(capacity: Int, count: Int, quadding: Int): Int {
        require(capacity >= 0 && count in 0..capacity && quadding in 0..2)
        val unused = capacity - count
        return when (quadding) {
            1 -> unused / 2
            2 -> unused
            else -> 0
        }
    }

    private fun validate(exports: List<String>, displays: List<String>, indices: List<Int>) {
        require(exports.size == displays.size && exports.size <= 512) { "invalid choice options" }
        require(indices.all { it in exports.indices } && indices.zipWithNext().all { (a, b) -> a < b }) {
            "invalid choice indices"
        }
    }

    private fun matching(exports: List<String>, displays: List<String>, value: String): List<Int> =
        exports.indices.filter { exports[it] == value }.ifEmpty {
            displays.indices.filter { displays[it] == value }
        }

    fun selectedIndices(exports: List<String>, displays: List<String>, values: List<String>,
                        indices: List<Int>): Set<Int> {
        validate(exports, displays, indices)
        require(values.size <= exports.size) { "invalid choice value count" }
        if (values.isEmpty()) return emptySet()
        // If saved indices describe exactly the value multiset, preserve their identity,
        // particularly where different option labels share the same export value.
        if (indices.size == values.size &&
            indices.map { exports[it] }.sorted() == values.sorted()) return indices.toSet()

        val resolved = linkedSetOf<Int>()
        for (value in values) {
            val candidates = matching(exports, displays, value)
            require(candidates.size == 1 && resolved.add(candidates.single())) {
                "missing or ambiguous choice value"
            }
        }
        return resolved
    }

    fun comboDisplay(exports: List<String>, displays: List<String>, value: String?,
                     indices: List<Int>, editable: Boolean): String {
        validate(exports, displays, indices)
        if (value == null) return ""
        val candidates = matching(exports, displays, value)
        if (candidates.isEmpty() && editable) return value
        if (candidates.isEmpty() && value.isEmpty()) return ""
        val selected = selectedIndices(exports, displays, listOf(value), indices)
        return displays[selected.single()]
    }
}
