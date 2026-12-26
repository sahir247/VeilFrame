package com.veilframe.app.pdf.operations

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.veilframe.app.media.metadata.ImageDpiMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.OutputStream
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Page sizes for PDF creation.
 */
enum class PageSize(val rectangle: PDRectangle) {
    A4(PDRectangle.A4),
    LETTER(PDRectangle.LETTER),
    LEGAL(PDRectangle.LEGAL),
    FIT_IMAGE(PDRectangle.A4) // Adjusted dynamically to image dimensions and target DPI
}

/**
 * Image formats for PDF to image conversion.
 * WebP is recommended as default for best compression-quality balance.
 */
enum class ImageFormat(val extension: String, val mimeType: String) {
    WEBP("webp", "image/webp"),
    PNG("png", "image/png"),
    JPEG("jpg", "image/jpeg")
}

/**
 * Output pixel sizing policy for PDF-to-Image exports.
 */
sealed interface PdfImageOutputSize {
    data object Original : PdfImageOutputSize
    data class ScalePercent(val percent: Int) : PdfImageOutputSize
    data class MaxEdgePx(val maxEdge: Int) : PdfImageOutputSize
    data class CustomPx(val widthPx: Int, val heightPx: Int, val keepAspect: Boolean = true) : PdfImageOutputSize
}

/** Shared geometry math & raster budget enforcement for PDF-to-Image UI preview and renderer. */
internal object PdfImageRasterBudget {
    const val MAX_EDGE_PX = 8192
    // 40 MP accommodates Letter/A4 at 600 DPI (33.7–34.8 MP) and Tabloid 11x17 at 300 DPI (16.8 MP)
    // while keeping single-page ARGB_8888 allocations bounded (~160 MB) alongside runtime RAM checks.
    const val MAX_TOTAL_PIXELS = 40_000_000L
    const val MIN_MEMORY_RESERVE_BYTES = 64L * 1024L * 1024L

    fun resolveDimensions(
        widthPt: Float,
        heightPt: Float,
        dpi: Int,
        outputSize: PdfImageOutputSize = PdfImageOutputSize.Original,
    ): Pair<Int, Int> {
        require(
            widthPt.isFinite() && heightPt.isFinite() &&
                widthPt > 0f && heightPt > 0f &&
                dpi in ImageDpiMetadata.MIN_PDF_DPI..ImageDpiMetadata.MAX_PDF_DPI,
        ) {
            "Invalid PDF image geometry or resolution (${ImageDpiMetadata.MIN_PDF_DPI}–${ImageDpiMetadata.MAX_PDF_DPI} DPI)"
        }
        // Multiply before dividing so exact rational sizes (e.g. 792 * 150 / 72 = 1650) never round up to 1651.
        val baseW = ceil(widthPt.toDouble() * dpi.toDouble() / 72.0).coerceAtLeast(1.0)
        val baseH = ceil(heightPt.toDouble() * dpi.toDouble() / 72.0).coerceAtLeast(1.0)
        val aspect = widthPt.toDouble() / heightPt.toDouble()
        val (rawW, rawH) = when (outputSize) {
            PdfImageOutputSize.Original -> baseW to baseH
            is PdfImageOutputSize.ScalePercent -> {
                require(outputSize.percent in 10..400) { "Scale percentage must be between 10% and 400%" }
                val factor = outputSize.percent / 100.0
                (baseW * factor).roundToInt().coerceAtLeast(1).toDouble() to
                    (baseH * factor).roundToInt().coerceAtLeast(1).toDouble()
            }
            is PdfImageOutputSize.MaxEdgePx -> {
                require(outputSize.maxEdge in 64..MAX_EDGE_PX) { "Max edge must be between 64 and $MAX_EDGE_PX px" }
                val maxBase = maxOf(baseW, baseH)
                val factor = outputSize.maxEdge.toDouble() / maxBase
                (baseW * factor).roundToInt().coerceAtLeast(1).toDouble() to
                    (baseH * factor).roundToInt().coerceAtLeast(1).toDouble()
            }
            is PdfImageOutputSize.CustomPx -> {
                require(outputSize.widthPx in 16..MAX_EDGE_PX && outputSize.heightPx in 16..MAX_EDGE_PX) {
                    "Custom dimensions must be between 16 and $MAX_EDGE_PX px"
                }
                if (!outputSize.keepAspect) {
                    outputSize.widthPx.toDouble() to outputSize.heightPx.toDouble()
                } else {
                    val fitW = outputSize.widthPx.toDouble()
                    val fitH = outputSize.heightPx.toDouble()
                    if (fitW / fitH > aspect) {
                        (fitH * aspect).roundToInt().coerceAtLeast(1).toDouble() to fitH
                    } else {
                        fitW to (fitW / aspect).roundToInt().coerceAtLeast(1).toDouble()
                    }
                }
            }
        }
        val w = rawW.toInt()
        val h = rawH.toInt()
        val pixels = w.toLong() * h
        require(w in 1..MAX_EDGE_PX && h in 1..MAX_EDGE_PX && pixels <= MAX_TOTAL_PIXELS) {
            val mp = String.format(java.util.Locale.US, "%.1f", pixels / 1_000_000.0)
            "Output ${w}×${h} px (${mp} MP) exceeds the ${MAX_TOTAL_PIXELS / 1_000_000L} MP raster budget; lower DPI or size"
        }
        return w to h
    }

    /**
     * Validate every selected page box against [MAX_EDGE_PX] and [MAX_TOTAL_PIXELS].
     * Returns the worst-case (largest pixel area) dimensions across selected pages.
     */
    fun validateAllSelectedPages(
        pageBoxesPt: List<Pair<Float, Float>>,
        selectedPages: List<Int>?,
        dpi: Int,
        outputSize: PdfImageOutputSize = PdfImageOutputSize.Original,
    ): Result<Pair<Int, Int>> = runCatching {
        require(pageBoxesPt.isNotEmpty()) { "No PDF page dimensions available" }
        val pages = selectedPages ?: (1..pageBoxesPt.size).toList()
        require(pages.isNotEmpty()) { "Select at least one page to export" }
        var largest = 0 to 0
        var largestArea = -1L
        for (pageNum in pages) {
            require(pageNum in 1..pageBoxesPt.size) { "Page $pageNum is out of range (1–${pageBoxesPt.size})" }
            val (wPt, hPt) = pageBoxesPt[pageNum - 1]
            val dims = try {
                resolveDimensions(wPt, hPt, dpi, outputSize)
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException("Page $pageNum: ${e.message}", e)
            }
            val area = dims.first.toLong() * dims.second
            if (area > largestArea) {
                largestArea = area
                largest = dims
            }
        }
        largest
    }

    /**
     * Guard against native-heap exhaustion on low-RAM devices when rasterizing large (e.g. 600 DPI) pages.
     * Android 8+ backs ARGB_8888 bitmap pixels in native memory, so callers pass [ActivityManager.MemoryInfo.availMem].
     */
    fun requireMemoryHeadroom(widthPx: Int, heightPx: Int, availableBytes: Long) {
        require(widthPx > 0 && heightPx > 0) { "Invalid bitmap dimensions" }
        val neededBytes = widthPx.toLong() * heightPx * 4L
        val requiredAvailable = neededBytes * 2L + MIN_MEMORY_RESERVE_BYTES
        if (availableBytes >= 0L && availableBytes < requiredAvailable) {
            val needMb = requiredAvailable / (1024L * 1024L)
            val availMb = availableBytes / (1024L * 1024L)
            throw IllegalStateException(
                "Output ${widthPx}×${heightPx} px needs ~${needMb} MB free memory (~${availMb} MB available); lower DPI or size",
            )
        }
    }

    fun requireFits(
        widthPt: Float,
        heightPt: Float,
        dpi: Int,
        outputSize: PdfImageOutputSize = PdfImageOutputSize.Original,
    ) {
        resolveDimensions(widthPt, heightPt, dpi, outputSize)
    }

    /** Compute PDF page rectangle in points for [PageSize.FIT_IMAGE] at [dpi]. */
    fun resolveImageToPdfPagePoints(bitmapWidth: Int, bitmapHeight: Int, dpi: Int): Pair<Float, Float> {
        require(bitmapWidth > 0 && bitmapHeight > 0) { "Invalid image dimensions" }
        require(dpi in ImageDpiMetadata.MIN_PDF_DPI..ImageDpiMetadata.MAX_PDF_DPI) {
            "DPI must be between ${ImageDpiMetadata.MIN_PDF_DPI} and ${ImageDpiMetadata.MAX_PDF_DPI}"
        }
        val rawW = bitmapWidth * 72f / dpi.toFloat()
        val rawH = bitmapHeight * 72f / dpi.toFloat()
        val maxPt = 14400f
        return if (rawW > maxPt || rawH > maxPt) {
            val scale = maxPt / maxOf(rawW, rawH)
            (rawW * scale).coerceAtLeast(1f) to (rawH * scale).coerceAtLeast(1f)
        } else {
            rawW.coerceAtLeast(1f) to rawH.coerceAtLeast(1f)
        }
    }
}

/**
 * Handles image to PDF and PDF to image conversion operations.
 */
class ImageConverter {
    /** One bounded, oriented source image at a time. Alpha is never discarded. */
    suspend fun imagesToPdf(
        context: Context,
        imageUris: List<Uri>,
        outputStream: OutputStream,
        pageSize: PageSize = PageSize.A4,
        quality: Int = 85,
        dpi: Int = 72,
        onProgress: (Float) -> Unit = {},
    ): Result<Int> = withContext(Dispatchers.IO) {
        try {
            require(imageUris.size in 1..10_000 && quality in 1..100) { "Invalid image count or quality" }
            require(dpi in ImageDpiMetadata.MIN_PDF_DPI..ImageDpiMetadata.MAX_PDF_DPI) {
                "DPI must be between ${ImageDpiMetadata.MIN_PDF_DPI} and ${ImageDpiMetadata.MAX_PDF_DPI}"
            }
            PDDocument(MemoryUsageSetting.setupTempFileOnly()).use { document ->
                imageUris.forEachIndexed { index, uri ->
                    ensureActive()
                    MergeImageSource.open(context, uri).use { source ->
                        val bitmap = source.decode()
                        try {
                            addImageAsPage(document, bitmap, pageSize, quality, dpi)
                        } finally {
                            bitmap.recycle()
                        }
                    }
                    onProgress((index + 1).toFloat() / imageUris.size)
                }
                exportVerifiedPdf(context, document, imageUris.size) {
                    object : java.io.FilterOutputStream(outputStream) {
                        override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
                        override fun close() = flush()
                    }
                }
            }
            Result.success(imageUris.size)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: OutOfMemoryError) {
            Result.failure(IllegalStateException("Image conversion exceeded available memory", failure))
        } catch (failure: Exception) {
            Result.failure(failure)
        }
    }

    /**
     * Render one RGB bitmap per requested page using Android's PDFium-backed [PdfRenderer]
     * (honors PDF `re W n` clipping paths, which PDFBox-Android 2.0.27 `PageDrawer.endPath()` drops).
     * The callback borrows the bitmap until it returns.
     */
    suspend fun pdfToImages(
        context: Context,
        inputUri: Uri,
        format: ImageFormat = ImageFormat.PNG,
        dpi: Int = ImageDpiMetadata.DEFAULT_PDF_DPI,
        pageNumbers: List<Int>? = null,
        outputSize: PdfImageOutputSize = PdfImageOutputSize.Original,
        outputCallback: suspend (pageNumber: Int, bitmap: Bitmap) -> Unit,
        onProgress: (Float) -> Unit = {},
    ): Result<Int> = withContext(Dispatchers.IO) {
        var stagedFile: File? = null
        var pfd: ParcelFileDescriptor? = null
        var renderer: PdfRenderer? = null
        try {
            require(dpi in ImageDpiMetadata.MIN_PDF_DPI..ImageDpiMetadata.MAX_PDF_DPI) {
                "Unsupported image export DPI (${ImageDpiMetadata.MIN_PDF_DPI}–${ImageDpiMetadata.MAX_PDF_DPI})"
            }
            val fileForRenderer = if (inputUri.scheme == "file" && inputUri.path != null) {
                File(requireNotNull(inputUri.path)).also {
                    if (!it.isFile) throw IOException("Input PDF file missing")
                }
            } else {
                val temp = File.createTempFile("pdf_to_img_src_", ".pdf", context.cacheDir)
                stagedFile = temp
                val input = context.contentResolver.openInputStream(inputUri)
                    ?: throw IOException("Cannot open input PDF")
                input.use { src -> temp.outputStream().buffered().use { dst -> src.copyTo(dst) } }
                temp
            }
            pfd = ParcelFileDescriptor.open(fileForRenderer, ParcelFileDescriptor.MODE_READ_ONLY)
            renderer = PdfRenderer(pfd)
            // PdfRenderer owns the ParcelFileDescriptor after construction.
            pfd = null

            val total = renderer.pageCount
            require(total in 1..10_000) { "Unsupported PDF page count" }
            val pages = pageNumbers ?: (1..total).toList()
            require(
                pages.isNotEmpty() && pages.size <= total && pages.toSet().size == pages.size &&
                    pages.all { it in 1..total },
            ) { "Invalid or duplicate page numbers" }

            val availMemBytes = runCatching {
                val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                val info = ActivityManager.MemoryInfo()
                if (am != null) {
                    am.getMemoryInfo(info)
                    info.availMem
                } else -1L
            }.getOrDefault(-1L)

            if (pages.size == 1) {
                // Single-page fast path: open the PDFium page once for both validation and rendering.
                val pageNum = pages[0]
                ensureActive()
                renderer.openPage(pageNum - 1).use { page ->
                    val (targetW, targetH) = PdfImageRasterBudget.resolveDimensions(
                        widthPt = page.width.toFloat(),
                        heightPt = page.height.toFloat(),
                        dpi = dpi,
                        outputSize = outputSize,
                    )
                    PdfImageRasterBudget.requireMemoryHeadroom(targetW, targetH, availMemBytes)
                    val bitmap = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                    try {
                        bitmap.eraseColor(Color.WHITE)
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        ensureActive()
                        require(
                            !bitmap.isRecycled &&
                                bitmap.width in 1..PdfImageRasterBudget.MAX_EDGE_PX &&
                                bitmap.height in 1..PdfImageRasterBudget.MAX_EDGE_PX &&
                                bitmap.width.toLong() * bitmap.height <= PdfImageRasterBudget.MAX_TOTAL_PIXELS,
                        ) { "Renderer exceeded admitted geometry" }
                        outputCallback(pageNum, bitmap)
                    } finally {
                        if (!bitmap.isRecycled) bitmap.recycle()
                    }
                }
                onProgress(1f)
            } else {
                // Multi-page: admit every requested page box before emitting the first image,
                // reporting fractional progress so the bar moves during admission.
                val targetDims = ArrayList<Pair<Int, Int>>(pages.size)
                for ((index, pageNum) in pages.withIndex()) {
                    ensureActive()
                    renderer.openPage(pageNum - 1).use { page ->
                        val dims = try {
                            PdfImageRasterBudget.resolveDimensions(
                                widthPt = page.width.toFloat(),
                                heightPt = page.height.toFloat(),
                                dpi = dpi,
                                outputSize = outputSize,
                            )
                        } catch (e: IllegalArgumentException) {
                            throw IllegalArgumentException("Page $pageNum: ${e.message}", e)
                        }
                        PdfImageRasterBudget.requireMemoryHeadroom(dims.first, dims.second, availMemBytes)
                        targetDims += dims
                    }
                    onProgress(0.05f * (index + 1).toFloat() / pages.size)
                }

                for ((index, pageNum) in pages.withIndex()) {
                    ensureActive()
                    val (targetW, targetH) = targetDims[index]
                    renderer.openPage(pageNum - 1).use { page ->
                        val bitmap = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                        try {
                            bitmap.eraseColor(Color.WHITE)
                            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            ensureActive()
                            require(
                                !bitmap.isRecycled &&
                                    bitmap.width in 1..PdfImageRasterBudget.MAX_EDGE_PX &&
                                    bitmap.height in 1..PdfImageRasterBudget.MAX_EDGE_PX &&
                                    bitmap.width.toLong() * bitmap.height <= PdfImageRasterBudget.MAX_TOTAL_PIXELS,
                            ) { "Renderer exceeded admitted geometry" }
                            outputCallback(pageNum, bitmap)
                        } finally {
                            if (!bitmap.isRecycled) bitmap.recycle()
                        }
                    }
                    onProgress(0.05f + 0.95f * (index + 1).toFloat() / pages.size)
                }
            }
            Result.success(pages.size)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: OutOfMemoryError) {
            Result.failure(IllegalStateException("Page rasterization exceeded available memory; lower DPI or size", failure))
        } catch (failure: Exception) {
            Result.failure(failure)
        } finally {
            try { renderer?.close() } catch (_: Exception) {}
            try { pfd?.close() } catch (_: Exception) {}
            stagedFile?.delete()
        }
    }

    private fun addImageAsPage(
        document: PDDocument,
        bitmap: Bitmap,
        pageSize: PageSize,
        quality: Int,
        dpi: Int,
    ) {
        val rect = if (pageSize == PageSize.FIT_IMAGE) {
            val (wPt, hPt) = PdfImageRasterBudget.resolveImageToPdfPagePoints(bitmap.width, bitmap.height, dpi)
            PDRectangle(wPt, hPt)
        } else {
            pageSize.rectangle
        }
        val page = PDPage(rect)
        document.addPage(page)

        // Downsample oversized photos on fixed paper sizes to respect target DPI (never upscale).
        val targetBitmap = if (pageSize != PageSize.FIT_IMAGE) {
            val maxPxW = ceil(rect.width.toDouble() * dpi / 72.0).toInt().coerceAtLeast(1)
            val maxPxH = ceil(rect.height.toDouble() * dpi / 72.0).toInt().coerceAtLeast(1)
            if (bitmap.width > maxPxW || bitmap.height > maxPxH) {
                val ratio = minOf(maxPxW.toFloat() / bitmap.width, maxPxH.toFloat() / bitmap.height)
                val nw = (bitmap.width * ratio).roundToInt().coerceAtLeast(1)
                val nh = (bitmap.height * ratio).roundToInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(bitmap, nw, nh, true)
            } else {
                bitmap
            }
        } else {
            bitmap
        }
        try {
            val image = if (!targetBitmap.hasAlpha() &&
                (quality < 98 || targetBitmap.width.toLong() * targetBitmap.height > 1024L * 1024)
            ) {
                JPEGFactory.createFromImage(document, targetBitmap, quality / 100f)
            } else {
                LosslessFactory.createFromImage(document, targetBitmap)
            }
            val scale = minOf(rect.width / targetBitmap.width, rect.height / targetBitmap.height)
            val w = targetBitmap.width * scale
            val h = targetBitmap.height * scale
            PDPageContentStream(document, page).use {
                it.drawImage(image, (rect.width - w) / 2f, (rect.height - h) / 2f, w, h)
            }
        } finally {
            if (targetBitmap !== bitmap && !targetBitmap.isRecycled) {
                targetBitmap.recycle()
            }
        }
    }
}
