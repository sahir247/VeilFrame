package com.veilframe.app.ocr

/**
 * Processing profiles sharing the exact same OCRia-nano-1.5 (~28.97 MB) weights.
 *
 * Kept strictly decoupled from ML Kit (`pdf/operations/OcrEngine.kt`) until Phase 10
 * migration and licensing gates pass.
 */
enum class OcrProcessingProfile(
    val adaptiveMultiRes: Boolean,
    val overlappingTiling: Boolean,
    val enhancedFaintSmall: Boolean,
    val improvedRectificationPad: Boolean,
    val confidenceAwareRouting: Boolean,
    val alternateRecognizerRetry: Boolean,
    val privacySelectiveRecovery: Boolean,
    val defaultRunLayout: Boolean,
    val strictPrivacyMode: Boolean,
    val detThreshold: Float,
    val detMinScore: Float,
    val maxMultiResLongSide: Int,
) {
    /** Single-pass detection, standard recognition, layout only when explicitly requested. */
    FAST(
        adaptiveMultiRes = false,
        overlappingTiling = false,
        enhancedFaintSmall = false,
        improvedRectificationPad = false,
        confidenceAwareRouting = false,
        alternateRecognizerRetry = false,
        privacySelectiveRecovery = false,
        defaultRunLayout = false,
        strictPrivacyMode = false,
        detThreshold = 0.55f,
        detMinScore = 0.60f,
        maxMultiResLongSide = 1600,
    ),

    /** Adaptive resolution, PII-safe confidence-aware routing, secondary retry, and layout reconstruction. */
    ACCURATE(
        adaptiveMultiRes = true,
        overlappingTiling = true,
        enhancedFaintSmall = true,
        improvedRectificationPad = false,
        confidenceAwareRouting = true,
        alternateRecognizerRetry = true,
        privacySelectiveRecovery = false,
        defaultRunLayout = true,
        strictPrivacyMode = false,
        detThreshold = 0.55f,
        detMinScore = 0.60f,
        maxMultiResLongSide = 2400,
    ),

    /** PII-preserving routing/recovery, unsupported-script warnings, and fail-closed coverage. */
    PRIVACY(
        adaptiveMultiRes = true,
        overlappingTiling = true,
        enhancedFaintSmall = true,
        improvedRectificationPad = false,
        confidenceAwareRouting = true,
        alternateRecognizerRetry = true,
        privacySelectiveRecovery = true,
        defaultRunLayout = false,
        strictPrivacyMode = true,
        detThreshold = 0.55f,
        detMinScore = 0.60f,
        maxMultiResLongSide = 2560,
    ),
}

enum class OcrCoverageStatus {
    VERIFIED,
    PARTIAL,
    UNVERIFIED_FAILED,
}

data class OcrCoverageAssessment(
    val status: OcrCoverageStatus,
    val warnings: List<String>,
    val failures: List<String>,
    /** Distinct from [status]: true means OCR executed without engine/region failures. */
    val processingSucceeded: Boolean = failures.isEmpty(),
    /** Always false for heuristic OCR/PII scanning: execution success never proves zero remaining PII. */
    val residualPiiGuaranteedAbsent: Boolean = false,
    val coverageNote: String = when (status) {
        OcrCoverageStatus.VERIFIED ->
            "OCR coverage completed on detected lines; automated scanning does not prove zero remaining sensitive information."
        OcrCoverageStatus.PARTIAL ->
            "OCR coverage is partial; manual review is required before treating sensitive content as covered."
        OcrCoverageStatus.UNVERIFIED_FAILED ->
            "OCR coverage failed or detected no readable text; sensitive information may remain unscanned."
    },
)

/**
 * Evaluates whether a page OCR result qualifies for [OcrCoverageStatus.VERIFIED].
 * In [OcrProcessingProfile.PRIVACY], incomplete coverage, tile/engine failures,
 * low mean confidence, or unsupported scripts NEVER return VERIFIED.
 */
object OcrCoverageEvaluator {
    const val MIN_PRIVACY_MEAN_CONFIDENCE = 0.72f

    fun evaluate(
        profile: OcrProcessingProfile,
        detectedLineCount: Int,
        meanConfidence: Float?,
        failedRegions: Int,
        unsupportedScriptsDetected: List<String>,
    ): OcrCoverageAssessment {
        val warnings = mutableListOf<String>()
        val failures = mutableListOf<String>()

        if (unsupportedScriptsDetected.isNotEmpty()) {
            warnings += "UNSUPPORTED_SCRIPT_IN_ACTIVE_BUNDLE: ${unsupportedScriptsDetected.sorted().joinToString(",")}"
        }
        if (failedRegions > 0) {
            failures += "FAILED_REGIONS: $failedRegions"
        }
        if (detectedLineCount <= 0) {
            failures += "NO_OCR_TEXT_DETECTED"
        }

        if (failures.isNotEmpty()) {
            return OcrCoverageAssessment(
                status = OcrCoverageStatus.UNVERIFIED_FAILED,
                warnings = warnings,
                failures = failures,
                processingSucceeded = failedRegions == 0,
            )
        }

        if (profile.strictPrivacyMode) {
            val lowConf = meanConfidence == null || meanConfidence < MIN_PRIVACY_MEAN_CONFIDENCE
            if (lowConf) {
                warnings += "LOW_MEAN_CONFIDENCE: ${meanConfidence ?: Float.NaN}"
            }
            if (unsupportedScriptsDetected.isNotEmpty() || lowConf) {
                warnings += "PRIVACY_COVERAGE_PARTIAL_MANUAL_REVIEW_REQUIRED"
                return OcrCoverageAssessment(
                    status = OcrCoverageStatus.PARTIAL,
                    warnings = warnings,
                    failures = emptyList(),
                    processingSucceeded = true,
                )
            }
        }
        return OcrCoverageAssessment(
            status = OcrCoverageStatus.VERIFIED,
            warnings = warnings,
            failures = emptyList(),
            processingSucceeded = true,
        )
    }
}

/**
 * Guard preventing Latin -> World alternate-recognizer retry swaps from corrupting
 * ASCII PII tokens (Indian PAN, GSTIN, IFSC, alphanumeric IDs, emails, >=6-digit runs).
 */
object OcrPiiPreservationGuard {
    private val DIGIT_RUN = Regex("""(?:\d[\s\-]?){6,}""")
    private val PAN = Regex("""\b[A-Z]{5}\d{4}[A-Z]\b""")
    private val GSTIN = Regex("""\b\d{2}[A-Z]{5}\d{4}[A-Z][1-9A-Z]Z[0-9A-Z]\b""")
    private val IFSC = Regex("""\b[A-Z]{4}0[A-Z0-9]{6}\b""")
    private val ALNUM_ID = Regex("""\b(?=[A-Z0-9\-]*[A-Z])(?=[A-Z0-9\-]*\d)[A-Z0-9][A-Z0-9\-]{5,}\b""")
    private val EMAIL = Regex("""[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}""")
    private val NON_DIGIT = Regex("""\D+""")
    private val NON_ALNUM = Regex("""[^A-Z0-9]""")
    private val NON_EMAIL_CHARS = Regex("""[^A-Z0-9@._%+\-]""")

    fun extractProtectedAsciiPii(text: String): List<String> {
        val out = LinkedHashSet<String>()
        for (pat in listOf(EMAIL, GSTIN, PAN, IFSC, ALNUM_ID)) {
            pat.findAll(text).forEach { out.add(it.value) }
        }
        DIGIT_RUN.findAll(text).forEach { match ->
            val digits = NON_DIGIT.replace(match.value, "")
            if (digits.length >= 6) out.add(digits)
        }
        return out.toList()
    }

    fun preservesProtectedAsciiPii(
        originalText: String,
        alternateText: String,
        alternateConfidence: Float,
        originalConfidence: Float,
    ): Boolean {
        val origDigits = NON_DIGIT.replace(originalText, "")
        val altDigits = NON_DIGIT.replace(alternateText, "")
        if (origDigits.length >= 6 && origDigits !in altDigits) return false
        if ("@" in originalText && ("@" !in alternateText || alternateConfidence < originalConfidence)) return false

        val altUpper = alternateText.uppercase()
        val altCompactEmail = NON_EMAIL_CHARS.replace(altUpper, "")
        val altAlnum = NON_ALNUM.replace(altUpper, "")

        for (tok in extractProtectedAsciiPii(originalText)) {
            when {
                tok.all { it.isDigit() } -> if (tok !in altDigits) return false
                "@" in tok -> if (tok.uppercase() !in altCompactEmail || alternateConfidence < originalConfidence) return false
                else -> {
                    val norm = tok.uppercase().replace("-", "")
                    if (norm !in altAlnum) return false
                }
            }
        }
        return true
    }

    /** Extracts strict structured ASCII PII tokens (email, GSTIN, PAN, IFSC) normalized uppercase. */
    fun extractStrictStructuredAsciiPii(text: String): Set<String> {
        val out = LinkedHashSet<String>()
        val upper = text.uppercase()
        for (pat in listOf(EMAIL, GSTIN, PAN, IFSC)) {
            pat.findAll(upper).forEach { out.add(it.value) }
        }
        return out
    }

    /**
     * Allows a high-confidence alternate hypothesis (e.g. `rec_world`) to replace a primary
     * hypothesis when it restores 1–2 dropped characters of a strict structured ASCII PII token
     * (PAN, GSTIN, IFSC, or email) without altering digits or losing any existing strict PII.
     */
    fun upgradesIncompleteStructuredAsciiPii(
        originalText: String,
        alternateText: String,
        originalConfidence: Float,
        alternateConfidence: Float,
    ): Boolean {
        if (alternateConfidence < 0.85f || alternateConfidence < originalConfidence - 0.08f) return false
        val origDigits = NON_DIGIT.replace(originalText, "")
        val altDigits = NON_DIGIT.replace(alternateText, "")
        if (origDigits != altDigits) return false

        val origStrict = extractStrictStructuredAsciiPii(originalText)
        val altStrict = extractStrictStructuredAsciiPii(alternateText)
        if (!altStrict.containsAll(origStrict)) return false
        val gained = altStrict - origStrict
        if (gained.isEmpty()) return false

        val origTokens = originalText.uppercase().split(Regex("""[\s,;:()\[\]|/"']+"""))
            .map { it.trim('.', '-') }
            .filter { it.length >= 4 }
        return gained.any { fullTok ->
            origTokens.any { shortTok ->
                val diff = fullTok.length - shortTok.length
                diff in 1..2 && isSubsequence(shortTok, fullTok)
            }
        }
    }

    private fun isSubsequence(needle: String, haystack: String): Boolean {
        var ni = 0
        var hi = 0
        while (ni < needle.length && hi < haystack.length) {
            if (needle[ni] == haystack[hi]) ni++
            hi++
        }
        return ni == needle.length
    }
}

/** One candidate recognition output preserved with coordinates & provenance for multi-hypothesis PII scanning (P2). */
data class OcrTextHypothesis(
    val text: String,
    val confidence: Float,
    val source: String,
    val pageNumber: Int = 1,
    val routeGroup: String = "",
    val reason: String = "primary",
    val bboxPx: OcrBenchmarkBox? = null,
    val bboxPt: OcrBenchmarkBox? = null,
    val quadPx: List<Pair<Float, Float>> = emptyList(),
)

data class OcrDetectedPiiToken(
    val lineIndex: Int,
    val token: String,
    val confidence: Float,
    val source: String,
    val pageNumber: Int = 1,
    val routeGroup: String = "",
    val reason: String = "primary",
    val bboxPx: OcrBenchmarkBox? = null,
    val bboxPt: OcrBenchmarkBox? = null,
    val quadPx: List<Pair<Float, Float>> = emptyList(),
    val hypothesisSources: List<String> = listOf(source),
)

/**
 * Analyzes ALL plausible hypotheses per line so alternate-recognizer swaps or QDQ
 * rounding perturbations can never silently drop sensitive ASCII PII tokens.
 * Retains best-confidence geometry and the union of agreeing hypothesis provenance tags.
 */
object OcrMultiHypothesisPiiAnalyzer {
    private const val MIN_GENERAL_HYPOTHESIS_CONF = 0.45f
    private val NORM = Regex("""[^A-Z0-9@._%+\-]""")

    fun collectAcrossHypotheses(lineHypotheses: List<List<OcrTextHypothesis>>): List<OcrDetectedPiiToken> {
        val best = LinkedHashMap<Pair<Int, String>, OcrDetectedPiiToken>()
        lineHypotheses.forEachIndexed { lineIdx, hyps ->
            for (h in hyps) {
                val tokens = OcrPiiPreservationGuard.extractProtectedAsciiPii(h.text)
                if (h.confidence < MIN_GENERAL_HYPOTHESIS_CONF && tokens.isEmpty()) continue
                for (tok in tokens) {
                    val key = lineIdx to NORM.replace(tok.uppercase(), "")
                    val prev = best[key]
                    if (prev == null) {
                        best[key] = OcrDetectedPiiToken(
                            lineIndex = lineIdx,
                            token = tok,
                            confidence = h.confidence,
                            source = h.source,
                            pageNumber = h.pageNumber,
                            routeGroup = h.routeGroup,
                            reason = h.reason,
                            bboxPx = h.bboxPx,
                            bboxPt = h.bboxPt,
                            quadPx = h.quadPx,
                            hypothesisSources = listOf(h.source),
                        )
                    } else {
                        val sources = if (h.source in prev.hypothesisSources) {
                            prev.hypothesisSources
                        } else {
                            prev.hypothesisSources + h.source
                        }
                        if (h.confidence > prev.confidence) {
                            best[key] = prev.copy(
                                token = tok,
                                confidence = h.confidence,
                                source = h.source,
                                pageNumber = h.pageNumber,
                                routeGroup = h.routeGroup.ifEmpty { prev.routeGroup },
                                reason = h.reason,
                                bboxPx = h.bboxPx ?: prev.bboxPx,
                                bboxPt = h.bboxPt ?: prev.bboxPt,
                                quadPx = h.quadPx.ifEmpty { prev.quadPx },
                                hypothesisSources = sources,
                            )
                        } else {
                            best[key] = prev.copy(
                                bboxPx = prev.bboxPx ?: h.bboxPx,
                                bboxPt = prev.bboxPt ?: h.bboxPt,
                                quadPx = prev.quadPx.ifEmpty { h.quadPx },
                                hypothesisSources = sources,
                            )
                        }
                    }
                }
            }
        }
        return best.values.toList()
    }
}
