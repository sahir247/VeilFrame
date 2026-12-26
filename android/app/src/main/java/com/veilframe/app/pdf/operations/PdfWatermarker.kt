package com.veilframe.app.pdf.operations

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import androidx.core.graphics.withTranslation
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import com.veilframe.app.pdf.PdfFileExport
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.util.Matrix
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Watermark layout patterns for anti-tampering protection.
 */
enum class WatermarkFillPattern(val displayName: String) {
    SINGLE_CENTER("Centered Only"),
    FILL_HORIZONTAL("Horizontal Lines"),
    FILL_VERTICAL("Vertical Columns"),
    FILL_DIAGONAL_LTR("Diagonal (Bottom-Left to Top-Right ↗)"),
    FILL_DIAGONAL_RTL("Diagonal (Top-Left to Bottom-Right ↘)"),
    FILL_CROSS_HATCH("Tamper-Proof Cross-Hatch Security Mesh ✕")
}

/**
 * Watermark type - text or image.
 */
sealed class WatermarkType {
    data class Text(
        val content: String,
        val fontSize: Float = 36f,
        val rotation: Float = 45f,
        val colorHex: Int = Color.DKGRAY
    ) : WatermarkType()

    data class Image(
        val imageUri: Uri,
        val width: Float = 200f,
        val height: Float = 200f,
        val rotation: Float = 0f
    ) : WatermarkType()
}

/**
 * Configuration for watermark appearance.
 */
data class WatermarkConfig(
    val type: WatermarkType,
    val pattern: WatermarkFillPattern = WatermarkFillPattern.FILL_DIAGONAL_LTR,
    val opacity: Float = 0.25f, // 0.05 to 1.0
    val applyToAllPages: Boolean = true,
    val specificPages: List<Int> = emptyList() // 0-indexed
)

/**
 * Result of watermark operation.
 */
data class WatermarkResult(
    val success: Boolean,
    val pagesProcessed: Int,
    val errorMessage: String? = null
)

/**
 * PDF Watermarker with real-time live preview rendering and full-page anti-tamper fill patterns.
 */
class PdfWatermarker {

    /**
     * Renders a real-time live preview of the watermark over an existing page bitmap on Android Canvas.
     */
    fun renderLivePreview(
        baseBitmap: Bitmap,
        config: WatermarkConfig
    ): Bitmap {
        val result = baseBitmap.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(result)
        val width = result.width.toFloat()
        val height = result.height.toFloat()

        when (val type = config.type) {
            is WatermarkType.Text -> {
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = type.colorHex
                    alpha = (config.opacity.coerceIn(0.02f, 1.0f) * 255).toInt()
                    textSize = type.fontSize * (width / 595f) // scale with preview dimensions
                    style = Paint.Style.FILL
                    textAlign = Paint.Align.CENTER
                }
                drawTextPattern(canvas, width, height, type.content, paint, config.pattern, type.rotation)
            }
            is WatermarkType.Image -> {
                // Image preview handled by scaling
            }
        }
        return result
    }

    private fun drawTextPattern(
        canvas: Canvas,
        width: Float,
        height: Float,
        text: String,
        paint: Paint,
        pattern: WatermarkFillPattern,
        customAngle: Float
    ) {
        val bounds = Rect()
        paint.getTextBounds(text, 0, text.length, bounds)
        val textWidth = bounds.width().toFloat()
        val textHeight = bounds.height().toFloat()

        when (pattern) {
            WatermarkFillPattern.SINGLE_CENTER -> {
                canvas.withTranslation(width / 2f, height / 2f) {
                    // Negate angle to match PDF Y-up CCW rotation on Y-down Android Canvas.
                    rotate(-customAngle)
                    drawText(text, 0f, textHeight / 2f, paint)
                }
            }
            WatermarkFillPattern.FILL_HORIZONTAL -> {
                val stepY = textHeight * 4.5f
                var y = stepY
                while (y < height) {
                    var x = textWidth
                    while (x < width + textWidth) {
                        canvas.drawText(text, x, y, paint)
                        x += textWidth * 1.8f
                    }
                    y += stepY
                }
            }
            WatermarkFillPattern.FILL_VERTICAL -> {
                val stepX = textWidth * 1.8f
                var x = stepX / 2f
                while (x < width) {
                    canvas.withTranslation(x, 0f) {
                        rotate(-90f)
                        var y = textHeight * 2f
                        while (y < height + textWidth) {
                            drawText(text, y, 0f, paint)
                            y += textHeight * 5f
                        }
                    }
                    x += stepX
                }
            }
            WatermarkFillPattern.FILL_DIAGONAL_LTR -> {
                val deg = resolveDiagonalAngle(pattern, customAngle)
                drawDiagonalGrid(canvas, width, height, text, paint, -deg, textWidth, textHeight)
            }
            WatermarkFillPattern.FILL_DIAGONAL_RTL -> {
                val deg = resolveDiagonalAngle(pattern, customAngle)
                drawDiagonalGrid(canvas, width, height, text, paint, -deg, textWidth, textHeight)
            }
            WatermarkFillPattern.FILL_CROSS_HATCH -> {
                val mag = resolveCrossHatchMagnitude(customAngle)
                drawDiagonalGrid(canvas, width, height, text, paint, -mag, textWidth, textHeight)
                drawDiagonalGrid(canvas, width, height, text, paint, mag, textWidth, textHeight)
            }
        }
    }

    private fun drawDiagonalGrid(
        canvas: Canvas,
        width: Float,
        height: Float,
        text: String,
        paint: Paint,
        angle: Float,
        textWidth: Float,
        textHeight: Float
    ) {
        val cx = width / 2f
        val cy = height / 2f
        val diag = kotlin.math.hypot(width.toDouble(), height.toDouble()).toFloat() * 0.65f
        val stepX = (textWidth * 1.55f).coerceAtLeast(textHeight * 4f).coerceAtLeast(80f)
        val stepY = (textHeight * 4.8f).coerceAtLeast(56f)

        canvas.withTranslation(cx, cy) {
            rotate(angle)
            var row = 0
            var y = -diag
            while (y <= diag) {
                val rowOffset = if (row % 2 == 1) stepX / 2f else 0f
                var x = -diag + rowOffset
                while (x <= diag) {
                    drawText(text, x, y, paint)
                    x += stepX
                }
                row++
                y += stepY
            }
        }
    }

    /**
     * Writes watermark to PDF using PDFBox.
     */
    suspend fun addWatermark(
        context: Context,
        inputUri: Uri,
        outputUri: Uri,
        config: WatermarkConfig,
        progressCallback: (Int) -> Unit = {}
    ): WatermarkResult = withContext(Dispatchers.IO) {
        var document: PDDocument? = null
        try {
            kotlin.coroutines.coroutineContext.ensureActive()
            val cfgType = config.type
            if (cfgType is WatermarkType.Text) {
                if (cfgType.content.isBlank()) {
                    return@withContext WatermarkResult(false, 0, "Watermark text cannot be empty")
                }
                if (!cfgType.fontSize.isFinite() || cfgType.fontSize <= 0f) {
                    return@withContext WatermarkResult(false, 0, "Watermark font size must be positive")
                }
            }
            if (cfgType is WatermarkType.Image) {
                return@withContext WatermarkResult(false, 0, "Image watermarks are not yet supported in PDF export")
            }
            progressCallback(0)
            document = context.contentResolver.openInputStream(inputUri)?.use { inputStream ->
                PDDocument.load(inputStream, MemoryUsageSetting.setupTempFileOnly())
            } ?: return@withContext WatermarkResult(false, 0, "Cannot open source PDF")

            val totalPages = document.numberOfPages
            if (totalPages == 0) {
                return@withContext WatermarkResult(false, 0, "PDF has no pages")
            }
            requirePdfRewriteAllowed(document)

            val pagesToProcess = if (config.applyToAllPages) {
                (0 until totalPages).toList()
            } else {
                config.specificPages.filter { it in 0 until totalPages }
            }
            if (pagesToProcess.isEmpty()) {
                return@withContext WatermarkResult(false, 0, "No valid pages selected for watermarking")
            }

            pagesToProcess.forEachIndexed { index, pageIndex ->
                kotlin.coroutines.coroutineContext.ensureActive()
                val page = document.getPage(pageIndex)
                applyWatermarkToPage(document, page, config)
                progressCallback(10 + ((index + 1) * 80 / pagesToProcess.size))
            }

            val outStream = PdfFileExport.openTruncatingOutputStream(context.contentResolver, outputUri)
            outStream.use { outputStream ->
                document.save(outputStream)
                outputStream.flush()
            }
            progressCallback(100)

            WatermarkResult(true, pagesToProcess.size)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            WatermarkResult(false, 0, e.message ?: "Failed to apply watermark")
        } finally {
            try { document?.close() } catch (_: Exception) {}
        }
    }

    private fun applyWatermarkToPage(
        document: PDDocument,
        page: PDPage,
        config: WatermarkConfig
    ) {
        val pageRect = page.cropBox ?: page.mediaBox
        val pageWidth = pageRect.width.coerceAtLeast(1f)
        val pageHeight = pageRect.height.coerceAtLeast(1f)

        val contentStream = PDPageContentStream(
            document,
            page,
            PDPageContentStream.AppendMode.APPEND,
            true,
            true
        )

        try {
            val graphicsState = PDExtendedGraphicsState().apply {
                nonStrokingAlphaConstant = config.opacity.coerceIn(0.02f, 1.0f)
                strokingAlphaConstant = config.opacity.coerceIn(0.02f, 1.0f)
            }
            contentStream.setGraphicsStateParameters(graphicsState)

            when (val type = config.type) {
                is WatermarkType.Text -> {
                    val font = PDType1Font.HELVETICA_BOLD
                    val safeText = sanitizeWinAnsiText(type.content)
                    val measuredWidth = try {
                        font.getStringWidth(safeText)
                    } catch (e: IllegalArgumentException) {
                        throw IllegalArgumentException(
                            "Watermark text contains characters not supported by Helvetica font (use Latin characters)."
                        )
                    }
                    contentStream.setFont(font, type.fontSize)
                    contentStream.setNonStrokingColor(
                        Color.red(type.colorHex) / 255f,
                        Color.green(type.colorHex) / 255f,
                        Color.blue(type.colorHex) / 255f,
                    )

                    val textWidth = (measuredWidth / 1000f * type.fontSize).coerceAtLeast(type.fontSize)
                    val textHeight = type.fontSize.coerceAtLeast(8f)
                    val stepX = (textWidth * 1.5f).coerceAtLeast(48f)
                    val stepY = (textHeight * 4f).coerceAtLeast(36f)
                    val vStepY = (textWidth * 1.5f).coerceAtLeast(48f)
                    val vStepX = (textHeight * 4f).coerceAtLeast(36f)

                    when (config.pattern) {
                        WatermarkFillPattern.SINGLE_CENTER -> {
                            val cx = pageRect.lowerLeftX + pageWidth / 2f
                            val cy = pageRect.lowerLeftY + pageHeight / 2f
                            drawCenteredRotatedText(contentStream, safeText, cx, cy, textWidth, textHeight, type.rotation)
                        }
                        WatermarkFillPattern.FILL_HORIZONTAL -> {
                            var y = pageRect.lowerLeftY + textHeight * 3
                            while (y < pageRect.upperRightY) {
                                var x = pageRect.lowerLeftX + 40f
                                while (x < pageRect.upperRightX) {
                                    drawRotatedText(contentStream, safeText, x, y, 0f)
                                    x += stepX
                                }
                                y += stepY
                            }
                        }
                        WatermarkFillPattern.FILL_VERTICAL -> {
                            var x = pageRect.lowerLeftX + textHeight * 3
                            while (x < pageRect.upperRightX) {
                                var y = pageRect.lowerLeftY + 40f
                                while (y < pageRect.upperRightY) {
                                    drawRotatedText(contentStream, safeText, x, y, 90f)
                                    y += vStepY
                                }
                                x += vStepX
                            }
                        }
                        WatermarkFillPattern.FILL_DIAGONAL_LTR -> {
                            val deg = resolveDiagonalAngle(config.pattern, type.rotation)
                            drawPdfDiagonalGrid(contentStream, pageRect, safeText, textWidth, textHeight, deg)
                        }
                        WatermarkFillPattern.FILL_DIAGONAL_RTL -> {
                            val deg = resolveDiagonalAngle(config.pattern, type.rotation)
                            drawPdfDiagonalGrid(contentStream, pageRect, safeText, textWidth, textHeight, deg)
                        }
                        WatermarkFillPattern.FILL_CROSS_HATCH -> {
                            val mag = resolveCrossHatchMagnitude(type.rotation)
                            drawPdfDiagonalGrid(contentStream, pageRect, safeText, textWidth, textHeight, mag)
                            drawPdfDiagonalGrid(contentStream, pageRect, safeText, textWidth, textHeight, -mag)
                        }
                    }
                }
                is WatermarkType.Image -> {
                    throw UnsupportedOperationException("Image watermarks are not yet supported in PDF export")
                }
            }
        } finally {
            contentStream.close()
        }
    }

    private fun drawRotatedText(
        stream: PDPageContentStream,
        text: String,
        x: Float,
        y: Float,
        degrees: Float
    ) {
        stream.beginText()
        val radians = Math.toRadians(degrees.toDouble())
        val matrix = Matrix()
        matrix.translate(x, y)
        matrix.rotate(radians)
        stream.setTextMatrix(matrix)
        stream.showText(text)
        stream.endText()
    }

    private fun drawCenteredRotatedText(
        stream: PDPageContentStream,
        text: String,
        centerX: Float,
        centerY: Float,
        textWidth: Float,
        textHeight: Float,
        degrees: Float,
    ) {
        stream.beginText()
        val radians = Math.toRadians(degrees.toDouble())
        val matrix = Matrix()
        matrix.translate(centerX, centerY)
        matrix.rotate(radians)
        matrix.translate(-textWidth / 2f, -textHeight / 3f)
        stream.setTextMatrix(matrix)
        stream.showText(text)
        stream.endText()
    }

    private fun drawPdfDiagonalGrid(
        stream: PDPageContentStream,
        pageRect: PDRectangle,
        text: String,
        textWidth: Float,
        textHeight: Float,
        angle: Float
    ) {
        val pageWidth = pageRect.width.coerceAtLeast(1f)
        val pageHeight = pageRect.height.coerceAtLeast(1f)
        val cx = pageRect.lowerLeftX + pageWidth / 2f
        val cy = pageRect.lowerLeftY + pageHeight / 2f
        val diag = kotlin.math.hypot(pageWidth.toDouble(), pageHeight.toDouble()).toFloat() * 0.65f
        val stepX = (textWidth * 1.55f).coerceAtLeast(textHeight * 4f).coerceAtLeast(80f)
        val stepY = (textHeight * 4.8f).coerceAtLeast(56f)
        val radians = Math.toRadians(angle.toDouble())

        var row = 0
        var y = -diag
        while (y <= diag) {
            val rowOffset = if (row % 2 == 1) stepX / 2f else 0f
            var x = -diag + rowOffset
            while (x <= diag) {
                stream.beginText()
                val matrix = Matrix()
                matrix.translate(cx, cy)
                matrix.rotate(radians)
                matrix.translate(x - textWidth / 2f, y - textHeight / 3f)
                stream.setTextMatrix(matrix)
                stream.showText(text)
                stream.endText()
                x += stepX
            }
            row++
            y += stepY
        }
    }

    companion object {
        internal fun resolveCrossHatchMagnitude(customAngle: Float): Float {
            val mag = kotlin.math.abs(if (customAngle.isFinite()) customAngle else 45f)
            return if (mag < 1f) 45f else mag.coerceAtMost(89f)
        }

        internal fun resolveDiagonalAngle(pattern: WatermarkFillPattern, customAngle: Float): Float {
            val mag = resolveCrossHatchMagnitude(customAngle)
            return when (pattern) {
                WatermarkFillPattern.FILL_DIAGONAL_LTR -> mag
                WatermarkFillPattern.FILL_DIAGONAL_RTL -> -mag
                else -> customAngle
            }
        }

        internal fun sanitizeWinAnsiText(input: String): String =
            input
                .replace('\u2014', '-')
                .replace('\u2013', '-')
                .replace('\u2018', '\'')
                .replace('\u2019', '\'')
                .replace('\u201C', '"')
                .replace('\u201D', '"')
                .replace("\u2026", "...")
                .replace('\u2022', '*')
    }
}
