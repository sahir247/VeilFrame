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
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.veilframe.app.MainActivity
import com.veilframe.app.R
import com.veilframe.app.databinding.DialogPdfPasswordBinding
import com.veilframe.app.databinding.DialogPdfQuickToolPickerBinding
import com.veilframe.app.databinding.ItemPdfQuickToolOptionBinding
import com.veilframe.app.markdown.MarkdownDocxExporter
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
        HomeSuggestedAction("Scan Folder", R.drawable.ic_tab_folder) {
            activity.openTool(ToolMode.FOLDER_SCANNER)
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
        val dialogBinding = DialogPdfPasswordBinding.inflate(activity.layoutInflater)
        val dialog = MaterialAlertDialogBuilder(activity)
            .setView(dialogBinding.root)
            .create()
        dialog.setCancelable(true)

        dialogBinding.tvPasswordDialogTitle.text = "Protected PDF Document"
        dialogBinding.tvPasswordDialogSubtitle.text = "Signature Verification & Quick Tools"
        dialogBinding.tvPasswordDialogPrompt.text = "This document is password protected. Enter the password to inspect signatures and access PDF tools."
        dialogBinding.btnPasswordUnlock.text = "Verify & Unlock"

        dialogBinding.btnPasswordDialogClose.setOnClickListener { dialog.dismiss() }
        dialogBinding.btnPasswordCancel.setOnClickListener { dialog.dismiss() }

        dialogBinding.btnPasswordUnlock.setOnClickListener {
            val pwd = dialogBinding.etPdfPassword.text?.toString().orEmpty()
            dialogBinding.tvPasswordError.visibility = View.GONE

            activity.lifecycleScope.launch(Dispatchers.IO) {
                try {
                    PDDocument.load(ByteArrayInputStream(bytes), pwd).use { doc ->
                        val hasSigs = !doc.signatureDictionaries.isNullOrEmpty()
                        withContext(Dispatchers.Main) {
                            currentHomeIntakePdfPassword = pwd
                            dialog.dismiss()
                            applyPdfRecommendations(uri, displayName, sizeStr, hasSignatures = hasSigs, isEncrypted = true, password = pwd, bytes = bytes)
                        }
                    }
                } catch (_: InvalidPasswordException) {
                    withContext(Dispatchers.Main) {
                        dialogBinding.tvPasswordError.text = "Incorrect password. Please try again."
                        dialogBinding.tvPasswordError.visibility = View.VISIBLE
                    }
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        dialogBinding.tvPasswordError.text = "Failed to load document: ${e.message}"
                        dialogBinding.tvPasswordError.visibility = View.VISIBLE
                    }
                }
            }
        }

        dialog.show()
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

    fun showPdfQuickToolPopup(
        uri: Uri,
        displayName: String,
        password: String?,
        bytes: ByteArray?,
    ) {
        val dialogBinding = DialogPdfQuickToolPickerBinding.inflate(activity.layoutInflater)
        val dialog = MaterialAlertDialogBuilder(activity)
            .setView(dialogBinding.root)
            .create()
        dialog.setCancelable(true)

        dialogBinding.tvPdfToolPickerSubtitle.text = "Select a tool to apply to $displayName"
        dialogBinding.btnPdfToolPickerClose.setOnClickListener { dialog.dismiss() }

        data class ToolOption(val title: String, val subtitle: String, val iconRes: Int, val onSelect: () -> Unit)

        val tools = listOf(
            ToolOption("Organize & Split", "Extract pages, split chapters, or reorder sheets", R.drawable.ic_crop) {
                activity.pdfSuiteCoordinator.openQuickTool(PdfQuickToolController.QuickMode.SPLIT)
                activity.workspaceHost.getOrInflatePdfQuickTool()
                activity.pdfSuiteCoordinator.quickToolController.handleFilesSelected(listOf(uri))
            },
            ToolOption("Merge Documents", "Combine multiple PDF documents into one", R.drawable.ic_tab_bundle) {
                activity.pdfSuiteCoordinator.openQuickTool(PdfQuickToolController.QuickMode.MERGE)
                activity.workspaceHost.getOrInflatePdfQuickTool()
                activity.pdfSuiteCoordinator.quickToolController.handleFilesSelected(listOf(uri))
            },
            ToolOption("Compress PDF", "Smart local size reduction", R.drawable.ic_compress) {
                activity.pdfSuiteCoordinator.openQuickTool(PdfQuickToolController.QuickMode.COMPRESS)
                activity.workspaceHost.getOrInflatePdfQuickTool()
                activity.pdfSuiteCoordinator.quickToolController.handleFilesSelected(listOf(uri))
            },
            ToolOption("Rotate Pages", "Fix orientation (90°, 180°, 270° clockwise)", R.drawable.ic_rotate) {
                activity.pdfSuiteCoordinator.openQuickTool(PdfQuickToolController.QuickMode.ROTATE)
                activity.workspaceHost.getOrInflatePdfQuickTool()
                activity.pdfSuiteCoordinator.quickToolController.handleFilesSelected(listOf(uri))
            },
            ToolOption("Reorder Pages", "Rearrange page sequence order", R.drawable.ic_drag_handle) {
                activity.pdfSuiteCoordinator.openQuickTool(PdfQuickToolController.QuickMode.REORDER)
                activity.workspaceHost.getOrInflatePdfQuickTool()
                activity.pdfSuiteCoordinator.quickToolController.handleFilesSelected(listOf(uri))
            },
            ToolOption("Delete Pages", "Remove unwanted sheets from document", R.drawable.ic_delete) {
                activity.pdfSuiteCoordinator.openQuickTool(PdfQuickToolController.QuickMode.DELETE)
                activity.workspaceHost.getOrInflatePdfQuickTool()
                activity.pdfSuiteCoordinator.quickToolController.handleFilesSelected(listOf(uri))
            },
            ToolOption("Watermark", "Add text or image watermark", R.drawable.ic_color_filter) {
                activity.pdfSuiteCoordinator.openWatermark()
                activity.workspaceHost.getOrInflatePdfWatermark()
                activity.pdfSuiteCoordinator.watermarkController.onPdfSelected(uri)
            },
            ToolOption("Lock & Encrypt", "Password protection & 256-bit AES encryption", R.drawable.ic_lock) {
                activity.pdfSuiteCoordinator.openQuickTool(PdfQuickToolController.QuickMode.LOCK)
                activity.workspaceHost.getOrInflatePdfQuickTool()
                activity.pdfSuiteCoordinator.quickToolController.handleFilesSelected(listOf(uri))
            },
            ToolOption("Unlock / Decrypt", "Remove document password offline", R.drawable.ic_lock_open) {
                activity.openPdfUnlock()
                activity.workspaceHost.getOrInflatePdfUnlock()
                activity.pdfUnlockController.handlePdfSelected(uri)
            },
            ToolOption("Visual Signature", "Draw a visual ink stamp (not cryptographic)", R.drawable.ic_sign_pdf) {
                activity.pdfSuiteCoordinator.openQuickTool(PdfQuickToolController.QuickMode.SIGN)
                activity.workspaceHost.getOrInflatePdfQuickTool()
                activity.pdfSuiteCoordinator.quickToolController.handleFilesSelected(listOf(uri))
            },
            ToolOption("Fill Forms", "Edit interactive AcroForm fields", R.drawable.ic_fill_form) {
                activity.pdfSuiteCoordinator.openQuickTool(PdfQuickToolController.QuickMode.FILL_FORMS)
                activity.workspaceHost.getOrInflatePdfQuickTool()
                activity.pdfSuiteCoordinator.quickToolController.handleFilesSelected(listOf(uri))
            },
            ToolOption("Images to PDF", "Compile photos into PDF", R.drawable.ic_tab_image) {
                activity.pdfSuiteCoordinator.openQuickTool(PdfQuickToolController.QuickMode.IMAGE_TO_PDF)
                activity.workspaceHost.getOrInflatePdfQuickTool()
                activity.pdfSuiteCoordinator.quickToolController.handleFilesSelected(listOf(uri))
            },
            ToolOption("PDF to Images", "Export pages to WebP, PNG, or JPG", R.drawable.ic_tab_image) {
                activity.pdfSuiteCoordinator.openQuickTool(PdfQuickToolController.QuickMode.PDF_TO_IMAGE)
                activity.workspaceHost.getOrInflatePdfQuickTool()
                activity.pdfSuiteCoordinator.quickToolController.handleFilesSelected(listOf(uri))
            },
            ToolOption("Sanitize Metadata", "Strip hidden XMP, author & creator metadata", R.drawable.ic_exif) {
                activity.pdfSuiteCoordinator.openQuickTool(PdfQuickToolController.QuickMode.METADATA)
                activity.workspaceHost.getOrInflatePdfQuickTool()
                activity.pdfSuiteCoordinator.quickToolController.handleFilesSelected(listOf(uri))
            },
            ToolOption("Extract Text", "Extract searchable plain text from pages", R.drawable.ic_text) {
                activity.pdfSuiteCoordinator.openExtractText()
                activity.workspaceHost.getOrInflatePdfExtractText()
                activity.pdfSuiteCoordinator.extractTextController.handlePdfSelected(uri)
            },
            ToolOption("Verify Signature", "Verify cryptographic signatures and cert chain", R.drawable.ic_signature_valid) {
                activity.openPdfSignature()
                activity.workspaceHost.getOrInflatePdfSignature()
                if (bytes != null) {
                    activity.pdfSignatureController.loadPdfBytes(bytes, displayName, password ?: "")
                } else {
                    activity.pdfSignatureController.handlePdfSelected(uri)
                }
            },
        )

        for (tool in tools) {
            val itemBinding = ItemPdfQuickToolOptionBinding.inflate(
                activity.layoutInflater,
                dialogBinding.containerPdfToolsList,
                false,
            )
            itemBinding.ivToolOptionIcon.setImageResource(tool.iconRes)
            itemBinding.tvToolOptionTitle.text = tool.title
            itemBinding.tvToolOptionSubtitle.text = tool.subtitle
            itemBinding.cardToolOption.setOnClickListener {
                dialog.dismiss()
                tool.onSelect()
            }
            dialogBinding.containerPdfToolsList.addView(itemBinding.root)
        }

        dialog.show()
    }

    fun showMarkdownPdfThemePopup(uri: Uri, displayName: String) {
        val themeOptions = arrayOf("Dark Theme PDF", "Light Theme (White Background) PDF")
        MaterialAlertDialogBuilder(activity)
            .setTitle("Select PDF Appearance")
            .setItems(themeOptions) { dialog, which ->
                dialog.dismiss()
                val targetTheme = if (which == 0) MarkdownTheme.DARK else MarkdownTheme.LIGHT
                activity.openMarkdownViewer(uri, displayName)
                activity.markdownViewerController.exportToPdfWithTheme(targetTheme)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    fun exportMarkdownToDocx(uri: Uri, displayName: String) {
        activity.lifecycleScope.launch(Dispatchers.IO) {
            try {
                val content = activity.contentResolver.openInputStream(uri)?.use {
                    it.bufferedReader(Charsets.UTF_8).readText()
                } ?: ""
                val rawBaseName = displayName.substringBeforeLast(".")
                val baseName = SafStorageManager.sanitizeLeafFilename(rawBaseName, "document")
                val docxFile = SafStorageManager.safeStagingChild(activity.cacheDir, "$baseName.docx")
                MarkdownDocxExporter.exportToDocx(content, docxFile, baseName)
                withContext(Dispatchers.Main) {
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
                    Toast.makeText(activity, "DOCX created: ${docxFile.name}", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(activity, "Failed to export DOCX: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun clearHomeFileIntake() {
        tokenGate.invalidate()
        activeIntakeJob?.cancel()
        activeIntakeJob = null
        currentHomeIntakeUri = null
        currentHomeIntakePdfBytes = null
        currentHomeIntakePdfPassword = null
        uiState = HomeIntakeUiState()
    }
}
