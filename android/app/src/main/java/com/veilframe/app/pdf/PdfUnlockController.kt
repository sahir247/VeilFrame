package com.veilframe.app.pdf

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.print.PrintManager
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.core.content.FileProvider
import com.veilframe.app.navigation.ToolWorkStateContract
import com.veilframe.app.storage.SafStorageManager
import com.veilframe.app.ui.compose.pdf.PdfUnlockComposeScreen
import com.veilframe.app.ui.compose.pdf.PdfUnlockUiState
import com.veilframe.app.ui.compose.pdf.showPdfPasswordComposeDialog
import com.veilframe.app.ui.compose.theme.VeilFrameExpressiveTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.pow

/**
 * Controller orchestrating offline PDF password removal, permission un-restriction,
 * Compose M3 Expressive UI, preview rendering, and safe resource cleanup.
 */
class PdfUnlockController(
    private val activity: AppCompatActivity,
    private val composeView: ComposeView,
    private val scope: CoroutineScope,
    private val onPickPdfRequest: () -> Unit,
    private val onSavePdfRequest: (ByteArray, String) -> Unit,
    private val onNavigateBack: () -> Unit,
    private val onOpenPdfStudio: (() -> Unit)? = null,
    private val onSavePdfFromDiskRequest: ((File, String) -> Unit)? = null,
) : ToolWorkStateContract {

    private val taskTracker = PdfTaskTracker(scope)

    private var uiState by mutableStateOf(PdfUnlockUiState())

    private var originalPdfBytes: ByteArray? = null
    private var originalPdfUri: Uri? = null
    private var unlockedPdfFile: File? = null
    private var originalPdfName: String = "document.pdf"
    private var unlockedResult: PdfUnlockResult? = null
    private var currentPreviewBitmap: Bitmap? = null

    private var isUnlocking: Boolean = false
    private var isSaved: Boolean = false
    private var activeJob: Job? = null
    private var sourceGeneration = 0L
    private var pendingSaveGeneration: Long? = null

    override fun hasPickedMedia(): Boolean = originalPdfBytes != null || originalPdfUri != null
    override fun hasUnsavedWork(): Boolean = (unlockedResult != null || unlockedPdfFile != null) && !isSaved
    override val isProcessing: Boolean get() = isUnlocking

    override fun discardAndReleaseAllResources() {
        sourceGeneration++
        pendingSaveGeneration = null
        taskTracker.cancelAll()
        activeJob?.cancel()
        activeJob = null
        isUnlocking = false

        val oldPreview = currentPreviewBitmap
        currentPreviewBitmap = null
        uiState = PdfUnlockUiState()
        oldPreview?.takeUnless { it.isRecycled }?.recycle()

        originalPdfBytes = null
        originalPdfUri = null
        unlockedResult = null
        unlockedPdfFile?.delete()
        unlockedPdfFile = null
        isSaved = false
    }

    fun init() {
        composeView.setContent {
            VeilFrameExpressiveTheme(context = activity) {
                PdfUnlockComposeScreen(
                    state = uiState,
                    onBack = onNavigateBack,
                    onReset = ::discardAndReleaseAllResources,
                    onOpenHub = onOpenPdfStudio,
                    onPickPdf = onPickPdfRequest,
                    onSave = ::saveUnlockedPdf,
                    onShare = ::shareUnlockedPdf,
                    onPrint = ::printUnlockedPdf,
                )
            }
        }
    }

    fun handlePdfSelected(uri: Uri) {
        val generation = ++sourceGeneration
        pendingSaveGeneration = null
        taskTracker.cancelAll()
        activeJob = null
        val oldPreview = currentPreviewBitmap
        currentPreviewBitmap = null
        originalPdfBytes = null
        originalPdfUri = uri
        unlockedResult = null
        unlockedPdfFile?.delete()
        unlockedPdfFile = null
        isUnlocking = false
        isSaved = false
        uiState = PdfUnlockUiState(hasDocument = true, fileName = "Loading…", isLoading = true)
        oldPreview?.takeUnless { it.isRecycled }?.recycle()

        taskTracker.launch(Dispatchers.IO) {
            val fileName = queryDisplayName(uri) ?: "encrypted_document.pdf"
            val encrypted = try {
                activity.contentResolver.openInputStream(uri)?.use { input ->
                    PdfUnlockEngine.checkEncryptionStrict(input).getOrThrow()
                } ?: throw java.io.IOException("Could not open selected PDF")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    if (originalPdfUri == uri && sourceGeneration == generation) {
                        uiState = PdfUnlockUiState()
                        Toast.makeText(activity, "Failed to inspect PDF: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                }
                return@launch
            }
            withContext(Dispatchers.Main) {
                if (originalPdfUri != uri || sourceGeneration != generation) return@withContext
                originalPdfName = fileName
                uiState = uiState.copy(fileName = fileName, isLoading = false)
                if (encrypted) showPasswordDialogForUri(uri, fileName)
                else executeUnlockFromUri(uri, fileName, "")
            }
        }
    }

    fun loadPdfBytes(bytes: ByteArray, fileName: String) {
        val generation = ++sourceGeneration
        pendingSaveGeneration = null
        taskTracker.cancelAll()
        activeJob?.cancel()
        activeJob = null
        val oldPreview = currentPreviewBitmap
        currentPreviewBitmap = null
        originalPdfUri = null
        unlockedPdfFile?.delete()
        unlockedPdfFile = null
        originalPdfBytes = bytes
        originalPdfName = fileName
        unlockedResult = null
        isSaved = false
        uiState = PdfUnlockUiState(hasDocument = true, fileName = fileName, isLoading = true)
        oldPreview?.takeUnless { it.isRecycled }?.recycle()

        taskTracker.launch(Dispatchers.IO) {
            val check = PdfUnlockEngine.checkEncryption(bytes)
            withContext(Dispatchers.Main) {
                if (sourceGeneration != generation || originalPdfBytes !== bytes) return@withContext
                uiState = uiState.copy(isLoading = false)
                when (check) {
                    is PdfInitialCheck.PasswordRequired -> showPasswordDialog(bytes, fileName)
                    is PdfInitialCheck.Clear -> executeUnlock(bytes, fileName, "")
                    is PdfInitialCheck.Failed -> {
                        uiState = PdfUnlockUiState()
                        Toast.makeText(activity, check.error, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun showPasswordDialog(bytes: ByteArray, fileName: String, initialError: String? = null) {
        val expectedGeneration = sourceGeneration
        showPasswordDialogForSource(initialError = initialError) { password, handle ->
            if (sourceGeneration == expectedGeneration && originalPdfBytes === bytes) {
                executeUnlock(bytes, fileName, password, passwordDialogHandle = handle)
            } else {
                handle.dialog.dismiss()
            }
        }
    }

    private fun showPasswordDialogForUri(uri: Uri, fileName: String, initialError: String? = null) {
        val expectedGeneration = sourceGeneration
        showPasswordDialogForSource(initialError = initialError) { password, handle ->
            if (sourceGeneration == expectedGeneration && originalPdfUri == uri) {
                executeUnlockFromUri(uri, fileName, password, passwordDialogHandle = handle)
            } else {
                handle.dialog.dismiss()
            }
        }
    }

    private fun showPasswordDialogForSource(
        initialError: String? = null,
        unlock: (String, com.veilframe.app.ui.compose.pdf.PdfPasswordDialogHandle) -> Unit,
    ) {
        val dialogHandle = showPdfPasswordComposeDialog(
            activity = activity,
            title = "Unlock PDF Document",
            prompt = "Enter the PDF password to remove encryption and password restrictions.",
            confirmLabel = "Unlock",
        ) { pwd, handle ->
            if (pwd.isEmpty()) {
                handle.setError("Please enter the document password.")
                return@showPdfPasswordComposeDialog
            }
            handle.setError(null)
            handle.setBusy(true)
            unlock(pwd, handle)
        }
        if (initialError != null) dialogHandle.setError(initialError)
    }

    private fun executeUnlock(
        bytes: ByteArray,
        fileName: String,
        password: String,
        passwordDialogHandle: com.veilframe.app.ui.compose.pdf.PdfPasswordDialogHandle? = null,
    ) {
        val generation = sourceGeneration
        activeJob?.cancel()
        isUnlocking = true
        uiState = PdfUnlockUiState(hasDocument = true, fileName = fileName, isLoading = true)

        activeJob = taskTracker.launch {
            val result = PdfUnlockEngine.unlockPdf(bytes, password)
            if (sourceGeneration != generation || originalPdfBytes !== bytes) {
                result.getOrNull()?.previewBitmap?.recycle()
                passwordDialogHandle?.dialog?.dismiss()
                return@launch
            }
            isUnlocking = false

            result.onSuccess { res ->
                passwordDialogHandle?.dialog?.dismiss()
                unlockedResult = res
                val old = currentPreviewBitmap
                currentPreviewBitmap = res.previewBitmap
                val securityLabel = if (password.isEmpty()) {
                    "No open password detected • Permissions normalized & unrestricted"
                } else {
                    "Protection: Fully Stripped • Permissions: Unrestricted Access"
                }
                uiState = PdfUnlockUiState(
                    hasDocument = true,
                    fileName = fileName,
                    pageCountLabel = "${res.pageCount} page${if (res.pageCount != 1) "s" else ""}",
                    securityDetails = securityLabel,
                    sizeDetails = "Source: ${formatFileSize(res.originalSizeBytes)} • Unlocked: ${formatFileSize(res.unlockedSizeBytes)}",
                    previewBitmap = res.previewBitmap,
                    isLoading = false,
                    isUnlocked = true,
                )
                old?.takeUnless { it.isRecycled }?.recycle()
            }.onFailure { err ->
                uiState = uiState.copy(isLoading = false)
                if (err.message?.contains("password", ignoreCase = true) == true) {
                    if (passwordDialogHandle != null && passwordDialogHandle.dialog.isShowing) {
                        passwordDialogHandle.setBusy(false)
                        passwordDialogHandle.setError("Incorrect password. Please try again.")
                    } else {
                        showPasswordDialog(bytes, fileName, initialError = "Incorrect password. Please try again.")
                    }
                } else {
                    passwordDialogHandle?.dialog?.dismiss()
                    Toast.makeText(activity, "Failed to decrypt PDF: ${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun executeUnlockFromUri(
        uri: Uri,
        fileName: String,
        password: String,
        passwordDialogHandle: com.veilframe.app.ui.compose.pdf.PdfPasswordDialogHandle? = null,
    ) {
        val generation = sourceGeneration
        activeJob?.cancel()
        unlockedResult = null
        unlockedPdfFile?.delete()
        unlockedPdfFile = null
        isUnlocking = true
        isSaved = false
        uiState = PdfUnlockUiState(hasDocument = true, fileName = fileName, isLoading = true)

        activeJob = taskTracker.launch {
            var tempFile: File? = null
            var preview: Bitmap? = null
            var accepted = false
            try {
                val (pages, originalLength) = withContext(Dispatchers.IO) {
                    val file = File.createTempFile("veilframe_unlocked_", ".pdf", activity.cacheDir)
                    tempFile = file
                    val pageCount = activity.contentResolver.openInputStream(uri)?.use { input ->
                        file.outputStream().buffered().use { output ->
                            PdfUnlockEngine.unlockPdfStream(input, output, password).getOrThrow()
                        }
                    } ?: throw java.io.IOException("Cannot reopen the selected PDF")
                    if (!file.isFile || file.length() == 0L) {
                        throw java.io.IOException("Decrypted PDF output is empty")
                    }
                    preview = PdfUnlockEngine.renderPagePreview(file)
                    val inputLength = try {
                        activity.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                            val idx = cursor.getColumnIndex(OpenableColumns.SIZE)
                            if (idx >= 0 && cursor.moveToFirst() && !cursor.isNull(idx)) cursor.getLong(idx) else -1L
                        } ?: -1L
                    } catch (_: Exception) {
                        -1L
                    }
                    pageCount to inputLength
                }
                val file = requireNotNull(tempFile)
                if (originalPdfUri != uri || sourceGeneration != generation) {
                    passwordDialogHandle?.dialog?.dismiss()
                    return@launch
                }
                passwordDialogHandle?.dialog?.dismiss()
                unlockedPdfFile = file
                val old = currentPreviewBitmap
                currentPreviewBitmap = preview
                accepted = true
                val origLabel = if (originalLength >= 0L) formatFileSize(originalLength) else "Unknown"
                val securityLabel = if (password.isEmpty()) {
                    "No open password detected • Permissions normalized & unrestricted"
                } else {
                    "Protection: Fully Stripped • Permissions: Unrestricted Access"
                }
                uiState = PdfUnlockUiState(
                    hasDocument = true,
                    fileName = fileName,
                    pageCountLabel = "$pages page${if (pages != 1) "s" else ""}",
                    securityDetails = securityLabel,
                    sizeDetails = "Source: $origLabel • Unlocked: ${formatFileSize(file.length())}",
                    previewBitmap = preview,
                    isLoading = false,
                    isUnlocked = true,
                )
                old?.takeUnless { it.isRecycled }?.recycle()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                if (originalPdfUri == uri && sourceGeneration == generation) {
                    if (e.message?.contains("password", ignoreCase = true) == true ||
                        e.message?.contains("decrypt", ignoreCase = true) == true
                    ) {
                        if (passwordDialogHandle != null && passwordDialogHandle.dialog.isShowing) {
                            passwordDialogHandle.setBusy(false)
                            passwordDialogHandle.setError("Incorrect password. Please try again.")
                        } else {
                            showPasswordDialogForUri(uri, fileName, initialError = "Incorrect password. Please try again.")
                        }
                    } else {
                        passwordDialogHandle?.dialog?.dismiss()
                        Toast.makeText(activity, "Failed to unlock PDF: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                }
            } finally {
                if (!accepted) {
                    tempFile?.delete()
                    preview?.recycle()
                }
                if (originalPdfUri == uri && sourceGeneration == generation) {
                    isUnlocking = false
                    uiState = uiState.copy(isLoading = false)
                }
            }
        }
    }

    fun onSaveResult(success: Boolean) {
        if (pendingSaveGeneration == sourceGeneration && hasPickedMedia()) {
            isSaved = success
        }
        pendingSaveGeneration = null
    }

    private fun saveUnlockedPdf() {
        if (pendingSaveGeneration != null) return
        val file = unlockedPdfFile
        val result = unlockedResult
        if (file == null && result == null) return
        val outName = if (originalPdfName.endsWith(".pdf", ignoreCase = true)) {
            originalPdfName.substring(0, originalPdfName.length - 4) + "_unlocked.pdf"
        } else {
            "${originalPdfName}_unlocked.pdf"
        }

        pendingSaveGeneration = sourceGeneration
        if (file != null) {
            val diskSave = onSavePdfFromDiskRequest
            if (diskSave != null) {
                diskSave(file, outName)
            } else {
                taskTracker.launch(Dispatchers.IO) {
                    val bytes = file.readBytes()
                    withContext(Dispatchers.Main) {
                        if (sourceGeneration == pendingSaveGeneration) onSavePdfRequest(bytes, outName)
                    }
                }
            }
        } else {
            onSavePdfRequest(requireNotNull(result).unlockedBytes, outName)
        }
    }

    private fun shareUnlockedPdf() {
        val file = unlockedPdfFile
        val result = unlockedResult
        if (file == null && result == null) return
        taskTracker.launch(Dispatchers.IO) {
            try {
                val shareFile = if (file != null) {
                    file
                } else {
                    val shareDir = File(activity.cacheDir, "shared_pdfs").apply { mkdirs() }
                    val safeName = SafStorageManager.sanitizeLeafFilename("unlocked_$originalPdfName", "unlocked_document.pdf")
                    SafStorageManager.safeStagingChild(shareDir, safeName).also { target ->
                        FileOutputStream(target).buffered().use { it.write(requireNotNull(result).unlockedBytes) }
                    }
                }
                if (!shareFile.isFile || shareFile.length() == 0L) throw java.io.IOException("Unlocked PDF is missing")
                val shareUri = FileProvider.getUriForFile(activity, "${activity.packageName}.provider", shareFile)
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "application/pdf"
                    putExtra(Intent.EXTRA_STREAM, shareUri)
                    clipData = ClipData.newRawUri("Unlocked PDF", shareUri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                withContext(Dispatchers.Main) {
                    activity.startActivity(Intent.createChooser(intent, "Share Unlocked PDF"))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(activity, "Failed to share PDF: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun printUnlockedPdf() {
        val file = unlockedPdfFile
        val result = unlockedResult
        if (file == null && result == null) return
        val printManager = activity.getSystemService(Context.PRINT_SERVICE) as? PrintManager
        if (printManager != null) {
            val printAdapter = if (file != null) {
                PdfPrintDocumentAdapter(activity, file, null, originalPdfName, false, null, null)
            } else {
                PdfPrintDocumentAdapter(activity, requireNotNull(result).unlockedBytes, null, originalPdfName, false, null, null)
            }
            printManager.print("Unlocked PDF - $originalPdfName", printAdapter, null)
        } else {
            Toast.makeText(activity, "Printing is not available on this device.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun formatFileSize(bytes: Long): String {
        if (bytes <= 0) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB")
        val digitGroups = (log10(bytes.toDouble()) / log10(1024.0)).toInt()
        val index = min(units.size - 1, digitGroups)
        return String.format(Locale.US, "%.1f %s", bytes / 1024.0.pow(index.toDouble()), units[index])
    }

    private fun queryDisplayName(uri: Uri): String? = try {
        activity.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
        }
    } catch (_: Exception) {
        null
    }
}
