package com.veilframe.app.launchers

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.veilframe.app.MainActivity
import com.veilframe.app.storage.CreateDocumentWithMime
import com.veilframe.app.tools.ToolMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * Encapsulates Activity Result Launchers and pending export payloads for MainActivity.
 * All launchers are registered synchronously during activity instantiation before lifecycle start.
 */
class MainActivityLaunchers(private val activity: MainActivity) {

    // Pending export buffers and files for SAF CreateDocument callbacks
    private var pendingMarkdownSaveContent: String? = null
    private data class PendingArtifact(val file: File, val ownedReview: Boolean) {
        fun release() { if (ownedReview) file.parentFile?.deleteRecursively() }
    }
    private var pendingArtifact: PendingArtifact? = null
    private var pendingImgStudioExportFile: File? = null
    private var pendingVidStudioExportFile: File? = null
    private var pendingDocScannerExportFile: File? = null
    private data class PendingCutout(val file: File, val owned: Boolean) {
        fun release() { if (owned) file.delete() }
    }
    private var pendingCutout: PendingCutout? = null

    /** The picker is activity-owned. A recreated activity cannot use an old pending payload. */
    fun releasePendingCutout() {
        pendingCutout?.release()
        pendingCutout = null
    }
    private var pendingPdfSignatureSaveBytes: ByteArray? = null
    private var pendingPdfUnlockSaveBytes: ByteArray? = null
    private var pendingPdfUnlockSaveFile: File? = null

    // Markdown file picker & Save As
    private val markdownPickerLauncher = activity.registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val name = activity.safStorageManager.getDisplayName(uri)?.lowercase(Locale.ROOT) ?: ""
            if (name.isNotEmpty() && !name.endsWith(".md") && !name.endsWith(".markdown")) {
                Toast.makeText(activity, "Please select a valid Markdown (.md) file", Toast.LENGTH_SHORT).show()
            } else {
                activity.safStorageManager.persistReadPermission(uri)
                activity.openMarkdownViewer(uri)
            }
        }
    }

    private val markdownSaveAsLauncher = activity.registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/markdown")
    ) { destUri ->
        val content = pendingMarkdownSaveContent
        pendingMarkdownSaveContent = null
        if (destUri != null && content != null) {
            activity.lifecycleScope.launch(Dispatchers.IO) {
                val success = try {
                    val stream = activity.contentResolver.openOutputStream(destUri, "wt")
                    if (stream != null) {
                        stream.use { out ->
                            out.write(content.toByteArray(Charsets.UTF_8))
                            out.flush()
                        }
                        true
                    } else {
                        false
                    }
                } catch (e: Exception) {
                    Log.e("VeilFrame", "Save As write failed: ${e.message}", e)
                    false
                }
                withContext(Dispatchers.Main) {
                    if (success) {
                        val name = DocumentFile.fromSingleUri(activity, destUri)?.name ?: "Document.md"
                        activity.markdownViewerController.onDocumentSavedAs(destUri, name)
                    } else {
                        Toast.makeText(activity, "Save As write failed", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    // Generic artifact picker owns the exact source selected before launch.
    private val exportDocumentLauncher = activity.registerForActivityResult(
        CreateDocumentWithMime()
    ) { destinationUri ->
        val artifact = pendingArtifact
        pendingArtifact = null
        if (destinationUri == null) {
            artifact?.release()
        } else if (artifact == null || !artifact.file.isFile) {
            artifact?.release()
            Toast.makeText(activity, "Original export unavailable; generate and review it again", Toast.LENGTH_LONG).show()
        } else {
            activity.lifecycleScope.launch(Dispatchers.IO) {
                try {
                    val success = activity.safStorageManager.copyFileToUri(artifact.file, destinationUri)
                    withContext(Dispatchers.Main) {
                        if (success) {
                            activity.consoleLogController.log("[EXPORT] Artifact written to storage")
                            Toast.makeText(activity, "Saved to device storage", Toast.LENGTH_LONG).show()
                        } else {
                            activity.consoleLogController.log("[ERR] Failed to write exported file to destination.")
                            Toast.makeText(activity, "Export write failed", Toast.LENGTH_LONG).show()
                        }
                    }
                } finally { artifact.release() }
            }
        }
    }

    // Media Studio SAF Export Launchers
    private val imgStudioExportLauncher = activity.registerForActivityResult(
        CreateDocumentWithMime()
    ) { destUri ->
        val file = pendingImgStudioExportFile
        pendingImgStudioExportFile = null
        if (destUri != null && file != null && file.exists()) {
            activity.lifecycleScope.launch(Dispatchers.IO) {
                val ok = activity.safStorageManager.copyFileToUri(file, destUri)
                withContext(Dispatchers.Main) {
                    if (ok) Toast.makeText(activity, "Image saved to device storage", Toast.LENGTH_LONG).show()
                    else Toast.makeText(activity, "Export failed", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private val vidStudioExportLauncher = activity.registerForActivityResult(
        CreateDocumentWithMime()
    ) { destUri ->
        val file = pendingVidStudioExportFile
        pendingVidStudioExportFile = null
        if (destUri != null && file != null && file.exists()) {
            activity.lifecycleScope.launch(Dispatchers.IO) {
                val ok = activity.safStorageManager.copyFileToUri(file, destUri)
                withContext(Dispatchers.Main) {
                    if (ok) Toast.makeText(activity, "Video saved to device storage", Toast.LENGTH_LONG).show()
                    else Toast.makeText(activity, "Export failed", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    // Studio SAF Pickers
    private val imgStudioPickerLauncher = activity.registerForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia()
    ) { uris ->
        if (!uris.isNullOrEmpty()) {
            activity.imageStudioController.handleImagesSelected(uris)
        }
    }

    private val imgStudioAddMoreLauncher = activity.registerForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia()
    ) { uris ->
        if (!uris.isNullOrEmpty()) {
            activity.imageStudioController.handleImagesAdded(uris)
        }
    }

    private val vidStudioPickerLauncher = activity.registerForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia()
    ) { uris ->
        if (!uris.isNullOrEmpty()) {
            activity.videoStudioController.handleVideosSelected(uris)
        }
    }

    private val vidStudioAddMoreLauncher = activity.registerForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia()
    ) { uris ->
        if (!uris.isNullOrEmpty()) {
            activity.videoStudioController.handleVideosAdded(uris)
        }
    }

    private val imgFolderPickerLauncher = activity.registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            activity.imageStudioController.onDestinationFolderSelected(uri)
        }
    }

    private val vidFolderPickerLauncher = activity.registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            activity.videoStudioController.onDestinationFolderSelected(uri)
        }
    }

    // Motion Lab Picker
    private val motionLabPickerLauncher = activity.registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            activity.workspaceHost.getOrInflateMotionLab()
            activity.motionLabController.setSource(uri)
        }
    }

    // Image Upscaler Pickers
    private fun handleImageUpscalerResult(uri: Uri?, sourceName: String) {
        if (uri != null) {
            activity.safStorageManager.persistReadPermission(uri)
            activity.workspaceHost.getOrInflateImageUpscaler()
            activity.imageUpscalerController.handleImageSelected(uri)
        } else {
            activity.consoleLogController.log("[UPSCALER] $sourceName returned no image.")
        }
    }

    private val imgUpscalerDocumentLauncher = activity.registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        handleImageUpscalerResult(uri, "System document picker")
    }

    private val imgUpscalerVisualMediaLauncher = activity.registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        handleImageUpscalerResult(uri, "Visual photo picker")
    }

    private val modelPickerLauncher = activity.registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            activity.safStorageManager.persistReadPermission(uri)
            activity.workspaceHost.getOrInflateImageUpscaler()
            activity.imageUpscalerController.handleCustomModelImport(uri)
        }
    }

    // Home Intake Pickers
    private val homePhotoPickerLauncher = activity.registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            activity.handleHomeFileIntake(uri)
        }
    }

    private val homeVideoPickerLauncher = activity.registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            activity.handleHomeFileIntake(uri)
        }
    }

    private val homeDocPickerLauncher = activity.registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            activity.safStorageManager.persistReadPermission(uri)
            activity.handleHomeFileIntake(uri)
        }
    }

    private val homeFilePickerLauncher = activity.registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            activity.safStorageManager.persistReadPermission(uri)
            activity.handleHomeFileIntake(uri)
        }
    }

    // Standard Tools Pickers
    private val visualMediaPickerLauncher = activity.registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            activity.handleSingleFileSelected(uri)
        }
    }

    private val filePickerLauncher = activity.registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            activity.safStorageManager.persistReadPermission(uri)
            activity.handleSingleFileSelected(uri)
        }
    }

    private val folderPickerLauncher = activity.registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            activity.safStorageManager.persistReadWritePermission(uri)
            activity.handleFolderSelected(uri)
        }
    }

    // Document Scanner Launchers
    private val docScannerCameraPermissionLauncher = activity.registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            activity.workspaceHost.getOrInflateDocScanner()
            activity.docScannerController.openCameraViewfinder()
        } else {
            Toast.makeText(activity, "Camera permission is required to scan documents", Toast.LENGTH_SHORT).show()
        }
    }

    private val docScannerCameraLauncher = activity.registerForActivityResult(
        ActivityResultContracts.TakePicturePreview()
    ) { bitmap ->
        if (bitmap != null) {
            activity.workspaceHost.getOrInflateDocScanner()
            activity.docScannerController.handleCameraPhotoCaptured(bitmap)
        }
    }

    private val docScannerPhotosLauncher = activity.registerForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia()
    ) { uris ->
        if (!uris.isNullOrEmpty()) {
            activity.workspaceHost.getOrInflateDocScanner()
            activity.docScannerController.handlePhotosImported(uris)
        }
    }

    private val docScannerFilesLauncher = activity.registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (!uris.isNullOrEmpty()) {
            activity.workspaceHost.getOrInflateDocScanner()
            activity.docScannerController.handlePhotosImported(uris)
        }
    }

    private val docScannerExportLauncher = activity.registerForActivityResult(
        CreateDocumentWithMime()
    ) { destUri ->
        val file = pendingDocScannerExportFile
        pendingDocScannerExportFile = null
        if (destUri != null && file != null) {
            activity.lifecycleScope.launch(Dispatchers.IO) {
                val ok = activity.safStorageManager.copyFileToUriVerified(file, destUri)
                withContext(Dispatchers.Main) {
                    if (ok) {
                        Toast.makeText(activity, "Document saved and verified", Toast.LENGTH_LONG).show()
                    } else {
                        Toast.makeText(activity, "Document save could not be verified", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        } else if (destUri != null) {
            Toast.makeText(activity, "Document export expired; generate it again", Toast.LENGTH_LONG).show()
        }
    }

    // Background Remover Launchers
    private val bgRemoverPickerLauncher = activity.registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            activity.workspaceHost.getOrInflateBackgroundRemover()
            activity.backgroundRemoverController.handleImageSelected(uri)
        }
    }

    private val bgRemoverExportLauncher = activity.registerForActivityResult(
        CreateDocumentWithMime()
    ) { destUri ->
        val artifact = pendingCutout
        pendingCutout = null
        if (artifact != null && destUri != null) {
            try {
                val transfer = activity.lifecycleScope.launch(Dispatchers.IO) {
                    val ok = activity.safStorageManager.copyFileToUriVerified(artifact.file, destUri)
                    withContext(Dispatchers.Main) {
                        if (ok) Toast.makeText(activity, "Cutout saved to storage", Toast.LENGTH_LONG).show()
                        else Toast.makeText(activity, "Failed to save cutout to storage", Toast.LENGTH_SHORT).show()
                    }
                }
                transfer.invokeOnCompletion { artifact.release() }
            } catch (failure: Throwable) {
                artifact.release()
                throw failure
            }
        } else {
            artifact?.release()
            if (destUri != null) Toast.makeText(activity, "Cutout export expired; generate it again", Toast.LENGTH_LONG).show()
        }
    }

    // Image Quality Launcher
    private val qualityPickerLauncher = activity.registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            activity.imageQualityController.handleImageSelected(uri)
        }
    }

    // Provenance Launcher
    private val provenancePickerLauncher = activity.registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            activity.safStorageManager.persistReadPermission(uri)
            activity.workspaceHost.getOrInflateProvenance()
            activity.provenanceController.handleFileSelected(uri)
        }
    }

    // PDF Signature Launchers
    private val pdfSignaturePickerLauncher = activity.registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            activity.safStorageManager.persistReadPermission(uri)
            activity.workspaceHost.getOrInflatePdfSignature()
            activity.pdfSignatureController.handlePdfSelected(uri)
        }
    }

    private val pdfSignatureSaveLauncher = activity.registerForActivityResult(
        CreateDocumentWithMime()
    ) { destUri ->
        val bytes = pendingPdfSignatureSaveBytes
        pendingPdfSignatureSaveBytes = null
        if (destUri != null && bytes != null) {
            activity.lifecycleScope.launch(Dispatchers.IO) {
                try {
                    activity.contentResolver.openOutputStream(destUri)?.use { it.write(bytes) }
                    withContext(Dispatchers.Main) {
                        Toast.makeText(activity, "Validated PDF saved to storage", Toast.LENGTH_LONG).show()
                    }
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(activity, "Failed to save PDF: ${e.message}", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private val pdfCaCertPickerLauncher = activity.registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            activity.safStorageManager.persistReadPermission(uri)
            if (activity.isPdfSignatureControllerInitialized) {
                activity.pdfSignatureController.handleCaCertImported(uri)
            }
        }
    }

    // PDF Unlock Launchers
    private val pdfUnlockPickerLauncher = activity.registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            activity.safStorageManager.persistReadPermission(uri)
            activity.workspaceHost.getOrInflatePdfUnlock()
            activity.pdfUnlockController.handlePdfSelected(uri)
        }
    }

    private val pdfUnlockSaveLauncher = activity.registerForActivityResult(
        CreateDocumentWithMime()
    ) { destUri ->
        val bytes = pendingPdfUnlockSaveBytes
        val sourceFile = pendingPdfUnlockSaveFile
        pendingPdfUnlockSaveBytes = null
        pendingPdfUnlockSaveFile = null
        if (destUri != null && (bytes != null || sourceFile != null)) {
            activity.lifecycleScope.launch(Dispatchers.IO) {
                try {
                    if (sourceFile != null) {
                        if (!sourceFile.isFile || sourceFile.length() <= 0L ||
                            !activity.safStorageManager.copyFileToUri(sourceFile, destUri)
                        ) {
                            throw java.io.IOException("Failed to copy the unlocked PDF to storage")
                        }
                    } else {
                        activity.contentResolver.openOutputStream(destUri)?.use { out ->
                            out.write(requireNotNull(bytes))
                        } ?: throw java.io.IOException("Unable to open selected destination")
                    }
                    withContext(Dispatchers.Main) {
                        if (activity.isPdfUnlockControllerInitialized) activity.pdfUnlockController.onSaveResult(true)
                        Toast.makeText(activity, "Unlocked PDF saved to storage", Toast.LENGTH_LONG).show()
                    }
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        if (activity.isPdfUnlockControllerInitialized) activity.pdfUnlockController.onSaveResult(false)
                        Toast.makeText(activity, "Failed to save PDF: ${e.message}", Toast.LENGTH_SHORT).show()
                    }
                } finally {
                    // The picker owns only this hardlink/staged file, not the
                    // unlocked source retained by the workspace for printing.
                    sourceFile?.delete()
                }
            }
        } else {
            // User dismissed the system picker without selecting a destination.
            sourceFile?.delete()
            if (activity.isPdfUnlockControllerInitialized) activity.pdfUnlockController.onSaveResult(false)
        }
    }

    // Notification Permission Launcher
    private val notificationPermissionLauncher = activity.registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (!isGranted) {
            Log.i("VeilFrame", "POST_NOTIFICATIONS permission declined by user.")
        }
    }

    // QR Studio Launchers
    private val qrCameraPermissionLauncher = activity.registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (activity.isQrStudioControllerInitialized) {
            activity.qrStudioController.onCameraPermissionResult(isGranted)
        }
    }

    private val qrGalleryDecodeLauncher = activity.registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        uri?.let {
            if (activity.isQrStudioControllerInitialized) {
                activity.qrStudioController.handleGalleryDecode(it)
            }
        }
    }

    private val qrLogoPickerLauncher = activity.registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let {
            activity.safStorageManager.persistReadPermission(it)
            if (activity.isQrStudioControllerInitialized) {
                activity.qrStudioController.handleLogoSelected(it)
            }
        }
    }

    private val qrBackdropPickerLauncher = activity.registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let {
            activity.safStorageManager.persistReadPermission(it)
            if (activity.isQrStudioControllerInitialized) {
                activity.qrStudioController.handleBackdropSelected(it)
            }
        }
    }

    private val qrSourceImagePickerLauncher = activity.registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let {
            activity.safStorageManager.persistReadPermission(it)
            if (activity.isQrStudioControllerInitialized) {
                activity.qrStudioController.handleSourceSelected(it)
            }
        }
    }

    private val qrBgImagePickerLauncher = activity.registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let {
            activity.safStorageManager.persistReadPermission(it)
            if (activity.isQrStudioControllerInitialized) {
                activity.qrStudioController.handleBgImageSelected(it)
            }
        }
    }

    private val qrResampleBackdropPickerLauncher = activity.registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let {
            activity.safStorageManager.persistReadPermission(it)
            if (activity.isQrStudioControllerInitialized) {
                activity.qrStudioController.handleResampleBackdropSelected(it)
            }
        }
    }

    // Public Trigger APIs

    fun launchMarkdownPicker() {
        markdownPickerLauncher.launch(arrayOf("text/markdown", "text/x-markdown"))
    }

    fun launchMarkdownSaveAs(suggestedName: String, content: String) {
        pendingMarkdownSaveContent = content
        markdownSaveAsLauncher.launch(suggestedName)
    }

    fun launchExportDocument(
        fileName: String, mimeType: String,
        sourceFile: File? = activity.toolSessionManager.currentState.lastGeneratedFile,
        ownedReview: Boolean = false
    ): Boolean {
        if (sourceFile == null || !sourceFile.isFile || pendingArtifact != null) {
            Toast.makeText(activity, "Export unavailable or another save is pending", Toast.LENGTH_SHORT).show()
            return false
        }
        val artifact = PendingArtifact(sourceFile, ownedReview)
        pendingArtifact = artifact
        return try {
            exportDocumentLauncher.launch(fileName to mimeType)
            true
        } catch (failure: Exception) {
            pendingArtifact = null
            Toast.makeText(activity, "Cannot open export picker: ${failure.message}", Toast.LENGTH_LONG).show()
            false
        }
    }

    fun launchImgStudioExport(file: File, mime: String = activity.safStorageManager.getExportMimeType(file)) {
        pendingImgStudioExportFile = file
        imgStudioExportLauncher.launch(file.name to mime)
    }

    fun launchVidStudioExport(file: File, mime: String = activity.safStorageManager.getExportMimeType(file)) {
        pendingVidStudioExportFile = file
        vidStudioExportLauncher.launch(file.name to mime)
    }

    fun launchImgStudioPicker(request: PickVisualMediaRequest = PickVisualMediaRequest.Builder().setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly).build()) {
        imgStudioPickerLauncher.launch(request)
    }

    fun launchImgStudioAddMore(request: PickVisualMediaRequest = PickVisualMediaRequest.Builder().setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly).build()) {
        imgStudioAddMoreLauncher.launch(request)
    }

    fun launchVidStudioPicker(request: PickVisualMediaRequest = PickVisualMediaRequest.Builder().setMediaType(ActivityResultContracts.PickVisualMedia.VideoOnly).build()) {
        vidStudioPickerLauncher.launch(request)
    }

    fun launchVidStudioAddMore(request: PickVisualMediaRequest = PickVisualMediaRequest.Builder().setMediaType(ActivityResultContracts.PickVisualMedia.VideoOnly).build()) {
        vidStudioAddMoreLauncher.launch(request)
    }

    fun launchImgFolderPicker() {
        imgFolderPickerLauncher.launch(null)
    }

    fun launchVidFolderPicker() {
        vidFolderPickerLauncher.launch(null)
    }

    fun launchMotionLabPicker(mimes: Array<String> = arrayOf("video/*")) {
        motionLabPickerLauncher.launch(mimes)
    }

    fun openImageUpscalerPicker() {
        if (ActivityResultContracts.PickVisualMedia.isPhotoPickerAvailable(activity)) {
            val options = arrayOf("Photo Gallery", "Browse Files & Storage (SAF)")
            MaterialAlertDialogBuilder(activity)
                .setTitle("Select Image Source")
                .setItems(options) { _, which ->
                    if (which == 0) {
                        try {
                            imgUpscalerVisualMediaLauncher.launch(
                                PickVisualMediaRequest.Builder().setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly).build()
                            )
                        } catch (e: Exception) {
                            activity.consoleLogController.log("[UPSCALER] PhotoPicker launch failed: ${e.message}")
                            imgUpscalerDocumentLauncher.launch(arrayOf("image/*"))
                        }
                    } else {
                        imgUpscalerDocumentLauncher.launch(arrayOf("image/*"))
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        } else {
            imgUpscalerDocumentLauncher.launch(arrayOf("image/*"))
        }
    }

    fun launchModelPicker(mimes: Array<String> = arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) {
        modelPickerLauncher.launch(mimes)
    }

    fun launchHomePhotoPicker(request: PickVisualMediaRequest = PickVisualMediaRequest.Builder().setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly).build()) {
        homePhotoPickerLauncher.launch(request)
    }

    fun launchHomeVideoPicker(request: PickVisualMediaRequest = PickVisualMediaRequest.Builder().setMediaType(ActivityResultContracts.PickVisualMedia.VideoOnly).build()) {
        homeVideoPickerLauncher.launch(request)
    }

    fun launchHomeDocPicker(mimes: Array<String> = arrayOf("application/pdf", "text/*", "application/*")) {
        homeDocPickerLauncher.launch(mimes)
    }

    fun launchHomeFilePicker(mimes: Array<String> = arrayOf("*/*")) {
        homeFilePickerLauncher.launch(mimes)
    }

    fun launchFolderPicker() {
        folderPickerLauncher.launch(null)
    }

    fun openFilePickerForCurrentTool(toolMode: ToolMode?) {
        when (toolMode) {
            ToolMode.VIDEO_CLEANER -> {
                if (ActivityResultContracts.PickVisualMedia.isPhotoPickerAvailable(activity)) {
                    visualMediaPickerLauncher.launch(
                        PickVisualMediaRequest.Builder()
                            .setMediaType(ActivityResultContracts.PickVisualMedia.VideoOnly)
                            .build()
                    )
                } else {
                    filePickerLauncher.launch(arrayOf("video/*"))
                }
            }
            ToolMode.IMAGE_CLEANER -> {
                if (ActivityResultContracts.PickVisualMedia.isPhotoPickerAvailable(activity)) {
                    visualMediaPickerLauncher.launch(
                        PickVisualMediaRequest.Builder()
                            .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            .build()
                    )
                } else {
                    filePickerLauncher.launch(arrayOf("image/*"))
                }
            }
            else -> {
                filePickerLauncher.launch(arrayOf("*/*"))
            }
        }
    }

    fun launchDocScannerCameraPermission() {
        docScannerCameraPermissionLauncher.launch(android.Manifest.permission.CAMERA)
    }

    fun launchDocScannerPhotos(request: PickVisualMediaRequest = PickVisualMediaRequest.Builder().setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly).build()) {
        docScannerPhotosLauncher.launch(request)
    }

    fun launchDocScannerFiles(mimes: Array<String>) {
        docScannerFilesLauncher.launch(mimes)
    }

    fun launchDocScannerExport(file: File, mime: String): Boolean {
        if (!file.isFile || file.length() <= 0L || pendingDocScannerExportFile != null) {
            Toast.makeText(activity, "Document unavailable or a save is already pending", Toast.LENGTH_SHORT).show()
            return false
        }
        pendingDocScannerExportFile = file
        return try {
            docScannerExportLauncher.launch(file.name to mime)
            true
        } catch (failure: Exception) {
            pendingDocScannerExportFile = null
            Toast.makeText(activity, "Cannot open document save picker", Toast.LENGTH_LONG).show()
            false
        }
    }

    fun launchBgRemoverPicker(request: PickVisualMediaRequest = PickVisualMediaRequest.Builder().setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly).build()) {
        bgRemoverPickerLauncher.launch(request)
    }

    fun launchBgRemoverExport(
        file: File, mime: String = activity.safStorageManager.getExportMimeType(file), owned: Boolean = false
    ): Boolean {
        if (!file.isFile || file.length() <= 0L || pendingCutout != null) {
            Toast.makeText(activity, "Cutout unavailable or a save is already pending", Toast.LENGTH_SHORT).show()
            return false
        }
        pendingCutout = PendingCutout(file, owned)
        return try {
            bgRemoverExportLauncher.launch(file.name to mime)
            true
        } catch (failure: Exception) {
            // The caller still owns the file when launch fails.
            pendingCutout = null
            Toast.makeText(activity, "Cannot open cutout save picker", Toast.LENGTH_LONG).show()
            false
        }
    }

    fun launchQualityPicker(request: PickVisualMediaRequest = PickVisualMediaRequest.Builder().setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly).build()) {
        qualityPickerLauncher.launch(request)
    }

    fun launchProvenancePicker(mimes: Array<String> = arrayOf("*/*")) {
        provenancePickerLauncher.launch(mimes)
    }

    fun launchPdfSignaturePicker(mimes: Array<String> = arrayOf("application/pdf")) {
        pdfSignaturePickerLauncher.launch(mimes)
    }

    fun launchPdfSignatureSave(fileName: String, bytes: ByteArray) {
        pendingPdfSignatureSaveBytes = bytes
        pdfSignatureSaveLauncher.launch(fileName to "application/pdf")
    }

    fun launchPdfCaCertPicker(mimes: Array<String> = arrayOf("application/x-x509-ca-cert", "application/pkix-cert", "*/*")) {
        pdfCaCertPickerLauncher.launch(mimes)
    }

    fun launchPdfUnlockPicker(mimes: Array<String> = arrayOf("application/pdf")) {
        pdfUnlockPickerLauncher.launch(mimes)
    }

    fun launchPdfUnlockSave(fileName: String, bytes: ByteArray) {
        pendingPdfUnlockSaveFile = null
        pendingPdfUnlockSaveBytes = bytes
        pdfUnlockSaveLauncher.launch(fileName to "application/pdf")
    }

    fun launchPdfUnlockSave(fileName: String, sourceFile: File) {
        require(sourceFile.isFile && sourceFile.length() > 0L) { "Missing decrypted PDF" }
        val staged = File(
            activity.cacheDir, "veilframe_unlock_save_${java.util.UUID.randomUUID()}.pdf"
        )
        // Internal cache is on one filesystem; hardlinking is normally O(1)
        // and keeps the SAF handoff valid even if the workspace is discarded.
        val linked = try {
            java.nio.file.Files.createLink(staged.toPath(), sourceFile.toPath())
            true
        } catch (_: Exception) {
            false
        }
        if (linked) {
            pendingPdfUnlockSaveBytes = null
            pendingPdfUnlockSaveFile = staged
            pdfUnlockSaveLauncher.launch(fileName to "application/pdf")
        } else {
            // FAT/emulated providers can reject hardlinks. Copy on IO, never Main.
            activity.lifecycleScope.launch(Dispatchers.IO) {
                try {
                    sourceFile.inputStream().buffered().use { input ->
                        staged.outputStream().buffered().use { output ->
                            input.copyTo(output, 64 * 1024)
                        }
                    }
                    withContext(Dispatchers.Main) {
                        pendingPdfUnlockSaveBytes = null
                        pendingPdfUnlockSaveFile = staged
                        pdfUnlockSaveLauncher.launch(fileName to "application/pdf")
                    }
                } catch (e: Exception) {
                    staged.delete()
                    withContext(Dispatchers.Main) {
                        if (activity.isPdfUnlockControllerInitialized) activity.pdfUnlockController.onSaveResult(false)
                        Toast.makeText(activity, "Could not prepare unlocked PDF: ${e.message}", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    fun launchNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    fun launchQrCameraPermission() {
        qrCameraPermissionLauncher.launch(android.Manifest.permission.CAMERA)
    }

    fun launchQrGalleryDecode() {
        qrGalleryDecodeLauncher.launch("image/*")
    }

    fun launchQrLogoPicker() {
        qrLogoPickerLauncher.launch(arrayOf("image/*", "video/*"))
    }

    fun launchQrBackdropPicker() {
        qrBackdropPickerLauncher.launch(arrayOf("image/*"))
    }

    fun launchQrSourceImagePicker() {
        qrSourceImagePickerLauncher.launch(arrayOf("image/*", "video/*"))
    }

    fun launchQrBgImagePicker() {
        qrBgImagePickerLauncher.launch(arrayOf("image/*"))
    }

    fun launchQrResampleBackdropPicker() {
        qrResampleBackdropPickerLauncher.launch(arrayOf("image/*"))
    }
}
