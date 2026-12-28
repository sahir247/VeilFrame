package com.veilframe.app.pdf

import android.net.Uri
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.compose.ui.platform.ComposeView
import com.veilframe.app.navigation.MainNavigationController
import com.veilframe.app.navigation.ScreenState
import com.veilframe.app.navigation.ToolWorkStateContract
import com.veilframe.app.storage.CreateDocumentWithMime
import com.veilframe.app.storage.SafStorageManager
import com.veilframe.app.workspace.WorkspaceHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Modular coordinator orchestrating the universal PDF Operations Suite:
 * - PDF Studio Hub
 * - Watermark PDF (live preview, opacity, tamper-proof security mesh)
 * - Extract Text & OCR (embedded streams + in-place ML Kit optical fallback)
 * - Extract Pages (as PDF document or high-res WebP/PNG/JPG image gallery)
 * - Flatten PDF (interactive Before vs After comparison)
 * - Print Imposition Studio (booklets, N-Up, zines)
 * - Quick Tool dispatcher (Merge, Split, Compress, Rotate, Reorder, Delete, Lock, Sign, Forms, Metadata)
 */
class PdfSuiteCoordinator(
    private val activity: AppCompatActivity,
    private val scope: CoroutineScope,
    private val workspaceHost: WorkspaceHost,
    private val navigationController: MainNavigationController,
    private val safStorageManager: SafStorageManager,
    private val onOpenPdfSignature: () -> Unit,
    private val onOpenPdfUnlock: () -> Unit,
    private val onSaveActiveToolState: () -> Unit,
    private val onPauseVideoPlayback: () -> Unit,
    private val onClearBackTimer: () -> Unit,
    private val canNavigate: () -> Boolean,
    private val log: (String) -> Unit
) {

    // Dedicated controllers
    lateinit var studioController: PdfStudioController
        private set
    lateinit var watermarkController: PdfWatermarkController
        private set
    lateinit var extractTextController: PdfExtractTextController
        private set
    lateinit var extractPagesController: PdfExtractPagesController
        private set
    lateinit var flattenController: PdfFlattenController
        private set
    lateinit var impositionController: PdfImpositionController
        private set
    lateinit var quickToolController: PdfQuickToolController
        private set

    val isQuickToolControllerInitialized: Boolean
        get() = ::quickToolController.isInitialized

    // Pending export bytes
    private var pendingWatermarkSaveBytes: ByteArray? = null
    private var pendingExtractTextSaveBytes: ByteArray? = null
    private var pendingExtractTextSaveFile: File? = null
    private var pendingExtractTextSaveMessage: String = "Extracted document saved"
    private var pendingExtractPagesSaveBytes: ByteArray? = null
    private var pendingFlattenSaveFile: File? = null
    private var pendingImpositionSaveBytes: ByteArray? = null
    private var pendingQuickToolSaveBytes: ByteArray? = null
    private var pendingWatermarkSaveFile: File? = null
    private var pendingExtractPagesSaveFile: File? = null
    private var pendingImpositionSaveFile: File? = null
    private var pendingQuickToolSaveFile: File? = null

    /**
     * Keep generated outputs on disk until the system document picker returns.
     * Ownership transfers from the producing controller to this coordinator.
     * A cancelled picker, failed destination or successful copy all release the temp file.
     */
    private fun savePendingFile(
        file: File, destination: Uri?, successMessage: String,
        onComplete: ((Boolean) -> Unit)? = null
    ) {
        if (destination == null) {
            file.delete()
            onComplete?.invoke(false)
            return
        }
        scope.launch(Dispatchers.IO) {
            var successful = false
            try {
                PdfFileExport.copyAndDelete(file) {
                    PdfFileExport.openTruncatingOutputStream(activity.contentResolver, destination)
                }
                successful = true
                withContext(Dispatchers.Main) {
                    Toast.makeText(activity, successMessage, Toast.LENGTH_LONG).show()
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(activity, "Save failed: ${error.message}", Toast.LENGTH_SHORT).show()
                }
            } finally {
                file.delete()
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) {
                    onComplete?.invoke(successful)
                }
            }
        }
    }

    private fun savePendingBytes(
        bytes: ByteArray,
        destination: Uri,
        successMessage: String,
        onComplete: ((Boolean) -> Unit)? = null
    ) {
        scope.launch(Dispatchers.IO) {
            var successful = false
            try {
                writeBytesToDestination(activity.contentResolver, destination, bytes)
                successful = true
                withContext(Dispatchers.Main) {
                    Toast.makeText(activity, successMessage, Toast.LENGTH_LONG).show()
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(activity, "Save failed: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            } finally {
                if (onComplete != null) {
                    withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) {
                        onComplete.invoke(successful)
                    }
                }
            }
        }
    }

    // Activity Result Launchers registered at creation time
    private val watermarkPickerLauncher: ActivityResultLauncher<Array<String>> =
        activity.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                safStorageManager.persistReadPermission(uri)
                workspaceHost.getOrInflatePdfWatermark()
                watermarkController.onPdfSelected(uri)
            }
        }

    private val watermarkSaveLauncher: ActivityResultLauncher<Pair<String, String>> =
        activity.registerForActivityResult(CreateDocumentWithMime()) { destUri ->
            val bytes = pendingWatermarkSaveBytes
            val file = pendingWatermarkSaveFile
            pendingWatermarkSaveBytes = null
            pendingWatermarkSaveFile = null
            if (file != null) {
                savePendingFile(file, destUri, "Watermarked PDF saved") { success ->
                    if (::watermarkController.isInitialized) watermarkController.onSaveResult(success)
                }
            } else if (destUri != null && bytes != null) {
                savePendingBytes(bytes, destUri, "Watermarked PDF saved") { success ->
                    if (::watermarkController.isInitialized) watermarkController.onSaveResult(success)
                }
            } else {
                if (::watermarkController.isInitialized) watermarkController.onSaveResult(false)
            }
        }

    private val extractTextPickerLauncher: ActivityResultLauncher<Array<String>> =
        activity.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                safStorageManager.persistReadPermission(uri)
                workspaceHost.getOrInflatePdfExtractText()
                extractTextController.handlePdfSelected(uri)
            }
        }

    private val extractTextImagesPickerLauncher: ActivityResultLauncher<Array<String>> =
        activity.registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (!uris.isNullOrEmpty()) {
                uris.forEach { safStorageManager.persistReadPermission(it) }
                workspaceHost.getOrInflatePdfExtractText()
                extractTextController.handleImagesSelected(uris)
            }
        }

    private val extractTextSaveLauncher: ActivityResultLauncher<Pair<String, String>> =
        activity.registerForActivityResult(CreateDocumentWithMime()) { destUri ->
            val bytes = pendingExtractTextSaveBytes
            val file = pendingExtractTextSaveFile
            val msg = pendingExtractTextSaveMessage
            pendingExtractTextSaveBytes = null
            pendingExtractTextSaveFile = null
            pendingExtractTextSaveMessage = "Extracted document saved"
            if (file != null) {
                savePendingFile(file, destUri, msg) { success ->
                    if (::extractTextController.isInitialized) extractTextController.onSaveResult(success)
                }
            } else if (destUri != null && bytes != null) {
                savePendingBytes(bytes, destUri, msg) { success ->
                    if (::extractTextController.isInitialized) extractTextController.onSaveResult(success)
                }
            } else {
                if (::extractTextController.isInitialized) extractTextController.onSaveResult(false)
            }
        }

    private val extractPagesPickerLauncher: ActivityResultLauncher<Array<String>> =
        activity.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                safStorageManager.persistReadPermission(uri)
                workspaceHost.getOrInflatePdfExtractPages()
                extractPagesController.handlePdfSelected(uri)
            }
        }

    private val extractPagesSaveLauncher: ActivityResultLauncher<Pair<String, String>> =
        activity.registerForActivityResult(CreateDocumentWithMime()) { destUri ->
            val bytes = pendingExtractPagesSaveBytes
            val file = pendingExtractPagesSaveFile
            pendingExtractPagesSaveBytes = null
            pendingExtractPagesSaveFile = null
            if (file != null) {
                savePendingFile(file, destUri, "Extracted pages saved") { success ->
                    if (::extractPagesController.isInitialized) extractPagesController.onSaveResult(success)
                }
            } else if (destUri != null && bytes != null) {
                savePendingBytes(bytes, destUri, "Extracted pages saved") { success ->
                    if (::extractPagesController.isInitialized) extractPagesController.onSaveResult(success)
                }
            } else {
                if (::extractPagesController.isInitialized) extractPagesController.onSaveResult(false)
            }
        }

    private val flattenPickerLauncher: ActivityResultLauncher<Array<String>> =
        activity.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                safStorageManager.persistReadPermission(uri)
                workspaceHost.getOrInflatePdfFlatten()
                flattenController.onPdfSelected(uri)
            }
        }

    private val flattenSaveLauncher: ActivityResultLauncher<Pair<String, String>> =
        activity.registerForActivityResult(CreateDocumentWithMime()) { destUri ->
            val file = pendingFlattenSaveFile
            pendingFlattenSaveFile = null
            if (file != null) {
                savePendingFile(file, destUri, "Flattened PDF saved") { success ->
                    if (::flattenController.isInitialized) flattenController.onSaveResult(success)
                }
            } else {
                if (::flattenController.isInitialized) flattenController.onSaveResult(false)
            }
        }

    private val impositionPickerLauncher: ActivityResultLauncher<Array<String>> =
        activity.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                safStorageManager.persistReadPermission(uri)
                workspaceHost.getOrInflatePdfImposition()
                impositionController.onPdfSelected(uri)
            }
        }

    private val impositionSaveLauncher: ActivityResultLauncher<Pair<String, String>> =
        activity.registerForActivityResult(CreateDocumentWithMime()) { destUri ->
            val bytes = pendingImpositionSaveBytes
            val file = pendingImpositionSaveFile
            pendingImpositionSaveBytes = null
            pendingImpositionSaveFile = null
            if (file != null) {
                savePendingFile(file, destUri, "Print imposition PDF saved") { success ->
                    if (::impositionController.isInitialized) impositionController.onSaveResult(success)
                }
            } else if (destUri != null && bytes != null) {
                savePendingBytes(bytes, destUri, "Print imposition PDF saved") { success ->
                    if (::impositionController.isInitialized) impositionController.onSaveResult(success)
                }
            } else {
                if (::impositionController.isInitialized) impositionController.onSaveResult(false)
            }
        }

    private val quickToolSinglePickerLauncher: ActivityResultLauncher<Array<String>> =
        activity.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                workspaceHost.getOrInflatePdfQuickTool()
                if (quickToolController.currentMode != PdfQuickToolController.QuickMode.HTML_TO_PDF) {
                    safStorageManager.persistReadPermission(uri)
                }
                quickToolController.handleFilesSelected(listOf(uri))
            }
        }

    private val quickToolMultiplePickerLauncher: ActivityResultLauncher<Array<String>> =
        activity.registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (!uris.isNullOrEmpty()) {
                workspaceHost.getOrInflatePdfQuickTool()
                // HTML imports are read once. Do not keep long-lived grants for every stylesheet and image.
                if (quickToolController.currentMode == PdfQuickToolController.QuickMode.HTML_TO_PDF) {
                    quickToolController.handleHtmlAssets(uris)
                } else {
                    uris.forEach { safStorageManager.persistReadPermission(it) }
                    quickToolController.handleFilesSelected(uris)
                }
            }
        }

    private val quickToolSaveLauncher: ActivityResultLauncher<Pair<String, String>> =
        activity.registerForActivityResult(CreateDocumentWithMime()) { destUri ->
            val bytes = pendingQuickToolSaveBytes
            val file = pendingQuickToolSaveFile
            pendingQuickToolSaveBytes = null
            pendingQuickToolSaveFile = null
            if (file != null) {
                savePendingFile(file, destUri, "Processed PDF saved") { success ->
                    quickToolController.onSaveResult(success)
                }
            } else if (destUri != null && bytes != null) {
                savePendingBytes(bytes, destUri, "Processed PDF saved") { success ->
                    quickToolController.onSaveResult(success)
                }
            } else {
                quickToolController.onSaveResult(false)
            }
        }

    fun initPdfStudio(composeView: ComposeView) {
        studioController = PdfStudioController(
            activity = activity,
            composeView = composeView,
            onOpenMerge = { openQuickTool(PdfQuickToolController.QuickMode.MERGE) },
            onOpenSplit = { openQuickTool(PdfQuickToolController.QuickMode.SPLIT) },
            onOpenReorder = { openQuickTool(PdfQuickToolController.QuickMode.REORDER) },
            onOpenRotate = { openQuickTool(PdfQuickToolController.QuickMode.ROTATE) },
            onOpenDelete = { openQuickTool(PdfQuickToolController.QuickMode.DELETE) },
            onOpenExtractPages = { openExtractPages() },
            onOpenCompress = { openQuickTool(PdfQuickToolController.QuickMode.COMPRESS) },
            onOpenPdfToImage = { openQuickTool(PdfQuickToolController.QuickMode.PDF_TO_IMAGE) },
            onOpenImageToPdf = { openQuickTool(PdfQuickToolController.QuickMode.IMAGE_TO_PDF) },
            onOpenExtractText = { openExtractText(com.veilframe.app.pdf.operations.DocumentExportPreset.TEXT_AND_OCR) },
            onOpenToExcel = { openExtractText(com.veilframe.app.pdf.operations.DocumentExportPreset.EXCEL) },
            onOpenToWord = { openExtractText(com.veilframe.app.pdf.operations.DocumentExportPreset.WORD) },
            onOpenImageSearchablePdf = { openExtractText(com.veilframe.app.pdf.operations.DocumentExportPreset.SEARCHABLE_PDF) },
            onOpenHtmlToPdf = { openQuickTool(PdfQuickToolController.QuickMode.HTML_TO_PDF) },
            onOpenDocToPdf = { openQuickTool(PdfQuickToolController.QuickMode.DOC_TO_PDF) },
            onOpenLock = { openQuickTool(PdfQuickToolController.QuickMode.LOCK) },
            onOpenUnlock = { onOpenPdfUnlock() },
            onOpenWatermark = { openWatermark() },
            onOpenSign = { openQuickTool(PdfQuickToolController.QuickMode.SIGN) },
            onOpenFlatten = { openFlatten() },
            onOpenMetadata = { openQuickTool(PdfQuickToolController.QuickMode.METADATA) },
            onOpenImposition = { openImposition() },
            onOpenFillForms = { openQuickTool(PdfQuickToolController.QuickMode.FILL_FORMS) },
            onOpenSignatureValidator = { onOpenPdfSignature() },
            onNavigateBack = { navigationController.navigateBackFromWorkspace() }
        ).apply { init() }
    }

    fun initPdfWatermark(composeView: ComposeView) {
        watermarkController = PdfWatermarkController(
            activity = activity,
            composeView = composeView,
            scope = scope,
            onPickPdfRequest = { watermarkPickerLauncher.launch(arrayOf("application/pdf")) },
            onSavePdfRequest = { bytes, fileName ->
                pendingWatermarkSaveFile?.delete()
                pendingWatermarkSaveFile = null
                pendingWatermarkSaveBytes = bytes
                watermarkSaveLauncher.launch(fileName to "application/pdf")
            },
            onSaveFileFromDiskRequest = { file, fileName ->
                pendingWatermarkSaveFile?.delete()
                pendingWatermarkSaveFile = file
                pendingWatermarkSaveBytes = null
                try {
                    watermarkSaveLauncher.launch(fileName to "application/pdf")
                } catch (error: Exception) {
                    pendingWatermarkSaveFile = null
                    file.delete()
                    throw error
                }
            },
            onNavigateBack = { navigationController.navigateBackFromWorkspace() }
        ).apply { init() }
    }

    fun initPdfExtractText(composeView: ComposeView) {
        extractTextController = PdfExtractTextController(
            activity = activity,
            composeView = composeView,
            scope = scope,
            onPickPdfRequest = { extractTextPickerLauncher.launch(arrayOf("application/pdf")) },
            onPickImagesRequest = { extractTextImagesPickerLauncher.launch(arrayOf("image/*")) },
            onSaveTextRequest = { bytes, fileName ->
                pendingExtractTextSaveFile?.delete()
                pendingExtractTextSaveFile = null
                pendingExtractTextSaveBytes = bytes
                pendingExtractTextSaveMessage = "Extracted text saved"
                extractTextSaveLauncher.launch(fileName to "text/plain")
            },
            onSaveFileFromDiskRequest = { file, fileName, mimeType ->
                pendingExtractTextSaveFile?.delete()
                pendingExtractTextSaveFile = file
                pendingExtractTextSaveBytes = null
                pendingExtractTextSaveMessage = "Saved $fileName"
                try {
                    extractTextSaveLauncher.launch(fileName to mimeType)
                } catch (error: Exception) {
                    pendingExtractTextSaveFile = null
                    file.delete()
                    throw error
                }
            },
            onNavigateBack = { navigationController.navigateBackFromWorkspace() }
        ).apply { init() }
    }

    fun initPdfExtractPages(composeView: ComposeView) {
        extractPagesController = PdfExtractPagesController(
            activity = activity,
            composeView = composeView,
            scope = scope,
            onPickPdfRequest = { extractPagesPickerLauncher.launch(arrayOf("application/pdf")) },
            onSaveFileRequest = { bytes, fileName ->
                pendingExtractPagesSaveFile?.delete()
                pendingExtractPagesSaveFile = null
                pendingExtractPagesSaveBytes = bytes
                val mime = when {
                    fileName.endsWith(".zip", true) -> "application/zip"
                    fileName.endsWith(".webp", true) -> "image/webp"
                    fileName.endsWith(".png", true) -> "image/png"
                    fileName.endsWith(".jpg", true) || fileName.endsWith(".jpeg", true) -> "image/jpeg"
                    else -> "application/pdf"
                }
                extractPagesSaveLauncher.launch(fileName to mime)
            },
            onSaveFileFromDiskRequest = { file, fileName ->
                pendingExtractPagesSaveFile?.delete()
                pendingExtractPagesSaveFile = file
                pendingExtractPagesSaveBytes = null
                try {
                    val mime = when {
                        fileName.endsWith(".zip", true) -> "application/zip"
                        fileName.endsWith(".webp", true) -> "image/webp"
                        fileName.endsWith(".png", true) -> "image/png"
                        fileName.endsWith(".jpg", true) || fileName.endsWith(".jpeg", true) -> "image/jpeg"
                        else -> "application/pdf"
                    }
                    extractPagesSaveLauncher.launch(fileName to mime)
                } catch (error: Exception) {
                    pendingExtractPagesSaveFile = null
                    file.delete()
                    throw error
                }
            },
            onNavigateBack = { navigationController.navigateBackFromWorkspace() }
        ).apply { init() }
    }

    fun initPdfFlatten(composeView: ComposeView) {
        flattenController = PdfFlattenController(
            activity = activity,
            composeView = composeView,
            scope = scope,
            onPickPdfRequest = { flattenPickerLauncher.launch(arrayOf("application/pdf")) },
            onSavePdfRequest = { file, fileName ->
                pendingFlattenSaveFile = file
                try {
                    flattenSaveLauncher.launch(fileName to "application/pdf")
                } catch (error: Exception) {
                    pendingFlattenSaveFile = null
                    throw error
                }
            },
            onNavigateBack = { navigationController.navigateBackFromWorkspace() }
        ).apply { init() }
    }

    fun initPdfImposition(composeView: ComposeView) {
        impositionController = PdfImpositionController(
            activity = activity,
            composeView = composeView,
            scope = scope,
            onPickPdfRequest = { impositionPickerLauncher.launch(arrayOf("application/pdf")) },
            onSavePdfRequest = { bytes, fileName ->
                pendingImpositionSaveFile?.delete()
                pendingImpositionSaveFile = null
                pendingImpositionSaveBytes = bytes
                impositionSaveLauncher.launch(fileName to "application/pdf")
            },
            onSaveFileFromDiskRequest = { file, fileName ->
                pendingImpositionSaveFile?.delete()
                pendingImpositionSaveFile = file
                pendingImpositionSaveBytes = null
                try {
                    impositionSaveLauncher.launch(fileName to "application/pdf")
                } catch (error: Exception) {
                    pendingImpositionSaveFile = null
                    file.delete()
                    throw error
                }
            },
            onNavigateBack = { navigationController.navigateBackFromWorkspace() }
        ).apply { init() }
    }

    fun initPdfQuickTool(composeView: ComposeView) {
        quickToolController = PdfQuickToolController(
            activity = activity,
            composeView = composeView,
            scope = scope,
            onPickFileRequest = { mimes, multiple ->
                if (multiple) {
                    quickToolMultiplePickerLauncher.launch(mimes)
                } else {
                    quickToolSinglePickerLauncher.launch(mimes)
                }
            },
            onSaveFileRequest = { bytes, fileName ->
                pendingQuickToolSaveFile?.delete()
                pendingQuickToolSaveFile = null
                pendingQuickToolSaveBytes = bytes
                val mime = when {
                    fileName.endsWith(".zip", true) -> "application/zip"
                    fileName.endsWith(".webp", true) -> "image/webp"
                    fileName.endsWith(".png", true) -> "image/png"
                    fileName.endsWith(".jpg", true) || fileName.endsWith(".jpeg", true) -> "image/jpeg"
                    else -> "application/pdf"
                }
                quickToolSaveLauncher.launch(fileName to mime)
            },
            onSaveFileFromDiskRequest = { file, fileName ->
                pendingQuickToolSaveFile?.delete()
                pendingQuickToolSaveFile = file
                pendingQuickToolSaveBytes = null
                try {
                    val mime = when {
                        fileName.endsWith(".zip", true) -> "application/zip"
                        fileName.endsWith(".webp", true) -> "image/webp"
                        fileName.endsWith(".png", true) -> "image/png"
                        fileName.endsWith(".jpg", true) || fileName.endsWith(".jpeg", true) -> "image/jpeg"
                        else -> "application/pdf"
                    }
                    quickToolSaveLauncher.launch(fileName to mime)
                } catch (error: Exception) {
                    pendingQuickToolSaveFile = null
                    file.delete()
                    throw error
                }
            },
            onNavigateBack = { navigationController.navigateBackFromWorkspace() }
        ).apply { init() }
    }

    fun openPdfStudio() {
        if (!canNavigate()) return
        discardInactiveResources()
        onClearBackTimer()
        onPauseVideoPlayback()
        if (navigationController.currentScreen == ScreenState.TOOL) {
            onSaveActiveToolState()
        }
        workspaceHost.getOrInflatePdfStudio()
        navigationController.showPdfStudioScreen()
        log("[UI] Opened PDF Studio Hub workspace.")
    }

    fun openWatermark() {
        if (!canNavigate()) return
        discardInactiveResources()
        onClearBackTimer()
        onPauseVideoPlayback()
        if (navigationController.currentScreen == ScreenState.TOOL) {
            onSaveActiveToolState()
        }
        workspaceHost.getOrInflatePdfWatermark()
        navigationController.showPdfWatermarkScreen()
        log("[UI] Opened Watermark PDF workspace.")
    }

    fun openExtractText(
        preset: com.veilframe.app.pdf.operations.DocumentExportPreset =
            com.veilframe.app.pdf.operations.DocumentExportPreset.TEXT_AND_OCR
    ) {
        if (!canNavigate()) return
        discardInactiveResources()
        onClearBackTimer()
        onPauseVideoPlayback()
        if (navigationController.currentScreen == ScreenState.TOOL) {
            onSaveActiveToolState()
        }
        workspaceHost.getOrInflatePdfExtractText()
        if (::extractTextController.isInitialized) {
            extractTextController.setPreset(preset)
        }
        navigationController.showPdfExtractTextScreen()
        log("[UI] Opened ${preset.title} workspace.")
    }

    fun openExtractPages() {
        if (!canNavigate()) return
        discardInactiveResources()
        onClearBackTimer()
        onPauseVideoPlayback()
        if (navigationController.currentScreen == ScreenState.TOOL) {
            onSaveActiveToolState()
        }
        workspaceHost.getOrInflatePdfExtractPages()
        navigationController.showPdfExtractPagesScreen()
        log("[UI] Opened Extract Pages workspace.")
    }

    fun openFlatten() {
        if (!canNavigate()) return
        discardInactiveResources()
        onClearBackTimer()
        onPauseVideoPlayback()
        if (navigationController.currentScreen == ScreenState.TOOL) {
            onSaveActiveToolState()
        }
        workspaceHost.getOrInflatePdfFlatten()
        navigationController.showPdfFlattenScreen()
        log("[UI] Opened Flatten PDF workspace.")
    }

    fun openImposition() {
        if (!canNavigate()) return
        discardInactiveResources()
        onClearBackTimer()
        onPauseVideoPlayback()
        if (navigationController.currentScreen == ScreenState.TOOL) {
            onSaveActiveToolState()
        }
        workspaceHost.getOrInflatePdfImposition()
        navigationController.showPdfImpositionScreen()
        log("[UI] Opened Print Imposition Studio workspace.")
    }

    fun openQuickTool(mode: PdfQuickToolController.QuickMode) {
        if (!canNavigate()) return
        discardInactiveResources()
        onClearBackTimer()
        onPauseVideoPlayback()
        if (navigationController.currentScreen == ScreenState.TOOL) {
            onSaveActiveToolState()
        }
        workspaceHost.getOrInflatePdfQuickTool()
        if (::quickToolController.isInitialized) {
            quickToolController.setMode(mode)
        }
        navigationController.showPdfQuickToolScreen()
        log("[UI] Opened PDF Quick Tool: ${mode.title}")
    }

    fun hasActiveProcessing(): Boolean {
        if (::studioController.isInitialized && studioController.isProcessing) return true
        if (::watermarkController.isInitialized && watermarkController.isProcessing) return true
        if (::extractTextController.isInitialized && extractTextController.isProcessing) return true
        if (::extractPagesController.isInitialized && extractPagesController.isProcessing) return true
        if (::flattenController.isInitialized && flattenController.isProcessing) return true
        if (::impositionController.isInitialized && impositionController.isProcessing) return true
        if (::quickToolController.isInitialized && quickToolController.isProcessing) return true
        return false
    }

    fun getActiveToolWorkContract(screen: ScreenState): ToolWorkStateContract? = when (screen) {
        ScreenState.PDF_STUDIO -> if (::studioController.isInitialized) studioController else null
        ScreenState.PDF_WATERMARK -> if (::watermarkController.isInitialized) watermarkController else null
        ScreenState.PDF_EXTRACT_TEXT -> if (::extractTextController.isInitialized) extractTextController else null
        ScreenState.PDF_EXTRACT_PAGES -> if (::extractPagesController.isInitialized) extractPagesController else null
        ScreenState.PDF_FLATTEN -> if (::flattenController.isInitialized) flattenController else null
        ScreenState.PDF_IMPOSITION -> if (::impositionController.isInitialized) impositionController else null
        ScreenState.PDF_QUICK_TOOL -> if (::quickToolController.isInitialized) quickToolController else null
        else -> null
    }

    fun discardInactiveResources() {
        // PDF workspaces do not support background execution. Switching to another PDF
        // tool must cancel in-flight work and release the previous document immediately.
        if (::studioController.isInitialized) studioController.discardAndReleaseAllResources()
        if (::watermarkController.isInitialized) watermarkController.discardAndReleaseAllResources()
        if (::extractTextController.isInitialized) extractTextController.discardAndReleaseAllResources()
        if (::extractPagesController.isInitialized) extractPagesController.discardAndReleaseAllResources()
        if (::flattenController.isInitialized) flattenController.discardAndReleaseAllResources()
        if (::impositionController.isInitialized) impositionController.discardAndReleaseAllResources()
        if (::quickToolController.isInitialized) quickToolController.discardAndReleaseAllResources()
    }

    fun discardAllResources() {
        if (::studioController.isInitialized) studioController.discardAndReleaseAllResources()
        if (::watermarkController.isInitialized) watermarkController.discardAndReleaseAllResources()
        if (::extractTextController.isInitialized) extractTextController.discardAndReleaseAllResources()
        if (::extractPagesController.isInitialized) extractPagesController.discardAndReleaseAllResources()
        if (::flattenController.isInitialized) flattenController.discardAndReleaseAllResources()
        if (::impositionController.isInitialized) impositionController.discardAndReleaseAllResources()
        if (::quickToolController.isInitialized) quickToolController.discardAndReleaseAllResources()
    }

    companion object {
        internal fun writeBytesToDestination(
            contentResolver: android.content.ContentResolver,
            destination: Uri,
            bytes: ByteArray
        ) {
            val stream = PdfFileExport.openTruncatingOutputStream(contentResolver, destination)
            stream.use { it.write(bytes) }
        }
    }
}
