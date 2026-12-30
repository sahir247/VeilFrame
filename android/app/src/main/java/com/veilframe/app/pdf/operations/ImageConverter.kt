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
import kotlinx.coroutines.currentCoroutineContext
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
    // The bitmap callback and Android's WebP encoder require a complete page.
    const val MAX_TOTAL_PIXELS = 40_000_000L
    private const val MAX_STREAM_EDGE = 10_240
    private const val MAX_STREAM_PIXELS = 72_000_000L
    private const val MAX_BAND_BYTES = 8 * 1024 * 1024
    const val MIN_MEMORY_RESERVE_BYTES = 64L * 1024L * 1024L

    // A null format means the caller borrows a whole bitmap, regardless of its eventual codec.
    private fun streams(format: ImageFormat?) = format == ImageFormat.PNG || format == ImageFormat.JPEG

    fun maxEdge(format: ImageFormat?) = if (streams(format)) MAX_STREAM_EDGE else MAX_EDGE_PX

    fun rasterRows(width: Int, height: Int, format: ImageFormat?): Int =
        if (streams(format)) minOf(height, MAX_BAND_BYTES / (width * 4)) else height

    fun resolveDimensions(
        widthPt: Float,
        heightPt: Float,
        dpi: Int,
        outputSize: PdfImageOutputSize = PdfImageOutputSize.Original,
        fileFormat: ImageFormat? = null,
    ): Pair<Int, Int> {
        val edgeLimit = maxEdge(fileFormat)
        val pixelLimit = if (streams(fileFormat)) MAX_STREAM_PIXELS else MAX_TOTAL_PIXELS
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
                require(outputSize.maxEdge in 64..edgeLimit) { "Max edge must be between 64 and $edgeLimit px" }
                val maxBase = maxOf(baseW, baseH)
                val factor = outputSize.maxEdge.toDouble() / maxBase
                (baseW * factor).roundToInt().coerceAtLeast(1).toDouble() to
                    (baseH * factor).roundToInt().coerceAtLeast(1).toDouble()
            }
            is PdfImageOutputSize.CustomPx -> {
                require(outputSize.widthPx in 16..edgeLimit && outputSize.heightPx in 16..edgeLimit) {
                    "Custom dimensions must be between 16 and $edgeLimit px"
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
        require(w in 1..edgeLimit && h in 1..edgeLimit && pixels <= pixelLimit) {
            val alternative = if (fileFormat == ImageFormat.WEBP && maxOf(w, h) <= MAX_STREAM_EDGE && pixels <= MAX_STREAM_PIXELS) {
                "Choose PNG or JPEG to keep this resolution"
            } else {
                "Lower the DPI or output size"
            }
            "Output ${w}×${h} px exceeds the ${pixelLimit / 1_000_000L} MP or $edgeLimit px limit. $alternative"
        }
        return w to h
    }

    /**
     * Validate every selected page box against the chosen encoder’s limits.
     * Returns the worst-case (largest pixel area) dimensions across selected pages.
     */
    fun validateAllSelectedPages(
        pageBoxesPt: List<Pair<Float, Float>>,
        selectedPages: List<Int>?,
        dpi: Int,
        outputSize: PdfImageOutputSize = PdfImageOutputSize.Original,
        fileFormat: ImageFormat? = null,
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
                resolveDimensions(wPt, hPt, dpi, outputSize, fileFormat)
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
    fun requireMemoryHeadroom(
        widthPx: Int,
        heightPx: Int,
        availableBytes: Long,
        fileFormat: ImageFormat? = null,
        lowRam: Boolean = false,
    ) {
        require(widthPx in 1..maxEdge(fileFormat) && heightPx in 1..maxEdge(fileFormat)) { "Invalid bitmap dimensions" }
        val neededBytes = widthPx.toLong() * rasterRows(widthPx, heightPx, fileFormat) * 4L
        // A large WebP needs both the full bitmap and native encoder scratch space.
        // Do not rely on the system-wide free count alone on a low-RAM device.
        if (fileFormat == ImageFormat.WEBP && (lowRam || availableBytes < 0) && neededBytes > 64L * 1024 * 1024) {
            throw IllegalStateException("This WebP page needs too much memory. Choose PNG or JPEG to keep this resolution")
        }
        val requiredAvailable = neededBytes * 2L + MIN_MEMORY_RESERVE_BYTES
        if (availableBytes >= 0L && availableBytes < requiredAvailable) {
            val needMb = requiredAvailable / (1024L * 1024L)
            val availMb = availableBytes / (1024L * 1024L)
            throw IllegalStateException(
                "Output ${widthPx}×${heightPx} px needs ~${needMb} MB free memory (~${availMb} MB available). " +
                    if (fileFormat == ImageFormat.WEBP) "Choose PNG or JPEG, or lower the DPI" else "Free memory or lower the DPI",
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
        previewedHashes: Map<Uri, String> = emptyMap(),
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
                        previewedHashes[uri]?.let { hash ->
                            check(hash == source.sha256) { "Image ${index + 1} changed. Preview it again before exporting." }
                        }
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
    ): Result<Int> = renderPages(context, inputUri, dpi, pageNumbers, outputSize, null, onProgress) { number, page, w, h ->
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.WHITE)
            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            currentCoroutineContext().ensureActive()
            outputCallback(number, bitmap)
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    /** The caller owns the destination directory, including cleanup on cancellation. */
    internal suspend fun pdfToImageFiles(
        context: Context,
        inputUri: Uri,
        format: ImageFormat,
        dpi: Int,
        pageNumbers: List<Int>?,
        outputSize: PdfImageOutputSize,
        destination: (Int) -> File,
        onEncoded: suspend (Int, File) -> Unit,
        pageBoxesPt: List<Pair<Float, Float>> = emptyList(),
    ): Result<Int> = renderPages(context, inputUri, dpi, pageNumbers, outputSize, format, {}, pageBoxesPt) { number, page, w, h ->
        val file = destination(number)
        val job = currentCoroutineContext()
        PdfPageImageEncoder.write(file, format, dpi, w, h, page.width, page.height, { job.ensureActive() }) { bitmap, matrix ->
            page.render(bitmap, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        }
        job.ensureActive()
        onEncoded(number, file)
    }

    private suspend fun renderPages(
        context: Context,
        inputUri: Uri,
        dpi: Int,
        pageNumbers: List<Int>?,
        outputSize: PdfImageOutputSize,
        fileFormat: ImageFormat?,
        onProgress: (Float) -> Unit,
        pageBoxesPt: List<Pair<Float, Float>> = emptyList(),
        render: suspend (Int, PdfRenderer.Page, Int, Int) -> Unit,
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
            require(pageBoxesPt.isEmpty() || pageBoxesPt.size == total) { "PDF renderer page count changed" }
            val pages = pageNumbers ?: (1..total).toList()
            require(
                pages.isNotEmpty() && pages.size <= total && pages.toSet().size == pages.size &&
                    pages.all { it in 1..total },
            ) { "Invalid or duplicate page numbers" }

            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            fun admit(number: Int, page: PdfRenderer.Page): Pair<Int, Int> {
                // PdfRenderer rounds points to integers. Use the inspected crop box
                // for output dimensions so the UI and encoder agree at high DPI.
                val box = pageBoxesPt.getOrNull(number - 1)
                val dims = try {
                    PdfImageRasterBudget.resolveDimensions(
                        box?.first ?: page.width.toFloat(), box?.second ?: page.height.toFloat(), dpi, outputSize, fileFormat,
                    )
                } catch (e: IllegalArgumentException) {
                    throw IllegalArgumentException("Page $number: ${e.message}", e)
                }
                val info = am?.let { manager ->
                    runCatching { ActivityManager.MemoryInfo().also(manager::getMemoryInfo) }.getOrNull()
                }
                val available = info?.let { (it.availMem - it.threshold).coerceAtLeast(0L) } ?: -1L
                PdfImageRasterBudget.requireMemoryHeadroom(
                    dims.first, dims.second, available, fileFormat, am?.isLowRamDevice == true,
                )
                return dims
            }

            // Preflight the full selection before any output. Recheck memory at each
            // allocation because an earlier page may have taken seconds to encode.
            val preflight = if (pages.size > 1) 0.05f else 0f
            if (pages.size > 1) {
                for ((index, number) in pages.withIndex()) {
                    ensureActive()
                    renderer.openPage(number - 1).use { admit(number, it) }
                    onProgress(preflight * (index + 1) / pages.size)
                }
            }
            for ((index, number) in pages.withIndex()) {
                ensureActive()
                renderer.openPage(number - 1).use { page ->
                    val (w, h) = admit(number, page)
                    render(number, page, w, h)
                }
                onProgress(preflight + (1f - preflight) * (index + 1) / pages.size)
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
