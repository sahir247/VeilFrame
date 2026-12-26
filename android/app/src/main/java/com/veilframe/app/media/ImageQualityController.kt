package com.veilframe.app.media

import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import com.veilframe.app.R
import com.veilframe.app.cv.analysis.ImageQualityAnalyzer
import com.veilframe.app.cv.core.BitmapBridge
import com.veilframe.app.cv.core.CvJob
import com.veilframe.app.cv.core.CvPriority
import com.veilframe.app.cv.core.CvRuntime
import com.veilframe.app.navigation.ToolWorkStateContract
import com.veilframe.app.ui.compose.components.VfStatusTone
import com.veilframe.app.ui.compose.quality.ImageQualityComposeScreen
import com.veilframe.app.ui.compose.quality.ImageQualityUiState
import com.veilframe.app.ui.compose.quality.QualityMetricRow
import com.veilframe.app.ui.compose.theme.VeilFrameExpressiveTheme
import com.veilframe.app.ui.picker.SharedSourcePickerSheet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Controller orchestrating the Image Quality Forensics workspace (Compose + M3 Expressive):
 * - Distinct Photos and Files source selection (`SharedSourcePickerSheet`)
 * - Sampled working-resolution decode with explicit resolution disclosure
 * - Sharpness, sensor noise, and exposure diagnostics with honest `"—"` failures
 */
class ImageQualityController(
    private val activity: AppCompatActivity,
    private val composeView: ComposeView,
    private val scope: CoroutineScope,
    private val onPickPhotosRequest: () -> Unit,
    private val onPickFilesRequest: () -> Unit,
    private val onShareReportRequest: (String) -> Unit,
    private val onNavigateBack: () -> Unit,
) : ToolWorkStateContract {
    private val requests = ImageQualityRequestGate()
    private var loading = false
    private var decodeJob: Job? = null
    private var analyzing = false
    private var activeAnalysis: CvJob<*>? = null
    private var selectedBitmap: Bitmap? = null
    private var lastReportSummary: String = ""
    private var sourceWidth: Int = 0
    private var sourceHeight: Int = 0
    private var uiState by mutableStateOf(ImageQualityUiState())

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
        selectedBitmap = null
        sourceWidth = 0
        sourceHeight = 0
        lastReportSummary = ""
        uiState = ImageQualityUiState()
    }

    private companion object {
        const val TAG = "VeilFrame.ImageQuality"
    }

    fun init() {
        composeView.apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                VeilFrameExpressiveTheme(context = activity) {
                    ImageQualityComposeScreen(
                        state = uiState,
                        onBack = onNavigateBack,
                        onPickImage = ::showSourcePicker,
                        onPickPhotos = onPickPhotosRequest,
                        onPickFiles = onPickFilesRequest,
                        onAnalyze = ::runDiagnostics,
                        onShareReport = {
                            if (lastReportSummary.isNotEmpty()) {
                                onShareReportRequest(lastReportSummary)
                            } else {
                                Toast.makeText(activity, "Run diagnostics first", Toast.LENGTH_SHORT).show()
                            }
                        },
                    )
                }
            }
        }
    }

    private fun showSourcePicker() {
        SharedSourcePickerSheet.newInstance(
            title = activity.getString(R.string.vf_iq_source_title),
            mediaType = SharedSourcePickerSheet.MediaType.IMAGE_ONLY,
            isCameraEnabled = false,
            cameraDisabledReason = activity.getString(R.string.vf_iq_camera_disabled),
        ) { source ->
            when (source) {
                SharedSourcePickerSheet.SourceType.FILES -> onPickFilesRequest()
                SharedSourcePickerSheet.SourceType.PHOTOS -> onPickPhotosRequest()
                SharedSourcePickerSheet.SourceType.CAMERA -> Unit
            }
        }.show(activity.supportFragmentManager, SharedSourcePickerSheet.TAG)
    }

    fun handleImageSelected(uri: Uri) {
        discardAndReleaseAllResources()
        val request = requests.advance()
        currentSourceUri = uri
        loading = true
        uiState = ImageQualityUiState(isLoading = true)
        decodeJob = scope.launch(Dispatchers.IO) {
            val bounds = MediaDecoder.bounds(activity.contentResolver, uri)
            val origW = bounds?.width ?: 0
            val origH = bounds?.height ?: 0
            val sampled = if (bounds != null) {
                MediaDecoder.decodeSampled(
                    activity.contentResolver,
                    uri,
                    MediaDecoder.ANALYSIS_PIXEL_CAP,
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
                        uiState = ImageQualityUiState(bitmap = sampled)
                        runDiagnostics()
                    } else {
                        currentSourceUri = null
                        uiState = ImageQualityUiState()
                        Toast.makeText(activity, "Could not open image", Toast.LENGTH_SHORT).show()
                    }
                }
            } finally {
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
        uiState = ImageQualityUiState(bitmap = bmp, isAnalyzing = true)

        val estimate = CvRuntime.estimateBytes(bmp.width, bmp.height, 3)
        scope.launch {
            var submitted: CvJob<*>? = null
            try {
                if (!requests.isCurrent(request)) return@launch
                val job = CvRuntime.engine.submit(
                    name = "image-quality-analysis",
                    priority = CvPriority.INTERACTIVE,
                    memoryEstimate = estimate,
                    timeoutMs = 20_000L,
                ) { ctx ->
                    CvRuntime.requireAvailable()
                    ctx.ensureActive()
                    val mat = BitmapBridge.toMat(bmp)
                    try {
                        ImageQualityAnalyzer.analyze(mat, context = ctx)
                    } finally {
                        mat.release()
                    }
                }

                submitted = job
                activeAnalysis = job
                val isSampled = bmp.width != originalWidth || bmp.height != originalHeight
                val resolutionNote = if (isSampled) {
                    "Source: $originalWidth × $originalHeight • Measured at ${bmp.width} × ${bmp.height}"
                } else {
                    "Measured at full resolution: $originalWidth × $originalHeight"
                }
                val sampledReportLine = if (isSampled) {
                    "\nWorking Resolution: ${bmp.width} x ${bmp.height} (sampled from source — metrics reflect the working resolution)"
                } else {
                    ""
                }

                val outcome = job.await()
                if (!requests.isCurrent(request)) return@launch
                outcome.fold(
                    onOk = { report ->
                        val overallScore = report.overall
                        val (scoreLabel, tone) = when {
                            overallScore >= 80 -> "High quality" to VfStatusTone.SUCCESS
                            overallScore >= 60 -> "Moderate quality" to VfStatusTone.WARNING
                            else -> "Low quality" to VfStatusTone.ERROR
                        }
                        val sScore = report.components.sharpness
                        val nScore = report.components.noise
                        val eScore = report.components.exposure
                        val sharpnessSummary = if (sScore >= 75) "Crisp detail" else if (sScore >= 50) "Acceptable focus" else "Soft or blurred"
                        val noiseSummary = if (nScore >= 75) "Clean / low grain" else if (nScore >= 50) "Moderate grain" else "Visible sensor noise"
                        val exposureSummary = if (eScore >= 75) "Balanced dynamic range" else if (eScore >= 50) "Minor clipping" else "Under- or over-exposed"

                        lastReportSummary = """
                            VeilFrame Image Quality Diagnostic Report
                            ─────────────────────────────────────────
                            Resolution: $originalWidth x $originalHeight
                            Overall Score: $overallScore / 100 ($scoreLabel)
                            Sharpness: $sScore / 100 ($sharpnessSummary)
                            Sensor Noise: $nScore / 100 ($noiseSummary)
                            Exposure: $eScore / 100 ($exposureSummary)$sampledReportLine
                        """.trimIndent()

                        uiState = ImageQualityUiState(
                            bitmap = bmp,
                            hasMetrics = true,
                            hasReport = true,
                            overallScoreText = overallScore.toString(),
                            overallLabel = scoreLabel,
                            overallTone = tone,
                            resolutionNote = resolutionNote,
                            metrics = listOf(
                                QualityMetricRow("Sharpness", "$sScore/100", sharpnessSummary),
                                QualityMetricRow("Sensor noise", "$nScore/100", noiseSummary),
                                QualityMetricRow("Exposure", "$eScore/100", exposureSummary),
                            ),
                        )
                    },
                    onErr = { err ->
                        Log.e(TAG, "Quality analysis failed [${err.code}]", err.cause)
                        lastReportSummary = ""
                        uiState = ImageQualityUiState(
                            bitmap = bmp,
                            hasMetrics = true,
                            hasReport = false,
                            overallScoreText = "—",
                            overallLabel = "Analysis unavailable",
                            overallTone = VfStatusTone.ERROR,
                            resolutionNote = resolutionNote,
                            errorMessage = err.message,
                            metrics = listOf(
                                QualityMetricRow("Sharpness", "—", "Analysis failed"),
                                QualityMetricRow("Sensor noise", "—", "Analysis failed"),
                                QualityMetricRow("Exposure", "—", "Analysis failed"),
                            ),
                        )
                    },
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (requests.isCurrent(request)) {
                    lastReportSummary = ""
                    Log.e(TAG, "Quality analysis could not start or complete", failure)
                    uiState = ImageQualityUiState(
                        bitmap = bmp,
                        hasMetrics = true,
                        hasReport = false,
                        overallScoreText = "—",
                        overallLabel = "Analysis unavailable",
                        overallTone = VfStatusTone.ERROR,
                        errorMessage = failure.message ?: "Analysis unavailable",
                    )
                }
            } finally {
                submitted?.cancel("image quality analysis owner finished")
                if (requests.isCurrent(request)) {
                    activeAnalysis = null
                    analyzing = false
                    if (uiState.isAnalyzing) {
                        uiState = uiState.copy(isAnalyzing = false)
                    }
                }
            }
        }
    }
}
