package com.veilframe.app.pdf.operations

import android.content.Context
import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.veilframe.app.ocr.OcrBackendAvailability
import com.veilframe.app.ocr.OcrBackendCoordinator
import com.veilframe.app.ocr.OcrBackendKind
import com.veilframe.app.ocr.OcrBackendResolution
import com.veilframe.app.ocr.OcriaEndToEndPipeline
import com.veilframe.app.ocr.OcriaPageResult
import com.veilframe.app.ocr.packs.OcrFeatureKind
import com.veilframe.app.ocr.packs.OcrPackRepository
import com.veilframe.app.ocr.packs.OcrPackRequirement
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine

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
) : AutoCloseable {
    private val appContext = context.applicationContext
    private val ocriaAvailability by lazy {
        if (requestedBackend != OcrBackendKind.OCRIA_OPENCV51) {
            null
        } else if (ocriaModelsDir != null) {
            val hasWorld = listOf("rec_world.onnx", "rec_world.charset.json", "rec_world.meta.json")
                .all { File(ocriaModelsDir, it).let { f -> f.isFile && f.length() > 0L } }
            val hasDoc = File(ocriaModelsDir, "tablenet_E_attn_ffn_int8_v152.onnx")
                .let { it.isFile && it.length() > 0L }
            val hasCore = listOf("det.onnx", "det.meta.json", "router.onnx", "rec_latin.onnx", "rec_latin.charset.json", "rec_latin.meta.json")
                .all { File(ocriaModelsDir, it).let { f -> f.isFile && f.length() > 0L } }
            if (hasCore) com.veilframe.app.ocr.OcriaAssetsAvailability(ocriaModelsDir, ocriaPackRepository, true, hasWorld, hasDoc) else null
        } else {
            OcriaEndToEndPipeline.probeAvailableAssets(appContext)
        }
    }
    private val ocriaPipeline: OcriaEndToEndPipeline? by lazy {
        val avail = ocriaAvailability ?: return@lazy null
        OcriaEndToEndPipeline(
            modelsDir = avail.modelsDir,
            packRepository = avail.packRepository,
        )
    }
    val backendResolution: OcrBackendResolution = if (requestedBackend == OcrBackendKind.OCRIA_OPENCV51 && ocriaAvailability != null) {
        val avail = ocriaAvailability!!
        if (!OcrBackendCoordinator.isScriptSupportedByActiveOcriaBundle(language.name)) {
            OcrBackendResolution(
                selected = OcrBackendKind.OCRIA_OPENCV51,
                availability = OcrBackendAvailability.UnsupportedScript(
                    language.name,
                    "Script '${language.name}' requires optional CJK/RTL pack not yet installed",
                ),
            )
        } else {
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
                },
            )
        }
    } else {
        OcrBackendCoordinator.resolveBackend(
            requested = requestedBackend,
            modelsDir = ocriaModelsDir,
            scriptName = language.name,
        )
    }
    val packRequirement: OcrPackRequirement = OcrBackendCoordinator.resolveFeatureCapabilities(
        context = context,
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
        if (backendResolution.selected == OcrBackendKind.OCRIA_OPENCV51 &&
            backendResolution.availability !is OcrBackendAvailability.Ready
        ) {
            return false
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
                    "resolution=${backendResolution.availability}. Keep ML_KIT_ACTIVE until migration gates pass."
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
                            IOException("ML Kit OCR failed", task.exception)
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
     * in a single ML Kit pass (used for auto-orientation + table extraction).
     */
    suspend fun recognizeDetailed(bitmap: Bitmap): OcrRecognitionResult {
        if (backendResolution.selected == OcrBackendKind.OCRIA_OPENCV51) {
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
                        confidence = element.confidence.takeIf { it.isFinite() && it in 0f..1f }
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

    /** Executes the full native OpenCV 5.1.0 + TNMX E OCRia-nano-v1.5.2 page pipeline. */
    suspend fun recognizeOcriaPage(
        bitmap: Bitmap,
        pageNumber: Int,
        dpi: Float,
        runLayout: Boolean,
    ): OcriaPageResult {
        currentCoroutineContext().ensureActive()
        val pipeline = ocriaPipeline
            ?: throw IOException("OCRia backend unavailable (${backendResolution.availability})")
        if (backendResolution.availability !is OcrBackendAvailability.Ready) {
            throw IOException("OCRia backend unavailable (${backendResolution.availability})")
        }
        val result = pipeline.recognizePage(
            bitmap = bitmap,
            pageNumber = pageNumber,
            dpi = dpi,
            runLayout = runLayout,
        )
        currentCoroutineContext().ensureActive()
        return result
    }

    val usesOcriaBackend: Boolean
        get() = backendResolution.selected == OcrBackendKind.OCRIA_OPENCV51 && ocriaPipeline != null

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
}
