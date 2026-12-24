package com.veilframe.app.qr.validation

import android.graphics.Bitmap
import android.graphics.Color
import java.util.Locale
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.veilframe.app.qr.QrStyle
import com.veilframe.app.qr.decoder.DecodeResult
import com.veilframe.app.qr.decoder.ZxingQrDecoder
import com.veilframe.app.qr.image.FootprintSampler
import com.veilframe.app.qr.image.ImageColorAnalyzer
import com.veilframe.app.cv.qr.QrRecoveryEngine
import com.veilframe.app.qr.geometry.D25Geometry
import com.veilframe.app.qr.model.BasicGeometryProfile
import com.veilframe.app.qr.model.FunctionPatternType
import com.veilframe.app.qr.model.ModuleShape
import com.veilframe.app.qr.model.QrDesign
import com.veilframe.app.qr.model.QrGeometry
import com.veilframe.app.qr.model.QrMatrix
import androidx.core.graphics.get
import androidx.core.graphics.scale

enum class RepairReason {
    RESTORE_QUIET_ZONE,
    RESTORE_FINDER_GEOMETRY,
    INCREASE_MODULE_SCALE,
    REDUCE_LOGO_SIZE,
    INCREASE_CONTRAST,
    REDUCE_DEFORMATION,
    ELEVATE_ERROR_CORRECTION
}

/**
 * Validation tier separating fast interactive preview validation from strict export compliance gating.
 */
enum class ValidationTier {
    FAST_PREVIEW,
    STRICT_COMPLIANCE
}

/**
 * Directional quiet-zone report preserving margin on all 4 boundaries (Audit C-02 / C-05).
 */
data class QuietZoneReport(
    val hasFourModuleMargin: Boolean,
    val quietZoneModules: Int,
    val left: Float = quietZoneModules.toFloat(),
    val top: Float = quietZoneModules.toFloat(),
    val right: Float = quietZoneModules.toFloat(),
    val bottom: Float = quietZoneModules.toFloat(),
    val minMargin: Float = minOf(left, top, right, bottom),
    val isCustomMargin: Boolean = false
)

data class ContrastReport(
    val meanDarkLuminance: Float,
    val p90DarkLuminance: Float,
    val meanLightLuminance: Float,
    val p10LightLuminance: Float,
    val separation: Float,
    val isContrastAdequate: Boolean
)

data class FinderIntegrityReport(
    val findersIntact: Boolean,
    val separatorsClear: Boolean
)

data class LogoOcclusionReport(
    val hasProtectedOverlap: Boolean,
    val affectedDataModules: Int,
    val affectedDataFraction: Float,
    val isWithinErrorCorrectionCapacity: Boolean
)

data class ScanabilityReport(
    val isScanReady: Boolean,
    val quietZone: QuietZoneReport,
    val contrast: ContrastReport,
    val finders: FinderIntegrityReport,
    val logo: LogoOcclusionReport,
    val decodeResult: DecodeResult,
    val errorCorrection: ErrorCorrectionLevel,
    val warnings: List<String>,
    val repairSuggestions: List<RepairReason>,
    val validationSkipped: Boolean = false,
    val tier: ValidationTier = ValidationTier.FAST_PREVIEW,
    val isStrictlyCompliant: Boolean = isScanReady && tier == ValidationTier.STRICT_COMPLIANCE
)

object ScanabilityValidator {

    private val mlKitDecoder by lazy { com.veilframe.app.qr.decoder.MlKitQrDecoder() }
    private val zxingHostTestShim by lazy { ZxingQrDecoder() }
    private val wechatDecoder by lazy { com.veilframe.app.qr.decoder.WeChatQrDecoder() }

    var primaryDecoder: com.veilframe.app.qr.decoder.QrDecoder? = null

    private fun isRobolectricJvmHost(): Boolean {
        val fp = android.os.Build.FINGERPRINT ?: ""
        return fp.equals("robolectric", ignoreCase = true) ||
            fp.contains("robolectric", ignoreCase = true)
    }

    /**
     * Decode chain resolution. Per the VeilFrame QR architecture:
     *   WeChatQRCode (PRIMARY - same engine users scan with) -> ML Kit -> ZXing.
     * Explicitly configured [primaryDecoder] still overrides everything.
     * When WeChatQRCode is unavailable (JVM tests, stripped builds) the chain
     * falls back to ML Kit exactly as before.
     */
    private fun resolveDecoder(): com.veilframe.app.qr.decoder.QrDecoder =
        primaryDecoder ?: if (wechatDecoder.isAvailable) wechatDecoder else mlKitDecoder

    /**
     * Fast validation executed during live editing on preview bitmaps (e.g. 512px).
     */
    suspend fun validateFast(
        bitmap: Bitmap,
        design: QrDesign,
        matrix: QrMatrix,
        expectedContent: String
    ): ScanabilityReport {
        return performValidation(bitmap, design, matrix, expectedContent, isStrict = false)
    }

    /**
     * Strict validation executed prior to final export.
     */
    suspend fun validateStrict(
        bitmap: Bitmap,
        design: QrDesign,
        matrix: QrMatrix,
        expectedContent: String
    ): ScanabilityReport {
        return performValidation(bitmap, design, matrix, expectedContent, isStrict = true)
    }

    private suspend fun performValidation(
        bitmap: Bitmap,
        design: QrDesign,
        matrix: QrMatrix,
        expectedContent: String,
        isStrict: Boolean
    ): ScanabilityReport {
        val geometry = QrGeometry.fromDesign(
            matrixSize = matrix.size,
            outputWidth = bitmap.width,
            outputHeight = bitmap.height,
            design = design
        )
        val minMargin = minOf(
            geometry.quietZoneLeftFloat,
            geometry.quietZoneTopFloat,
            geometry.quietZoneRightFloat,
            geometry.quietZoneBottomFloat
        )

        val minRequiredMargin = when {
            design.style == QrStyle.D25 -> 0.0f
            design.basicProfile == BasicGeometryProfile.EF_PARITY ||
            design.style == QrStyle.IMAGE_RESAMPLE ||
            design.style == QrStyle.IMAGE ||
            design.style == QrStyle.IMAGE_FILL -> 1.0f
            design.style != QrStyle.BASIC -> 1.0f
            design.explicitQuietZone != null && design.explicitQuietZone > 0 -> minOf(4.0f, design.explicitQuietZone.toFloat())
            else -> 4.0f
        }

        // 1. Quiet Zone Check:
        // In strict mode, required margin must actually be met on all 4 sides without escape hatches (Audit C-02 / C-05).
        // In fast preview mode, intentional custom margins can be previewed if decodable.
        val quietZoneOk = if (isStrict) {
            minMargin >= (minRequiredMargin - 0.01f)
        } else {
            minMargin >= (minRequiredMargin - 0.01f) ||
                (design.explicitQuietZone != null && design.explicitQuietZone >= 0) ||
                design.directionalQuietZone != null ||
                design.backdropStyle.fractionalQuietZone != null
        }
        val quietZoneReport = QuietZoneReport(
            hasFourModuleMargin = minMargin >= 3.99f,
            quietZoneModules = minMargin.toInt(),
            left = geometry.quietZoneLeftFloat,
            top = geometry.quietZoneTopFloat,
            right = geometry.quietZoneRightFloat,
            bottom = geometry.quietZoneBottomFloat,
            minMargin = minMargin,
            isCustomMargin = design.explicitQuietZone != null ||
                design.directionalQuietZone != null ||
                design.backdropStyle.fractionalQuietZone != null
        )

        // 2. Contrast Distribution Analysis using shape/scale-aware FootprintSampler and WCAG linearized luminance (Audit C-03 / C-04)
        val is25D = design.style == QrStyle.D25
        val contrastReport = analyzeContrast(bitmap, geometry, matrix, design, is25D = is25D)

        // 3. Finder & Separator Integrity Check
        val isResample = design.style == QrStyle.IMAGE_RESAMPLE
        val finderReport = verifyFinderIntegrity(bitmap, geometry, matrix, design, isResample = isResample, is25D = is25D)

        // 4. Logo Occlusion & Hard Function Protection
        val logoReport = analyzeLogoOcclusion(geometry, matrix, design)

        // 5. Decode Validation (Primary: WeChatQRCode + scanner recovery retries -> Fallback: Google ML Kit QR + retries)
        val decodeStart = System.currentTimeMillis()
        var decodeResult = DecodeResult(success = false, error = "WeChatQRCode and ML Kit found no decodable QR")

        val injected = primaryDecoder
        if (injected != null) {
            decodeResult = try {
                injected.decode(bitmap)
            } catch (t: Throwable) {
                DecodeResult(success = false, error = t.message, decoderId = injected.id)
            }
        }

        // Primary Engine: WeChatQRCode with multi-stage retry pipeline (original -> 512px smooth -> quiet-zone pad upscale -> CLAHE+adaptive -> gaussian bridge -> perspective -> invert)
        if (!decodeResult.success || decodeResult.text != expectedContent) {
            if (com.veilframe.app.cv.core.CvRuntime.isNativeAvailable && wechatDecoder.isAvailable) {
                try {
                    val recovery = QrRecoveryEngine.recoverWithWeChat(bitmap, expected = expectedContent)
                    val hit = recovery.detection
                    if (hit != null && hit.rawValue == expectedContent) {
                        decodeResult = DecodeResult(
                            success = true,
                            text = hit.rawValue,
                            latencyMs = System.currentTimeMillis() - decodeStart,
                            decoderId = com.veilframe.app.qr.decoder.WeChatQrDecoder.ID
                        )
                    } else {
                        decodeResult = DecodeResult(
                            success = false,
                            latencyMs = System.currentTimeMillis() - decodeStart,
                            error = "WeChatQRCode (${recovery.stageReached.label}) found no matching QR",
                            decoderId = com.veilframe.app.qr.decoder.WeChatQrDecoder.ID
                        )
                    }
                } catch (t: Throwable) {
                    decodeResult = DecodeResult(
                        success = false,
                        latencyMs = System.currentTimeMillis() - decodeStart,
                        error = t.message ?: "WeChatQRCode verification failed",
                        decoderId = com.veilframe.app.qr.decoder.WeChatQrDecoder.ID
                    )
                }
            }
        }

        // Fallback Engine: Google ML Kit QR (with enableAllPotentialBarcodes, ROI crops, resolution retries, padded contrast, invert)
        var mlKitRuntimeUnavailable = false
        if (!decodeResult.success || decodeResult.text != expectedContent) {
            val mlPass = try {
                mlKitDecoder.decodeWithRetries(bitmap, expectedContent = expectedContent)
            } catch (t: Throwable) {
                com.veilframe.app.qr.decoder.MlKitQrDecoder.DetectionPassResult(
                    decodeResult = DecodeResult(
                        success = false,
                        latencyMs = System.currentTimeMillis() - decodeStart,
                        error = t.message ?: "ML Kit error",
                        decoderId = mlKitDecoder.id
                    ),
                    runtimeUnavailable = t is LinkageError
                )
            }
            mlKitRuntimeUnavailable = mlPass.runtimeUnavailable
            if (mlPass.decodeResult.success && mlPass.decodeResult.text == expectedContent) {
                decodeResult = mlPass.decodeResult
            } else if (!wechatDecoder.isAvailable || (!mlPass.runtimeUnavailable && decodeResult.error.isNullOrBlank())) {
                decodeResult = mlPass.decodeResult
            }
        }

        // Headless host-JVM test shim ONLY when running under Robolectric (where neither native Android OpenCV WeChatQRCode nor Play Services MLKit exists).
        // NEVER runs on real Android devices; real Android strictly uses WeChatQRCode -> ML Kit only.
        if ((!decodeResult.success || decodeResult.text != expectedContent) &&
            injected == null &&
            !wechatDecoder.isAvailable &&
            mlKitRuntimeUnavailable &&
            isRobolectricJvmHost() &&
            design.style != QrStyle.D25
        ) {
            try {
                val shimRes = zxingHostTestShim.decode(bitmap)
                if (shimRes.success && shimRes.text == expectedContent) {
                    decodeResult = shimRes
                } else if (bitmap.width > 512 || bitmap.height > 512) {
                    val downscaled = try { bitmap.scale(512, 512) } catch (_: Throwable) { null }
                    if (downscaled != null) {
                        try {
                            val scaledRes = zxingHostTestShim.decode(downscaled)
                            if (scaledRes.success && scaledRes.text == expectedContent) {
                                decodeResult = scaledRes
                            }
                        } finally {
                            if (downscaled !== bitmap && !downscaled.isRecycled) downscaled.recycle()
                        }
                    }
                }
            } catch (_: Throwable) {}
        }

        val decodeMatches = decodeResult.success && decodeResult.text == expectedContent

        // Compile warnings & repair suggestions
        val warnings = mutableListOf<String>()
        val suggestions = mutableListOf<RepairReason>()

        if (design.style != QrStyle.BASIC && design.style != QrStyle.D25 ||
            design.basicProfile == BasicGeometryProfile.EF_PARITY
        ) {
            if (minMargin < 0.99f) {
                warnings.add("Quiet zone ($minMargin modules) is less than the required 1 module margin for artistic/parity QR.")
                suggestions.add(RepairReason.RESTORE_QUIET_ZONE)
            }
        } else if (design.style != QrStyle.D25) {
            if (!quietZoneReport.hasFourModuleMargin) {
                warnings.add("Quiet zone ($minMargin modules) is less than the standard 4 modules margin.")
                suggestions.add(RepairReason.RESTORE_QUIET_ZONE)
            }
        }

        if (!contrastReport.isContrastAdequate) {
            warnings.add("Low luminance separation (${String.format(Locale.US, "%.2f", contrastReport.separation)}); modules may blend into background.")
            if (!decodeMatches) {
                suggestions.add(RepairReason.INCREASE_CONTRAST)
            }
        }

        if (!finderReport.findersIntact || !finderReport.separatorsClear) {
            warnings.add("Finder patterns or separators may be distorted by artistic styling.")
            if (!decodeMatches) {
                suggestions.add(RepairReason.RESTORE_FINDER_GEOMETRY)
            }
        }

        if (logoReport.hasProtectedOverlap) {
            warnings.add("Logo overlaps critical protected function patterns (finders/timing).")
            suggestions.add(RepairReason.REDUCE_LOGO_SIZE)
        } else if (!logoReport.isWithinErrorCorrectionCapacity) {
            warnings.add("Logo occludes ${String.format(Locale.US, "%.1f", logoReport.affectedDataFraction * 100)}% of data modules, exceeding error correction recovery capacity.")
            suggestions.add(RepairReason.ELEVATE_ERROR_CORRECTION)
            suggestions.add(RepairReason.REDUCE_LOGO_SIZE)
        }

        if (!decodeMatches) {
            val engineLabel = if (wechatDecoder.isAvailable) "WeChatQR / ML Kit" else decodeResult.decoderId.ifEmpty { "Barcode decoder" }
            warnings.add("$engineLabel failed to decode rendered QR code.")
            if (!suggestions.contains(RepairReason.ELEVATE_ERROR_CORRECTION)) {
                suggestions.add(RepairReason.ELEVATE_ERROR_CORRECTION)
            }
            if (!suggestions.contains(RepairReason.INCREASE_MODULE_SCALE)) {
                suggestions.add(RepairReason.INCREASE_MODULE_SCALE)
            }
            if (!suggestions.contains(RepairReason.REDUCE_DEFORMATION)) {
                suggestions.add(RepairReason.REDUCE_DEFORMATION)
            }
        }

        val tier = if (isStrict) ValidationTier.STRICT_COMPLIANCE else ValidationTier.FAST_PREVIEW
        // Zero D25 false positives: D25 MUST genuinely decode via WeChatQR / ML Kit just like every other style.
        val isScanReady = if (decodeMatches) {
            val logoOk = !logoReport.hasProtectedOverlap && logoReport.isWithinErrorCorrectionCapacity
            if (isStrict) {
                val isBasic = design.style == QrStyle.BASIC
                // Keep BASIC strictly gated. For artistic styles where the real WeChatQR/ML Kit
                // decoder ALREADY verified the exact payload from the encoded artifact, avoid
                // false rejections from photo-backed separators or colored/transparent modules.
                val strictContrastOk = contrastReport.isContrastAdequate ||
                    (!isBasic && kotlin.math.abs(contrastReport.meanLightLuminance - contrastReport.meanDarkLuminance) >= 0.18f)
                val strictFinderOk = finderReport.separatorsClear || !isBasic
                logoOk && quietZoneOk && strictContrastOk && strictFinderOk
            } else {
                logoOk
            }
        } else {
            false
        }

        return ScanabilityReport(
            isScanReady = isScanReady,
            quietZone = quietZoneReport,
            contrast = contrastReport,
            finders = finderReport,
            logo = logoReport,
            decodeResult = decodeResult,
            errorCorrection = matrix.ecLevel,
            warnings = warnings,
            repairSuggestions = suggestions.distinct(),
            tier = tier
        )
    }

    private fun analyzeContrast(
        bitmap: Bitmap,
        geometry: QrGeometry,
        matrix: QrMatrix,
        design: QrDesign,
        is25D: Boolean = false
    ): ContrastReport {
        val darkLuminances = mutableListOf<Float>()
        val lightLuminances = mutableListOf<Float>()

        val step = maxOf(1, matrix.size / 20) // Sample grid

        // Use shape/scale-aware footprint offsets matching FootprintSampler (Audit C-04)
        val dataScale = when {
            design.style == QrStyle.IMAGE || design.style == QrStyle.IMAGE_FILL -> design.imageDataScale ?: design.moduleStyle.scale
            else -> design.moduleStyle.scale
        }.coerceIn(0.1f, 1.0f)
        val dataShape = design.moduleStyle.shape
        val useCenterOnly = is25D ||
            (design.style != QrStyle.BASIC && design.style != QrStyle.BUBBLE)
        val sampleOffsets = when {
            design.style == QrStyle.BUBBLE -> listOf(
                Pair(0f, 0f),
                Pair(0.32f * geometry.moduleSize, 0f),
                Pair(-0.32f * geometry.moduleSize, 0f),
                Pair(0f, 0.32f * geometry.moduleSize),
                Pair(0f, -0.32f * geometry.moduleSize)
            )
            useCenterOnly -> listOf(Pair(0f, 0f))
            else -> {
                val normalizedOffsets = FootprintSampler.generateFootprintOffsets(dataScale, dataShape)
                normalizedOffsets.map { (du, dv) ->
                    Pair(du * geometry.moduleSize, dv * geometry.moduleSize)
                }
            }
        }

        val logoRect = if (!is25D) {
            design.logo?.let { logo ->
                if (logo.bitmap != null && logo.scaleFraction > 0.001f) {
                    geometry.computeLogoRect(logo.scaleFraction)
                } else null
            }
        } else null
        val d25Logo = design.logo
        val d25LogoRadiusModules = if (is25D && d25Logo?.bitmap != null && d25Logo.scaleFraction > 0.001f) {
            matrix.size * d25Logo.scaleFraction * 0.55f
        } else 0f
        val d25CenterModule = matrix.size / 2f

        val d25Proj = if (is25D) {
            D25Geometry.computeProjection(
                n = matrix.size,
                outputWidth = geometry.outputWidthFloat,
                outputHeight = geometry.outputHeightFloat,
                quietZoneLeft = geometry.quietZoneLeftFloat,
                quietZoneTop = geometry.quietZoneTopFloat,
                quietZoneRight = geometry.quietZoneRightFloat,
                quietZoneBottom = geometry.quietZoneBottomFloat,
                angleDegrees = design.depthStyle.angleDegrees
            )
        } else null

        val rawBgColor = design.backdropStyle.color ?: design.palette.background
        val rawFgColor = when (design.style) {
            QrStyle.IMAGE -> design.dataColorDark
            QrStyle.BUBBLE -> design.clusterStyle.dataColor
            QrStyle.IMAGE_RESAMPLE -> design.dataColorDark
            QrStyle.DSJ -> design.veilDsjStyle.horizontalLineColor
            QrStyle.RANDOM_RECTANGLE -> design.randomRectColor
            QrStyle.FUNCTION -> design.veilFunctionStyle.dataColor
            else -> design.palette.foreground
        }
        val rawLightColor = when (design.style) {
            QrStyle.IMAGE -> design.dataColorLight
            else -> rawBgColor
        }
        val bgIsTranslucent = Color.alpha(rawLightColor) < 128 || Color.alpha(rawBgColor) < 128
        val hasPhotoBacking = design.style == QrStyle.IMAGE ||
            design.style == QrStyle.IMAGE_FILL ||
            design.style == QrStyle.IMAGE_RESAMPLE ||
            design.backgroundImage != null
        val intendedBgLum = effectiveDisplayedLuminance(rawLightColor)
        val intendedFgLum = effectiveDisplayedLuminance(rawFgColor)
        val expectInvertedHint = !bgIsTranslucent && !hasPhotoBacking && (intendedFgLum > intendedBgLum + 0.05f)

        for (row in 0 until matrix.size step step) {
            for (col in 0 until matrix.size step step) {
                val (cx, cy) = if (d25Proj != null) {
                    val u = col + 0.5f
                    val v = row + 0.5f
                    Pair(d25Proj.screenX(u, v), d25Proj.screenY(u, v, 0f))
                } else {
                    geometry.moduleCenter(col, row)
                }
                if (logoRect != null && cx in logoRect.left..logoRect.right && cy in logoRect.top..logoRect.bottom) {
                    continue
                }
                if (d25LogoRadiusModules > 0f &&
                    kotlin.math.abs(col + 0.5f - d25CenterModule) <= d25LogoRadiusModules &&
                    kotlin.math.abs(row + 0.5f - d25CenterModule) <= d25LogoRadiusModules
                ) {
                    continue
                }
                val isDark = matrix.isDark(col, row)
                if (design.style == QrStyle.BUBBLE) {
                    if (isDark) {
                        // Bubble outlines often have white centers (`dataCenterColor`); measure the stroked bubble ring itself.
                        var bestLum = Float.NaN
                        var bestDist = -1f
                        for ((ox, oy) in sampleOffsets) {
                            val px = (cx + ox).toInt().coerceIn(0, bitmap.width - 1)
                            val py = (cy + oy).toInt().coerceIn(0, bitmap.height - 1)
                            val lum = compositeOverWhiteLuminance(bitmap[px, py])
                            val dist = kotlin.math.abs(lum - intendedBgLum)
                            if (dist > bestDist) {
                                bestDist = dist
                                bestLum = lum
                            }
                        }
                        if (!bestLum.isNaN()) darkLuminances.add(bestLum)
                    } else {
                        val px = cx.toInt().coerceIn(0, bitmap.width - 1)
                        val py = cy.toInt().coerceIn(0, bitmap.height - 1)
                        lightLuminances.add(compositeOverWhiteLuminance(bitmap[px, py]))
                    }
                } else {
                    for ((ox, oy) in sampleOffsets) {
                        val px = (cx + ox).toInt().coerceIn(0, bitmap.width - 1)
                        val py = (cy + oy).toInt().coerceIn(0, bitmap.height - 1)
                        val pixel = bitmap[px, py]

                        // Relative luminance following W3C WCAG 2.1 linearized sRGB standard (Audit C-03)
                        val lum = compositeOverWhiteLuminance(pixel)

                        if (isDark) {
                            darkLuminances.add(lum)
                        } else {
                            lightLuminances.add(lum)
                        }
                    }
                }
            }
        }

        if (darkLuminances.isEmpty() || lightLuminances.isEmpty()) {
            return ContrastReport(0f, 0f, 1f, 1f, 1f, isContrastAdequate = true)
        }

        darkLuminances.sort()
        lightLuminances.sort()

        val meanDark = darkLuminances.average().toFloat()
        val p90Dark = darkLuminances[(darkLuminances.size * 0.90).toInt().coerceIn(0, darkLuminances.lastIndex)]
        val p75Dark = darkLuminances[(darkLuminances.size * 0.75).toInt().coerceIn(0, darkLuminances.lastIndex)]
        val p10Dark = darkLuminances[(darkLuminances.size * 0.10).toInt().coerceIn(0, darkLuminances.lastIndex)]
        val p25Dark = darkLuminances[(darkLuminances.size * 0.25).toInt().coerceIn(0, darkLuminances.lastIndex)]

        val meanLight = lightLuminances.average().toFloat()
        val p10Light = lightLuminances[(lightLuminances.size * 0.10).toInt().coerceIn(0, lightLuminances.lastIndex)]
        val p25Light = lightLuminances[(lightLuminances.size * 0.25).toInt().coerceIn(0, lightLuminances.lastIndex)]
        val p75Light = lightLuminances[(lightLuminances.size * 0.75).toInt().coerceIn(0, lightLuminances.lastIndex)]
        val p90Light = lightLuminances[(lightLuminances.size * 0.90).toInt().coerceIn(0, lightLuminances.lastIndex)]

        val minSeparation = if (is25D) 0.22f else 0.25f
        // For photo-backed or transparent designs, determine polarity from the actual rendered
        // luminance distribution instead of assuming palette.background (transparent reads as #000000).
        val expectInverted = if (bgIsTranslucent || hasPhotoBacking) {
            meanDark > meanLight + 0.02f
        } else {
            expectInvertedHint
        }
        val (separation, polarityOk) = if (expectInverted) {
            val rawInv = p10Dark - p90Light
            val robustInv = minOf(p25Dark - p75Light, meanDark - meanLight)
            val sep = if (design.style == QrStyle.BASIC) rawInv else maxOf(rawInv, robustInv)
            Pair(sep, meanDark > meanLight)
        } else {
            val rawSep = p10Light - p90Dark
            val robustSep = minOf(p25Light - p75Dark, meanLight - meanDark)
            val sep = if (design.style == QrStyle.BASIC) rawSep else maxOf(rawSep, robustSep)
            Pair(sep, meanDark < meanLight)
        }
        val isAdequate = separation >= minSeparation && polarityOk

        return ContrastReport(
            meanDarkLuminance = meanDark,
            p90DarkLuminance = p90Dark,
            meanLightLuminance = meanLight,
            p10LightLuminance = p10Light,
            separation = separation,
            isContrastAdequate = isAdequate
        )
    }

    private fun compositeOverWhiteLuminance(pixel: Int): Float {
        val a = Color.alpha(pixel)
        if (a >= 255) return ImageColorAnalyzer.relativeLuminance(pixel)
        val alpha = a / 255f
        val r = (Color.red(pixel) * alpha + 255f * (1f - alpha)).toInt().coerceIn(0, 255)
        val g = (Color.green(pixel) * alpha + 255f * (1f - alpha)).toInt().coerceIn(0, 255)
        val b = (Color.blue(pixel) * alpha + 255f * (1f - alpha)).toInt().coerceIn(0, 255)
        return ImageColorAnalyzer.relativeLuminance(r, g, b)
    }

    private fun effectiveDisplayedLuminance(color: Int): Float =
        if (Color.alpha(color) < 128) 1.0f else compositeOverWhiteLuminance(color)

    private fun getModuleLuminance(
        bitmap: Bitmap,
        geometry: QrGeometry,
        col: Int,
        row: Int,
        d25Proj: D25Geometry.Projection? = null
    ): Float {
        val (cx, cy) = if (d25Proj != null) {
            val u = col + 0.5f
            val v = row + 0.5f
            Pair(d25Proj.screenX(u, v), d25Proj.screenY(u, v, 0f))
        } else {
            geometry.moduleCenter(col, row)
        }
        val px = cx.toInt().coerceIn(0, bitmap.width - 1)
        val py = cy.toInt().coerceIn(0, bitmap.height - 1)
        return compositeOverWhiteLuminance(bitmap[px, py])
    }

    private fun verifyFinderIntegrity(
        bitmap: Bitmap,
        geometry: QrGeometry,
        matrix: QrMatrix,
        design: QrDesign,
        isResample: Boolean = false,
        is25D: Boolean = false
    ): FinderIntegrityReport {
        val n = matrix.size
        val d25Proj = if (is25D) {
            D25Geometry.computeProjection(
                n = n,
                outputWidth = geometry.outputWidthFloat,
                outputHeight = geometry.outputHeightFloat,
                quietZoneLeft = geometry.quietZoneLeftFloat,
                quietZoneTop = geometry.quietZoneTopFloat,
                quietZoneRight = geometry.quietZoneRightFloat,
                quietZoneBottom = geometry.quietZoneBottomFloat,
                angleDegrees = design.depthStyle.angleDegrees
            )
        } else null
        val finderCenters = listOf(
            Pair(3, 3),
            Pair(3, n - 4),
            Pair(n - 4, 3)
        )

        var allIntact = true
        var separatorsClear = true

        for ((fcCol, fcRow) in finderCenters) {
            val coreLum = getModuleLuminance(bitmap, geometry, fcCol, fcRow, d25Proj = d25Proj)

            // In artistic resample QR, finders have a hollow transparent inner ring
            // and continuous background behind separators. For D25 we ALSO check that extruded walls haven't
            // swallowed the finder light ring!
            if (!isResample) {
                val lightRingLums = listOf(
                    getModuleLuminance(bitmap, geometry, (fcCol + 2).coerceIn(0, n - 1), fcRow, d25Proj = d25Proj),
                    getModuleLuminance(bitmap, geometry, (fcCol - 2).coerceIn(0, n - 1), fcRow, d25Proj = d25Proj),
                    getModuleLuminance(bitmap, geometry, fcCol, (fcRow + 2).coerceIn(0, n - 1), d25Proj = d25Proj),
                    getModuleLuminance(bitmap, geometry, fcCol, (fcRow - 2).coerceIn(0, n - 1), d25Proj = d25Proj)
                )
                val avgLightRing = lightRingLums.average().toFloat()

                val outerRingLums = listOf(
                    getModuleLuminance(bitmap, geometry, (fcCol + 3).coerceIn(0, n - 1), fcRow, d25Proj = d25Proj),
                    getModuleLuminance(bitmap, geometry, (fcCol - 3).coerceIn(0, n - 1), fcRow, d25Proj = d25Proj),
                    getModuleLuminance(bitmap, geometry, fcCol, (fcRow + 3).coerceIn(0, n - 1), d25Proj = d25Proj),
                    getModuleLuminance(bitmap, geometry, fcCol, (fcRow - 3).coerceIn(0, n - 1), d25Proj = d25Proj)
                )
                val avgOuterRing = outerRingLums.average().toFloat()

                // Contrast-relative ring check supports both normal (dark-on-light, including bright
                // colored finders such as green/cyan on white) AND inverted (light-on-dark) polarity.
                val normalOk = (avgLightRing - coreLum) >= 0.16f && (avgLightRing - avgOuterRing) >= 0.16f
                val invertedOk = (coreLum - avgLightRing) >= 0.16f && (avgOuterRing - avgLightRing) >= 0.16f
                if (!normalOk && !invertedOk) {
                    allIntact = false
                    break
                }

                // Structural check against function pattern mask (Audit C-08)
                if (matrix.functionMask[fcCol, fcRow] != FunctionPatternType.FINDER_CORE) {
                    allIntact = false
                    break
                }
            }
        }

        // Check top-left separator modules (for non-resample styles including D25 so dark walls don't bridge separators)
        if (!isResample) {
            val tlCoreLum = getModuleLuminance(bitmap, geometry, 3, 3, d25Proj = d25Proj)
            val tlRingLum = getModuleLuminance(bitmap, geometry, 5, 3, d25Proj = d25Proj)
            val invertedFinder = tlCoreLum > tlRingLum + 0.12f
            var separatorObstructedCount = 0
            var totalSeparatorSamples = 0
            for (r in 0..7) {
                if (7 < n && r < n) {
                    totalSeparatorSamples++
                    val lum = getModuleLuminance(bitmap, geometry, 7, r, d25Proj = d25Proj)
                    if (if (invertedFinder) lum > 0.60f else lum < 0.40f) separatorObstructedCount++
                }
            }
            for (c in 0..7) {
                if (c < n && 7 < n) {
                    totalSeparatorSamples++
                    val lum = getModuleLuminance(bitmap, geometry, c, 7, d25Proj = d25Proj)
                    if (if (invertedFinder) lum > 0.60f else lum < 0.40f) separatorObstructedCount++
                }
            }
            if (totalSeparatorSamples > 0 && separatorObstructedCount.toFloat() / totalSeparatorSamples > 0.35f) {
                separatorsClear = false
            }
        }

        return FinderIntegrityReport(
            findersIntact = allIntact,
            separatorsClear = separatorsClear
        )
    }

    private fun analyzeLogoOcclusion(
        geometry: QrGeometry,
        matrix: QrMatrix,
        design: QrDesign
    ): LogoOcclusionReport {
        val logo = design.logo
        if (logo == null || logo.bitmap == null || logo.scaleFraction <= 0.001f) {
            return LogoOcclusionReport(
                hasProtectedOverlap = false,
                affectedDataModules = 0,
                affectedDataFraction = 0f,
                isWithinErrorCorrectionCapacity = true
            )
        }

        val logoRect = geometry.computeLogoRect(logo.scaleFraction)
        val (cols, rows) = geometry.mapPixelRectToModules(logoRect)

        var protectedOverlap = false
        var totalDataModules = 0
        var coveredDataModules = 0

        for (r in 0 until matrix.size) {
            for (c in 0 until matrix.size) {
                val isProtected = matrix.functionMask.isProtected(c, r)
                val inLogo = c in cols && r in rows

                if (inLogo && isProtected) {
                    protectedOverlap = true
                }

                if (!isProtected) {
                    totalDataModules++
                    if (inLogo) {
                        coveredDataModules++
                    }
                }
            }
        }

        val coveredFraction = if (totalDataModules > 0) {
            coveredDataModules.toFloat() / totalDataModules
        } else 0f

        // Maximum allowed data loss per Error Correction specification:
        // L: ~7%, M: ~15%, Q: ~25%, H: ~30%
        val maxAllowed = when (matrix.ecLevel) {
            ErrorCorrectionLevel.L -> 0.05f
            ErrorCorrectionLevel.M -> 0.12f
            ErrorCorrectionLevel.Q -> 0.20f
            ErrorCorrectionLevel.H -> 0.25f
        }

        return LogoOcclusionReport(
            hasProtectedOverlap = protectedOverlap,
            affectedDataModules = coveredDataModules,
            affectedDataFraction = coveredFraction,
            isWithinErrorCorrectionCapacity = coveredFraction <= maxAllowed && !protectedOverlap
        )
    }
}
