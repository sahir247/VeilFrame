package com.veilframe.app.pdf

import android.content.Context
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.CancellationException
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream

/**
 * Streams a generated file to a SAF destination without building a second
 * complete copy in the Java heap. Takes ownership of [file] and deletes it
 * on success, write failure, or cancellation.
 */
internal object PdfFileExport {
    private const val BUFFER_BYTES = 64 * 1024
    internal const val MAX_URI_MEMORY_BYTES = 128L * 1024L * 1024L

    internal sealed class BoundedBytesResult {
        class Success(val bytes: ByteArray) : BoundedBytesResult()
        class TooLarge(val limitBytes: Long) : BoundedBytesResult()
        class Failed(val detail: String?) : BoundedBytesResult()
    }

    fun readUriBytesBounded(
        context: Context,
        uri: Uri,
        maxBytes: Long = MAX_URI_MEMORY_BYTES
    ): BoundedBytesResult {
        return try {
            val stream = context.contentResolver.openInputStream(uri)
                ?: return BoundedBytesResult.Failed("Unable to open document stream.")
            stream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(BUFFER_BYTES)
                var total = 0L
                while (true) {
                    val read = input.read(buf)
                    if (read < 0) break
                    total += read
                    if (total > maxBytes) {
                        return BoundedBytesResult.TooLarge(maxBytes)
                    }
                    out.write(buf, 0, read)
                }
                BoundedBytesResult.Success(out.toByteArray())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("PdfFileExport", "Failed reading URI bytes for $uri", e)
            BoundedBytesResult.Failed(e.message)
        }
    }

    /**
     * Opens a SAF destination with `"wt"` truncation so overwriting an existing larger file
     * cannot leave trailing garbage bytes past EOF (e.g. corrupt PDFs). Falls back to default
     * mode only if a document provider rejects `"wt"`.
     */
    fun openTruncatingOutputStream(
        contentResolver: android.content.ContentResolver,
        destination: Uri,
    ): OutputStream {
        return try {
            contentResolver.openOutputStream(destination, "wt")
                ?: throw IOException("Unable to open destination document")
        } catch (_: IllegalArgumentException) {
            contentResolver.openOutputStream(destination)
                ?: throw IOException("Unable to open destination document")
        } catch (_: UnsupportedOperationException) {
            contentResolver.openOutputStream(destination)
                ?: throw IOException("Unable to open destination document")
        }
    }

    fun copyAndDelete(file: File, openDestination: () -> OutputStream): Long {
        try {
            if (!file.isFile || file.length() == 0L) {
                throw IOException("Generated output is missing or empty")
            }
            return openDestination().use { destination ->
                file.inputStream().buffered(BUFFER_BYTES).use { source ->
                    source.copyTo(destination, BUFFER_BYTES)
                }
            }
        } finally {
            file.delete()
        }
    }
}
