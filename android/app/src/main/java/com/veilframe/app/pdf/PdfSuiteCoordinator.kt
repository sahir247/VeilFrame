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

    // Durable disk-backed save tickets survive Activity recreation (S04/S05 + A-P1-7).
    private val ticketPrefs by lazy {
        activity.getSharedPreferences("vf_pdf_pending_ticket_ids", android.content.Context.MODE_PRIVATE)
    }
    private fun loadTicketId(slot: String): String? = ticketPrefs.getString(slot, null)?.takeIf { it.isNotBlank() }
    private fun saveTicketId(slot: String, id: String?) {
        ticketPrefs.edit().apply { if (id.isNullOrBlank()) remove(slot) else putString(slot, id) }.apply()
    }
    private var pendingWatermarkTicketId: String?
        get() = loadTicketId("watermark")
        set(value) = saveTicketId("watermark", value)
    private var pendingExtractTextTicketId: String?
        get() = loadTicketId("extract_text")
        set(value) = saveTicketId("extract_text", value)
    private var pendingExtractPagesTicketId: String?
        get() = loadTicketId("extract_pages")
        set(value) = saveTicketId("extract_pages", value)
    private var pendingFlattenTicketId: String?
        get() = loadTicketId("flatten")
        set(value) = saveTicketId("flatten", value)
    private var pendingImpositionTicketId: String?
        get() = loadTicketId("imposition")
        set(value) = saveTicketId("imposition", value)
    private var pendingQuickToolTicketId: String?
        get() = loadTicketId("quick_tool")
        set(value) = saveTicketId("quick_tool", value)

    private fun stageAndLaunch(
        tool: String,
        file: File?,
        bytes: ByteArray?,
        fileName: String,
        mimeType: String,
        successMessage: String,
        launcher: ActivityResultLauncher<Pair<String, String>>,
        onTicketId: (String?) -> Unit,
        revision: Long = 0L,
    ) {
        val ticket = when {
            file != null -> PdfPendingSaveStore.stageFile(activity, tool, file, fileName, mimeType, successMessage, revision)
            bytes != null -> PdfPendingSaveStore.stageBytes(activity, tool, bytes, fileName, mimeType, successMessage, revision)
            else -> throw java.io.IOException("Nothing staged to save")
        }
        onTicketId(ticket.id)
        try {
            launcher.launch(fileName to mimeType)
        } catch (error: Exception) {
            PdfPendingSaveStore.consume(activity, ticket.id, deleteFile = true)
            onTicketId(null)
            throw error
        }
    }

    private fun completeTicketSave(
        tool: String,
        ticketId: String?,
        destination: Uri?,
        fallbackSuccessMessage: String,
        onCompleteWithRevision: ((Boolean, Long?) -> Unit)? = null,
        onComplete: ((Boolean) -> Unit)? = null,
    ) {
        // A-P1-7: Never fall back to latestForTool across unrelated modes; require the exact ticket ID.
        val ticket = if (!ticketId.isNullOrBlank()) {
            PdfPendingSaveStore.peek(activity, ticketId)
        } else {
            null
        }
        if (ticket == null) {
            if (destination != null) {
                Toast.makeText(
                    activity,
                    "Pending save expired or was lost during recreation. Please export again.",
                    Toast.LENGTH_LONG,
                ).show()
            }
            onCompleteWithRevision?.invoke(false, null)
            onComplete?.invoke(false)
            return
        }
        val message = ticket.successMessage.ifBlank { fallbackSuccessMessage }
        savePendingTicket(ticket, destination, message) { verified ->
            onCompleteWithRevision?.invoke(verified, ticket.revision)
            onComplete?.invoke(verified)
        }
    }

    /**
     * Stream staged output to destination, verify length and SHA-256 readback where supported,
     * and keep the indexed retry ticket until verified success, explicit cancel, or expiry (S03/S04).
     */
    private fun savePendingTicket(
        ticket: PdfPendingSaveStore.Ticket,
        destination: Uri?,
        successMessage: String,
        onComplete: ((Boolean) -> Unit)? = null,
    ) {
        if (destination == null) {
            PdfPendingSaveStore.consume(activity, ticket.id, deleteFile = true)
            onComplete?.invoke(false)
            return
        }
        scope.launch(Dispatchers.IO) {
            var verified = false
            PdfPendingSaveStore.markInFlight(ticket.id)
            try {
                if (!PdfPendingSaveStore.verifyStagedFile(ticket)) {
                    PdfPendingSaveStore.consume(activity, ticket.id, deleteFile = true)
                    throw java.io.IOException("Staged export failed integrity check; please export again.")
                }
                val file = File(ticket.filePath)
                val result = PdfFileExport.writeAndVerify(
                    file = file,
                    contentResolver = activity.contentResolver,
                    destination = destination,
                    deleteOnVerified = true,
                )
                val toastText = when (result) {
                    is PdfFileExport.VerifiedWriteResult.Verified -> {
                        verified = true
                        PdfPendingSaveStore.consume(activity, ticket.id, deleteFile = false)
                        successMessage
                    }
                    is PdfFileExport.VerifiedWriteResult.Unverified -> {
                        // Keep ticket indexed in tickets.json until verified or expired.
                        PdfPendingSaveStore.pruneExpired(activity)
                        "$successMessage — unverified (${result.reason}). A retry copy was retained."
                    }
                }
                withContext(Dispatchers.Main) {
                    Toast.makeText(activity, toastText, Toast.LENGTH_LONG).show()
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                // Keep ticket indexed and staged copy on disk for retry.
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        activity,
                        "Save failed: ${error.message}. A temporary copy was retained for retry.",
                        Toast.LENGTH_LONG,
                    ).show()
                }
            } finally {
                PdfPendingSaveStore.releaseInFlight(ticket.id)
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) {
                    onComplete?.invoke(verified)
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
            val id = pendingWatermarkTicketId
            pendingWatermarkTicketId = null
            completeTicketSave("watermark", id, destUri, "Watermarked PDF saved") { success ->
                if (::watermarkController.isInitialized) watermarkController.onSaveResult(success)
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
            val id = pendingExtractTextTicketId
            pendingExtractTextTicketId = null
            completeTicketSave("extract_text", id, destUri, "Extracted document saved") { success ->
                if (::extractTextController.isInitialized) extractTextController.onSaveResult(success)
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
            val id = pendingExtractPagesTicketId
            pendingExtractPagesTicketId = null
            completeTicketSave("extract_pages", id, destUri, "Extracted pages saved") { success ->
                if (::extractPagesController.isInitialized) extractPagesController.onSaveResult(success)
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
            val id = pendingFlattenTicketId
            pendingFlattenTicketId = null
            completeTicketSave("flatten", id, destUri, "Flattened PDF saved") { success ->
                if (::flattenController.isInitialized) flattenController.onSaveResult(success)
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
            val id = pendingImpositionTicketId
            pendingImpositionTicketId = null
            completeTicketSave("imposition", id, destUri, "Print imposition PDF saved") { success ->
                if (::impositionController.isInitialized) impositionController.onSaveResult(success)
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
                // The HTML setup dialog owns its own session-scoped file and folder launchers.
                if (quickToolController.currentMode != PdfQuickToolController.QuickMode.HTML_TO_PDF) {
                    uris.forEach { safStorageManager.persistReadPermission(it) }
                    quickToolController.handleFilesSelected(uris)
                }
            }
        }

    private val quickToolSaveLauncher: ActivityResultLauncher<Pair<String, String>> =
        activity.registerForActivityResult(CreateDocumentWithMime()) { destUri ->
            val id = pendingQuickToolTicketId
            pendingQuickToolTicketId = null
            completeTicketSave(
                tool = "quick_tool",
                ticketId = id,
                destination = destUri,
                fallbackSuccessMessage = "Processed PDF saved",
                onCompleteWithRevision = { success, rev ->
                    if (::quickToolController.isInitialized) quickToolController.onSaveResult(success, rev)
                },
            )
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
                stageAndLaunch(
                    tool = "watermark", file = null, bytes = bytes,
                    fileName = fileName, mimeType = "application/pdf",
                    successMessage = "Watermarked PDF saved",
                    launcher = watermarkSaveLauncher,
                    onTicketId = { pendingWatermarkTicketId = it },
                )
            },
            onSaveFileFromDiskRequest = { file, fileName ->
                stageAndLaunch(
                    tool = "watermark", file = file, bytes = null,
                    fileName = fileName, mimeType = "application/pdf",
                    successMessage = "Watermarked PDF saved",
                    launcher = watermarkSaveLauncher,
                    onTicketId = { pendingWatermarkTicketId = it },
                )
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
                stageAndLaunch(
                    tool = "extract_text", file = null, bytes = bytes,
                    fileName = fileName, mimeType = "text/plain",
                    successMessage = "Extracted text saved",
                    launcher = extractTextSaveLauncher,
                    onTicketId = { pendingExtractTextTicketId = it },
                )
            },
            onSaveFileFromDiskRequest = { file, fileName, mimeType ->
                stageAndLaunch(
                    tool = "extract_text", file = file, bytes = null,
                    fileName = fileName, mimeType = mimeType,
                    successMessage = "Saved $fileName",
                    launcher = extractTextSaveLauncher,
                    onTicketId = { pendingExtractTextTicketId = it },
                )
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
                val mime = when {
                    fileName.endsWith(".zip", true) -> "application/zip"
                    fileName.endsWith(".webp", true) -> "image/webp"
                    fileName.endsWith(".png", true) -> "image/png"
                    fileName.endsWith(".jpg", true) || fileName.endsWith(".jpeg", true) -> "image/jpeg"
                    else -> "application/pdf"
                }
                stageAndLaunch(
                    tool = "extract_pages", file = null, bytes = bytes,
                    fileName = fileName, mimeType = mime,
                    successMessage = "Extracted pages saved",
                    launcher = extractPagesSaveLauncher,
                    onTicketId = { pendingExtractPagesTicketId = it },
                )
            },
            onSaveFileFromDiskRequest = { file, fileName ->
                val mime = when {
                    fileName.endsWith(".zip", true) -> "application/zip"
                    fileName.endsWith(".webp", true) -> "image/webp"
                    fileName.endsWith(".png", true) -> "image/png"
                    fileName.endsWith(".jpg", true) || fileName.endsWith(".jpeg", true) -> "image/jpeg"
                    else -> "application/pdf"
                }
                stageAndLaunch(
                    tool = "extract_pages", file = file, bytes = null,
                    fileName = fileName, mimeType = mime,
                    successMessage = "Extracted pages saved",
                    launcher = extractPagesSaveLauncher,
                    onTicketId = { pendingExtractPagesTicketId = it },
                )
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
                stageAndLaunch(
                    tool = "flatten", file = file, bytes = null,
                    fileName = fileName, mimeType = "application/pdf",
                    successMessage = "Flattened PDF saved",
                    launcher = flattenSaveLauncher,
                    onTicketId = { pendingFlattenTicketId = it },
                )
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
                stageAndLaunch(
                    tool = "imposition", file = null, bytes = bytes,
                    fileName = fileName, mimeType = "application/pdf",
                    successMessage = "Print imposition PDF saved",
                    launcher = impositionSaveLauncher,
                    onTicketId = { pendingImpositionTicketId = it },
                )
            },
            onSaveFileFromDiskRequest = { file, fileName ->
                stageAndLaunch(
                    tool = "imposition", file = file, bytes = null,
                    fileName = fileName, mimeType = "application/pdf",
                    successMessage = "Print imposition PDF saved",
                    launcher = impositionSaveLauncher,
                    onTicketId = { pendingImpositionTicketId = it },
                )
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
                val mime = when {
                    fileName.endsWith(".zip", true) -> "application/zip"
                    fileName.endsWith(".webp", true) -> "image/webp"
                    fileName.endsWith(".png", true) -> "image/png"
                    fileName.endsWith(".jpg", true) || fileName.endsWith(".jpeg", true) -> "image/jpeg"
                    else -> "application/pdf"
                }
                stageAndLaunch(
                    tool = "quick_tool", file = null, bytes = bytes,
                    fileName = fileName, mimeType = mime,
                    successMessage = "Processed PDF saved",
                    launcher = quickToolSaveLauncher,
                    onTicketId = { pendingQuickToolTicketId = it },
                    revision = quickToolController.currentEditRevision,
                )
            },
            onSaveFileFromDiskRequest = { file, fileName ->
                val mime = when {
                    fileName.endsWith(".zip", true) -> "application/zip"
                    fileName.endsWith(".webp", true) -> "image/webp"
                    fileName.endsWith(".png", true) -> "image/png"
                    fileName.endsWith(".jpg", true) || fileName.endsWith(".jpeg", true) -> "image/jpeg"
                    else -> "application/pdf"
                }
                stageAndLaunch(
                    tool = "quick_tool", file = file, bytes = null,
                    fileName = fileName, mimeType = mime,
                    successMessage = "Processed PDF saved",
                    launcher = quickToolSaveLauncher,
                    onTicketId = { pendingQuickToolTicketId = it },
                    revision = quickToolController.currentEditRevision,
                )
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
