package com.veilframe.app.ocr.packs

/** All VeilFrame workflows backed by the unified OCR coordinator and pack resolver. */
enum class OcrFeatureKind(
    val requiresDocIntelligenceDirectly: Boolean,
    val benefitsFromDocIntelligenceHeuristics: Boolean,
    val isPrivacySensitive: Boolean,
    val userLabel: String,
) {
    PLAIN_OCR(false, false, false, "Plain OCR"),
    IMAGE_TO_TEXT(false, false, false, "Image to Text"),
    SEARCHABLE_PDF(false, false, false, "Searchable PDF"),
    NATIVE_PDF_TEXT(false, false, false, "Native PDF Text Extraction"),
    DOCUMENT_SCANNER(false, true, false, "Document Scanner"),
    PRIVACY_SCAN(false, false, true, "Privacy Scanner"),
    PII_REDACTION(false, false, true, "OCR-Assisted PII Redaction"),
    PDF_TO_WORD(false, true, false, "PDF to Word"),
    PDF_TO_EXCEL(true, true, false, "Scanned PDF to Excel"),
    TABLE_EXTRACTION(true, true, false, "Table Extraction"),
    FORM_EXTRACTION(true, true, false, "Form Extraction"),
    STRUCTURED_EXPORT(true, true, false, "Structured Document Export"),
}

/** One text-line observation emitted by the bundled core detector + router. */
data class OcrRouterLineObservation(
    /** `[latin, cjk, rtl, world]` probability distribution from `router.onnx`. */
    val shares: FloatArray,
    /** Line bounding-box area (px^2) used to weight body lines above tiny noisy icons. */
    val areaPx: Float,
    /** Router confidence in `[0f, 1f]`. */
    val confidence: Float = 1f,
)

data class OcrAggregatedScriptEvidence(
    val weightedLatinShare: Float,
    val weightedCjkShare: Float,
    val weightedRtlShare: Float,
    val weightedWorldShare: Float,
    val qualifiedLineCount: Int,
    val detectedScriptFamilySummary: String?,
    val requiresWorldPack: Boolean,
    val futureUnsupportedScriptsDetected: List<String>,
    val isMixedLanguage: Boolean,
    val requiresCjkPack: Boolean = false,
    val requiresRtlPack: Boolean = false,
)

data class OcrPackRequirement(
    val feature: OcrFeatureKind,
    val requiredPacks: Set<OcrPackId>,
    val missingPacks: Set<OcrPackId>,
    val reasonsByPack: Map<OcrPackId, String>,
    val detectedScriptSummary: String? = null,
    val futureUnsupportedScripts: List<String> = emptyList(),
    val structureAdvisory: DocumentStructureAssessment? = null,
    val chartDisclaimer: String? = null,
) {
    val totalMissingDownloadBytes: Long
        get() = missingPacks.sumOf { OcrPackRegistry.manifestFor(it).exactBytesTotal }
    val requiresPrompt: Boolean
        get() = missingPacks.any { OcrPackRegistry.manifestFor(it).validatedForProduction && !OcrPackRegistry.manifestFor(it).isFuturePack }
}

/**
 * Intelligent automatic model requirement detector aggregating multi-line router evidence
 * and lightweight OpenCV structure heuristics without triggering noisy single-line popups.
 */
object OcrPackRequirementDetector {
    const val MIN_LINE_CONFIDENCE = 0.55f
    const val MIN_QUALIFIED_WORLD_LINES = 2
    const val WORLD_WEIGHTED_SHARE_THRESHOLD = 0.14f
    const val STRONG_SINGLE_WORLD_LINE_SHARE = 0.85f
    const val STRONG_SINGLE_WORLD_LINE_AREA_FRAC = 0.25f
    const val UNSUPPORTED_FUTURE_SHARE_THRESHOLD = 0.25f
    const val CHART_DISCLAIMER_TEXT =
        "Figure/chart regions may be flagged as layout blocks, but chart data extraction and reconstruction are not supported."

    /**
     * Aggregates script evidence across all relevant detected lines.
     * A single low-confidence outlier prediction never triggers a download prompt.
     */
    fun aggregateRouterEvidence(observations: List<OcrRouterLineObservation>): OcrAggregatedScriptEvidence {
        val qualified = observations.filter { it.shares.size >= 4 && it.confidence >= MIN_LINE_CONFIDENCE && it.areaPx > 0f }
        if (qualified.isEmpty()) {
            return OcrAggregatedScriptEvidence(
                weightedLatinShare = 0f,
                weightedCjkShare = 0f,
                weightedRtlShare = 0f,
                weightedWorldShare = 0f,
                qualifiedLineCount = 0,
                detectedScriptFamilySummary = null,
                requiresWorldPack = false,
                futureUnsupportedScriptsDetected = emptyList(),
                isMixedLanguage = false,
            )
        }
        var totalWeight = 0.0
        var sumLat = 0.0
        var sumCjk = 0.0
        var sumRtl = 0.0
        var sumWorld = 0.0
        var worldLines = 0
        var latinLines = 0
        var cjkLines = 0
        var rtlLines = 0
        var strongWorldSingle = false

        val maxArea = qualified.sumOf { it.areaPx.toDouble() }.coerceAtLeast(1.0)
        for (obs in qualified) {
            val w = obs.areaPx.toDouble() * obs.confidence.toDouble().coerceIn(0.0, 1.0)
            totalWeight += w
            val lat = obs.shares[0].toDouble().coerceIn(0.0, 1.0)
            val cjk = obs.shares[1].toDouble().coerceIn(0.0, 1.0)
            val rtl = obs.shares[2].toDouble().coerceIn(0.0, 1.0)
            val wrd = obs.shares[3].toDouble().coerceIn(0.0, 1.0)
            sumLat += w * lat
            sumCjk += w * cjk
            sumRtl += w * rtl
            sumWorld += w * wrd
            if (wrd >= 0.45) worldLines++
            if (lat >= 0.45) latinLines++
            if (cjk >= 0.50) cjkLines++
            if (rtl >= 0.50) rtlLines++
            if (wrd >= STRONG_SINGLE_WORLD_LINE_SHARE && obs.confidence >= 0.85f &&
                (obs.areaPx.toDouble() / maxArea) >= STRONG_SINGLE_WORLD_LINE_AREA_FRAC
            ) {
                strongWorldSingle = true
            }
        }
        val denom = totalWeight.coerceAtLeast(1e-6)
        val wLat = (sumLat / denom).toFloat()
        val wCjk = (sumCjk / denom).toFloat()
        val wRtl = (sumRtl / denom).toFloat()
        val wWrd = (sumWorld / denom).toFloat()

        val requiresWorld =
            (worldLines >= MIN_QUALIFIED_WORLD_LINES && wWrd >= WORLD_WEIGHTED_SHARE_THRESHOLD) ||
                (wWrd >= 0.28f && worldLines >= 1) ||
                strongWorldSingle

        val requiresCjk = cjkLines >= 2 || wCjk >= UNSUPPORTED_FUTURE_SHARE_THRESHOLD
        val requiresRtl = rtlLines >= 2 || wRtl >= UNSUPPORTED_FUTURE_SHARE_THRESHOLD

        val detectedNonLatin = buildList {
            if (requiresWorld) add("Indian / World scripts")
            if (requiresCjk) add("CJK (Chinese/Japanese/Korean)")
            if (requiresRtl) add("RTL (Arabic/Hebrew/Persian)")
        }
        val mixed = (latinLines >= 1 && (worldLines >= 1 || cjkLines >= 1 || rtlLines >= 1)) ||
            (wLat >= 0.20f && (wWrd >= 0.14f || wCjk >= 0.20f || wRtl >= 0.20f))
        val summary = when {
            detectedNonLatin.isNotEmpty() && mixed -> "Mixed Latin + ${detectedNonLatin.joinToString(" + ")}"
            requiresWorld && detectedNonLatin.size == 1 -> "Indian / World script text"
            detectedNonLatin.isNotEmpty() -> detectedNonLatin.joinToString(" + ")
            else -> "Latin script"
        }
        return OcrAggregatedScriptEvidence(
            weightedLatinShare = wLat,
            weightedCjkShare = wCjk,
            weightedRtlShare = wRtl,
            weightedWorldShare = wWrd,
            qualifiedLineCount = qualified.size,
            detectedScriptFamilySummary = summary,
            requiresWorldPack = requiresWorld,
            futureUnsupportedScriptsDetected = emptyList(),
            isMixedLanguage = mixed,
            requiresCjkPack = requiresCjk,
            requiresRtlPack = requiresRtl,
        )
    }

    /**
     * Resolves required and missing modular packs for one operation.
     * - Direct structured features (`PDF_TO_EXCEL`, `TABLE_EXTRACTION`, `FORM_EXTRACTION`,
     *   `STRUCTURED_EXPORT`) always require `DOC_INTELLIGENCE`.
     * - Plain OCR / searchable PDF / native PDF text never require `DOC_INTELLIGENCE` unnecessarily.
     */
    fun resolveRequirements(
        feature: OcrFeatureKind,
        repository: OcrPackRepository,
        routerObservations: List<OcrRouterLineObservation> = emptyList(),
        structureAssessment: DocumentStructureAssessment? = null,
        hasReliableNativePdfText: Boolean = false,
        explicitRequestedScripts: Set<String> = emptySet(),
    ): OcrPackRequirement {
        if (feature == OcrFeatureKind.NATIVE_PDF_TEXT && hasReliableNativePdfText) {
            return OcrPackRequirement(feature, emptySet(), emptySet(), emptyMap())
        }
        val required = LinkedHashSet<OcrPackId>()
        val reasons = LinkedHashMap<OcrPackId, String>()

        if (!hasReliableNativePdfText || feature.requiresDocIntelligenceDirectly) {
            required += OcrPackId.CORE_LATIN
            reasons[OcrPackId.CORE_LATIN] = "Base text detection, script routing, and Latin OCR."
        }

        val evidence = aggregateRouterEvidence(routerObservations)
        val scriptHintNeedsWorld = explicitRequestedScripts.any {
            val s = it.trim().lowercase()
            s in setOf("hi", "bn", "as", "gu", "pa", "or", "ta", "te", "kn", "ml", "th", "devanagari", "bengali", "world", "indic")
        }
        if (evidence.requiresWorldPack || scriptHintNeedsWorld) {
            required += OcrPackId.LANG_WORLD
            reasons[OcrPackId.LANG_WORLD] = if (evidence.isMixedLanguage) {
                "Mixed Latin + Indian/World script lines detected; World pack prevents silently misreading non-Latin text."
            } else {
                "Indian or World script detected; World pack provides offline recognition for Bengali, Hindi, Assamese, Gujarati, Punjabi, Odia, Tamil, Telugu, Kannada, Malayalam, and Thai."
            }
        }
        val scriptHintNeedsCjk = explicitRequestedScripts.any {
            it.trim().lowercase() in setOf("zh", "ja", "ko", "cjk", "chinese", "japanese", "korean", "han", "hangul")
        }
        if (evidence.requiresCjkPack || scriptHintNeedsCjk) {
            required += OcrPackId.LANG_CJK
            reasons[OcrPackId.LANG_CJK] =
                "CJK script detected; CJK Language Pack adds offline recognition for Chinese, Japanese, and Korean."
        }
        val scriptHintNeedsRtl = explicitRequestedScripts.any {
            it.trim().lowercase() in setOf("ar", "he", "fa", "rtl", "arabic", "hebrew", "persian", "farsi")
        }
        if (evidence.requiresRtlPack || scriptHintNeedsRtl) {
            required += OcrPackId.LANG_RTL
            reasons[OcrPackId.LANG_RTL] =
                "RTL script detected; RTL Language Pack adds offline recognition for Arabic, Hebrew, and Persian (Persian 'ی' may decode as Arabic 'ي')."
        }

        val wantsDocIntel = feature.requiresDocIntelligenceDirectly ||
            (feature.benefitsFromDocIntelligenceHeuristics && structureAssessment?.recommendsDocIntelligencePack == true)
        if (wantsDocIntel) {
            required += OcrPackId.DOC_INTELLIGENCE
            reasons[OcrPackId.DOC_INTELLIGENCE] = if (feature.requiresDocIntelligenceDirectly) {
                "${feature.userLabel} uses LayoutNet + native TNMX E Axial Head for accurate table grids, merged cells, and form structure."
            } else {
                "Advisory layout heuristic detected ${structureAssessment?.summaryReasons?.joinToString(", ") ?: "complex structure"}. Installing adds full LayoutNet + Axial Head reconstruction."
            }
        }

        val chartDisclaimer = if (structureAssessment?.potentialChartOrFigureRegions == true) {
            CHART_DISCLAIMER_TEXT
        } else {
            null
        }

        val missing = repository.missingPacks(required, verifyHashes = false)
        return OcrPackRequirement(
            feature = feature,
            requiredPacks = required,
            missingPacks = missing,
            reasonsByPack = reasons.filterKeys { it in required },
            detectedScriptSummary = evidence.detectedScriptFamilySummary,
            futureUnsupportedScripts = evidence.futureUnsupportedScriptsDetected,
            structureAdvisory = structureAssessment,
            chartDisclaimer = chartDisclaimer,
        )
    }
}

/**
 * Aggregates missing pack requirements across all pages of a multipage document session so the
 * user receives at most ONE combined download prompt per processing session.
 */
class OcrSessionRequirementAggregator {
    private val accumulatedMissing = LinkedHashSet<OcrPackId>()
    private val reasons = LinkedHashMap<OcrPackId, String>()
    private val futureUnsupported = LinkedHashSet<String>()
    private val declinedThisSession = HashSet<OcrPackId>()
    private var lastScriptSummary: String? = null
    private var chartSeen = false

    fun record(requirement: OcrPackRequirement) {
        for (pid in requirement.missingPacks) {
            if (pid !in declinedThisSession) {
                accumulatedMissing += pid
                requirement.reasonsByPack[pid]?.let { reasons.putIfAbsent(pid, it) }
            }
        }
        futureUnsupported.addAll(requirement.futureUnsupportedScripts)
        if (requirement.detectedScriptSummary != null && requirement.detectedScriptSummary != "Latin script") {
            lastScriptSummary = requirement.detectedScriptSummary
        }
        if (requirement.chartDisclaimer != null) chartSeen = true
    }

    fun markDeclined(packIds: Set<OcrPackId>) {
        declinedThisSession.addAll(packIds)
        accumulatedMissing.removeAll(packIds)
    }

    /** Removes freshly installed packs so a resumed extraction never prompts for them again. */
    fun markInstalled(packIds: Set<OcrPackId>) {
        accumulatedMissing.removeAll(packIds)
        declinedThisSession.removeAll(packIds)
    }

    /** Reconciles accumulated pending packs against live repository state before prompting. */
    fun reconcileWithRepository(repository: OcrPackRepository) {
        accumulatedMissing.removeAll { repository.isPackInstalled(it, verifyHashes = false) }
    }

    /** Records definite missing packs discovered directly by the pipeline (never diluted by page area). */
    fun recordMissingPacks(packIds: Set<OcrPackId>, reasonByPack: Map<OcrPackId, String> = emptyMap()) {
        for (pid in packIds) {
            if (pid !in declinedThisSession && !OcrPackRegistry.manifestFor(pid).isFuturePack) {
                accumulatedMissing += pid
                reasonByPack[pid]?.let { reasons.putIfAbsent(pid, it) }
            }
        }
    }

    fun shouldPromptNow(): Boolean =
        accumulatedMissing.any {
            val m = OcrPackRegistry.manifestFor(it)
            m.validatedForProduction && !m.isFuturePack
        }

    fun buildCombinedPrompt(feature: OcrFeatureKind): OcrPackRequirement {
        val eligible = accumulatedMissing.filter {
            val m = OcrPackRegistry.manifestFor(it)
            m.validatedForProduction && !m.isFuturePack
        }.toSet()
        return OcrPackRequirement(
            feature = feature,
            requiredPacks = eligible,
            missingPacks = eligible,
            reasonsByPack = reasons.filterKeys { it in eligible },
            detectedScriptSummary = lastScriptSummary,
            futureUnsupportedScripts = futureUnsupported.toList(),
            chartDisclaimer = if (chartSeen) OcrPackRequirementDetector.CHART_DISCLAIMER_TEXT else null,
        )
    }

    fun declinedPacks(): Set<OcrPackId> = declinedThisSession.toSet()
}
