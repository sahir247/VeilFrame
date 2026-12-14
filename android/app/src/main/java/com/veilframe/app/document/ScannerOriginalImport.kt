package com.veilframe.app.document

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException

internal class ScannerImportLimitException : IOException("Full-resolution import exceeds memory or storage budget")

internal object ScannerImportBudget {
    const val MAX_ENCODED_BYTES = 128L * 1024 * 1024
    private const val MAX_PIXELS = 32_000_000L

    fun initial(maxHeap: Long): Long = (maxHeap / 4).coerceIn(0L, 128L * 1024 * 1024)

    fun accepts(width: Int, height: Int, remaining: Long): Boolean {
        if (width <= 0 || height <= 0 || remaining <= 0) return false
        val pixels = width.toLong() * height
        return pixels <= MAX_PIXELS && pixels <= remaining / 4
    }
}

/** Full-resolution admission from a single immutable staged provider read. Never downsample an original. */
internal object ScannerOriginalImport {
    suspend fun decode(context: Context, uri: Uri, remaining: Long): Bitmap? {
        if (remaining < 4) throw ScannerImportLimitException()
        val cc = currentCoroutineContext()
        val stage = File.createTempFile("scanner_import_", ".image", context.cacheDir)
        var decoded: Bitmap? = null
        var handedOff = false
        try {
            val encodedBudget = minOf(ScannerImportBudget.MAX_ENCODED_BYTES, context.cacheDir.usableSpace / 4)
            if (encodedBudget <= 0) throw ScannerImportLimitException()
            val input = context.contentResolver.openInputStream(uri) ?: return null
            input.use { source ->
                stage.outputStream().buffered().use { target ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        cc.ensureActive()
                        val count = source.read(buffer)
                        if (count < 0) break
                        if (count == 0) throw IOException("Provider returned no data")
                        if (count > encodedBudget - total) throw ScannerImportLimitException()
                        target.write(buffer, 0, count)
                        total += count
                    }
                }
            }
            cc.ensureActive()
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(stage.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            if (!ScannerImportBudget.accepts(bounds.outWidth, bounds.outHeight, remaining)) throw ScannerImportLimitException()
            val options = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inScaled = false
            }
            val result = BitmapFactory.decodeFile(stage.absolutePath, options) ?: return null
            decoded = result
            cc.ensureActive()
            if (result.width != bounds.outWidth || result.height != bounds.outHeight ||
                result.allocationByteCount.toLong() > remaining) throw ScannerImportLimitException()
            handedOff = true
            return result
        } finally {
            if (!handedOff) decoded?.takeUnless { it.isRecycled }?.recycle()
            stage.delete()
        }
    }
}
