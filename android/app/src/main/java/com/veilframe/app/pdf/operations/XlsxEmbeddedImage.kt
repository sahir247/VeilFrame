package com.veilframe.app.pdf.operations

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.util.Matrix
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.util.zip.ZipFile
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

internal const val XLSX_EMU_PER_PT = 12_700f
internal const val MAX_XLSX_IMAGES_PER_SHEET = 128
internal const val MAX_XLSX_IMAGE_PLACEMENTS_WORKBOOK = 2_048
internal const val MAX_XLSX_SINGLE_IMAGE_BYTES = 25L * 1024L * 1024L
internal const val MAX_XLSX_TOTAL_MEDIA_BYTES = 128L * 1024L * 1024L

enum class XlsxImageAnchorKind {
    TWO_CELL,
    ONE_CELL,
    ABSOLUTE,
}

data class XlsxImageAnchor(
    val kind: XlsxImageAnchorKind,
    val fromCol: Int = 0,
    val fromColOffEmu: Long = 0L,
    val fromRow: Int = 0,
    val fromRowOffEmu: Long = 0L,
    val toCol: Int = 0,
    val toColOffEmu: Long = 0L,
    val toRow: Int = 0,
    val toRowOffEmu: Long = 0L,
    val posXEmu: Long = 0L,
    val posYEmu: Long = 0L,
    val extCxEmu: Long = 0L,
    val extCyEmu: Long = 0L,
)

/** Normalized fractional crop insets from `<a:srcRect>` (`0f..0.95f`). */
data class XlsxImageCrop(
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 0f,
    val bottom: Float = 0f,
) {
    val isEmpty: Boolean get() = left <= 0f && top <= 0f && right <= 0f && bottom <= 0f
}

data class XlsxEmbeddedImage(
    val mediaPath: String,
    val anchor: XlsxImageAnchor,
    val printsWithSheet: Boolean = true,
    val rotationDeg: Float = 0f,
    val flipH: Boolean = false,
    val flipV: Boolean = false,
    val crop: XlsxImageCrop? = null,
    val description: String? = null,
)

/**
 * Lazily decodes and caches embedded XLSX media parts as deduplicated [PDImageXObject]s so
 * repeated logos and signatures across multi-sheet workbooks are embedded once per PDF.
 */
internal class XlsxImageCache(
    private val zip: ZipFile,
    private val pdf: PDDocument,
) : Closeable {
    private val cache = HashMap<String, PDImageXObject?>()
    private var totalReadBytes = 0L

    fun get(image: XlsxEmbeddedImage): PDImageXObject? {
        val crop = image.crop?.takeUnless { it.isEmpty }
        val key = if (crop == null) {
            image.mediaPath
        } else {
            "${image.mediaPath}|${crop.left},${crop.top},${crop.right},${crop.bottom}"
        }
        if (cache.containsKey(key)) return cache[key]
        val xObj = loadImage(image.mediaPath, crop)
        cache[key] = xObj
        return xObj
    }

    private fun loadImage(mediaPath: String, crop: XlsxImageCrop?): PDImageXObject? {
        val entry = zip.getEntry(mediaPath) ?: return null
        if (entry.size > MAX_XLSX_SINGLE_IMAGE_BYTES) {
            throw IllegalArgumentException("Embedded spreadsheet image exceeds 25 MB limit: $mediaPath")
        }
        val bytes = readBounded(entry)
        val ext = mediaPath.substringAfterLast('.', "").lowercase(java.util.Locale.ROOT)
        val isJpeg = isJpegMagic(bytes) || (ext in setOf("jpg", "jpeg") && bytes.size > 3)
        if (crop == null && isJpeg) {
            // Embed original JPEG DCT stream losslessly with zero bitmap churn.
            return runCatching { JPEGFactory.createFromByteArray(pdf, bytes) }.getOrNull()
        }
        val decoded = decodeBitmapSafely(bytes)
        if (decoded != null) {
            var working = decoded
            try {
                if (crop != null) {
                    val x = (working.width * crop.left).roundToInt().coerceIn(0, (working.width - 1).coerceAtLeast(0))
                    val y = (working.height * crop.top).roundToInt().coerceIn(0, (working.height - 1).coerceAtLeast(0))
                    val w = (working.width * (1f - crop.left - crop.right)).roundToInt()
                        .coerceIn(1, (working.width - x).coerceAtLeast(1))
                    val h = (working.height * (1f - crop.top - crop.bottom)).roundToInt()
                        .coerceIn(1, (working.height - y).coerceAtLeast(1))
                    if (w < working.width || h < working.height || x > 0 || y > 0) {
                        val cropped = Bitmap.createBitmap(working, x, y, w, h)
                        if (cropped !== working) {
                            working.recycle()
                            working = cropped
                        }
                    }
                }
                return LosslessFactory.createFromImage(pdf, working)
            } finally {
                if (!working.isRecycled) working.recycle()
            }
        }
        // Fallback for pure-JVM unit test environments where Android BitmapFactory returns null.
        return runCatching { PDImageXObject.createFromByteArray(pdf, bytes, mediaPath) }.getOrNull()
    }

    private fun readBounded(entry: java.util.zip.ZipEntry): ByteArray {
        val remaining = (MAX_XLSX_TOTAL_MEDIA_BYTES - totalReadBytes).coerceAtLeast(0L)
        val limit = minOf(MAX_XLSX_SINGLE_IMAGE_BYTES, remaining)
        if (limit <= 0L) throw IllegalArgumentException("Workbook embedded media exceeds 128 MB budget")
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        zip.getInputStream(entry).use { input ->
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (n == 0) continue
                if (out.size().toLong() + n > limit) {
                    throw IllegalArgumentException("Workbook embedded media exceeds size budget")
                }
                out.write(buf, 0, n)
            }
        }
        val bytes = out.toByteArray()
        totalReadBytes += bytes.size
        return bytes
    }

    private fun isJpegMagic(bytes: ByteArray): Boolean =
        bytes.size >= 3 &&
            (bytes[0].toInt() and 0xFF) == 0xFF &&
            (bytes[1].toInt() and 0xFF) == 0xD8 &&
            (bytes[2].toInt() and 0xFF) == 0xFF

    private fun decodeBitmapSafely(bytes: ByteArray): Bitmap? = try {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
        val maxPixels = 20_000_000L
        var sample = 1
        while ((opts.outWidth.toLong() / sample) * (opts.outHeight.toLong() / sample) > maxPixels) {
            sample *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
    } catch (_: Throwable) {
        null
    }

    override fun close() {
        cache.clear()
    }
}

internal object XlsxImagePdfRenderer {
    data class SheetRect(val x0: Float, val y0: Float, val x1: Float, val y1: Float) {
        val width: Float get() = x1 - x0
        val height: Float get() = y1 - y0
    }

    /**
     * Resolves an OOXML drawing anchor into sheet-space points `(0, 0)` at top-left of cell `A1`,
     * with `+x` rightward and `+y` downward.
     */
    fun resolveSheetRect(image: XlsxEmbeddedImage, layout: SheetLayout): SheetRect? {
        val colOffsets = FloatArray(layout.colCount + 1)
        for (c in 0 until layout.colCount) colOffsets[c + 1] = colOffsets[c] + layout.colWidths[c]
        val rowOffsets = FloatArray(layout.rowCount + 1)
        for (r in 0 until layout.rowCount) rowOffsets[r + 1] = rowOffsets[r] + layout.rowHeights[r]

        val defaultColPt = 45f
        val defaultRowPt = 15f
        fun colX(col: Int, offEmu: Long): Float {
            val base = if (col in 0..layout.colCount) {
                colOffsets[col]
            } else {
                colOffsets[layout.colCount] + (col - layout.colCount).coerceAtLeast(0) * defaultColPt
            }
            return base + offEmu / XLSX_EMU_PER_PT
        }

        fun rowY(row: Int, offEmu: Long): Float {
            val base = if (row in 0..layout.rowCount) {
                rowOffsets[row]
            } else {
                rowOffsets[layout.rowCount] + (row - layout.rowCount).coerceAtLeast(0) * defaultRowPt
            }
            return base + offEmu / XLSX_EMU_PER_PT
        }

        val a = image.anchor
        val (x0, y0, x1, y1) = when (a.kind) {
            XlsxImageAnchorKind.TWO_CELL -> {
                val fx = colX(a.fromCol, a.fromColOffEmu)
                val fy = rowY(a.fromRow, a.fromRowOffEmu)
                val tx = colX(a.toCol, a.toColOffEmu)
                val ty = rowY(a.toRow, a.toRowOffEmu)
                floatArrayOf(minOf(fx, tx), minOf(fy, ty), maxOf(fx, tx), maxOf(fy, ty))
            }
            XlsxImageAnchorKind.ONE_CELL -> {
                val fx = colX(a.fromCol, a.fromColOffEmu)
                val fy = rowY(a.fromRow, a.fromRowOffEmu)
                val w = a.extCxEmu / XLSX_EMU_PER_PT
                val h = a.extCyEmu / XLSX_EMU_PER_PT
                floatArrayOf(fx, fy, fx + w, fy + h)
            }
            XlsxImageAnchorKind.ABSOLUTE -> {
                val fx = a.posXEmu / XLSX_EMU_PER_PT
                val fy = a.posYEmu / XLSX_EMU_PER_PT
                val w = a.extCxEmu / XLSX_EMU_PER_PT
                val h = a.extCyEmu / XLSX_EMU_PER_PT
                floatArrayOf(fx, fy, fx + w, fy + h)
            }
        }
        if (!x0.isFinite() || !y0.isFinite() || !x1.isFinite() || !y1.isFinite()) return null
        if (x1 - x0 < 0.5f || y1 - y0 < 0.5f) return null
        return SheetRect(x0, y0, x1, y1)
    }

    /**
     * Draws all visible images intersecting a tile whose columns are [visibleCols] and rows are
     * [visibleRows]. Callers provide sheet-to-PDF mapping via [pdfOriginX] (left edge of first visible
     * column) and [pdfOriginY] (top edge of first visible row, `+y` upward in PDF space).
     */
    fun drawImagesForRegion(
        stream: PDPageContentStream,
        cache: XlsxImageCache,
        images: List<XlsxEmbeddedImage>,
        layout: SheetLayout,
        visibleRows: List<Int>,
        visibleCols: List<Int>,
        pdfOriginX: Float,
        pdfOriginY: Float,
        savedPrintOnly: Boolean,
        checkpoint: () -> Unit,
    ) {
        if (images.isEmpty() || visibleRows.isEmpty() || visibleCols.isEmpty()) return
        val fullColX = FloatArray(layout.colCount + 1)
        for (c in 0 until layout.colCount) fullColX[c + 1] = fullColX[c] + layout.colWidths[c]
        val fullRowY = FloatArray(layout.rowCount + 1)
        for (r in 0 until layout.rowCount) fullRowY[r + 1] = fullRowY[r] + layout.rowHeights[r]

        val firstCol = visibleCols.first()
        val lastCol = visibleCols.last()
        val firstRow = visibleRows.first()
        val lastRow = visibleRows.last()
        val tileX0 = fullColX[firstCol]
        val tileX1 = fullColX[lastCol + 1]
        val tileY0 = fullRowY[firstRow]
        val tileY1 = fullRowY[lastRow + 1]
        val fullTile = (visibleCols.size == layout.colCount && visibleRows.size == layout.rowCount)
        val clipW = (tileX1 - tileX0).coerceAtLeast(1f)
        val clipH = (tileY1 - tileY0).coerceAtLeast(1f)

        for (img in images) {
            checkpoint()
            if (savedPrintOnly && !img.printsWithSheet) continue
            val rect = resolveSheetRect(img, layout) ?: continue
            // Only cull strictly outside when printing a sub-tile; full-sheet exports retain images anchored slightly past used cells.
            if (!fullTile && (rect.x1 <= tileX0 || rect.x0 >= tileX1 || rect.y1 <= tileY0 || rect.y0 >= tileY1)) {
                continue
            }
            val xObj = cache.get(img) ?: continue
            val localX = pdfOriginX + (rect.x0 - tileX0)
            val localBottomY = pdfOriginY - (rect.y1 - tileY0)
            stream.saveGraphicsState()
            try {
                if (!fullTile) {
                    stream.addRect(pdfOriginX, pdfOriginY - clipH, clipW, clipH)
                    stream.clip()
                }
                val w = rect.width
                val h = rect.height
                if (img.rotationDeg == 0f && !img.flipH && !img.flipV) {
                    stream.drawImage(xObj, localX, localBottomY, w, h)
                } else {
                    val cx = localX + w / 2f
                    val cy = localBottomY + h / 2f
                    val rad = Math.toRadians((-img.rotationDeg).toDouble())
                    val co = cos(rad).toFloat()
                    val si = sin(rad).toFloat()
                    val sx = (if (img.flipH) -1f else 1f) * w
                    val sy = (if (img.flipV) -1f else 1f) * h
                    // Translate to center -> rotate -> scale with optional flip around center.
                    stream.transform(Matrix(co, si, -si, co, cx, cy))
                    stream.transform(Matrix(sx, 0f, 0f, sy, -sx / 2f, -sy / 2f))
                    stream.drawImage(xObj, 0f, 0f, 1f, 1f)
                }
            } finally {
                stream.restoreGraphicsState()
            }
        }
    }
}
