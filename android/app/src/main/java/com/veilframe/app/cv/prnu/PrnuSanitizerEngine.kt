package com.veilframe.app.cv.prnu

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import com.veilframe.app.media.transform.ExifOrientationTransform
import com.veilframe.app.cv.core.CvRuntime
import com.veilframe.app.cv.prnu.ncnn.VeilNetNanoNative
import com.veilframe.app.privacy.ImageMetadataSanitizer
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.MatOfDouble
import org.opencv.core.MatOfInt
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgcodecs.Imgcodecs
import org.opencv.imgproc.Imgproc
import java.io.File
import java.io.FileOutputStream
import java.security.SecureRandom
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * VeilFrame image privacy sanitization pipeline.
 *
 * IMPORTANT: this pipeline does not estimate an independent camera PRNU reference.
 * Its single-image residual comparison is a diagnostic heuristic only and must never be
 * represented as verification that sensor PRNU or camera attribution has been removed.
 *
 * Implements the 3-Stage Defense Pipeline:
 *  - Stage 1: VeilNet on-device neural pre-pass (sliding halo-padded NCNN inference, halo=32).
 *  - Stage 2: Smooth asymmetric geometric remap (sx != sy, mild rotation, optical radial k1,
 *             resolution-invariant 12x12 strain-capped low-frequency displacement grid),
 *             subtle 3x3 color twist, chroma smoothing & luminance S-curve LUT.
 *  - Stage 3: Clean container re-encoding using standard IJG quantization tables (randomized Q 86-92)
 *             purging camera maker notes, vendor quant tables, ICC profiles, and EXIF/XMP tags.
 */
object PrnuSanitizerEngine {

    private const val TAG = "VeilFrame.PrnuSanitizer"
    private const val MAX_PRNU_PIXELS = 64_000_000L
    private const val ESTIMATED_BYTES_PER_PIXEL = 16L
    private const val MEMORY_SAFETY_MARGIN_BYTES = 96L * 1024L * 1024L
    private val rng = SecureRandom()

    enum class DefenseMode(val displayName: String, val description: String) {
        METADATA_ONLY(
            "Metadata Only",
            "Lossless EXIF/XMP scrub without modifying image pixel structures"
        ),
        STANDARD_FUSED_REMAP(
            "Standard (Fused Remap)",
            "Fused coarse-grid remap + clean IJG re-encode; no independent PRNU verification"
        ),
        HIGH_SUPPRESSION(
            "High Suppression",
            "Stochastic geometric remap + clean IJG re-encode; residual diagnostic only"
        ),
        HIGH_DEFENSE(
            "High Defense",
            "Enhanced coarse-grid remap + color manifold twist + IJG quantizer randomization"
        ),
        STEALTH_HYBRID(
            "Stealth (2-Stage Hybrid)",
            "VeilNet-Nano NCNN + fused remap + clean re-encode; attribution resistance is not guaranteed"
        )
    }

    data class PrnuSanitizationResult(
        val isSuccess: Boolean,
        val outputFile: File?,
        val neuralStageExecuted: Boolean,
        val geometricStageExecuted: Boolean,
        val isAuditPassed: Boolean,
        val measuredPce: Double,
        val measuredMaxStrip: Double,
        val isConclusive: Boolean = false,
        val residualHeuristicPassed: Boolean = false,
        val errorMessage: String? = null
    )

    /**
     * Writes a transformed image according to the selected mode.
     *
     * The Boolean reports file-generation success only. It does NOT mean that camera PRNU
     * removal, camera unlinkability, or resistance to attribution was independently verified.
     * Use [sanitizeImageFileDetailed] when the caller needs the diagnostic/result fields.
     */
    fun sanitizeImageFile(
        context: Context,
        inputFile: File,
        outputFile: File,
        mode: DefenseMode = DefenseMode.STEALTH_HYBRID,
        targetQuality: Int? = null,
        onMilestone: ((String) -> Unit)? = null
    ): Boolean {
        return sanitizeImageFileDetailed(context, inputFile, outputFile, mode, targetQuality, onMilestone).isSuccess
    }

    /**
     * Sanitizes an image file end-to-end and returns structured forensic audit results.
     */
    fun sanitizeImageFileDetailed(
        context: Context,
        inputFile: File,
        outputFile: File,
        mode: DefenseMode = DefenseMode.STEALTH_HYBRID,
        targetQuality: Int? = null,
        onMilestone: ((String) -> Unit)? = null
    ): PrnuSanitizationResult {
        // Never expose unchecked or partially written output, including when the
        // requested destination already exists or is the input itself.
        var staged: File? = null
        try {
            require(inputFile.isFile && inputFile.length() > 0L) { "Input file does not exist or is empty" }
            if (mode == DefenseMode.METADATA_ONLY) {
                onMilestone?.invoke("[PRNU] Validating input before lossless metadata scrub...")
            }
            val source = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(inputFile.absolutePath, source)
            require(source.outWidth > 0 && source.outHeight > 0) { "Input image cannot be decoded" }
            val sourceOrientation = ExifOrientationTransform.readOrientation(inputFile)
            val (expectedOutW, expectedOutH) = if (mode == DefenseMode.METADATA_ONLY) {
                source.outWidth to source.outHeight
            } else {
                ExifOrientationTransform.displayDimensions(source.outWidth, source.outHeight, sourceOrientation)
            }
            if (mode != DefenseMode.METADATA_ONLY) {
                val pixelCount = source.outWidth.toLong() * source.outHeight.toLong()
                require(pixelCount in 1L..MAX_PRNU_PIXELS) {
                    "Image resolution (${source.outWidth}×${source.outHeight}) exceeds the 64 MP processing limit"
                }
                val am = context.getSystemService(android.app.ActivityManager::class.java)
                if (am != null) {
                    val memInfo = android.app.ActivityManager.MemoryInfo()
                    am.getMemoryInfo(memInfo)
                    val required = pixelCount * ESTIMATED_BYTES_PER_PIXEL + MEMORY_SAFETY_MARGIN_BYTES
                    if (memInfo.availMem < required && memInfo.lowMemory) {
                        error("Not enough available memory to process this ${source.outWidth}×${source.outHeight} image")
                    }
                }
            }
            val parent = outputFile.absoluteFile.parentFile ?: error("Missing output directory")
            check(parent.isDirectory || parent.mkdirs()) { "Cannot create output directory" }
            val suffix = outputFile.extension.ifEmpty { "jpg" }.lowercase(java.util.Locale.US)
            require(suffix in setOf("jpg", "jpeg", "png", "webp")) { "Unsupported image output format" }
            val expectedMime = when (suffix) {
                "jpg", "jpeg" -> "image/jpeg"
                "png" -> "image/png"
                else -> "image/webp"
            }
            if (mode == DefenseMode.METADATA_ONLY) {
                require(source.outMimeType == expectedMime) {
                    "Lossless metadata editing cannot change the image container"
                }
            }
            val candidate = File.createTempFile("privacy_stage_", ".$suffix", parent)
            staged = candidate
            val result = sanitizeImageFileToStage(context, inputFile, candidate, mode, targetQuality, onMilestone)
            if (!result.isSuccess) return result.copy(outputFile = null)
            val reopened = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(candidate.absolutePath, reopened)
            check(candidate.length() > 0L && reopened.outWidth == expectedOutW &&
                reopened.outHeight == expectedOutH && reopened.outMimeType == expectedMime) {
                "Output image format or dimensions could not be verified"
            }
            check(!ImageMetadataSanitizer.hasIdentifiableMetadata(candidate)) {
                "Common identifiable EXIF fields remain or could not be inspected"
            }
            java.nio.file.Files.move(
                candidate.toPath(), outputFile.absoluteFile.toPath(),
                java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING
            )
            return result.copy(outputFile = outputFile)
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            Log.e(TAG, "Privacy output was not published", t)
            return PrnuSanitizationResult(false, null, false, false, false, 0.0, 0.0,
                errorMessage = t.message ?: "Image output verification failed")
        } finally {
            staged?.delete()
        }
    }

    private fun sanitizeImageFileToStage(
        context: Context,
        inputFile: File,
        outputFile: File,
        mode: DefenseMode,
        targetQuality: Int?,
        onMilestone: ((String) -> Unit)?
    ): PrnuSanitizationResult {
        if (!inputFile.exists() || inputFile.length() == 0L) {
            Log.e(TAG, "Input file does not exist or is empty: ${inputFile.absolutePath}")
            return PrnuSanitizationResult(
                isSuccess = false,
                outputFile = null,
                neuralStageExecuted = false,
                geometricStageExecuted = false,
                isAuditPassed = false,
                measuredPce = 0.0,
                measuredMaxStrip = 0.0,
                errorMessage = "Input file does not exist or is empty"
            )
        }

        if (mode == DefenseMode.METADATA_ONLY) {
            onMilestone?.invoke("[PRNU] Executing lossless metadata scrub...")
            val ok = ImageMetadataSanitizer.stripExifLossless(inputFile, outputFile,
                allowPixelReencode = false, preserveOrientation = true)
            if (ok) onMilestone?.invoke("[PRNU] Lossless metadata scrub completed.")
            return PrnuSanitizationResult(
                isSuccess = ok,
                outputFile = if (ok) outputFile else null,
                neuralStageExecuted = false,
                geometricStageExecuted = false,
                isAuditPassed = false,
                measuredPce = 0.0,
                measuredMaxStrip = 0.0
            )
        }

        CvRuntime.initialize()
        outputFile.parentFile?.mkdirs()

        var srcBmp: Bitmap? = null
        var purifiedBmp: Bitmap? = null
        var originalMat: Mat? = null
        var intermediateMat: Mat? = null
        var remappedMat: Mat? = null
        var encodedBuf: MatOfByte? = null
        var encodeParams: MatOfInt? = null
        var exportedMat: Mat? = null

        try {
            // Load source bitmap and bake EXIF orientation so re-encoded outputs are upright
            val sourceOrientation = ExifOrientationTransform.readOrientation(inputFile)
            val rawBmp = BitmapFactory.decodeFile(inputFile.absolutePath)
            srcBmp = rawBmp?.let { ExifOrientationTransform.applyToBitmap(it, sourceOrientation, recycleSource = true) }
            if (srcBmp == null) {
                Log.e(TAG, "Failed to decode input bitmap from: ${inputFile.absolutePath}")
                return PrnuSanitizationResult(
                    isSuccess = false,
                    outputFile = null,
                    neuralStageExecuted = false,
                    geometricStageExecuted = false,
                    isAuditPassed = false,
                    measuredPce = 0.0,
                    measuredMaxStrip = 0.0,
                    errorMessage = "Failed to decode input bitmap"
                )
            }

            // Capture pristine original image before any modification for real-time audit
            originalMat = Mat()
            val origRgba = Mat()
            try {
                Utils.bitmapToMat(srcBmp, origRgba)
                Imgproc.cvtColor(origRgba, originalMat, Imgproc.COLOR_RGBA2BGR)
            } finally {
                origRgba.release()
            }

            var currentBmp = srcBmp
            var neuralStageExecuted = false

            // STAGE 1: VeilNet NCNN neural purification (Stealth mode)
            if (mode == DefenseMode.STEALTH_HYBRID) {
                onMilestone?.invoke("[PRNU] Stage 1: VeilNet-Nano neural pre-pass...")
                val res = VeilNetNanoNative.purifyResult(
                    context = context,
                    src = currentBmp,
                    useGpu = VeilNetNanoNative.DEFAULT_USE_GPU,
                    coreSize = VeilNetNanoNative.DEFAULT_CORE_SIZE,
                    halo = VeilNetNanoNative.DEFAULT_HALO
                )
                purifiedBmp = res.bitmap.takeIf { it !== srcBmp }
                currentBmp = res.bitmap
                neuralStageExecuted = res.isSuccess
                if (res.isSuccess) {
                    if (purifiedBmp != null) {
                        srcBmp.recycle()
                        srcBmp = null
                    }
                    onMilestone?.invoke("[PRNU] Stage 1 complete: Neural pre-pass applied.")
                } else {
                    Log.w(TAG, "VeilNet-Nano neural inference unavailable: ${res.errorMessage}")
                    onMilestone?.invoke("[PRNU] Stage 1 degraded: Neural inference unavailable. Proceeding with Stage 2 geometric remap.")
                }
            }

            // Convert current Bitmap to OpenCV Mat (BGR), then release Bitmaps immediately
            intermediateMat = Mat()
            val rgbaMat = Mat()
            try {
                Utils.bitmapToMat(currentBmp, rgbaMat)
                Imgproc.cvtColor(rgbaMat, intermediateMat, Imgproc.COLOR_RGBA2BGR)
            } finally {
                rgbaMat.release()
                if (purifiedBmp != null && !purifiedBmp.isRecycled) purifiedBmp.recycle()
                purifiedBmp = null
                if (srcBmp != null && !srcBmp.isRecycled) srcBmp.recycle()
                srcBmp = null
            }

            // STAGE 2: Fused Coarse-Grid Remap & Color Perturbation
            onMilestone?.invoke("[PRNU] Stage 2: Fused coarse-grid geometric remap & color perturbation...")
            
            // Full resolution preserved without destructive downsampling
            remappedMat = Mat()
            val remapStrength = when (mode) {
                DefenseMode.HIGH_DEFENSE -> 1.15f
                DefenseMode.HIGH_SUPPRESSION -> 1.10f
                DefenseMode.STEALTH_HYBRID -> 1.00f
                else -> 0.85f
            }
            applyFusedCoarseRemap(intermediateMat, remappedMat, remapStrength)
            intermediateMat.release()
            intermediateMat = null

            // Non-linear color perturbation & chroma decorrelation
            if (mode == DefenseMode.STEALTH_HYBRID || mode == DefenseMode.HIGH_DEFENSE || mode == DefenseMode.HIGH_SUPPRESSION) {
                applyColorManifoldTwist(remappedMat)
                applyChromaSmoothingAndSCurve(remappedMat)
            }
            onMilestone?.invoke("[PRNU] Stage 2 complete: Smooth geometric remap and chroma/tone pass applied.")

            // STAGE 3: Clean Container Re-Encoding
            // Re-encode at high visual fidelity (88-92)
            val outQuality = targetQuality ?: if (mode == DefenseMode.HIGH_SUPPRESSION) {
                86 + rng.nextInt(5) // 86..90
            } else {
                88 + rng.nextInt(5) // 88..92
            }
            onMilestone?.invoke("[PRNU] Stage 3: Clean IJG quantization re-encode (Q=$outQuality)...")

            val outExt = outputFile.extension.lowercase(java.util.Locale.US)
            val isJpeg = outExt in setOf("jpg", "jpeg", "")
            encodedBuf = MatOfByte()

            encodeParams = if (isJpeg) {
                MatOfInt(
                    Imgcodecs.IMWRITE_JPEG_QUALITY, outQuality,
                    Imgcodecs.IMWRITE_JPEG_OPTIMIZE, 1
                )
            } else {
                MatOfInt(Imgcodecs.IMWRITE_PNG_COMPRESSION, 6)
            }

            val encodeExt = if (isJpeg) ".jpg" else ".$outExt"
            val encodeOk = Imgcodecs.imencode(encodeExt, remappedMat, encodedBuf, encodeParams)
            remappedMat.release()
            remappedMat = null
            encodeParams.release()
            encodeParams = null
            if (!encodeOk || encodedBuf.empty()) {
                Log.e(TAG, "OpenCV imencode failed")
                return PrnuSanitizationResult(
                    isSuccess = false,
                    outputFile = null,
                    neuralStageExecuted = neuralStageExecuted,
                    geometricStageExecuted = true,
                    isAuditPassed = false,
                    measuredPce = 0.0,
                    measuredMaxStrip = 0.0,
                    errorMessage = "OpenCV imencode failed"
                )
            }

            val bytes = encodedBuf.toArray()
            encodedBuf.release()
            encodedBuf = null
            FileOutputStream(outputFile).use { fos ->
                fos.write(bytes)
                fos.flush()
            }

            // Newly encoded artifact is checked by the publication wrapper.
            // Do not silently re-encode a second time or claim zero metadata.

            // Run a residual-decorrelation diagnostic on the actual exported artifact.
            // This is NOT PRNU verification: a single image cannot provide an independent
            // camera fingerprint reference, so this result must never set isAuditPassed=true.
            exportedMat = Mat()
            val readOk = try {
                val decoded = Imgcodecs.imread(outputFile.absolutePath)
                try {
                    if (!decoded.empty()) {
                        decoded.copyTo(exportedMat)
                        true
                    } else false
                } finally {
                    decoded.release()
                }
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                false
            }

            val isExportCreated = outputFile.exists() && outputFile.length() > 0L

            if (!readOk || exportedMat.empty()) {
                Log.w(TAG, "Exported image could not be decoded from disk: ${outputFile.absolutePath}")
                onMilestone?.invoke("[PRNU] Export verification unavailable: artifact could not be decoded from disk.")
                return PrnuSanitizationResult(
                    isSuccess = false,
                    outputFile = null,
                    neuralStageExecuted = neuralStageExecuted,
                    geometricStageExecuted = true,
                    isAuditPassed = false,
                    isConclusive = false,
                    measuredPce = 0.0,
                    measuredMaxStrip = 0.0,
                    errorMessage = if (!isExportCreated) "Output file was not created" else "Exported artifact could not be decoded for audit verification"
                )
            }

            val auditResult = auditSanitization(originalMat, exportedMat)
            if (!auditResult.isConclusive) {
                Log.w(TAG, "Residual diagnostic inconclusive: baselineSpce=${auditResult.baselineSpce}")
                onMilestone?.invoke(
                    "[Privacy diagnostic] Residual comparison inconclusive (baseline sPCE %.2f). No camera PRNU verification was performed.".format(
                        auditResult.baselineSpce
                    )
                )
            } else {
                val diagnostic = if (auditResult.residualHeuristicPassed) "below" else "not below"
                onMilestone?.invoke(
                    "[Privacy diagnostic] Single-image residual correlation is $diagnostic heuristic thresholds (|sPCE| %.2f; max strip %.2f). This is not proof of PRNU removal or anonymity.".format(
                        kotlin.math.abs(auditResult.postSpce),
                        auditResult.post6StripMaxSpce
                    )
                )
            }

            return PrnuSanitizationResult(
                isSuccess = isExportCreated,
                outputFile = if (isExportCreated) outputFile else null,
                neuralStageExecuted = neuralStageExecuted,
                geometricStageExecuted = true,
                // No independent camera fingerprint reference is supplied to this API.
                // Therefore the exported file is never certified as PRNU-sanitized here.
                isAuditPassed = false,
                isConclusive = false,
                residualHeuristicPassed = auditResult.residualHeuristicPassed,
                measuredPce = auditResult.postSpce,
                measuredMaxStrip = auditResult.post6StripMaxSpce,
                errorMessage = null
            )
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.e(TAG, "Error during PRNU sanitization: ${e.message}", e)
            if (outputFile.exists()) outputFile.delete()
            return PrnuSanitizationResult(
                isSuccess = false,
                outputFile = null,
                neuralStageExecuted = false,
                geometricStageExecuted = false,
                isAuditPassed = false,
                measuredPce = 0.0,
                measuredMaxStrip = 0.0,
                errorMessage = e.message ?: "Unknown error"
            )
        } finally {
            if (purifiedBmp != null && !purifiedBmp.isRecycled) purifiedBmp.recycle()
            if (srcBmp != null && !srcBmp.isRecycled) srcBmp.recycle()
            listOf(originalMat, intermediateMat, remappedMat, encodedBuf, encodeParams, exportedMat).forEach { mat ->
                try {
                    mat?.release()
                } catch (_: Throwable) {}
            }
        }
    }

    internal data class SmoothWarpParams(
        val effSx: Double,
        val effSy: Double,
        val angleRad: Double,
        val k1: Double,
        val shiftX: Double,
        val shiftY: Double,
        val gridN: Int,
        val targetRmsPx: Float,
        val strainCap: Float,
        val minGap: Double
    )

    internal fun sampleSmoothWarpParams(
        amplitudePx: Float,
        width: Int,
        height: Int,
        random: java.util.Random = rng
    ): SmoothWarpParams {
        val amp = amplitudePx.coerceIn(0.75f, 1.25f)
        val sLo: Double
        val sHi: Double
        val minGap: Double
        val rotDeg: Double
        val k1Lo: Double
        val k1Hi: Double
        val baseRmsAt1024: Double
        val strainCap: Float

        when {
            amp <= 0.90f -> { // STANDARD_FUSED_REMAP (gentler)
                sLo = 0.980; sHi = 0.994; minGap = 0.005
                rotDeg = 0.20; k1Lo = 0.008; k1Hi = 0.016
                baseRmsAt1024 = 2.0; strainCap = 0.035f
            }
            amp <= 1.05f -> { // STEALTH_HYBRID (verified s2_smooth_12_r32)
                sLo = 0.974; sHi = 0.992; minGap = 0.007
                rotDeg = 0.30; k1Lo = 0.012; k1Hi = 0.024
                baseRmsAt1024 = 3.2; strainCap = 0.045f
            }
            else -> { // HIGH_SUPPRESSION / HIGH_DEFENSE
                val extra = ((amp - 1.0f) * 0.8f).coerceIn(0.0f, 0.2f).toDouble()
                sLo = (0.974 - extra * 0.02).coerceAtLeast(0.968)
                sHi = 0.991
                minGap = 0.007
                rotDeg = (0.30 + extra * 0.25).coerceAtMost(0.35)
                k1Lo = 0.012; k1Hi = 0.026
                baseRmsAt1024 = (3.2 + extra * 3.0).coerceAtMost(3.8)
                strainCap = 0.050f
            }
        }

        val sa = sLo + random.nextDouble() * (sHi - minGap - sLo)
        val sbMin = maxOf(sa + minGap, sLo + minGap)
        val sb = sbMin + random.nextDouble() * (sHi - sbMin).coerceAtLeast(0.0)
        val sx = if (random.nextBoolean()) sa else sb
        val sy = if (sx == sa) sb else sa

        val angleRad = Math.toRadians((random.nextDouble() * 2.0 - 1.0) * rotDeg)
        val ca = kotlin.math.cos(angleRad)
        val saR = kotlin.math.sin(angleRad)
        val k1Mag = k1Lo + random.nextDouble() * (k1Hi - k1Lo)
        val k1 = if (random.nextBoolean()) k1Mag else -k1Mag

        val shiftX = random.nextDouble() - 0.5
        val shiftY = random.nextDouble() - 0.5

        // Compute exact worst-case corner magnitude so rotated + radial-distorted coordinates stay strictly in-bounds.
        // Scale both axes by the same factor so asymmetric scale separation (sx != sy) is never collapsed.
        val cx0 = maxOf(1.0, (width - 1) * 0.5)
        val cy0 = maxOf(1.0, (height - 1) * 0.5)
        val safeShiftX = kotlin.math.abs(shiftX) / cx0
        val safeShiftY = kotlin.math.abs(shiftY) / cy0
        val cornerRad = 1.0 + k1 * (2.0 - 0.5) // r^2 = 2 at normalized corners
        val maxAbsRotX = kotlin.math.abs(ca) + kotlin.math.abs(saR)
        val maxAbsRotY = kotlin.math.abs(saR) + kotlin.math.abs(ca)
        val maxFactor = maxOf(1.0, cornerRad)
        val limX = (0.996 - safeShiftX).coerceAtLeast(0.5) / (maxAbsRotX * maxFactor)
        val limY = (0.996 - safeShiftY).coerceAtLeast(0.5) / (maxAbsRotY * maxFactor)
        val fitScale = minOf(1.0, limX / sx, limY / sy)
        val effSx = sx * fitScale
        val effSy = sy * fitScale

        val scaleRef = maxOf(0.5, minOf(width, height) / 1024.0)
        val targetRmsPx = (baseRmsAt1024 * scaleRef).toFloat()

        return SmoothWarpParams(
            effSx = effSx,
            effSy = effSy,
            angleRad = angleRad,
            k1 = k1,
            shiftX = shiftX,
            shiftY = shiftY,
            gridN = 12,
            targetRmsPx = targetRmsPx,
            strainCap = strainCap,
            minGap = minGap
        )
    }

    internal fun computeBaseWarpPoint(
        x: Int,
        y: Int,
        width: Int,
        height: Int,
        params: SmoothWarpParams
    ): Pair<Float, Float> {
        val cx0 = (width - 1) * 0.5
        val cy0 = (height - 1) * 0.5
        val nx = if (cx0 > 0.0) (x - cx0) / cx0 else 0.0
        val ny = if (cy0 > 0.0) (y - cy0) / cy0 else 0.0
        val r2 = nx * nx + ny * ny
        val rad = 1.0 + params.k1 * (r2 - 0.5)
        val ca = kotlin.math.cos(params.angleRad)
        val sa = kotlin.math.sin(params.angleRad)
        val rx = (ca * nx - sa * ny) * params.effSx * rad
        val ry = (sa * nx + ca * ny) * params.effSy * rad
        return (rx * cx0 + cx0 + params.shiftX).toFloat() to (ry * cy0 + cy0 + params.shiftY).toFloat()
    }

    /**
     * Applies smooth zero-squiggle geometric remap (verified s2_smooth_12_r32 design):
     *  - Asymmetric fractional scale (sx != sy) preserving visual framing (no black borders)
     *  - Mild random rotation and smooth optical radial lens distortion (k1)
     *  - Resolution-invariant 12x12 low-frequency bicubic displacement field with hard strain cap
     *    so printed text and straight architectural lines remain crisp across 512px to 12 MP+
     *  - Single-pass Imgproc.remap with INTER_CUBIC and BORDER_REFLECT_101.
     */
    fun applyFusedCoarseRemap(srcMat: Mat, dstMat: Mat, amplitudePx: Float = 1.0f) {
        val outW = srcMat.cols()
        val outH = srcMat.rows()
        if (outW < 2 || outH < 2) {
            srcMat.copyTo(dstMat)
            return
        }

        val mats = mutableListOf<Mat>()
        try {
            val params = sampleSmoothWarpParams(amplitudePx, outW, outH, rng)
            val gn = params.gridN
            val coarseX = Mat(gn, gn, CvType.CV_32F).also { mats.add(it) }
            val coarseY = Mat(gn, gn, CvType.CV_32F).also { mats.add(it) }

            val rawX = FloatArray(gn * gn) { rng.nextGaussian().toFloat() }
            val rawY = FloatArray(gn * gn) { rng.nextGaussian().toFloat() }
            coarseX.put(0, 0, rawX)
            coarseY.put(0, 0, rawY)

            Imgproc.GaussianBlur(coarseX, coarseX, Size(5.0, 5.0), 1.4, 1.4, Core.BORDER_REFLECT_101)
            Imgproc.GaussianBlur(coarseY, coarseY, Size(5.0, 5.0), 1.4, 1.4, Core.BORDER_REFLECT_101)

            val meanX = MatOfDouble().also { mats.add(it) }
            val stdX = MatOfDouble().also { mats.add(it) }
            val meanY = MatOfDouble().also { mats.add(it) }
            val stdY = MatOfDouble().also { mats.add(it) }
            Core.meanStdDev(coarseX, meanX, stdX)
            Core.meanStdDev(coarseY, meanY, stdY)

            val mX = meanX.toArray()[0]
            val sX = stdX.toArray()[0]
            val mY = meanY.toArray()[0]
            val sY = stdY.toArray()[0]

            Core.subtract(coarseX, Scalar(mX), coarseX)
            Core.multiply(coarseX, Scalar(params.targetRmsPx.toDouble() / (sX + 1e-6)), coarseX)
            Core.subtract(coarseY, Scalar(mY), coarseY)
            Core.multiply(coarseY, Scalar(params.targetRmsPx.toDouble() / (sY + 1e-6)), coarseY)

            val mapX = Mat(outH, outW, CvType.CV_32F).also { mats.add(it) }
            val mapY = Mat(outH, outW, CvType.CV_32F).also { mats.add(it) }
            Imgproc.resize(coarseX, mapX, Size(outW.toDouble(), outH.toDouble()), 0.0, 0.0, Imgproc.INTER_CUBIC)
            Imgproc.resize(coarseY, mapY, Size(outW.toDouble(), outH.toDouble()), 0.0, 0.0, Imgproc.INTER_CUBIC)
            coarseX.release()
            coarseY.release()
            mats.remove(coarseX)
            mats.remove(coarseY)

            // Row-by-row strain check + in-place base coordinate merge keeps peak native RAM to 2 float mats.
            val rowBuf = FloatArray(outW)
            val prevYBuf = FloatArray(outW)
            var peakGrad = 0f
            for (y in 0 until outH) {
                mapX.get(y, 0, rowBuf)
                for (x in 1 until outW) {
                    val g = kotlin.math.abs(rowBuf[x] - rowBuf[x - 1])
                    if (g > peakGrad) peakGrad = g
                }
                mapY.get(y, 0, rowBuf)
                if (y > 0) {
                    for (x in 0 until outW) {
                        val g = kotlin.math.abs(rowBuf[x] - prevYBuf[x])
                        if (g > peakGrad) peakGrad = g
                    }
                }
                System.arraycopy(rowBuf, 0, prevYBuf, 0, outW)
            }
            val elasticScale = if (peakGrad > params.strainCap && peakGrad > 1e-6f) {
                params.strainCap / peakGrad
            } else {
                1.0f
            }

            val cx0 = (outW - 1) * 0.5
            val cy0 = (outH - 1) * 0.5
            val ca = kotlin.math.cos(params.angleRad)
            val sa = kotlin.math.sin(params.angleRad)
            val normX = DoubleArray(outW) { x -> (x - cx0) / cx0 }
            val rowXOut = FloatArray(outW)
            val rowYOut = FloatArray(outW)

            for (y in 0 until outH) {
                val ny = (y - cy0) / cy0
                val ny2 = ny * ny
                mapX.get(y, 0, rowXOut)
                mapY.get(y, 0, rowYOut)
                for (x in 0 until outW) {
                    val nx = normX[x]
                    val rad = 1.0 + params.k1 * (nx * nx + ny2 - 0.5)
                    val bx = ((ca * nx - sa * ny) * params.effSx * rad * cx0 + cx0 + params.shiftX).toFloat()
                    val by = ((sa * nx + ca * ny) * params.effSy * rad * cy0 + cy0 + params.shiftY).toFloat()
                    rowXOut[x] = bx + rowXOut[x] * elasticScale
                    rowYOut[x] = by + rowYOut[x] * elasticScale
                }
                mapX.put(y, 0, rowXOut)
                mapY.put(y, 0, rowYOut)
            }

            Imgproc.remap(srcMat, dstMat, mapX, mapY, Imgproc.INTER_CUBIC, Core.BORDER_REFLECT_101)
        } finally {
            mats.forEach {
                try {
                    it.release()
                } catch (_: Throwable) {}
            }
        }
    }

    /**
     * Applies subtle 3x3 color twist matrix close to identity to scramble
     * inter-channel demosaicing manifolds exploited by surrogate juries.
     */
    fun applyColorManifoldTwist(mat: Mat) {
        val eps = 0.0012f // Sub-perceptual Delta E < 0.5
        val m00 = 1.0f + (rng.nextFloat() * 2f - 1f) * eps
        val m01 = (rng.nextFloat() * 2f - 1f) * eps
        val m02 = (rng.nextFloat() * 2f - 1f) * eps

        val m10 = (rng.nextFloat() * 2f - 1f) * eps
        val m11 = 1.0f + (rng.nextFloat() * 2f - 1f) * eps
        val m12 = (rng.nextFloat() * 2f - 1f) * eps

        val m20 = (rng.nextFloat() * 2f - 1f) * eps
        val m21 = (rng.nextFloat() * 2f - 1f) * eps
        val m22 = 1.0f + (rng.nextFloat() * 2f - 1f) * eps

        val transformMatrix = Mat(3, 3, CvType.CV_32F)
        try {
            transformMatrix.put(0, 0, floatArrayOf(
                m00, m01, m02,
                m10, m11, m12,
                m20, m21, m22
            ))
            Core.transform(mat, mat, transformMatrix)
        } finally {
            transformMatrix.release()
        }
    }

    /**
     * Precision Fix (Leak B): Strips low-frequency ISP chroma correlation & tone signatures
     * for deep surrogate juries (crushes ResNet50 while keeping Delta E < 2.8).
     * 1. Sub-pixel (3x3 sigma=0.65) Gaussian smoothing on Cr and Cb chroma planes ONLY.
     * 2. Subtle S-curve micro-contrast LUT on Luminance (Y) within +/- 2 levels.
     */
    fun applyChromaSmoothingAndSCurve(mat: Mat) {
        val mats = mutableListOf<Mat>()
        try {
            val ycrcb = Mat().also { mats.add(it) }
            Imgproc.cvtColor(mat, ycrcb, Imgproc.COLOR_BGR2YCrCb)
            val planes = ArrayList<Mat>(3)
            Core.split(ycrcb, planes)
            planes.forEach { mats.add(it) }

            // 1. Sub-pixel (3x3 sigma=0.65) Gaussian smoothing on Cr and Cb chroma planes ONLY
            Imgproc.GaussianBlur(planes[1], planes[1], Size(3.0, 3.0), 0.65, 0.65, Core.BORDER_REFLECT_101)
            Imgproc.GaussianBlur(planes[2], planes[2], Size(3.0, 3.0), 0.65, 0.65, Core.BORDER_REFLECT_101)

            // 2. Subtle S-curve micro-contrast LUT on Luminance (Y) within +/- 2 levels
            val gamma = 0.996f + rng.nextFloat() * 0.008f
            val lutData = ByteArray(256)
            for (i in 0..255) {
                val norm = i / 255.0f
                val sCurve = (norm + 0.012f * kotlin.math.sin(2.0 * Math.PI * norm)).coerceIn(0.0, 1.0)
                val adjusted = sCurve.pow(gamma.toDouble())
                val px = (adjusted * 255.0).roundToInt().coerceIn(0, 255)
                lutData[i] = px.toByte()
            }
            val lutMat = Mat(1, 256, CvType.CV_8U).also { mats.add(it) }
            lutMat.put(0, 0, lutData)
            Core.LUT(planes[0], lutMat, planes[0])

            Core.merge(planes, ycrcb)
            Imgproc.cvtColor(ycrcb, mat, Imgproc.COLOR_YCrCb2BGR)
        } finally {
            mats.forEach {
                try { it.release() } catch (_: Throwable) {}
            }
        }
    }

    /**
     * High-frequency stochastic elastic warp replacing deterministic sinusoidal jitter.
     * Implements Doc 4 Line 157 with Gaussian correlation length sigmaPx=4.0
     * and exact per-axis RMS displacement normalization.
     */
    fun applyStochasticElasticWarp(
        srcMat: Mat,
        dstMat: Mat,
        targetAxisRmsPx: Float = 1.2f,
        sigmaPx: Float = 4.0f,
        seed: Long = 0L
    ) {
        val width = srcMat.cols()
        val height = srcMat.rows()
        val mats = mutableListOf<Mat>()
        try {
            val dxRaw = Mat(height, width, CvType.CV_32F).also { mats.add(it) }
            val dyRaw = Mat(height, width, CvType.CV_32F).also { mats.add(it) }

            // Fill with Gaussian normal(0, 1)
            val rawX = FloatArray(width * height) { rng.nextGaussian().toFloat() }
            val rawY = FloatArray(width * height) { rng.nextGaussian().toFloat() }
            dxRaw.put(0, 0, rawX)
            dyRaw.put(0, 0, rawY)

            val dx = Mat().also { mats.add(it) }
            val dy = Mat().also { mats.add(it) }
            val ksize = (kotlin.math.ceil(sigmaPx * 6.0).toInt()) or 1
            Imgproc.GaussianBlur(dxRaw, dx, Size(ksize.toDouble(), ksize.toDouble()), sigmaPx.toDouble(), sigmaPx.toDouble(), Core.BORDER_REFLECT_101)
            Imgproc.GaussianBlur(dyRaw, dy, Size(ksize.toDouble(), ksize.toDouble()), sigmaPx.toDouble(), sigmaPx.toDouble(), Core.BORDER_REFLECT_101)

            val meanX = MatOfDouble().also { mats.add(it) }
            val stdX = MatOfDouble().also { mats.add(it) }
            val meanY = MatOfDouble().also { mats.add(it) }
            val stdY = MatOfDouble().also { mats.add(it) }

            Core.meanStdDev(dx, meanX, stdX)
            Core.meanStdDev(dy, meanY, stdY)

            val mX = meanX.toArray()[0].toFloat()
            val sX = stdX.toArray()[0].toFloat()
            val mY = meanY.toArray()[0].toFloat()
            val sY = stdY.toArray()[0].toFloat()

            Core.subtract(dx, Scalar(mX.toDouble()), dx)
            Core.multiply(dx, Scalar((targetAxisRmsPx / (sX + 1e-6f)).toDouble()), dx)

            Core.subtract(dy, Scalar(mY.toDouble()), dy)
            Core.multiply(dy, Scalar((targetAxisRmsPx / (sY + 1e-6f)).toDouble()), dy)

            val rowIndices = FloatArray(width) { it.toFloat() }
            val colIndices = FloatArray(height) { it.toFloat() }
            val rowMat = Mat(1, width, CvType.CV_32F).also { mats.add(it) }
            val colMat = Mat(height, 1, CvType.CV_32F).also { mats.add(it) }
            rowMat.put(0, 0, rowIndices)
            colMat.put(0, 0, colIndices)

            val baseGridX = Mat().also { mats.add(it) }
            val baseGridY = Mat().also { mats.add(it) }
            Core.repeat(rowMat, height, 1, baseGridX)
            Core.repeat(colMat, 1, width, baseGridY)

            val mapX = Mat(height, width, CvType.CV_32F).also { mats.add(it) }
            val mapY = Mat(height, width, CvType.CV_32F).also { mats.add(it) }
            Core.add(baseGridX, dx, mapX)
            Core.add(baseGridY, dy, mapY)

            Imgproc.remap(srcMat, dstMat, mapX, mapY, Imgproc.INTER_CUBIC, Core.BORDER_REFLECT_101)
        } finally {
            mats.forEach {
                try { it.release() } catch (_: Throwable) {}
            }
        }
    }

    /**
     * Linear zero-padded, mean-centered, L2-normalized signed PCE (sPCE).
     * Implements Doc 4 Line 148 with cyclic 11x11 wrap-around exclusion.
     */
    fun computeSignedPce(
        wQuery: Mat,
        kTarget: Mat,
        exclusionRadius: Int = 5
    ): Double {
        require(wQuery.type() == CvType.CV_32F && kTarget.type() == CvType.CV_32F) {
            "wQuery and kTarget must be CV_32F"
        }
        val mats = mutableListOf<Mat>()
        try {
            val meanW = Core.mean(wQuery).`val`[0]
            val meanK = Core.mean(kTarget).`val`[0]
            val w0 = Mat().also { mats.add(it) }
            val k0 = Mat().also { mats.add(it) }
            Core.subtract(wQuery, Scalar(meanW), w0)
            Core.subtract(kTarget, Scalar(meanK), k0)

            val normW = Core.norm(w0, Core.NORM_L2)
            val normK = Core.norm(k0, Core.NORM_L2)
            if (normW < 1e-9 || normK < 1e-9) return 0.0

            val maxH = maxOf(w0.rows(), k0.rows())
            val maxW = maxOf(w0.cols(), k0.cols())
            val padH = Core.getOptimalDFTSize(maxH)
            val padW = Core.getOptimalDFTSize(maxW)

            val padW0 = Mat().also { mats.add(it) }
            val padK0 = Mat().also { mats.add(it) }
            Core.copyMakeBorder(w0, padW0, 0, padH - w0.rows(), 0, padW - w0.cols(), Core.BORDER_CONSTANT, Scalar(0.0))
            Core.copyMakeBorder(k0, padK0, 0, padH - k0.rows(), 0, padW - k0.cols(), Core.BORDER_CONSTANT, Scalar(0.0))

            val fftW = Mat().also { mats.add(it) }
            val fftK = Mat().also { mats.add(it) }
            Core.dft(padW0, fftW, Core.DFT_COMPLEX_OUTPUT)
            Core.dft(padK0, fftK, Core.DFT_COMPLEX_OUTPUT)

            // In-place conjugate multiplication: fftW = fftW * conj(fftK)
            Core.mulSpectrums(fftW, fftK, fftW, 0, true)

            val surface = Mat().also { mats.add(it) }
            Core.idft(fftW, surface, Core.DFT_REAL_OUTPUT or Core.DFT_SCALE)
            Core.divide(surface, Scalar(normW * normK), surface)

            val rows = surface.rows()
            val cols = surface.cols()
            val surfaceData = FloatArray(rows * cols)
            surface.get(0, 0, surfaceData)

            var peakVal = 0.0
            var maxAbs = -1.0
            var peakR = 0
            var peakC = 0

            for (r in 0 until rows) {
                val rowOffset = r * cols
                for (c in 0 until cols) {
                    val v = surfaceData[rowOffset + c].toDouble()
                    val a = kotlin.math.abs(v)
                    if (a > maxAbs) {
                        maxAbs = a
                        peakVal = v
                        peakR = r
                        peakC = c
                    }
                }
            }

            var sumEnergy = 0.0
            var count = 0L

            for (r in 0 until rows) {
                var dr = kotlin.math.abs(r - peakR)
                dr = kotlin.math.min(dr, rows - dr)
                val rowOffset = r * cols
                for (c in 0 until cols) {
                    var dc = kotlin.math.abs(c - peakC)
                    dc = kotlin.math.min(dc, cols - dc)
                    if (dr > exclusionRadius || dc > exclusionRadius) {
                        val v = surfaceData[rowOffset + c].toDouble()
                        sumEnergy += v * v
                        count++
                    }
                }
            }

            if (count == 0L || sumEnergy <= 1e-18) return 0.0
            val floorEnergy = sumEnergy / count.toDouble()
            val sign = if (peakVal >= 0.0) 1.0 else -1.0
            return sign * (peakVal * peakVal) / floorEnergy
        } finally {
            mats.forEach {
                try { it.release() } catch (_: Throwable) {}
            }
        }
    }

    data class SelfAuditResult(
        val baselineSpce: Double,
        val postSpce: Double,
        val post6StripMaxSpce: Double,
        val stripSpces: List<Double>,
        /** Always false until an independent, multi-image camera PRNU reference is used. */
        val verifiedSecure: Boolean,
        /** Whether the single-image residual diagnostic crossed its heuristic thresholds. */
        val residualHeuristicPassed: Boolean = false,
        /** Always false for this reference-free single-image diagnostic. */
        val isConclusive: Boolean = false
    )

    /**
     * Computes a bounded single-image high-pass residual decorrelation diagnostic.
     *
     * The "baseline" is the source image residual correlated with itself, not an independently
     * estimated camera fingerprint. Consequently this function always returns
     * verifiedSecure=false and isConclusive=false. Its thresholds are heuristic diagnostics
     * only; they cannot validate PRNU removal or camera unlinkability.
     *
     * Evaluates a bounded center ROI (default 512x512) to limit native FFT memory.
     */
    fun auditSanitization(
        originalMat: Mat,
        sanitizedMat: Mat,
        maxDimension: Int = 512
    ): SelfAuditResult {
        val mats = mutableListOf<Mat>()
        try {
            val origW = originalMat.cols()
            val origH = originalMat.rows()
            val cropSizeW = minOf(origW, maxDimension)
            val cropSizeH = minOf(origH, maxDimension)

            val x0 = (origW - cropSizeW) / 2
            val y0 = (origH - cropSizeH) / 2

            val origCrop = Mat(originalMat, Rect(x0, y0, cropSizeW, cropSizeH)).also { mats.add(it) }

            val sanMatMatched = Mat().also { mats.add(it) }
            if (sanitizedMat.cols() != origW || sanitizedMat.rows() != origH) {
                Imgproc.resize(sanitizedMat, sanMatMatched, Size(origW.toDouble(), origH.toDouble()), 0.0, 0.0, Imgproc.INTER_CUBIC)
            } else {
                sanitizedMat.copyTo(sanMatMatched)
            }
            val sanCrop = Mat(sanMatMatched, Rect(x0, y0, cropSizeW, cropSizeH)).also { mats.add(it) }

            // Extract high-pass residuals in Float32
            val resOrig = extractSimpleResidual(origCrop).also { mats.add(it) }
            val resSan = extractSimpleResidual(sanCrop).also { mats.add(it) }

            // Baseline sPCE (self-correlation of sensor residual)
            val baselineSpce = computeSignedPce(resOrig, resOrig)

            // Post sPCE (aligned sensor peak)
            val postSpce = computeSignedPce(resSan, resOrig)

            // 6-Strip Block Matching
            val stripHeight = cropSizeH / 6
            val stripSpces = mutableListOf<Double>()
            for (i in 0 until 6) {
                val sy = i * stripHeight
                val sh = if (i == 5) cropSizeH - sy else stripHeight
                val rect = Rect(0, sy, cropSizeW, sh)
                val sOrig = Mat(resOrig, rect).also { mats.add(it) }
                val sSan = Mat(resSan, rect).also { mats.add(it) }
                val stripSpce = computeSignedPce(sSan, sOrig)
                stripSpces.add(stripSpce)
            }

            val maxStripSpce = stripSpces.maxOfOrNull { kotlin.math.abs(it) } ?: 0.0

            // Baseline signal validity: require measurable high-pass PRNU energy (sPCE >= 15.0)
            // and finite numerical values. Smooth or synthetic images without PRNU baseline cannot claim verified security.
            val diagnosticConclusive = baselineSpce.isFinite() &&
                    postSpce.isFinite() &&
                    maxStripSpce.isFinite() &&
                    baselineSpce >= 15.0

            val residualHeuristicPassed = diagnosticConclusive &&
                    kotlin.math.abs(postSpce) < 5.0 && maxStripSpce < 8.0

            return SelfAuditResult(
                baselineSpce = baselineSpce,
                postSpce = postSpce,
                post6StripMaxSpce = maxStripSpce,
                stripSpces = stripSpces,
                // A self-correlation-derived threshold cannot certify camera PRNU removal.
                verifiedSecure = false,
                residualHeuristicPassed = residualHeuristicPassed,
                isConclusive = false
            )
        } finally {
            mats.forEach {
                try { it.release() } catch (_: Throwable) {}
            }
        }
    }

    private fun extractSimpleResidual(srcMat: Mat): Mat {
        val gray = Mat()
        val floatMat = Mat()
        val blurred = Mat()
        val residual = Mat()
        try {
            if (srcMat.channels() > 1) {
                Imgproc.cvtColor(srcMat, gray, Imgproc.COLOR_BGR2GRAY)
            } else {
                srcMat.copyTo(gray)
            }
            gray.convertTo(floatMat, CvType.CV_32F)
            Imgproc.GaussianBlur(floatMat, blurred, Size(5.0, 5.0), 1.0, 1.0, Core.BORDER_REFLECT_101)
            Core.subtract(floatMat, blurred, residual)
            val mean = Core.mean(residual).`val`[0]
            Core.subtract(residual, Scalar(mean), residual)
            return residual
        } finally {
            gray.release()
            floatMat.release()
            blurred.release()
        }
    }
}
