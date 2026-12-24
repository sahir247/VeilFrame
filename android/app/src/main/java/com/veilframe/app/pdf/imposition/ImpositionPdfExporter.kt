package com.veilframe.app.pdf.imposition

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import androidx.core.graphics.createBitmap
import androidx.core.graphics.toColorInt
import androidx.core.graphics.withSave

/**
 * Production-grade Imposition PDF Exporter.
 * Executes the complete pipeline: PDF Input -> Imposition Engine Layouts -> PDF Generator.
 * Uses native PdfRenderer / Canvas to draw transformed pages and PDFBox to assemble final vector/raster PDF files.
 */
object ImpositionPdfExporter {

    suspend fun exportImposedPdf(
        context: Context,
        inputUri: Uri,
        sheetLayouts: List<SheetLayout>,
        outputFile: File
    ): File = withContext(Dispatchers.IO) {
        kotlin.coroutines.coroutineContext.ensureActive()
        val contentResolver = context.contentResolver
        val pfd = contentResolver.openFileDescriptor(inputUri, "r")
            ?: throw IllegalArgumentException("Failed to open source PDF descriptor")
        var pdfRenderer: PdfRenderer? = null
        val outDocument = PDDocument(MemoryUsageSetting.setupTempFileOnly())
        val parent = outputFile.parentFile ?: context.cacheDir
        parent.mkdirs()
        val tempOut = File.createTempFile("vf_impose_", ".pdf", parent)

        try {
            pdfRenderer = PdfRenderer(pfd)
            for (sheet in sheetLayouts) {
                kotlin.coroutines.coroutineContext.ensureActive()
                val pdPage = PDPage(PDRectangle(sheet.widthPt, sheet.heightPt))
                outDocument.addPage(pdPage)

                // Bound sheet raster scale to avoid OOM on poster/A3 sheets.
                val rawDpiScale = 3f
                val maxSide = maxOf(sheet.widthPt, sheet.heightPt).coerceAtLeast(1f)
                val dpiScale = minOf(rawDpiScale, 3600f / maxSide).coerceAtLeast(0.75f)
                val bitmapWidth = (sheet.widthPt * dpiScale).toInt().coerceAtLeast(1)
                val bitmapHeight = (sheet.heightPt * dpiScale).toInt().coerceAtLeast(1)

                val sheetBitmap = createBitmap(bitmapWidth, bitmapHeight, Bitmap.Config.ARGB_8888)
                try {
                    val canvas = Canvas(sheetBitmap)
                    canvas.drawColor(android.graphics.Color.WHITE)

                    for (placement in sheet.placements) {
                        kotlin.coroutines.coroutineContext.ensureActive()
                        if (placement.sourcePageIndex < 0 || placement.sourcePageIndex >= pdfRenderer.pageCount) {
                            continue
                        }

                        val sourcePage = pdfRenderer.openPage(placement.sourcePageIndex)
                        var pageBitmap: Bitmap? = null
                        try {
                            val srcWidth = sourcePage.width.coerceAtLeast(1)
                            val srcHeight = sourcePage.height.coerceAtLeast(1)
                            val srcScale = minOf(2f, 2400f / maxOf(srcWidth, srcHeight).toFloat()).coerceAtLeast(0.5f)
                            pageBitmap = createBitmap(
                                (srcWidth * srcScale).toInt().coerceAtLeast(1),
                                (srcHeight * srcScale).toInt().coerceAtLeast(1),
                                Bitmap.Config.ARGB_8888
                            )
                            sourcePage.render(pageBitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)

                            canvas.withSave {
                                val destLeft = placement.xPt * dpiScale
                                val destTop = placement.yPt * dpiScale
                                val destWidth = placement.widthPt * dpiScale
                                val destHeight = placement.heightPt * dpiScale
                                if (placement.rotationDegrees != 0f) {
                                    rotate(placement.rotationDegrees, destLeft + destWidth / 2f, destTop + destHeight / 2f)
                                }
                                val destRect = RectF(destLeft, destTop, destLeft + destWidth, destTop + destHeight)
                                val srcRect = if (placement.cropBox != null) {
                                    val crop = placement.cropBox
                                    val l = (pageBitmap.width * crop.leftPct.coerceIn(0f, 0.99f)).toInt()
                                    val t = (pageBitmap.height * crop.topPct.coerceIn(0f, 0.99f)).toInt()
                                    val r = (pageBitmap.width * (1f - crop.rightPct.coerceIn(0f, 0.99f))).toInt()
                                    val b = (pageBitmap.height * (1f - crop.bottomPct.coerceIn(0f, 0.99f))).toInt()
                                    require(l < r && t < b) { "Invalid imposition cropBox bounds" }
                                    Rect(l, t, r, b)
                                } else {
                                    Rect(0, 0, pageBitmap.width, pageBitmap.height)
                                }
                                drawBitmap(pageBitmap, srcRect, destRect, Paint(Paint.FILTER_BITMAP_FLAG))
                            }
                        } finally {
                            pageBitmap?.let { if (!it.isRecycled) it.recycle() }
                            sourcePage.close()
                        }

                        if (sheet.showPageNumbers) {
                            drawPageNumber(canvas, placement, dpiScale)
                        }
                    }

                    drawPrintMarks(canvas, sheet, dpiScale)
                    val pdImage = LosslessFactory.createFromImage(outDocument, sheetBitmap)
                    PDPageContentStream(outDocument, pdPage).use { cs ->
                        cs.drawImage(pdImage, 0f, 0f, sheet.widthPt, sheet.heightPt)
                    }
                } finally {
                    if (!sheetBitmap.isRecycled) sheetBitmap.recycle()
                }
            }

            FileOutputStream(tempOut).use { fos ->
                outDocument.save(fos)
                fos.flush()
                fos.fd.sync()
            }
            if (!tempOut.renameTo(outputFile)) {
                tempOut.copyTo(outputFile, overwrite = true)
                tempOut.delete()
            }
        } catch (t: Throwable) {
            tempOut.delete()
            throw t
        } finally {
            try { outDocument.close() } catch (_: Exception) {}
            try { pdfRenderer?.close() } catch (_: Exception) {}
            try { pfd.close() } catch (_: Exception) {}
        }

        outputFile
    }

    /**
     * Renders a real-time live preview bitmap of an individual virtual sheet layout.
     * Accurately scales placed pages, applies rotation, draws crop/fold guides, and sheet boundaries.
     */
    suspend fun renderSheetPreview(
        context: Context,
        inputUri: Uri,
        sheet: SheetLayout,
        drawGuides: Boolean,
        maxDimension: Int = 1000
    ): Bitmap? = withContext(Dispatchers.IO) {
        var pfd: ParcelFileDescriptor? = null
        var pdfRenderer: PdfRenderer? = null
        try {
            pfd = context.contentResolver.openFileDescriptor(inputUri, "r") ?: return@withContext null
            pdfRenderer = PdfRenderer(pfd)

            val maxPt = maxOf(sheet.widthPt, sheet.heightPt).coerceAtLeast(1f)
            val previewScale = (maxDimension.toFloat() / maxPt).coerceIn(0.5f, 3.0f)

            val previewWidth = (sheet.widthPt * previewScale).toInt().coerceAtLeast(100)
            val previewHeight = (sheet.heightPt * previewScale).toInt().coerceAtLeast(100)

            val sheetBitmap = createBitmap(previewWidth, previewHeight, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(sheetBitmap)
            canvas.drawColor(android.graphics.Color.WHITE)

            val borderPaint = Paint().apply {
                color = "#CFD8DC".toColorInt()
                strokeWidth = 1f * previewScale
                style = Paint.Style.STROKE
                isAntiAlias = true
            }

            val placeholderPaint = Paint().apply {
                color = "#F5F5F5".toColorInt()
                style = Paint.Style.FILL
            }

            val placeholderTextPaint = Paint().apply {
                color = "#9E9E9E".toColorInt()
                textSize = 10f * previewScale
                textAlign = Paint.Align.CENTER
                isAntiAlias = true
            }

            for (placement in sheet.placements) {
                val destLeft = placement.xPt * previewScale
                val destTop = placement.yPt * previewScale
                val destWidth = placement.widthPt * previewScale
                val destHeight = placement.heightPt * previewScale
                val destRect = RectF(destLeft, destTop, destLeft + destWidth, destTop + destHeight)

                if (placement.sourcePageIndex < 0 || placement.sourcePageIndex >= pdfRenderer.pageCount) {
                    canvas.drawRect(destRect, placeholderPaint)
                    canvas.drawRect(destRect, borderPaint)
                    canvas.drawText(
                        "Blank Pad",
                        destRect.centerX(),
                        destRect.centerY() + (placeholderTextPaint.textSize / 3f),
                        placeholderTextPaint
                    )
                    continue
                }

                val sourcePage = pdfRenderer.openPage(placement.sourcePageIndex)
                try {
                    val srcWidth = sourcePage.width
                    val srcHeight = sourcePage.height

                    val renderScale = (maxOf(destWidth / srcWidth.toFloat(), destHeight / srcHeight.toFloat()) * 1.5f).coerceIn(0.5f, 2.5f)
                    val renderW = (srcWidth * renderScale).toInt().coerceAtLeast(10)
                    val renderH = (srcHeight * renderScale).toInt().coerceAtLeast(10)

                    val pageBitmap = createBitmap(renderW, renderH, Bitmap.Config.ARGB_8888)
                    sourcePage.render(pageBitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)

                    canvas.withSave {
                        if (placement.rotationDegrees != 0f) {
                            val centerX = destLeft + destWidth / 2f
                            val centerY = destTop + destHeight / 2f
                            rotate(placement.rotationDegrees, centerX, centerY)
                        }

                        val srcRect = if (placement.cropBox != null) {
                            val crop = placement.cropBox
                            val l = (pageBitmap.width * crop.leftPct).toInt()
                            val t = (pageBitmap.height * crop.topPct).toInt()
                            val r = (pageBitmap.width * (1f - crop.rightPct)).toInt()
                            val b = (pageBitmap.height * (1f - crop.bottomPct)).toInt()
                            Rect(l, t, r, b)
                        } else {
                            Rect(0, 0, pageBitmap.width, pageBitmap.height)
                        }

                        drawBitmap(pageBitmap, srcRect, destRect, Paint(Paint.FILTER_BITMAP_FLAG))
                        drawRect(destRect, borderPaint)
                    }
                    pageBitmap.recycle()
                } finally {
                    sourcePage.close()
                }

                if (sheet.showPageNumbers) {
                    drawPageNumber(canvas, placement, previewScale)
                }
            }

            if (drawGuides) {
                drawPrintMarks(canvas, sheet, previewScale)
            }

            val sheetBorderPaint = Paint().apply {
                color = "#90A4AE".toColorInt()
                strokeWidth = 1.5f * previewScale
                style = Paint.Style.STROKE
                isAntiAlias = true
            }
            canvas.drawRect(0f, 0f, previewWidth.toFloat(), previewHeight.toFloat(), sheetBorderPaint)

            sheetBitmap
        } catch (e: Exception) {
            null
        } finally {
            try { pdfRenderer?.close() } catch (_: Exception) {}
            try { pfd?.close() } catch (_: Exception) {}
        }
    }

    private fun drawPageNumber(canvas: Canvas, placement: PagePlacement, dpiScale: Float) {
        val numberText = (placement.sourcePageIndex + 1).toString()
        val textSize = 11f * dpiScale
        val pad = 5f * dpiScale

        val textPaint = Paint().apply {
            color = android.graphics.Color.BLACK
            this.textSize = textSize
            textAlign = Paint.Align.RIGHT
            isAntiAlias = true
        }
        val textWidth = textPaint.measureText(numberText)
        val right = (placement.xPt + placement.widthPt) * dpiScale - pad
        val bottom = (placement.yPt + placement.heightPt) * dpiScale - pad

        val pillPaint = Paint().apply {
            color = android.graphics.Color.WHITE
            alpha = 230
            isAntiAlias = true
        }
        val pill = RectF(
            right - textWidth - pad * 1.5f,
            bottom - textSize - pad * 1.5f,
            right + pad * 0.5f,
            bottom + pad * 0.5f
        )
        canvas.drawRoundRect(pill, pad, pad, pillPaint)
        canvas.drawText(numberText, right, bottom, textPaint)
    }

    private fun drawPrintMarks(canvas: Canvas, sheet: SheetLayout, dpiScale: Float) {
        val paint = Paint().apply {
            color = android.graphics.Color.BLACK
            strokeWidth = 1.5f * dpiScale
            style = Paint.Style.STROKE
            isAntiAlias = true
        }

        val markLength = 12f * dpiScale
        val markOffset = 4f * dpiScale

        // Draw Crop Marks around placements if enabled
        if (sheet.showCropMarks) {
            for (p in sheet.placements) {
                val x = p.xPt * dpiScale
                val y = p.yPt * dpiScale
                val w = p.widthPt * dpiScale
                val h = p.heightPt * dpiScale

                // Top-Left Corner
                canvas.drawLine(x - markOffset - markLength, y, x - markOffset, y, paint)
                canvas.drawLine(x, y - markOffset - markLength, x, y - markOffset, paint)

                // Top-Right Corner
                canvas.drawLine(x + w + markOffset, y, x + w + markOffset + markLength, y, paint)
                canvas.drawLine(x + w, y - markOffset - markLength, x + w, y - markOffset, paint)

                // Bottom-Left Corner
                canvas.drawLine(x - markOffset - markLength, y + h, x - markOffset, y + h, paint)
                canvas.drawLine(x, y + h + markOffset, x, y + h + markOffset + markLength, paint)

                // Bottom-Right Corner
                canvas.drawLine(x + w + markOffset, y + h, x + w + markOffset + markLength, y + h, paint)
                canvas.drawLine(x + w, y + h + markOffset, x + w, y + h + markOffset + markLength, paint)
            }

            // Draw fold / crease lines (dashed) between placements
            val foldPaint = Paint().apply {
                color = "#E53935".toColorInt()
                strokeWidth = 1f * dpiScale
                style = Paint.Style.STROKE
                pathEffect = android.graphics.DashPathEffect(floatArrayOf(6f * dpiScale, 6f * dpiScale), 0f)
                isAntiAlias = true
            }
            if (sheet.placements.size == 2) {
                val midX = (sheet.widthPt * dpiScale) / 2f
                canvas.drawLine(midX, 0f, midX, sheet.heightPt * dpiScale, foldPaint)
            } else if (sheet.placements.size == 4) {
                val midX = (sheet.widthPt * dpiScale) / 2f
                val midY = (sheet.heightPt * dpiScale) / 2f
                canvas.drawLine(midX, 0f, midX, sheet.heightPt * dpiScale, foldPaint)
                canvas.drawLine(0f, midY, sheet.widthPt * dpiScale, midY, foldPaint)
            }
        }

        // Draw Registration Crosshair Targets if enabled
        if (sheet.showRegistrationTargets) {
            val targetRadius = 6f * dpiScale
            val sheetW = sheet.widthPt * dpiScale
            val sheetH = sheet.heightPt * dpiScale

            val targets = listOf(
                Pair(sheetW / 2f, 10f * dpiScale),
                Pair(sheetW / 2f, sheetH - 10f * dpiScale),
                Pair(10f * dpiScale, sheetH / 2f),
                Pair(sheetW - 10f * dpiScale, sheetH / 2f)
            )

            for ((tx, ty) in targets) {
                canvas.drawCircle(tx, ty, targetRadius, paint)
                canvas.drawLine(tx - targetRadius * 1.5f, ty, tx + targetRadius * 1.5f, ty, paint)
                canvas.drawLine(tx, ty - targetRadius * 1.5f, tx, ty + targetRadius * 1.5f, paint)
            }
        }

        // Draw Safe Zone Dashed Rectangle if enabled
        if (sheet.showSafeZone) {
            val safePaint = Paint().apply {
                color = android.graphics.Color.BLUE
                strokeWidth = 1f * dpiScale
                style = Paint.Style.STROKE
                pathEffect = android.graphics.DashPathEffect(floatArrayOf(5f * dpiScale, 5f * dpiScale), 0f)
            }

            for (p in sheet.placements) {
                val margin = 5f * dpiScale
                val rect = RectF(
                    p.xPt * dpiScale + margin,
                    p.yPt * dpiScale + margin,
                    (p.xPt + p.widthPt) * dpiScale - margin,
                    (p.yPt + p.heightPt) * dpiScale - margin
                )
                canvas.drawRect(rect, safePaint)
            }
        }
    }
}
