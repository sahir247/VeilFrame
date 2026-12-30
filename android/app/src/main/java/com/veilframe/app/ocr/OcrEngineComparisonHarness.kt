package com.veilframe.app.ocr

/**
 * Shared Stage 6 benchmark schema for side-by-side ML Kit vs OCRia-nano-1.5 evaluation
 * on real Android hardware. ML Kit remains active until every migration gate and licensing
 * requirement passes.
 */
data class OcrBenchmarkBox(val left: Float, val top: Float, val right: Float, val bottom: Float)

data class OcrBenchmarkDocResult(
    val docId: String,
    val lang: String,
    val engineName: String,
    val profile: String,
    val text: String,
    val boxes: List<OcrBenchmarkBox>,
    val latencyMs: Long,
    val peakPssKib: Long,
    val batteryDeltaMicroAh: Long?,
    val unsupportedScriptWarning: Boolean,
    val coverageStatus: OcrCoverageStatus,
)

object MlKitComparisonPolicy {
    val MLKIT_DEDICATED_SCRIPTS = setOf("en", "hi", "zh", "ja", "ko")

    fun bucketForLanguage(langCode: String): String =
        if (langCode.lowercase() in MLKIT_DEDICATED_SCRIPTS) {
            "mlkit_supported_dedicated"
        } else {
            "indic_or_script_without_dedicated_mlkit"
        }
}
