package com.veilframe.app.ui.intake

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.view.View
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.veilframe.app.ui.compose.components.VfDialogOption
import com.veilframe.app.ui.compose.components.showVfChoiceDialog
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.veilframe.app.navigation.ScreenState
import com.veilframe.app.navigation.ToolDispatchTarget
import com.veilframe.app.navigation.ToolOperationDispatcher
import com.veilframe.app.navigation.ToolOperationRegistry
import com.veilframe.app.navigation.WorkspaceRoute
import com.veilframe.app.MainActivity
import com.veilframe.app.R
import com.veilframe.app.ui.compose.pdf.PdfQuickToolOptionItem
import com.veilframe.app.ui.compose.pdf.showPdfPasswordComposeDialog
import com.veilframe.app.ui.compose.pdf.showFileActionsComposeSheet
import com.veilframe.app.markdown.MarkdownDocxExporter
import com.veilframe.app.markdown.MarkdownTextInput
import com.veilframe.app.markdown.deliverMarkdownAttachment
import com.veilframe.app.markdown.MarkdownTheme
import com.veilframe.app.pdf.PdfFileExport
import com.veilframe.app.pdf.PdfInitialCheck
import com.veilframe.app.pdf.PdfQuickToolController
import com.veilframe.app.pdf.PdfUnlockEngine
import com.veilframe.app.storage.SafStorageManager
import com.veilframe.app.tools.ToolMode
import com.veilframe.app.ui.compose.home.HomeIntakeKind
import com.veilframe.app.ui.compose.home.HomeIntakeUiState
import com.veilframe.app.ui.compose.home.HomeSuggestedAction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.util.Locale

/**
 * State-driven coordinator for Universal File Intake on VeilFrame's Compose Home dashboard.
 * Runs SAF metadata resolution and PDF inspection off the main thread with monotonic token
 * cancellation (`#17`), keeps selected files persistent across Tools/Back (`#06`), and preserves
 * PDF password, signature, quick-tool, and Markdown conversion dialogs.
 */
class HomeFileIntakeCoordinator(
    private val activity: MainActivity,
    private val onLaunchPicker: (HomeIntakeSource) -> Unit = {},
) {
    var uiState by mutableStateOf(HomeIntakeUiState())
        private set

    var currentHomeIntakeUri: Uri? = null
        private set
    var currentHomeIntakePdfBytes: ByteArray? = null
        private set
    var currentHomeIntakePdfPassword: String? = null
        private set
    var lastSourceType: HomeIntakeSource = HomeIntakeSource.ANY
        private set

    private val tokenGate = HomeIntakeTokenGate()
    private var activeIntakeJob: Job? = null

    fun changeSource() {
        onLaunchPicker(lastSourceType)
    }

    fun handleHomeFileIntake(uri: Uri, source: HomeIntakeSource = HomeIntakeSource.ANY) {
        activeIntakeJob?.cancel()
        conversionJob?.cancel()
        val token = tokenGate.begin()
        currentHomeIntakeUri = uri
        currentHomeIntakePdfBytes = null
        currentHomeIntakePdfPassword = null
        lastSourceType = source

        val preliminaryName = uri.lastPathSegment?.substringAfterLast('/').orEmpty().ifBlank { "Selected file" }
        uiState = HomeIntakeUiState(
            hasFile = true,
            isLoadingMetadata = true,
            kind = HomeIntakeKind.OTHER,
            displayName = preliminaryName,
            metaLine = "Loading file info…",
            iconRes = R.drawable.ic_file_pick,
            actions = emptyList(),
        )

        activeIntakeJob = activity.lifecycleScope.launch(Dispatchers.IO) {
            try {
                try {
                    activity.safStorageManager.persistReadPermission(uri)
                } catch (_: Exception) {}

                var mimeType = runCatching { activity.contentResolver.getType(uri) }.getOrNull().orEmpty()
                val displayName = runCatching { activity.safStorageManager.getDisplayName(uri) }.getOrNull()
                    ?.takeIf { it.isNotBlank() } ?: preliminaryName
                val sizeBytes = runCatching { activity.safStorageManager.queryFileSize(uri) }.getOrDefault(0L)
                val sizeStr = activity.safStorageManager.formatBytes(sizeBytes)
                val candidateName = (displayName + " " + (uri.lastPathSegment ?: "") + " " + (uri.path ?: "")).lowercase(Locale.ROOT)
                if (mimeType.isEmpty()) {
                    val ext = MimeTypeMap.getFileExtensionFromUrl(uri.toString()).ifEmpty {
                        candidateName.substringAfterLast('.', "")
                    }
                    if (ext.isNotEmpty()) {
                        mimeType = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.lowercase(Locale.ROOT)).orEmpty()
                    }
                }

                val kind = resolveHomeIntakeKind(mimeType, candidateName)
                if (!tokenGate.isCurrent(token)) return@launch

                withContext(Dispatchers.Main) {
                    if (!tokenGate.isCurrent(token) || activity.isFinishing || activity.isDestroyed) return@withContext
                    when (kind) {
                        HomeIntakeKind.PHOTO -> bindPhotoState(uri, displayName, sizeBytes, sizeStr, mimeType)
                        HomeIntakeKind.VIDEO -> bindVideoState(uri, displayName, sizeBytes, sizeStr, mimeType)
                        HomeIntakeKind.MARKDOWN -> bindMarkdownState(uri, displayName, sizeBytes, sizeStr)
                        HomeIntakeKind.PDF -> {
                            uiState = HomeIntakeUiState(
                                hasFile = true,
                                isLoadingMetadata = true,
                                kind = HomeIntakeKind.PDF,
                                displayName = displayName,
                                metaLine = if (sizeBytes > 0) "$sizeStr · Analyzing PDF…" else "Analyzing PDF…",
                                iconRes = R.drawable.ic_pdf_file,
                                actions = buildPdfActions(uri, displayName, hasSignatures = false, isEncrypted = false, password = null, bytes = null, sizeStr = sizeStr),
                            )
                        }
                        HomeIntakeKind.DOCUMENT -> bindDocumentState(uri, displayName, sizeBytes, sizeStr)
                        HomeIntakeKind.OTHER -> bindOtherState(uri, displayName, sizeBytes, sizeStr, mimeType)
                    }
                }

                if (kind == HomeIntakeKind.PDF) {
                    inspectPdfAsync(token, uri, displayName, sizeBytes, sizeStr)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    if (!tokenGate.isCurrent(token) || activity.isFinishing || activity.isDestroyed) return@withContext
                    uiState = HomeIntakeUiState(
                        hasFile = true,
                        isLoadingMetadata = false,
                        kind = HomeIntakeKind.OTHER,
                        displayName = preliminaryName,
                        metaLine = "Unable to read file details",
                        iconRes = R.drawable.ic_file_pick,
                        actions = buildOtherActions(uri),
                    )
                }
            }
        }
    }

    private suspend fun inspectPdfAsync(
        token: Long,
        uri: Uri,
        displayName: String,
        sizeBytes: Long,
        sizeStr: String,
    ) {
        val readResult = PdfFileExport.readUriBytesBounded(activity, uri)
        if (!tokenGate.isCurrent(token)) return
        val bytes = (readResult as? PdfFileExport.BoundedBytesResult.Success)?.bytes

        if (bytes == null || bytes.isEmpty()) {
            val suffix = when (readResult) {
                is PdfFileExport.BoundedBytesResult.TooLarge -> "Large PDF (>128 MB)"
                else -> "PDF Document"
            }
            withContext(Dispatchers.Main) {
                if (!tokenGate.isCurrent(token) || activity.isFinishing || activity.isDestroyed) return@withContext
                uiState = uiState.copy(
                    isLoadingMetadata = false,
                    metaLine = if (sizeBytes > 0) "$sizeStr · $suffix" else suffix,
                )
            }
            return
        }

        currentHomeIntakePdfBytes = bytes
        val isEncrypted = PdfUnlockEngine.checkEncryption(bytes) is PdfInitialCheck.PasswordRequired
        if (!tokenGate.isCurrent(token)) return

        if (isEncrypted) {
            withContext(Dispatchers.Main) {
                if (!tokenGate.isCurrent(token) || activity.isFinishing || activity.isDestroyed) return@withContext
                applyPdfRecommendations(uri, displayName, sizeStr, hasSignatures = false, isEncrypted = true, password = null, bytes = bytes)
                showPdfPasswordDialog(uri, displayName, sizeStr, bytes)
            }
        } else {
            var hasSignatures = false
            try {
                PDDocument.load(ByteArrayInputStream(bytes)).use { doc ->
                    hasSignatures = !doc.signatureDictionaries.isNullOrEmpty()
                }
            } catch (_: Exception) {}
            if (!tokenGate.isCurrent(token)) return
            withContext(Dispatchers.Main) {
                if (!tokenGate.isCurrent(token) || activity.isFinishing || activity.isDestroyed) return@withContext
                applyPdfRecommendations(uri, displayName, sizeStr, hasSignatures = hasSignatures, isEncrypted = false, password = null, bytes = bytes)
            }
        }
    }

    private fun bindPhotoState(uri: Uri, displayName: String, sizeBytes: Long, sizeStr: String, mimeType: String) {
        uiState = HomeIntakeUiState(
            hasFile = true,
            isLoadingMetadata = false,
            kind = HomeIntakeKind.PHOTO,
            displayName = displayName,
            metaLine = if (sizeBytes > 0) "$sizeStr · ${mimeType.ifEmpty { "Image" }}" else mimeType.ifEmpty { "Image" },
            iconRes = R.drawable.ic_tab_image,
            actions = listOf(
                HomeSuggestedAction("Open in Image Studio", R.drawable.ic_tab_image, isPrimary = true) {
                    activity.openImageStudio()
                    activity.imageStudioController.handleImagesSelected(listOf(uri))
                },
                HomeSuggestedAction("Remove location data", R.drawable.ic_shield_image) {
                    activity.openTool(ToolMode.IMAGE_CLEANER)
                    activity.handleSingleFileSelected(uri)
                },
                HomeSuggestedAction("AI Upscale", R.drawable.ic_resize) {
                    activity.openImageUpscaler()
                    activity.workspaceHost.getOrInflateImageUpscaler()
                    activity.imageUpscalerController.handleImageSelected(uri)
                },
                HomeSuggestedAction("BG Remover", R.drawable.ic_eraser) {
                    activity.openBackgroundRemover()
                    activity.workspaceHost.getOrInflateBackgroundRemover()
                    activity.backgroundRemoverController.handleImageSelected(uri)
                },
            ),
        )
    }

    private fun bindVideoState(uri: Uri, displayName: String, sizeBytes: Long, sizeStr: String, mimeType: String) {
        uiState = HomeIntakeUiState(
            hasFile = true,
            isLoadingMetadata = false,
            kind = HomeIntakeKind.VIDEO,
            displayName = displayName,
            metaLine = if (sizeBytes > 0) "$sizeStr · ${mimeType.ifEmpty { "Video" }}" else mimeType.ifEmpty { "Video" },
            iconRes = R.drawable.ic_tab_video,
            actions = listOf(
                HomeSuggestedAction("Open in Video Studio", R.drawable.ic_tab_video, isPrimary = true) {
                    activity.openVideoStudio()
                    activity.videoStudioController.handleVideosSelected(listOf(uri))
                },
                HomeSuggestedAction("Remove Metadata", R.drawable.ic_shield_video) {
                    activity.openTool(ToolMode.VIDEO_CLEANER)
                    activity.handleSingleFileSelected(uri)
                },
                HomeSuggestedAction("Motion Lab", R.drawable.ic_speed) {
                    activity.openMotionLab()
                    activity.workspaceHost.getOrInflateMotionLab()
                    activity.motionLabController.setSource(uri)
                },
            ),
        )
    }

    private fun bindMarkdownState(uri: Uri, displayName: String, sizeBytes: Long, sizeStr: String) {
        uiState = HomeIntakeUiState(
            hasFile = true,
            isLoadingMetadata = false,
            kind = HomeIntakeKind.MARKDOWN,
            displayName = displayName,
            metaLine = if (sizeBytes > 0) "$sizeStr · Markdown Document" else "Markdown Document",
            iconRes = R.drawable.ic_tab_bundle,
            actions = listOf(
                HomeSuggestedAction("View Markdown", R.drawable.ic_tab_bundle, isPrimary = true) {
                    activity.openMarkdownViewer(uri, displayName)
                },
                HomeSuggestedAction("Save as PDF", R.drawable.ic_pdf_file) {
                    showMarkdownPdfThemePopup(uri, displayName)
                },
                HomeSuggestedAction("Save as DOCX", R.drawable.ic_file_download) {
                    exportMarkdownToDocx(uri, displayName)
                },
            ),
        )
    }

    private fun bindDocumentState(uri: Uri, displayName: String, sizeBytes: Long, sizeStr: String) {
        uiState = HomeIntakeUiState(
            hasFile = true,
            isLoadingMetadata = false,
            kind = HomeIntakeKind.DOCUMENT,
            displayName = displayName,
            metaLine = if (sizeBytes > 0) "$sizeStr · Office Document" else "Office Document",
            iconRes = R.drawable.ic_pdf_file,
            actions = listOf(
                HomeSuggestedAction("Doc to PDF", R.drawable.ic_pdf_file, isPrimary = true) {
                    activity.pdfSuiteCoordinator.openQuickTool(PdfQuickToolController.QuickMode.DOC_TO_PDF)
                    activity.workspaceHost.getOrInflatePdfQuickTool()
                    activity.pdfSuiteCoordinator.quickToolController.handleFilesSelected(listOf(uri))
                },
                HomeSuggestedAction("Provenance", R.drawable.ic_certificate) {
                    activity.openProvenance()
                    activity.workspaceHost.getOrInflateProvenance()
                    activity.provenanceController.handleFileSelected(uri)
                },
                HomeSuggestedAction("Code Bundler", R.drawable.ic_tab_bundle) {
                    activity.openTool(ToolMode.AI_BUNDLE)
                    activity.handleSingleFileSelected(uri)
                },
            ),
        )
    }

    private fun bindOtherState(uri: Uri, displayName: String, sizeBytes: Long, sizeStr: String, mimeType: String) {
        uiState = HomeIntakeUiState(
            hasFile = true,
            isLoadingMetadata = false,
            kind = HomeIntakeKind.OTHER,
            displayName = displayName,
            metaLine = if (sizeBytes > 0) "$sizeStr · ${mimeType.ifEmpty { "File" }}" else mimeType.ifEmpty { "Selected File" },
            iconRes = R.drawable.ic_certificate,
            actions = buildOtherActions(uri),
        )
    }

    private fun buildOtherActions(uri: Uri): List<HomeSuggestedAction> = listOf(
        HomeSuggestedAction("Provenance", R.drawable.ic_certificate, isPrimary = true) {
            activity.openProvenance()
            activity.workspaceHost.getOrInflateProvenance()
            activity.provenanceController.handleFileSelected(uri)
        },
        HomeSuggestedAction("Code Bundler", R.drawable.ic_tab_bundle) {
            activity.openTool(ToolMode.AI_BUNDLE)
            activity.handleSingleFileSelected(uri)
        },
    )

    private fun buildPdfActions(
        uri: Uri,
        displayName: String,
        hasSignatures: Boolean,
        isEncrypted: Boolean,
        password: String?,
        bytes: ByteArray?,
        sizeStr: String,
    ): List<HomeSuggestedAction> = when {
        hasSignatures -> listOf(
            HomeSuggestedAction("Verify Signature", R.drawable.ic_signature_valid, isPrimary = true) {
                activity.openPdfSignature()
                activity.workspaceHost.getOrInflatePdfSignature()
                if (bytes != null) {
                    activity.pdfSignatureController.loadPdfBytes(bytes, displayName, password ?: "")
                } else {
                    activity.pdfSignatureController.handlePdfSelected(uri)
                }
            },
            HomeSuggestedAction("PDF Quick Tool", R.drawable.ic_pdf_file) {
                showPdfQuickToolPopup(uri, displayName, password, bytes)
            },
            HomeSuggestedAction("Extract Text", R.drawable.ic_tab_bundle) {
                activity.pdfSuiteCoordinator.openExtractText()
                activity.workspaceHost.getOrInflatePdfExtractText()
                activity.pdfSuiteCoordinator.extractTextController.handlePdfSelected(uri)
            },
        )
        isEncrypted && password.isNullOrEmpty() -> listOf(
            HomeSuggestedAction("Unlock PDF", R.drawable.ic_lock_open, isPrimary = true) {
                if (bytes != null) {
                    showPdfPasswordDialog(uri, displayName, sizeStr, bytes)
                } else {
                    activity.openPdfUnlock()
                    activity.workspaceHost.getOrInflatePdfUnlock()
                    activity.pdfUnlockController.handlePdfSelected(uri)
                }
            },
            HomeSuggestedAction("PDF Quick Tool", R.drawable.ic_pdf_file) {
                showPdfQuickToolPopup(uri, displayName, null, bytes)
            },
            HomeSuggestedAction("Verify Signature", R.drawable.ic_signature_valid) {
                activity.openPdfSignature()
                activity.workspaceHost.getOrInflatePdfSignature()
                if (bytes != null) {
                    activity.pdfSignatureController.loadPdfBytes(bytes, displayName, "")
                } else {
                    activity.pdfSignatureController.handlePdfSelected(uri)
                }
            },
        )
        else -> listOf(
            HomeSuggestedAction("PDF Quick Tool", R.drawable.ic_pdf_file, isPrimary = true) {
                showPdfQuickToolPopup(uri, displayName, password, bytes)
            },
            HomeSuggestedAction("Extract Text", R.drawable.ic_tab_bundle) {
                activity.pdfSuiteCoordinator.openExtractText()
                activity.workspaceHost.getOrInflatePdfExtractText()
                activity.pdfSuiteCoordinator.extractTextController.handlePdfSelected(uri)
            },
            HomeSuggestedAction(
                if (isEncrypted) "Unlock PDF" else "Verify Signature",
                if (isEncrypted) R.drawable.ic_lock_open else R.drawable.ic_signature_valid,
            ) {
                if (isEncrypted) {
                    activity.openPdfUnlock()
                    activity.workspaceHost.getOrInflatePdfUnlock()
                    activity.pdfUnlockController.handlePdfSelected(uri)
                } else {
                    activity.openPdfSignature()
                    activity.workspaceHost.getOrInflatePdfSignature()
                    if (bytes != null) {
                        activity.pdfSignatureController.loadPdfBytes(bytes, displayName, "")
                    } else {
                        activity.pdfSignatureController.handlePdfSelected(uri)
                    }
                }
            },
        )
    }

    fun showPdfPasswordDialog(
        uri: Uri,
        displayName: String,
        sizeStr: String,
        bytes: ByteArray,
    ) {
        showPdfPasswordComposeDialog(
            activity = activity,
            title = "Protected PDF Document",
            subtitle = "Signature Verification & Quick Tools",
            prompt = "This document is password protected. Enter the password to inspect signatures and access PDF tools.",
            confirmLabel = "Verify & Unlock",
        ) { pwd, handle ->
            handle.setError(null)
            handle.setBusy(true)
            activity.lifecycleScope.launch(Dispatchers.IO) {
                try {
                    PDDocument.load(ByteArrayInputStream(bytes), pwd).use { doc ->
                        val hasSigs = !doc.signatureDictionaries.isNullOrEmpty()
                        withContext(Dispatchers.Main) {
                            handle.setBusy(false)
                            currentHomeIntakePdfPassword = pwd
                            handle.dialog.dismiss()
                            applyPdfRecommendations(uri, displayName, sizeStr, hasSignatures = hasSigs, isEncrypted = true, password = pwd, bytes = bytes)
                        }
                    }
                } catch (_: InvalidPasswordException) {
                    withContext(Dispatchers.Main) {
                        handle.setBusy(false)
                        handle.setError("Incorrect password. Please try again.")
                    }
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        handle.setBusy(false)
                        handle.setError("Failed to load document: ${e.message}")
                    }
                }
            }
        }
    }

    fun applyPdfRecommendations(
        uri: Uri,
        displayName: String,
        sizeStr: String,
        hasSignatures: Boolean,
        isEncrypted: Boolean,
        password: String?,
        bytes: ByteArray?,
    ) {
        val meta = when {
            hasSignatures -> if (isEncrypted) "$sizeStr · Unlocked · Digitally Signed" else "$sizeStr · Digitally Signed PDF"
            isEncrypted && password.isNullOrEmpty() -> "$sizeStr · Protected PDF (Locked)"
            isEncrypted -> "$sizeStr · Unlocked PDF"
            else -> "$sizeStr · PDF Document"
        }
        uiState = HomeIntakeUiState(
            hasFile = true,
            isLoadingMetadata = false,
            kind = HomeIntakeKind.PDF,
            displayName = displayName,
            metaLine = meta,
            iconRes = R.drawable.ic_pdf_file,
            actions = buildPdfActions(uri, displayName, hasSignatures, isEncrypted, password, bytes, sizeStr),
        )
    }

    /** Capture one selection for this sheet only. Opening Tools normally never inherits it. */
    fun showFileActions() {
        val uri = currentHomeIntakeUri ?: return
        val selection = uiState
        if (selection.isLoadingMetadata || !selection.hasFile) return
        if (selection.kind == HomeIntakeKind.PDF) {
            showPdfQuickToolPopup(uri, selection.displayName, currentHomeIntakePdfPassword, currentHomeIntakePdfBytes)
            return
        }
        val actions = buildList<PdfQuickToolOptionItem> {
            selection.actions.forEach { action ->
                add(PdfQuickToolOptionItem(action.label, selection.displayName, action.iconRes, action.onClick))
            }
            if (selection.kind == HomeIntakeKind.PHOTO) {
                val quality = WorkspaceRoute.IMAGE_QUALITY
                add(PdfQuickToolOptionItem(quality.title, quality.description, quality.iconRes) {
                    activity.openImageQuality()
                    if (onScreen(ScreenState.IMAGE_QUALITY)) activity.imageQualityController.handleImageSelected(uri)
                })
                val redact = ToolOperationRegistry.nestedUtilityOperations.first { it.id == "image_redact_pii" }
                add(PdfQuickToolOptionItem(redact.title, redact.description, redact.iconRes) {
                    activity.openImageStudio()
                    if (onScreen(ScreenState.IMAGE_STUDIO)) activity.imageStudioController.openForRedaction(uri)
                })
                addAll(documentActions(uri, selection.displayName, image = true))
            }
            if (selection.kind != HomeIntakeKind.DOCUMENT && selection.kind != HomeIntakeKind.OTHER) {
                val verify = WorkspaceRoute.PROVENANCE
                add(PdfQuickToolOptionItem(verify.title, verify.description, verify.iconRes) {
                    activity.openProvenance()
                    if (onScreen(ScreenState.PROVENANCE)) activity.provenanceController.handleFileSelected(uri)
                })
            }
        }
        showActions(uri, selection.displayName, actions)
    }

    private fun onScreen(screen: ScreenState) = activity.navigationController.currentScreen == screen

    private fun showActions(uri: Uri, name: String, tools: List<PdfQuickToolOptionItem>) {
        showFileActionsComposeSheet(activity, name, tools.map { item ->
            item.copy(onSelect = {
                if (uri == currentHomeIntakeUri && !activity.isDestroyed && !activity.isFinishing) item.onSelect()
            })
        })
    }

    private fun showPdfQuickToolPopup(uri: Uri, displayName: String, password: String?, bytes: ByteArray?) {
        showActions(uri, displayName, documentActions(uri, displayName, image = false, password = password, bytes = bytes))
    }

    private fun documentActions(
        uri: Uri,
        displayName: String,
        image: Boolean,
        password: String? = null,
        bytes: ByteArray? = null,
    ): List<PdfQuickToolOptionItem> {
        val suite = activity.pdfSuiteCoordinator
        return ToolOperationRegistry.pdfActionsFor(if (image) "image/" else "application/pdf").map { op ->
            PdfQuickToolOptionItem(op.title, op.description, op.iconRes) {
                val target = ToolOperationDispatcher.resolve(op)
                activity.openToolOperation(op)
                when (target) {
                    is ToolDispatchTarget.PdfQuick -> if (onScreen(ScreenState.PDF_QUICK_TOOL) &&
                        suite.quickToolController.currentMode == target.mode
                    ) suite.quickToolController.handleFilesSelected(listOf(uri))
                    is ToolDispatchTarget.PdfExtractText -> if (onScreen(ScreenState.PDF_EXTRACT_TEXT)) {
                        if (image) suite.extractTextController.handleImagesSelected(listOf(uri))
                        else suite.extractTextController.handlePdfSelected(uri)
                    }
                    ToolDispatchTarget.PdfExtractPages -> if (onScreen(ScreenState.PDF_EXTRACT_PAGES)) suite.extractPagesController.handlePdfSelected(uri)
                    ToolDispatchTarget.PdfWatermark -> if (onScreen(ScreenState.PDF_WATERMARK)) suite.watermarkController.onPdfSelected(uri)
                    ToolDispatchTarget.PdfFlatten -> if (onScreen(ScreenState.PDF_FLATTEN)) suite.flattenController.onPdfSelected(uri)
                    ToolDispatchTarget.PdfImposition -> if (onScreen(ScreenState.PDF_IMPOSITION)) suite.impositionController.onPdfSelected(uri)
                    ToolDispatchTarget.PdfUnlock -> if (onScreen(ScreenState.PDF_UNLOCK)) activity.pdfUnlockController.handlePdfSelected(uri)
                    ToolDispatchTarget.PdfSignature -> if (onScreen(ScreenState.PDF_SIGNATURE)) {
                        if (bytes != null) activity.pdfSignatureController.loadPdfBytes(bytes, displayName, password.orEmpty())
                        else activity.pdfSignatureController.handlePdfSelected(uri)
                    }
                    is ToolDispatchTarget.Workspace -> Unit
                }
            }
        }
    }

    fun showMarkdownPdfThemePopup(uri: Uri, displayName: String) {
        showVfChoiceDialog(
            activity = activity,
            title = "PDF appearance",
            options = listOf(
                VfDialogOption("Dark theme PDF", "Dark background and light text") {
                    if (uri == currentHomeIntakeUri) activity.openMarkdownViewer(uri, displayName, MarkdownTheme.DARK)
                },
                VfDialogOption("Light theme PDF", "White background for printing") {
                    if (uri == currentHomeIntakeUri) activity.openMarkdownViewer(uri, displayName, MarkdownTheme.LIGHT)
                },
            ),
        )
    }

    fun exportMarkdownToDocx(uri: Uri, displayName: String) {
        if (uri != currentHomeIntakeUri || conversionJob?.isActive == true) return
        val baseName = SafStorageManager.sanitizeLeafFilename(displayName.substringBeforeLast("."), "document")
        conversionJob = activity.lifecycleScope.launch {
            try {
                deliverMarkdownAttachment(activity.cacheDir, "$baseName.docx", { file, checkpoint ->
                    val content = activity.contentResolver.openInputStream(uri)?.use {
                        MarkdownTextInput.read(it, checkpoint)
                    } ?: throw java.io.IOException("No document stream available")
                    MarkdownDocxExporter.exportToDocx(content, file, baseName, checkpoint)
                }) { docxFile ->
                    if (uri != currentHomeIntakeUri || activity.isFinishing || activity.isDestroyed ||
                        !onScreen(ScreenState.HOME)) return@deliverMarkdownAttachment false
                    val shareUri = FileProvider.getUriForFile(
                        activity,
                        "${activity.packageName}.provider",
                        docxFile,
                    )
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                        putExtra(Intent.EXTRA_STREAM, shareUri)
                        putExtra(Intent.EXTRA_SUBJECT, docxFile.name)
                        clipData = ClipData.newUri(activity.contentResolver, docxFile.name, shareUri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    activity.startActivity(Intent.createChooser(intent, "Save or Share DOCX"))
                    true
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Toast.makeText(activity, "Failed to export DOCX: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private var conversionJob: Job? = null

    fun clearHomeFileIntake() {
        conversionJob?.cancel()
        tokenGate.invalidate()
        activeIntakeJob?.cancel()
        activeIntakeJob = null
        currentHomeIntakeUri = null
        currentHomeIntakePdfBytes = null
        currentHomeIntakePdfPassword = null
        uiState = HomeIntakeUiState()
    }
}
