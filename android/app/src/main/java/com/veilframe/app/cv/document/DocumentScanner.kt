package com.veilframe.app.cv.document

import com.veilframe.app.cv.preprocess.Preprocessor
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

/**
 * DocumentScanner — detection + perspective correction + enhancement.
 *
 * Pipeline (detection runs at working resolution, warp at full resolution):
 *
 *   Camera/Image → downscale → grayscale → Gaussian blur → Canny → contours →
 *   polygon approximation → quadrilateral → perspective transform →
 *   full-resolution refinement → document enhancement
 */
object DocumentScanner {

    /** Output flavour applied after the warp. */
    enum class DocumentMode {
        /** Warped pixels, untouched. */
        ORIGINAL,

        /** Adaptive-threshold binary — receipts, printed text. */
        BLACK_AND_WHITE,

        /** Single channel. */
        GRAYSCALE,

        /** CLAHE local contrast + mild denoise — scans with uneven lighting. */
        ENHANCED,

        /** Warm-ish, sharpened, contrast-boosted — thermal receipts. */
        RECEIPT,

        /** ID / document mode: strong contrast, sharp text, minimal colour shift. */
        ID_DOCUMENT,

        /** Soft white-clipped scan: pure-white paper, no bleed-through, subtle ink color retained. */
        CLEAN_SCAN,

        /** Crisp scan plus edge-gated unsharp sharpening (zero halos on white paper). */
        SHARP_TEXT,

        /** Pure-white scan with gamma-lifted strokes to minimize printer toner usage. */
        INK_SAVING,

        /** 3-tier auto content classification: COLOR_FIGURE, COLOR_TEXT, or MONOCHROME_TEXT. */
        AUTO,
    }

    /** Authoritative 3-tier mapping from content class to enhancement mode. */
    fun autoModeFor(contentClass: DocumentContentClass): DocumentMode = when (contentClass) {
        DocumentContentClass.COLOR_FIGURE -> DocumentMode.ENHANCED
        DocumentContentClass.COLOR_TEXT -> DocumentMode.CLEAN_SCAN
        DocumentContentClass.MONOCHROME_TEXT -> DocumentMode.GRAYSCALE
    }

    data class ScanResult(
        val warped: Mat,
        /** TL, TR, BR, BL in source coordinates. */
        val corners: List<org.opencv.core.Point>,
        val confidence: Double,
        val mode: DocumentMode,
    )

    data class Options(
        val mode: DocumentMode = DocumentMode.ENHANCED,
        val workingMaxEdge: Int = 1280,
        val minCoverage: Double = 0.08,
        val segmentationService: com.veilframe.app.cv.segmentation.DocumentSegmentationService? = null,
    )

    /**
     * Scans a document out of [source].
     * Returns null when no plausible document quadrilateral was found — callers
     * can then fall back to a full-frame enhancement.
     */
    fun scan(source: Mat, options: Options = Options()): ScanResult? {
        require(!source.empty()) { "source is empty" }
        val (corners, confidence) = findCornersWithConfidence(
            source = source,
            segmentationService = options.segmentationService,
            isCaptureMode = true,
            workingMaxEdge = options.workingMaxEdge,
            minCoverage = options.minCoverage,
        )
        if (corners.size != 4) return null

        val warped = try {
            com.veilframe.app.cv.geometry.PerspectiveCorrector.correct(
                source,
                corners,
            )
        } catch (e: org.opencv.core.CvException) {
            return null
        } catch (e: IllegalArgumentException) {
            return null
        }
        var warpedToRelease: Mat? = warped
        try {
            val enhanced = enhance(warped, options.mode)
            if (enhanced === warped) {
                warpedToRelease = null
            }
            return ScanResult(
                warped = enhanced,
                corners = corners,
                confidence = confidence,
                mode = options.mode,
            )
        } finally {
            warpedToRelease?.release()
        }
    }

    /**
     * Full-frame fallback when no quad was detected: applies the mode
     * enhancement to the whole image (still useful for flatbed-like photos).
     */
    fun enhanceFullFrame(source: Mat, mode: DocumentMode): Mat = enhance(source.clone(), mode)

    /** Applies a document enhancement mode in place and returns [image]. */
    fun enhance(
        image: Mat,
        mode: DocumentMode,
        context: com.veilframe.app.cv.core.CvContext? = null,
    ): Mat = when (mode) {
        DocumentMode.ORIGINAL -> image

        DocumentMode.GRAYSCALE -> {
            context?.ensureActive()
            val enhanced = DocumentPostProcessor.enhanceGrayscaleImage(image)
            if (enhanced !== image) {
                enhanced.copyTo(image)
                enhanced.release()
            }
            image
        }

        DocumentMode.BLACK_AND_WHITE -> {
            context?.ensureActive()
            val binary = DocumentPostProcessor.binarizeDocument(image)
            if (binary !== image) {
                binary.copyTo(image)
                binary.release()
            }
            image
        }

        DocumentMode.ENHANCED -> {
            context?.ensureActive()
            val enhanced = DocumentPostProcessor.multiScaleRetinexOnL(image)
            if (enhanced !== image) {
                enhanced.copyTo(image)
                enhanced.release()
            }
            image
        }

        DocumentMode.RECEIPT -> {
            context?.ensureActive()
            val retinex = DocumentPostProcessor.multiScaleRetinexOnL(image)
            context?.ensureActive()
            val normalized = Preprocessor.normalize(retinex, clipLimit = 2.4)
            context?.ensureActive()
            val sharpened = Preprocessor.sharpen(normalized, amount = 0.6, radius = 1.0)
            if (sharpened !== image) {
                sharpened.copyTo(image)
                sharpened.release()
            }
            if (retinex !== image) {
                retinex.release()
            }
            if (normalized !== retinex && normalized !== image) {
                normalized.release()
            }
            image
        }

        DocumentMode.ID_DOCUMENT -> {
            context?.ensureActive()
            val retinex = DocumentPostProcessor.multiScaleRetinexOnL(image)
            context?.ensureActive()
            val sharpened = com.veilframe.app.cv.sharpen.SmartSharpener.sharpen(
                retinex,
                com.veilframe.app.cv.sharpen.SmartSharpener.Params(amount = 0.6, radius = 1.0, threshold = 2.0),
            )
            if (sharpened !== image) {
                sharpened.copyTo(image)
                sharpened.release()
            }
            if (retinex !== image) {
                retinex.release()
            }
            image
        }

        DocumentMode.CLEAN_SCAN -> {
            context?.ensureActive()
            val crisp = DocumentPostProcessor.enhanceCrispDocument(image, preserveInkColor = true)
            if (crisp !== image) {
                crisp.copyTo(image)
                crisp.release()
            }
            image
        }

        DocumentMode.SHARP_TEXT -> {
            context?.ensureActive()
            val sharp = DocumentPostProcessor.enhanceSharpText(image, preserveInkColor = true)
            if (sharp !== image) {
                sharp.copyTo(image)
                sharp.release()
            }
            image
        }

        DocumentMode.INK_SAVING -> {
            context?.ensureActive()
            val saved = DocumentPostProcessor.enhanceInkSaving(image)
            if (saved !== image) {
                saved.copyTo(image)
                saved.release()
            }
            image
        }

        DocumentMode.AUTO -> {
            context?.ensureActive()
            val detected = ColorDetector.classifyDocumentContent(image, emptyList())
            enhance(image, autoModeFor(detected), context)
        }
    }

    /**
     * Detects 4 document corners in [source] image coordinates.
     * When [segmentationService] is provided and available, evaluates the FairScan neural model
     * first, falling back cleanly to the classical OpenCV contour cascade.
     */
    fun findCornersWithConfidence(
        source: Mat,
        blurredMat: Mat? = null,
        edgesMat: Mat? = null,
        segmentationService: com.veilframe.app.cv.segmentation.DocumentSegmentationService? = null,
        isCaptureMode: Boolean = false,
        workingMaxEdge: Int = 1280,
        minCoverage: Double = 0.08,
        context: com.veilframe.app.cv.core.CvContext? = null,
    ): Pair<List<org.opencv.core.Point>, Double> {
        // Initialization now happens asynchronously. Checking isModelAvailable before
        // requesting inference would silently skip the neural path on the first frame.
        // runSegmentationDirect safely joins the model's dedicated executor and returns
        // null if the model really is unavailable.
        var neuralCorners: List<org.opencv.core.Point>? = null
        if (segmentationService != null) {
            val segResult = try {
                segmentationService.runSegmentationDirect(source)
            } catch (cancelled: java.util.concurrent.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (segResult != null) {
                neuralCorners = com.veilframe.app.cv.geometry.QuadDetector.detectFromSegmentation(
                    segmentation = segResult.segmentation,
                    originalWidth = source.cols(),
                    originalHeight = source.rows(),
                    isCaptureMode = isCaptureMode,
                )
            }
        }

        // Fast path: trust neural segmentation directly only when geometry is clearly full-page
        // and rectangular. Otherwise compare honestly against classical/paper-chroma detection so
        // narrow interior ink-column masks cannot masquerade as confidence=0.95.
        val needsClassicCheck = if (neuralCorners == null || neuralCorners.size != 4) {
            true
        } else {
            val nm = com.veilframe.app.cv.geometry.QuadDetector.quadMetrics(
                neuralCorners,
                source.cols(),
                source.rows(),
            )
            nm.coverage < 0.55 || nm.widthRatio < 0.72 || nm.heightRatio < 0.72 || nm.shapeConfidence < 0.78
        }

        val classicDetection = if (needsClassicCheck) {
            com.veilframe.app.cv.geometry.QuadDetector.detectWithBuffers(
                source = source,
                blurredMat = blurredMat,
                edgesMat = edgesMat,
                workingMaxEdge = workingMaxEdge,
                minCoverage = minCoverage,
                context = context,
            )
        } else {
            null
        }

        return com.veilframe.app.cv.geometry.QuadDetector.choosePreferredQuad(
            neural = neuralCorners,
            classic = classicDetection,
            imgW = source.cols(),
            imgH = source.rows(),
            minCoverage = minCoverage,
        ) ?: (emptyList<org.opencv.core.Point>() to 0.0)
    }

    fun findCorners(
        source: Mat,
        blurredMat: Mat? = null,
        edgesMat: Mat? = null,
        segmentationService: com.veilframe.app.cv.segmentation.DocumentSegmentationService? = null,
        isCaptureMode: Boolean = false,
        workingMaxEdge: Int = 1280,
        minCoverage: Double = 0.08,
        context: com.veilframe.app.cv.core.CvContext? = null,
    ): List<org.opencv.core.Point> = findCornersWithConfidence(
        source = source,
        blurredMat = blurredMat,
        edgesMat = edgesMat,
        segmentationService = segmentationService,
        isCaptureMode = isCaptureMode,
        workingMaxEdge = workingMaxEdge,
        minCoverage = minCoverage,
        context = context,
    ).first

    /**
     * Suspend version of corner detection for coroutines.
     * Reuses the canonical non-blocking [findCorners] pipeline directly.
     */
    suspend fun findCornersAsync(
        source: Mat,
        blurredMat: Mat? = null,
        edgesMat: Mat? = null,
        segmentationService: com.veilframe.app.cv.segmentation.DocumentSegmentationService? = null,
        isCaptureMode: Boolean = false,
        context: com.veilframe.app.cv.core.CvContext? = null,
    ): List<org.opencv.core.Point> = findCorners(
        source = source,
        blurredMat = blurredMat,
        edgesMat = edgesMat,
        segmentationService = segmentationService,
        isCaptureMode = isCaptureMode,
        context = context,
    )

    /**
     * Warps [source] by perspective transformation based on [corners].
     */
    fun warpPerspective(source: Mat, corners: List<org.opencv.core.Point>): Mat {
        return com.veilframe.app.cv.geometry.PerspectiveCorrector.correct(source, corners)
    }

    /**
     * Enhances [source] according to [mode] and returns a new Mat.
     */
    fun process(
        source: Mat,
        mode: DocumentMode,
        context: com.veilframe.app.cv.core.CvContext? = null,
    ): Mat {
        context?.ensureActive() // B6
        val cloned = source.clone()
        return enhance(cloned, mode, context)
    }
}
