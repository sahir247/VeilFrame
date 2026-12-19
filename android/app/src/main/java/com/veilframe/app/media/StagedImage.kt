package com.veilframe.app.media

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException

/** One immutable provider read, bounded on disk. Caller owns the returned file. */
internal object StagedImage {
    class LimitExceeded : IOException("Encoded image exceeds scratch budget")
    private const val MAX_BYTES = 128L * 1024 * 1024

    suspend fun copy(context: Context, uri: Uri): File? {
        val cc = currentCoroutineContext()
        val stage = File.createTempFile("vf_image_stage_", ".image", context.cacheDir)
        var delivered = false
        try {
            val budget = minOf(MAX_BYTES, context.cacheDir.usableSpace / 4)
            if (budget <= 0) throw LimitExceeded()
            val input = context.contentResolver.openInputStream(uri) ?: return null
            input.use { source ->
                stage.outputStream().buffered().use { target ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        cc.ensureActive()
                        val count = source.read(buffer)
                        cc.ensureActive() // provider reads may block through cancellation
                        if (count < 0) break
                        if (count == 0) throw IOException("Provider returned no data")
                        if (count > budget - total) throw LimitExceeded()
                        target.write(buffer, 0, count)
                        cc.ensureActive()
                        total += count
                    }
                    if (total == 0L) return null
                }
            }
            cc.ensureActive()
            delivered = true
            return stage
        } finally {
            if (!delivered) stage.delete()
        }
    }
}
