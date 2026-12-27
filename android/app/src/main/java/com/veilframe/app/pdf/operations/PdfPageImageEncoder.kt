package com.veilframe.app.pdf.operations

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import com.veilframe.app.media.compression.StreamingJpeg
import com.veilframe.app.media.compression.StreamingRgbaPng
import com.veilframe.app.media.metadata.ImageDpiMetadata
import java.io.File

/** Encode the selected page at its requested resolution without a page-sized RGB copy. */
internal object PdfPageImageEncoder {
    // Clip a few rows beyond the seam so antialiasing near a band edge has context.
    private const val OVERLAP = 4

    fun write(
        file: File,
        format: ImageFormat,
        dpi: Int,
        width: Int,
        height: Int,
        pageWidth: Int,
        pageHeight: Int,
        checkpoint: () -> Unit,
        render: (Bitmap, Matrix?) -> Unit,
    ) {
        val rows = PdfImageRasterBudget.rasterRows(width, height, format)
        checkpoint()
        val bitmap = Bitmap.createBitmap(width, rows, Bitmap.Config.ARGB_8888)
        try {
            if (format == ImageFormat.WEBP) {
                bitmap.eraseColor(Color.WHITE)
                render(bitmap, null)
                checkpoint()
                file.outputStream().buffered().use { out ->
                    check(bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSY, 90, out)) { "WebP encoding failed" }
                }
            } else {
                val transform = Matrix()
                var top = 0
                var end = 0
                fun readRow(y: Int, pixels: IntArray) {
                    if (y >= end) {
                        // All bands use one page-to-output transform. Change only the
                        // integer vertical offset, including on the last partial band.
                        top = (y - OVERLAP).coerceIn(0, height - rows)
                        end = if (top + rows == height) height else top + rows - OVERLAP
                        transform.setScale(width.toFloat() / pageWidth, height.toFloat() / pageHeight)
                        transform.postTranslate(0f, -top.toFloat())
                        bitmap.eraseColor(Color.WHITE)
                        render(bitmap, transform)
                        checkpoint()
                    }
                    bitmap.getPixels(pixels, 0, width, 0, y - top, width, 1)
                }
                if (format == ImageFormat.PNG) {
                    file.outputStream().buffered().use { out ->
                        StreamingRgbaPng.write(out, width, height, dpi, checkpoint, ::readRow)
                    }
                } else {
                    StreamingJpeg.write(file, width, height, 92, checkpoint, ::readRow)
                }
            }
        } finally {
            bitmap.recycle()
        }
        checkpoint()
        // StreamingRgbaPng writes pHYs directly. Repatching would load the PNG into memory.
        if (format != ImageFormat.PNG) {
            check(ImageDpiMetadata.applyDpiToFile(file, format.extension, dpi)) { "Could not record image resolution" }
        }
        check(file.length() > 0) { "Empty page image" }
    }
}
