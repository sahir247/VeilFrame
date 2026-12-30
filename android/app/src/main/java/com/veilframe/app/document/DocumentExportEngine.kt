package com.veilframe.app.document

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.core.graphics.withClip
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import com.veilframe.app.media.metadata.ImageDpiMetadata
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.roundToInt

/**
 * Advanced multi-format document export architecture:
 * - Output Formats: Single Combined PDF, Separate Individual PDFs, High-Res Image Package (ZIP)
 * - Standard Paper Sizes: A4, A3, A5, Letter, Legal, Tabloid, Original Bitmap
 * - Orientations: Portrait, Landscape, Auto-Adaptive (aspect-ratio driven)
 * - Fitting: Fit (contain inside margins), Fill (crop to cover), Original
 * - Margin Policies: None, Compact (0.25"), Normal (0.5"), Wide (1.0")
 * - Quality / Compression: High (95%), Medium (80%), Low (60%)
 */
object DocumentExportEngine {

    enum class OutputFormat(val displayName: String, val extension: String, val mimeType: String) {
        SINGLE_PDF("Single PDF Document", "pdf", "application/pdf"),
        SEPARATE_PDFS("Separate PDFs (ZIP Archive)", "zip", "application/zip"),
        IMAGES("Individual Images", "jpg", "image/*"),
        IMAGES_ZIP("Image Sequence (ZIP Archive)", "zip", "application/zip")
    }

    enum class ImageFormat(
        val displayName: String,
        val extension: String,
        val mimeType: String,
        val compressFormat: Bitmap.CompressFormat
    ) {
        JPEG("JPEG", "jpg", "image/jpeg", Bitmap.CompressFormat.JPEG),
        PNG("PNG", "png", "image/png", Bitmap.CompressFormat.PNG),
        WEBP("WEBP", "webp", "image/webp", Bitmap.CompressFormat.WEBP_LOSSY)
    }

    enum class PaperSize(val displayName: String, val widthPt: Int, val heightPt: Int) {
        A4("A4 (210 × 297 mm)", 595, 842),
        A3("A3 (297 × 420 mm)", 842, 1191),
        A5("A5 (148 × 210 mm)", 420, 595),
        LETTER("US Letter (8.5 × 11 in)", 612, 792),
        LEGAL("US Legal (8.5 × 14 in)", 612, 1008),
        TABLOID("Tabloid (11 × 17 in)", 792, 1224),
        ORIGINAL_IMAGE("Original Image Dimensions", 0, 0)
    }

    enum class Orientation(val displayName: String) {
        PORTRAIT("Portrait"),
        LANDSCAPE("Landscape"),
        AUTO("Auto (Match Image)")
    }

    enum class PageFit(val displayName: String) {
        FIT_PAGE("Fit (Maintain Aspect Ratio)"),
        FILL_PAGE("Fill (Crop to Page)"),
        ORIGINAL("Original 1:1")
    }

    enum class Margin(val displayName: String, val marginPt: Int) {
        NONE("None (0 pt)", 0),
        COMPACT("Compact (18 pt / 0.25 in)", 18),
        NORMAL("Normal (36 pt / 0.5 in)", 36),
        WIDE("Wide (72 pt / 1.0 in)", 72)
    }

    enum class ExportQuality(val displayName: String, val jpegQuality: Int) {
        ORIGINAL("Maximum Encoder Quality (100%)", 100),
        HIGH("High (95%)", 95),
        MEDIUM("Medium (Balanced / 80%)", 80),
        LOW("Low (Compact / 60%)", 60)
    }

    data class ExportOptions(
        val format: OutputFormat = OutputFormat.SINGLE_PDF,
        val imageFormat: ImageFormat = ImageFormat.JPEG,
        val isZipArchive: Boolean = false,
        val paperSize: PaperSize = PaperSize.A4,
        val orientation: Orientation = Orientation.AUTO,
        val fit: PageFit = PageFit.FIT_PAGE,
        val margin: Margin = Margin.NORMAL,
        val quality: ExportQuality = ExportQuality.ORIGINAL,
        /** Optional DPI (36..600). Scales ORIGINAL_IMAGE pages, caps raster on fixed paper, & embeds image DPI metadata. */
        val dpi: Int? = null,
    ) {
        internal val effectiveFormat: OutputFormat
            get() = if (format == OutputFormat.IMAGES && isZipArchive) OutputFormat.IMAGES_ZIP else format
    }

    data class ExportResult(
        val file: File,
        val files: List<File> = listOf(file),
        val pageCount: Int,
        val mimeType: String
    )

    suspend fun exportDocument(
        context: Context,
        session: DocumentSession,
        options: ExportOptions = ExportOptions(),
        onStaged: (ExportResult) -> Unit = {}
    ): ExportResult = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        val exportDir = File(context.filesDir, "exports").apply { mkdirs() }
        val timestamp = "${System.currentTimeMillis()}_${java.util.UUID.randomUUID()}"

        require(!session.isEmpty) { "No document pages to export" }
        when (options.effectiveFormat) {
            OutputFormat.SINGLE_PDF -> {
                val outFile = File(exportDir, "${sanitizeFileName(session.title)}_$timestamp.pdf")
                deletePartialOutput(outFile) { createSinglePdf(context, session, options, outFile) }
                ExportResult(outFile, listOf(outFile), session.pageCount, options.format.mimeType)
            }
            OutputFormat.SEPARATE_PDFS, OutputFormat.IMAGES_ZIP ->
                exportArchive(context, session.pages, 0, options, exportDir, session.title, timestamp)
            OutputFormat.IMAGES -> {
                val outFiles = createIndividualImages(context, session, options, exportDir, timestamp)
                val primary = outFiles.firstOrNull() ?: File(exportDir, "empty.${options.imageFormat.extension}")
                ExportResult(primary, outFiles, session.pageCount, options.imageFormat.mimeType)
            }
        }.also(onStaged)
    }

    suspend fun exportSinglePage(
        context: Context,
        page: ScannedPage,
        pageIndex: Int,
        title: String,
        options: ExportOptions = ExportOptions(),
        onStaged: (ExportResult) -> Unit = {}
    ): ExportResult = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        val exportDir = File(context.filesDir, "exports").apply { mkdirs() }
        val timestamp = "${System.currentTimeMillis()}_${java.util.UUID.randomUUID()}"
        val format = options.effectiveFormat
        if (format == OutputFormat.SEPARATE_PDFS || format == OutputFormat.IMAGES_ZIP) {
            return@withContext exportArchive(context, listOf(page), pageIndex, options, exportDir, title, timestamp)
                .also(onStaged)
        }

        requireExportBitmap(context, page, pageIndex).use { owned ->
            val bmp = owned.bitmap
            if (format == OutputFormat.SINGLE_PDF) {
                val outFile = File(exportDir, "${sanitizeFileName(title)}_page_${pageIndex + 1}_$timestamp.pdf")
                val pdfDoc = PdfDocument()
                try {
                    val (pageW, pageH) = resolvePageDimensions(bmp, options)
                    val pageInfo = PdfDocument.PageInfo.Builder(pageW, pageH, 1).create()
                    val pdfPage = pdfDoc.startPage(pageInfo)
                    renderBitmapToCanvas(pdfPage.canvas, bmp, pageW, pageH, options)
                    pdfDoc.finishPage(pdfPage)
                    deletePartialOutput(outFile) {
                        FileOutputStream(outFile).buffered().use { pdfDoc.writeTo(it) }
                    }
                } finally {
                    pdfDoc.close()
                }
                ExportResult(outFile, listOf(outFile), 1, "application/pdf")
            } else {
                val ext = options.imageFormat.extension
                val quality = if (options.imageFormat == ImageFormat.PNG) 100 else options.quality.jpegQuality
                val outFile = File(exportDir, "${sanitizeFileName(title)}_page_${pageIndex + 1}_$timestamp.$ext")
                deletePartialOutput(outFile) {
                    FileOutputStream(outFile).buffered().use { output ->
                        if (!bmp.compress(options.imageFormat.compressFormat, quality, output)) {
                            throw IOException("Failed to encode page ${pageIndex + 1}")
                        }
                    }
                    options.dpi?.let { dpi ->
                        ImageDpiMetadata.applyDpiToFile(outFile, options.imageFormat.extension, dpi)
                    }
                }
                ExportResult(outFile, listOf(outFile), 1, options.imageFormat.mimeType)
            }
        }.also(onStaged)
    }

    private suspend fun exportArchive(
        context: Context, pages: List<ScannedPage>, firstIndex: Int, options: ExportOptions,
        exportDir: File, title: String, timestamp: String
    ): ExportResult {
        val pdfs = options.effectiveFormat == OutputFormat.SEPARATE_PDFS
        val suffix = if (pdfs) "Separate_PDFs" else "Images"
        val file = File(exportDir, "${sanitizeFileName(title)}_${suffix}_$timestamp.zip")
        deletePartialOutput(file) {
            if (pdfs) createSeparatePdfsZip(context, pages, firstIndex, options, file)
            else createImagesZip(context, pages, firstIndex, options, file)
        }
        return ExportResult(file, pageCount = pages.size, mimeType = "application/zip")
    }

    private suspend fun createSinglePdf(
        context: Context,
        session: DocumentSession,
        options: ExportOptions,
        outFile: File
    ) {
        val pdfDoc = PdfDocument()
        try {
            for ((index, page) in session.pages.withIndex()) {
                currentCoroutineContext().ensureActive()
                val exportBitmap = requireExportBitmap(context, page, index)
                exportBitmap.use { owned ->
                    val bmp = owned.bitmap
                    val (pageW, pageH) = resolvePageDimensions(bmp, options)
                    val pageInfo = PdfDocument.PageInfo.Builder(pageW, pageH, index + 1).create()
                    val pdfPage = pdfDoc.startPage(pageInfo)
                    renderBitmapToCanvas(pdfPage.canvas, bmp, pageW, pageH, options)
                    pdfDoc.finishPage(pdfPage)
                }
            }

            currentCoroutineContext().ensureActive()
            FileOutputStream(outFile).buffered().use { pdfDoc.writeTo(it) }
        } finally {
            pdfDoc.close()
        }
    }

    private suspend fun createSeparatePdfsZip(
        context: Context,
        pages: List<ScannedPage>,
        firstIndex: Int,
        options: ExportOptions,
        outFile: File
    ) {
        ZipOutputStream(FileOutputStream(outFile).buffered()).use { zos ->
            for ((offset, page) in pages.withIndex()) {
                val index = firstIndex + offset
                currentCoroutineContext().ensureActive()
                val exportBitmap = requireExportBitmap(context, page, index)
                exportBitmap.use { owned ->
                    val bmp = owned.bitmap
                    val singlePdf = PdfDocument()
                    try {
                        val (pageW, pageH) = resolvePageDimensions(bmp, options)
                        val pageInfo = PdfDocument.PageInfo.Builder(pageW, pageH, 1).create()
                        val pdfPage = singlePdf.startPage(pageInfo)

                        renderBitmapToCanvas(pdfPage.canvas, bmp, pageW, pageH, options)
                        singlePdf.finishPage(pdfPage)

                        val entryName = "Page_${index + 1}.pdf"
                        zos.putNextEntry(ZipEntry(entryName))
                        try {
                            singlePdf.writeTo(zos)
                        } finally {
                            zos.closeEntry()
                        }
                    } finally {
                        singlePdf.close()
                    }
                }
            }
        }
    }

    private suspend fun createImagesZip(
        context: Context,
        pages: List<ScannedPage>,
        firstIndex: Int,
        options: ExportOptions,
        outFile: File
    ) {
        val ext = options.imageFormat.extension
        val quality = if (options.imageFormat == ImageFormat.PNG) 100 else options.quality.jpegQuality

        ZipOutputStream(FileOutputStream(outFile).buffered()).use { zos ->
            for ((offset, page) in pages.withIndex()) {
                val index = firstIndex + offset
                currentCoroutineContext().ensureActive()
                val exportBitmap = requireExportBitmap(context, page, index)
                exportBitmap.use { owned ->
                    val bmp = owned.bitmap
                    val entryName = "Page_${index + 1}.$ext"
                    zos.putNextEntry(ZipEntry(entryName))
                    try {
                        val requestedDpi = options.dpi
                        if (requestedDpi != null && options.imageFormat == ImageFormat.WEBP) {
                            val tmp = File.createTempFile("doc_webp_dpi_", ".webp", outFile.parentFile)
                            try {
                                FileOutputStream(tmp).buffered().use { out ->
                                    if (!bmp.compress(options.imageFormat.compressFormat, quality, out)) {
                                        throw IOException("Failed to encode page ${index + 1}")
                                    }
                                }
                                ImageDpiMetadata.applyExifDpi(tmp, requestedDpi)
                                tmp.inputStream().buffered().use { it.copyTo(zos) }
                            } finally {
                                tmp.delete()
                            }
                        } else if (requestedDpi != null) {
                            val raw = ByteArrayOutputStream()
                            if (!bmp.compress(options.imageFormat.compressFormat, quality, raw)) {
                                throw IOException("Failed to encode page ${index + 1}")
                            }
                            zos.write(ImageDpiMetadata.applyDpiToBytes(raw.toByteArray(), options.imageFormat.extension, requestedDpi))
                        } else if (!bmp.compress(options.imageFormat.compressFormat, quality, zos)) {
                            throw IOException("Failed to encode page ${index + 1}")
                        }
                    } finally {
                        zos.closeEntry()
                    }
                }
            }
        }
    }

    private suspend fun createIndividualImages(
        context: Context,
        session: DocumentSession,
        options: ExportOptions,
        exportDir: File,
        timestamp: String
    ): List<File> {
        val files = mutableListOf<File>()
        val baseTitle = sanitizeFileName(session.title)
        val ext = options.imageFormat.extension
        val quality = if (options.imageFormat == ImageFormat.PNG) 100 else options.quality.jpegQuality

        try {
            for ((index, page) in session.pages.withIndex()) {
                currentCoroutineContext().ensureActive()
                val exportBitmap = requireExportBitmap(context, page, index)
                exportBitmap.use { owned ->
                    val bmp = owned.bitmap
                    val outFile = File(exportDir, "${baseTitle}_page_${index + 1}_$timestamp.$ext")
                    files.add(outFile)
                    FileOutputStream(outFile).buffered().use { output ->
                        if (!bmp.compress(options.imageFormat.compressFormat, quality, output)) {
                            throw IOException("Failed to encode page ${index + 1}")
                        }
                    }
                    options.dpi?.let { dpi ->
                        ImageDpiMetadata.applyDpiToFile(outFile, options.imageFormat.extension, dpi)
                    }
                }
            }
            return files
        } catch (failure: Throwable) {
            files.forEach { it.delete() }
            throw failure
        }
    }

    private fun requireExportBitmap(context: Context, page: ScannedPage, index: Int): ExportPageBitmap {
        try {
            return page.openBitmapForExport(context)
                ?: throw IOException("No renderable bitmap")
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            throw IOException("Unable to render page ${index + 1}: ${failure.message ?: failure.javaClass.simpleName}", failure)
        }
    }

    /** Remove partial archives/PDFs if an encoder, stream, or storage provider fails. */
    private inline fun <T> deletePartialOutput(file: File, generate: () -> T): T =
        try {
            generate()
        } catch (failure: Throwable) {
            file.delete()
            throw failure
        }

    private fun resolvePageDimensions(bitmap: Bitmap, options: ExportOptions): Pair<Int, Int> {
        return resolvePageDimensions(bitmap.width, bitmap.height, options)
    }

    internal fun resolvePageDimensions(bitmapWidth: Int, bitmapHeight: Int, options: ExportOptions): Pair<Int, Int> {
        if (options.paperSize == PaperSize.ORIGINAL_IMAGE) {
            val dpi = options.dpi?.coerceIn(ImageDpiMetadata.MIN_PDF_DPI, ImageDpiMetadata.MAX_PDF_DPI)
            return if (dpi != null) {
                val (wPt, hPt) = com.veilframe.app.pdf.operations.PdfImageRasterBudget.resolveImageToPdfPagePoints(bitmapWidth, bitmapHeight, dpi)
                Pair(wPt.roundToInt().coerceAtLeast(1), hPt.roundToInt().coerceAtLeast(1))
            } else {
                Pair(bitmapWidth, bitmapHeight)
            }
        }

        val baseW = options.paperSize.widthPt
        val baseH = options.paperSize.heightPt

        val isLandscape = when (options.orientation) {
            Orientation.PORTRAIT -> false
            Orientation.LANDSCAPE -> true
            Orientation.AUTO -> bitmapWidth > bitmapHeight
        }

        return if (isLandscape) {
            Pair(baseH.coerceAtLeast(baseW), baseW.coerceAtMost(baseH))
        } else {
            Pair(baseW.coerceAtMost(baseH), baseH.coerceAtLeast(baseW))
        }
    }

    private fun renderBitmapToCanvas(
        canvas: Canvas,
        bitmap: Bitmap,
        pageW: Int,
        pageH: Int,
        options: ExportOptions
    ) {
        val marginPt = options.margin.marginPt.toFloat()
        val availW = (pageW - 2 * marginPt).coerceAtLeast(1f)
        val availH = (pageH - 2 * marginPt).coerceAtLeast(1f)

        val bmpW = bitmap.width.toFloat()
        val bmpH = bitmap.height.toFloat()

        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val dpi = options.dpi?.coerceIn(ImageDpiMetadata.MIN_PDF_DPI, ImageDpiMetadata.MAX_PDF_DPI)
        val drawBitmap = if (dpi != null && options.paperSize != PaperSize.ORIGINAL_IMAGE) {
            val maxPxW = kotlin.math.ceil(availW.toDouble() * dpi / 72.0).toInt().coerceAtLeast(1)
            val maxPxH = kotlin.math.ceil(availH.toDouble() * dpi / 72.0).toInt().coerceAtLeast(1)
            if (bitmap.width > maxPxW || bitmap.height > maxPxH) {
                val ratio = minOf(maxPxW.toFloat() / bitmap.width, maxPxH.toFloat() / bitmap.height)
                val nw = (bitmap.width * ratio).roundToInt().coerceAtLeast(1)
                val nh = (bitmap.height * ratio).roundToInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(bitmap, nw, nh, true)
            } else bitmap
        } else bitmap

        try {
            when (options.fit) {
                PageFit.FIT_PAGE -> {
                    val scale = (availW / bmpW).coerceAtMost(availH / bmpH)
                    val drawW = bmpW * scale
                    val drawH = bmpH * scale
                    val left = marginPt + (availW - drawW) / 2f
                    val top = marginPt + (availH - drawH) / 2f
                    canvas.drawBitmap(drawBitmap, null, RectF(left, top, left + drawW, top + drawH), paint)
                }
                PageFit.FILL_PAGE -> {
                    val scale = (availW / bmpW).coerceAtLeast(availH / bmpH)
                    val drawW = bmpW * scale
                    val drawH = bmpH * scale
                    val left = marginPt + (availW - drawW) / 2f
                    val top = marginPt + (availH - drawH) / 2f
                    canvas.withClip(marginPt, marginPt, marginPt + availW, marginPt + availH) {
                        drawBitmap(drawBitmap, null, RectF(left, top, left + drawW, top + drawH), paint)
                    }
                }
                PageFit.ORIGINAL -> {
                    val left = marginPt + (availW - bmpW) / 2f
                    val top = marginPt + (availH - bmpH) / 2f
                    canvas.drawBitmap(drawBitmap, null, RectF(left, top, left + bmpW, top + bmpH), paint)
                }
            }
        } finally {
            if (drawBitmap !== bitmap && !drawBitmap.isRecycled) drawBitmap.recycle()
        }
    }

    internal fun sanitizeFileName(name: String): String {
        return name.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(40)
    }
}
