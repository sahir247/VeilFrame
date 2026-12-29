package com.veilframe.app.ocr

import android.annotation.SuppressLint
import android.content.Context
import com.veilframe.app.cv.core.CvRuntime
import com.veilframe.app.ocr.packs.DocumentStructureAssessment
import com.veilframe.app.ocr.packs.OcrFeatureKind
import com.veilframe.app.ocr.packs.OcrPackDownloadManager
import com.veilframe.app.ocr.packs.OcrPackId
import com.veilframe.app.ocr.packs.OcrPackRequirement
import com.veilframe.app.ocr.packs.OcrPackRequirementDetector
import com.veilframe.app.ocr.packs.OcrPackRepository
import com.veilframe.app.ocr.packs.OcrPendingOperationStore
import com.veilframe.app.ocr.packs.OcrRouterLineObservation
import java.io.File

/**
 * Backend selection enum for VeilFrame's unified OCR abstraction.
 *
 * [ML_KIT_ACTIVE] remains the production default until BOTH [OcrBackendCoordinator.MIGRATION_GATES_PASSED]
 * and [OcrBackendCoordinator.LEGAL_DISTRIBUTION_CLEARED] are verified true.
 */
enum class OcrBackendKind {
    ML_KIT_ACTIVE,
    OCRIA_OPENCV51,
}

sealed class OcrBackendAvailability {
    data object Ready : OcrBackendAvailability()

    data class Unavailable(
        val reason: String,
        val missingOrMismatchedFiles: List<String> = emptyList(),
    ) : OcrBackendAvailability()

    data class UnsupportedScript(
        val script: String,
        val reason: String,
    ) : OcrBackendAvailability()

    data class InitFailed(
        val reason: String,
    ) : OcrBackendAvailability()
}

data class OcrBackendResolution(
    val selected: OcrBackendKind,
    val availability: OcrBackendAvailability,
    val warnings: List<String> = emptyList(),
)

/**
 * Single authoritative coordinator shared by PDF OCR, PDF text extraction, privacy scanning,
 * and future Document Scanner / Office OCR callers.
 *
 * Guarantees:
 * - Zero duplicate [OcrNativeOcriaSessionManager] instances (reference-counted shared owner).
 * - Native embedded PDF text is always preferred over OCR when present.
 * - Explicit model-availability, init-failure, cancellation, and unsupported-script states.
 * - Keeps ML Kit active until P1/P6 accuracy/privacy gates and P8 legal clearance pass.
 */
object OcrBackendCoordinator {
    /** Set true ONLY after independent physical-device P1/P2/P3/P4 gates pass. */
    const val MIGRATION_GATES_PASSED: Boolean = false

    /** Set true once the repository owner confirms OCRia distribution clearance (Attachment A §2(c) + GPL-3.0). */
    const val LEGAL_DISTRIBUTION_CLEARED: Boolean = true

    private val UNSUPPORTED_IN_28MB_BUNDLE = setOf(
        "CHINESE", "JAPANESE", "KOREAN", "CJK", "HANGUL", "ARABIC", "HEBREW", "RTL",
    )

    private val EXPECTED_CORE_SIZES: Map<OcrModelSlot, Long> = mapOf(
        OcrModelSlot.DETECTOR to OcrCandidateManifest28Mb.DET_FP32_BYTES,
        OcrModelSlot.ROUTER to OcrCandidateManifest28Mb.ROUTER_FP32_BYTES,
        OcrModelSlot.REC_LATIN to OcrCandidateManifest28Mb.REC_LATIN_QDQ_BYTES,
        OcrModelSlot.REC_WORLD to OcrCandidateManifest28Mb.REC_WORLD_QDQ_BYTES,
        OcrModelSlot.TABLENET to OcrCandidateManifest28Mb.TABLENET_E_ATTN_FFN_INT8_BYTES,
        OcrModelSlot.AXIAL_TNMX to OcrCandidateManifest28Mb.AXIAL_TNMX_E_BYTES,
    )

    private val sessionLock = Any()
    private var sharedSession: OcrNativeOcriaSessionManager? = null
    private var sharedModelsDir: File? = null
    private var sessionRefCount: Int = 0
    // Both singletons are constructed strictly with context.applicationContext below.
    @SuppressLint("StaticFieldLeak")
    @Volatile private var sharedPackRepo: OcrPackRepository? = null
    @SuppressLint("StaticFieldLeak")
    @Volatile private var sharedPackDownloader: OcrPackDownloadManager? = null
    /** Process-scoped thermal scheduler preserving cooldown/hysteresis across pages & sessions. */
    val sharedThermalScheduler: OcrThermalThreadScheduler = OcrThermalThreadScheduler()

    fun packRepository(context: Context): OcrPackRepository =
        sharedPackRepo ?: synchronized(this) {
            sharedPackRepo ?: OcrPackRepository(context.applicationContext).also { sharedPackRepo = it }
        }

    fun packDownloadManager(context: Context): OcrPackDownloadManager =
        sharedPackDownloader ?: synchronized(this) {
            sharedPackDownloader ?: OcrPackDownloadManager(
                context = context.applicationContext,
                repository = packRepository(context.applicationContext),
                userAgent = com.veilframe.app.util.AppVersionProvider.getUserAgent(context.applicationContext),
            ).also { sharedPackDownloader = it }
        }

    fun pendingOperationStore(context: Context): OcrPendingOperationStore =
        OcrPendingOperationStore(context.applicationContext)

    /**
     * Unified modular pack requirement resolver across all VeilFrame OCR/Word/Excel/PII tools.
     */
    fun resolveFeatureCapabilities(
        context: Context,
        feature: OcrFeatureKind,
        routerObservations: List<OcrRouterLineObservation> = emptyList(),
        structureAssessment: DocumentStructureAssessment? = null,
        hasReliableNativePdfText: Boolean = false,
        explicitRequestedScripts: Set<String> = emptySet(),
    ): OcrPackRequirement = OcrPackRequirementDetector.resolveRequirements(
        feature = feature,
        repository = packRepository(context),
        routerObservations = routerObservations,
        structureAssessment = structureAssessment,
        hasReliableNativePdfText = hasReliableNativePdfText,
        explicitRequestedScripts = explicitRequestedScripts,
    )

    /**
     * Privacy-safe partial assessment: NEVER returns [OcrCoverageStatus.VERIFIED] when required
     * modular packs are missing or unvalidated scripts were detected, and ALWAYS keeps
     * `residualPiiGuaranteedAbsent = false`.
     */
    fun evaluatePartialPrivacyAssessment(
        profile: OcrProcessingProfile,
        detectedLineCount: Int,
        meanConfidence: Float?,
        failedRegions: Int,
        missingPacks: Set<OcrPackId>,
        futureUnsupportedScripts: List<String>,
    ): OcrCoverageAssessment {
        val base = OcrCoverageEvaluator.evaluate(
            profile = profile,
            detectedLineCount = detectedLineCount,
            meanConfidence = meanConfidence,
            failedRegions = failedRegions,
            unsupportedScriptsDetected = futureUnsupportedScripts,
        )
        if (missingPacks.isEmpty()) return base
        val extraWarn = "MISSING_OCR_PACKS: ${missingPacks.sortedBy { it.id }.joinToString(",") { it.id }}"
        val mergedStatus = if (base.status == OcrCoverageStatus.VERIFIED) {
            OcrCoverageStatus.PARTIAL
        } else {
            base.status
        }
        return base.copy(
            status = mergedStatus,
            warnings = base.warnings + extraWarn,
            residualPiiGuaranteedAbsent = false,
            coverageNote = "Scan incomplete because optional pack(s) are not installed ($extraWarn); manual review is required and remaining sensitive content cannot be ruled out.",
        )
    }

    fun defaultBackend(): OcrBackendKind =
        if (MIGRATION_GATES_PASSED && LEGAL_DISTRIBUTION_CLEARED) {
            OcrBackendKind.OCRIA_OPENCV51
        } else {
            OcrBackendKind.ML_KIT_ACTIVE
        }

    /** Always prefer native embedded PDF text streams over raster OCR when non-blank. */
    fun preferNativePdfText(embeddedText: String): Boolean = embeddedText.isNotBlank()

    fun isScriptSupportedByActiveOcriaBundle(scriptName: String): Boolean =
        scriptName.trim().uppercase() !in UNSUPPORTED_IN_28MB_BUNDLE

    fun checkOcriaBundleAvailability(
        modelsDir: File?,
        requireNativeRuntime: Boolean = true,
    ): OcrBackendAvailability {
        if (modelsDir == null || !modelsDir.isDirectory) {
            return OcrBackendAvailability.Unavailable(
                reason = "OCRia model directory is absent or not provisioned",
            )
        }
        val bad = mutableListOf<String>()
        for ((slot, expectedBytes) in EXPECTED_CORE_SIZES) {
            val f = OcrV152BundleFiles.fileFor(modelsDir, slot)
            if (!f.isFile || f.length() != expectedBytes) {
                bad += "${f.name}(actual=${if (f.isFile) f.length() else -1},expected=$expectedBytes)"
            }
        }
        if (bad.isNotEmpty()) {
            return OcrBackendAvailability.Unavailable(
                reason = "OCRia v1.5.2 locked bundle incomplete or size-mismatched",
                missingOrMismatchedFiles = bad,
            )
        }
        if (requireNativeRuntime && !CvRuntime.isNativeAvailable) {
            return OcrBackendAvailability.InitFailed("OpenCV 5.1 native runtime unavailable")
        }
        return OcrBackendAvailability.Ready
    }

    /**
     * Resolves backend selection explicitly without hiding missing models or unsupported scripts.
     * Note: [OcrBackendKind.ML_KIT_ACTIVE] stays active whenever [requested] is null or ML Kit.
     */
    fun resolveBackend(
        requested: OcrBackendKind? = null,
        modelsDir: File? = null,
        scriptName: String? = null,
        requireNativeRuntime: Boolean = true,
    ): OcrBackendResolution {
        val target = requested ?: defaultBackend()
        if (target == OcrBackendKind.ML_KIT_ACTIVE) {
            return OcrBackendResolution(
                selected = OcrBackendKind.ML_KIT_ACTIVE,
                availability = OcrBackendAvailability.Ready,
            )
        }
        val warnings = mutableListOf<String>()
        if (!LEGAL_DISTRIBUTION_CLEARED) {
            warnings += "OCRIA_LEGAL_CLEARANCE_PENDING: local engineering evaluation only"
        }
        if (!MIGRATION_GATES_PASSED) {
            warnings += "OCRIA_MIGRATION_GATES_PENDING: do not treat as production default"
        }
        if (scriptName != null && !isScriptSupportedByActiveOcriaBundle(scriptName)) {
            return OcrBackendResolution(
                selected = OcrBackendKind.OCRIA_OPENCV51,
                availability = OcrBackendAvailability.UnsupportedScript(
                    script = scriptName,
                    reason = "Script '$scriptName' requires optional downloadable pack lang_cjk/lang_rtl (not inside the locked 28,938,689 B active bundle)",
                ),
                warnings = warnings,
            )
        }
        val avail = checkOcriaBundleAvailability(modelsDir, requireNativeRuntime)
        return OcrBackendResolution(
            selected = OcrBackendKind.OCRIA_OPENCV51,
            availability = avail,
            warnings = warnings,
        )
    }

    /** Reference-counted shared session acquisition preventing duplicate OCRia model arenas. */
    fun acquireSharedSession(
        modelsDir: File,
        sequentialStageRelease: Boolean = true,
        packRepository: OcrPackRepository? = null,
    ): OcrNativeOcriaSessionManager {
        synchronized(sessionLock) {
            val canonical = modelsDir.canonicalFile
            val existing = sharedSession
            if (existing != null && sharedModelsDir == canonical) {
                sessionRefCount++
                return existing
            }
            check(existing == null || sessionRefCount == 0) {
                "Another OCRia session is actively in use for ${sharedModelsDir?.path}; close it before switching model directories"
            }
            existing?.close()
            val created = OcrNativeOcriaSessionManager(
                modelsDir = canonical,
                sequentialStageRelease = sequentialStageRelease,
                packRepository = packRepository,
                thermalScheduler = sharedThermalScheduler,
            )
            sharedSession = created
            sharedModelsDir = canonical
            sessionRefCount = 1
            return created
        }
    }

    /** True when sequential stage release + allocator purge is preferred for constrained devices. */
    fun shouldPreferSequential(availableRamMib: Long, strictMemoryTarget: Boolean = true): Boolean =
        OcrMemoryBudget.shouldUseSequentialStageRelease(availableRamMib, strictMemoryTarget = strictMemoryTarget)

    /**
     * Scoped, reference-counted lease around the single shared [OcrNativeOcriaSessionManager].
     * Guarantees release in `finally` even on cancellation or exception.
     */
    inline fun <T> withSharedSession(
        modelsDir: File,
        sequentialStageRelease: Boolean = true,
        packRepository: OcrPackRepository? = null,
        block: (OcrNativeOcriaSessionManager) -> T,
    ): T {
        val session = acquireSharedSession(modelsDir, sequentialStageRelease = sequentialStageRelease, packRepository = packRepository)
        return try {
            block(session)
        } finally {
            releaseSharedSession(session)
        }
    }

    fun releaseSharedSession(session: OcrNativeOcriaSessionManager) {
        val toClose: OcrNativeOcriaSessionManager? = synchronized(sessionLock) {
            if (sharedSession !== session) return
            sessionRefCount = (sessionRefCount - 1).coerceAtLeast(0)
            if (sessionRefCount == 0) {
                val closing = sharedSession
                sharedSession = null
                sharedModelsDir = null
                closing
            } else {
                null
            }
        }
        toClose?.close()
    }

    internal fun activeRefCountForTest(): Int = synchronized(sessionLock) { sessionRefCount }
}
