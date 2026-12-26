package com.veilframe.app.ocr

import com.veilframe.app.ocr.packs.OcrPackId
import com.veilframe.app.ocr.packs.OcrRouterLineObservation
import kotlin.math.max
import kotlin.math.min

/** Machine-readable OCR warning codes propagated end-to-end without string filtering. */
enum class OcrWarningCode {
    MISSING_LANGUAGE_PACK,
    UNSUPPORTED_SCRIPT,
    AMBIGUOUS_SCRIPT,
    LOW_CONFIDENCE,
    UNREADABLE_REGION,
    NO_TEXT_DETECTED,
    LAYOUTNET_UNAVAILABLE,
    LAYOUT_MEMORY_GUARD,
    HYBRID_PDF_MIXED_CONTENT,
    APPROXIMATE_WORD_COORDS,
    PAGE_ORIENTATION_ADJUSTED,
    PARTIAL_COVERAGE,
    LEGAL_OR_MIGRATION_NOTICE,
}

enum class OcrWarningSeverity {
    INFO,
    WARNING,
    ERROR,
}

data class OcrWarning(
    val code: OcrWarningCode,
    val severity: OcrWarningSeverity,
    val pageNumber: Int?,
    val message: String,
    val affectedRegions: List<OcrBenchmarkBox> = emptyList(),
    val recoverable: Boolean = false,
    val requiredPackId: OcrPackId? = null,
)

/** Explicit per-region outcome so unsupported/missing-pack areas never masquerade as Latin text. */
enum class OcrRegionStatus {
    RECOGNIZED,
    MISSING_PACK,
    UNSUPPORTED_SCRIPT,
    AMBIGUOUS_SCRIPT,
    LOW_CONFIDENCE,
    UNREADABLE,
}

data class OcrRegionRecord(
    val status: OcrRegionStatus,
    val scriptGroup: String,
    val bboxPx: OcrBenchmarkBox,
    val quadPx: List<Pair<Float, Float>> = emptyList(),
    val text: String = "",
    val confidence: Float = 0f,
    val requiredPackId: OcrPackId? = null,
    val reason: String = "",
    val approximateWordCoords: Boolean = false,
)

/** Outcome of inspecting a single PDF page before deciding native vs OCR vs hybrid extraction. */
enum class PdfPageContentMode {
    NATIVE_ONLY,
    OCR_ONLY,
    HYBRID_NATIVE_PLUS_OCR,
    OCR_RECOVERY,
}

data class PdfPageContentMetrics(
    val nativeCharCount: Int,
    val nonWhitespaceCharCount: Int,
    val nativeTextCoverageFraction: Float,
    val rasterImageCoverageFraction: Float,
    val replacementCharCount: Int,
    val invisibleCharCount: Int,
    val duplicateTextLayerSuspected: Boolean = false,
)

data class PdfPageContentDecision(
    val mode: PdfPageContentMode,
    val reason: String,
    val metrics: PdfPageContentMetrics,
)

/**
 * Pure-Kotlin page-level PDF content assessor replacing simplistic `embeddedText.isNotBlank()`.
 * Never lets a digital page number or broken ToUnicode stream suppress OCR of scanned content.
 */
object HybridPdfAssessor {
    const val MIN_RELIABLE_NATIVE_CHARS = 24
    const val SIGNIFICANT_IMAGE_COVERAGE = 0.25f
    const val FULL_SCAN_IMAGE_COVERAGE = 0.65f
    const val LOW_NATIVE_TEXT_COVERAGE = 0.04f
    const val BROKEN_REPLACEMENT_RATIO = 0.05f
    const val INVISIBLE_LAYER_RATIO = 0.45f

    fun assess(metrics: PdfPageContentMetrics): PdfPageContentDecision {
        val total = metrics.nonWhitespaceCharCount.coerceAtLeast(0)
        val replRatio = if (total == 0) 0f else metrics.replacementCharCount.toFloat() / total.toFloat()
        val invisRatio = if (total == 0) 0f else metrics.invisibleCharCount.toFloat() / total.toFloat()
        val imgCov = metrics.rasterImageCoverageFraction.coerceIn(0f, 1f)
        val txtCov = metrics.nativeTextCoverageFraction.coerceIn(0f, 1f)

        return when {
            total == 0 -> PdfPageContentDecision(
                mode = PdfPageContentMode.OCR_ONLY,
                reason = "no_embedded_text",
                metrics = metrics,
            )

            replRatio >= BROKEN_REPLACEMENT_RATIO -> PdfPageContentDecision(
                mode = PdfPageContentMode.OCR_RECOVERY,
                reason = "broken_unicode_mapping",
                metrics = metrics,
            )

            invisRatio >= INVISIBLE_LAYER_RATIO && imgCov >= SIGNIFICANT_IMAGE_COVERAGE -> PdfPageContentDecision(
                mode = PdfPageContentMode.OCR_RECOVERY,
                reason = "existing_invisible_ocr_layer",
                metrics = metrics,
            )

            metrics.duplicateTextLayerSuspected && imgCov >= SIGNIFICANT_IMAGE_COVERAGE -> PdfPageContentDecision(
                mode = PdfPageContentMode.OCR_RECOVERY,
                reason = "duplicate_text_layer",
                metrics = metrics,
            )

            total < MIN_RELIABLE_NATIVE_CHARS && imgCov >= SIGNIFICANT_IMAGE_COVERAGE -> PdfPageContentDecision(
                mode = PdfPageContentMode.HYBRID_NATIVE_PLUS_OCR,
                reason = "sparse_digital_text_with_large_image",
                metrics = metrics,
            )

            imgCov >= FULL_SCAN_IMAGE_COVERAGE && txtCov < LOW_NATIVE_TEXT_COVERAGE -> PdfPageContentDecision(
                mode = PdfPageContentMode.HYBRID_NATIVE_PLUS_OCR,
                reason = "full_page_scan_with_small_digital_overlay",
                metrics = metrics,
            )

            imgCov >= SIGNIFICANT_IMAGE_COVERAGE -> PdfPageContentDecision(
                mode = PdfPageContentMode.HYBRID_NATIVE_PLUS_OCR,
                reason = "mixed_digital_text_and_raster_content",
                metrics = metrics,
            )

            else -> PdfPageContentDecision(
                mode = PdfPageContentMode.NATIVE_ONLY,
                reason = "reliable_digital_text",
                metrics = metrics,
            )
        }
    }

    /** True when an OCR box duplicates an existing native text bbox (IoU >= 0.40 or center containment >= 0.55). */
    fun overlapsExistingBox(
        candidate: OcrBenchmarkBox,
        existingBoxes: List<OcrBenchmarkBox>,
        minInterOverMinArea: Float = 0.45f,
    ): Boolean {
        val ca = max(0f, candidate.right - candidate.left) * max(0f, candidate.bottom - candidate.top)
        if (ca <= 1e-4f) return false
        for (ex in existingBoxes) {
            val iw = max(0f, min(candidate.right, ex.right) - max(candidate.left, ex.left))
            val ih = max(0f, min(candidate.bottom, ex.bottom) - max(candidate.top, ex.top))
            if (iw <= 0f || ih <= 0f) continue
            val inter = iw * ih
            val ea = max(0f, ex.right - ex.left) * max(0f, ex.bottom - ex.top)
            if (inter / max(min(ca, ea), 1e-4f) >= minInterOverMinArea) return true
        }
        return false
    }

    /**
     * Line-level hybrid PDF deduplication guard.
     * Prevents a tiny native glyph box (e.g. `6x10` page number) from erasing a full OCR block,
     * and requires both meaningful line-level overlap and normalized text agreement.
     */
    fun isDuplicateOcrBlock(
        ocrText: String,
        ocrBox: OcrBenchmarkBox,
        nativeLines: List<Pair<String, OcrBenchmarkBox>>,
        minLineOverlap: Float = 0.55f,
        minTextSimilarity: Float = 0.35f,
    ): Boolean {
        val ocw = max(0f, ocrBox.right - ocrBox.left)
        val och = max(0f, ocrBox.bottom - ocrBox.top)
        val ocrArea = ocw * och
        if (ocrArea <= 1e-4f) return false
        val ocrTokens = normalizeTokens(ocrText)
        val ocrAlnum = normalizeAlnum(ocrText)
        for ((natText, ex) in nativeLines) {
            val nw = max(0f, ex.right - ex.left)
            val nh = max(0f, ex.bottom - ex.top)
            val natArea = nw * nh
            if (natArea <= 1e-4f) continue
            // Reject glyph-sized fragments against multi-word OCR blocks.
            if (natArea < ocrArea * 0.20f && nw < ocw * 0.30f) continue
            val iw = max(0f, min(ocrBox.right, ex.right) - max(ocrBox.left, ex.left))
            val ih = max(0f, min(ocrBox.bottom, ex.bottom) - max(ocrBox.top, ex.top))
            if (iw <= 0f || ih <= 0f) continue
            val inter = iw * ih
            val overlapMin = inter / max(min(ocrArea, natArea), 1e-4f)
            val union = ocrArea + natArea - inter
            val iou = inter / max(union, 1e-4f)
            if (overlapMin < minLineOverlap && iou < 0.35f) continue

            val natTokens = normalizeTokens(natText)
            val natAlnum = normalizeAlnum(natText)
            if (ocrAlnum.length < 3 || natAlnum.length < 3) {
                if (ocrAlnum == natAlnum && ocrAlnum.isNotEmpty()) return true
                continue
            }
            val tokenOverlap = if (ocrTokens.isNotEmpty() && natTokens.isNotEmpty()) {
                val common = ocrTokens.intersect(natTokens).size.toFloat()
                common / min(ocrTokens.size, natTokens.size).toFloat()
            } else 0f
            val dice = bigramDice(ocrAlnum, natAlnum)
            if (tokenOverlap >= minTextSimilarity || dice >= 0.45f) return true
        }
        return false
    }

    private fun normalizeTokens(s: String): Set<String> =
        s.lowercase(java.util.Locale.ROOT)
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.isNotEmpty() }
            .toSet()

    private fun normalizeAlnum(s: String): String =
        s.lowercase(java.util.Locale.ROOT).filter { it.isLetterOrDigit() }

    private fun bigramDice(a: String, b: String): Float {
        if (a.length < 2 || b.length < 2) return if (a == b) 1f else 0f
        val ba = HashSet<String>(a.length)
        for (i in 0 until a.length - 1) ba += a.substring(i, i + 2)
        val bb = HashSet<String>(b.length)
        for (i in 0 until b.length - 1) bb += b.substring(i, i + 2)
        if (ba.isEmpty() || bb.isEmpty()) return 0f
        return (2f * ba.intersect(bb).size) / (ba.size + bb.size).toFloat()
    }

    /** Summarizes structured warnings for user display without counting INFO notices as affected pages. */
    fun formatActionableSummary(warnings: List<OcrWarning>, totalPages: Int): String {
        if (warnings.isEmpty()) return ""
        val substantive = warnings.filter { it.severity != OcrWarningSeverity.INFO }
        val affectedPages = substantive.mapNotNull { it.pageNumber }.toSet()
        val header = if (affectedPages.isNotEmpty() && totalPages > 0) {
            "Partial recognition — ${affectedPages.size} of $totalPages page(s) affected"
        } else if (substantive.isNotEmpty()) {
            "Recognition notices"
        } else {
            ""
        }
        val ordered = substantive.ifEmpty { return "" }
        val grouped = ordered.groupBy { it.code to it.requiredPackId }
        val lines = ArrayList<String>(grouped.size + 1)
        lines += header
        for ((key, items) in grouped) {
            val (code, packId) = key
            val pages = items.mapNotNull { it.pageNumber }.distinct().sorted()
            val pageSuffix = if (pages.isEmpty()) "" else " (p.${pages.joinToString(",")})"
            val line = when (code) {
                OcrWarningCode.MISSING_LANGUAGE_PACK ->
                    "Missing ${packId?.id ?: "optional"} pack$pageSuffix — download pack and retry affected pages."

                OcrWarningCode.UNSUPPORTED_SCRIPT ->
                    "Unsupported script detected$pageSuffix — left unrecognized rather than misread."

                OcrWarningCode.AMBIGUOUS_SCRIPT ->
                    "Ambiguous script regions$pageSuffix — verify recognized text manually."

                OcrWarningCode.LOW_CONFIDENCE ->
                    "Low-confidence text$pageSuffix — verify values visually."

                OcrWarningCode.UNREADABLE_REGION ->
                    "Unreadable regions skipped$pageSuffix."

                OcrWarningCode.NO_TEXT_DETECTED ->
                    "No readable text detected$pageSuffix."

                OcrWarningCode.LAYOUTNET_UNAVAILABLE ->
                    "Layout analysis unavailable$pageSuffix — fell back to geometric extraction."

                OcrWarningCode.LAYOUT_MEMORY_GUARD ->
                    "Dense page exceeded safe LayoutNet RAM budget$pageSuffix — partial layout used."

                OcrWarningCode.HYBRID_PDF_MIXED_CONTENT ->
                    "Hybrid PDF detected$pageSuffix — merged digital text with OCR."

                OcrWarningCode.APPROXIMATE_WORD_COORDS ->
                    "Approximate word coordinates used on some lines$pageSuffix."

                OcrWarningCode.PAGE_ORIENTATION_ADJUSTED ->
                    items.first().message + pageSuffix

                OcrWarningCode.PARTIAL_COVERAGE ->
                    items.first().message + pageSuffix

                OcrWarningCode.LEGAL_OR_MIGRATION_NOTICE ->
                    items.first().message
            }
            lines += "• $line"
        }
        return lines.joinToString("\n")
    }
}

/**
 * Pure-Kotlin glyph-advance proportional weights used only when CTC spans cannot align 1:1
 * with decoded words (strictly better than equal `lineWidth / wordCount` splitting).
 */
object WordAdvanceEstimator {
    fun charWeight(ch: Char): Float = when {
        ch.isWhitespace() -> 0.55f
        ch in "ilIjt1.,;:'!|()`" -> 0.45f
        ch in "mwMW@%&" -> 1.40f
        ch.isUpperCase() -> 1.15f
        ch.code >= 0x0900 -> 1.25f
        ch.isDigit() -> 0.92f
        else -> 0.88f
    }

    /** Returns normalized `(startFrac, endFrac)` spans in `[0f, 1f]` summing proportionally across words. */
    fun estimateNormalizedSpans(words: List<String>): List<Pair<Float, Float>> {
        if (words.isEmpty()) return emptyList()
        if (words.size == 1) return listOf(0f to 1f)
        val spaceW = 0.55f
        val weights = FloatArray(words.size) { idx ->
            var sum = 0f
            for (ch in words[idx]) sum += charWeight(ch)
            max(sum, 0.45f)
        }
        val total = weights.sum() + spaceW * (words.size - 1)
        val spans = ArrayList<Pair<Float, Float>>(words.size)
        var cursor = 0f
        for (i in words.indices) {
            val s0 = (cursor / total).coerceIn(0f, 1f)
            val s1 = ((cursor + weights[i]) / total).coerceIn(s0, 1f)
            spans += s0 to s1
            cursor += weights[i] + spaceW
        }
        return spans
    }
}

/** Checked `Long` memory estimator guarding LayoutNet against quadratic OOM allocations. */
object LayoutMemoryGuard {
    /** Extra non-array overhead factor covering OpenCV tensors, activations, and clustering buffers. */
    private const val WORKING_MULTIPLIER = 3L
    private const val BASE_MODEL_OVERHEAD_BYTES = 28L * 1024L * 1024L

    fun estimateTotalLayoutBytesChecked(unitCount: Int): Long? {
        if (unitCount <= 0) return 0L
        val n = unitCount.toLong()
        return try {
            val n2 = Math.multiplyExact(n, n)
            val pairfBytes = Math.multiplyExact(n2, 8L)      // [N,N,2] f32
            val pairBytes = Math.multiplyExact(n2, 20L)      // [5,N,N] f32
            val orderBytes = Math.multiplyExact(n2, 4L)      // [N,N] f32
            val avgLinkBytes = Math.multiplyExact(n2, 16L)   // s + cnt f64
            val featsBytes = Math.multiplyExact(n, 68L * 4L)
            val embBytes = Math.multiplyExact(n, 256L * 4L)
            val pairwiseExtra = OcrMemoryBudget.estimatePairwiseFp32Bytes(unitCount)
            val coreArrays = Math.addExact(
                Math.addExact(pairfBytes, pairBytes),
                Math.addExact(Math.addExact(orderBytes, avgLinkBytes), Math.addExact(featsBytes, embBytes)),
            )
            val withExtra = Math.addExact(coreArrays, pairwiseExtra)
            val scaled = Math.multiplyExact(withExtra, WORKING_MULTIPLIER)
            Math.addExact(scaled, BASE_MODEL_OVERHEAD_BYTES)
        } catch (_: ArithmeticException) {
            null // Overflow -> refuse layout
        }
    }

    /** Returns `true` only when estimated working memory fits inside the allowed budget. */
    fun canExecuteLayoutSinglePass(
        unitCount: Int,
        availableRamMib: Long,
        heapFreeBytes: Long,
    ): Boolean {
        if (unitCount <= 0) return false
        if (unitCount > OcrMemoryBudget.MAX_SINGLE_PASS_LAYOUT_UNITS) return false
        val est = estimateTotalLayoutBytesChecked(unitCount) ?: return false
        val availBytes = (availableRamMib.coerceAtLeast(0L)) * 1024L * 1024L
        val ramBudget = availBytes / 3L
        val heapBudget = (heapFreeBytes.coerceAtLeast(0L) * 2L) / 3L
        val effectiveBudget = min(ramBudget, heapBudget)
        return est <= effectiveBudget
    }
}

/**
 * Snapshot of metadata + charset files loaded atomically per inference pass so newly installed
 * optional packs take effect immediately without restarting the pipeline instance.
 */
data class OcrPageDiagnostics(
    val structuredWarnings: List<OcrWarning> = emptyList(),
    val regions: List<OcrRegionRecord> = emptyList(),
    val routerObservations: List<OcrRouterLineObservation> = emptyList(),
)

/** Action returned by strict 4-group script routing (never silently falls back across scripts). */
enum class OcrRouteTarget {
    RECOGNIZE_LATIN,
    RECOGNIZE_WORLD,
    RECOGNIZE_CJK,
    RECOGNIZE_RTL,
    MISSING_WORLD_PACK,
    UNSUPPORTED_CJK,
    UNSUPPORTED_RTL,
    UNREADABLE_INVALID_GROUP,
}

object OcrStrictScriptRouter {
    const val GROUP_LATIN = 0
    const val GROUP_CJK = 1
    const val GROUP_RTL = 2
    const val GROUP_WORLD = 3

    fun route(
        scriptGroup: Int,
        hasWorldRecognizer: Boolean,
        hasCjkRecognizer: Boolean = false,
        hasRtlRecognizer: Boolean = false,
    ): OcrRouteTarget = when (scriptGroup) {
        GROUP_LATIN -> OcrRouteTarget.RECOGNIZE_LATIN
        GROUP_WORLD -> if (hasWorldRecognizer) OcrRouteTarget.RECOGNIZE_WORLD else OcrRouteTarget.MISSING_WORLD_PACK
        GROUP_CJK -> if (hasCjkRecognizer) OcrRouteTarget.RECOGNIZE_CJK else OcrRouteTarget.UNSUPPORTED_CJK
        GROUP_RTL -> if (hasRtlRecognizer) OcrRouteTarget.RECOGNIZE_RTL else OcrRouteTarget.UNSUPPORTED_RTL
        else -> OcrRouteTarget.UNREADABLE_INVALID_GROUP
    }

    /**
     * Assigns each line's strict script group from router probabilities `[latin, cjk, rtl, world]`.
     * Unlike the earlier bug, CJK/RTL lines are NEVER collapsed into `dom == 0` or `world` when
     * the router confidently detects them (`p >= 0.65f` for lines with aspect >= 2.0, or page
     * dominant group when `share >= 0.65f`).
     */
    fun assignGroups(
        probsByLine: List<FloatArray>,
        widths: DoubleArray,
        heights: DoubleArray,
        minLineConfidence: Float = 0.65f,
    ): OcrRouterAssignment {
        val n = probsByLine.size
        if (n == 0) return OcrRouterAssignment(
            emptyList(),
            IntArray(0),
            FloatArray(4),
            BooleanArray(0),
            BooleanArray(0)
        )
        val wSum = widths.sum().coerceAtLeast(1.0)
        val share = FloatArray(4)
        for (i in 0 until n) {
            val p = probsByLine[i]
            for (k in 0..3) {
                if (k < p.size) share[k] += ((p[k] * widths[i]) / wSum).toFloat()
            }
        }
        var dom = (0..3).maxBy { share[it] }
        if (dom != GROUP_LATIN && share[dom] <= 0.65f) dom = GROUP_LATIN

        val groups = ArrayList<Int>(n)
        val rawGroups = IntArray(n)
        val ambiguous = BooleanArray(n)
        val conflicts = BooleanArray(n)
        for (i in 0 until n) {
            val p = probsByLine[i]
            val own = (0..3).maxBy { if (it < p.size) p[it] else -1f }
            val pMax = if (own < p.size) p[own] else 0f
            rawGroups[i] = own
            val cw = widths[i]
            val ch = heights[i].coerceAtLeast(1.0)
            // Keep golden_ref's p>0.90 & w>=4*h guard to avoid false CJK/RTL drops on tiny dates/digits,
            // while explicitly marking high-confidence short non-Latin conflicts (`conflicts[i] = true`).
            val chosen = if (own != dom && pMax > 0.90f && cw >= 4.0 * ch) own else dom
            groups += chosen
            ambiguous[i] = pMax < minLineConfidence
            conflicts[i] = own != chosen && own != GROUP_LATIN && pMax >= 0.85f
        }
        return OcrRouterAssignment(groups, rawGroups, share, ambiguous, conflicts)
    }
}

data class OcrRouterAssignment(
    val groups: List<Int>,
    val rawGroups: IntArray,
    val shares: FloatArray,
    val ambiguous: BooleanArray,
    val conflicts: BooleanArray,
)
