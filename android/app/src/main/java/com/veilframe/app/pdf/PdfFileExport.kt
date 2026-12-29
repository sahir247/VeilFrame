package com.veilframe.app.pdf

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.CancellationException
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/**
 * Streams a generated file to a SAF destination without building a second
 * complete copy in the Java heap, verifying destination length and SHA-256
 * on readback where supported (S03).
 */
internal object PdfFileExport {
    private const val BUFFER_BYTES = 64 * 1024
    internal const val MAX_URI_MEMORY_BYTES = 128L * 1024L * 1024L

    internal sealed class BoundedBytesResult {
        class Success(val bytes: ByteArray) : BoundedBytesResult()
        class TooLarge(val limitBytes: Long) : BoundedBytesResult()
        class Failed(val detail: String?) : BoundedBytesResult()
    }

    internal sealed class VerifiedWriteResult {
        data class Verified(val bytesWritten: Long, val sha256Hex: String) : VerifiedWriteResult()
        data class Unverified(val bytesWritten: Long, val sha256Hex: String, val reason: String) : VerifiedWriteResult()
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
                    if (read == 0) return BoundedBytesResult.Failed("Document stream stopped producing bytes.")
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
     * cannot leave trailing garbage bytes past EOF (e.g. corrupt PDFs).
     */
    fun openTruncatingOutputStream(
        contentResolver: ContentResolver,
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

    internal fun digestFile(file: File, checkActive: () -> Unit = {}): Pair<Long, ByteArray> {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(BUFFER_BYTES)
        var total = 0L
        file.inputStream().buffered(BUFFER_BYTES).use { input ->
            while (true) {
                checkActive()
                val n = input.read(buf)
                if (n < 0) break
                if (n == 0) throw IOException("Source stream stopped producing bytes.")
                digest.update(buf, 0, n)
                total += n
            }
        }
        return total to digest.digest()
    }

    internal fun verifyStreamMatches(
        input: InputStream,
        expectedBytes: Long,
        expectedDigest: ByteArray,
        checkActive: () -> Unit = {},
    ): Boolean {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(BUFFER_BYTES)
        var total = 0L
        while (true) {
            checkActive()
            val n = input.read(buf)
            if (n < 0) break
            if (n == 0) return false
            total += n
            if (total > expectedBytes) return false
            digest.update(buf, 0, n)
        }
        return total == expectedBytes && MessageDigest.isEqual(expectedDigest, digest.digest())
    }

    /**
     * Write [file] to [destination] via custom stream callbacks, verify length and SHA-256
     * by reopening the destination where supported, and preserve [file] on failure/mismatch (S03).
     */
    internal fun writeAndVerify(
        file: File,
        openOutput: () -> OutputStream,
        openReadback: () -> InputStream?,
        deleteOnVerified: Boolean = true,
        checkActive: () -> Unit = {},
    ): VerifiedWriteResult {
        if (!file.isFile || file.length() == 0L) {
            throw IOException("Generated output is missing or empty")
        }
        val (expectedBytes, expectedDigest) = digestFile(file, checkActive)
        val expectedHex = expectedDigest.joinToString("") { "%02x".format(it) }
        if (expectedBytes <= 0L) {
            throw IOException("Generated output is empty")
        }
        var written = 0L
        openOutput().use { destination ->
            file.inputStream().buffered(BUFFER_BYTES).use { source ->
                val buf = ByteArray(BUFFER_BYTES)
                while (true) {
                    checkActive()
                    val n = source.read(buf)
                    if (n < 0) break
                    if (n == 0) throw IOException("Source stream stopped producing bytes.")
                    destination.write(buf, 0, n)
                    written += n
                }
            }
            destination.flush()
        }
        if (written != expectedBytes) {
            throw IOException("Short write: expected $expectedBytes bytes, wrote $written")
        }
        checkActive()
        val readbackStream = try {
            openReadback()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            return VerifiedWriteResult.Unverified(
                bytesWritten = written,
                sha256Hex = expectedHex,
                reason = e.message ?: "Readback denied by provider",
            )
        }
        if (readbackStream == null) {
            return VerifiedWriteResult.Unverified(
                bytesWritten = written,
                sha256Hex = expectedHex,
                reason = "Provider did not allow readback verification",
            )
        }
        val matches = try {
            readbackStream.use { input ->
                verifyStreamMatches(input, expectedBytes, expectedDigest, checkActive)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            return VerifiedWriteResult.Unverified(
                bytesWritten = written,
                sha256Hex = expectedHex,
                reason = e.message ?: "Readback failed",
            )
        }
        if (!matches) {
            throw IOException(
                "Destination verification failed: written bytes or digest did not match (expected $expectedBytes bytes). Staged copy kept for retry."
            )
        }
        if (deleteOnVerified) {
            file.delete()
        }
        return VerifiedWriteResult.Verified(written, expectedHex)
    }

    internal fun writeAndVerify(
        file: File,
        contentResolver: ContentResolver,
        destination: Uri,
        deleteOnVerified: Boolean = true,
        checkActive: () -> Unit = {},
    ): VerifiedWriteResult = writeAndVerify(
        file = file,
        openOutput = { openTruncatingOutputStream(contentResolver, destination) },
        openReadback = { contentResolver.openInputStream(destination) },
        deleteOnVerified = deleteOnVerified,
        checkActive = checkActive,
    )

    internal fun writeBytesAndVerify(
        bytes: ByteArray,
        openOutput: () -> OutputStream,
        openReadback: () -> InputStream?,
        checkActive: () -> Unit = {},
    ): VerifiedWriteResult {
        if (bytes.isEmpty()) throw IOException("Generated output is empty")
        val expectedDigest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val expectedHex = expectedDigest.joinToString("") { "%02x".format(it) }
        checkActive()
        openOutput().use { output ->
            output.write(bytes)
            output.flush()
        }
        checkActive()
        val readbackStream = try {
            openReadback()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            return VerifiedWriteResult.Unverified(bytes.size.toLong(), expectedHex, e.message ?: "Readback denied")
        }
        if (readbackStream == null) {
            return VerifiedWriteResult.Unverified(bytes.size.toLong(), expectedHex, "Readback unavailable")
        }
        val matches = try {
            readbackStream.use { verifyStreamMatches(it, bytes.size.toLong(), expectedDigest, checkActive) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            return VerifiedWriteResult.Unverified(bytes.size.toLong(), expectedHex, e.message ?: "Readback failed")
        }
        if (!matches) {
            throw IOException("Destination verification failed: written bytes or digest did not match.")
        }
        return VerifiedWriteResult.Verified(bytes.size.toLong(), expectedHex)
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
