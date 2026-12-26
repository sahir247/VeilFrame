package com.veilframe.app.pdf.operations

import android.content.Context
import android.net.Uri
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.veilframe.app.pdf.util.MemoryGuard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream

/**
 * Security options for PDF protection.
 * Uses AES-128 or AES-256 standard PDF encryption with independent permission flags.
 */
data class PdfSecurityOptions(
    val password: String,
    val allowPrinting: Boolean = true,
    val allowCopying: Boolean = false,
    val allowModifying: Boolean = false,
    val allowFillForms: Boolean = false,
    val allowAnnotations: Boolean = false,
    val keyLength: Int = 256,
    val ownerPasswordOverride: String? = null,
) {
    val ownerPassword: String get() = ownerPasswordOverride?.takeIf { it.isNotEmpty() } ?: password
    val userPassword: String get() = password
}

/**
 * Handles PDF security operations (encryption/decryption) with temp-file backing
 * and post-save encryption verification.
 */
class PdfSecurityManager {

    internal fun buildProtectionPolicy(options: PdfSecurityOptions): StandardProtectionPolicy {
        val accessPermission = AccessPermission().apply {
            setCanPrint(options.allowPrinting)
            setCanExtractContent(options.allowCopying)
            setCanModify(options.allowModifying)
            setCanFillInForm(options.allowFillForms)
            setCanModifyAnnotations(options.allowAnnotations)
        }
        return StandardProtectionPolicy(
            options.ownerPassword,
            options.userPassword,
            accessPermission,
        ).apply {
            encryptionKeyLength = options.keyLength
            // PDFBox defaults isPreferAES=false, which emits 128-bit RC4 (V2/R3) instead of AES-128 (V4/R4).
            isPreferAES = true
        }
    }

    suspend fun encryptPdf(
        context: Context,
        inputUri: Uri,
        outputStream: OutputStream,
        options: PdfSecurityOptions,
        onProgress: (Float) -> Unit = {},
    ): Result<Unit> = withContext(Dispatchers.IO) {
        MemoryGuard.checkMemory("Encrypt PDF")
        var document: PDDocument? = null
        var staged: File? = null

        try {
            require(options.password.isNotEmpty()) { "Password cannot be empty" }
            require(options.keyLength == 128 || options.keyLength == 256) {
                "Unsupported encryption key length: ${options.keyLength} (expected 128 or 256)"
            }
            ensureActive()
            onProgress(0.1f)

            val inputStream = context.contentResolver.openInputStream(inputUri)
                ?: return@withContext Result.failure(IllegalStateException("Cannot open input file"))

            document = inputStream.use { PDDocument.load(it, MemoryUsageSetting.setupTempFileOnly()) }
            requirePdfRewriteAllowed(document)

            onProgress(0.3f)

            val protectionPolicy = buildProtectionPolicy(options)

            onProgress(0.5f)

            document.protect(protectionPolicy)
            onProgress(0.75f)

            staged = File.createTempFile("vf_encrypted_", ".pdf", context.cacheDir)
            staged.outputStream().buffered().use { out ->
                document.save(out)
                out.flush()
            }
            ensureActive()

            // Verify serialized file requires the configured password and reopens encrypted.
            PDDocument.load(staged, options.userPassword, MemoryUsageSetting.setupTempFileOnly()).use { reopened ->
                check(reopened.isEncrypted) { "Saved PDF failed encryption verification" }
            }

            ensureActive()
            staged.inputStream().buffered().use { it.copyTo(outputStream) }
            outputStream.flush()
            onProgress(1.0f)

            Result.success(Unit)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            staged?.delete()
            document?.close()
        }
    }

    suspend fun decryptPdf(
        context: Context,
        inputUri: Uri,
        outputStream: OutputStream,
        password: String,
        onProgress: (Float) -> Unit = {},
    ): Result<Unit> = withContext(Dispatchers.IO) {
        MemoryGuard.checkMemory("Decrypt PDF")
        var document: PDDocument? = null

        try {
            ensureActive()
            onProgress(0.1f)

            val inputStream = context.contentResolver.openInputStream(inputUri)
                ?: return@withContext Result.failure(IllegalStateException("Cannot open input file"))

            document = inputStream.use {
                PDDocument.load(it, password, MemoryUsageSetting.setupTempFileOnly())
            }

            onProgress(0.4f)

            if (!document.isEncrypted) {
                return@withContext Result.failure(IllegalStateException("PDF is not encrypted"))
            }

            document.isAllSecurityToBeRemoved = true
            onProgress(0.7f)

            document.save(outputStream)
            outputStream.flush()
            onProgress(1.0f)

            Result.success(Unit)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            when {
                e.message?.contains("password", ignoreCase = true) == true ->
                    Result.failure(IllegalArgumentException("Incorrect password"))
                else -> Result.failure(e)
            }
        } finally {
            document?.close()
        }
    }

    suspend fun isEncrypted(
        context: Context,
        uri: Uri,
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            context.contentResolver.openInputStream(uri)?.use { inputStream ->
                PDDocument.load(inputStream, MemoryUsageSetting.setupTempFileOnly()).use { document ->
                    document.isEncrypted
                }
            } ?: false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            e.message?.contains("password", ignoreCase = true) == true
        }
    }

    suspend fun validatePassword(
        context: Context,
        uri: Uri,
        password: String,
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            context.contentResolver.openInputStream(uri)?.use { inputStream ->
                PDDocument.load(inputStream, password, MemoryUsageSetting.setupTempFileOnly()).use { _ ->
                    true
                }
            } ?: false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            false
        }
    }
}
