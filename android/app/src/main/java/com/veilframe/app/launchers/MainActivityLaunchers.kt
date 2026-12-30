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
import com.veilframe.app.MainActivity
import com.veilframe.app.storage.CreateDocumentWithMime
import com.veilframe.app.tools.ToolMode
import com.veilframe.app.ui.compose.components.VfDialogOption
import com.veilframe.app.ui.compose.components.showVfChoiceDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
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
    private data class PendingMarkdown(val content: String,val generation: Long)
    private var pendingMarkdownSaveContent: PendingMarkdown? = null
    private var markdownTransferActive=false
    private val artifactExport=FileExportPicker(activity,"Artifact") { success ->
        activity.consoleLogController.log(if(success) "[EXPORT] Artifact written and verified" else "[ERR] Artifact export failed")
    }
    private val imageExport=FileExportPicker(activity,"Image")
    private val videoExport=FileExportPicker(activity,"Video")
    private val scannerExport=FileExportPicker(activity,"Document")
    private val cutoutExport=FileExportPicker(activity,"Cutout")
    private val signatureExport=FileExportPicker(activity,"Validated PDF",reportCancellation=true) { success ->
        if(activity.isPdfSignatureControllerInitialized) activity.pdfSignatureController.onSaveResult(success)
    }
    private val unlockExport=FileExportPicker(activity,"Unlocked PDF",reportCancellation=true) { success ->
        if(activity.isPdfUnlockControllerInitialized) activity.pdfUnlockController.onSaveResult(success)
    }

    /** A recreated activity cannot use an old pending payload. */
    fun releasePendingExports() {
        pendingMarkdownSaveContent=null
        artifactExport.dispose()
        imageExport.dispose()
        videoExport.dispose()
        scannerExport.dispose()
        cutoutExport.dispose()
        signatureExport.dispose()
        unlockExport.dispose()
    }

    // Markdown file picker & Save As
    private val markdownPickerLauncher = activity.registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val name = activity.safStorageManager.getDisplayName(uri).lowercase(Locale.ROOT)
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
        val pending=pendingMarkdownSaveContent
        pendingMarkdownSaveContent=null
        if(destUri!=null && pending!=null) {
            markdownTransferActive=true
            activity.lifecycleScope.launch {
                try {
                    val name=withContext(Dispatchers.IO) {
                        if(activity.safStorageManager.copyBytesToUriVerified(
                            pending.content.toByteArray(Charsets.UTF_8),destUri,allowEmpty=true)) {
                            activity.safStorageManager.persistReadWritePermission(destUri)
                            activity.safStorageManager.getDisplayName(destUri)
                        } else null
                    }
                    if(name!=null) {
                        activity.markdownViewerController.onDocumentSavedAs(destUri,name,pending.generation,pending.content)
                    } else Toast.makeText(activity,"Save As could not be verified",Toast.LENGTH_LONG).show()
                } finally {
                    markdownTransferActive=false
                    activity.markdownViewerController.finishSaveAs(pending.generation)
                }
            }
        } else {
            if(pending!=null) activity.markdownViewerController.finishSaveAs(pending.generation)
            if(destUri!=null) Toast.makeText(activity,"Original document unavailable; save again",Toast.LENGTH_LONG).show()
        }
    }

    // Each registered picker owns a verified private snapshot.
    private val exportDocumentLauncher = activity.registerForActivityResult(
        CreateDocumentWithMime()
    ) { uri -> artifactExport.result(uri) }

    private val imgStudioExportLauncher = activity.registerForActivityResult(
        CreateDocumentWithMime()
    ) { uri -> imageExport.result(uri) }

    private val vidStudioExportLauncher = activity.registerForActivityResult(
        CreateDocumentWithMime()
    ) { uri -> videoExport.result(uri) }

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

    private val vidAudioOverlayPickerLauncher = activity.registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (!uris.isNullOrEmpty()) {
            activity.videoStudioController.handleAudioTracksAdded(uris)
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
            activity.handleHomeFileIntake(uri, com.veilframe.app.ui.intake.HomeIntakeSource.PHOTO)
        }
    }

    private val homeVideoPickerLauncher = activity.registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            activity.handleHomeFileIntake(uri, com.veilframe.app.ui.intake.HomeIntakeSource.VIDEO)
        }
    }

    private val homeDocPickerLauncher = activity.registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            activity.safStorageManager.persistReadPermission(uri)
            activity.handleHomeFileIntake(uri, com.veilframe.app.ui.intake.HomeIntakeSource.DOC)
        }
    }

    private val homeFilePickerLauncher = activity.registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            activity.safStorageManager.persistReadPermission(uri)
            activity.handleHomeFileIntake(uri, com.veilframe.app.ui.intake.HomeIntakeSource.ANY)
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
    ) { uri -> scannerExport.result(uri) }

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
    ) { uri -> cutoutExport.result(uri) }

    private val redactPickerLauncher = activity.registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) activity.imageStudioController.openForRedaction(uri)
    }

    fun launchRedactionPicker() {
        redactPickerLauncher.launch(PickVisualMediaRequest.Builder()
            .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly).build())
    }

    private val qualityFileLauncher = activity.registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            activity.safStorageManager.persistReadPermission(uri)
            activity.imageQualityController.handleImageSelected(uri)
        }
    }

    fun launchQualityFilePicker() = qualityFileLauncher.launch(arrayOf("image/*"))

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
    ) { destUri -> signatureExport.result(destUri) }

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
    ) { destUri -> unlockExport.result(destUri) }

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

    companion object {
        val QR_IMAGE_MIME_TYPES = arrayOf(
            "image/webp",
            "image/png",
            "image/jpeg",
            "image/gif",
            "image/bmp",
            "image/avif",
            "image/heic",
            "image/heif",
            "image/*",
        )

        val QR_ANIMATED_MEDIA_MIME_TYPES = arrayOf(
            "image/gif",
            "image/webp",
            "image/*",
            "video/*",
        )
    }

    private fun registerQrVisualImagePicker(onUri: (Uri) -> Unit) =
        activity.registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            uri?.let {
                activity.safStorageManager.persistReadPermission(it)
                if (activity.isQrStudioControllerInitialized) onUri(it)
            }
        }

    private val qrGalleryDecodeLauncher = activity.registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (activity.isQrStudioControllerInitialized) {
            // A cancelled picker must release the live scanner too.
            activity.qrStudioController.handleGalleryDecode(uri)
        }
    }

    private val qrGalleryDecodeDocLauncher = activity.registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (activity.isQrStudioControllerInitialized) {
            activity.qrStudioController.handleGalleryDecode(uri)
        }
    }

    private val qrLogoVisualLauncher = registerQrVisualImagePicker {
        activity.qrStudioController.handleLogoSelected(it)
    }

    private val qrBackdropVisualLauncher = registerQrVisualImagePicker {
        activity.qrStudioController.handleBackdropSelected(it)
    }

    private val qrSourceVisualLauncher = registerQrVisualImagePicker {
        activity.qrStudioController.handleSourceSelected(it)
    }

    private val qrBgVisualLauncher = registerQrVisualImagePicker {
        activity.qrStudioController.handleBgImageSelected(it)
    }

    private val qrResampleBackdropVisualLauncher = registerQrVisualImagePicker {
        activity.qrStudioController.handleResampleBackdropSelected(it)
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
        if(pendingMarkdownSaveContent!=null || markdownTransferActive) {
            Toast.makeText(activity,"Another Markdown save is pending",Toast.LENGTH_SHORT).show()
            return
        }
        val generation=activity.markdownViewerController.saveGeneration
        if(!activity.markdownViewerController.beginSaveAs(generation,content)) {
            Toast.makeText(activity,"Document changed or a save is already active",Toast.LENGTH_SHORT).show()
            return
        }
        pendingMarkdownSaveContent=PendingMarkdown(content,generation)
        try { markdownSaveAsLauncher.launch(suggestedName) }
        catch (_: Exception) {
            pendingMarkdownSaveContent=null
            activity.markdownViewerController.finishSaveAs(generation)
            Toast.makeText(activity,"Cannot open Markdown save picker",Toast.LENGTH_LONG).show()
        }
    }

    fun launchExportDocument(
        fileName: String, mimeType: String,
        sourceFile: File? = activity.toolSessionManager.currentState.lastGeneratedFile,
        ownedReview: Boolean = false
    ): Boolean = artifactExport.request(sourceFile,fileName,mimeType,
        releaseSource={ if(ownedReview) sourceFile?.parentFile?.deleteRecursively() }) {
        exportDocumentLauncher.launch(it)
    }

    fun launchImgStudioExport(file: File, mime: String = activity.safStorageManager.getExportMimeType(file)) {
        imageExport.request(file,file.name,mime) { imgStudioExportLauncher.launch(it) }
    }

    fun launchVidStudioExport(file: File, mime: String = activity.safStorageManager.getExportMimeType(file)) {
        videoExport.request(file,file.name,mime) { vidStudioExportLauncher.launch(it) }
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

    fun launchVidAudioOverlayPicker(mimes: Array<String> = arrayOf("audio/*")) {
        vidAudioOverlayPickerLauncher.launch(mimes)
    }

    fun launchMotionLabPicker(mimes: Array<String> = arrayOf("video/*")) {
        motionLabPickerLauncher.launch(mimes)
    }

    fun openImageUpscalerPicker() {
        if (ActivityResultContracts.PickVisualMedia.isPhotoPickerAvailable(activity)) {
            showVfChoiceDialog(
                activity = activity,
                title = "Select Image Source",
                options = listOf(
                    VfDialogOption(
                        title = "Photo Gallery",
                        subtitle = "Pick from recent photos",
                        onClick = {
                            try {
                                imgUpscalerVisualMediaLauncher.launch(
                                    PickVisualMediaRequest.Builder().setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly).build()
                                )
                            } catch (e: Exception) {
                                activity.consoleLogController.log("[UPSCALER] PhotoPicker launch failed: ${e.message}")
                                imgUpscalerDocumentLauncher.launch(arrayOf("image/*"))
                            }
                        },
                    ),
                    VfDialogOption(
                        title = "Browse Files & Storage (SAF)",
                        subtitle = "Preserve original file format and metadata",
                        onClick = { imgUpscalerDocumentLauncher.launch(arrayOf("image/*")) },
                    ),
                ),
            )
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

    fun launchDocScannerExport(file: File, mime: String): Boolean =
        scannerExport.request(file,file.name,mime,releaseSource={ file.delete() }) {
            docScannerExportLauncher.launch(it)
        }

    fun launchBgRemoverPicker(request: PickVisualMediaRequest = PickVisualMediaRequest.Builder().setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly).build()) {
        bgRemoverPickerLauncher.launch(request)
    }

    fun launchBgRemoverExport(
        file: File, mime: String = activity.safStorageManager.getExportMimeType(file), owned: Boolean = false
    ): Boolean = cutoutExport.request(file,file.name,mime,releaseSource={ if(owned) file.delete() }) {
        bgRemoverExportLauncher.launch(it)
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
        if(!signatureExport.requestBytes(bytes,fileName,"application/pdf") { pdfSignatureSaveLauncher.launch(it) }) {
            if(activity.isPdfSignatureControllerInitialized) activity.pdfSignatureController.onSaveResult(false)
        }
    }

    fun launchPdfCaCertPicker(mimes: Array<String> = arrayOf("application/x-x509-ca-cert", "application/pkix-cert", "*/*")) {
        pdfCaCertPickerLauncher.launch(mimes)
    }

    fun launchPdfUnlockPicker(mimes: Array<String> = arrayOf("application/pdf")) {
        pdfUnlockPickerLauncher.launch(mimes)
    }

    fun launchPdfUnlockSave(fileName: String, bytes: ByteArray) {
        if(!unlockExport.requestBytes(bytes,fileName,"application/pdf") { pdfUnlockSaveLauncher.launch(it) }) {
            if(activity.isPdfUnlockControllerInitialized) activity.pdfUnlockController.onSaveResult(false)
        }
    }

    fun launchPdfUnlockSave(fileName: String, sourceFile: File) {
        if(!unlockExport.request(sourceFile,fileName,"application/pdf") { pdfUnlockSaveLauncher.launch(it) }) {
            if(activity.isPdfUnlockControllerInitialized) activity.pdfUnlockController.onSaveResult(false)
        }
    }

    fun launchNotificationPermission() {
        notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    fun launchQrCameraPermission() {
        qrCameraPermissionLauncher.launch(android.Manifest.permission.CAMERA)
    }

    private fun launchQrImageScopedPicker(
        visualLauncher: androidx.activity.result.ActivityResultLauncher<PickVisualMediaRequest>,
        documentLauncher: androidx.activity.result.ActivityResultLauncher<Array<String>>,
    ) {
        if (ActivityResultContracts.PickVisualMedia.isPhotoPickerAvailable(activity)) {
            showVfChoiceDialog(
                activity = activity,
                title = "Select Image",
                options = listOf(
                    VfDialogOption(
                        title = "Photo Gallery",
                        subtitle = "Pick PNG, JPEG, WebP, GIF, HEIC, or AVIF images",
                        onClick = {
                            try {
                                visualLauncher.launch(
                                    PickVisualMediaRequest.Builder()
                                        .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                        .build()
                                )
                            } catch (_: Exception) {
                                documentLauncher.launch(QR_IMAGE_MIME_TYPES)
                            }
                        },
                    ),
                    VfDialogOption(
                        title = "Browse Image Files (SAF)",
                        subtitle = "Choose image files from Downloads or folders",
                        onClick = { documentLauncher.launch(QR_IMAGE_MIME_TYPES) },
                    ),
                ),
            )
        } else {
            documentLauncher.launch(QR_IMAGE_MIME_TYPES)
        }
    }

    fun launchQrGalleryDecode() {
        if (ActivityResultContracts.PickVisualMedia.isPhotoPickerAvailable(activity)) {
            try {
                qrGalleryDecodeLauncher.launch(
                    PickVisualMediaRequest.Builder()
                        .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        .build()
                )
                return
            } catch (_: Exception) {
                // Fall through to image-scoped SAF document picker.
            }
        }
        qrGalleryDecodeDocLauncher.launch(QR_IMAGE_MIME_TYPES)
    }

    fun launchQrLogoPicker() {
        launchQrImageScopedPicker(qrLogoVisualLauncher, qrLogoPickerLauncher)
    }

    fun launchQrAnimatedLogoPicker() {
        qrLogoPickerLauncher.launch(QR_ANIMATED_MEDIA_MIME_TYPES)
    }

    fun launchQrBackdropPicker() {
        launchQrImageScopedPicker(qrBackdropVisualLauncher, qrBackdropPickerLauncher)
    }

    fun launchQrSourceImagePicker() {
        launchQrImageScopedPicker(qrSourceVisualLauncher, qrSourceImagePickerLauncher)
    }

    fun launchQrAnimatedSourcePicker() {
        qrSourceImagePickerLauncher.launch(QR_ANIMATED_MEDIA_MIME_TYPES)
    }

    fun launchQrBgImagePicker() {
        launchQrImageScopedPicker(qrBgVisualLauncher, qrBgImagePickerLauncher)
    }

    fun launchQrResampleBackdropPicker() {
        launchQrImageScopedPicker(qrResampleBackdropVisualLauncher, qrResampleBackdropPickerLauncher)
    }
}
