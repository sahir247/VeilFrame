package com.veilframe.app.pdf.operations

/** Raw saved settings; unsupported print settings never alter the full-sheet export. */
data class XlsxSavedPrintSettings(
    val setup: Map<String, String> = emptyMap(), val margins: Map<String, String> = emptyMap(),
    val fitToPage: Boolean = false, val gridLines: Boolean = false,
    val centerHorizontal: Boolean = false, val centerVertical: Boolean = false,
    val printHeadings: Boolean = false,
    val rowBreaks: List<String> = emptyList(), val colBreaks: List<String> = emptyList(),
    val area: String? = null, val ambiguousArea: Boolean = false, val unsupportedFeatures: Boolean = false,
    val titles: String? = null, val ambiguousTitles: Boolean = false,
    val hiddenRows: Set<Int> = emptySet(), val hiddenColumns: Set<Int> = emptySet(),
    val defaultRowsHidden: Boolean = false, val visibleRows: Set<Int> = emptySet(),
    val headerFooter: XlsxPrintHeaderFooter = XlsxPrintHeaderFooter()
)

internal object XlsxSavedPrintLayout {
    data class Plan(val width: Float, val height: Float, val left: Float, val top: Float,
        val bottom: Float, val contentWidth: Float, val contentHeight: Float, val scale: Float,
        val tiles: List<Pair<List<Int>, List<Int>>>,
        val headingLeft: Float = 0f, val headingTop: Float = 0f)

    data class Titles(val rows: IntRange? = null, val columns: IntRange? = null)

    fun titles(name: String, settings: XlsxSavedPrintSettings): Titles {
        require(!settings.ambiguousTitles) { "Duplicate print-title definitions" }
        val ref = settings.titles ?: return Titles()
        var rows: IntRange? = null
        var columns: IntRange? = null
        for (part in splitReferences(ref)) {
            val range = localReference(name, part).replace("$", "")
            when {
                range.matches(Regex("[1-9][0-9]{0,6}:[1-9][0-9]{0,6}")) -> {
                    require(rows == null) { "Multiple print-title row ranges" }
                    val (first,last) = range.split(':').map { it.toInt() }
                    require(first in 1..1048576 && last in first..1048576 && last-first < 512) { "Invalid or oversized print-title rows" }
                    rows = first-1..last-1
                }
                range.matches(Regex("[A-Za-z]{1,3}:[A-Za-z]{1,3}")) -> {
                    require(columns == null) { "Multiple print-title column ranges" }
                    val (first,last) = range.split(':').map { OpenXmlDocumentParser.colRefToIndex(it + "1") }
                    require(first in 0 until 16384 && last in first until 16384 && last-first < 512) { "Invalid or oversized print-title columns" }
                    columns = first..last
                }
                else -> throw IllegalArgumentException("Unsupported saved print-title reference")
            }
        }
        return Titles(rows,columns)
    }

    fun areas(name: String, settings: XlsxSavedPrintSettings, rows: List<List<String>>,
        merges: List<OpenXmlDocumentParser.CellRangeAddress>): List<OpenXmlDocumentParser.CellRangeAddress> {
        require(!settings.ambiguousArea) { "Duplicate saved print-area definitions are ambiguous" }
        val ref = settings.area
        if (ref == null) {
            val extent = SpreadsheetGeometry.inspect(rows, merges)
            require(extent.rows > 0 && extent.columns > 0) { "Empty print area" }
            return listOf(OpenXmlDocumentParser.CellRangeAddress(0, extent.rows - 1, 0, extent.columns - 1))
        }
        val ranges = splitReferences(ref).map { parseArea(name, it) }
        for ((index, range) in ranges.withIndex()) for (other in ranges.take(index)) {
            require(range.lastRow < other.firstRow || other.lastRow < range.firstRow ||
                range.lastCol < other.firstCol || other.lastCol < range.firstCol) {
                "Overlapping saved print areas are ambiguous"
            }
        }
        return ranges
    }

    private fun splitReferences(ref: String): List<String> {
        require(ref.length <= 16_384) { "Saved print definition exceeds budget" }
        val parts = mutableListOf<String>()
        var quoted = false
        var start = 0
        var i = 0
        while (i < ref.length) {
            when (ref[i]) {
                '\'' -> {
                    if (quoted && ref.getOrNull(i+1) == '\'') i++ else quoted = !quoted
                }
                ',' -> if (!quoted) {
                    parts.add(ref.substring(start,i).trim()); start = i+1
                    require(parts.size < 64) { "Too many saved print areas" }
                }
            }
            i++
        }
        require(!quoted) { "Malformed quoted print-area sheet name" }
        parts.add(ref.substring(start).trim())
        return parts
    }

    private fun localReference(name: String, ref: String): String {
        val separator = ref.lastIndexOf('!')
        require(separator > 0) { "Unsupported saved print area" }
        val owner = ref.substring(0, separator).let {
            if (it.startsWith("'") && it.endsWith("'")) it.substring(1,it.length-1).replace("''","'") else it
        }
        require(owner == name) { "Unsupported cross-sheet print area" }
        return ref.substring(separator + 1)
    }

    private fun parseArea(name: String, ref: String): OpenXmlDocumentParser.CellRangeAddress {
        val range = localReference(name, ref).replace("$","")
        require(range.matches(Regex("[A-Za-z]{1,3}[1-9][0-9]{0,6}(?::[A-Za-z]{1,3}[1-9][0-9]{0,6})?"))) {
            "Saved print areas must be rectangular cell ranges"
        }
        val parts = range.split(':')
        fun coord(value: String): Pair<Int,Int> {
            val col = OpenXmlDocumentParser.colRefToIndex(value)
            val row = value.dropWhile { it.isLetter() }.toInt()
            require(col in 0 until 16_384 && row in 1..1_048_576) { "Print area out of bounds" }
            return row-1 to col
        }
        val first = coord(parts.first()); val last = coord(parts.last())
        require(first.first <= last.first && first.second <= last.second) { "Reversed saved print area" }
        return OpenXmlDocumentParser.CellRangeAddress(first.first,last.first,first.second,last.second)
    }

    /** Source chart anchors are cell-boundary provenance, not exact EMU placement. */
    fun chartMayIntersectPrintArea(anchor: String?,
        area: OpenXmlDocumentParser.CellRangeAddress): Boolean {
        if (anchor == null) return true // unknown position: fail closed
        val ends = anchor.split(':')
        require(ends.size in 1..2) { "Invalid drawing chart source anchor" }
        // A one-cell anchor carries a separate EMU size, so it may reach far
        // beyond its starting cell. It is not safe to declare it out of range.
        if (ends.size == 1) return true
        fun parse(ref: String): Pair<Int,Int> {
            require(ref.matches(Regex("[A-Za-z]{1,3}[1-9][0-9]{0,6}"))) {
                "Invalid drawing chart cell marker"
            }
            val col = OpenXmlDocumentParser.colRefToIndex(ref)
            val row = ref.dropWhile { it.isLetter() }.toInt() - 1
            require(row in 0 until 1_048_576 && col in 0 until 16_384) {
                "Drawing chart marker exceeds worksheet bounds"
            }
            return row to col
        }
        val from = parse(ends.first()); val to = parse(ends.last())
        require(from.first <= to.first && from.second <= to.second) {
            "Reversed drawing chart source anchor"
        }
        // Conservatively include the far marker cell: OOXML offsets can extend
        // the shape into it, and no partial chart may be silently omitted.
        return from.first <= area.lastRow && to.first >= area.firstRow &&
            from.second <= area.lastCol && to.second >= area.firstCol
    }

    fun plan(layout: SheetLayout, area: OpenXmlDocumentParser.CellRangeAddress, settings: XlsxSavedPrintSettings,
        titles: Titles = Titles()): Plan {
        fun mm(v: Float) = v * 72f / 25.4f
        // ST_PositiveUniversalMeasure: numeric value followed by unit, not an
        // arbitrary locale/OS printer setting. Convert once into PDF points.
        fun customPaper(key: String): Float? {
            val raw = settings.setup[key] ?: return null
            val m = Regex("""([0-9]{1,5}(?:\.[0-9]{1,5})?)(mm|cm|in|pt|pc)""")
                .matchEntire(raw) ?: throw IllegalArgumentException("Malformed saved custom paper $key")
            val number = m.groupValues[1].toFloatOrNull()
            require(number != null && number.isFinite()) { "Invalid saved custom paper dimension" }
            val factor = when (m.groupValues[2]) {
                "mm" -> 72f / 25.4f
                "cm" -> 72f / 2.54f
                "in" -> 72f
                "pt" -> 1f
                "pc" -> 12f
                else -> error("Unreachable validated paper unit")
            }
            return (number * factor).also {
                require(it.isFinite() && it in 72f..14_400f) {
                    "Saved custom paper size outside bounded PDF geometry"
                }
            }
        }
        val customWidth = customPaper("paperWidth")
        val customHeight = customPaper("paperHeight")
        require((customWidth == null) == (customHeight == null)) {
            "Saved custom paper requires both physical dimensions"
        }
        val portrait = if (customWidth != null && customHeight != null)
            customWidth to customHeight else when (settings.setup["paperSize"] ?: "1") {
            "0", "1" -> 612f to 792f
            "3" -> 792f to 1224f
            "5" -> 612f to 1008f
            "8" -> mm(297f) to mm(420f)
            "9" -> mm(210f) to mm(297f)
            "11" -> mm(148f) to mm(210f)
            else -> throw IllegalArgumentException("Unsupported saved paper size; use full worksheet export")
        }
        val (width,height) = when (settings.setup["orientation"]) {
            null, "", "default", "portrait" -> portrait
            "landscape" -> portrait.second to portrait.first
            else -> throw IllegalArgumentException("Unsupported saved print orientation")
        }
        fun margin(key: String, default: Float): Float {
            val raw = settings.margins[key] ?: return default * 72f
            val n = raw.toFloatOrNull()
            require(n != null && n.isFinite() && n in 0f..20f) { "Invalid saved print margin" }
            return n * 72f
        }
        val left = margin("left",0.7f); val right = margin("right",0.7f)
        val top = margin("top",0.75f); val bottom = margin("bottom",0.75f)
        // Excel row/column headings occupy physical space outside the cells.
        // Reserve the gutter *before* calculating fit-to-page/pagination.
        val headingLeft = if (settings.printHeadings) 40f else 0f
        val headingTop = if (settings.printHeadings) 18f else 0f
        val w = width-left-right-headingLeft; val h = height-top-bottom-headingTop
        require(w > 0f && h > 0f) { "Saved margins/headings leave no printable area" }
        fun breaks(raw: List<String>, max: Int): Set<Int> = raw.map {
            val n = it.toIntOrNull()
            require(n != null && n in 1..max) { "Invalid manual print break" }; n
        }.toSet()
        val rb = if (settings.fitToPage) emptySet() else breaks(settings.rowBreaks,1_048_575)
        val cb = if (settings.fitToPage) emptySet() else breaks(settings.colBreaks,16_383)
        fun groups(range: IntRange, sizes: FloatArray, limit: Float, scale: Float, breaks: Set<Int>,
            titleRange: IntRange?, hidden: Set<Int>, defaultHidden: Boolean = false,
            visibleOverrides: Set<Int> = emptySet()): List<List<Int>>? {
            fun hiddenAt(index: Int): Boolean =
                index in hidden || (defaultHidden && index !in visibleOverrides)
            val prefix = titleRange?.filterNot(::hiddenAt).orEmpty()
            require(titleRange == null || (titleRange.first <= range.first && titleRange.last < sizes.size)) {
                "Print titles inside or after the body are unsupported; use full worksheet export"
            }
            val prefixSize = prefix.sumOf { sizes[it].toDouble() }.toFloat() * scale
            if (prefixSize > limit + 0.01f) return null
            val result = mutableListOf<List<Int>>()
            var active = mutableListOf<Int>()
            var used = prefixSize
            var pendingBreak = false
            for (i in range) {
                if (titleRange != null && i in titleRange) continue
                if (i in breaks) pendingBreak = true
                if (hiddenAt(i)) continue
                val size = sizes[i] * scale
                if (prefixSize + size > limit + 0.01f) return null
                if (active.isNotEmpty() && (pendingBreak || used + size > limit + 0.01f)) {
                    result.add(prefix + active); active = mutableListOf(); used = prefixSize
                    if (result.size >= SpreadsheetGeometry.MAX_PAGES) return null
                }
                active.add(i); used += size; pendingBreak = false
            }
            if (active.isNotEmpty() || (result.isEmpty() && prefix.isNotEmpty())) result.add(prefix + active)
            return result
        }
        fun target(key: String): Int {
            val raw = settings.setup[key] ?: return 1
            val n = raw.toIntOrNull()
            require(n != null && n in 0..SpreadsheetGeometry.MAX_PAGES) { "Invalid fit-to-page target" }
            return n
        }
        val fitW = if (settings.fitToPage) target("fitToWidth") else 0
        val fitH = if (settings.fitToPage) target("fitToHeight") else 0
        val requested = if (settings.fitToPage) 100 else {
            val raw = settings.setup["scale"] ?: "100"
            val n = raw.toIntOrNull()
            require(n != null && n in 10..400) { "Invalid saved print scaling" }; n
        }
        // With fit-to-page, choose the largest integer percentage satisfying the
        // requested page counts. Manual breaks are ignored in this mode.
        for (percent in requested downTo (if (settings.fitToPage) 10 else requested)) {
            val scale = percent / 100f
            val rs = groups(area.firstRow..area.lastRow,layout.rowHeights,h,scale,rb,titles.rows,settings.hiddenRows,
                settings.defaultRowsHidden,settings.visibleRows) ?: continue
            val cs = groups(area.firstCol..area.lastCol,layout.colWidths,w,scale,cb,titles.columns,settings.hiddenColumns) ?: continue
            require(rs.isNotEmpty() && cs.isNotEmpty()) { "Saved print area contains no visible cells; use full worksheet export" }
            if ((fitW > 0 && cs.size > fitW) || (fitH > 0 && rs.size > fitH)) continue
            if (rs.size.toLong()*cs.size > SpreadsheetGeometry.MAX_PAGES) continue
            val tiles = when (settings.setup["pageOrder"]) {
                "overThenDown" -> rs.flatMap { row -> cs.map { col -> row to col } }
                null, "", "downThenOver" -> cs.flatMap { col -> rs.map { row -> row to col } }
                else -> throw IllegalArgumentException("Unsupported saved print page order")
            }
            return Plan(width,height,left+headingLeft,top+headingTop,bottom,w,h,scale,tiles,
                headingLeft,headingTop)
        }
        throw IllegalArgumentException("Saved print geometry cannot fit without clipping; use full worksheet export")
    }
}
