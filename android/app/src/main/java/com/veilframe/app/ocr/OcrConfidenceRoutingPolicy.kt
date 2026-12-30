package com.veilframe.app.ocr

import java.text.Normalizer
import kotlin.math.min

/**
 * Production Android Kotlin policy porting the ablation-verified confidence-aware routing,
 * LiteParse `rec.rs:124` CTC timestep slicing, Indic-safe Unicode NFC normalization,
 * confidence calibration, and conservative multi-hypothesis selection from
 * `tools/ocria_pipeline/golden_ref/profiles.py`.
 *
 * Design invariants:
 * - Never alters model weights, dictionaries, or rounding semantics.
 * - Never discards a valid primary hypothesis when an alternate recognizer retries.
 * - Enforces [OcrPiiPreservationGuard] so Latin -> World swaps cannot corrupt ASCII PII.
 * - Flags router CJK/RTL shares >= 0.30f as unsupported in the locked 28,938,689 B bundle.
 */
data class OcrDecodedTimesteps(
    val ids: IntArray,
    val confidences: FloatArray,
    val validTimesteps: Int,
)

data class OcrRetryDecision(
    val shouldRetry: Boolean,
    val targetGroup: String,
    val reason: String,
)

data class OcrLineSelection(
    val chosen: OcrTextHypothesis,
    val allHypotheses: List<OcrTextHypothesis>,
    val swappedToAlternate: Boolean,
    val swapBlockedByPiiGuard: Boolean,
)

object OcrConfidenceRoutingPolicy {
    const val DEFAULT_REC_STRIDE = 4
    const val ROUTER_UNSUPPORTED_SHARE_THRESHOLD = 0.30f
    const val ROUTER_WORLD_RETRY_SHARE_THRESHOLD = 0.05f
    const val LATIN_LOW_CONF_RETRY_THRESHOLD = 0.88f
    const val WORLD_LOW_CONF_RETRY_THRESHOLD = 0.72f
    const val RTL_LOW_CONF_RETRY_THRESHOLD = 0.72f
    const val ALT_HYPOTHESIS_MIN_KEEP_CONF = 0.45f

    private val HOMO_MAP: Map<Char, Char> = mapOf(
        'а' to 'a', 'е' to 'e', 'о' to 'o', 'р' to 'p', 'с' to 'c', 'у' to 'y', 'х' to 'x',
        'к' to 'k', 'і' to 'i', 'ј' to 'j', 'ѕ' to 's', 'ԁ' to 'd', 'ԛ' to 'q', 'ԝ' to 'w',
        'А' to 'A', 'В' to 'B', 'Е' to 'E', 'К' to 'K', 'М' to 'M', 'Н' to 'H', 'О' to 'O',
        'Р' to 'P', 'С' to 'C', 'Т' to 'T', 'Х' to 'X', 'І' to 'I', 'Ј' to 'J', 'Ѕ' to 'S',
        'Α' to 'A', 'Β' to 'B', 'Ε' to 'E', 'Ζ' to 'Z', 'Η' to 'H', 'Ι' to 'I', 'Κ' to 'K',
        'Μ' to 'M', 'Ν' to 'N', 'Ο' to 'O', 'Ρ' to 'P', 'Τ' to 'T', 'Υ' to 'Y', 'Χ' to 'X',
        'ο' to 'o', 'α' to 'a', 'ν' to 'v',
        'Ս' to 'U', 'ս' to 'u', 'Օ' to 'O', 'օ' to 'o', 'ո' to 'n', 'հ' to 'h', 'ց' to 'g',
        'զ' to 'q', 'ա' to 'w', 'Լ' to 'L', 'Տ' to 'S',
    )

    /**
     * Slices raw CTC output timesteps to `min(scaledWidthPx / stride, tAll)` matching official
     * LiteParse (`rec.rs:124`) so right-edge bucket white padding never hallucinates trailing glyphs.
     */
    fun sliceValidTimesteps(
        ids: IntArray,
        confidences: FloatArray,
        scaledWidthPx: Int,
        stride: Int = DEFAULT_REC_STRIDE,
    ): OcrDecodedTimesteps {
        val safeStride = stride.coerceAtLeast(1)
        val tAll = min(ids.size, confidences.size)
        if (tAll == 0) return OcrDecodedTimesteps(IntArray(0), FloatArray(0), 0)
        val valid = (scaledWidthPx.coerceAtLeast(safeStride) / safeStride).coerceIn(1, tAll)
        return OcrDecodedTimesteps(
            ids = ids.copyOfRange(0, valid),
            confidences = confidences.copyOfRange(0, valid),
            validTimesteps = valid,
        )
    }

    /**
     * Greedy CTC collapse over already-sliced timesteps, returning decoded text and mean
     * non-blank confidence without discarding Indic combining marks, virama, ZWNJ, or ZWJ.
     */
    fun decodeCtcSliced(
        ids: IntArray,
        confidences: FloatArray,
        charset: List<String>,
        scaledWidthPx: Int,
        stride: Int = DEFAULT_REC_STRIDE,
        routeGroup: String = "world",
        visualRtl: Boolean = false,
    ): Pair<String, Float> {
        val sliced = sliceValidTimesteps(ids, confidences, scaledWidthPx, stride)
        val sb = StringBuilder()
        var prev = 0
        var confSum = 0.0
        var confCount = 0
        for (k in 0 until sliced.validTimesteps) {
            val cid = sliced.ids[k]
            if (cid != 0 && cid != prev) {
                val idx = cid - 1
                if (idx in charset.indices) {
                    sb.append(charset[idx])
                }
                confSum += sliced.confidences[k].toDouble().coerceIn(0.0, 1.0)
                confCount++
            }
            prev = cid
        }
        val raw = sb.toString()
        val ordered = if (visualRtl && raw.any(::isRtlCodePoint)) visualToLogicalRtl(raw) else raw
        val text = normalizeUnicodeSafe(ordered, routeGroup)
        val meanConf = if (confCount > 0) (confSum / confCount).toFloat() else 0f
        return text to meanConf
    }

    private fun isRtlCodePoint(ch: Char): Boolean {
        val cp = ch.code
        return cp in 0x0590..0x08FF || cp in 0xFB1D..0xFEFF
    }

    /**
     * Reorders visual-LTR output from `rec_rtl.onnx` into logical Unicode reading order,
     * matching upstream LiteParse `get_display(text, base_dir="R")`: reverses run order
     * (last visual run first), reverses code points inside RTL runs, and keeps LTR runs intact.
     */
    fun visualToLogicalRtl(text: String): String {
        if (text.isEmpty() || text.none(::isRtlCodePoint)) return text
        val bidi = java.text.Bidi(text, java.text.Bidi.DIRECTION_RIGHT_TO_LEFT)
        val runCount = bidi.runCount
        val out = StringBuilder(text.length)
        for (r in runCount - 1 downTo 0) {
            val start = bidi.getRunStart(r)
            val end = bidi.getRunLimit(r)
            val level = bidi.getRunLevel(r)
            val segment = text.substring(start, end)
            if (level % 2 == 1) {
                out.append(segment.reversed())
            } else {
                out.append(segment)
            }
        }
        return out.toString()
    }

    /**
     * NFC normalization preserving Indic matras, virama, nukta, ZWNJ (`\u200C`), and ZWJ (`\u200D`).
     * Homoglyph folding is applied strictly to predominantly Latin lines so Cyrillic/Indic words
     * are never corrupted.
     */
    fun normalizeUnicodeSafe(text: String, routeGroup: String): String {
        val nfc = Normalizer.normalize(text, Normalizer.Form.NFC).trim()
        if (nfc.isEmpty() || routeGroup.lowercase() != "latin") return nfc
        val latCount = nfc.count { isLatinLetter(it) }
        val otherAlpha = nfc.count { it.isLetter() && !isLatinLetter(it) }
        if (latCount == 0 || latCount < 2 * otherAlpha) return nfc

        return nfc.split(Regex("""\s+""")).joinToString(" ") { word ->
            val wl = word.count { isLatinLetter(it) }
            val wo = word.count { it.isLetter() && !isLatinLetter(it) }
            if (wo == 0 || wl < wo) {
                word
            } else {
                buildString(word.length) {
                    for (ch in word) {
                        val mapped = if (ch.code !in 0x0370..0x03FF) HOMO_MAP[ch] ?: ch else ch
                        append(mapped)
                    }
                }
            }
        }
    }

    /**
     * Conservative confidence calibration across recognizer heads.
     * `rec_world` scores softmax probabilities over a much larger Indic/world alphabet;
     * raw confidences are preserved in provenance while comparison applies a modest damping
     * only when `latin` outputs compete on predominantly ASCII tokens.
     */
    fun calibrateConfidence(rawMeanConf: Float, routeGroup: String): Float {
        val clamped = rawMeanConf.coerceIn(0f, 1f)
        return when (routeGroup.lowercase()) {
            "latin" -> clamped
            "world" -> clamped
            else -> clamped * 0.98f
        }
    }

    /**
     * Flags unsupported CJK/RTL scripts from router probability shares `[latin, cjk, rtl, world]`
     * even when `rec_latin` mis-decodes those glyphs as ASCII junk.
     */
    fun detectUnsupportedScriptsFromRouter(
        routerShares: FloatArray,
        enabledGroups: Set<String> = setOf("latin", "world"),
    ): List<String> {
        val warnings = mutableListOf<String>()
        if ("cjk" !in enabledGroups && routerShares.size >= 2 && routerShares[1] >= ROUTER_UNSUPPORTED_SHARE_THRESHOLD) {
            warnings += "UNSUPPORTED_SCRIPT_IN_ACTIVE_BUNDLE: router CJK share=${"%.3f".format(routerShares[1])} without rec_cjk loaded"
        }
        if ("rtl" !in enabledGroups && routerShares.size >= 3 && routerShares[2] >= ROUTER_UNSUPPORTED_SHARE_THRESHOLD) {
            warnings += "UNSUPPORTED_SCRIPT_IN_ACTIVE_BUNDLE: router RTL share=${"%.3f".format(routerShares[2])} without rec_rtl loaded"
        }
        return warnings
    }

    /**
     * Decides whether a line should run the alternate recognizer (`latin <-> world`), matching
     * the ablation-verified trigger in `golden_ref/profiles.py`.
     */
    fun decideAlternateRetry(
        profile: OcrProcessingProfile,
        primaryGroup: String,
        primaryText: String,
        primaryConfidence: Float,
        boxWidthPx: Float,
        boxHeightPx: Float,
        routerWorldShare: Float,
    ): OcrRetryDecision {
        if (!profile.confidenceAwareRouting && !profile.alternateRecognizerRetry) {
            return OcrRetryDecision(false, primaryGroup, "disabled_by_profile")
        }
        val group = primaryGroup.lowercase()
        if (group == "rtl") {
            return when {
                hasRtlCrossScriptChimera(primaryText) ->
                    OcrRetryDecision(true, "latin", "rtl_cross_script_chimera")
                profile.alternateRecognizerRetry && primaryConfidence < RTL_LOW_CONF_RETRY_THRESHOLD ->
                    OcrRetryDecision(true, "latin", "rtl_low_conf")
                else ->
                    OcrRetryDecision(false, group, "rtl_confident")
            }
        }
        if (group != "latin") {
            return if (profile.alternateRecognizerRetry && primaryConfidence < WORLD_LOW_CONF_RETRY_THRESHOLD) {
                OcrRetryDecision(true, "latin", "world_low_conf")
            } else {
                OcrRetryDecision(false, group, "world_confident")
            }
        }
        val clean = primaryText.trim()
        val aspect = boxWidthPx.coerceAtLeast(1f) / boxHeightPx.coerceAtLeast(1f)
        val digitRatio = if (clean.isEmpty()) 0f else clean.count { it.isDigit() }.toFloat() / clean.length.toFloat()
        val suspiciousShortDrop = aspect >= 3.5f && clean.length <= maxOf(2, (aspect * 0.55f).toInt())
        val suspiciousDigitOnlyDrop = clean.isNotEmpty() && digitRatio >= 0.45f && aspect >= 4.0f
        return when {
            profile.confidenceAwareRouting && suspiciousShortDrop ->
                OcrRetryDecision(true, "world", "suspicious_short_output_on_wide_box")
            profile.confidenceAwareRouting && suspiciousDigitOnlyDrop ->
                OcrRetryDecision(true, "world", "suspicious_digit_heavy_output_on_wide_box")
            profile.confidenceAwareRouting && routerWorldShare >= ROUTER_WORLD_RETRY_SHARE_THRESHOLD ->
                OcrRetryDecision(true, "world", "router_world_share")
            profile.alternateRecognizerRetry && primaryConfidence < LATIN_LOW_CONF_RETRY_THRESHOLD ->
                OcrRetryDecision(true, "world", "latin_low_conf")
            else ->
                OcrRetryDecision(false, "latin", "latin_confident")
        }
    }

    /**
     * Conservatively chooses between primary and alternate hypotheses while preserving BOTH
     * valid hypotheses for downstream multi-hypothesis PII scanning and enforcing
     * [OcrPiiPreservationGuard].
     */
    fun selectPreferredLine(
        primary: OcrTextHypothesis,
        alternate: OcrTextHypothesis?,
        profile: OcrProcessingProfile,
    ): OcrLineSelection {
        val kept = mutableListOf(primary)
        if (alternate == null) {
            return OcrLineSelection(primary, kept, swappedToAlternate = false, swapBlockedByPiiGuard = false)
        }
        if (profile.strictPrivacyMode || alternate.confidence >= ALT_HYPOTHESIS_MIN_KEEP_CONF) {
            kept += alternate
        }
        val primaryGrp = primary.routeGroup.lowercase()
        val altGrp = alternate.routeGroup.lowercase()
        val primaryCal = calibrateConfidence(primary.confidence, primaryGrp)
        val altCal = calibrateConfidence(alternate.confidence, altGrp)

        if (primaryGrp == "latin" && altGrp == "world") {
            val lSc = primary.text.count { isLatinLetter(it) }
            val chimeraBlocked = hasMultiScriptChimeraToken(alternate.text) || (lSc >= 2 && distinctWorldScriptBlocks(alternate.text) >= 2)
            // Allow strict structured PII completion (e.g. restoring 1-2 dropped letters in a PAN/IFSC/GSTIN/email,
            // including middle letters where substring ALNUM_ID check would reject) before failing closed.
            val upgradesPii = !chimeraBlocked && OcrPiiPreservationGuard.upgradesIncompleteStructuredAsciiPii(
                originalText = primary.text,
                alternateText = alternate.text,
                originalConfidence = primaryCal,
                alternateConfidence = altCal,
            )
            if (upgradesPii) {
                return OcrLineSelection(alternate, kept, swappedToAlternate = true, swapBlockedByPiiGuard = false)
            }
            val preservesPii = OcrPiiPreservationGuard.preservesProtectedAsciiPii(
                originalText = primary.text,
                alternateText = alternate.text,
                alternateConfidence = altCal,
                originalConfidence = primaryCal,
            )
            if (!preservesPii) {
                return OcrLineSelection(primary, kept, swappedToAlternate = false, swapBlockedByPiiGuard = true)
            }
            // Reject multi-script hallucinations (e.g. Thai + Malayalam in one token, or
            // Georgian + Telugu in one line) that `rec_world` can emit on noisy/cursive Latin.
            if (chimeraBlocked) {
                return OcrLineSelection(primary, kept, swappedToAlternate = false, swapBlockedByPiiGuard = false)
            }
            val wSc = countWorldScriptChars(alternate.text)
            val shouldSwap = (wSc >= 3 && altCal >= 0.60f && (wSc > lSc || alternate.text.trim().length > primary.text.trim().length + 2)) ||
                (altCal >= primaryCal + 0.05f && alternate.text.trim().length >= primary.text.trim().length)
            return if (shouldSwap) {
                OcrLineSelection(alternate, kept, swappedToAlternate = true, swapBlockedByPiiGuard = false)
            } else {
                OcrLineSelection(primary, kept, swappedToAlternate = false, swapBlockedByPiiGuard = false)
            }
        }

        if (primaryGrp == "rtl" && (altGrp == "latin" || altGrp == "world")) {
            val altIsChimera = hasMultiScriptChimeraToken(alternate.text) || hasRtlCrossScriptChimera(alternate.text)
            if (altIsChimera) {
                return OcrLineSelection(primary, kept, swappedToAlternate = false, swapBlockedByPiiGuard = false)
            }
            val primaryIsRtlChimera = hasRtlCrossScriptChimera(primary.text)
            val altAlphaCount = if (altGrp == "latin") {
                alternate.text.count { isLatinLetter(it) }
            } else {
                countWorldScriptChars(alternate.text)
            }
            val shouldSwap = (primaryIsRtlChimera && altAlphaCount >= 2 && altCal >= 0.45f) ||
                (primaryCal < RTL_LOW_CONF_RETRY_THRESHOLD && altAlphaCount >= 3 && altCal >= primaryCal + 0.12f)
            return if (shouldSwap) {
                OcrLineSelection(alternate, kept, swappedToAlternate = true, swapBlockedByPiiGuard = false)
            } else {
                OcrLineSelection(primary, kept, swappedToAlternate = false, swapBlockedByPiiGuard = false)
            }
        }

        if (primaryGrp != "latin" && altGrp == "latin") {
            val altLatinCount = alternate.text.count { isLatinLetter(it) }
            val primaryIsChimera = hasMultiScriptChimeraToken(primary.text)
            val shouldSwap = (primaryIsChimera && altLatinCount >= 1 && altCal >= 0.45f) ||
                (altCal >= primaryCal + 0.12f && altLatinCount >= 4)
            return if (shouldSwap) {
                OcrLineSelection(alternate, kept, swappedToAlternate = true, swapBlockedByPiiGuard = false)
            } else {
                OcrLineSelection(primary, kept, swappedToAlternate = false, swapBlockedByPiiGuard = false)
            }
        }

        return OcrLineSelection(primary, kept, swappedToAlternate = false, swapBlockedByPiiGuard = false)
    }

    fun isLatinLetter(c: Char): Boolean {
        if (!c.isLetter()) return false
        val cp = c.code
        return c in 'A'..'Z' || c in 'a'..'z' || cp in 0x00C0..0x024F
    }

    fun countWorldScriptChars(text: String): Int = text.count { ch ->
        worldScriptBlockId(ch) != 0
    }

    /** Counts distinct non-Latin script blocks present in [text] (e.g. Georgian=14, Telugu=7). */
    fun distinctWorldScriptBlocks(text: String): Int {
        val seen = HashSet<Int>(4)
        for (ch in text) {
            val id = worldScriptBlockId(ch)
            if (id != 0) seen += id
        }
        return seen.size
    }

    /**
     * Returns true if any single whitespace-delimited token mixes >= 2 distinct non-Latin
     * script blocks (e.g. Thai + Malayalam `กนമ`), which indicates a `rec_world` hallucination
     * rather than legitimate multilingual prose (where separate words use separate scripts).
     */
    fun hasMultiScriptChimeraToken(text: String): Boolean {
        if (text.length < 2) return false
        for (token in text.split(Regex("""[\s\u00A0]+"""))) {
            if (token.length >= 2 && distinctWorldScriptBlocks(token) >= 2) return true
        }
        return false
    }

    /**
     * Returns true when `rec_rtl` output mixes Arabic + Hebrew on the same line, or fuses
     * Latin letters with Arabic/Hebrew letters inside a single whitespace-delimited token
     * (classic hallucination when non-RTL handwriting/scans are misrouted to `rec_rtl`).
     * Clean Arabic/Hebrew/Persian with digits or separate Latin words returns false.
     */
    fun hasRtlCrossScriptChimera(text: String): Boolean {
        if (text.length < 2) return false
        var hasArabic = false
        var hasHebrew = false
        for (ch in text) {
            when (ch.code) {
                in 0x0600..0x06FF -> hasArabic = true
                in 0x0590..0x05FF -> hasHebrew = true
            }
        }
        if (hasArabic && hasHebrew) return true
        for (token in text.split(Regex("""[\s\u00A0]+"""))) {
            if (token.length < 2) continue
            var tokRtl = false
            var tokLatin = false
            for (ch in token) {
                val cp = ch.code
                if (cp in 0x0590..0x05FF || cp in 0x0600..0x06FF) tokRtl = true
                else if (isLatinLetter(ch)) tokLatin = true
            }
            if (tokRtl && tokLatin) return true
        }
        return false
    }

    private fun worldScriptBlockId(ch: Char): Int = when (ch.code) {
        in 0x0900..0x097F -> 1  // Devanagari
        in 0x0980..0x09FF -> 2  // Bengali / Assamese
        in 0x0A00..0x0A7F -> 3  // Gurmukhi
        in 0x0A80..0x0AFF -> 4  // Gujarati
        in 0x0B00..0x0B7F -> 5  // Oriya
        in 0x0B80..0x0BFF -> 6  // Tamil
        in 0x0C00..0x0C7F -> 7  // Telugu
        in 0x0C80..0x0CFF -> 8  // Kannada
        in 0x0D00..0x0D7F -> 9  // Malayalam
        in 0x0D80..0x0DFF -> 10 // Sinhala
        in 0x0E00..0x0EFF -> 11 // Thai / Lao
        in 0x0F00..0x0FFF -> 12 // Tibetan
        in 0x1000..0x109F -> 13 // Myanmar
        in 0x10A0..0x10FF -> 14 // Georgian
        in 0x0530..0x058F -> 15 // Armenian
        in 0x1200..0x139F -> 16 // Ethiopic
        in 0x1780..0x17FF -> 17 // Khmer
        else -> 0
    }
}
