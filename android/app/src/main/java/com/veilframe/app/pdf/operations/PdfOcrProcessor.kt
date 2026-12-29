package com.veilframe.app.pdf.operations

import android.content.Context
import android.graphics.Bitmap
import androidx.core.graphics.get
import android.graphics.BitmapFactory
import android.net.Uri
import com.tom_roush.pdfbox.contentstream.PDFGraphicsStreamEngine
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImage
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.rendering.PDFRenderer
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import com.tom_roush.pdfbox.util.Matrix
import com.veilframe.app.ocr.HybridPdfAssessor
import com.veilframe.app.ocr.OcrBenchmarkBox
import com.veilframe.app.ocr.OcrWarning
import com.veilframe.app.ocr.OcrWarningCode
import com.veilframe.app.ocr.OcrWarningSeverity
import com.veilframe.app.ocr.PdfPageContentDecision
import com.veilframe.app.ocr.PdfPageContentMetrics
import com.veilframe.app.ocr.PdfPageContentMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** Explicit model selection; not automatic language detection. */
enum class OcrLanguage(val displayName: String) {
    LATIN("Latin (English, Spanish, French, German, etc.)"),
    DEVANAGARI("Devanagari (Hindi, Marathi, Nepali, etc.)"),
    CHINESE("Chinese"),
    JAPANESE("Japanese"),
    KOREAN("Korean")
}

/**
 * OCR result for a single page.
 */
data class OcrPageResult(
    val pageNumber: Int, // 1-indexed
    val text: String,
    val markdownText: String = "",
    val blocks: List<OcrTextBlock>,
    val confidence: Float?
)

/**
 * Text block detected by OCR.
 */
data class OcrTextBlock(
    val text: String,
    val boundingBox: OcrBoundingBox?,
    val lines: List<OcrTextLine>
)

/**
 * Text line detected by OCR.
 */
data class OcrTextLine(
    val text: String,
    val boundingBox: OcrBoundingBox?,
    val words: List<OcrWord>
)

/**
 * Word detected by OCR.
 */
data class OcrWord(
    val text: String,
    val boundingBox: OcrBoundingBox?,
    val confidence: Float?
)

/** Null means recognition did not supply confidence for at least one word. */
internal fun pageOcrConfidence(words: List<OcrWord>): Float? {
    if (words.isEmpty()) return null
    val values = words.map { it.confidence?.takeIf { score -> score.isFinite() && score in 0f..1f } ?: return null }
    return values.average().toFloat()
}

/**
 * Bounding box for OCR elements.
 */
data class OcrBoundingBox(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
)

/**
 * Full OCR result for a PDF.
 */
data class OcrResult(
    val success: Boolean,
    val pages: List<OcrPageResult>,
    val fullText: String,
    val markdownText: String = "",
    val errorMessage: String? = null,
    /** Explicit disclosure: successful OCR never guarantees zero remaining sensitive text. */
    val residualPiiGuaranteedAbsent: Boolean = false,
    val coverageWarnings: List<String> = emptyList()
)

/**
 * Result of making a PDF searchable.
 */
data class SearchablePdfResult(
    val success: Boolean,
    val pagesProcessed: Int,
    val errorMessage: String? = null,
    val unrecognizedNonBlankPages: List<Int> = emptyList(),
    val warnings: List<String> = emptyList(),
)

/**
 * Outcome of single-image OCR: recognized text plus a debug trail
 * (dimensions, path results) shown when nothing is recognized.
 */
enum class ImageOcrStatus { TEXT_FOUND, NO_TEXT, INCOMPLETE, FAILED }

data class ImageOcrOutcome(
    val text: String,
    val debug: String = "",
    val status: ImageOcrStatus = if (text.isBlank()) ImageOcrStatus.NO_TEXT else ImageOcrStatus.TEXT_FOUND
)

/**
 * OCR Processor - Performs Optical Character Recognition on PDF pages.
 * Uses bundled on-device Google ML Kit models; searchable PDF additionally
 * requires that the embedded fonts encode every recognized character.
 * Can extract text and make scanned PDFs searchable.
 */
class PdfOcrProcessor(
    private val context: Context,
    private val language: OcrLanguage = OcrLanguage.LATIN,
    private val featureKind: com.veilframe.app.ocr.packs.OcrFeatureKind = com.veilframe.app.ocr.packs.OcrFeatureKind.SEARCHABLE_PDF,
    private val requestedBackend: com.veilframe.app.ocr.OcrBackendKind = com.veilframe.app.ocr.OcrBackendCoordinator.defaultBackend(),
    private val ocriaModelsDir: File? = null,
    private val ocriaPackRepository: com.veilframe.app.ocr.packs.OcrPackRepository? = null,
    private val requestedOcrDpi: Float? = null,
) {

    init {
        runCatching { com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(context.applicationContext) }
    }

    private val ocrEngine = OcrEngine(
        context = context,
        language = language,
        requestedBackend = requestedBackend,
        ocriaModelsDir = ocriaModelsDir,
        featureKind = featureKind,
        ocriaPackRepository = ocriaPackRepository,
    )

    /** Resolves modular OCRia pack requirements without prompting or downloading automatically. */
    fun resolvePackRequirements(
        routerObservations: List<com.veilframe.app.ocr.packs.OcrRouterLineObservation> = emptyList(),
        structureAssessment: com.veilframe.app.ocr.packs.DocumentStructureAssessment? = null,
        hasReliableNativePdfText: Boolean = false,
    ): com.veilframe.app.ocr.packs.OcrPackRequirement =
        com.veilframe.app.ocr.OcrBackendCoordinator.resolveFeatureCapabilities(
            context = context,
            feature = featureKind,
            routerObservations = routerObservations,
            structureAssessment = structureAssessment,
            hasReliableNativePdfText = hasReliableNativePdfText,
            explicitRequestedScripts = setOf(language.name),
        )

    private companion object {
        private const val MAX_OCR_PIXELS = 4_000_000 // ~4MP per page
        private const val OCR_CHUNK_SIZE = 3
    }

    /**
     * Extract text from a PDF using OCR.
     * Useful for scanned PDFs that don't have embedded text.
     *
     * @param pdfUri PDF file URI
     * @param pageRange Pages to process (null for all pages)
     * @param progressCallback Progress callback (0-100)
     * @return OcrResult with extracted text
     */
    suspend fun extractTextWithOcr(
        pdfUri: Uri,
        pageRange: IntRange? = null,
        progressCallback: (Int) -> Unit = {}
    ): OcrResult = withContext(Dispatchers.IO) {
        var document: PDDocument? = null
        var tempFile: File? = null

        try {
            ensureActive()
            progressCallback(0)

            // Create a temp file to avoid loading everything into memory
            val cacheDir = File(context.cacheDir, "ocr_cache")
            if (!cacheDir.exists()) cacheDir.mkdirs()
            tempFile = File.createTempFile("temp_ocr_", ".pdf", cacheDir)

            context.contentResolver.openInputStream(pdfUri)?.use { input ->
                FileOutputStream(tempFile).use { output ->
                    input.copyTo(output)
                }
            } ?: return@withContext OcrResult(
                success = false,
                pages = emptyList(),
                fullText = "",
                errorMessage = "Cannot open PDF file"
            )

            // Use MemoryUsageSetting to enable temp file buffering instead of full memory load
            document = PDDocument.load(tempFile, MemoryUsageSetting.setupTempFileOnly())

            val totalPages = document.numberOfPages
            val validPages = pageRange ?: (0 until totalPages)
            require(!validPages.isEmpty() && validPages.first >= 0 && validPages.last < totalPages) {
                "Requested OCR page range is outside the document"
            }

            progressCallback(10)

            val renderer = PDFRenderer(document)
            val pageResults = mutableListOf<OcrPageResult>()
            val fullTextBuilder = StringBuilder()
            val fullMarkdownBuilder = StringBuilder()

            for ((index, pageIndex) in validPages.withIndex()) {
                ensureActive()

                // Render page to image
                val page = document.getPage(pageIndex)
                val dpi = getSafeOcrDpi(page.cropBox.width, page.cropBox.height)
                val pageImage = renderer.renderImageWithDPI(pageIndex, dpi)

                try {
                    ensureActive()
                    val words = performOcrOnBitmap(pageImage)

                    if (words.isNotEmpty()) {
                        val pageText = words.joinToString(" ") { it.text }
                        val pageMarkdown = buildMarkdownFromWords(words)
                        val blocks = listOf(
                            OcrTextBlock(
                                text = pageText,
                                boundingBox = null,
                                lines = listOf(
                                    OcrTextLine(
                                        text = pageText,
                                        boundingBox = null,
                                        words = words
                                    )
                                )
                            )
                        )
                        val pageResult = OcrPageResult(
                            pageNumber = pageIndex + 1,
                            text = pageText,
                            markdownText = pageMarkdown,
                            blocks = blocks,
                            confidence = pageOcrConfidence(words)
                        )
                        pageResults.add(pageResult)

                        if (fullTextBuilder.isNotEmpty()) {
                            fullTextBuilder.append("\n\n--- Page ${pageIndex + 1} ---\n\n")
                            fullMarkdownBuilder.append("\n\n---\n\n### Page ${pageIndex + 1}\n\n")
                        } else {
                            fullMarkdownBuilder.append("### Page ${pageIndex + 1}\n\n")
                        }
                        fullTextBuilder.append(pageText)
                        fullMarkdownBuilder.append(pageMarkdown)
                    }
                } finally {
                    pageImage.recycle()
                }

                val progress = 10 + (((index + 1L) * 85) / (validPages.last.toLong() - validPages.first + 1L)).toInt()
                progressCallback(progress)
                if ((index + 1) % OCR_CHUNK_SIZE == 0) {
                    yield()
                }
            }

            document.close()
            progressCallback(100)

            OcrResult(
                success = true,
                pages = pageResults,
                fullText = fullTextBuilder.toString(),
                markdownText = fullMarkdownBuilder.toString(),
                residualPiiGuaranteedAbsent = false,
                coverageWarnings = if (pageResults.isEmpty()) {
                    listOf("NO_OCR_TEXT_DETECTED: scanned pages may still contain unreadable or handwritten content.")
                } else {
                    listOf("Automated OCR completed; verify visually because missed text cannot be ruled out.")
                }
            )
        } catch (e: CancellationException) {
            document?.close()
            throw e
        } catch (e: IOException) {
            document?.close()
            OcrResult(
                success = false,
                pages = emptyList(),
                fullText = "",
                errorMessage = "IO Error: ${e.message}"
            )
        } catch (e: Exception) {
            document?.close()
            OcrResult(
                success = false,
                pages = emptyList(),
                fullText = "",
                errorMessage = "Error: ${e.message}"
            )
        } finally {
            tempFile?.delete()
        }
    }

    /**
     * Make a scanned PDF searchable by adding a hidden text layer.
     * The visual appearance remains the same, but text becomes searchable/selectable.
     *
     * @param inputUri Source PDF file URI
     * @param outputUri Destination PDF file URI
     * @param progressCallback Progress callback (0-100)
     * @return SearchablePdfResult with operation status
     */
    suspend fun makeSearchable(
        inputUri: Uri,
        outputUri: Uri,
        progressCallback: (Int) -> Unit = {}
    ): SearchablePdfResult = withContext(Dispatchers.IO) {
        var document: PDDocument? = null
        var ownedFonts: SearchableOcrFonts? = null
        var tempFile: File? = null

        try {
            ensureActive()
            progressCallback(0)

            // Create a temp file
            val cacheDir = File(context.cacheDir, "ocr_cache")
            if (!cacheDir.exists()) cacheDir.mkdirs()
            tempFile = File.createTempFile("temp_searchable_", ".pdf", cacheDir)

            context.contentResolver.openInputStream(inputUri)?.use { input ->
                FileOutputStream(tempFile).use { output ->
                    input.copyTo(output)
                }
            } ?: return@withContext SearchablePdfResult(
                success = false,
                pagesProcessed = 0,
                errorMessage = "Cannot open source PDF"
            )

            // Load with memory safety
            document = PDDocument.load(tempFile, MemoryUsageSetting.setupTempFileOnly())

            requirePdfRewriteAllowed(document)
            val totalPages = document.numberOfPages
            progressCallback(10)

            val renderer = PDFRenderer(document)
            val fonts = SearchableOcrFonts(context, document).also { ownedFonts = it }
            val layerDigests = linkedMapOf<Int, ByteArray>()

            for (pageIndex in 0 until totalPages) {
                ensureActive()
                val page = document.getPage(pageIndex)

                // Render page to image for OCR
                val dpi = getSafeOcrDpi(page.cropBox.width, page.cropBox.height)
                val pageImage = renderer.renderImageWithDPI(pageIndex, dpi)

                try {
                    ensureActive()
                    val words = performOcrOnBitmap(pageImage)

                    val visibleWords = words.filter { it.text.isNotBlank() }
                    if (visibleWords.isNotEmpty()) {
                        addTextLayerToPage(document, page, visibleWords, pageImage.width, pageImage.height, fonts)
                        layerDigests[pageIndex] = digestOcrWords(visibleWords.asSequence().map { it.text })
                    }
                } finally {
                    pageImage.recycle()
                }

                val progress = 10 + ((pageIndex + 1) * 80 / totalPages)
                progressCallback(progress)
                if ((pageIndex + 1) % OCR_CHUNK_SIZE == 0) {
                    yield()
                }
            }

            progressCallback(90)
            ensureActive()

            if (layerDigests.isEmpty()) throw IOException("No readable text was recognized; no searchable OCR layer was created")
            val verificationContext = kotlin.coroutines.coroutineContext
            exportVerifiedPdf(context, document, totalPages, verify = { saved ->
                for ((index, digest) in layerDigests) {
                    verificationContext.ensureActive()
                    if (!digest.contentEquals(digestVerifiedInvisibleOcrLayer(saved.getPage(index)) { verificationContext.ensureActive() })) {
                        throw IOException("OCR text did not survive serialization on page ${index + 1}")
                    }
                }
            }) {
                context.contentResolver.openOutputStream(outputUri)
                    ?: throw IOException("Cannot open destination URI for writing")
            }

            document.close()
            progressCallback(100)

            SearchablePdfResult(
                success = true,
                pagesProcessed = totalPages
            )

        } catch (e: CancellationException) {
            document?.close()
            throw e
        } catch (e: IOException) {
            document?.close()
            SearchablePdfResult(
                success = false,
                pagesProcessed = 0,
                errorMessage = "IO Error: ${e.message}"
            )
        } catch (e: Exception) {
            document?.close()
            SearchablePdfResult(
                success = false,
                pagesProcessed = 0,
                errorMessage = "Error: ${e.message}"
            )
        } finally {
            try {
                ownedFonts?.close()
            } finally {
                tempFile?.delete()
            }
        }
    }

    /**
     * Wrap a single image in a 1-page PDF (200 DPI sizing) so images can flow
     * through the exact same extractor/renderer pipeline as PDFs.
     * Returns the temp PDF file, or null on failure (caller deletes it).
     */
    private suspend fun wrapImageAsPdf(imageUri: Uri): File? = withContext(Dispatchers.IO) {
        try {
            ensureActive()
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            val opened = context.contentResolver.openInputStream(imageUri) ?: return@withContext null
            opened.use { input ->
                BitmapFactory.decodeStream(input, null, options)
            }
            if (options.outWidth <= 0 || options.outHeight <= 0) {
                android.util.Log.w(
                    "PdfOcrProcessor",
                    "wrapImageAsPdf: undecodable image mime=${options.outMimeType}"
                )
                return@withContext null
            }
            val sampleSize = calculateInSampleSize(options.outWidth, options.outHeight, MAX_OCR_PIXELS)
            val decodeOptions = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val bitmap = context.contentResolver.openInputStream(imageUri)?.use {
                BitmapFactory.decodeStream(it, null, decodeOptions)
            } ?: return@withContext null
            OcrImageGeometry.requireDecodedDimensions(bitmap.width, bitmap.height) { bitmap.recycle() }
            val oriented = applyExifOrientation(imageUri, bitmap)

            var ownedTemp: File? = null
            var completed = false
            try {
                // A clock-derived filename can collide across concurrent OCR jobs.
                // Retain unique ownership until the caller takes the completed file.
                val out = allocateOcrWrapFile(File(context.cacheDir, "ocr_cache"))
                ownedTemp = out
                PDDocument().use { doc ->
                    val (wPt, hPt) = OcrImageGeometry.pdfPoints(oriented.width, oriented.height)
                    val page = PDPage(PDRectangle(wPt, hPt))
                    doc.addPage(page)
                    val image = LosslessFactory.createFromImage(doc, oriented)
                    PDPageContentStream(doc, page).use { cs ->
                        cs.drawImage(image, 0f, 0f, wPt, hPt)
                    }
                    FileOutputStream(out).use { fos -> doc.save(fos); fos.flush() }
                }
                ensureActive()
                if (out.length() == 0L) throw IOException("Wrapped OCR PDF is empty")
                completed = true
                out
            } finally {
                if (!oriented.isRecycled) oriented.recycle()
                if (!completed) ownedTemp?.delete()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.e("PdfOcrProcessor", "wrapImageAsPdf failed: ${e.message}", e)
            null
        }
    }

    /**
     * Make a searchable PDF from a single image: wrap the image in a 1-page
     * PDF, then run the standard searchable pipeline on it (#135).
     */
    suspend fun makeImageSearchable(
        imageUri: Uri,
        outputUri: Uri,
        progressCallback: (Int) -> Unit = {}
    ): SearchablePdfResult = withContext(Dispatchers.IO) {
        val wrapped = wrapImageAsPdf(imageUri)
            ?: return@withContext SearchablePdfResult(
                success = false, pagesProcessed = 0, errorMessage = "Cannot decode this image. Try JPG or PNG."
            )
        try {
            progressCallback(10)
            makeSearchable(Uri.fromFile(wrapped), outputUri) { p ->
                progressCallback(10 + (p * 90 / 100))
            }
        } finally {
            wrapped.delete()
        }
    }

    /**
     * Extract text from an image using OCR.
     * Tries the PDF pipeline first (wrap -> render -> recognize), then falls
     * back to direct bitmap recognition; keeps whichever yields text.
     * Returns text plus a stage-by-stage debug trail for the UI.
     */
    suspend fun extractTextFromImage(
        imageUri: Uri
    ): ImageOcrOutcome = withContext(Dispatchers.IO) {
        val trail = StringBuilder()
        try {
            ensureActive()
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(imageUri)?.use { input ->
                BitmapFactory.decodeStream(input, null, options)
            }
            trail.append("bounds=${options.outWidth}x${options.outHeight} ")
            if (options.outWidth <= 0 || options.outHeight <= 0) {
                return@withContext ImageOcrOutcome(
                    text = "",
                    debug = "${trail}decode=FAIL(unsupported format ${options.outMimeType})",
                    status = ImageOcrStatus.FAILED
                )
            }

            // Path 1: wrapped-PDF pipeline (same renderer path as PDF OCR).
            var text = ""
            var successfulAttempts = 0
            var failedAttempts = 0
            try {
                val wrapped = wrapImageAsPdf(imageUri)
                if (wrapped != null) {
                    try {
                        trail.append("wrap=OK(${wrapped.length() / 1024}KB) ")
                        val result = extractTextWithOcr(pdfUri = Uri.fromFile(wrapped))
                        if (result.success) {
                            successfulAttempts++
                            text = result.fullText
                        } else {
                            failedAttempts++
                            trail.append("wrapped-OCR=FAIL ")
                        }
                        trail.append("rendered-words=${text.split("\\s+".toRegex()).count { it.isNotBlank() }} ")
                    } finally {
                        wrapped.delete()
                    }
                } else {
                    failedAttempts++
                    trail.append("wrap=FAIL ")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failedAttempts++
                trail.append("wrap-EX:${e.message} ")
                android.util.Log.e("PdfOcrProcessor", "image OCR wrapped path failed", e)
            }

            // Path 2 (fallback): direct bitmap recognition.
            if (text.isBlank()) {
                try {
                    text = recognizeImageBitmapDirect(imageUri, options, trail)
                    successfulAttempts++
                    trail.append("direct-chars=${text.length} ")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failedAttempts++
                    trail.append("direct-EX:${e.message} ")
                    android.util.Log.e("PdfOcrProcessor", "image OCR direct path failed", e)
                }
            }

            val status = when {
                text.isNotBlank() -> ImageOcrStatus.TEXT_FOUND
                successfulAttempts == 0 -> ImageOcrStatus.FAILED
                failedAttempts > 0 -> ImageOcrStatus.INCOMPLETE
                else -> ImageOcrStatus.NO_TEXT
            }
            ImageOcrOutcome(text = text, debug = trail.toString().trim(), status = status)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.e("PdfOcrProcessor", "extractTextFromImage failed: ${e.message}", e)
            ImageOcrOutcome(text = "", debug = "${trail}EX:${e.message}".trim(), status = ImageOcrStatus.FAILED)
        }
    }

    /**
     * Direct bitmap recognition: decode (ARGB_8888, EXIF-oriented) and
     * recognize without the PDF round-trip.
     */
    private suspend fun recognizeImageBitmapDirect(
        imageUri: Uri,
        bounds: BitmapFactory.Options,
        trail: StringBuilder
    ): String = withContext(Dispatchers.IO) {
        val sampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, MAX_OCR_PIXELS)
        trail.append("sample=$sampleSize ")
        val decodeOptions = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bitmap = context.contentResolver.openInputStream(imageUri)?.use {
            BitmapFactory.decodeStream(it, null, decodeOptions)
        } ?: throw IOException("Cannot decode selected image for OCR")
        OcrImageGeometry.requireDecodedDimensions(bitmap.width, bitmap.height) { bitmap.recycle() }
        val oriented = applyExifOrientation(imageUri, bitmap)
        trail.append("bitmap=${oriented.width}x${oriented.height} ")
        try {
            ensureActive()
            val words = performOcrOnBitmap(oriented)
            trail.append("direct-words=${words.size} ")
            words.joinToString(" ") { it.text }
        } finally {
            oriented.recycle()
        }
    }

    /**
     * Rotate a bitmap per its EXIF orientation flag (camera photos).
     * Returns the original bitmap when no rotation is needed.
     */
    private fun applyExifOrientation(imageUri: Uri, bitmap: Bitmap): Bitmap {
        return try {
            context.contentResolver.openInputStream(imageUri)?.use { input ->
                val exif = androidx.exifinterface.media.ExifInterface(input)
                // ExifInterface defines rotation after a horizontal flip, so
                // both transforms must be applied in this order. This covers
                // all eight standard orientation tags, including mirrored ones.
                val matrix = exifOcrTransform(exif.rotationDegrees, exif.isFlipped)
                    ?: return bitmap
                val adjusted = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
                if (adjusted !== bitmap) bitmap.recycle()
                adjusted
            } ?: bitmap
        } catch (e: Exception) {
            android.util.Log.w("PdfOcrProcessor", "Cannot apply EXIF orientation; raw bitmap used", e)
            bitmap
        }
    }

    /**
     * Perform OCR on a bitmap using the flavor-specific OCR engine.
     */
    private suspend fun performOcrOnBitmap(bitmap: Bitmap): List<OcrWord> {
        if (!ocrEngine.initialize()) {
            throw IOException("OCR engine unavailable (${ocrEngine.backendResolution.availability})")
        }
        return ocrEngine.recognizeText(bitmap)
    }

    private suspend fun performDetailedOcrWithOrientation(
        source: Bitmap,
        autoRotate: Boolean,
        applyDeskew: Boolean,
        pageNumber: Int = 1,
        dpi: Float = 200f,
        runLayout: Boolean = true,
    ): OrientedOcrResult {
        if (!ocrEngine.initialize()) {
            throw IOException("OCR engine unavailable (${ocrEngine.backendResolution.availability})")
        }
        var working = source
        var ownsWorking = false
        var rotationApplied = 0
        var deskewApplied = 0f
        try {
            if (ocrEngine.usesOcriaBackend) {
                fun ocriaScore(res: com.veilframe.app.ocr.OcriaPageResult): Float {
                    val alnum = res.lines.sumOf { ln -> ln.text.count { it.isLetterOrDigit() } }
                    val conf = res.meanConfidence ?: 0f
                    return alnum * conf
                }

                fun maybeDeskew(bmp: Bitmap, ownsBmp: Boolean): Triple<Bitmap, Boolean, Float> {
                    if (!applyDeskew) return Triple(bmp, ownsBmp, 0f)
                    val skew = TableGridExtractor.estimateHorizontalSkewDegrees(bmp)
                    if (kotlin.math.abs(skew) < 0.45f) return Triple(bmp, ownsBmp, 0f)
                    val straight = TableGridExtractor.deskewBitmap(bmp, -skew)
                    if (straight === bmp) return Triple(bmp, ownsBmp, 0f)
                    if (ownsBmp && !bmp.isRecycled) bmp.recycle()
                    return Triple(straight, true, -skew)
                }

                // Pre-deskew upright input once so normal pages execute the full OCRia pipeline a single time.
                val (d0Bmp, d0Owns, d0Skew) = maybeDeskew(working, ownsWorking)
                working = d0Bmp
                ownsWorking = d0Owns
                deskewApplied = d0Skew

                fun isFragmentedLines(lines: List<com.veilframe.app.ocr.OcriaRecognizedLine>): Boolean =
                    com.veilframe.app.ocr.OcriaGeometryAndOps.looksFragmentedSideways(
                        lineTexts = lines.map { it.text },
                        lineWidths = lines.map { it.bbox.width },
                        lineHeights = lines.map { it.bbox.height },
                    )

                fun avgCharsPerLine(res: com.veilframe.app.ocr.OcriaPageResult): Float =
                    if (res.lines.isEmpty()) 0f else res.fullText.length.toFloat() / res.lines.size

                // On normal upright pages, run det+router+rec+layout once. On sideways/flipped/sparse/fragmented pages,
                // skip LayoutNet on pass 1 so only the winning upright orientation executes LayoutNet.
                val pass1LayoutGate: ((List<com.veilframe.app.ocr.OcriaRecognizedLine>, Boolean) -> Boolean)? =
                    if (autoRotate && runLayout) {
                        { lines, flipped ->
                            val samples = lines.map { ln ->
                                StructuredLineSample(
                                    text = ln.text,
                                    p0x = ln.quad.tl.x.toFloat(),
                                    p0y = ln.quad.tl.y.toFloat(),
                                    p1x = ln.quad.tr.x.toFloat(),
                                    p1y = ln.quad.tr.y.toFloat(),
                                )
                            }
                            val corr = StructuredDocumentLayout.detectDominantQuadrantCorrection(samples)
                            val wordCount = lines.sumOf { it.words.size }
                            val fragmented = isFragmentedLines(lines)
                            corr == 0 && !flipped && !fragmented && lines.size >= 4 && wordCount >= 8
                        }
                    } else {
                        null
                    }
                var ocria = ocrEngine.recognizeOcriaPage(
                    bitmap = working,
                    pageNumber = pageNumber,
                    dpi = dpi,
                    runLayout = runLayout,
                    runLayoutIf = pass1LayoutGate,
                    skipRecognitionIfSideways = autoRotate,
                )
                val abortedSidewaysPrecheck = autoRotate && ocria.sideways && ocria.lines.isEmpty()
                var chosenCorrection = 0
                if (autoRotate && ocria.lines.isNotEmpty()) {
                    val samples = ocria.lines.map { ln ->
                        StructuredLineSample(
                            text = ln.text,
                            p0x = ln.quad.tl.x.toFloat(),
                            p0y = ln.quad.tl.y.toFloat(),
                            p1x = ln.quad.tr.x.toFloat(),
                            p1y = ln.quad.tr.y.toFloat(),
                        )
                    }
                    chosenCorrection = StructuredDocumentLayout.detectDominantQuadrantCorrection(samples)
                }

                // Probe alternate quadrants strictly with `runLayout = false` so discarded
                // orientations never pay the cost of LayoutNet + Axial Head.
                val sparse = ocria.words.size < 8 || ocria.lines.size < 4
                val origFragmented = abortedSidewaysPrecheck || ocria.sideways || isFragmentedLines(ocria.lines)
                if (autoRotate && chosenCorrection == 0 && (ocria.flipped180 || sparse || origFragmented)) {
                    val origScore = ocriaScore(ocria)
                    val origWords = ocria.words.size
                    val origAvgChars = avgCharsPerLine(ocria)
                    val candidates = when {
                        abortedSidewaysPrecheck -> listOf(270, 90)
                        ocria.flipped180 && !sparse && !origFragmented -> listOf(180)
                        else -> listOf(270, 90, 180)
                    }
                    var bestDeg = 0
                    var bestScore = origScore
                    var bestOcria = ocria
                    var bestBmp: Bitmap? = null
                    var bestSkew = 0f
                    var shortUprightDeg = 0
                    var shortUprightScore = 0f
                    var shortUprightOcria: com.veilframe.app.ocr.OcriaPageResult? = null
                    var shortUprightBmp: Bitmap? = null
                    var shortUprightSkew = 0f
                    try {
                        for (deg in candidates) {
                            kotlin.coroutines.coroutineContext.ensureActive()
                            val rotRaw = TableGridExtractor.rotateBitmap(source, deg)
                            val (candBmp, candOwns, candSkew) = maybeDeskew(rotRaw, rotRaw !== source)
                            var candAdopted = false
                            try {
                                val candRes = ocrEngine.recognizeOcriaPage(candBmp, pageNumber, dpi, runLayout = false)
                                val candScore = ocriaScore(candRes)
                                val candFragmented = candRes.sideways || isFragmentedLines(candRes.lines)
                                val clearlyBetter =
                                    com.veilframe.app.ocr.OcriaGeometryAndOps.shouldAcceptOrientationCandidate(
                                        origWords = origWords,
                                        origScore = origScore,
                                        origAvgCharsPerLine = origAvgChars,
                                        origSidewaysOrFragmented = origFragmented,
                                        candWords = candRes.words.size,
                                        candScore = candScore,
                                        candAvgCharsPerLine = avgCharsPerLine(candRes),
                                        candSidewaysOrFragmented = candFragmented,
                                        isFlipped180Only = ocria.flipped180 && deg == 180 && !origFragmented,
                                        origWasAbortedPrecheck = abortedSidewaysPrecheck,
                                        candLines = candRes.lines.size,
                                        candMeanConfidence = candRes.meanConfidence ?: 0f,
                                    )
                                if (clearlyBetter && candScore > bestScore) {
                                    bestBmp?.let { if (!it.isRecycled && it !== source) it.recycle() }
                                    bestDeg = deg
                                    bestScore = candScore
                                    bestOcria = candRes
                                    bestBmp = candBmp
                                    bestSkew = candSkew
                                    candAdopted = true
                                    // A-P1-15: Do not break early on an upside-down 180° flip before testing 90°.
                                    if (!candRes.flipped180 && candRes.lines.size >= 10 && (candRes.meanConfidence ?: 0f) >= 0.72f) {
                                        break
                                    }
                                } else if (abortedSidewaysPrecheck && !candFragmented && !candRes.flipped180 &&
                                    candRes.words.size >= 3 && candScore > shortUprightScore
                                ) {
                                    // A-P1-16: Retain best coherent upright candidate for comparison after full 0° OCR.
                                    shortUprightBmp?.let { if (!it.isRecycled && it !== source) it.recycle() }
                                    shortUprightDeg = deg
                                    shortUprightScore = candScore
                                    shortUprightOcria = candRes
                                    shortUprightBmp = candBmp
                                    shortUprightSkew = candSkew
                                    candAdopted = true
                                }
                            } finally {
                                if (!candAdopted && candOwns && candBmp !== source && !candBmp.isRecycled) {
                                    candBmp.recycle()
                                }
                            }
                        }
                        if (abortedSidewaysPrecheck && bestDeg == 0) {
                            // Neither 270° nor 90° produced strong coherent horizontal prose: run full 0° OCR
                            // so upright pages with vertical margins/tables never get replaced by sparse rotated text.
                            val full0 = ocrEngine.recognizeOcriaPage(
                                working,
                                pageNumber,
                                dpi,
                                runLayout = runLayout,
                                skipRecognitionIfSideways = false
                            )
                            val savedShort = shortUprightOcria
                            val savedBmp = shortUprightBmp
                            if (savedShort != null && savedBmp != null &&
                                com.veilframe.app.ocr.OcriaGeometryAndOps.shouldAcceptOrientationCandidate(
                                    origWords = full0.words.size,
                                    origScore = ocriaScore(full0),
                                    origAvgCharsPerLine = avgCharsPerLine(full0),
                                    origSidewaysOrFragmented = full0.sideways || isFragmentedLines(full0.lines),
                                    candWords = savedShort.words.size,
                                    candScore = shortUprightScore,
                                    candAvgCharsPerLine = avgCharsPerLine(savedShort),
                                    candSidewaysOrFragmented = false,
                                    isFlipped180Only = false,
                                    origWasAbortedPrecheck = false,
                                    candLines = savedShort.lines.size,
                                    candMeanConfidence = savedShort.meanConfidence ?: 0f,
                                )
                            ) {
                                if (ownsWorking && !working.isRecycled && working !== source) working.recycle()
                                working = savedBmp
                                ownsWorking = savedBmp !== source
                                shortUprightBmp = null
                                rotationApplied = shortUprightDeg
                                deskewApplied = shortUprightSkew
                                ocria = if (runLayout && savedShort.lines.size >= 2) {
                                    ocrEngine.attachOcriaLayout(working, savedShort, pageNumber, dpi)
                                } else {
                                    savedShort
                                }
                            } else {
                                ocria = full0
                            }
                        } else if (bestDeg != 0 && bestBmp != null) {
                            if (ownsWorking && !working.isRecycled && working !== source) working.recycle()
                            working = bestBmp
                            ownsWorking = bestBmp !== source
                            bestBmp = null
                            rotationApplied = bestDeg
                            deskewApplied = bestSkew
                            ocria = if (runLayout && bestOcria.lines.size >= 2) {
                                ocrEngine.attachOcriaLayout(working, bestOcria, pageNumber, dpi)
                            } else {
                                bestOcria
                            }
                        } else if (runLayout && !ocria.usedLayoutNet && ocria.lines.size >= 2 &&
                            ocria.lines.sumOf { it.text.length } >= 20
                        ) {
                            // Sparse/flipped page stayed at 0° after probing alternates; run layout once now without repeating OCR.
                            ocria = ocrEngine.attachOcriaLayout(working, ocria, pageNumber, dpi)
                        }
                    } finally {
                        bestBmp?.let { if (!it.isRecycled && it !== source) it.recycle() }
                        shortUprightBmp?.let { if (!it.isRecycled && it !== source) it.recycle() }
                    }
                } else if (chosenCorrection != 0) {
                    val rotRaw = TableGridExtractor.rotateBitmap(source, chosenCorrection)
                    val (rBmp, rOwns, rSkew) = maybeDeskew(rotRaw, rotRaw !== source)
                    if (ownsWorking && !working.isRecycled && working !== source) working.recycle()
                    working = rBmp
                    ownsWorking = rOwns
                    rotationApplied = chosenCorrection
                    deskewApplied = rSkew
                    ocria = ocrEngine.recognizeOcriaPage(working, pageNumber, dpi, runLayout = runLayout)
                }

                return OrientedOcrResult(
                    bitmap = working,
                    ownsBitmap = ownsWorking,
                    rotationAppliedDegrees = rotationApplied,
                    deskewAppliedDegrees = deskewApplied,
                    recognition = OcrEngine.OcrRecognitionResult(
                        fullText = ocria.fullText,
                        words = ocria.words,
                        lineDirections = emptyList(),
                    ),
                    ocriaPage = ocria,
                )
            }

            var recognition = ocrEngine.recognizeDetailed(working)
            if (autoRotate && recognition.lineDirections.isNotEmpty()) {
                val correction = StructuredDocumentLayout.detectDominantQuadrantCorrection(recognition.lineDirections)
                if (correction != 0) {
                    val rotated = TableGridExtractor.rotateBitmap(working, correction)
                    if (ownsWorking && rotated !== working) working.recycle()
                    working = rotated
                    ownsWorking = rotated !== source
                    rotationApplied = correction
                    recognition = ocrEngine.recognizeDetailed(working)
                }
            }
            if (applyDeskew) {
                val skew = TableGridExtractor.estimateHorizontalSkewDegrees(working)
                if (kotlin.math.abs(skew) >= 0.45f) {
                    val straight = TableGridExtractor.deskewBitmap(working, -skew)
                    if (straight !== working) {
                        if (ownsWorking) working.recycle()
                        working = straight
                        ownsWorking = true
                        deskewApplied = -skew
                        recognition = ocrEngine.recognizeDetailed(working)
                    }
                }
            }
            return OrientedOcrResult(
                bitmap = working,
                ownsBitmap = ownsWorking,
                rotationAppliedDegrees = rotationApplied,
                deskewAppliedDegrees = deskewApplied,
                recognition = recognition,
            )
        } catch (t: Throwable) {
            if (ownsWorking && !working.isRecycled) working.recycle()
            throw t
        }
    }

    private class OrientedOcrResult(
        val bitmap: Bitmap,
        val ownsBitmap: Boolean,
        val rotationAppliedDegrees: Int,
        val deskewAppliedDegrees: Float,
        val recognition: OcrEngine.OcrRecognitionResult,
        val ocriaPage: com.veilframe.app.ocr.OcriaPageResult? = null,
    ) : AutoCloseable {
        override fun close() {
            if (ownsBitmap && !bitmap.isRecycled) bitmap.recycle()
        }
    }

    /**
     * Decodes a single image URI with safe pixel bounds and EXIF orientation applied.
     */
    private suspend fun decodeOrientedImage(imageUri: Uri): Bitmap? = withContext(Dispatchers.IO) {
        ensureActive()
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val boundsStream = context.contentResolver.openInputStream(imageUri) ?: return@withContext null
        boundsStream.use { input ->
            // BitmapFactory.decodeStream always returns null when inJustDecodeBounds = true.
            BitmapFactory.decodeStream(input, null, options)
        }
        if (options.outWidth <= 0 || options.outHeight <= 0) return@withContext null
        val sampleSize = calculateInSampleSize(options.outWidth, options.outHeight, MAX_OCR_PIXELS)
        val decodeOptions = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bitmap = context.contentResolver.openInputStream(imageUri)?.use {
            BitmapFactory.decodeStream(it, null, decodeOptions)
        } ?: return@withContext null
        OcrImageGeometry.requireDecodedDimensions(bitmap.width, bitmap.height) { bitmap.recycle() }
        applyExifOrientation(imageUri, bitmap)
    }

    /**
     * Unified structured document extractor for BOTH PDFs (preferring native embedded text
     * per page when non-blank, OCR + table extraction on scanned pages) and 1..N images.
     */
    suspend fun extractStructuredDocument(
        sourceUris: List<Uri>,
        sourceIsImages: Boolean,
        sourceTitle: String,
        pageRange: IntRange? = null,
        pageIndices: List<Int>? = null,
        preferNativePdfText: Boolean = true,
        autoRotate: Boolean = true,
        autoDeskew: Boolean = true,
        progressCallback: (Int, String) -> Unit = { _, _ -> },
    ): Result<StructuredDocument> = withContext(Dispatchers.IO) {
        require(sourceUris.isNotEmpty()) { "Select at least one PDF or image" }
        var tempPdf: File? = null
        var document: PDDocument? = null
        try {
            ensureActive()
            val pages = mutableListOf<StructuredPage>()
            val docWarnings = mutableListOf<String>()

            if (sourceIsImages) {
                val total = sourceUris.size
                val selectedIndices = when {
                    pageIndices != null -> pageIndices.distinct().sorted().also { list ->
                        require(list.isNotEmpty() && list.all { it in 0 until total }) {
                            "Requested image indices are outside 1..$total"
                        }
                    }

                    pageRange != null -> {
                        require(!pageRange.isEmpty() && pageRange.first >= 0 && pageRange.last < total) {
                            "Requested image range is outside 1..$total"
                        }
                        pageRange.toList()
                    }

                    else -> (0 until total).toList()
                }
                val workCount = selectedIndices.size.coerceAtLeast(1)
                for ((step, idx) in selectedIndices.withIndex()) {
                    val uri = sourceUris[idx]
                    ensureActive()
                    progressCallback(
                        ((step * 90) / workCount).coerceIn(0, 95),
                        "Analyzing image ${idx + 1} of $total...",
                    )
                    val decoded = decodeOrientedImage(uri)
                        ?: throw IOException("Cannot decode image ${idx + 1}. Use JPG, PNG, or WebP.")
                    try {
                        performDetailedOcrWithOrientation(
                            source = decoded,
                            autoRotate = autoRotate,
                            applyDeskew = autoDeskew,
                            pageNumber = idx + 1,
                            dpi = requestedOcrDpi ?: 200f,
                            runLayout = true,
                        ).use { oriented ->
                            val words = oriented.recognition.words
                            val ocria = oriented.ocriaPage
                            val preserveOrder = ocria?.blocks?.isNotEmpty() == true
                            val (tables, blocks) = resolveTablesAndBlocks(oriented, idx + 1)
                            val pageText = buildOrderedPageText(
                                blocks = blocks,
                                tables = tables,
                                fallbackText = oriented.recognition.fullText,
                                preserveLayoutOrder = preserveOrder,
                            )
                            val conf = ocria?.meanConfidence ?: pageOcrConfidence(words)
                            val strWarnings = buildStructuredPageWarnings(
                                pageNumber = idx + 1,
                                rawText = pageText,
                                tableCount = tables.size,
                                rotationDeg = oriented.rotationAppliedDegrees,
                                deskewDeg = oriented.deskewAppliedDegrees,
                                confidence = conf,
                                ocriaWarnings = ocria?.structuredWarnings.orEmpty(),
                            )
                            pages += StructuredPage(
                                pageNumber = idx + 1,
                                widthPx = oriented.bitmap.width,
                                heightPx = oriented.bitmap.height,
                                rotationAppliedDegrees = oriented.rotationAppliedDegrees,
                                deskewAppliedDegrees = oriented.deskewAppliedDegrees,
                                sourceKind = StructuredSourceKind.OCR_IMAGE,
                                blocks = blocks,
                                tables = tables,
                                rawText = pageText,
                                ocrWords = words,
                                confidence = conf,
                                warnings = strWarnings.map { it.message },
                                structuredWarnings = strWarnings,
                                regions = ocria?.regions.orEmpty(),
                                routerObservations = ocria?.routerObservations.orEmpty(),
                                preserveLayoutOrder = preserveOrder,
                                horizontalRuleCount = ocria?.horizontalRuleCount ?: 0,
                                verticalRuleCount = ocria?.verticalRuleCount ?: 0,
                            )
                        }
                    } finally {
                        if (!decoded.isRecycled) decoded.recycle()
                    }
                    if ((step + 1) % OCR_CHUNK_SIZE == 0) yield()
                }
            } else {
                val pdfUri = sourceUris.first()
                val cacheDir = File(context.cacheDir, "ocr_cache").apply { if (!exists()) mkdirs() }
                tempPdf = File.createTempFile("temp_struct_", ".pdf", cacheDir)
                context.contentResolver.openInputStream(pdfUri)?.use { input ->
                    FileOutputStream(tempPdf).use { output -> input.copyTo(output) }
                } ?: return@withContext Result.failure(IOException("Cannot open PDF file"))

                document = PDDocument.load(tempPdf, MemoryUsageSetting.setupTempFileOnly())
                val totalPages = document.numberOfPages
                val selectedPages = when {
                    pageIndices != null -> pageIndices.distinct().sorted().also { list ->
                        require(list.isNotEmpty() && list.all { it in 0 until totalPages }) {
                            "Requested page indices are outside 1..$totalPages"
                        }
                    }

                    pageRange != null -> {
                        require(!pageRange.isEmpty() && pageRange.first >= 0 && pageRange.last < totalPages) {
                            "Requested page range is outside 1..$totalPages"
                        }
                        pageRange.toList()
                    }

                    else -> (0 until totalPages).toList()
                }
                val renderer = PDFRenderer(document)
                val count = selectedPages.size.coerceAtLeast(1)

                for ((step, pageIndex) in selectedPages.withIndex()) {
                    ensureActive()
                    progressCallback(
                        ((step * 90) / count).coerceIn(0, 95),
                        "Analyzing page ${pageIndex + 1} of $totalPages...",
                    )
                    val page = document.getPage(pageIndex)
                    val inspection = if (preferNativePdfText) {
                        inspectPdfPageContent(document, pageIndex)
                    } else {
                        null
                    }
                    val decision = inspection?.decision
                    if (decision != null && decision.mode == PdfPageContentMode.NATIVE_ONLY) {
                        pages += StructuredDocumentLayout.buildNativePage(pageIndex + 1, inspection.text)
                    } else {
                        val dpi = getSafeOcrDpi(page.cropBox.width, page.cropBox.height)
                        val rendered = renderer.renderImageWithDPI(pageIndex, dpi)
                        try {
                            val srcW = rendered.width
                            val srcH = rendered.height
                            performDetailedOcrWithOrientation(
                                source = rendered,
                                autoRotate = autoRotate,
                                applyDeskew = autoDeskew,
                                pageNumber = pageIndex + 1,
                                dpi = dpi,
                                runLayout = true,
                            ).use { oriented ->
                                val words = oriented.recognition.words
                                val ocria = oriented.ocriaPage
                                val preserveOrder = ocria?.blocks?.isNotEmpty() == true
                                val (tables, baseBlocks) = resolveTablesAndBlocks(oriented, pageIndex + 1)
                                val extraWarnings = mutableListOf<OcrWarning>()
                                val finalBlocks =
                                    if (decision?.mode == PdfPageContentMode.HYBRID_NATIVE_PLUS_OCR && inspection.text.isNotBlank()) {
                                        extraWarnings += OcrWarning(
                                            code = OcrWarningCode.HYBRID_PDF_MIXED_CONTENT,
                                            severity = OcrWarningSeverity.INFO,
                                            pageNumber = pageIndex + 1,
                                            message = "Hybrid page ${pageIndex + 1} merged embedded digital text with OCR (${decision.reason}).",
                                        )
                                        val nativeBlocks = StructuredDocumentLayout.buildNativePage(
                                            pageIndex + 1,
                                            inspection.text
                                        ).blocks
                                        val scaleX = srcW.toFloat() / page.cropBox.width.coerceAtLeast(1f)
                                        val scaleY = srcH.toFloat() / page.cropBox.height.coerceAtLeast(1f)
                                        val transform = buildRotationDeskewMatrix(
                                            srcW = srcW,
                                            srcH = srcH,
                                            rotationDeg = oriented.rotationAppliedDegrees,
                                            deskewDeg = oriented.deskewAppliedDegrees,
                                        )
                                        val nativeLinesTransformed = inspection.nativeLines.map { nl ->
                                            val b = nl.bboxPt
                                            val mapped = mapBoxThroughMatrix(
                                                OcrBenchmarkBox(
                                                    b.left * scaleX,
                                                    b.top * scaleY,
                                                    b.right * scaleX,
                                                    b.bottom * scaleY
                                                ),
                                                transform,
                                            )
                                            nl.text to mapped
                                        }
                                        val nonDupOcr = baseBlocks.filterNot { blk ->
                                            val bb = blk.bbox ?: return@filterNot false
                                            HybridPdfAssessor.isDuplicateOcrBlock(
                                                ocrText = blk.text,
                                                ocrBox = OcrBenchmarkBox(
                                                    bb.left.toFloat(),
                                                    bb.top.toFloat(),
                                                    bb.right.toFloat(),
                                                    bb.bottom.toFloat()
                                                ),
                                                nativeLines = nativeLinesTransformed,
                                            )
                                        }
                                        nativeBlocks + nonDupOcr
                                    } else {
                                        baseBlocks
                                    }
                                val pageText = buildOrderedPageText(
                                    blocks = finalBlocks,
                                    tables = tables,
                                    fallbackText = oriented.recognition.fullText,
                                    preserveLayoutOrder = preserveOrder && decision?.mode != PdfPageContentMode.HYBRID_NATIVE_PLUS_OCR,
                                )
                                val conf = ocria?.meanConfidence ?: pageOcrConfidence(words)
                                val strWarnings = buildStructuredPageWarnings(
                                    pageNumber = pageIndex + 1,
                                    rawText = pageText,
                                    tableCount = tables.size,
                                    rotationDeg = oriented.rotationAppliedDegrees,
                                    deskewDeg = oriented.deskewAppliedDegrees,
                                    confidence = conf,
                                    ocriaWarnings = ocria?.structuredWarnings.orEmpty() + extraWarnings,
                                )
                                pages += StructuredPage(
                                    pageNumber = pageIndex + 1,
                                    widthPx = oriented.bitmap.width,
                                    heightPx = oriented.bitmap.height,
                                    rotationAppliedDegrees = oriented.rotationAppliedDegrees,
                                    deskewAppliedDegrees = oriented.deskewAppliedDegrees,
                                    sourceKind = StructuredSourceKind.OCR_PDF_PAGE,
                                    blocks = finalBlocks,
                                    tables = tables,
                                    rawText = pageText,
                                    ocrWords = words,
                                    confidence = conf,
                                    warnings = strWarnings.map { it.message },
                                    structuredWarnings = strWarnings,
                                    regions = ocria?.regions.orEmpty(),
                                    routerObservations = ocria?.routerObservations.orEmpty(),
                                    preserveLayoutOrder = preserveOrder && decision?.mode != PdfPageContentMode.HYBRID_NATIVE_PLUS_OCR,
                                    horizontalRuleCount = ocria?.horizontalRuleCount ?: 0,
                                    verticalRuleCount = ocria?.verticalRuleCount ?: 0,
                                )
                            }
                        } finally {
                            if (!rendered.isRecycled) rendered.recycle()
                        }
                    }
                    if ((step + 1) % OCR_CHUNK_SIZE == 0) yield()
                }
            }

            val docStructuredWarnings = mutableListOf<OcrWarning>()
            if (pages.any { it.sourceKind != StructuredSourceKind.NATIVE_PDF_TEXT }) {
                val msg = "Automated OCR output may miss faint, skewed, or handwritten text; verify values visually."
                docWarnings += msg
                docStructuredWarnings += OcrWarning(
                    code = OcrWarningCode.PARTIAL_COVERAGE,
                    severity = OcrWarningSeverity.INFO,
                    pageNumber = null,
                    message = msg,
                )
            }
            if (pages.all { it.rawText.isBlank() && it.tables.isEmpty() }) {
                val msg = "NO_OCR_TEXT_DETECTED: pages may be blank or contain unreadable handwriting."
                docWarnings += msg
                docStructuredWarnings += OcrWarning(
                    code = OcrWarningCode.NO_TEXT_DETECTED,
                    severity = OcrWarningSeverity.WARNING,
                    pageNumber = null,
                    message = msg,
                )
            }
            progressCallback(100, "Complete")
            Result.success(
                StructuredDocument(
                    sourceTitle = sourceTitle,
                    pages = pages,
                    sourceIsImages = sourceIsImages,
                    residualPiiGuaranteedAbsent = false,
                    warnings = docWarnings,
                    structuredWarnings = docStructuredWarnings,
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            try {
                document?.close()
            } catch (_: Exception) {
            }
            tempPdf?.delete()
        }
    }

    /**
     * Wraps 1..N images into a single multi-page searchable PDF with EXIF normalization,
     * auto-orientation, verified invisible OCR text layer, and PDF document outline bookmarks
     * for pages and detected tables. Writes directly to [outputFile] (disk-backed).
     */
    suspend fun imagesToSearchablePdfFile(
        imageUris: List<Uri>,
        outputFile: File,
        includeTableOutlines: Boolean = true,
        autoRotate: Boolean = true,
        autoDeskew: Boolean = true,
        progressCallback: (Int, String) -> Unit = { _, _ -> },
    ): SearchablePdfResult = withContext(Dispatchers.IO) {
        require(imageUris.isNotEmpty()) { "Select at least one image" }
        var document: PDDocument? = null
        var ownedFonts: SearchableOcrFonts? = null
        try {
            ensureActive()
            document = PDDocument()
            val fonts = SearchableOcrFonts(context, document).also { ownedFonts = it }
            val layerDigests = linkedMapOf<Int, ByteArray>()
            val outlineEntries = mutableListOf<Pair<Int, List<StructuredTable>>>()
            val unrecognizedNonBlankPages = mutableListOf<Int>()
            val total = imageUris.size

            for ((idx, uri) in imageUris.withIndex()) {
                ensureActive()
                progressCallback(
                    ((idx * 85) / total).coerceIn(0, 90),
                    "Building searchable page ${idx + 1} of $total...",
                )
                val decoded = decodeOrientedImage(uri)
                    ?: throw IOException("Cannot decode image ${idx + 1}. Try JPG, PNG, or WebP.")
                try {
                    performDetailedOcrWithOrientation(
                        source = decoded,
                        autoRotate = autoRotate,
                        applyDeskew = autoDeskew,
                        pageNumber = idx + 1,
                        dpi = requestedOcrDpi ?: 200f,
                        runLayout = includeTableOutlines,
                    ).use { oriented ->
                        val (wPt, hPt) = OcrImageGeometry.pdfPoints(oriented.bitmap.width, oriented.bitmap.height)
                        val page = PDPage(PDRectangle(wPt, hPt))
                        document.addPage(page)
                        // Encode opaque JPEG bytes directly so PDFBox emits clean /DCTDecode /DeviceRGB
                        // with no redundant FlateDecode /SMask alpha plane that trips strict PDF viewers.
                        val jpegBytes = java.io.ByteArrayOutputStream().use { bos ->
                            if (!oriented.bitmap.compress(Bitmap.CompressFormat.JPEG, 88, bos)) {
                                throw IOException("Failed to JPEG-encode page ${idx + 1}")
                            }
                            bos.toByteArray()
                        }
                        val pdImage = JPEGFactory.createFromByteArray(document, jpegBytes)
                        PDPageContentStream(document, page).use { cs ->
                            cs.drawImage(pdImage, 0f, 0f, wPt, hPt)
                        }
                        val visibleWords =
                            oriented.recognition.words.filter { it.text.isNotBlank() && it.boundingBox != null }
                        if (visibleWords.isNotEmpty()) {
                            addTextLayerToPage(
                                document = document,
                                page = page,
                                words = visibleWords,
                                imageWidth = oriented.bitmap.width,
                                imageHeight = oriented.bitmap.height,
                                fonts = fonts,
                            )
                            layerDigests[idx] = digestOcrWords(visibleWords.asSequence().map { it.text })
                        } else if (hasNonBlankInk(oriented.bitmap)) {
                            unrecognizedNonBlankPages += idx + 1
                        }
                        val tables = if (includeTableOutlines) {
                            oriented.ocriaPage?.tables?.takeIf { it.isNotEmpty() }
                                ?: TableGridExtractor.extractTablesAndBlocks(
                                    oriented.bitmap,
                                    oriented.recognition.words,
                                    idx + 1
                                ).first
                        } else {
                            emptyList()
                        }
                        outlineEntries += idx to tables
                    }
                } finally {
                    if (!decoded.isRecycled) decoded.recycle()
                }
                if ((idx + 1) % OCR_CHUNK_SIZE == 0) yield()
            }

            if (layerDigests.isEmpty()) {
                throw IOException("No readable text was recognized in the selected image(s)")
            }
            if (includeTableOutlines) {
                attachOutlines(document, outlineEntries)
            }
            val verificationContext = kotlin.coroutines.coroutineContext
            exportVerifiedPdf(context, document, total, verify = { saved ->
                for ((index, digest) in layerDigests) {
                    verificationContext.ensureActive()
                    if (!digest.contentEquals(digestVerifiedInvisibleOcrLayer(saved.getPage(index)) { verificationContext.ensureActive() })) {
                        throw IOException("OCR text did not survive serialization on page ${index + 1}")
                    }
                }
            }) { FileOutputStream(outputFile) }
            progressCallback(100, "Complete")
            val warnings = if (unrecognizedNonBlankPages.isNotEmpty()) {
                listOf(
                    "${unrecognizedNonBlankPages.size} non-blank page(s) produced no readable text layer " +
                            "(p.${unrecognizedNonBlankPages.joinToString(",")}).",
                )
            } else {
                emptyList()
            }
            SearchablePdfResult(
                success = true,
                pagesProcessed = total,
                unrecognizedNonBlankPages = unrecognizedNonBlankPages,
                warnings = warnings,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SearchablePdfResult(
                success = false,
                pagesProcessed = 0,
                errorMessage = e.message ?: "Searchable PDF failed"
            )
        } finally {
            try {
                ownedFonts?.close()
            } finally {
                try {
                    document?.close()
                } catch (_: Exception) {
                }
            }
        }
    }

    /**
     * Builds a searchable PDF with table bookmarks from an existing scanned PDF (optionally
     * restricted to [pageRange] for OCR while preserving page order). Writes directly to [outputFile].
     */
    suspend fun makeSearchableWithTablesToFile(
        inputUri: Uri,
        outputFile: File,
        pageRange: IntRange? = null,
        includeTableOutlines: Boolean = true,
        autoRotate: Boolean = true,
        progressCallback: (Int, String) -> Unit = { _, _ -> },
    ): SearchablePdfResult = withContext(Dispatchers.IO) {
        var document: PDDocument? = null
        var ownedFonts: SearchableOcrFonts? = null
        var tempFile: File? = null
        try {
            ensureActive()
            val cacheDir = File(context.cacheDir, "ocr_cache").apply { if (!exists()) mkdirs() }
            tempFile = File.createTempFile("temp_searchable_tbl_", ".pdf", cacheDir)
            context.contentResolver.openInputStream(inputUri)?.use { input ->
                FileOutputStream(tempFile).use { output -> input.copyTo(output) }
            } ?: return@withContext SearchablePdfResult(false, 0, "Cannot open source PDF")

            document = PDDocument.load(tempFile, MemoryUsageSetting.setupTempFileOnly())
            requirePdfRewriteAllowed(document)
            val totalPages = document.numberOfPages
            val validPages = pageRange ?: (0 until totalPages)
            require(!validPages.isEmpty() && validPages.first >= 0 && validPages.last < totalPages) {
                "Requested page range is outside 1..$totalPages"
            }

            val renderer = PDFRenderer(document)
            val fonts = SearchableOcrFonts(context, document).also { ownedFonts = it }
            val layerDigests = linkedMapOf<Int, ByteArray>()
            val outlineEntries = mutableListOf<Pair<Int, List<StructuredTable>>>()
            val unrecognizedNonBlankPages = mutableListOf<Int>()
            val count = (validPages.last - validPages.first + 1).coerceAtLeast(1)

            for ((step, pageIndex) in validPages.withIndex()) {
                ensureActive()
                progressCallback(
                    10 + ((step * 78) / count),
                    "Making page ${pageIndex + 1} of $totalPages searchable...",
                )
                val page = document.getPage(pageIndex)
                val dpi = getSafeOcrDpi(page.cropBox.width, page.cropBox.height)
                val rendered = renderer.renderImageWithDPI(pageIndex, dpi)
                try {
                    performDetailedOcrWithOrientation(
                        source = rendered,
                        autoRotate = autoRotate,
                        applyDeskew = false,
                        pageNumber = pageIndex + 1,
                        dpi = dpi,
                        runLayout = includeTableOutlines,
                    ).use { oriented ->
                        if (oriented.rotationAppliedDegrees != 0) {
                            page.rotation = (page.rotation + oriented.rotationAppliedDegrees) % 360
                        }
                        val visibleWords =
                            oriented.recognition.words.filter { it.text.isNotBlank() && it.boundingBox != null }
                        if (visibleWords.isNotEmpty()) {
                            addTextLayerToPage(
                                document = document,
                                page = page,
                                words = visibleWords,
                                imageWidth = oriented.bitmap.width,
                                imageHeight = oriented.bitmap.height,
                                fonts = fonts,
                            )
                            layerDigests[pageIndex] = digestOcrWords(visibleWords.asSequence().map { it.text })
                        } else if (hasNonBlankInk(oriented.bitmap)) {
                            unrecognizedNonBlankPages += pageIndex + 1
                        }
                        val tables = if (includeTableOutlines) {
                            oriented.ocriaPage?.tables?.takeIf { it.isNotEmpty() }
                                ?: TableGridExtractor.extractTablesAndBlocks(
                                    oriented.bitmap,
                                    oriented.recognition.words,
                                    pageIndex + 1
                                ).first
                        } else {
                            emptyList()
                        }
                        outlineEntries += pageIndex to tables
                    }
                } finally {
                    if (!rendered.isRecycled) rendered.recycle()
                }
                if ((step + 1) % OCR_CHUNK_SIZE == 0) yield()
            }

            if (layerDigests.isEmpty()) {
                throw IOException("No readable text was recognized; no searchable OCR layer was created")
            }
            if (includeTableOutlines) {
                attachOutlines(document, outlineEntries)
            }
            val verificationContext = kotlin.coroutines.coroutineContext
            exportVerifiedPdf(context, document, totalPages, verify = { saved ->
                for ((index, digest) in layerDigests) {
                    verificationContext.ensureActive()
                    if (!digest.contentEquals(digestVerifiedInvisibleOcrLayer(saved.getPage(index)) { verificationContext.ensureActive() })) {
                        throw IOException("OCR text did not survive serialization on page ${index + 1}")
                    }
                }
            }) { FileOutputStream(outputFile) }
            progressCallback(100, "Complete")
            val warnings = if (unrecognizedNonBlankPages.isNotEmpty()) {
                listOf(
                    "${unrecognizedNonBlankPages.size} non-blank page(s) produced no readable text layer " +
                            "(p.${unrecognizedNonBlankPages.joinToString(",")}).",
                )
            } else {
                emptyList()
            }
            SearchablePdfResult(
                success = true,
                pagesProcessed = count,
                unrecognizedNonBlankPages = unrecognizedNonBlankPages,
                warnings = warnings,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SearchablePdfResult(
                success = false,
                pagesProcessed = 0,
                errorMessage = e.message ?: "Searchable PDF failed"
            )
        } finally {
            try {
                ownedFonts?.close()
            } finally {
                try {
                    document?.close()
                } catch (_: Exception) {
                }
                tempFile?.delete()
            }
        }
    }

    private fun attachOutlines(
        document: PDDocument,
        pageTables: List<Pair<Int, List<StructuredTable>>>,
    ) {
        if (pageTables.isEmpty()) return
        val outline = document.documentCatalog.documentOutline ?: PDDocumentOutline().also {
            document.documentCatalog.documentOutline = it
        }
        for ((pageIndex, tables) in pageTables) {
            val page = document.getPage(pageIndex)
            val dest = PDPageFitDestination().apply { this.page = page }
            val pageItem = PDOutlineItem().apply {
                title = if (tables.isEmpty()) {
                    "Page ${pageIndex + 1}"
                } else {
                    "Page ${pageIndex + 1} (${tables.size} table${if (tables.size == 1) "" else "s"})"
                }
                destination = dest
            }
            tables.forEachIndexed { tIdx, table ->
                val tableItem = PDOutlineItem().apply {
                    title = "Table ${tIdx + 1} (${table.rowCount}x${table.columnCount})"
                    destination = dest
                }
                pageItem.addLast(tableItem)
            }
            outline.addLast(pageItem)
        }
        outline.openNode()
    }

    private fun buildOrderedPageText(
        blocks: List<StructuredBlock>,
        tables: List<StructuredTable>,
        fallbackText: String,
        preserveLayoutOrder: Boolean = false,
    ): String {
        if (tables.isEmpty() && blocks.isEmpty()) return fallbackText.trim()
        if (preserveLayoutOrder && blocks.isNotEmpty()) {
            val ordered = ArrayList<String>(blocks.size + tables.size)
            val remainingTables = tables.toMutableList()
            for (blk in blocks) {
                val bTop = blk.bbox?.top
                if (bTop != null) {
                    val before = remainingTables.filter { (it.bbox?.top ?: Int.MAX_VALUE) < bTop }
                    for (t in before) {
                        ordered += t.rows.joinToString("\n") { row ->
                            row.joinToString(" | ") {
                                it.replace("\n", " ").trim()
                            }
                        }
                    }
                    remainingTables.removeAll(before.toSet())
                }
                ordered += blk.text
            }
            for (t in remainingTables) {
                ordered += t.rows.joinToString("\n") { row -> row.joinToString(" | ") { it.replace("\n", " ").trim() } }
            }
            return ordered.joinToString("\n\n").trim()
        }
        val items = mutableListOf<Pair<Int, String>>()
        blocks.forEach { items += (it.bbox?.top ?: Int.MAX_VALUE / 2) to it.text }
        tables.forEach { table ->
            val rendered =
                table.rows.joinToString("\n") { row -> row.joinToString(" | ") { it.replace("\n", " ").trim() } }
            items += (table.bbox?.top ?: (Int.MAX_VALUE / 2 + 1)) to rendered
        }
        items.sortBy { it.first }
        return items.joinToString("\n\n") { it.second }.trim()
    }

    /**
     * Retains LayoutNet neural blocks even on table-free pages (never discards them).
     * When LayoutNet returns zero tables, falls back to OpenCV geometric table detection and
     * excludes neural blocks whose center falls inside a fallback table to avoid duplication.
     */
    private fun resolveTablesAndBlocks(
        oriented: OrientedOcrResult,
        pageNumber: Int,
    ): Pair<List<StructuredTable>, List<StructuredBlock>> {
        val words = oriented.recognition.words
        val ocria = oriented.ocriaPage
        if (ocria == null) {
            return TableGridExtractor.extractTablesAndBlocks(oriented.bitmap, words, pageNumber)
        }
        val fallback by lazy { TableGridExtractor.extractTablesAndBlocks(oriented.bitmap, words, pageNumber) }
        val tables = ocria.tables.ifEmpty { fallback.first }
        val blocks = if (ocria.blocks.isNotEmpty()) {
            if (tables.isNotEmpty()) {
                val tBoxes = tables.mapNotNull { it.bbox }
                ocria.blocks.filterNot { blk ->
                    val bb = blk.bbox ?: return@filterNot false
                    val cx = (bb.left + bb.right) * 0.5f
                    val cy = (bb.top + bb.bottom) * 0.5f
                    tBoxes.any { t -> cx >= t.left - 3 && cx <= t.right + 3 && cy >= t.top - 3 && cy <= t.bottom + 3 }
                }
            } else {
                ocria.blocks
            }
        } else if (ocria.tables.isNotEmpty()) {
            StructuredDocumentLayout.buildStructuredBlocksFromWords(words, ocria.tables.mapNotNull { it.bbox })
        } else {
            fallback.second
        }
        return tables to blocks
    }

    private fun buildStructuredPageWarnings(
        pageNumber: Int,
        rawText: String,
        tableCount: Int,
        rotationDeg: Int,
        deskewDeg: Float,
        confidence: Float?,
        ocriaWarnings: List<OcrWarning>,
    ): List<OcrWarning> {
        val out = ArrayList<OcrWarning>(ocriaWarnings)
        if (rawText.isBlank() && tableCount == 0 && out.none { it.code == OcrWarningCode.NO_TEXT_DETECTED }) {
            out += OcrWarning(
                code = OcrWarningCode.NO_TEXT_DETECTED,
                severity = OcrWarningSeverity.WARNING,
                pageNumber = pageNumber,
                message = "No readable text detected on page $pageNumber",
            )
        }
        if (confidence != null && confidence < 0.65f && out.none { it.code == OcrWarningCode.LOW_CONFIDENCE }) {
            out += OcrWarning(
                code = OcrWarningCode.LOW_CONFIDENCE,
                severity = OcrWarningSeverity.WARNING,
                pageNumber = pageNumber,
                message = "Low OCR confidence (${(confidence * 100).toInt()}%) — verify values visually",
            )
        }
        if (rotationDeg != 0) {
            out += OcrWarning(
                code = OcrWarningCode.PAGE_ORIENTATION_ADJUSTED,
                severity = OcrWarningSeverity.INFO,
                pageNumber = pageNumber,
                message = "Auto-rotated ${rotationDeg}°",
            )
        }
        if (kotlin.math.abs(deskewDeg) >= 0.45f) {
            out += OcrWarning(
                code = OcrWarningCode.PAGE_ORIENTATION_ADJUSTED,
                severity = OcrWarningSeverity.INFO,
                pageNumber = pageNumber,
                message = "Deskewed ${"%.1f".format(deskewDeg)}°",
            )
        }
        return out
    }

    data class NativeTextLine(
        val text: String,
        val bboxPt: OcrBenchmarkBox,
    )

    data class PdfPageInspection(
        val text: String,
        val pageCount: Int,
        val nativeBoxesPt: List<OcrBenchmarkBox>,
        val decision: PdfPageContentDecision,
        val nativeLines: List<NativeTextLine> = emptyList(),
    )

    data class PdfDocumentProbeSummary(
        val pageCount: Int,
        val page1Inspection: PdfPageInspection,
        val perPageModes: List<PdfPageContentMode>,
    ) {
        val allNativeOnly: Boolean get() = perPageModes.isNotEmpty() && perPageModes.all { it == PdfPageContentMode.NATIVE_ONLY }
        val ocrOnlyCount: Int get() = perPageModes.count { it == PdfPageContentMode.OCR_ONLY }
        val hybridCount: Int get() = perPageModes.count { it == PdfPageContentMode.HYBRID_NATIVE_PLUS_OCR }
        val recoveryCount: Int get() = perPageModes.count { it == PdfPageContentMode.OCR_RECOVERY }
        val nativeOnlyCount: Int get() = perPageModes.count { it == PdfPageContentMode.NATIVE_ONLY }
    }

    /** Samples up to a 64x64 grid to distinguish blank margins from non-blank pages that yielded zero OCR text. */
    private fun hasNonBlankInk(bitmap: Bitmap): Boolean {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0 || bitmap.isRecycled) return false
        val stepX = (w / 64).coerceAtLeast(1)
        val stepY = (h / 64).coerceAtLeast(1)
        var samples = 0
        var dark = 0
        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                val px = bitmap[x, y]
                val r = (px ushr 16) and 0xFF
                val g = (px ushr 8) and 0xFF
                val b = px and 0xFF
                val lum = (r * 30 + g * 59 + b * 11) / 100
                if (lum < 230) dark++
                samples++
                x += stepX
            }
            y += stepY
        }
        return samples > 0 && dark * 100 >= samples
    }

    /** Builds the exact pixel-space matrix applied by `rotateBitmap` followed by `deskewBitmap`. */
    private fun buildRotationDeskewMatrix(
        srcW: Int,
        srcH: Int,
        rotationDeg: Int,
        deskewDeg: Float,
    ): android.graphics.Matrix {
        val m = android.graphics.Matrix()
        val norm = ((rotationDeg % 360) + 360) % 360
        var curW = srcW.toFloat()
        var curH = srcH.toFloat()
        if (norm != 0) {
            val rect = android.graphics.RectF(0f, 0f, curW, curH)
            val rot = android.graphics.Matrix().apply { postRotate(norm.toFloat()) }
            rot.mapRect(rect)
            m.postRotate(norm.toFloat())
            m.postTranslate(-rect.left, -rect.top)
            curW = rect.width()
            curH = rect.height()
        }
        if (kotlin.math.abs(deskewDeg) >= 0.35f && kotlin.math.abs(deskewDeg) <= 12f) {
            m.postRotate(deskewDeg, curW * 0.5f, curH * 0.5f)
        }
        return m
    }

    private fun mapBoxThroughMatrix(box: OcrBenchmarkBox, matrix: android.graphics.Matrix): OcrBenchmarkBox {
        val r = android.graphics.RectF(box.left, box.top, box.right, box.bottom)
        matrix.mapRect(r)
        return OcrBenchmarkBox(r.left, r.top, r.right, r.bottom)
    }

    /** Inspects one PDF page's embedded text coverage, raster image area, CMap validity, and invisible text. */
    private fun inspectPdfPageContent(document: PDDocument, pageIndex: Int): PdfPageInspection {
        val page = document.getPage(pageIndex)
        val pageArea = (page.cropBox.width * page.cropBox.height).coerceAtLeast(1f)

        data class GlyphItem(val text: String, val x0: Float, val y0: Float, val x1: Float, val y1: Float, val h: Float)

        val glyphs = ArrayList<GlyphItem>()
        var textAreaSum = 0f
        var invisibleChars = 0
        var totalChars = 0
        var replChars = 0
        val seenTextLines = HashSet<String>()
        var duplicateCount = 0

        val text = runCatching {
            val collector = object : PDFTextStripper() {
                init {
                    sortByPosition = true
                    startPage = pageIndex + 1
                    endPage = pageIndex + 1
                }

                override fun processTextPosition(pos: TextPosition) {
                    val s = pos.unicode.orEmpty()
                    val nonWs = s.count { !it.isWhitespace() }
                    totalChars += nonWs
                    replChars += s.count { it == '\uFFFD' }
                    if (graphicsState?.textState?.renderingMode == RenderingMode.NEITHER) {
                        invisibleChars += nonWs
                    }
                    val bw = pos.widthDirAdj.coerceAtLeast(0f)
                    val bh = pos.heightDir.coerceAtLeast(0f)
                    textAreaSum += bw * bh
                    if (bw > 0f && bh > 0f && s.isNotEmpty()) {
                        glyphs += GlyphItem(s, pos.xDirAdj, pos.yDirAdj - bh, pos.xDirAdj + bw, pos.yDirAdj, bh)
                    }
                    super.processTextPosition(pos)
                }
            }
            collector.getText(document).trim()
        }.getOrDefault("")

        // Aggregate individual glyphs into line-level native text boxes so tiny glyphs never erase OCR blocks.
        val nativeLines = ArrayList<NativeTextLine>()
        if (glyphs.isNotEmpty()) {
            val sortedGlyphs = glyphs.sortedWith(compareBy<GlyphItem> { it.y1 }.thenBy { it.x0 })
            val curText = StringBuilder()
            var l = 0f
            var t = 0f
            var r = 0f
            var b = 0f
            var baseH = 0f
            var started = false
            fun flushLine() {
                if (started) {
                    val str = curText.toString().trim()
                    if (str.isNotEmpty()) {
                        nativeLines += NativeTextLine(str, OcrBenchmarkBox(l, t, r, b))
                    }
                    curText.setLength(0)
                    started = false
                }
            }
            for (g in sortedGlyphs) {
                val h = g.h.coerceAtLeast(4f)
                if (!started) {
                    l = g.x0; t = g.y0; r = g.x1; b = g.y1; baseH = h
                    curText.append(g.text)
                    started = true
                } else {
                    val sameBaseline = kotlin.math.abs(g.y1 - b) <= maxOf(3f, maxOf(baseH, h) * 0.6f)
                    val gapX = g.x0 - r
                    if (sameBaseline && gapX <= maxOf(18f, baseH * 2.5f) && gapX >= -baseH) {
                        if (gapX > baseH * 0.25f && curText.isNotEmpty() && !curText.last().isWhitespace()) {
                            curText.append(' ')
                        }
                        curText.append(g.text)
                        l = minOf(l, g.x0)
                        t = minOf(t, g.y0)
                        r = maxOf(r, g.x1)
                        b = maxOf(b, g.y1)
                        baseH = maxOf(baseH, h)
                    } else {
                        flushLine()
                        l = g.x0; t = g.y0; r = g.x1; b = g.y1; baseH = h
                        curText.append(g.text)
                        started = true
                    }
                }
            }
            flushLine()
        }
        val nativeBoxes = nativeLines.map { it.bboxPt }

        for (ln in text.lines()) {
            val t = ln.trim()
            if (t.length >= 6 && !seenTextLines.add(t)) duplicateCount++
        }

        var imageArea = 0f
        runCatching {
            val engine = object : PDFGraphicsStreamEngine(page) {
                override fun drawImage(pdImage: PDImage) {
                    val ctm = graphicsState?.currentTransformationMatrix ?: return
                    val w = kotlin.math.hypot(ctm.scalingFactorX.toDouble(), ctm.shearY.toDouble()).toFloat()
                    val h = kotlin.math.hypot(ctm.shearX.toDouble(), ctm.scalingFactorY.toDouble()).toFloat()
                    imageArea += (w * h).coerceAtLeast(0f)
                }

                override fun appendRectangle(
                    p0: android.graphics.PointF,
                    p1: android.graphics.PointF,
                    p2: android.graphics.PointF,
                    p3: android.graphics.PointF
                ) {
                }

                override fun clip(windingRule: android.graphics.Path.FillType) {}
                override fun moveTo(x: Float, y: Float) {}
                override fun lineTo(x: Float, y: Float) {}
                override fun curveTo(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) {}
                override fun getCurrentPoint(): android.graphics.PointF = android.graphics.PointF(0f, 0f)
                override fun closePath() {}
                override fun endPath() {}
                override fun strokePath() {}
                override fun fillPath(windingRule: android.graphics.Path.FillType) {}
                override fun fillAndStrokePath(windingRule: android.graphics.Path.FillType) {}
                override fun shadingFill(shadingName: COSName) {}
            }
            engine.processPage(page)
        }

        val metrics = PdfPageContentMetrics(
            nativeCharCount = text.length,
            nonWhitespaceCharCount = totalChars,
            nativeTextCoverageFraction = (textAreaSum / pageArea).coerceIn(0f, 1f),
            rasterImageCoverageFraction = (imageArea / pageArea).coerceIn(0f, 1f),
            replacementCharCount = replChars,
            invisibleCharCount = invisibleChars,
            duplicateTextLayerSuspected = duplicateCount >= 3,
        )
        return PdfPageInspection(
            text = text,
            pageCount = document.numberOfPages,
            nativeBoxesPt = nativeBoxes,
            decision = HybridPdfAssessor.assess(metrics),
            nativeLines = nativeLines,
        )
    }

    /** Probes every page's content mode so a digital cover page never hides scanned pages later in the PDF. */
    suspend fun probeAllPdfPageModes(pdfUri: Uri): Result<PdfDocumentProbeSummary> = withContext(Dispatchers.IO) {
        var tempPdf: File? = null
        var doc: PDDocument? = null
        try {
            val cacheDir = File(context.cacheDir, "ocr_cache").apply { if (!exists()) mkdirs() }
            tempPdf = File.createTempFile("temp_probe_all_", ".pdf", cacheDir)
            context.contentResolver.openInputStream(pdfUri)?.use { input ->
                FileOutputStream(tempPdf).use { output -> input.copyTo(output) }
            } ?: return@withContext Result.failure(IOException("Cannot open PDF file"))
            doc = PDDocument.load(tempPdf, MemoryUsageSetting.setupTempFileOnly())
            val count = doc.numberOfPages.coerceAtLeast(1)
            val modes = ArrayList<PdfPageContentMode>(count)
            var p0: PdfPageInspection? = null
            for (i in 0 until doc.numberOfPages) {
                ensureActive()
                val info = inspectPdfPageContent(doc, i)
                if (i == 0) p0 = info
                modes += info.decision.mode
            }
            val first = p0 ?: inspectPdfPageContent(doc, 0)
            Result.success(PdfDocumentProbeSummary(doc.numberOfPages, first, modes))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            try {
                doc?.close()
            } catch (_: Exception) {
            }
            tempPdf?.delete()
        }
    }

    /** Public probe used by [PdfExtractTextController] so digital page numbers never hide scanned content. */
    suspend fun probePdfPageDecision(pdfUri: Uri, pageIndex: Int = 0): Result<PdfPageInspection> =
        withContext(Dispatchers.IO) {
            var tempPdf: File? = null
            var doc: PDDocument? = null
            try {
                val cacheDir = File(context.cacheDir, "ocr_cache").apply { if (!exists()) mkdirs() }
                tempPdf = File.createTempFile("temp_probe_", ".pdf", cacheDir)
                context.contentResolver.openInputStream(pdfUri)?.use { input ->
                    FileOutputStream(tempPdf).use { output -> input.copyTo(output) }
                } ?: return@withContext Result.failure(IOException("Cannot open PDF file"))
                doc = PDDocument.load(tempPdf, MemoryUsageSetting.setupTempFileOnly())
                val safeIdx = pageIndex.coerceIn(0, (doc.numberOfPages - 1).coerceAtLeast(0))
                Result.success(inspectPdfPageContent(doc, safeIdx))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            } finally {
                try {
                    doc?.close()
                } catch (_: Exception) {
                }
                tempPdf?.delete()
            }
        }

    private fun buildPageWarnings(
        rawText: String,
        tableCount: Int,
        rotationDeg: Int,
        deskewDeg: Float,
        confidence: Float?,
    ): List<String> {
        val list = mutableListOf<String>()
        if (rawText.isBlank() && tableCount == 0) {
            list += "No readable text detected"
        }
        if (rotationDeg != 0) list += "Auto-rotated ${rotationDeg}°"
        if (kotlin.math.abs(deskewDeg) >= 0.45f) {
            list += "Deskewed ${"%.1f".format(java.util.Locale.ROOT, deskewDeg)}°"
        }
        if (confidence != null && confidence < 0.70f) {
            list += "Low OCR confidence (${(confidence * 100).toInt()}%) — verify handwriting/text"
        }
        return list
    }

    private fun getSafeOcrDpi(pageWidthPoints: Float, pageHeightPoints: Float): Float {
        return OcrDpiUtil.getSafeOcrDpi(pageWidthPoints, pageHeightPoints, requestedOcrDpi)
    }

    private fun calculateInSampleSize(width: Int, height: Int, maxPixels: Int): Int =
        OcrImageGeometry.sampleSize(width, height, maxPixels.toLong())

    /**
     * Add invisible text layer to a page for searchability.
     * Places each word individually at its detected position scaled to PDF point space.
     */
    private fun addTextLayerToPage(
        document: PDDocument,
        page: PDPage,
        words: List<OcrWord>,
        imageWidth: Int,
        imageHeight: Int,
        fonts: SearchableOcrFonts
    ) {
        val crop = page.cropBox
        val geometry = OcrPageGeometry(
            crop.lowerLeftX, crop.lowerLeftY, crop.width, crop.height,
            page.rotation, imageWidth, imageHeight
        )
        PDPageContentStream(document, page, PDPageContentStream.AppendMode.APPEND, true, true).use { stream ->
            val graphics = PDExtendedGraphicsState()
            graphics.nonStrokingAlphaConstant = 0f
            stream.setGraphicsStateParameters(graphics)
            for (word in words) {
                if (word.text.isBlank()) continue
                val box = word.boundingBox ?: throw IOException("OCR word has no positioning information")
                val placement = geometry.place(box.left, box.top, box.right, box.bottom)
                // Never silently remove characters. An unsupported font glyph fails the
                // operation before the destination is opened.
                val runs = fonts.selectRuns(word.text)
                writeOcrWord(stream, runs, placement)
            }
        }
    }

    /**
     * Build Markdown formatted text from recognized OCR words.
     * Uses bounding box layout analysis to structure headers, paragraphs, and list items.
     */
    private fun buildMarkdownFromWords(words: List<OcrWord>): String {
        if (words.isEmpty()) return ""

        val validWords = words.filter { it.boundingBox != null }
        if (validWords.isEmpty()) {
            return words.joinToString(" ") { it.text }
        }

        // Group words into lines by bounding box vertical position
        val lines = mutableListOf<MutableList<OcrWord>>()
        val sortedWords = validWords.sortedWith(
            compareBy<OcrWord> { it.boundingBox!!.top }.thenBy { it.boundingBox!!.left }
        )

        for (word in sortedWords) {
            val box = word.boundingBox!!
            val matchingLine = lines.find { line ->
                val lineTop = line.minOf { it.boundingBox!!.top }
                val lineBottom = line.maxOf { it.boundingBox!!.bottom }
                val wordCenterY = (box.top + box.bottom) / 2
                wordCenterY >= (lineTop - 6) && wordCenterY <= (lineBottom + 6)
            }

            if (matchingLine != null) {
                matchingLine.add(word)
            } else {
                lines.add(mutableListOf(word))
            }
        }

        lines.forEach { line -> line.sortBy { it.boundingBox!!.left } }

        val lineHeights = lines.map { line ->
            line.maxOf { it.boundingBox!!.bottom } - line.minOf { it.boundingBox!!.top }
        }.sorted()
        val medianHeight = if (lineHeights.isNotEmpty()) lineHeights[lineHeights.size / 2].toFloat() else 20f

        val markdownBuilder = StringBuilder()
        var prevBottom = -1

        for (line in lines) {
            val lineText = line.joinToString(" ") { it.text }.trim()
            if (lineText.isBlank()) continue

            val lineTop = line.minOf { it.boundingBox!!.top }
            val lineBottom = line.maxOf { it.boundingBox!!.bottom }
            val lineHeight = (lineBottom - lineTop).toFloat()

            if (prevBottom != -1 && (lineTop - prevBottom) > (medianHeight * 1.5f)) {
                markdownBuilder.append("\n\n")
            } else if (prevBottom != -1) {
                markdownBuilder.append("\n")
            }

            when {
                lineHeight > medianHeight * 1.6f -> {
                    markdownBuilder.append("# ").append(lineText)
                }

                lineHeight > medianHeight * 1.3f -> {
                    markdownBuilder.append("## ").append(lineText)
                }

                lineText.startsWith("•") || lineText.startsWith("- ") || lineText.startsWith("* ") -> {
                    markdownBuilder.append("- ")
                        .append(lineText.removePrefix("•").removePrefix("-").removePrefix("*").trim())
                }

                else -> {
                    markdownBuilder.append(lineText)
                }
            }

            prevBottom = lineBottom
        }

        return markdownBuilder.toString()
    }

    /**
     * Close the OCR engine when done.
     */
    fun close() {
        ocrEngine.close()
    }
}

/** Temp files are never shared between concurrent OCR image imports. */
internal fun allocateOcrWrapFile(directory: File): File {
    if (!directory.isDirectory && !directory.mkdirs()) {
        throw IOException("Cannot create OCR temporary directory")
    }
    return File.createTempFile("img_wrap_", ".pdf", directory)
}

/** AndroidX ExifInterface defines rotation after horizontal mirroring. */
internal fun exifOcrTransform(rotationDegrees: Int, flipped: Boolean): android.graphics.Matrix? {
    require(
        rotationDegrees == 0 || rotationDegrees == 90 ||
                rotationDegrees == 180 || rotationDegrees == 270
    ) {
        "Unsupported EXIF rotation"
    }
    if (rotationDegrees == 0 && !flipped) return null
    return android.graphics.Matrix().apply {
        if (flipped) postScale(-1f, 1f)
        if (rotationDegrees != 0) postRotate(rotationDegrees.toFloat())
    }
}
