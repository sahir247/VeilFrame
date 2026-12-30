package com.veilframe.app.pdf.operations

import androidx.annotation.StringRes
import com.veilframe.app.R
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Entry presets shared between PDF Studio cards and the unified Extract Text & OCR workspace.
 */
enum class DocumentExportPreset(
    val title: String,
    val subtitle: String,
    val defaultActionLabel: String,
    @param:StringRes val titleRes: Int,
    @param:StringRes val subtitleRes: Int,
    @param:StringRes val defaultActionLabelRes: Int,
) {
    TEXT_AND_OCR(
        title = "Extract Text & OCR",
        subtitle = "PDF & images -> TXT, Word, Excel, searchable PDF",
        defaultActionLabel = "Extract Text & Tables (OCR)",
        titleRes = R.string.vf_doc_preset_text_title,
        subtitleRes = R.string.vf_doc_preset_text_sub,
        defaultActionLabelRes = R.string.vf_doc_preset_text_cta,
    ),
    WORD(
        title = "PDF / Image to Word",
        subtitle = "Editable DOCX with headings, paragraphs & tables",
        defaultActionLabel = "Scan & Build Word (.docx)",
        titleRes = R.string.vf_doc_preset_word_title,
        subtitleRes = R.string.vf_doc_preset_word_sub,
        defaultActionLabelRes = R.string.vf_doc_preset_word_cta,
    ),
    EXCEL(
        title = "PDF / Image to Excel",
        subtitle = "XLSX workbook with detected table sheets & text",
        defaultActionLabel = "Scan & Build Excel (.xlsx)",
        titleRes = R.string.vf_doc_preset_excel_title,
        subtitleRes = R.string.vf_doc_preset_excel_sub,
        defaultActionLabelRes = R.string.vf_doc_preset_excel_cta,
    ),
    SEARCHABLE_PDF(
        title = "Image to Searchable PDF",
        subtitle = "Multi-image or scanned PDF with OCR layer & table bookmarks",
        defaultActionLabel = "Scan & Build Searchable PDF",
        titleRes = R.string.vf_doc_preset_searchable_title,
        subtitleRes = R.string.vf_doc_preset_searchable_sub,
        defaultActionLabelRes = R.string.vf_doc_preset_searchable_cta,
    ),
}

enum class StructuredBlockKind {
    HEADING,
    SUBHEADING,
    PARAGRAPH,
    LIST_ITEM,
}

enum class StructuredSourceKind {
    NATIVE_PDF_TEXT,
    OCR_PDF_PAGE,
    OCR_IMAGE,
}

/**
 * Reading-direction vector for one detected text line (typically ML Kit `cornerPoints[0] -> [1]`).
 */
data class StructuredLineSample(
    val text: String,
    val p0x: Float,
    val p0y: Float,
    val p1x: Float,
    val p1y: Float,
)

data class StructuredBlock(
    val kind: StructuredBlockKind,
    val text: String,
    val bbox: OcrBoundingBox? = null,
)

data class StructuredTableCellSpan(
    val row: Int,
    val col: Int,
    val rowSpan: Int = 1,
    val colSpan: Int = 1,
)

data class StructuredTable(
    val rows: List<List<String>>,
    val hasHeaderRow: Boolean = true,
    val bbox: OcrBoundingBox? = null,
    val detectionMethod: String,
    val pageNumber: Int,
    val spans: List<StructuredTableCellSpan> = emptyList(),
) {
    val rowCount: Int get() = rows.size
    val columnCount: Int get() = rows.maxOfOrNull { it.size } ?: 0
    val nonEmptyCellCount: Int get() = rows.sumOf { row -> row.count { it.isNotBlank() } }
}

data class StructuredPage(
    val pageNumber: Int,
    val widthPx: Int,
    val heightPx: Int,
    val rotationAppliedDegrees: Int = 0,
    val deskewAppliedDegrees: Float = 0f,
    val sourceKind: StructuredSourceKind,
    val blocks: List<StructuredBlock>,
    val tables: List<StructuredTable>,
    val rawText: String,
    val ocrWords: List<OcrWord> = emptyList(),
    val confidence: Float? = null,
    val warnings: List<String> = emptyList(),
    val structuredWarnings: List<com.veilframe.app.ocr.OcrWarning> = emptyList(),
    val regions: List<com.veilframe.app.ocr.OcrRegionRecord> = emptyList(),
    val routerObservations: List<com.veilframe.app.ocr.packs.OcrRouterLineObservation> = emptyList(),
    val preserveLayoutOrder: Boolean = false,
    val horizontalRuleCount: Int = 0,
    val verticalRuleCount: Int = 0,
)

data class StructuredDocument(
    val sourceTitle: String,
    val pages: List<StructuredPage>,
    val sourceIsImages: Boolean,
    val residualPiiGuaranteedAbsent: Boolean = false,
    val warnings: List<String> = emptyList(),
    val structuredWarnings: List<com.veilframe.app.ocr.OcrWarning> = emptyList(),
) {
    /** All structured warnings across document + pages without dropping non-"Low OCR" entries. */
    val allStructuredWarnings: List<com.veilframe.app.ocr.OcrWarning>
        get() = structuredWarnings + pages.flatMap { it.structuredWarnings }

    val missingPackIds: Set<com.veilframe.app.ocr.packs.OcrPackId>
        get() = allStructuredWarnings.mapNotNull { it.requiredPackId }.toSet()
    val allTables: List<StructuredTable>
        get() = pages.flatMap { it.tables }

    val fullText: String
        get() = buildString {
            for (page in pages) {
                val pageText = page.rawText.trim()
                if (pageText.isEmpty() && page.tables.isEmpty()) continue
                if (isNotEmpty()) append("\n\n--- Page ${page.pageNumber} ---\n\n")
                if (pageText.isNotEmpty()) {
                    append(pageText)
                } else {
                    append(page.tables.joinToString("\n\n") { t ->
                        t.rows.joinToString("\n") { r -> r.joinToString(" | ") }
                    })
                }
            }
        }

    /** Counts actual recognized/extracted words, excluding table `|` formatting separators. */
    val wordCount: Int
        get() = pages.sumOf { page ->
            when {
                page.ocrWords.isNotEmpty() -> page.ocrWords.count { it.text.isNotBlank() }
                page.rawText.isNotBlank() -> page.rawText.split(Regex("\\s+")).count { it.isNotBlank() && it != "|" }
                else -> page.tables.sumOf { t ->
                    t.rows.sumOf { r -> r.sumOf { c -> c.split(Regex("\\s+")).count { it.isNotBlank() } } }
                }
            }
        }

    val charCount: Int get() = fullText.length

    fun buildTablePreview(maxTables: Int = 2, maxRowsPerTable: Int = 6): String {
        if (allTables.isEmpty()) return ""
        val sb = StringBuilder()
        allTables.take(maxTables).forEachIndexed { idx, table ->
            if (idx > 0) sb.append("\n\n")
            sb.append("Page ${table.pageNumber} - Table ${idx + 1} (${table.rowCount}x${table.columnCount}, ${table.detectionMethod})\n")
            table.rows.take(maxRowsPerTable).forEach { row ->
                sb.append(row.joinToString(" | ") { cell ->
                    cell.replace("\n", " ").trim().take(28)
                })
                sb.append('\n')
            }
            if (table.rowCount > maxRowsPerTable) {
                sb.append("... (${table.rowCount - maxRowsPerTable} more row(s))\n")
            }
        }
        return sb.toString().trimEnd()
    }
}

/**
 * Pure-Kotlin layout, orientation, borderless table, sheet naming, and numeric cell utilities.
 * Zero Android dependencies so every invariant is JVM unit-testable.
 */
object StructuredDocumentLayout {
    private val ILLEGAL_SHEET_CHARS = Regex("[\\\\/?*\\[\\]:]")
    private val PLAIN_NUMBER_REGEX = Regex("^[+-]?(?:0|[1-9]\\d*)(?:\\.\\d+)?$")
    private val RANGE_REGEX = Regex("^(\\d+)(?:\\s*-\\s*(\\d+))?$")

    /**
     * Parses a user-entered 1-indexed page range (blank / "all" -> full document; "1" -> 0..0; "2-5" -> 1..4).
     * Returns 0-indexed [IntRange] on success or a descriptive failure message.
     */
    fun parsePageRange(input: String, totalPages: Int): Result<IntRange> {
        if (totalPages <= 0) return Result.failure(IllegalArgumentException("Document has no pages"))
        val trimmed = input.trim()
        if (trimmed.isEmpty() || trimmed.equals("all", ignoreCase = true)) {
            return Result.success(0 until totalPages)
        }
        val match = RANGE_REGEX.matchEntire(trimmed)
            ?: return Result.failure(
                IllegalArgumentException("Use a page number (e.g. 1), range (e.g. 1-5), or leave blank for all pages")
            )
        val start = match.groupValues[1].toIntOrNull()
            ?: return Result.failure(IllegalArgumentException("Invalid start page"))
        val end = match.groupValues[2].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: start
        if (start < 1 || end < start || end > totalPages) {
            return Result.failure(
                IllegalArgumentException("Page range must be within 1..$totalPages")
            )
        }
        return Result.success((start - 1)..(end - 1))
    }

    /**
     * Computes clockwise degrees (0, 90, 180, or 270) to apply via `Matrix.postRotate`
     * so sideways or upside-down text lines become upright in screen coordinates (+Y down).
     */
    fun detectDominantQuadrantCorrection(lines: List<StructuredLineSample>): Int {
        val weights = DoubleArray(4) // 0: upright (0), 1: +90 down (fix 270), 2: 180 (fix 180), 3: -90 up (fix 90)
        val counts = IntArray(4)
        var longestLineLen = IntArray(4)
        var totalWeight = 0.0

        for (line in lines) {
            val len = line.text.trim().length
            if (len < 3) continue
            val dx = line.p1x - line.p0x
            val dy = line.p1y - line.p0y
            val mag = hypot(dx.toDouble(), dy.toDouble())
            if (mag < 8.0) continue
            val deg = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble()))
            val bucket = when {
                deg > 45.0 && deg <= 135.0 -> 1   // text flows downward -> rotate 270 CW (-90)
                deg > 135.0 || deg <= -135.0 -> 2 // text upside down -> rotate 180 CW
                deg > -135.0 && deg <= -45.0 -> 3 // text flows upward -> rotate 90 CW
                else -> 0
            }
            val weight = len.toDouble()
            weights[bucket] += weight
            counts[bucket]++
            if (len > longestLineLen[bucket]) longestLineLen[bucket] = len
            totalWeight += weight
        }

        if (totalWeight <= 0.0) return 0
        val bestBucket = (0..3).maxByOrNull { weights[it] } ?: 0
        if (bestBucket == 0) return 0
        val share = weights[bestBucket] / totalWeight
        val strongEnough = share >= 0.55 && (counts[bestBucket] >= 2 || longestLineLen[bestBucket] >= 12)
        if (!strongEnough) return 0
        return when (bestBucket) {
            1 -> 270
            2 -> 180
            3 -> 90
            else -> 0
        }
    }

    /**
     * Groups non-table words into headings, subheadings, list items, and paragraphs.
     */
    fun buildStructuredBlocksFromWords(
        words: List<OcrWord>,
        excludedBoxes: List<OcrBoundingBox> = emptyList(),
    ): List<StructuredBlock> {
        val filtered = words.filter { w ->
            val t = w.text.trim()
            if (t.isEmpty()) return@filter false
            val b = w.boundingBox ?: return@filter excludedBoxes.isEmpty()
            val cx = (b.left + b.right) * 0.5f
            val cy = (b.top + b.bottom) * 0.5f
            excludedBoxes.none { ex -> cx >= ex.left - 3 && cx <= ex.right + 3 && cy >= ex.top - 3 && cy <= ex.bottom + 3 }
        }
        if (filtered.isEmpty()) return emptyList()

        val withBox = filtered.filter { it.boundingBox != null }
        if (withBox.isEmpty()) {
            return listOf(StructuredBlock(StructuredBlockKind.PARAGRAPH, filtered.joinToString(" ") { it.text.trim() }))
        }

        val lines = groupWordsIntoLines(withBox)
        val lineHeights = lines.map { line ->
            (line.maxOf { it.boundingBox!!.bottom } - line.minOf { it.boundingBox!!.top }).coerceAtLeast(1)
        }.sorted()
        val medianHeight = lineHeights[lineHeights.size / 2].toFloat().coerceAtLeast(8f)

        val blocks = mutableListOf<StructuredBlock>()
        for (line in lines) {
            val text = line.joinToString(" ") { it.text.trim() }.trim()
            if (text.isEmpty()) continue
            val top = line.minOf { it.boundingBox!!.top }
            val bottom = line.maxOf { it.boundingBox!!.bottom }
            val left = line.minOf { it.boundingBox!!.left }
            val right = line.maxOf { it.boundingBox!!.right }
            val h = (bottom - top).toFloat()
            val box = OcrBoundingBox(left, top, right, bottom)
            val kind = when {
                h >= medianHeight * 1.48f -> StructuredBlockKind.HEADING
                h >= medianHeight * 1.24f && text.length <= 96 -> StructuredBlockKind.SUBHEADING
                text.startsWith("•") || text.startsWith("- ") || text.startsWith("* ") -> StructuredBlockKind.LIST_ITEM
                else -> StructuredBlockKind.PARAGRAPH
            }
            val cleaned = if (kind == StructuredBlockKind.LIST_ITEM) {
                text.removePrefix("•").removePrefix("-").removePrefix("*").trim()
            } else {
                text
            }
            blocks += StructuredBlock(kind, cleaned, box)
        }
        return blocks
    }

    /**
     * Groups words into horizontal reading lines using vertical center overlap.
     */
    fun groupWordsIntoLines(words: List<OcrWord>): List<MutableList<OcrWord>> {
        val sorted = words.filter { it.boundingBox != null && it.text.isNotBlank() }.sortedWith(
            compareBy<OcrWord> { val b = it.boundingBox!!; (b.top + b.bottom) / 2 }
                .thenBy { it.boundingBox!!.left }
        )
        val lines = mutableListOf<MutableList<OcrWord>>()
        for (word in sorted) {
            val b = word.boundingBox!!
            val wh = (b.bottom - b.top).coerceAtLeast(4)
            val cy = (b.top + b.bottom) * 0.5f
            val match = lines.firstOrNull { line ->
                val lTop = line.minOf { it.boundingBox!!.top }
                val lBot = line.maxOf { it.boundingBox!!.bottom }
                val lCenter = (lTop + lBot) * 0.5f
                val tolerance = max(6f, max(wh, lBot - lTop) * 0.55f)
                abs(cy - lCenter) <= tolerance
            }
            if (match != null) {
                match += word
            } else {
                lines += mutableListOf(word)
            }
        }
        lines.forEach { line -> line.sortBy { it.boundingBox!!.left } }
        lines.sortBy { line -> line.minOf { it.boundingBox!!.top } }
        return lines
    }

    /**
     * Pure-Kotlin borderless table detector based on wide horizontal gutters and consistent
     * column start alignments across >= 3 rows.
     */
    fun buildBorderlessTable(words: List<OcrWord>, pageNumber: Int): StructuredTable? {
        val boxed = words.filter { it.boundingBox != null && it.text.isNotBlank() }
        if (boxed.size < 6) return null
        val charWidths = boxed.mapNotNull { w ->
            val len = w.text.trim().length
            if (len > 0) (w.boundingBox!!.right - w.boundingBox!!.left).toFloat() / len else null
        }.sorted()
        val medianCharW = if (charWidths.isNotEmpty()) charWidths[charWidths.size / 2] else 8f
        val gutterThreshold = max(18f, medianCharW * 2.8f)

        val lines = groupWordsIntoLines(boxed)
        if (lines.size < 3) return null

        data class Segment(val left: Int, val right: Int, val text: String)
        val segmentedRows = lines.map { line ->
            val segs = mutableListOf<Segment>()
            var curWords = mutableListOf(line.first())
            for (i in 1 until line.size) {
                val prev = curWords.last().boundingBox!!
                val next = line[i].boundingBox!!
                if ((next.left - prev.right) >= gutterThreshold) {
                    segs += Segment(
                        left = curWords.minOf { it.boundingBox!!.left },
                        right = curWords.maxOf { it.boundingBox!!.right },
                        text = curWords.joinToString(" ") { it.text.trim() },
                    )
                    curWords = mutableListOf(line[i])
                } else {
                    curWords += line[i]
                }
            }
            segs += Segment(
                left = curWords.minOf { it.boundingBox!!.left },
                right = curWords.maxOf { it.boundingBox!!.right },
                text = curWords.joinToString(" ") { it.text.trim() },
            )
            segs
        }

        val multiSegRows = segmentedRows.filter { it.size >= 2 }
        if (multiSegRows.size < 3 || multiSegRows.size * 2 < segmentedRows.size) return null

        val colClusterTolerance = max(24f, medianCharW * 4.0f)
        val colAnchors = mutableListOf<MutableList<Int>>()
        for (row in multiSegRows) {
            for (seg in row) {
                val match = colAnchors.firstOrNull { cluster ->
                    val avg = cluster.average()
                    abs(seg.left - avg) <= colClusterTolerance
                }
                if (match != null) {
                    match += seg.left
                } else {
                    colAnchors += mutableListOf(seg.left)
                }
            }
        }
        val stableCols = colAnchors.filter { it.size >= 2 }.map { it.average().roundToInt() }.sorted()
        if (stableCols.size < 2) return null

        val gridRows = mutableListOf<List<String>>()
        for (row in segmentedRows) {
            val cells = MutableList(stableCols.size) { "" }
            for (seg in row) {
                val colIdx = stableCols.indices.minByOrNull { abs(stableCols[it] - seg.left) } ?: 0
                cells[colIdx] = if (cells[colIdx].isEmpty()) seg.text else "${cells[colIdx]} ${seg.text}"
            }
            if (cells.any { it.isNotBlank() }) gridRows += cells
        }
        if (gridRows.size < 3) return null
        val multiFilledRows = gridRows.count { r -> r.count { it.isNotBlank() } >= 2 }
        if (multiFilledRows < 3) return null

        val bbox = OcrBoundingBox(
            left = boxed.minOf { it.boundingBox!!.left },
            top = boxed.minOf { it.boundingBox!!.top },
            right = boxed.maxOf { it.boundingBox!!.right },
            bottom = boxed.maxOf { it.boundingBox!!.bottom },
        )
        return trimEmptyTableAxes(
            StructuredTable(
                rows = gridRows,
                hasHeaderRow = gridRows.first().any { it.isNotBlank() },
                bbox = bbox,
                detectionMethod = "borderless-aligned",
                pageNumber = pageNumber,
            )
        )
    }

    /**
     * Converts raw native PDF text lines into structured blocks and optional whitespace-aligned table.
     */
    fun buildNativePage(pageNumber: Int, rawText: String): StructuredPage {
        val lines = rawText.lines().map { it.trimEnd() }.filter { it.isNotBlank() }
        val blocks = lines.map { line ->
            val trimmed = line.trim()
            val kind = when {
                trimmed.startsWith("•") || trimmed.startsWith("- ") || trimmed.startsWith("* ") ->
                    StructuredBlockKind.LIST_ITEM
                trimmed.length in 3..72 && trimmed == trimmed.uppercase() && trimmed.any { it.isLetter() } ->
                    StructuredBlockKind.HEADING
                else -> StructuredBlockKind.PARAGRAPH
            }
            val cleaned = if (kind == StructuredBlockKind.LIST_ITEM) {
                trimmed.removePrefix("•").removePrefix("-").removePrefix("*").trim()
            } else {
                trimmed
            }
            StructuredBlock(kind, cleaned)
        }
        // Detect multi-space / tab-delimited native tables (>= 3 rows with matching column counts >= 2).
        val tabOrWide = Regex("\\t|\\s{3,}")
        val splitRows = lines.map { it.trim().split(tabOrWide).map(String::trim) }
        val multiRows = splitRows.filter { it.size >= 2 }
        val tables = if (multiRows.size >= 3 && multiRows.size * 2 >= splitRows.size) {
            val cols = multiRows.maxOf { it.size }
            if (cols in 2..20) {
                val normalized = multiRows.map { r ->
                    if (r.size == cols) r else r + List(cols - r.size) { "" }
                }
                listOf(
                    StructuredTable(
                        rows = normalized,
                        hasHeaderRow = true,
                        detectionMethod = "native-text-columns",
                        pageNumber = pageNumber,
                    )
                )
            } else {
                emptyList()
            }
        } else {
            emptyList()
        }
        return StructuredPage(
            pageNumber = pageNumber,
            widthPx = 0,
            heightPx = 0,
            sourceKind = StructuredSourceKind.NATIVE_PDF_TEXT,
            blocks = blocks,
            tables = tables,
            rawText = rawText.trim(),
        )
    }

    /**
     * Collapses adjacent 1D projection peak indices separated by less than [minGapPx] into weighted centers.
     */
    fun clusterLinePeaks(projection: IntArray, threshold: Int, minGapPx: Int): List<Int> {
        val centers = mutableListOf<Int>()
        var idx = 0
        while (idx < projection.size) {
            if (projection[idx] < threshold) {
                idx++
                continue
            }
            var start = idx
            var end = idx
            var weightedSum = 0L
            var totalWeight = 0L
            while (end < projection.size &&
                (projection[end] >= threshold || end - start <= 1 || (end < projection.size && end - idx <= minGapPx && projection[end] >= threshold))
            ) {
                if (projection[end] >= threshold) {
                    weightedSum += end.toLong() * projection[end].toLong()
                    totalWeight += projection[end].toLong()
                    idx = end
                } else if (end - idx >= minGapPx) {
                    break
                }
                end++
            }
            if (totalWeight > 0L) {
                val center = (weightedSum.toDouble() / totalWeight.toDouble()).roundToInt()
                if (centers.isEmpty() || center - centers.last() >= minGapPx) {
                    centers += center
                } else {
                    centers[centers.lastIndex] = (centers.last() + center) / 2
                }
            }
            idx = max(idx + 1, end)
        }
        return centers
    }

    fun trimEmptyTableAxes(table: StructuredTable): StructuredTable {
        val nonEmptyRows = table.rows.filter { row -> row.any { it.isNotBlank() } }
        if (nonEmptyRows.isEmpty()) return table.copy(rows = emptyList())
        val colCount = nonEmptyRows.maxOf { it.size }
        val keptCols = (0 until colCount).filter { col ->
            nonEmptyRows.any { row -> row.getOrNull(col)?.isNotBlank() == true }
        }
        val trimmed = if (keptCols.size == colCount) {
            nonEmptyRows.map { row -> if (row.size == colCount) row else row + List(colCount - row.size) { "" } }
        } else {
            nonEmptyRows.map { row -> keptCols.map { col -> row.getOrNull(col).orEmpty() } }
        }
        return table.copy(rows = trimmed)
    }

    /**
     * Produces a unique Excel worksheet name <= 31 characters with illegal characters removed.
     */
    fun sanitizeExcelSheetName(raw: String, existing: MutableSet<String>): String {
        val cleaned = raw.replace(ILLEGAL_SHEET_CHARS, "_").trim().trim('\'').ifEmpty { "Sheet" }
        var candidate = cleaned.take(31)
        if (existing.add(candidate)) return candidate
        var n = 2
        while (true) {
            val suffix = "_$n"
            candidate = cleaned.take(31 - suffix.length) + suffix
            if (existing.add(candidate)) return candidate
            n++
        }
    }

    /**
     * Parses only unambiguous plain numbers without leading zeros (so IDs like `"01"` and dates
     * like `"10/08/26"` remain exact text strings in Excel).
     */
    fun parseCleanExcelNumber(raw: String): Double? {
        val t = raw.trim()
        if (t.isEmpty() || t.length > 15) return null
        if (!PLAIN_NUMBER_REGEX.matches(t)) return null
        val value = t.toDoubleOrNull() ?: return null
        return value.takeIf { it.isFinite() }
    }
}
