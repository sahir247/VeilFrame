package com.veilframe.app.media

import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.veilframe.app.cv.analysis.ImageQualityAnalyzer
import com.veilframe.app.cv.core.BitmapBridge
import com.veilframe.app.cv.core.CvRuntime
import com.veilframe.app.cv.core.CvJob
import com.veilframe.app.navigation.ToolWorkStateContract
import kotlinx.coroutines.CancellationException
import com.veilframe.app.databinding.LayoutImageQualityBinding
import com.veilframe.app.ui.motion.VeilFrameInteraction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Controller orchestrating the Image Quality Forensics workspace:
 * - Image selection and display (working-resolution decode, memory-budgeted)
 * - Sharpness (Laplacian variance), sensor noise (sigma), and exposure analysis
 * - Diagnostics reporting and export
 *
 * Reliability contract (CV plan A3 — honest failures):
 * this workspace NEVER fabricates metrics. When analysis fails, the score shows
 * "—", the reason is stated, and export stays disabled. When the source exceeds
 * the working-resolution cap, the report discloses the sampled resolution the
 * metrics were computed at.
 */
class ImageQualityController(
    private val activity: AppCompatActivity,
    private val binding: LayoutImageQualityBinding,
    private val scope: CoroutineScope,
    private val onPickImageRequest: () -> Unit,
    private val onShareReportRequest: (String) -> Unit,
    private val onNavigateBack: () -> Unit
) : ToolWorkStateContract {
    private val requests = ImageQualityRequestGate()
    private var loading = false
    private var decodeJob: Job? = null
    private var analyzing = false
    private var activeAnalysis: CvJob<*>? = null
    private var selectedBitmap: Bitmap? = null
    private var lastReportSummary: String = ""
    var currentSourceUri: Uri? = null
        private set

    override val isProcessing: Boolean get() = loading || analyzing
    override fun hasPickedMedia(): Boolean = currentSourceUri != null
    override fun hasUnsavedWork(): Boolean = false

    override fun discardAndReleaseAllResources() {
        requests.advance()
        decodeJob?.cancel()
        decodeJob = null
        activeAnalysis?.cancel("image quality source retired")
        activeAnalysis = null
        loading = false
        analyzing = false
        currentSourceUri = null
        // Do not recycle a displayed bitmap or a bitmap still referenced by native work.
        // Clear the view and owner references; worker-local references retain it until exit.
        selectedBitmap = null
        sourceWidth = 0
        sourceHeight = 0
        lastReportSummary = ""
        binding.ivQualityPreview.setImageDrawable(null)
        updateUi()
    }

    /** Original source dimensions (before working-resolution sampling). */
    private var sourceWidth: Int = 0
    private var sourceHeight: Int = 0

    private companion object {
        const val TAG = "VeilFrame.ImageQuality"
        // Working-resolution cap lives in MediaDecoder.ANALYSIS_PIXEL_CAP (≤16 MP).
    }

    fun init() {
        binding.toolbarImageQuality.setNavigationOnClickListener {
            onNavigateBack()
        }

        binding.cardQualityPreview.setOnClickListener {
            onPickImageRequest()
        }

        binding.btnQualityPickImage.setOnClickListener {
            onPickImageRequest()
        }

        binding.btnQualityAnalyze.setOnClickListener {
            runDiagnostics()
        }

        binding.btnQualityExportReport.setOnClickListener {
            if (binding.btnQualityExportReport.isEnabled && lastReportSummary.isNotEmpty()) {
                onShareReportRequest(lastReportSummary)
            } else {
                Toast.makeText(activity, "Run diagnostics first", Toast.LENGTH_SHORT).show()
            }
        }

        VeilFrameInteraction.bindWorkspace(binding.root)
        updateUi()
    }

    fun handleImageSelected(uri: Uri) {
        discardAndReleaseAllResources()
        val request = requests.advance()
        currentSourceUri = uri
        loading = true
        updateUi()
        decodeJob = scope.launch(Dispatchers.IO) {
            // B5: shared sampled-decode policy (MediaDecoder) — the ONE place
            // working-resolution decisions are made. Downsampled metrics are
            // DISCLOSED in the report, never presented as full-res forensics.
            val bounds = com.veilframe.app.media.MediaDecoder.bounds(activity.contentResolver, uri)
            val origW = bounds?.width ?: 0
            val origH = bounds?.height ?: 0
            val sampled = if (bounds != null) {
                com.veilframe.app.media.MediaDecoder.decodeSampled(
                    activity.contentResolver,
                    uri,
                    com.veilframe.app.media.MediaDecoder.ANALYSIS_PIXEL_CAP
                )
            } else {
                null
            }

            var adopted = false
            try {
                withContext(Dispatchers.Main) {
                    if (!requests.isCurrent(request)) return@withContext
                    decodeJob = null
                    loading = false
                    if (sampled != null) {
                        selectedBitmap = sampled
                        adopted = true
                        sourceWidth = origW
                        sourceHeight = origH
                        updateUi()
                        runDiagnostics()
                    } else {
                        currentSourceUri = null
                        updateUi()
                        Toast.makeText(activity, "Could not open image", Toast.LENGTH_SHORT).show()
                    }
                }
            } finally {
                // An unadopted decode has never been displayed or submitted to native work.
                if (!adopted) sampled?.recycle()
            }
        }
    }

    private fun runDiagnostics() {
        val bmp = selectedBitmap ?: return
        if (loading || analyzing) return
        val request = requests.advance()
        val originalWidth = sourceWidth
        val originalHeight = sourceHeight
        analyzing = true
        lastReportSummary = ""
        binding.btnQualityAnalyze.isEnabled = false
        binding.btnQualityExportReport.isEnabled = false
        binding.btnQualityExportReport.visibility = View.GONE
        binding.containerQualityMetrics.visibility = View.GONE
        Toast.makeText(activity, "Analyzing image forensics...", Toast.LENGTH_SHORT).show()

        // A2: governed execution — INTERACTIVE lane + memory admission.
        val estimate = CvRuntime.estimateBytes(bmp.width, bmp.height, 3)
        scope.launch {
            var submitted: CvJob<*>? = null
            try {
            if (!requests.isCurrent(request)) return@launch
            val job = CvRuntime.engine.submit(
                name = "image-quality-analysis",
                priority = com.veilframe.app.cv.core.CvPriority.INTERACTIVE,
                memoryEstimate = estimate,
                timeoutMs = 20_000L, // B1 watchdog
            ) { ctx ->
                CvRuntime.requireAvailable()
                ctx.ensureActive()
                val mat = BitmapBridge.toMat(bmp)
                try {
                    ImageQualityAnalyzer.analyze(mat, context = ctx) // B6
                } finally {
                    mat.release() // CV-4: was leaked on every failure path
                }
            }

            submitted = job
            activeAnalysis = job
            val sampledNote = if (bmp.width != originalWidth || bmp.height != originalHeight) {
                "\nWorking Resolution: ${bmp.width} x ${bmp.height} (sampled from source — metrics reflect the working resolution)"
            } else {
                ""
            }

            val outcome = job.await()
            if (!requests.isCurrent(request)) return@launch
            outcome.fold(
                onOk = { report ->
                    val overallScore = report.overall
                    val scoreLabel = when {
                        overallScore >= 80 -> "High Quality"
                        overallScore >= 60 -> "Moderate Quality"
                        else -> "Low Quality"
                    }
                    val sScore = report.components.sharpness
                    val nScore = report.components.noise
                    val eScore = report.components.exposure
                    val sharpnessText = "Sharpness: $sScore / 100 (${if (sScore >= 75) "Crisp" else if (sScore >= 50) "Acceptable" else "Soft"})"
                    val noiseText = "Sensor Noise: $nScore / 100 (${if (nScore >= 75) "Clean / Low Noise" else if (nScore >= 50) "Moderate Grain" else "Noisy"})"
                    val exposureText = "Exposure: $eScore / 100 (${if (eScore >= 75) "Balanced Dynamic Range" else if (eScore >= 50) "Minor Clipping" else "Under/Over-exposed"})"

                    lastReportSummary = """
                        VeilFrame Image Quality Diagnostic Report
                        ─────────────────────────────────────────
                        Resolution: $originalWidth x $originalHeight
                        Overall Score: $overallScore / 100 ($scoreLabel)
                        $sharpnessText
                        $noiseText
                        $exposureText$sampledNote
                    """.trimIndent()

                    binding.containerQualityMetrics.visibility = View.VISIBLE
                    binding.tvQualityScoreValue.text = overallScore.toString()
                    binding.tvQualityScoreLabel.text = scoreLabel
                    binding.tvQualitySharpness.text = sharpnessText
                    binding.tvQualityNoise.text = noiseText
                    binding.tvQualityExposure.text = exposureText
                    binding.btnQualityExportReport.isEnabled = true
                    binding.btnQualityExportReport.visibility = View.VISIBLE
                },
                onErr = { err ->
                    // CV-3 honest failure: dash score, reason shown, export stays disabled.
                    Log.e(TAG, "Quality analysis failed [${err.code}]", err.cause)
                    lastReportSummary = ""

                    binding.containerQualityMetrics.visibility = View.VISIBLE
                    binding.tvQualityScoreValue.text = "—"
                    binding.tvQualityScoreLabel.text = "Analysis unavailable"
                    binding.tvQualitySharpness.text = "Sharpness: — (analysis failed)"
                    binding.tvQualityNoise.text = "Sensor Noise: — (analysis failed)"
                    binding.tvQualityExposure.text = "Exposure: — (analysis failed)"
                    binding.btnQualityExportReport.isEnabled = false
                    binding.btnQualityExportReport.visibility = View.GONE
                    Toast.makeText(activity, "Analysis failed: ${err.message}", Toast.LENGTH_LONG).show()
                }
            )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (requests.isCurrent(request)) {
                    lastReportSummary = ""
                    Log.e(TAG, "Quality analysis could not start or complete", failure)
                    Toast.makeText(activity, "Analysis unavailable", Toast.LENGTH_LONG).show()
                }
            } finally {
                submitted?.cancel("image quality analysis owner finished")
                if (requests.isCurrent(request)) {
                    activeAnalysis = null
                    analyzing = false
                    binding.btnQualityAnalyze.isEnabled = selectedBitmap != null
                }
            }
        }
    }

    private fun updateUi() {
        if (selectedBitmap == null) {
            binding.containerQualityEmpty.visibility = View.VISIBLE
            binding.ivQualityPreview.visibility = View.GONE
            binding.containerQualityMetrics.visibility = View.GONE
            binding.btnQualityAnalyze.isEnabled = false
            binding.btnQualityExportReport.isEnabled = false
            binding.btnQualityExportReport.visibility = View.GONE
        } else {
            binding.containerQualityEmpty.visibility = View.GONE
            binding.ivQualityPreview.visibility = View.VISIBLE
            binding.ivQualityPreview.setImageBitmap(selectedBitmap)
            binding.btnQualityAnalyze.isEnabled = !loading && !analyzing
        }
    }
}
