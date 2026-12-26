package com.veilframe.app.ocr.packs

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Modular OCRia-nano-v1.5.2 pack identifiers.
 *
 * The 3 validated packs (`CORE_LATIN`, `LANG_WORLD`, `DOC_INTELLIGENCE`) sum to exactly
 * `28,938,689 B` (matching the locked candidate manifest byte-for-byte).
 * `LANG_CJK` and `LANG_RTL` are validated optional downloadable packs kept outside the locked
 * `28,938,689 B` 3-pack active bundle.
 */
enum class OcrPackId(val id: String) {
    CORE_LATIN("core_latin"),
    LANG_WORLD("lang_world"),
    DOC_INTELLIGENCE("doc_intelligence"),
    LANG_CJK("lang_cjk"),
    LANG_RTL("lang_rtl"),
    ;

    companion object {
        fun fromId(raw: String): OcrPackId? = entries.firstOrNull { it.id == raw.trim() }
    }
}

/** Explicit lifecycle states required for every modular OCR pack. */
enum class OcrPackState {
    NOT_INSTALLED,
    DOWNLOADING,
    PAUSED,
    VERIFYING,
    INSTALLED,
    INCOMPATIBLE,
    CORRUPTED,
    FAILED,
    UPDATE_AVAILABLE,
}

enum class OcrArtifactRole {
    DETECTOR,
    DETECTOR_META,
    ROUTER,
    RECOGNIZER,
    CHARSET,
    RECOGNIZER_META,
    LAYOUT_NET,
    AXIAL_HEAD,
}

data class OcrPackArtifact(
    val fileName: String,
    val exactBytes: Long,
    val sha256: String,
    val role: OcrArtifactRole,
    val downloadUrl: String = "",
    val fallbackUrl: String = "",
) {
    init {
        require(OcrPackManifestValidator.isSafeRelativeFileName(fileName)) {
            "Unsafe OCR pack artifact filename: $fileName"
        }
        require(exactBytes > 0L) { "Artifact byte size must be positive: $fileName" }
        require(OcrPackManifestValidator.isValidSha256(sha256)) { "Invalid SHA-256 for $fileName" }
    }
}

/**
 * Versioned manifest for one modular OCR pack.
 *
 * [licenseDistributionCleared] reflects the owner-confirmed clearance status matching
 * [com.veilframe.app.ocr.OcrBackendCoordinator.LEGAL_DISTRIBUTION_CLEARED]. Production OCR
 * backend switching remains gated behind `MIGRATION_GATES_PASSED = false`.
 */
data class OcrPackManifest(
    val packId: OcrPackId,
    val displayName: String,
    val description: String,
    val version: String,
    val modelGeneration: String,
    val engineMinVersion: String,
    val requiredCompanionPacks: List<OcrPackId>,
    val artifacts: List<OcrPackArtifact>,
    val dictionaryCompatId: String,
    val precisionSummary: String,
    val licenseId: String,
    val licenseDistributionCleared: Boolean,
    val downloadSource: String,
    val supportedScripts: List<String>,
    val capabilities: List<String>,
    val isOptional: Boolean,
    val isBundledByDefault: Boolean,
    val isFuturePack: Boolean,
    val validatedForProduction: Boolean,
) {
    val exactBytesTotal: Long get() = artifacts.sumOf { it.exactBytes }

    fun toJson(): JSONObject = JSONObject().apply {
        put("packId", packId.id)
        put("displayName", displayName)
        put("description", description)
        put("version", version)
        put("modelGeneration", modelGeneration)
        put("engineMinVersion", engineMinVersion)
        put("requiredCompanionPacks", JSONArray(requiredCompanionPacks.map { it.id }))
        put(
            "artifacts",
            JSONArray().apply {
                for (a in artifacts) {
                    put(
                        JSONObject().apply {
                            put("fileName", a.fileName)
                            put("exactBytes", a.exactBytes)
                            put("sha256", a.sha256)
                            put("role", a.role.name)
                            put("downloadUrl", a.downloadUrl)
                            put("fallbackUrl", a.fallbackUrl)
                        },
                    )
                }
            },
        )
        put("dictionaryCompatId", dictionaryCompatId)
        put("precisionSummary", precisionSummary)
        put("licenseId", licenseId)
        put("licenseDistributionCleared", licenseDistributionCleared)
        put("downloadSource", downloadSource)
        put("supportedScripts", JSONArray(supportedScripts))
        put("capabilities", JSONArray(capabilities))
        put("isOptional", isOptional)
        put("isBundledByDefault", isBundledByDefault)
        put("isFuturePack", isFuturePack)
        put("validatedForProduction", validatedForProduction)
    }
}

sealed class OcrManifestValidationResult {
    data class Valid(val manifest: OcrPackManifest) : OcrManifestValidationResult()
    data class Invalid(val reason: String, val incompatible: Boolean = false) : OcrManifestValidationResult()
}

object OcrPackManifestValidator {
    const val SUPPORTED_MODEL_GENERATION = "ocria-nano-1.5.2"
    const val CURRENT_ENGINE_VERSION = "opencv-5.1.0-qdq-arm64-v1"
    const val HF_COMMIT = "a3663803aa9d5b18a04cd1b4cd6177931c4e06d2"
    const val UPSTREAM_BASE_URL = "https://huggingface.co/llamaindex/OCRia-nano/resolve/$HF_COMMIT"
    const val GITHUB_RELEASE_TAG = "ocria-models-v1.5.2"
    const val GITHUB_RELEASE_BASE_URL =
        "https://github.com/sahir247/VeilFrame/releases/download/$GITHUB_RELEASE_TAG"

    private val SHA256_REGEX = Regex("^[0-9a-fA-F]{64}$")
    private val SAFE_NAME_REGEX = Regex("^[A-Za-z0-9._\\-]+$")

    fun isValidSha256(value: String): Boolean = SHA256_REGEX.matches(value.trim())

    /** Strict single-segment relative filename guard blocking path traversal and control chars. */
    fun isSafeRelativeFileName(name: String): Boolean {
        if (name.isBlank() || name.length > 128) return false
        if (name == "." || name == ".." || name.contains("..")) return false
        if (name.contains('/') || name.contains('\\') || name.contains('\u0000')) return false
        return SAFE_NAME_REGEX.matches(name)
    }

    fun isEngineCompatible(manifest: OcrPackManifest, engineVersion: String = CURRENT_ENGINE_VERSION): Boolean {
        return manifest.modelGeneration == SUPPORTED_MODEL_GENERATION &&
            manifest.engineMinVersion == engineVersion
    }

    fun parseAndValidate(json: String, expectedEngineVersion: String = CURRENT_ENGINE_VERSION): OcrManifestValidationResult {
        return try {
            val obj = JSONObject(json)
            val packId = OcrPackId.fromId(obj.getString("packId"))
                ?: return OcrManifestValidationResult.Invalid("Unknown packId")
            val generation = obj.getString("modelGeneration")
            val minEngine = obj.getString("engineMinVersion")
            if (generation != SUPPORTED_MODEL_GENERATION || minEngine != expectedEngineVersion) {
                return OcrManifestValidationResult.Invalid(
                    "Incompatible pack (generation=$generation, engine=$minEngine, expected=$expectedEngineVersion)",
                    incompatible = true,
                )
            }
            val artifactsJson = obj.getJSONArray("artifacts")
            if (artifactsJson.length() == 0) {
                return OcrManifestValidationResult.Invalid("Manifest has no artifacts")
            }
            val artifacts = mutableListOf<OcrPackArtifact>()
            val seenNames = HashSet<String>()
            for (i in 0 until artifactsJson.length()) {
                val a = artifactsJson.getJSONObject(i)
                val fileName = a.getString("fileName")
                if (!isSafeRelativeFileName(fileName) || !seenNames.add(fileName)) {
                    return OcrManifestValidationResult.Invalid("Unsafe or duplicate artifact filename: $fileName")
                }
                val bytes = a.getLong("exactBytes")
                val sha = a.getString("sha256").lowercase(java.util.Locale.ROOT)
                if (bytes <= 0L || !isValidSha256(sha)) {
                    return OcrManifestValidationResult.Invalid("Invalid size or SHA-256 for $fileName")
                }
                val role = runCatching { OcrArtifactRole.valueOf(a.getString("role")) }.getOrNull()
                    ?: return OcrManifestValidationResult.Invalid("Unknown artifact role in $fileName")
                artifacts += OcrPackArtifact(
                    fileName = fileName,
                    exactBytes = bytes,
                    sha256 = sha,
                    role = role,
                    downloadUrl = a.optString("downloadUrl", ""),
                    fallbackUrl = a.optString("fallbackUrl", ""),
                )
            }
            val companions = mutableListOf<OcrPackId>()
            val compArr = obj.optJSONArray("requiredCompanionPacks")
            if (compArr != null) {
                for (i in 0 until compArr.length()) {
                    val cid = OcrPackId.fromId(compArr.getString(i))
                        ?: return OcrManifestValidationResult.Invalid("Unknown companion packId", incompatible = true)
                    companions += cid
                }
            }
            fun readStrings(key: String): List<String> {
                val arr = obj.optJSONArray(key) ?: return emptyList()
                return (0 until arr.length()).map { arr.getString(it) }
            }
            OcrManifestValidationResult.Valid(
                OcrPackManifest(
                    packId = packId,
                    displayName = obj.getString("displayName"),
                    description = obj.optString("description", ""),
                    version = obj.getString("version"),
                    modelGeneration = generation,
                    engineMinVersion = minEngine,
                    requiredCompanionPacks = companions,
                    artifacts = artifacts,
                    dictionaryCompatId = obj.getString("dictionaryCompatId"),
                    precisionSummary = obj.optString("precisionSummary", ""),
                    licenseId = obj.optString("licenseId", "UNRESOLVED"),
                    licenseDistributionCleared = obj.optBoolean("licenseDistributionCleared", false),
                    downloadSource = obj.optString("downloadSource", ""),
                    supportedScripts = readStrings("supportedScripts"),
                    capabilities = readStrings("capabilities"),
                    isOptional = obj.optBoolean("isOptional", true),
                    isBundledByDefault = obj.optBoolean("isBundledByDefault", false),
                    isFuturePack = obj.optBoolean("isFuturePack", false),
                    validatedForProduction = obj.optBoolean("validatedForProduction", false),
                ),
            )
        } catch (e: Exception) {
            OcrManifestValidationResult.Invalid("Malformed pack manifest: ${e.message}")
        }
    }
}

/**
 * Authoritative registry for the locked `28,938,689 B` OCRia-nano-v1.5.2 modular packs
 * plus validated optional CJK/RTL downloadable language packs.
 *
 * Byte totals verified against `scratch/ocria_eval/candidate_v152_28_9mb_manifest.json`:
 * - `CORE_LATIN`:       `6,914,110 B` (`6.91 MB` decimal)
 * - `LANG_WORLD`:      `11,041,804 B` (`11.04 MB` decimal)
 * - `DOC_INTELLIGENCE`:`10,982,775 B` (`10.98 MB` decimal)
 * - Combined exact:    `28,938,689 B` (`28.939 MB` decimal)
 */
object OcrPackRegistry {
    const val LOCKED_COMBINED_BYTES = 28_938_689L
    const val ASSET_CORE_DIR = "ocria_models/core_latin"
    private const val BASE = OcrPackManifestValidator.UPSTREAM_BASE_URL
    private const val GH_BASE = OcrPackManifestValidator.GITHUB_RELEASE_BASE_URL

    val CORE_LATIN = OcrPackManifest(
        packId = OcrPackId.CORE_LATIN,
        displayName = "Built-in Latin OCR",
        description = "Offline text detector, script/orientation router, and Latin recognizer (European scripts + digits).",
        version = "1.5.2",
        modelGeneration = OcrPackManifestValidator.SUPPORTED_MODEL_GENERATION,
        engineMinVersion = OcrPackManifestValidator.CURRENT_ENGINE_VERSION,
        requiredCompanionPacks = emptyList(),
        artifacts = listOf(
            OcrPackArtifact(
                fileName = "det.onnx",
                exactBytes = 1_841_589L,
                sha256 = "d25798f552d3a8f593d569ebfe4abc0b51b4f546e77dc310dbe49148b1efc3a0",
                role = OcrArtifactRole.DETECTOR,
                downloadUrl = "$GH_BASE/det.onnx",
                fallbackUrl = "$BASE/det.onnx",
            ),
            OcrPackArtifact(
                fileName = "det.meta.json",
                exactBytes = 17L,
                sha256 = "ada6b3c5de0800eb43fa81dbec714d47cd2a712a22952ef23cf38c805b27350e",
                role = OcrArtifactRole.DETECTOR_META,
                downloadUrl = "$GH_BASE/det.meta.json",
                fallbackUrl = "$BASE/det.meta.json",
            ),
            OcrPackArtifact(
                fileName = "router.onnx",
                exactBytes = 159_029L,
                sha256 = "daccb2e3ce3891b7cb95037ada3861e05fd288d7678d2a1e662d9483e04dd361",
                role = OcrArtifactRole.ROUTER,
                downloadUrl = "$GH_BASE/router.onnx",
                fallbackUrl = "$BASE/router.onnx",
            ),
            OcrPackArtifact(
                fileName = "rec_latin.onnx",
                exactBytes = 4_908_333L,
                sha256 = "98c4d195af6f9926c96ee0d7c87f5d0dea77f9b868ffb5cba79a616fc5483cc8",
                role = OcrArtifactRole.RECOGNIZER,
                downloadUrl = "$GH_BASE/rec_latin.onnx",
                fallbackUrl = "$BASE/rec_latin.onnx",
            ),
            OcrPackArtifact(
                fileName = "rec_latin.charset.json",
                exactBytes = 5_106L,
                sha256 = "28750343723775058ac5f5455bca5d23bd31a9f93d887ae70260e3ac029988d0",
                role = OcrArtifactRole.CHARSET,
                downloadUrl = "$GH_BASE/rec_latin.charset.json",
                fallbackUrl = "$BASE/rec_latin.charset.json",
            ),
            OcrPackArtifact(
                fileName = "rec_latin.meta.json",
                exactBytes = 36L,
                sha256 = "955ab1af09fed77c7da9449693e4a1aab79ca50c9fb258a4c431e9acec0e21dd",
                role = OcrArtifactRole.RECOGNIZER_META,
                downloadUrl = "$GH_BASE/rec_latin.meta.json",
                fallbackUrl = "$BASE/rec_latin.meta.json",
            ),
        ),
        dictionaryCompatId = "ocria-latin-v1.5.2",
        precisionSummary = "FP32 detector + FP32 router + QDQ INT8 Latin recognizer",
        licenseId = "OCRia-nano-License (distribution cleared by repository owner; Attachment A terms apply)",
        licenseDistributionCleared = true,
        downloadSource = GH_BASE,
        supportedScripts = listOf("Latin", "English", "German", "Spanish", "French", "Greek", "Cyrillic*"),
        capabilities = listOf("Offline text detection", "Script & 180° routing", "Latin OCR", "Searchable PDF"),
        isOptional = false,
        isBundledByDefault = true,
        isFuturePack = false,
        validatedForProduction = true,
    )

    val LANG_WORLD = OcrPackManifest(
        packId = OcrPackId.LANG_WORLD,
        displayName = "World & Indian Language Pack",
        description = "Adds offline recognition for Indian and World scripts verified with OCRia-nano 1.5.2.",
        version = "1.5.2",
        modelGeneration = OcrPackManifestValidator.SUPPORTED_MODEL_GENERATION,
        engineMinVersion = OcrPackManifestValidator.CURRENT_ENGINE_VERSION,
        requiredCompanionPacks = listOf(OcrPackId.CORE_LATIN),
        artifacts = listOf(
            OcrPackArtifact(
                fileName = "rec_world.onnx",
                exactBytes = 11_030_166L,
                sha256 = "196a9a0da8a6503ce5ba6cab2eea6338c06b90ed1788393463cfbc677a341143",
                role = OcrArtifactRole.RECOGNIZER,
                downloadUrl = "$GH_BASE/rec_world.onnx",
                fallbackUrl = "$BASE/rec_world.onnx",
            ),
            OcrPackArtifact(
                fileName = "rec_world.charset.json",
                exactBytes = 11_602L,
                sha256 = "ebfd39142cec3f267eda2b81b42966ac9b0f73841a52285770f4db40a016d689",
                role = OcrArtifactRole.CHARSET,
                downloadUrl = "$GH_BASE/rec_world.charset.json",
                fallbackUrl = "$BASE/rec_world.charset.json",
            ),
            OcrPackArtifact(
                fileName = "rec_world.meta.json",
                exactBytes = 36L,
                sha256 = "955ab1af09fed77c7da9449693e4a1aab79ca50c9fb258a4c431e9acec0e21dd",
                role = OcrArtifactRole.RECOGNIZER_META,
                downloadUrl = "$GH_BASE/rec_world.meta.json",
                fallbackUrl = "$BASE/rec_world.meta.json",
            ),
        ),
        dictionaryCompatId = "ocria-world-v1.5.2",
        precisionSummary = "QDQ INT8 World recognizer (unchanged upstream quantization)",
        licenseId = "OCRia-nano-License (distribution cleared by repository owner; Attachment A terms apply)",
        licenseDistributionCleared = true,
        downloadSource = GH_BASE,
        supportedScripts = listOf(
            "Bengali", "Hindi (Devanagari)", "Assamese", "Gujarati", "Punjabi (Gurmukhi)",
            "Odia", "Tamil", "Telugu", "Kannada", "Malayalam", "Thai",
        ),
        capabilities = listOf("Indian & World scripts", "Mixed Latin + Indic documents", "Offline recognition"),
        isOptional = true,
        isBundledByDefault = false,
        isFuturePack = false,
        validatedForProduction = true,
    )

    val DOC_INTELLIGENCE = OcrPackManifest(
        packId = OcrPackId.DOC_INTELLIGENCE,
        displayName = "Advanced Document Intelligence Pack",
        description = "Adds LayoutNet + native TNMX E Axial Head for table grids, merged cells, forms, headings, and reading order. Chart data reconstruction is not supported.",
        version = "1.5.2",
        modelGeneration = OcrPackManifestValidator.SUPPORTED_MODEL_GENERATION,
        engineMinVersion = OcrPackManifestValidator.CURRENT_ENGINE_VERSION,
        requiredCompanionPacks = listOf(OcrPackId.CORE_LATIN),
        artifacts = listOf(
            OcrPackArtifact(
                fileName = "tablenet_E_attn_ffn_int8_v152.onnx",
                exactBytes = 10_485_831L,
                sha256 = "1b7f7eafd0c2ac0552dd0eee0bd930cd4e8ba451d762d8eecb8ceaa73620be8c",
                role = OcrArtifactRole.LAYOUT_NET,
                downloadUrl = "$GH_BASE/tablenet_E_attn_ffn_int8_v152.onnx",
            ),
            OcrPackArtifact(
                fileName = "tablenet_axial_E_keep_heads_proj_v152.tnmx",
                exactBytes = 496_944L,
                sha256 = "d6eca747266803c032bd20630e772d2cbef410e04399b4d69167a5aa944b0f04",
                role = OcrArtifactRole.AXIAL_HEAD,
                downloadUrl = "$GH_BASE/tablenet_axial_E_keep_heads_proj_v152.tnmx",
            ),
        ),
        dictionaryCompatId = "ocria-layout-tnmx-e-v1.5.2",
        precisionSummary = "Mixed INT8 attn/FFN LayoutNet + TNMX E axial head (C++17 native)",
        licenseId = "OCRia-nano-License derivative (distribution cleared by repository owner; Attachment A terms apply)",
        licenseDistributionCleared = true,
        downloadSource = GH_BASE,
        supportedScripts = listOf("Layout-agnostic (pairs with Latin and World packs)"),
        capabilities = listOf(
            "Table grid & merged-cell reconstruction",
            "Headings, paragraphs & reading order",
            "Form layout analysis",
            "Figure region classification (no chart data extraction)",
        ),
        isOptional = true,
        isBundledByDefault = false,
        isFuturePack = false,
        validatedForProduction = true,
    )

    /** Optional CJK pack — validated on CPH2767 ARM64 OpenCV 5.1.0, not bundled in APK. */
    val LANG_CJK = OcrPackManifest(
        packId = OcrPackId.LANG_CJK,
        displayName = "CJK Language Pack",
        description = "Adds offline recognition for Chinese, Japanese, and Korean scripts verified with OCRia-nano 1.5.2.",
        version = "1.5.2",
        modelGeneration = OcrPackManifestValidator.SUPPORTED_MODEL_GENERATION,
        engineMinVersion = OcrPackManifestValidator.CURRENT_ENGINE_VERSION,
        requiredCompanionPacks = listOf(OcrPackId.CORE_LATIN),
        artifacts = listOf(
            OcrPackArtifact(
                fileName = "rec_cjk.onnx",
                exactBytes = 5_533_963L,
                sha256 = "075fc393410aaa706f1230932e83550c20bcb86ef09f6d37711c705befa0997b",
                role = OcrArtifactRole.RECOGNIZER,
                downloadUrl = "$GH_BASE/rec_cjk.onnx",
                fallbackUrl = "$BASE/rec_cjk.onnx",
            ),
            OcrPackArtifact(
                fileName = "rec_cjk.charset.json",
                exactBytes = 43_274L,
                sha256 = "0e48eca81c1c0afa5a3e081fdf5fcbdc669e746e7e0a7f264e85ac76c496035b",
                role = OcrArtifactRole.CHARSET,
                downloadUrl = "$GH_BASE/rec_cjk.charset.json",
                fallbackUrl = "$BASE/rec_cjk.charset.json",
            ),
            OcrPackArtifact(
                fileName = "rec_cjk.meta.json",
                exactBytes = 36L,
                sha256 = "955ab1af09fed77c7da9449693e4a1aab79ca50c9fb258a4c431e9acec0e21dd",
                role = OcrArtifactRole.RECOGNIZER_META,
                downloadUrl = "$GH_BASE/rec_cjk.meta.json",
                fallbackUrl = "$BASE/rec_cjk.meta.json",
            ),
        ),
        dictionaryCompatId = "ocria-cjk-v1.5.2",
        precisionSummary = "QDQ INT8 CJK recognizer (unchanged upstream quantization)",
        licenseId = "OCRia-nano-License (distribution cleared by repository owner; Attachment A terms apply)",
        licenseDistributionCleared = true,
        downloadSource = GH_BASE,
        supportedScripts = listOf("Chinese", "Japanese", "Korean"),
        capabilities = listOf(
            "Chinese (Han)",
            "Japanese (Hiragana/Katakana/Kanji)",
            "Korean (Hangul)",
            "Offline recognition",
        ),
        isOptional = true,
        isBundledByDefault = false,
        isFuturePack = false,
        validatedForProduction = true,
    )

    /** Optional RTL pack — validated on CPH2767 ARM64 OpenCV 5.1.0 with BiDi decoding, not bundled in APK. */
    val LANG_RTL = OcrPackManifest(
        packId = OcrPackId.LANG_RTL,
        displayName = "RTL Language Pack",
        description = "Adds offline recognition for Arabic, Hebrew, and Persian scripts with BiDi ordering (Persian 'ی' may decode as Arabic 'ي').",
        version = "1.5.2",
        modelGeneration = OcrPackManifestValidator.SUPPORTED_MODEL_GENERATION,
        engineMinVersion = OcrPackManifestValidator.CURRENT_ENGINE_VERSION,
        requiredCompanionPacks = listOf(OcrPackId.CORE_LATIN),
        artifacts = listOf(
            OcrPackArtifact(
                fileName = "rec_rtl.onnx",
                exactBytes = 4_709_843L,
                sha256 = "ea55848a6f1c75c60a5a6cd4501394bc4679ec8b9fb409f0444ea9e5b0e92fee",
                role = OcrArtifactRole.RECOGNIZER,
                downloadUrl = "$GH_BASE/rec_rtl.onnx",
                fallbackUrl = "$BASE/rec_rtl.onnx",
            ),
            OcrPackArtifact(
                fileName = "rec_rtl.charset.json",
                exactBytes = 1_876L,
                sha256 = "8ad9b8f6c1bdc17b42a2351948e84a73c487f5bed7f783bc5e8474efad126a80",
                role = OcrArtifactRole.CHARSET,
                downloadUrl = "$GH_BASE/rec_rtl.charset.json",
                fallbackUrl = "$BASE/rec_rtl.charset.json",
            ),
            OcrPackArtifact(
                fileName = "rec_rtl.meta.json",
                exactBytes = 35L,
                sha256 = "1094046ecf470064c93cf757f569691e81f664fb62fbd1cbca0cc8421dd8c488",
                role = OcrArtifactRole.RECOGNIZER_META,
                downloadUrl = "$GH_BASE/rec_rtl.meta.json",
                fallbackUrl = "$BASE/rec_rtl.meta.json",
            ),
        ),
        dictionaryCompatId = "ocria-rtl-v1.5.2",
        precisionSummary = "QDQ INT8 RTL recognizer + BiDi visual-to-logical decoding",
        licenseId = "OCRia-nano-License (distribution cleared by repository owner; Attachment A terms apply)",
        licenseDistributionCleared = true,
        downloadSource = GH_BASE,
        supportedScripts = listOf("Arabic", "Hebrew", "Persian*"),
        capabilities = listOf(
            "Arabic & Hebrew scripts",
            "Persian* (ی→ي caveat)",
            "BiDi visual-to-logical output",
            "Offline recognition",
        ),
        isOptional = true,
        isBundledByDefault = false,
        isFuturePack = false,
        validatedForProduction = true,
    )

    val ACTIVE_PACKS: List<OcrPackManifest> = listOf(CORE_LATIN, LANG_WORLD, DOC_INTELLIGENCE)
    val ALL_PACKS: List<OcrPackManifest> = listOf(CORE_LATIN, LANG_WORLD, DOC_INTELLIGENCE, LANG_CJK, LANG_RTL)

    fun manifestFor(packId: OcrPackId): OcrPackManifest = when (packId) {
        OcrPackId.CORE_LATIN -> CORE_LATIN
        OcrPackId.LANG_WORLD -> LANG_WORLD
        OcrPackId.DOC_INTELLIGENCE -> DOC_INTELLIGENCE
        OcrPackId.LANG_CJK -> LANG_CJK
        OcrPackId.LANG_RTL -> LANG_RTL
    }

    /** Exact combined byte count of the 3 active OCRia-nano-v1.5.2 packs (`28,938,689 B`). */
    val ACTIVE_COMBINED_BYTES: Long = ACTIVE_PACKS.sumOf { it.exactBytesTotal }

    /** Single authoritative download-eligibility check shared by dialog UI and downloader. */
    fun checkDownloadEligibility(
        packId: OcrPackId,
        allowUnverifiedEngineeringMirror: Boolean = false,
    ): OcrPackDownloadEligibility {
        val m = manifestFor(packId)
        return when {
            m.isFuturePack || !m.validatedForProduction ->
                OcrPackDownloadEligibility.Unavailable("${m.displayName} is not yet validated for VeilFrame.")
            m.artifacts.any { it.downloadUrl.isBlank() } ->
                OcrPackDownloadEligibility.Unavailable("${m.displayName} has no release download URL configured.")
            !m.licenseDistributionCleared && !allowUnverifiedEngineeringMirror ->
                OcrPackDownloadEligibility.Unavailable(
                    "Automatic download disabled pending written LlamaIndex clearance (OCRia-nano Attachment A §2(c) Competing Service restriction & GPL-3.0 compatibility).",
                )
            else -> OcrPackDownloadEligibility.Eligible
        }
    }
}

sealed class OcrPackDownloadEligibility {
    data object Eligible : OcrPackDownloadEligibility()
    data class Unavailable(val reason: String) : OcrPackDownloadEligibility()
}

/**
 * Durable operation record preserved across activity recreation and process death so a
 * document operation resumes cleanly using [sourceUris] and disjoint [affectedPageNumbers].
 */
data class OcrPendingOperation(
    val operationId: String,
    val toolKind: String,
    val documentUri: String,
    val pageRangeStart: Int,
    val pageRangeEnd: Int,
    val completedPageCount: Int,
    val progressPercent: Int,
    val requestedPackIds: Set<OcrPackId>,
    val settingsJson: String = "{}",
    val resumeAfterInstall: Boolean = false,
    val createdAtMs: Long = System.currentTimeMillis(),
    val sourceUris: List<String> = emptyList(),
    val affectedPageNumbers: List<Int> = emptyList(),
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("operationId", operationId)
        put("toolKind", toolKind)
        put("documentUri", documentUri)
        put("pageRangeStart", pageRangeStart)
        put("pageRangeEnd", pageRangeEnd)
        put("completedPageCount", completedPageCount)
        put("progressPercent", progressPercent)
        put("requestedPackIds", JSONArray(requestedPackIds.map { it.id }))
        put("settingsJson", settingsJson)
        put("resumeAfterInstall", resumeAfterInstall)
        put("createdAtMs", createdAtMs)
        put("sourceUris", JSONArray(sourceUris))
        put("affectedPageNumbers", JSONArray(affectedPageNumbers))
    }

    companion object {
        fun fromJson(json: String): OcrPendingOperation? = runCatching {
            val obj = JSONObject(json)
            val packs = mutableSetOf<OcrPackId>()
            val arr = obj.getJSONArray("requestedPackIds")
            for (i in 0 until arr.length()) {
                OcrPackId.fromId(arr.getString(i))?.let { packs += it }
            }
            val uris = obj.optJSONArray("sourceUris")?.let { ua ->
                (0 until ua.length()).map { ua.getString(it) }
            }.orEmpty()
            val affected = obj.optJSONArray("affectedPageNumbers")?.let { pa ->
                (0 until pa.length()).map { pa.getInt(it) }
            }.orEmpty()
            OcrPendingOperation(
                operationId = obj.getString("operationId"),
                toolKind = obj.getString("toolKind"),
                documentUri = obj.getString("documentUri"),
                pageRangeStart = obj.optInt("pageRangeStart", 0),
                pageRangeEnd = obj.optInt("pageRangeEnd", -1),
                completedPageCount = obj.optInt("completedPageCount", 0),
                progressPercent = obj.optInt("progressPercent", 0),
                requestedPackIds = packs,
                settingsJson = obj.optString("settingsJson", "{}"),
                resumeAfterInstall = obj.optBoolean("resumeAfterInstall", false),
                createdAtMs = obj.optLong("createdAtMs", 0L),
                sourceUris = uris,
                affectedPageNumbers = affected,
            )
        }.getOrNull()
    }
}

/** SharedPreferences-backed persistence for pending OCR operations across process death. */
class OcrPendingOperationStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun save(operation: OcrPendingOperation) {
        prefs.edit().putString(KEY_PENDING, operation.toJson().toString()).commit()
    }

    fun load(): OcrPendingOperation? {
        val raw = prefs.getString(KEY_PENDING, null) ?: return null
        return OcrPendingOperation.fromJson(raw)
    }

    fun updateProgress(operationId: String, completedPageCount: Int, progressPercent: Int) {
        val existing = load() ?: return
        if (existing.operationId != operationId) return
        save(existing.copy(completedPageCount = completedPageCount, progressPercent = progressPercent))
    }

    fun clear(operationId: String? = null) {
        if (operationId == null || load()?.operationId == operationId) {
            prefs.edit().remove(KEY_PENDING).commit()
        }
    }

    companion object {
        private const val PREFS_NAME = "veilframe_ocr_pending_ops"
        private const val KEY_PENDING = "pending_op_json"
    }
}
