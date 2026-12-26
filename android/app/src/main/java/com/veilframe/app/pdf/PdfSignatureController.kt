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
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.veilframe.app.navigation.ToolWorkStateContract
import com.veilframe.app.storage.SafStorageManager
import com.veilframe.app.ui.compose.components.VfStatusTone
import com.veilframe.app.ui.compose.pdf.PdfCertDetailsUi
import com.veilframe.app.ui.compose.pdf.PdfSignatureCardUi
import com.veilframe.app.ui.compose.pdf.PdfSignatureComposeScreen
import com.veilframe.app.ui.compose.pdf.PdfSignatureUiState
import com.veilframe.app.ui.compose.pdf.PdfTrustEntryUi
import com.veilframe.app.ui.compose.pdf.showPdfCertDetailsComposeDialog
import com.veilframe.app.ui.compose.pdf.showPdfPasswordComposeDialog
import com.veilframe.app.ui.compose.pdf.showPdfTrustManagerComposeDialog
import com.veilframe.app.ui.compose.theme.VeilFrameExpressiveTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

/**
 * Controller orchestrating PDF digital signature inspection, PKIX validation against
 * bundled roots and user pins, trust management dialogs, and Compose M3 Expressive UI.
 */
class PdfSignatureController(
    private val activity: AppCompatActivity,
    private val composeView: ComposeView,
    private val scope: CoroutineScope,
    private val onPickPdfRequest: () -> Unit,
    private val onSavePdfRequest: (ByteArray, String) -> Unit,
    private val onNavigateBack: () -> Unit,
    private val onImportCaCertRequest: () -> Unit,
    private val onOpenPdfStudio: (() -> Unit)? = null,
) : ToolWorkStateContract {

    private val engine = PdfSignatureEngine(activity)
    private val trustStore = TrustedCertificateStore(activity)
    private val taskTracker = PdfTaskTracker(scope)

    private var uiState by mutableStateOf(PdfSignatureUiState())
    private var currentPdfBytes: ByteArray? = null
    private var currentPdfName: String = "document.pdf"
    private var currentPassword: String = ""
    private var currentInspectionReport: PdfInspectionReport? = null
    private var currentPreviewBitmap: Bitmap? = null
    private var rectifiedPdfBytes: ByteArray? = null

    private var isWorking: Boolean = false
    private var isSaved: Boolean = false
    private var activeJob: Job? = null
    private var sourceGeneration = 0L
    private var pendingSaveGeneration: Long? = null

    override fun hasPickedMedia(): Boolean = currentPdfBytes != null
    override fun hasUnsavedWork(): Boolean = currentInspectionReport != null && !isSaved
    override val isProcessing: Boolean get() = isWorking

    fun onSaveResult(success: Boolean) {
        if (pendingSaveGeneration == sourceGeneration && hasPickedMedia() && success) {
            isSaved = true
        }
        pendingSaveGeneration = null
    }

    override fun discardAndReleaseAllResources() {
        sourceGeneration++
        pendingSaveGeneration = null
        taskTracker.cancelAll()
        activeJob?.cancel()
        activeJob = null
        isWorking = false

        val oldPreview = currentPreviewBitmap
        currentPreviewBitmap = null
        uiState = PdfSignatureUiState()
        oldPreview?.takeUnless { it.isRecycled }?.recycle()

        currentPdfBytes = null
        rectifiedPdfBytes = null
        currentInspectionReport = null
        currentPassword = ""
        isSaved = false
    }

    fun init() {
        composeView.setContent {
            VeilFrameExpressiveTheme(context = activity) {
                PdfSignatureComposeScreen(
                    state = uiState,
                    onBack = onNavigateBack,
                    onReset = ::discardAndReleaseAllResources,
                    onOpenHub = onOpenPdfStudio,
                    onOpenTrustStore = ::showTrustManagerDialog,
                    onPickPdf = onPickPdfRequest,
                    onQuickTrustFirst = {
                        currentInspectionReport?.untrustedSigners?.firstOrNull()?.certificate?.let(::trustSignerAndRevalidate)
                    },
                    onTrustSignature = { idx ->
                        currentInspectionReport?.signatures?.getOrNull(idx)?.certificate?.let(::trustSignerAndRevalidate)
                    },
                    onInspectCertificate = { idx ->
                        val cert = currentInspectionReport?.signatures?.getOrNull(idx)?.certificate
                        if (cert != null) showCertDetailsDialog(cert)
                        else Toast.makeText(activity, "Certificate details not embedded.", Toast.LENGTH_SHORT).show()
                    },
                    onSaveValidated = ::saveValidatedPdf,
                    onShareValidated = ::shareValidatedPdf,
                    onPrintValidated = ::printValidatedPdf,
                )
            }
        }
    }

    fun handlePdfSelected(uri: Uri) {
        val generation = ++sourceGeneration
        pendingSaveGeneration = null
        taskTracker.cancelAll()
        activeJob = null
        val old = currentPreviewBitmap
        currentPreviewBitmap = null
        currentPdfBytes = null
        rectifiedPdfBytes = null
        currentInspectionReport = null
        currentPassword = ""
        isWorking = false
        isSaved = false
        uiState = PdfSignatureUiState(hasDocument = true, fileName = "Loading…", isLoading = true)
        old?.takeUnless { it.isRecycled }?.recycle()

        taskTracker.launch(Dispatchers.IO) {
            val readResult = PdfFileExport.readUriBytesBounded(activity, uri)
            val fileName = queryDisplayName(uri) ?: "signed_document.pdf"
            withContext(Dispatchers.Main) {
                if (generation != sourceGeneration) return@withContext
                when (readResult) {
                    is PdfFileExport.BoundedBytesResult.TooLarge -> {
                        uiState = PdfSignatureUiState()
                        val limitMb = readResult.limitBytes / (1024 * 1024)
                        Toast.makeText(activity, "PDF exceeds ${limitMb} MB inspection limit.", Toast.LENGTH_LONG).show()
                    }
                    is PdfFileExport.BoundedBytesResult.Failed -> {
                        uiState = PdfSignatureUiState()
                        Toast.makeText(activity, "Failed to read PDF file.", Toast.LENGTH_SHORT).show()
                    }
                    is PdfFileExport.BoundedBytesResult.Success -> {
                        if (readResult.bytes.isEmpty()) {
                            uiState = PdfSignatureUiState()
                            Toast.makeText(activity, "Selected PDF file is empty.", Toast.LENGTH_SHORT).show()
                        } else {
                            loadPdfBytes(readResult.bytes, fileName)
                        }
                    }
                }
            }
        }
    }

    fun loadPdfBytes(bytes: ByteArray, fileName: String, password: String = "") {
        val generation = ++sourceGeneration
        pendingSaveGeneration = null
        currentPdfBytes = bytes
        currentPdfName = fileName
        currentPassword = password
        rectifiedPdfBytes = null
        isSaved = false

        if (password.isNotEmpty()) {
            runInspection(bytes, fileName, password)
            return
        }

        uiState = PdfSignatureUiState(hasDocument = true, fileName = fileName, isLoading = true)
        taskTracker.launch(Dispatchers.IO) {
            val check = PdfUnlockEngine.checkEncryption(bytes)
            withContext(Dispatchers.Main) {
                if (generation != sourceGeneration || currentPdfBytes !== bytes) return@withContext
                uiState = uiState.copy(isLoading = false)
                when (check) {
                    is PdfInitialCheck.PasswordRequired -> showPasswordDialog(bytes, fileName)
                    is PdfInitialCheck.Clear -> runInspection(bytes, fileName, "")
                    is PdfInitialCheck.Failed -> {
                        uiState = PdfSignatureUiState()
                        Toast.makeText(activity, check.error, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun showPasswordDialog(bytes: ByteArray, fileName: String, initialError: String? = null) {
        val expectedGeneration = sourceGeneration
        val dialogHandle = showPdfPasswordComposeDialog(
            activity = activity,
            title = "Protected Document",
            prompt = "This document is password protected. Enter the password to verify its signatures.",
            confirmLabel = "Verify",
        ) { pwd, handle ->
            if (pwd.isEmpty()) {
                handle.setError("Please enter the document password.")
                return@showPdfPasswordComposeDialog
            }
            if (expectedGeneration != sourceGeneration || currentPdfBytes !== bytes) {
                handle.dialog.dismiss()
                return@showPdfPasswordComposeDialog
            }
            handle.setError(null)
            handle.setBusy(true)
            runInspection(bytes, fileName, pwd, passwordDialogHandle = handle)
        }
        if (initialError != null) dialogHandle.setError(initialError)
    }

    private fun runInspection(
        bytes: ByteArray,
        fileName: String,
        password: String,
        passwordDialogHandle: com.veilframe.app.ui.compose.pdf.PdfPasswordDialogHandle? = null,
    ) {
        val generation = sourceGeneration
        activeJob?.cancel()
        isWorking = true
        currentPassword = password
        uiState = PdfSignatureUiState(hasDocument = true, fileName = fileName, isLoading = true)

        activeJob = taskTracker.launch {
            val result = engine.inspectPdf(bytes, password)
            if (generation != sourceGeneration || currentPdfBytes !== bytes) {
                result.getOrNull()?.previewBitmap?.takeUnless { it.isRecycled }?.recycle()
                passwordDialogHandle?.dialog?.dismiss()
                return@launch
            }
            isWorking = false

            result.onSuccess { report ->
                passwordDialogHandle?.dialog?.dismiss()
                currentInspectionReport = report
                val old = currentPreviewBitmap
                currentPreviewBitmap = report.previewBitmap

                val (statusTitle, statusSub, statusTone, verifiedBadge, showQuickTrust) = when {
                    report.signatures.isEmpty() -> StatusPack(
                        "No Digital Signatures Found",
                        "This document does not contain any cryptographic PDF signature dictionaries.",
                        VfStatusTone.NEUTRAL,
                        null,
                        false,
                    )
                    report.isTampered -> StatusPack(
                        "Signature Invalid / Altered",
                        "Document integrity verification failed. Signature byte range or CMS hash mismatch.",
                        VfStatusTone.ERROR,
                        null,
                        false,
                    )
                    report.isFullyVerified -> StatusPack(
                        "Signature Valid",
                        "All digital signatures are cryptographically valid and chained to a trusted root authority.",
                        VfStatusTone.SUCCESS,
                        if (report.signatures.any { it.isPinned }) "Signature Valid • Pinned" else "Signature Valid",
                        false,
                    )
                    report.untrustedSigners.isNotEmpty() -> StatusPack(
                        "Valid (Untrusted Signer)",
                        "Signatures are mathematically valid, but the certificate chain does not anchor to a trusted root.",
                        VfStatusTone.WARNING,
                        null,
                        true,
                    )
                    else -> StatusPack("", "", VfStatusTone.NEUTRAL, null, false)
                }

                val cards = report.signatures.map { sig ->
                    val details = buildString {
                        if (!sig.reason.isNullOrBlank()) append("Reason: ${sig.reason} • ")
                        if (!sig.location.isNullOrBlank()) append("Location: ${sig.location} • ")
                        append(if (sig.coversWholeDocument) "Whole Document Covered" else "Revision Restricted")
                    }
                    val (sigStatus, sigTone, canTrust) = when {
                        !sig.isCryptoValid || !sig.isByteRangePlausible ->
                            Triple("Invalid (Corrupted or altered)", VfStatusTone.ERROR, false)
                        sig.isFullyVerified -> {
                            val rootName = if (sig.isPinned) {
                                "User Pinned"
                            } else {
                                val issuerCn = extractCn(sig.certificate?.issuerX500Principal?.name)
                                if (!issuerCn.isNullOrBlank()) "Trusted Root ($issuerCn)" else "Trusted Root"
                            }
                            Triple("Valid • $rootName", VfStatusTone.SUCCESS, false)
                        }
                        else -> Triple("Valid • Unknown Trust Authority", VfStatusTone.WARNING, sig.certificate != null)
                    }
                    PdfSignatureCardUi(
                        signerName = sig.signerName,
                        dateText = "Signing Date: ${sig.signingDate}",
                        detailsText = details,
                        statusText = sigStatus,
                        tone = sigTone,
                        canTrust = canTrust,
                        hasCertificate = sig.certificate != null,
                    )
                }

                uiState = PdfSignatureUiState(
                    hasDocument = true,
                    fileName = fileName,
                    pageCountLabel = "${report.pageCount} page${if (report.pageCount != 1) "s" else ""}",
                    previewBitmap = report.previewBitmap,
                    isLoading = false,
                    statusTitle = statusTitle,
                    statusSubtitle = statusSub,
                    statusTone = statusTone,
                    verifiedBadgeText = verifiedBadge,
                    showQuickTrustPrompt = showQuickTrust,
                    canSaveValidated = report.signatures.isNotEmpty(),
                    signatures = cards,
                )
                old?.takeUnless { it.isRecycled }?.recycle()
            }.onFailure { err ->
                uiState = uiState.copy(isLoading = false)
                if (err is InvalidPasswordException) {
                    if (passwordDialogHandle != null && passwordDialogHandle.dialog.isShowing) {
                        passwordDialogHandle.setBusy(false)
                        passwordDialogHandle.setError("Incorrect document password. Please try again.")
                    } else {
                        showPasswordDialog(bytes, fileName, initialError = "Incorrect document password. Please try again.")
                    }
                } else {
                    passwordDialogHandle?.dialog?.dismiss()
                    Toast.makeText(activity, "Error inspecting signatures: ${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private data class StatusPack(
        val title: String,
        val subtitle: String,
        val tone: VfStatusTone,
        val verifiedBadge: String?,
        val showQuickTrust: Boolean,
    )

    private fun trustSignerAndRevalidate(cert: X509Certificate) {
        try {
            engine.trustSignerCertificate(cert, "Trusted by user via VeilFrame")
            Toast.makeText(activity, "Certificate added to Trusted Store.", Toast.LENGTH_SHORT).show()
            currentPdfBytes?.let { bytes -> runInspection(bytes, currentPdfName, currentPassword) }
        } catch (e: Exception) {
            Toast.makeText(activity, "Failed to trust certificate: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showCertDetailsDialog(cert: X509Certificate) {
        val fp = try { TrustedCertificateStore.fingerprint(cert) } catch (_: Exception) { "Unavailable" }
        showPdfCertDetailsComposeDialog(
            activity = activity,
            details = PdfCertDetailsUi(
                subject = cert.subjectX500Principal.name,
                issuer = cert.issuerX500Principal.name,
                validity = "${cert.notBefore} to ${cert.notAfter}",
                algorithm = "${cert.sigAlgName} (Serial: ${cert.serialNumber.toString(16).uppercase()})",
                fingerprint = fp,
                isAlreadyTrusted = trustStore.isTrusted(cert),
            ),
            onTrust = { trustSignerAndRevalidate(cert) },
        )
    }

    private fun showTrustManagerDialog() {
        val bundled = try {
            BundledTrustAnchors.loadTrustAnchors(activity).map { root ->
                PdfTrustEntryUi(
                    fingerprint = try { TrustedCertificateStore.fingerprint(root) } catch (_: Exception) { "" },
                    title = extractCn(root.subjectX500Principal.name) ?: root.subjectX500Principal.name,
                    isRemovable = false,
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
        showPdfTrustManagerComposeDialog(
            activity = activity,
            bundledRoots = bundled,
            userPinsProvider = {
                trustStore.listFingerprints().map { fp ->
                    val cert = trustStore.getCertificate(fp)
                    PdfTrustEntryUi(
                        fingerprint = fp,
                        title = if (cert != null) extractCn(cert.subjectX500Principal.name) ?: "Pinned Signer" else "Pinned Signer",
                        isRemovable = true,
                    )
                }
            },
            onRemovePin = { fp ->
                trustStore.remove(fp)
                Toast.makeText(activity, "Pin removed.", Toast.LENGTH_SHORT).show()
                currentPdfBytes?.let { bytes -> runInspection(bytes, currentPdfName, currentPassword) }
            },
            onImportCaCert = onImportCaCertRequest,
        )
    }

    fun handleCaCertImported(uri: Uri) {
        taskTracker.launch(Dispatchers.IO) {
            try {
                val cert = activity.contentResolver.openInputStream(uri)?.use { stream ->
                    CertificateFactory.getInstance("X.509").generateCertificate(stream) as? X509Certificate
                }
                if (cert != null) {
                    trustStore.trustCertificateAuthority(cert)
                    withContext(Dispatchers.Main) {
                        Toast.makeText(activity, "Root CA imported successfully.", Toast.LENGTH_SHORT).show()
                        currentPdfBytes?.let { bytes -> runInspection(bytes, currentPdfName, currentPassword) }
                    }
                } else {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(activity, "Invalid certificate file format.", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(activity, "Import failed: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun saveValidatedPdf() {
        val bytes = currentPdfBytes ?: return
        if (pendingSaveGeneration != null || isWorking) return
        val generation = sourceGeneration
        val outName = if (currentPdfName.endsWith(".pdf", ignoreCase = true)) {
            currentPdfName.substring(0, currentPdfName.length - 4) + "_validated.pdf"
        } else {
            "${currentPdfName}_validated.pdf"
        }
        isWorking = true
        uiState = uiState.copy(isLoading = true)
        taskTracker.launch {
            val rectifyResult = rectifiedPdfBytes?.let { Result.success(it) }
                ?: engine.rectifyAndSave(bytes, currentPassword)
            if (generation != sourceGeneration || currentPdfBytes !== bytes) return@launch
            isWorking = false
            uiState = uiState.copy(isLoading = false)
            val rectified = rectifyResult.getOrNull()
            if (rectified == null || rectified.isEmpty()) {
                val reason = rectifyResult.exceptionOrNull()?.message ?: "Unknown validation stamping error"
                Toast.makeText(activity, "Cannot generate validated copy: $reason", Toast.LENGTH_LONG).show()
                return@launch
            }
            rectifiedPdfBytes = rectified
            pendingSaveGeneration = generation
            onSavePdfRequest(rectified, outName)
        }
    }

    private fun shareValidatedPdf() {
        val bytes = currentPdfBytes ?: return
        if (isWorking) return
        val generation = sourceGeneration
        isWorking = true
        uiState = uiState.copy(isLoading = true)
        taskTracker.launch {
            val rectifyResult = rectifiedPdfBytes?.let { Result.success(it) }
                ?: engine.rectifyAndSave(bytes, currentPassword)
            if (generation != sourceGeneration || currentPdfBytes !== bytes) return@launch
            isWorking = false
            uiState = uiState.copy(isLoading = false)
            val rectified = rectifyResult.getOrNull()
            if (rectified == null || rectified.isEmpty()) {
                val reason = rectifyResult.exceptionOrNull()?.message ?: "Unknown validation stamping error"
                Toast.makeText(activity, "Cannot share validated copy: $reason", Toast.LENGTH_LONG).show()
                return@launch
            }
            rectifiedPdfBytes = rectified
            withContext(Dispatchers.IO) {
                try {
                    val shareDir = File(activity.cacheDir, "shared_pdfs").apply { mkdirs() }
                    val safeName = SafStorageManager.sanitizeLeafFilename("validated_$currentPdfName", "validated_document.pdf")
                    val shareFile = SafStorageManager.safeStagingChild(shareDir, safeName)
                    FileOutputStream(shareFile).use { it.write(rectified) }
                    val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.provider", shareFile)
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "application/pdf"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        clipData = ClipData.newRawUri("Validated PDF", uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    withContext(Dispatchers.Main) {
                        if (generation == sourceGeneration) {
                            activity.startActivity(Intent.createChooser(intent, "Share Validated PDF"))
                        }
                    }
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(activity, "Failed to share PDF: ${e.message}", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun printValidatedPdf() {
        val bytes = rectifiedPdfBytes ?: currentPdfBytes ?: return
        val printManager = activity.getSystemService(Context.PRINT_SERVICE) as? PrintManager
        if (printManager != null) {
            val isVerified = currentInspectionReport?.signatures?.any { it.isFullyVerified } == true
            val firstSig = currentInspectionReport?.signatures?.firstOrNull()
            printManager.print(
                "Validated PDF - $currentPdfName",
                PdfPrintDocumentAdapter(activity, bytes, currentPassword, currentPdfName, isVerified, firstSig?.signerName, firstSig?.signingDate),
                null,
            )
        } else {
            Toast.makeText(activity, "Printing is not available on this device.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun extractCn(dn: String?): String? =
        dn?.split(",")?.map { it.trim() }?.firstOrNull { it.startsWith("CN=", ignoreCase = true) }?.substring(3)?.trim()

    private fun queryDisplayName(uri: Uri): String? = try {
        activity.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
        }
    } catch (_: Exception) {
        null
    }
}
