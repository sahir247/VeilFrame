package com.veilframe.app.pdf.operations

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.veilframe.app.ocr.OcrBackendAvailability
import com.veilframe.app.ocr.OcrBackendCoordinator
import com.veilframe.app.ocr.OcrBackendKind
import com.veilframe.app.ocr.OcrBackendResolution
import com.veilframe.app.ocr.OcrProcessingProfile
import com.veilframe.app.ocr.OcriaAssetsAvailability
import com.veilframe.app.ocr.OcriaEndToEndPipeline
import com.veilframe.app.ocr.OcriaPageResult
import com.veilframe.app.ocr.packs.OcrFeatureKind
import com.veilframe.app.ocr.packs.OcrPackRepository
import com.veilframe.app.ocr.packs.OcrPackRequirement
import java.io.File
import java.io.IOException
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Unified on-device OCR engine facade.
 *
 * Google ML Kit ([OcrBackendKind.ML_KIT_ACTIVE]) remains the active default backend until
 * [OcrBackendCoordinator.MIGRATION_GATES_PASSED] and [OcrBackendCoordinator.LEGAL_DISTRIBUTION_CLEARED]
 * are both verified. Requesting [OcrBackendKind.OCRIA_OPENCV51] resolves explicitly via
 * [OcrBackendCoordinator] without silently hiding missing weights or unsupported scripts.
 */
class OcrEngine(
    context: Context,
    private val language: OcrLanguage = OcrLanguage.LATIN,
    val requestedBackend: OcrBackendKind = OcrBackendCoordinator.defaultBackend(),
    private val ocriaModelsDir: File? = null,
    val featureKind: OcrFeatureKind = OcrFeatureKind.PLAIN_OCR,
    private val ocriaPackRepository: OcrPackRepository? = null,
    val profile: OcrProcessingProfile = OcrProcessingProfile.ACCURATE,
) : AutoCloseable {
    private val appContext = context.applicationContext
    @Volatile private var cachedAvailability: OcriaAssetsAvailability? = null
    @Volatile private var cachedPipeline: OcriaEndToEndPipeline? = null

    private fun probeAvailabilityNow(): OcriaAssetsAvailability? {
        if (requestedBackend != OcrBackendKind.OCRIA_OPENCV51) return null
        return if (ocriaModelsDir != null) {
            val hasWorld = listOf("rec_world.onnx", "rec_world.charset.json", "rec_world.meta.json")
                .all { File(ocriaModelsDir, it).let { f -> f.isFile && f.length() > 0L } }
            val hasCjk = listOf("rec_cjk.onnx", "rec_cjk.charset.json", "rec_cjk.meta.json")
                .all { File(ocriaModelsDir, it).let { f -> f.isFile && f.length() > 0L } }
            val hasRtl = listOf("rec_rtl.onnx", "rec_rtl.charset.json", "rec_rtl.meta.json")
                .all { File(ocriaModelsDir, it).let { f -> f.isFile && f.length() > 0L } }
            val hasDoc = listOf("tablenet_E_attn_ffn_int8_v152.onnx", "tablenet_axial_E_keep_heads_proj_v152.tnmx")
                .all { File(ocriaModelsDir, it).let { f -> f.isFile && f.length() > 0L } }
            val hasCore = listOf("det.onnx", "det.meta.json", "router.onnx", "rec_latin.onnx", "rec_latin.charset.json", "rec_latin.meta.json")
                .all { File(ocriaModelsDir, it).let { f -> f.isFile && f.length() > 0L } }
            if (hasCore) OcriaAssetsAvailability(ocriaModelsDir, ocriaPackRepository, true, hasWorld, hasDoc, hasCjk, hasRtl) else null
        } else {
            OcriaEndToEndPipeline.probeAvailableAssets(appContext)
        }
    }

    /** Re-probes pack installation state (e.g. immediately after an optional pack download completes). */
    fun refreshAvailability(): OcriaAssetsAvailability? {
        val fresh = probeAvailabilityNow()
        cachedAvailability = fresh
        cachedPipeline = fresh?.let {
            OcriaEndToEndPipeline(
                modelsDir = it.modelsDir,
                packRepository = it.packRepository,
                profile = profile,
            )
        }
        return fresh
    }

    private fun currentAvailability(): OcriaAssetsAvailability? =
        cachedAvailability ?: probeAvailabilityNow().also { cachedAvailability = it }

    private fun currentPipeline(): OcriaEndToEndPipeline? =
        cachedPipeline ?: currentAvailability()?.let { avail ->
            OcriaEndToEndPipeline(
                modelsDir = avail.modelsDir,
                packRepository = avail.packRepository,
                profile = profile,
            ).also { cachedPipeline = it }
        }

    val backendResolution: OcrBackendResolution
        get() {
            val avail = currentAvailability()
            return if (requestedBackend == OcrBackendKind.OCRIA_OPENCV51 && avail != null) {
                OcrBackendResolution(
                    selected = OcrBackendKind.OCRIA_OPENCV51,
                    availability = OcrBackendAvailability.Ready,
                    warnings = buildList {
                        if (!OcrBackendCoordinator.LEGAL_DISTRIBUTION_CLEARED) {
                            add("OCRIA_LEGAL_CLEARANCE_PENDING: local engineering evaluation only")
                        }
                        if (!OcrBackendCoordinator.MIGRATION_GATES_PASSED) {
                            add("OCRIA_MIGRATION_GATES_PENDING: opt-in only, ML Kit remains default")
                        }
                        if (!avail.hasWorld) add("WORLD_PACK_ABSENT: Latin recognizer only")
                        if (!avail.hasDocIntelligence) add("DOC_INTELLIGENCE_ABSENT: geometric layout fallback only")
                    },
                )
            } else {
                OcrBackendCoordinator.resolveBackend(
                    requested = requestedBackend,
                    modelsDir = ocriaModelsDir,
                    scriptName = language.name,
                )
            }
        }

    val packRequirement: OcrPackRequirement
        get() = OcrBackendCoordinator.resolveFeatureCapabilities(
            context = appContext,
            feature = featureKind,
            explicitRequestedScripts = setOf(language.name),
        )

    private val owner = Any()
    private var client: TextRecognizer? = null
    private var active = 0
    private var closed = false

    private fun acquire(): TextRecognizer = synchronized(owner) {
        check(!closed) { "OCR recognizer is closed" }
        val recognizer = client ?: when (language) {
            OcrLanguage.LATIN -> TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            OcrLanguage.CHINESE -> TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
            OcrLanguage.DEVANAGARI -> TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build())
            OcrLanguage.JAPANESE -> TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
            OcrLanguage.KOREAN -> TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
        }.also { client = it }
        active++
        recognizer
    }

    private fun retire() {
        val release = synchronized(owner) {
            check(active > 0)
            active--
            if (closed && active == 0) client.also { client = null } else null
        }
        release?.close()
    }

    suspend fun initialize(): Boolean {
        currentCoroutineContext().ensureActive()
        if (requestedBackend == OcrBackendKind.OCRIA_OPENCV51) {
            refreshAvailability()
            if (backendResolution.availability !is OcrBackendAvailability.Ready) {
                return false
            }
        }
        return synchronized(owner) { !closed }
    }

    // ML Kit does not expose cancellation of this recognition task. Retain the caller's
    // bitmap until its task actually completes: prompt coroutine cancellation would let
    // the caller's finally block recycle the bitmap while ML Kit still owns the input.
    // Only this task wait is non-cancellable; honor cancellation immediately afterward.
    private suspend fun recognize(bitmap: Bitmap): Text {
        currentCoroutineContext().ensureActive()
        if (backendResolution.selected == OcrBackendKind.OCRIA_OPENCV51) {
            throw IOException(
                "OCRia backend execution requires the locked bundle + post-processing pipeline; " +
                    "resolution=${backendResolution.availability}. Keep ML_KIT_ACTIVE until migration gates pass.",
            )
        }
        val recognizer = acquire()
        val result = try {
            suspendCoroutine<Text> { continuation ->
                val inputImage = InputImage.fromBitmap(bitmap, 0)
                recognizer.process(inputImage).addOnCompleteListener(Executor { it.run() }) { task ->
                    if (task.isSuccessful) {
                        continuation.resume(task.result)
                    } else {
                        continuation.resumeWithException(
                            IOException("ML Kit OCR failed", task.exception),
                        )
                    }
                }
            }
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            throw failure
        } finally {
            retire()
        }
        currentCoroutineContext().ensureActive()
        return result
    }

    suspend fun recognizeFullText(bitmap: Bitmap): String = recognizeDetailed(bitmap).fullText

    suspend fun recognizeText(bitmap: Bitmap): List<OcrWord> = recognizeDetailed(bitmap).words

    /**
     * Recognizes text, word bounding boxes, confidences, and line reading-direction vectors
     * in a single pass (used for auto-orientation + table extraction).
     */
    suspend fun recognizeDetailed(bitmap: Bitmap): OcrRecognitionResult {
        if (requestedBackend == OcrBackendKind.OCRIA_OPENCV51) {
            val page = recognizeOcriaPage(bitmap, pageNumber = 1, dpi = 200f, runLayout = false)
            return OcrRecognitionResult(
                fullText = page.fullText,
                words = page.words,
                lineDirections = page.lines.map { ln ->
                    StructuredLineSample(
                        text = ln.text,
                        p0x = ln.quad.tl.x.toFloat(),
                        p0y = ln.quad.tl.y.toFloat(),
                        p1x = ln.quad.tr.x.toFloat(),
                        p1y = ln.quad.tr.y.toFloat(),
                    )
                },
            )
        }
        val text = recognize(bitmap)
        val words = ArrayList<OcrWord>()
        val lineDirections = ArrayList<StructuredLineSample>()
        for (block in text.textBlocks) {
            for (line in block.lines) {
                val corners = line.cornerPoints
                if (corners != null && corners.size >= 2) {
                    lineDirections += StructuredLineSample(
                        text = line.text,
                        p0x = corners[0].x.toFloat(),
                        p0y = corners[0].y.toFloat(),
                        p1x = corners[1].x.toFloat(),
                        p1y = corners[1].y.toFloat(),
                    )
                }
                for (element in line.elements) {
                    words += OcrWord(
                        text = element.text,
                        boundingBox = element.boundingBox?.let { rect ->
                            OcrBoundingBox(rect.left, rect.top, rect.right, rect.bottom)
                        },
                        confidence = element.confidence.takeIf { it.isFinite() && it in 0f..1f },
                    )
                }
            }
        }
        return OcrRecognitionResult(
            fullText = text.text,
            words = words,
            lineDirections = lineDirections,
        )
    }

    /**
     * Executes the full native OpenCV 5.1.0 + TNMX E OCRia-nano-v1.5.2 page pipeline with:
     * - real Android [ActivityManager.MemoryInfo] available RAM budget
     * - coroutine [Job] cancellation bridged directly into native/batch checkpoints
     * - lifecycle-bound thermal monitor registration via `appContext`
     */
    suspend fun recognizeOcriaPage(
        bitmap: Bitmap,
        pageNumber: Int,
        dpi: Float,
        runLayout: Boolean,
        runLayoutIf: ((lines: List<com.veilframe.app.ocr.OcriaRecognizedLine>, flipped180: Boolean) -> Boolean)? = null,
        skipRecognitionIfSideways: Boolean = false,
    ): OcriaPageResult {
        val ctx = currentCoroutineContext()
        ctx.ensureActive()
        val pipeline = currentPipeline()
            ?: throw IOException("OCRia backend unavailable (${backendResolution.availability})")
        if (backendResolution.availability !is OcrBackendAvailability.Ready) {
            throw IOException("OCRia backend unavailable (${backendResolution.availability})")
        }
        val cancelled = AtomicBoolean(false)
        val jobHandle = ctx[Job]?.invokeOnCompletion { cause ->
            if (cause != null) cancelled.set(true)
        }
        val availRamMib = queryAvailableRamMib(appContext)
        return try {
            val result = pipeline.recognizePage(
                bitmap = bitmap,
                pageNumber = pageNumber,
                dpi = dpi,
                runLayout = runLayout,
                cancelled = cancelled,
                availableRamMib = availRamMib,
                contextForThermal = appContext,
                checkpoint = { ctx.ensureActive() },
                runLayoutIf = runLayoutIf,
                skipRecognitionIfSideways = skipRecognitionIfSideways,
            )
            ctx.ensureActive()
            result
        } finally {
            jobHandle?.dispose()
        }
    }

    /** Attaches LayoutNet + Axial Head to an already-recognized [existing] page without re-running OCR. */
    suspend fun attachOcriaLayout(
        bitmap: Bitmap,
        existing: OcriaPageResult,
        pageNumber: Int,
        dpi: Float,
    ): OcriaPageResult {
        val ctx = currentCoroutineContext()
        ctx.ensureActive()
        val pipeline = currentPipeline() ?: return existing
        if (backendResolution.availability !is OcrBackendAvailability.Ready) return existing
        val cancelled = AtomicBoolean(false)
        val jobHandle = ctx[Job]?.invokeOnCompletion { cause ->
            if (cause != null) cancelled.set(true)
        }
        val availRamMib = queryAvailableRamMib(appContext)
        return try {
            val result = pipeline.attachLayoutToExistingResult(
                bitmap = bitmap,
                existing = existing,
                pageNumber = pageNumber,
                dpi = dpi,
                cancelled = cancelled,
                availableRamMib = availRamMib,
                contextForThermal = appContext,
                checkpoint = { ctx.ensureActive() },
            )
            ctx.ensureActive()
            result
        } finally {
            jobHandle?.dispose()
        }
    }

    val usesOcriaBackend: Boolean
        get() = requestedBackend == OcrBackendKind.OCRIA_OPENCV51 && currentPipeline() != null

    data class OcrRecognitionResult(
        val fullText: String,
        val words: List<OcrWord>,
        val lineDirections: List<StructuredLineSample>,
    )

    override fun close() {
        val release = synchronized(owner) {
            closed = true
            if (active == 0) client.also { client = null } else null
        }
        // Do not close a client while its non-cancellable native task owns a bitmap.
        release?.close()
    }

    companion object {
        /** Queries real device RAM headroom via `ActivityManager` (never hardcodes `2048L`). */
        fun queryAvailableRamMib(context: Context): Long {
            val am = context.applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                ?: return 512L
            val mi = ActivityManager.MemoryInfo()
            am.getMemoryInfo(mi)
            val sysAvailMib = (mi.availMem / (1024L * 1024L)).coerceAtLeast(0L)
            return if (mi.lowMemory) sysAvailMib.coerceAtMost(320L) else sysAvailMib
        }
    }
}
