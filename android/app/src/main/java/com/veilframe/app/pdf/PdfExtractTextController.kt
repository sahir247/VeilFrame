package com.veilframe.app.pdf

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.veilframe.app.R
import com.veilframe.app.databinding.LayoutPdfExtractTextBinding
import com.veilframe.app.navigation.ToolWorkStateContract
import com.veilframe.app.ocr.OcrBackendCoordinator
import com.veilframe.app.ocr.OcrBackendKind
import com.veilframe.app.ocr.OcriaEndToEndPipeline
import com.veilframe.app.pdf.operations.DocumentExportPreset
import com.veilframe.app.pdf.operations.OcrLanguage
import com.veilframe.app.pdf.operations.PdfOcrProcessor
import com.veilframe.app.pdf.operations.StructuredDocument
import com.veilframe.app.pdf.operations.StructuredDocumentLayout
import com.veilframe.app.pdf.operations.StructuredDocxExporter
import com.veilframe.app.pdf.operations.StructuredXlsxExporter
import com.veilframe.app.pdf.operations.TextExtractor
import com.veilframe.app.ui.dialogs.showWithTypography
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Unified OCR & document conversion controller handling:
 * - PDF -> TXT, Word (.docx), Excel (.xlsx), Searchable PDF (.pdf)
 * - Image(s) -> TXT, Word (.docx), Excel (.xlsx), Searchable PDF (.pdf) with table bookmarks
 * Prefers native embedded PDF text per page when non-blank and automatically rotates sideways scans.
 */
class PdfExtractTextController(
    private val activity: AppCompatActivity,
    private val binding: LayoutPdfExtractTextBinding,
    private val scope: CoroutineScope,
    private val onPickPdfRequest: () -> Unit,
    private val onPickImagesRequest: () -> Unit = onPickPdfRequest,
    private val onSaveTextRequest: (ByteArray, String) -> Unit,
    private val onSaveFileFromDiskRequest: ((File, String, String) -> Unit)? = null,
    private val onNavigateBack: () -> Unit,
) : ToolWorkStateContract {

    private var activePreset: DocumentExportPreset = DocumentExportPreset.TEXT_AND_OCR
    private var activeSourceUris: List<Uri> = emptyList()
    private var activeSourceIsImages: Boolean = false
    private var activeSourceName: String = "document.pdf"
    private var activeTotalPages: Int = 1
    private var selectedLanguage: OcrLanguage = OcrLanguage.LATIN
    private var selectedBackend: OcrBackendKind = OcrBackendCoordinator.defaultBackend()
    private var extractedDocument: StructuredDocument? = null
    private var extractedTextContent: String = ""
    private var extractionJob: Job? = null
    private var isExtracting: Boolean = false
    private var isSaved: Boolean = false
    private var generation = 0L
    private var scriptDialog: AlertDialog? = null
    private var sourceChooserDialog: AlertDialog? = null

    private val textExtractor by lazy { TextExtractor() }

    override fun hasPickedMedia(): Boolean = activeSourceUris.isNotEmpty()
    override fun hasUnsavedWork(): Boolean = (extractedTextContent.isNotEmpty() || extractedDocument != null) && !isSaved
    override val isProcessing: Boolean get() = isExtracting

    override fun discardAndReleaseAllResources() {
        generation++
        scriptDialog?.dismiss(); scriptDialog = null
        sourceChooserDialog?.dismiss(); sourceChooserDialog = null
        extractionJob?.cancel()
        activeSourceUris = emptyList()
        activeSourceIsImages = false
        activeSourceName = "document.pdf"
        activeTotalPages = 1
        extractedDocument = null
        extractedTextContent = ""
        isExtracting = false
        isSaved = false
        binding.containerExtractTextDocInfo.visibility = View.GONE
        binding.layoutExtractOptions.visibility = View.GONE
        binding.tilExtractPageRange.visibility = View.GONE
        binding.etExtractPageRange.setText("")
        binding.containerExtractTextLoading.visibility = View.GONE
        binding.cardOcrPromptBanner.visibility = View.GONE
        binding.containerExtractTextResults.visibility = View.GONE
        binding.cardExtractTablesPreview.visibility = View.GONE
        binding.tvExtractTextWarnings.visibility = View.GONE
        binding.containerExtractTextEmptyState.visibility = View.VISIBLE
        binding.btnPdfExtractTextReset.visibility = View.GONE
        binding.tvExtractedContent.text = ""
    }

    fun setPreset(preset: DocumentExportPreset) {
        activePreset = preset
        binding.toolbarPdfExtractText.title = preset.title
        binding.toolbarPdfExtractText.subtitle = preset.subtitle
        binding.btnRunOcrFallback.text = preset.defaultActionLabel
    }

    fun init() {
        setupToolbar()
        setupPicker()
        setupActions()
        updateEngineButtonLabel()
        updateScriptButtonLabel()
        setPreset(activePreset)
    }

    private fun setupToolbar() {
        binding.toolbarPdfExtractText.setNavigationOnClickListener { onNavigateBack() }
        binding.btnPdfExtractTextReset.setOnClickListener { discardAndReleaseAllResources() }
    }

    private fun setupPicker() {
        binding.btnPickPdfSource.setOnClickListener {
            if (!isExtracting) onPickPdfRequest()
        }
        binding.btnPickImagesSource.setOnClickListener {
            if (!isExtracting) onPickImagesRequest()
        }
        binding.btnExtractTextChangeDoc.setOnClickListener {
            if (isExtracting) return@setOnClickListener
            sourceChooserDialog?.dismiss()
            val dialog = MaterialAlertDialogBuilder(activity)
                .setTitle("Choose source")
                .setItems(arrayOf("PDF document", "Image(s) (JPG, PNG, WebP)")) { _, which ->
                    if (which == 0) onPickPdfRequest() else onPickImagesRequest()
                }
                .setNegativeButton("Cancel", null)
                .showWithTypography()
            sourceChooserDialog = dialog
            dialog.setOnDismissListener { if (sourceChooserDialog === dialog) sourceChooserDialog = null }
        }
        binding.btnExtractEngineSelect.setOnClickListener { chooseOcrEngine() }
        binding.btnExtractScriptSelect.setOnClickListener { chooseOcrScript() }
    }

    fun handlePdfSelected(uri: Uri) {
        handleSourcesSelected(listOf(uri), isImages = false)
    }

    fun handleImagesSelected(uris: List<Uri>) {
        if (uris.isEmpty()) return
        handleSourcesSelected(uris, isImages = true)
    }

    private fun handleSourcesSelected(uris: List<Uri>, isImages: Boolean) {
        if (uris.isEmpty()) return
        scriptDialog?.dismiss(); scriptDialog = null
        activeSourceUris = uris
        activeSourceIsImages = isImages
        extractedDocument = null
        extractedTextContent = ""
        isSaved = false
        binding.tvExtractedContent.text = ""
        binding.cardExtractTablesPreview.visibility = View.GONE
        binding.tvExtractTextWarnings.visibility = View.GONE
        binding.etExtractPageRange.setText("")

        val firstName = queryDocumentName(uris.first())
        activeSourceName = if (isImages && uris.size > 1) {
            "${firstName.substringBeforeLast('.')}_${uris.size}_images"
        } else {
            firstName
        }

        binding.containerExtractTextEmptyState.visibility = View.GONE
        binding.containerExtractTextDocInfo.visibility = View.VISIBLE
        binding.layoutExtractOptions.visibility = View.VISIBLE
        binding.btnPdfExtractTextReset.visibility = View.VISIBLE
        binding.ivExtractSourceIcon.setImageResource(
            if (isImages) R.drawable.ic_tab_image else R.drawable.ic_pdf_file
        )
        binding.tvExtractTextDocName.text = if (isImages && uris.size > 1) {
            "${uris.size} images selected ($firstName...)"
        } else {
            firstName
        }

        if (isImages) {
            activeTotalPages = uris.size
            binding.tilExtractPageRange.visibility = View.GONE
            binding.tvExtractTextDocMeta.text = "${uris.size} image(s) • Ready for OCR & table extraction"
            showActionBanner(
                title = "Ready to Scan Image(s)",
                body = "Auto-orients sideways photos, detects ruled & aligned tables, and exports TXT, Word (.docx), Excel (.xlsx), or Searchable PDF.",
                buttonLabel = activePreset.defaultActionLabel,
            )
            // When launched straight from a conversion card, kick off scanning immediately.
            if (activePreset != DocumentExportPreset.TEXT_AND_OCR) {
                runStructuredExtraction(forceOcr = true)
            }
        } else {
            binding.tvExtractTextDocMeta.text = "Reading document metadata..."
            runInitialPdfProbe(uris.first())
        }
    }

    private fun runInitialPdfProbe(uri: Uri) {
        val owner = ++generation
        extractionJob?.cancel()
        isExtracting = true
        binding.containerExtractTextLoading.visibility = View.VISIBLE
        binding.tvExtractTextLoadingStatus.text = "Checking embedded text streams..."
        binding.cardOcrPromptBanner.visibility = View.GONE
        binding.containerExtractTextResults.visibility = View.GONE

        extractionJob = scope.launch(Dispatchers.IO) {
            val result = textExtractor.extractText(activity, uri)
            withContext(Dispatchers.Main) {
                if (owner != generation || activeSourceUris.firstOrNull() != uri) return@withContext
                isExtracting = false
                binding.containerExtractTextLoading.visibility = View.GONE

                if (result.isSuccess) {
                    val data = result.getOrNull()
                    val text = data?.text?.trim().orEmpty()
                    val pageCount = data?.pageCount ?: 1
                    activeTotalPages = pageCount
                    binding.tilExtractPageRange.visibility = if (pageCount > 1) View.VISIBLE else View.GONE
                    binding.tvExtractTextDocMeta.text = "$pageCount page(s) • Ready"

                    if (!com.veilframe.app.ocr.OcrBackendCoordinator.preferNativePdfText(text)) {
                        extractedTextContent = ""
                        extractedDocument = null
                        val rangeHint = if (pageCount > 1) {
                            " Tip: enter a page range (e.g. 1 or 1-3) above to scan just what you need."
                        } else ""
                        showActionBanner(
                            title = "Scanned PDF Detected",
                            body = "No embedded text stream found. Run on-device OCR with auto-orientation and table grid detection to export TXT, Word (.docx), Excel (.xlsx), or Searchable PDF.$rangeHint",
                            buttonLabel = activePreset.defaultActionLabel,
                        )
                    } else if (activePreset == DocumentExportPreset.EXCEL || activePreset == DocumentExportPreset.WORD) {
                        // Build structured native document immediately so tables/headings export cleanly.
                        runStructuredExtraction(forceOcr = false)
                    } else {
                        val nativePages = listOf(StructuredDocumentLayout.buildNativePage(1, text))
                        val doc = StructuredDocument(
                            sourceTitle = activeSourceName,
                            pages = nativePages,
                            sourceIsImages = false,
                            residualPiiGuaranteedAbsent = false,
                        )
                        extractedDocument = doc
                        extractedTextContent = text
                        displayResults(doc)
                    }
                } else {
                    Toast.makeText(
                        activity,
                        "Failed to read PDF: ${result.exceptionOrNull()?.message}",
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        }
    }

    private fun showActionBanner(title: String, body: String, buttonLabel: String) {
        binding.tvOcrBannerTitle.text = title
        binding.tvOcrBannerBody.text = body
        binding.btnRunOcrFallback.text = buttonLabel
        binding.cardOcrPromptBanner.visibility = View.VISIBLE
        binding.containerExtractTextResults.visibility = View.GONE
    }

    private fun updateEngineButtonLabel() {
        val label = when (selectedBackend) {
            OcrBackendKind.ML_KIT_ACTIVE -> "Google ML Kit (Default)"
            OcrBackendKind.OCRIA_OPENCV51 -> "OCRia-nano v1.5.2 (Local Pack)"
        }
        binding.btnExtractEngineSelect.text = activity.getString(R.string.ui_ocr_engine_prefix, label)
    }

    private fun chooseOcrEngine() {
        if (isExtracting) return
        val ocriaAvail = OcriaEndToEndPipeline.probeAvailableAssets(activity)
        val items = if (ocriaAvail != null) {
            val extras = buildList {
                add("Core")
                if (ocriaAvail.hasWorld) add("World")
                if (ocriaAvail.hasDocIntelligence) add("Tables")
            }.joinToString("+")
            arrayOf(
                "Google ML Kit (Default — printed text)",
                "OCRia-nano v1.5.2 ($extras — local eval pack, higher scan/handwriting accuracy)",
            )
        } else {
            arrayOf("Google ML Kit (Default — OCRia local pack not installed)")
        }
        val currentIdx = if (selectedBackend == OcrBackendKind.OCRIA_OPENCV51 && ocriaAvail != null) 1 else 0
        scriptDialog?.dismiss()
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle("Choose OCR engine")
            .setSingleChoiceItems(items, currentIdx) { dlg, index ->
                selectedBackend = if (index == 1 && ocriaAvail != null) {
                    OcrBackendKind.OCRIA_OPENCV51
                } else {
                    OcrBackendKind.ML_KIT_ACTIVE
                }
                updateEngineButtonLabel()
                dlg.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .showWithTypography()
        scriptDialog = dialog
        dialog.setOnDismissListener { if (scriptDialog === dialog) scriptDialog = null }
    }

    private fun updateScriptButtonLabel() {
        binding.btnExtractScriptSelect.text =
            activity.getString(R.string.ui_ocr_script_prefix, selectedLanguage.displayName)
    }

    private fun chooseOcrScript() {
        if (isExtracting) return
        val scripts = OcrLanguage.entries
        val currentIdx = scripts.indexOf(selectedLanguage).coerceAtLeast(0)
        scriptDialog?.dismiss()
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle("Choose OCR script")
            .setSingleChoiceItems(scripts.map { it.displayName }.toTypedArray(), currentIdx) { dlg, index ->
                selectedLanguage = scripts[index]
                updateScriptButtonLabel()
                dlg.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .showWithTypography()
        scriptDialog = dialog
        dialog.setOnDismissListener { if (scriptDialog === dialog) scriptDialog = null }
    }

    private fun validatePageRangeOrToast(): Pair<Boolean, IntRange?> {
        if (activeSourceIsImages) return true to null
        val raw = binding.etExtractPageRange.text?.toString().orEmpty()
        if (raw.isBlank()) return true to null
        val parsed = StructuredDocumentLayout.parsePageRange(raw, activeTotalPages)
        if (parsed.isFailure) {
            Toast.makeText(activity, parsed.exceptionOrNull()?.message ?: "Invalid page range", Toast.LENGTH_LONG).show()
            return false to null
        }
        return true to parsed.getOrNull()
    }

    private fun runStructuredExtraction(forceOcr: Boolean) {
        val uris = activeSourceUris
        if (uris.isEmpty()) return
        val (validRange, pageRange) = validatePageRangeOrToast()
        if (!validRange) return

        val owner = ++generation
        val isImages = activeSourceIsImages
        val title = activeSourceName
        val language = selectedLanguage
        val backend = selectedBackend
        extractionJob?.cancel()
        extractedDocument = null
        extractedTextContent = ""
        isSaved = false
        isExtracting = true
        binding.cardOcrPromptBanner.visibility = View.GONE
        binding.containerExtractTextResults.visibility = View.GONE
        binding.containerExtractTextLoading.visibility = View.VISIBLE
        binding.tvExtractTextLoadingStatus.text = if (backend == OcrBackendKind.OCRIA_OPENCV51) {
            "Preparing OCRia-nano v1.5.2 native engine..."
        } else {
            "Preparing ${language.displayName} OCR & table detector..."
        }

        extractionJob = scope.launch(Dispatchers.IO) {
            val processor = PdfOcrProcessor(activity, language, requestedBackend = backend)
            try {
                val result = processor.extractStructuredDocument(
                    sourceUris = uris,
                    sourceIsImages = isImages,
                    sourceTitle = title,
                    pageRange = pageRange,
                    preferNativePdfText = !forceOcr && !isImages,
                    autoRotate = true,
                    autoDeskew = true,
                ) { pct, msg ->
                    scope.launch(Dispatchers.Main) {
                        if (owner == generation && isExtracting) {
                            binding.tvExtractTextLoadingStatus.text = "$msg ($pct%)"
                        }
                    }
                }
                withContext(Dispatchers.Main) {
                    if (owner != generation) return@withContext
                    isExtracting = false
                    binding.containerExtractTextLoading.visibility = View.GONE
                    val doc = result.getOrNull()
                    if (result.isFailure || doc == null) {
                        val msg = result.exceptionOrNull()?.message ?: "Extraction failed"
                        showActionBanner(
                            title = "Extraction Failed",
                            body = msg,
                            buttonLabel = "Retry Scan",
                        )
                        return@withContext
                    }
                    extractedDocument = doc
                    extractedTextContent = doc.fullText
                    if (doc.fullText.isBlank() && doc.allTables.isEmpty()) {
                        showActionBanner(
                            title = "No Readable Text Detected",
                            body = "Pages may be blank, blurred, or contain unreadable handwriting. Try changing the OCR script or scanning a clearer page.",
                            buttonLabel = "Scan Again",
                        )
                    } else {
                        displayResults(doc)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    if (owner != generation) return@withContext
                    isExtracting = false
                    binding.containerExtractTextLoading.visibility = View.GONE
                    showActionBanner(
                        title = "OCR Error",
                        body = e.message ?: "Unexpected failure",
                        buttonLabel = "Retry Scan",
                    )
                }
            } finally {
                processor.close()
            }
        }
    }

    private fun displayResults(doc: StructuredDocument) {
        binding.cardOcrPromptBanner.visibility = View.GONE
        binding.containerExtractTextResults.visibility = View.VISIBLE

        val tableCount = doc.allTables.size
        val rotatedCount = doc.pages.count { it.rotationAppliedDegrees != 0 }
        val stats = buildString {
            append("${doc.pages.size} pg")
            if (tableCount > 0) append(" • $tableCount table${if (tableCount == 1) "" else "s"}")
            append(" • ${doc.wordCount} words")
            if (rotatedCount > 0) append(" • $rotatedCount auto-rotated")
        }
        binding.tvExtractTextStats.text = stats

        val warnings = doc.warnings + doc.pages.flatMap { p ->
            p.warnings.filter { it.startsWith("Low OCR") }.map { "P${p.pageNumber}: $it" }
        }.take(2)
        if (warnings.isNotEmpty()) {
            binding.tvExtractTextWarnings.text = warnings.joinToString(" • ")
            binding.tvExtractTextWarnings.visibility = View.VISIBLE
        } else {
            binding.tvExtractTextWarnings.visibility = View.GONE
        }

        val tablePreview = doc.buildTablePreview()
        if (tablePreview.isNotEmpty()) {
            binding.tvExtractTablesTitle.text = "DETECTED TABLES ($tableCount)"
            binding.tvExtractTablesPreview.text = tablePreview
            binding.cardExtractTablesPreview.visibility = View.VISIBLE
        } else {
            binding.cardExtractTablesPreview.visibility = View.GONE
        }

        binding.tvExtractedContent.text = doc.fullText
    }

    private fun setupActions() {
        binding.btnRunOcrFallback.setOnClickListener {
            if (!isExtracting) runStructuredExtraction(forceOcr = true)
        }
        binding.btnForceMlKitOcr.setOnClickListener {
            if (!isExtracting) runStructuredExtraction(forceOcr = true)
        }
        binding.btnExtractTextCopy.setOnClickListener {
            if (extractedTextContent.isEmpty()) {
                Toast.makeText(activity, "No text to copy", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Extracted Document Text", extractedTextContent))
            Toast.makeText(activity, "Copied ${extractedTextContent.length} characters", Toast.LENGTH_SHORT).show()
        }
        binding.btnExtractTextSaveTxt.setOnClickListener {
            if (extractedTextContent.isEmpty()) {
                Toast.makeText(activity, "No text to save", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            isSaved = true
            val base = exportStem()
            onSaveTextRequest(extractedTextContent.toByteArray(StandardCharsets.UTF_8), "${base}_extracted.txt")
        }
        binding.btnExtractTextSaveDocx.setOnClickListener { exportStructuredFile(isExcel = false) }
        binding.btnExtractTextSaveXlsx.setOnClickListener { exportStructuredFile(isExcel = true) }
        binding.btnExtractTextSaveSearchablePdf.setOnClickListener { exportSearchablePdf() }
    }

    private fun exportStructuredFile(isExcel: Boolean) {
        val doc = extractedDocument
        if (doc == null) {
            Toast.makeText(activity, "Run extraction first", Toast.LENGTH_SHORT).show()
            return
        }
        if (isExtracting) return
        val diskSave = onSaveFileFromDiskRequest
        if (diskSave == null) {
            Toast.makeText(activity, "File export handler unavailable", Toast.LENGTH_SHORT).show()
            return
        }
        val ext = if (isExcel) "xlsx" else "docx"
        val mime = if (isExcel) {
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        } else {
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        }
        val fileName = "${exportStem()}.$ext"
        val owner = ++generation
        isExtracting = true
        binding.containerExtractTextLoading.visibility = View.VISIBLE
        binding.tvExtractTextLoadingStatus.text = "Generating $fileName..."

        extractionJob = scope.launch(Dispatchers.IO) {
            var temp: File? = null
            var handedOff = false
            try {
                val outDir = File(activity.cacheDir, "doc_exports").apply { if (!exists()) mkdirs() }
                temp = File.createTempFile("vf_export_", ".$ext", outDir)
                FileOutputStream(temp).use { fos ->
                    if (isExcel) StructuredXlsxExporter.write(doc, fos) else StructuredDocxExporter.write(doc, fos)
                }
                val fileToSave = temp
                withContext(Dispatchers.Main) {
                    if (owner != generation) {
                        fileToSave.delete()
                        return@withContext
                    }
                    isExtracting = false
                    binding.containerExtractTextLoading.visibility = View.GONE
                    isSaved = true
                    handedOff = true
                    diskSave(fileToSave, fileName, mime)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    if (owner != generation) return@withContext
                    isExtracting = false
                    binding.containerExtractTextLoading.visibility = View.GONE
                    Toast.makeText(activity, "Export failed: ${e.message}", Toast.LENGTH_LONG).show()
                }
            } finally {
                if (!handedOff) temp?.delete()
            }
        }
    }

    private fun exportSearchablePdf() {
        val uris = activeSourceUris
        if (uris.isEmpty() || isExtracting) return
        val diskSave = onSaveFileFromDiskRequest
        if (diskSave == null) {
            Toast.makeText(activity, "File export handler unavailable", Toast.LENGTH_SHORT).show()
            return
        }
        val (validRange, pageRange) = validatePageRangeOrToast()
        if (!validRange) return

        val isImages = activeSourceIsImages
        val fileName = "${exportStem()}_searchable.pdf"
        val language = selectedLanguage
        val backend = selectedBackend
        val owner = ++generation
        isExtracting = true
        binding.containerExtractTextLoading.visibility = View.VISIBLE
        binding.tvExtractTextLoadingStatus.text = "Building searchable PDF with table bookmarks..."

        extractionJob = scope.launch(Dispatchers.IO) {
            val processor = PdfOcrProcessor(activity, language, requestedBackend = backend)
            var temp: File? = null
            var handedOff = false
            try {
                val outDir = File(activity.cacheDir, "doc_exports").apply { if (!exists()) mkdirs() }
                temp = File.createTempFile("vf_searchable_", ".pdf", outDir)
                val progress: (Int, String) -> Unit = { pct, msg ->
                    scope.launch(Dispatchers.Main) {
                        if (owner == generation && isExtracting) {
                            binding.tvExtractTextLoadingStatus.text = "$msg ($pct%)"
                        }
                    }
                }
                val result = if (isImages) {
                    processor.imagesToSearchablePdfFile(
                        imageUris = uris,
                        outputFile = temp,
                        includeTableOutlines = true,
                        autoRotate = true,
                        autoDeskew = true,
                        progressCallback = progress,
                    )
                } else {
                    processor.makeSearchableWithTablesToFile(
                        inputUri = uris.first(),
                        outputFile = temp,
                        pageRange = pageRange,
                        includeTableOutlines = true,
                        autoRotate = true,
                        progressCallback = progress,
                    )
                }
                val fileToSave = temp
                withContext(Dispatchers.Main) {
                    if (owner != generation) {
                        fileToSave.delete()
                        return@withContext
                    }
                    isExtracting = false
                    binding.containerExtractTextLoading.visibility = View.GONE
                    if (!result.success) {
                        Toast.makeText(
                            activity,
                            "Searchable PDF failed: ${result.errorMessage}",
                            Toast.LENGTH_LONG,
                        ).show()
                        return@withContext
                    }
                    isSaved = true
                    handedOff = true
                    diskSave(fileToSave, fileName, "application/pdf")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    if (owner != generation) return@withContext
                    isExtracting = false
                    binding.containerExtractTextLoading.visibility = View.GONE
                    Toast.makeText(activity, "Searchable PDF error: ${e.message}", Toast.LENGTH_LONG).show()
                }
            } finally {
                processor.close()
                if (!handedOff) temp?.delete()
            }
        }
    }

    private fun exportStem(): String =
        activeSourceName.substringBeforeLast('.', activeSourceName)
            .replace(Regex("[^A-Za-z0-9._-]+"), "_")
            .trim('_')
            .ifEmpty { "document" }

    private fun queryDocumentName(uri: Uri): String {
        var name = if (activeSourceIsImages) "image.jpg" else "document.pdf"
        try {
            activity.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIndex != -1 && cursor.moveToFirst()) {
                    name = cursor.getString(nameIndex) ?: name
                }
            }
        } catch (_: Exception) {}
        return name
    }
}
