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
import com.tom_roush.pdfbox.multipdf.LayerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.util.Matrix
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
 * Uses native PDFium (`PdfRenderer`) / Canvas to draw transformed pages and PDFBox to assemble sheets.
 * Note: exported sheets are rasterized at [exportDpi] (capped at 4096 px max edge for memory safety).
 */
object ImpositionPdfExporter {

    private const val MAX_EXPORT_EDGE_PX = 4096f

    suspend fun exportImposedPdf(
        context: Context,
        inputUri: Uri,
        sheetLayouts: List<SheetLayout>,
        outputFile: File,
        exportDpi: Int = 200,
        useJpeg: Boolean = false,
        jpegQuality: Int = 90,
    ): File = withContext(Dispatchers.IO) {
        kotlin.coroutines.coroutineContext.ensureActive()
        val contentResolver = context.contentResolver
        var pfd: ParcelFileDescriptor? = contentResolver.openFileDescriptor(inputUri, "r")
            ?: throw IllegalArgumentException("Failed to open source PDF descriptor")
        var pdfRenderer: PdfRenderer? = null
        val outDocument = PDDocument(MemoryUsageSetting.setupTempFileOnly())
        val parent = outputFile.parentFile ?: context.cacheDir
        parent.mkdirs()
        val tempOut = File.createTempFile("vf_impose_", ".pdf", parent)

        try {
            pdfRenderer = PdfRenderer(pfd!!)
            // PdfRenderer assumes ownership of the ParcelFileDescriptor once constructed.
            pfd = null
            val safeDpi = exportDpi.coerceIn(36, 600)
            val safeJpegQuality = jpegQuality.coerceIn(10, 100) / 100f
            val rawDpiScale = safeDpi / 72f

            for (sheet in sheetLayouts) {
                kotlin.coroutines.coroutineContext.ensureActive()
                val pdPage = PDPage(PDRectangle(sheet.widthPt, sheet.heightPt))
                outDocument.addPage(pdPage)

                // Bound sheet raster scale to avoid OOM on poster/A3 sheets.
                val maxSide = maxOf(sheet.widthPt, sheet.heightPt).coerceAtLeast(1f)
                val dpiScale = minOf(rawDpiScale, MAX_EXPORT_EDGE_PX / maxSide).coerceAtLeast(0.75f)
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
                            val targetW = (placement.widthPt * dpiScale).coerceAtLeast(srcWidth.toFloat())
                            val targetH = (placement.heightPt * dpiScale).coerceAtLeast(srcHeight.toFloat())
                            val srcScale = minOf(
                                maxOf(targetW / srcWidth.toFloat(), targetH / srcHeight.toFloat()),
                                2800f / maxOf(srcWidth, srcHeight).toFloat(),
                            ).coerceAtLeast(0.5f)
                            pageBitmap = createBitmap(
                                (srcWidth * srcScale).toInt().coerceAtLeast(1),
                                (srcHeight * srcScale).toInt().coerceAtLeast(1),
                                Bitmap.Config.ARGB_8888
                            )
                            pageBitmap.eraseColor(android.graphics.Color.WHITE)
                            sourcePage.render(pageBitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)

                            drawPlacement(
                                canvas = canvas,
                                pageBitmap = pageBitmap,
                                placement = placement,
                                sheet = sheet,
                                dpiScale = dpiScale,
                                drawCellBorder = false,
                                borderPaint = null,
                            )
                        } finally {
                            pageBitmap?.let { if (!it.isRecycled) it.recycle() }
                            sourcePage.close()
                        }

                        if (sheet.showPageNumbers) {
                            drawPageNumber(canvas, placement, dpiScale)
                        }
                    }

                    drawPrintMarks(canvas, sheet, dpiScale)
                    val pdImage = if (useJpeg) {
                        JPEGFactory.createFromImage(outDocument, sheetBitmap, safeJpegQuality)
                    } else {
                        LosslessFactory.createFromImage(outDocument, sheetBitmap)
                    }
                    PDPageContentStream(outDocument, pdPage).use { cs ->
                        cs.drawImage(pdImage, 0f, 0f, sheet.widthPt, sheet.heightPt)
                    }
                } finally {
                    if (!sheetBitmap.isRecycled) sheetBitmap.recycle()
                }
            }

            FileOutputStream(tempOut).use { fos ->
                outDocument.save(nonClosingOutput(fos))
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
            try { pfd?.close() } catch (_: Exception) {}
        }

        outputFile
    }

    /**
     * Vector-preserving imposition exporter using PDFBox [LayerUtility] Form XObjects.
     * Preserves selectable text, embedded fonts, and vector graphics with exact trim/fold marks.
     * Note: requires [BleedMethod.WHITE_BORDER] (or zero bleed); pixel edge extension/mirroring
     * uses the raster pipeline.
     */
    suspend fun exportImposedPdfVector(
        context: Context,
        inputUri: Uri,
        sheetLayouts: List<SheetLayout>,
        outputFile: File,
    ): File = withContext(Dispatchers.IO) {
        kotlin.coroutines.coroutineContext.ensureActive()
        val input = context.contentResolver.openInputStream(inputUri)
            ?: throw IllegalArgumentException("Failed to open source PDF")
        input.use { stream ->
            exportImposedPdfVectorStream(stream, sheetLayouts, outputFile)
        }
    }

    internal suspend fun exportImposedPdfVectorStream(
        input: java.io.InputStream,
        sheetLayouts: List<SheetLayout>,
        outputFile: File,
    ): File {
        kotlin.coroutines.coroutineContext.ensureActive()
        val parent = outputFile.parentFile ?: File(".")
        parent.mkdirs()
        val tempOut = File.createTempFile("vf_impose_vec_", ".pdf", parent)
        val outDocument = PDDocument(MemoryUsageSetting.setupTempFileOnly())
        var srcDocument: PDDocument? = null
        try {
            srcDocument = PDDocument.load(input, MemoryUsageSetting.setupTempFileOnly())
            val source = srcDocument
            val layerUtility = LayerUtility(outDocument)
            val formCache = mutableMapOf<Int, Pair<PDFormXObject, PDRectangle>>()

            for (sheet in sheetLayouts) {
                kotlin.coroutines.coroutineContext.ensureActive()
                require(sheet.bleedPt <= 0.5f || sheet.bleedMethod == BleedMethod.WHITE_BORDER) {
                    "Vector imposition supports White border bleed only; switch to Raster for edge bleed."
                }
                val pdPage = PDPage(PDRectangle(sheet.widthPt, sheet.heightPt))
                outDocument.addPage(pdPage)

                PDPageContentStream(outDocument, pdPage).use { cs ->
                    for (placement in sheet.placements) {
                        kotlin.coroutines.coroutineContext.ensureActive()
                        if (placement.sourcePageIndex < 0 || placement.sourcePageIndex >= source.numberOfPages) {
                            continue
                        }
                        val (form, srcBox) = formCache.getOrPut(placement.sourcePageIndex) {
                            val srcPage = source.getPage(placement.sourcePageIndex)
                            val box = srcPage.cropBox ?: srcPage.mediaBox
                            layerUtility.importPageAsForm(source, placement.sourcePageIndex) to box
                        }
                        val formW = srcBox.width.coerceAtLeast(1f)
                        val formH = srcBox.height.coerceAtLeast(1f)
                        val pdfX = placement.xPt
                        val pdfY = sheet.heightPt - placement.yPt - placement.heightPt
                        val cx = pdfX + placement.widthPt / 2f
                        val cy = pdfY + placement.heightPt / 2f
                        val crop = placement.cropBox
                        val rotMod180 = ((placement.rotationDegrees % 180f) + 180f) % 180f
                        val isQuarterTurn = kotlin.math.abs(rotMod180 - 90f) < 1f
                        val drawW = if (isQuarterTurn) placement.heightPt else placement.widthPt
                        val drawH = if (isQuarterTurn) placement.widthPt else placement.heightPt

                        cs.saveGraphicsState()
                        cs.addRect(pdfX, pdfY, placement.widthPt, placement.heightPt)
                        cs.clip()

                        val matrix = Matrix()
                        matrix.translate(cx, cy)
                        if (placement.rotationDegrees != 0f) {
                            // Negate Canvas CW rotation for PDF Y-up CCW space.
                            matrix.rotate(Math.toRadians(-placement.rotationDegrees.toDouble()))
                        }
                        val flipX = if (placement.isFlippedHorizontally) -1f else 1f
                        val flipY = if (placement.isFlippedVertically) -1f else 1f
                        if (crop != null && (crop.leftPct > 0f || crop.topPct > 0f || crop.rightPct > 0f || crop.bottomPct > 0f)) {
                            val cl = crop.leftPct.coerceIn(0f, 0.99f)
                            val ct = crop.topPct.coerceIn(0f, 0.99f)
                            val cr = crop.rightPct.coerceIn(0f, 0.99f)
                            val cb = crop.bottomPct.coerceIn(0f, 0.99f)
                            val visW = (1f - cl - cr).coerceAtLeast(0.01f) * formW
                            val visH = (1f - ct - cb).coerceAtLeast(0.01f) * formH
                            val sx = drawW / visW
                            val sy = drawH / visH
                            val subCenterX = srcBox.lowerLeftX + cl * formW + visW / 2f
                            val subCenterY = srcBox.lowerLeftY + cb * formH + visH / 2f
                            matrix.scale(flipX * sx, flipY * sy)
                            matrix.translate(-subCenterX, -subCenterY)
                        } else {
                            val sx = drawW / formW
                            val sy = drawH / formH
                            matrix.scale(flipX * sx, flipY * sy)
                            matrix.translate(-(srcBox.lowerLeftX + formW / 2f), -(srcBox.lowerLeftY + formH / 2f))
                        }
                        cs.transform(matrix)
                        cs.drawForm(form)
                        cs.restoreGraphicsState()

                        if (sheet.showPageNumbers) {
                            drawVectorPageNumber(cs, placement, sheet.heightPt)
                        }
                    }

                    drawVectorPrintMarks(cs, sheet)
                }
            }

            FileOutputStream(tempOut).use { fos ->
                // PDFBox's PDDocument.save(OutputStream) closes its stream via COSWriter.close();
                // shield fos so fd.sync() runs while the descriptor is still open.
                outDocument.save(nonClosingOutput(fos))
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
            try { srcDocument?.close() } catch (_: Exception) {}
            try { outDocument.close() } catch (_: Exception) {}
        }
        return outputFile
    }

    private fun nonClosingOutput(target: java.io.OutputStream): java.io.OutputStream =
        object : java.io.OutputStream() {
            override fun write(b: Int) = target.write(b)
            override fun write(b: ByteArray, off: Int, len: Int) = target.write(b, off, len)
            override fun flush() = target.flush()
            override fun close() = target.flush()
        }

    private fun drawVectorPageNumber(cs: PDPageContentStream, placement: PagePlacement, sheetHeightPt: Float) {
        val label = (placement.sourcePageIndex + 1).toString()
        val font = PDType1Font.HELVETICA
        val fontSize = 9f
        val textW = font.getStringWidth(label) / 1000f * fontSize
        val pad = 4f
        val pdfX = placement.xPt
        val pdfY = sheetHeightPt - placement.yPt - placement.heightPt
        val right = pdfX + placement.widthPt - pad
        val bottom = pdfY + pad
        val pillX = right - textW - pad * 1.5f
        val pillY = bottom - 1f
        val pillW = textW + pad * 2f
        val pillH = fontSize + pad

        cs.saveGraphicsState()
        cs.setNonStrokingColor(1f, 1f, 1f)
        cs.addRect(pillX, pillY, pillW, pillH)
        cs.fill()
        cs.setNonStrokingColor(0f, 0f, 0f)
        cs.beginText()
        cs.setFont(font, fontSize)
        cs.newLineAtOffset(right - textW - pad * 0.5f, bottom + 1.5f)
        cs.showText(label)
        cs.endText()
        cs.restoreGraphicsState()
    }

    private fun drawVectorPrintMarks(cs: PDPageContentStream, sheet: SheetLayout) {
        val sheetW = sheet.widthPt
        val sheetH = sheet.heightPt
        fun py(topDownY: Float): Float = sheetH - topDownY
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) {
            cs.moveTo(x1, py(y1))
            cs.lineTo(x2, py(y2))
            cs.stroke()
        }

        cs.saveGraphicsState()
        cs.setStrokingColor(0f, 0f, 0f)
        cs.setLineWidth(0.75f)
        val markLen = 12f
        val markOff = 4f

        if (sheet.showCropMarks) {
            for (p in sheet.placements) {
                val x = p.xPt
                val y = p.yPt
                val w = p.widthPt
                val h = p.heightPt
                line(x - markOff - markLen, y, x - markOff, y)
                line(x, y - markOff - markLen, x, y - markOff)
                line(x + w + markOff, y, x + w + markOff + markLen, y)
                line(x + w, y - markOff - markLen, x + w, y - markOff)
                line(x - markOff - markLen, y + h, x - markOff, y + h)
                line(x, y + h + markOff, x, y + h + markOff + markLen)
                line(x + w + markOff, y + h, x + w + markOff + markLen, y + h)
                line(x + w, y + h + markOff, x + w, y + h + markOff + markLen)
            }

            cs.setStrokingColor(0.9f, 0.22f, 0.21f)
            cs.setLineWidth(0.6f)
            cs.setLineDashPattern(floatArrayOf(6f, 6f), 0f)
            when {
                sheet.isMiniZine8Page -> {
                    val left = sheet.marginLeftPt
                    val right = sheetW - sheet.marginRightPt
                    val top = sheet.marginTopPt
                    val bottom = sheetH - sheet.marginBottomPt
                    val colW = ((right - left).coerceAtLeast(1f)) / 4f
                    val midY = (top + bottom) / 2f
                    cs.setStrokingColor(0.47f, 0.56f, 0.61f)
                    cs.setLineWidth(0.5f)
                    for (c in 1..3) line(left + colW * c, top, left + colW * c, bottom)
                    line(left, midY, left + colW, midY)
                    line(left + colW * 3f, midY, right, midY)
                    cs.setStrokingColor(0.83f, 0.18f, 0.18f)
                    cs.setLineWidth(1.2f)
                    cs.setLineDashPattern(floatArrayOf(8f, 4f), 0f)
                    line(left + colW, midY, left + colW * 3f, midY)
                    val label = "CUT SLIT"
                    val font = PDType1Font.HELVETICA_BOLD
                    val fs = 7f
                    val tw = font.getStringWidth(label) / 1000f * fs
                    val cx = (left + right) / 2f
                    val cyPdf = py(midY)
                    cs.setLineDashPattern(floatArrayOf(), 0f)
                    cs.setNonStrokingColor(1f, 1f, 1f)
                    cs.addRect(cx - tw / 2f - 4f, cyPdf - fs / 2f - 2f, tw + 8f, fs + 4f)
                    cs.fill()
                    cs.setNonStrokingColor(0.83f, 0.18f, 0.18f)
                    cs.beginText()
                    cs.setFont(font, fs)
                    cs.newLineAtOffset(cx - tw / 2f, cyPdf - fs / 3f)
                    cs.showText(label)
                    cs.endText()
                }
                sheet.isHorizontalFold == true -> line(0f, sheetH / 2f, sheetW, sheetH / 2f)
                sheet.isHorizontalFold == false -> line(sheetW / 2f, 0f, sheetW / 2f, sheetH)
                sheet.placements.size == 4 -> {
                    line(sheetW / 2f, 0f, sheetW / 2f, sheetH)
                    line(0f, sheetH / 2f, sheetW, sheetH / 2f)
                }
            }
            cs.setLineDashPattern(floatArrayOf(), 0f)
        }

        if (sheet.showRegistrationTargets) {
            cs.setStrokingColor(0f, 0f, 0f)
            cs.setLineWidth(0.75f)
            val r = 6f
            val targets = listOf(
                sheetW / 2f to 10f,
                sheetW / 2f to sheetH - 10f,
                10f to sheetH / 2f,
                sheetW - 10f to sheetH / 2f,
            )
            for ((tx, ty) in targets) {
                val cPdf = py(ty)
                val k = 0.5522848f * r
                cs.moveTo(tx + r, cPdf)
                cs.curveTo(tx + r, cPdf + k, tx + k, cPdf + r, tx, cPdf + r)
                cs.curveTo(tx - k, cPdf + r, tx - r, cPdf + k, tx - r, cPdf)
                cs.curveTo(tx - r, cPdf - k, tx - k, cPdf - r, tx, cPdf - r)
                cs.curveTo(tx + k, cPdf - r, tx + r, cPdf - k, tx + r, cPdf)
                cs.stroke()
                line(tx - r * 1.5f, ty, tx + r * 1.5f, ty)
                line(tx, ty - r * 1.5f, tx, ty + r * 1.5f)
            }
        }

        if (sheet.showSafeZone) {
            cs.setStrokingColor(0f, 0f, 1f)
            cs.setLineWidth(0.6f)
            cs.setLineDashPattern(floatArrayOf(5f, 5f), 0f)
            for (p in sheet.placements) {
                val m = 5f
                val rw = (p.widthPt - m * 2f).coerceAtLeast(1f)
                val rh = (p.heightPt - m * 2f).coerceAtLeast(1f)
                cs.addRect(p.xPt + m, py(p.yPt + p.heightPt - m), rw, rh)
                cs.stroke()
            }
        }
        cs.restoreGraphicsState()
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
            // PdfRenderer owns pfd once constructed.
            pfd = null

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
                    pageBitmap.eraseColor(android.graphics.Color.WHITE)
                    sourcePage.render(pageBitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)

                    drawPlacement(
                        canvas = canvas,
                        pageBitmap = pageBitmap,
                        placement = placement,
                        sheet = sheet,
                        dpiScale = previewScale,
                        drawCellBorder = true,
                        borderPaint = borderPaint,
                    )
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

    private fun drawPlacement(
        canvas: Canvas,
        pageBitmap: Bitmap,
        placement: PagePlacement,
        sheet: SheetLayout,
        dpiScale: Float,
        drawCellBorder: Boolean,
        borderPaint: Paint?,
    ) {
        val destLeft = placement.xPt * dpiScale
        val destTop = placement.yPt * dpiScale
        val destWidth = placement.widthPt * dpiScale
        val destHeight = placement.heightPt * dpiScale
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
        val filterPaint = Paint(Paint.FILTER_BITMAP_FLAG)

        canvas.withSave {
            val cx = destLeft + destWidth / 2f
            val cy = destTop + destHeight / 2f
            val rotMod180 = ((placement.rotationDegrees % 180f) + 180f) % 180f
            val isQuarterTurn = kotlin.math.abs(rotMod180 - 90f) < 1f
            // When rotated 90/270 deg around (cx, cy), draw in swapped local axes so
            // ImpositionEngine's post-rotation (widthPt, heightPt) box is filled without skew.
            val drawRect = if (isQuarterTurn) {
                RectF(cx - destHeight / 2f, cy - destWidth / 2f, cx + destHeight / 2f, cy + destWidth / 2f)
            } else {
                destRect
            }
            if (placement.rotationDegrees != 0f) {
                rotate(placement.rotationDegrees, cx, cy)
            }
            if (placement.isFlippedHorizontally || placement.isFlippedVertically) {
                scale(
                    if (placement.isFlippedHorizontally) -1f else 1f,
                    if (placement.isFlippedVertically) -1f else 1f,
                    cx,
                    cy,
                )
            }
            val bleedPx = sheet.bleedPt * dpiScale
            if (bleedPx > 0.5f && sheet.bleedMethod != BleedMethod.WHITE_BORDER) {
                drawBleedEdges(this, pageBitmap, srcRect, drawRect, bleedPx, sheet.bleedMethod, filterPaint)
            }
            drawBitmap(pageBitmap, srcRect, drawRect, filterPaint)
            if (drawCellBorder && borderPaint != null) {
                drawRect(drawRect, borderPaint)
            }
        }
    }

    private fun drawBleedEdges(
        canvas: Canvas,
        bitmap: Bitmap,
        src: Rect,
        dst: RectF,
        bleedPx: Float,
        method: BleedMethod,
        paint: Paint,
    ) {
        val sample = if (method == BleedMethod.MIRROR_EDGE) {
            minOf(bleedPx.toInt().coerceAtLeast(1), src.width() / 2, src.height() / 2).coerceAtLeast(1)
        } else {
            1
        }
        val srcTop = Rect(src.left, src.top, src.right, (src.top + sample).coerceAtMost(src.bottom))
        val srcBottom = Rect(src.left, (src.bottom - sample).coerceAtLeast(src.top), src.right, src.bottom)
        val srcLeft = Rect(src.left, src.top, (src.left + sample).coerceAtMost(src.right), src.bottom)
        val srcRight = Rect((src.right - sample).coerceAtLeast(src.left), src.top, src.right, src.bottom)

        if (method == BleedMethod.MIRROR_EDGE) {
            // Top mirrored strip
            canvas.withSave {
                scale(1f, -1f, dst.centerX(), dst.top)
                drawBitmap(bitmap, srcTop, RectF(dst.left, dst.top, dst.right, dst.top + bleedPx), paint)
            }
            // Bottom mirrored strip
            canvas.withSave {
                scale(1f, -1f, dst.centerX(), dst.bottom)
                drawBitmap(bitmap, srcBottom, RectF(dst.left, dst.bottom - bleedPx, dst.right, dst.bottom), paint)
            }
            // Left mirrored strip
            canvas.withSave {
                scale(-1f, 1f, dst.left, dst.centerY())
                drawBitmap(bitmap, srcLeft, RectF(dst.left, dst.top, dst.left + bleedPx, dst.bottom), paint)
            }
            // Right mirrored strip
            canvas.withSave {
                scale(-1f, 1f, dst.right, dst.centerY())
                drawBitmap(bitmap, srcRight, RectF(dst.right - bleedPx, dst.top, dst.right, dst.bottom), paint)
            }
        } else {
            // EXTEND_EDGE: repeat outermost edge pixel band into the bleed area
            canvas.drawBitmap(bitmap, srcTop, RectF(dst.left - bleedPx, dst.top - bleedPx, dst.right + bleedPx, dst.top), paint)
            canvas.drawBitmap(bitmap, srcBottom, RectF(dst.left - bleedPx, dst.bottom, dst.right + bleedPx, dst.bottom + bleedPx), paint)
            canvas.drawBitmap(bitmap, srcLeft, RectF(dst.left - bleedPx, dst.top, dst.left, dst.bottom), paint)
            canvas.drawBitmap(bitmap, srcRight, RectF(dst.right, dst.top, dst.right + bleedPx, dst.bottom), paint)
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

            // Draw fold / crease / cut lines based on explicit layout metadata.
            val foldPaint = Paint().apply {
                color = "#E53935".toColorInt()
                strokeWidth = 1f * dpiScale
                style = Paint.Style.STROKE
                pathEffect = android.graphics.DashPathEffect(floatArrayOf(6f * dpiScale, 6f * dpiScale), 0f)
                isAntiAlias = true
            }
            val sheetW = sheet.widthPt * dpiScale
            val sheetH = sheet.heightPt * dpiScale
            when {
                sheet.isMiniZine8Page -> {
                    val left = sheet.marginLeftPt * dpiScale
                    val right = sheetW - sheet.marginRightPt * dpiScale
                    val top = sheet.marginTopPt * dpiScale
                    val bottom = sheetH - sheet.marginBottomPt * dpiScale
                    val availW = (right - left).coerceAtLeast(1f)
                    val colW = availW / 4f
                    val midY = (top + bottom) / 2f
                    val faintFold = Paint(foldPaint).apply {
                        color = "#78909C".toColorInt()
                        strokeWidth = 0.8f * dpiScale
                    }
                    // Vertical quarter fold lines
                    for (c in 1..3) {
                        val fx = left + colW * c
                        canvas.drawLine(fx, top, fx, bottom, faintFold)
                    }
                    // Outer horizontal fold edges
                    canvas.drawLine(left, midY, left + colW, midY, faintFold)
                    canvas.drawLine(left + colW * 3f, midY, right, midY, faintFold)
                    // Center slit cut line (middle two panels)
                    val slitPaint = Paint().apply {
                        color = "#D32F2F".toColorInt()
                        strokeWidth = 2f * dpiScale
                        style = Paint.Style.STROKE
                        pathEffect = android.graphics.DashPathEffect(floatArrayOf(8f * dpiScale, 4f * dpiScale), 0f)
                        isAntiAlias = true
                    }
                    canvas.drawLine(left + colW, midY, left + colW * 3f, midY, slitPaint)
                    val cutLabel = Paint().apply {
                        color = "#D32F2F".toColorInt()
                        textSize = 9f * dpiScale
                        textAlign = Paint.Align.CENTER
                        isFakeBoldText = true
                        isAntiAlias = true
                    }
                    val labelText = "CUT SLIT"
                    val labelW = cutLabel.measureText(labelText)
                    val labelH = cutLabel.textSize
                    val padH = 4f * dpiScale
                    val padV = 2.5f * dpiScale
                    val cx = (left + right) / 2f
                    val pillBg = Paint().apply {
                        color = android.graphics.Color.WHITE
                        alpha = 240
                        isAntiAlias = true
                    }
                    canvas.drawRoundRect(
                        RectF(cx - labelW / 2f - padH, midY - labelH / 2f - padV, cx + labelW / 2f + padH, midY + labelH / 2f + padV),
                        padH,
                        padH,
                        pillBg,
                    )
                    val textMetrics = cutLabel.fontMetrics
                    val textBaseline = midY - (textMetrics.ascent + textMetrics.descent) / 2f
                    canvas.drawText(labelText, cx, textBaseline, cutLabel)
                }
                sheet.isHorizontalFold == true -> {
                    val midY = sheetH / 2f
                    canvas.drawLine(0f, midY, sheetW, midY, foldPaint)
                }
                sheet.isHorizontalFold == false -> {
                    val midX = sheetW / 2f
                    canvas.drawLine(midX, 0f, midX, sheetH, foldPaint)
                }
                sheet.placements.size == 4 -> {
                    val midX = sheetW / 2f
                    val midY = sheetH / 2f
                    canvas.drawLine(midX, 0f, midX, sheetH, foldPaint)
                    canvas.drawLine(0f, midY, sheetW, midY, foldPaint)
                }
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
