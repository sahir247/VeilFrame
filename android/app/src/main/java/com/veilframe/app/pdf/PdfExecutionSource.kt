package com.veilframe.app.pdf

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Locale

/** One verified, privately owned copy. Never reopen the mutable provider URI during execution. */
internal class PdfExecutionSource private constructor(private val file: File) : Closeable {
    val uri: Uri get() = Uri.fromFile(file)
    val sizeBytes: Long get() = file.length()
    override fun close() { file.delete() }

    companion object {
        internal fun copyVerified(input: InputStream, output: OutputStream, expected: String,
            maxBytes: Long, checkpoint: () -> Unit = {}) {
            require(expected.length == 64 && expected.all { it in '0'..'9' || it in 'a'..'f' })
            require(maxBytes > 0)
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                checkpoint()
                val n = input.read(buffer)
                if (n < 0) break
                if (n == 0) throw IOException("PDF source stopped making read progress")
                if (n.toLong() > maxBytes - total) throw IOException("Not enough temporary storage for PDF verification")
                total += n
                digest.update(buffer, 0, n)
                output.write(buffer, 0, n)
            }
            checkpoint()
            val hash = digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }
            if (total == 0L || hash != expected) throw IOException("PDF changed since inspection; select it again")
        }

        suspend fun hash(context: Context, uri: Uri): String {
            val owner = currentCoroutineContext()
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            val input = context.contentResolver.openInputStream(uri) ?: throw IOException("Cannot open PDF")
            input.use { source ->
                while (true) {
                    owner.ensureActive()
                    val n = source.read(buffer)
                    if (n < 0) break
                    if (n == 0) throw IOException("PDF source stopped making read progress")
                    total += n
                    digest.update(buffer, 0, n)
                }
            }
            if (total == 0L) throw IOException("Selected PDF is empty")
            return digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }
        }

        suspend fun open(context: Context, uri: Uri, expected: String): PdfExecutionSource {
            val owner = currentCoroutineContext()
            val file = File.createTempFile("quick_source_", ".pdf", context.cacheDir)
            var adopted = false
            try {
                // Reserve at least half the currently available space for parsing and output.
                val maximum = context.cacheDir.usableSpace / 2
                val input = context.contentResolver.openInputStream(uri) ?: throw IOException("Cannot open PDF")
                input.use { source ->
                    file.outputStream().buffered().use { output ->
                        copyVerified(source, output, expected, maximum) { owner.ensureActive() }
                    }
                }
                owner.ensureActive()
                return PdfExecutionSource(file).also { adopted = true }
            } finally {
                if (!adopted) file.delete()
            }
        }
    }
}
