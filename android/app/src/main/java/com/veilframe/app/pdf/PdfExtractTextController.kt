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
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.veilframe.app.R
import com.veilframe.app.databinding.LayoutPdfExtractTextBinding
import com.veilframe.app.navigation.ToolWorkStateContract
import com.veilframe.app.ocr.HybridPdfAssessor
import com.veilframe.app.ocr.OcrBackendCoordinator
import com.veilframe.app.ocr.OcrBackendKind
import com.veilframe.app.ocr.OcrRegionStatus
import com.veilframe.app.ocr.OcrWarningCode
import com.veilframe.app.ocr.OcriaEndToEndPipeline
import com.veilframe.app.ocr.PdfPageContentMode
import com.veilframe.app.ocr.packs.OcrFeatureKind
import com.veilframe.app.ocr.packs.OcrPackId
import com.veilframe.app.ocr.packs.OcrPendingOperation
import com.veilframe.app.ocr.packs.OcrSessionRequirementAggregator
import com.veilframe.app.ocr.packs.OpenCvDocumentStructureDetector
import com.veilframe.app.ocr.packs.StructureBox
import com.veilframe.app.ocr.ui.OcrPackRequiredDialog
import java.util.UUID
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
    private var packDialog: AlertDialog? = null
    private var sessionAggregator = OcrSessionRequirementAggregator()
    private var currentOperationId: String = UUID.randomUUID().toString()

    private val textExtractor by lazy { TextExtractor() }

    override fun hasPickedMedia(): Boolean = activeSourceUris.isNotEmpty()
    override fun hasUnsavedWork(): Boolean = (extractedTextContent.isNotEmpty() || extractedDocument != null) && !isSaved
    override val isProcessing: Boolean get() = isExtracting

    override fun discardAndReleaseAllResources() {
        generation++
        scriptDialog?.dismiss(); scriptDialog = null
        sourceChooserDialog?.dismiss(); sourceChooserDialog = null
        packDialog?.dismiss(); packDialog = null
        sessionAggregator = OcrSessionRequirementAggregator()
        currentOperationId = UUID.randomUUID().toString()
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
        packDialog?.dismiss(); packDialog = null
        sessionAggregator = OcrSessionRequirementAggregator()
        currentOperationId = UUID.randomUUID().toString()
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
            val probeProcessor = PdfOcrProcessor(activity, selectedLanguage, requestedBackend = selectedBackend)
            val probeRes = try {
                probeProcessor.probeAllPdfPageModes(uri)
            } finally {
                probeProcessor.close()
            }
            withContext(Dispatchers.Main) {
                if (owner != generation || activeSourceUris.firstOrNull() != uri) return@withContext
                isExtracting = false
                binding.containerExtractTextLoading.visibility = View.GONE

                if (probeRes.isSuccess) {
                    val summary = probeRes.getOrThrow()
                    val info = summary.page1Inspection
                    val text = info.text.trim()
                    val pageCount = summary.pageCount
                    activeTotalPages = pageCount
                    binding.tilExtractPageRange.visibility = if (pageCount > 1) View.VISIBLE else View.GONE
                    binding.tvExtractTextDocMeta.text = "$pageCount page(s) • Ready"

                    val rangeHint = if (pageCount > 1) {
                        " Tip: enter a page range (e.g. 1 or 1-3) above to scan just what you need."
                    } else ""
                    val needsOcrCount = summary.ocrOnlyCount + summary.hybridCount + summary.recoveryCount
                    when {
                        summary.allNativeOnly -> {
                            if (activePreset == DocumentExportPreset.EXCEL || activePreset == DocumentExportPreset.WORD) {
                                runStructuredExtraction(forceOcr = false)
                            } else {
                                val fallbackRes = textExtractor.extractText(activity, uri)
                                val allText = fallbackRes.getOrNull()?.text?.trim().orEmpty().ifEmpty { text }
                                val nativePages = listOf(StructuredDocumentLayout.buildNativePage(1, allText))
                                val doc = StructuredDocument(
                                    sourceTitle = activeSourceName,
                                    pages = nativePages,
                                    sourceIsImages = false,
                                    residualPiiGuaranteedAbsent = false,
                                )
                                extractedDocument = doc
                                extractedTextContent = allText
                                displayResults(doc)
                            }
                        }
                        summary.ocrOnlyCount == pageCount -> {
                            extractedTextContent = ""
                            extractedDocument = null
                            showActionBanner(
                                title = "Scanned PDF Detected",
                                body = "No embedded text stream found across $pageCount page(s). Run on-device OCR with auto-orientation and table grid detection to export TXT, Word (.docx), Excel (.xlsx), or Searchable PDF.$rangeHint",
                                buttonLabel = activePreset.defaultActionLabel,
                            )
                        }
                        else -> {
                            extractedTextContent = ""
                            extractedDocument = null
                            showActionBanner(
                                title = "Hybrid / Mixed PDF Detected",
                                body = "$needsOcrCount of $pageCount page(s) require OCR or hybrid merging (${summary.nativeOnlyCount} digital, ${summary.hybridCount} hybrid, ${summary.ocrOnlyCount} scanned, ${summary.recoveryCount} recovery). Run extraction to merge digital text with OCR without losing scanned content.$rangeHint",
                                buttonLabel = activePreset.defaultActionLabel,
                            )
                        }
                    }
                } else {
                    Toast.makeText(
                        activity,
                        "Failed to read PDF: ${probeRes.exceptionOrNull()?.message}",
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
                "OCRia-nano v1.5.2 ($extras — local eval pack)",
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

    private fun activeFeatureKind(): OcrFeatureKind = when (activePreset) {
        DocumentExportPreset.EXCEL -> OcrFeatureKind.PDF_TO_EXCEL
        DocumentExportPreset.WORD -> OcrFeatureKind.PDF_TO_WORD
        DocumentExportPreset.SEARCHABLE_PDF -> OcrFeatureKind.SEARCHABLE_PDF
        DocumentExportPreset.TEXT_AND_OCR -> if (activeSourceIsImages) OcrFeatureKind.IMAGE_TO_TEXT else OcrFeatureKind.PLAIN_OCR
    }

    private fun runStructuredExtraction(
        forceOcr: Boolean,
        baseDocument: StructuredDocument? = null,
        overridePages: IntRange? = null,
        overridePageIndices: List<Int>? = null,
        pendingOpIdToClear: String? = null,
    ) {
        val uris = activeSourceUris
        if (uris.isEmpty()) return
        val (validRange, parsedRange) = if (overridePages != null || overridePageIndices != null) {
            true to overridePages
        } else {
            validatePageRangeOrToast()
        }
        if (!validRange) return
        val pageRange = parsedRange

        val owner = ++generation
        val isImages = activeSourceIsImages
        val title = activeSourceName
        val language = selectedLanguage
        val backend = selectedBackend
        extractionJob?.cancel()
        if (baseDocument == null) {
            extractedDocument = null
            extractedTextContent = ""
        }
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
            val processor = PdfOcrProcessor(activity, language, requestedBackend = backend, featureKind = activeFeatureKind())
            try {
                val result = processor.extractStructuredDocument(
                    sourceUris = uris,
                    sourceIsImages = isImages,
                    sourceTitle = title,
                    pageRange = pageRange,
                    pageIndices = overridePageIndices,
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
                    val freshDoc = result.getOrNull()
                    if (result.isFailure || freshDoc == null) {
                        val msg = result.exceptionOrNull()?.message ?: "Extraction failed"
                        showActionBanner(
                            title = "Extraction Failed",
                            body = msg,
                            buttonLabel = "Retry Scan",
                        )
                        return@withContext
                    }
                    if (pendingOpIdToClear != null) {
                        OcrBackendCoordinator.pendingOperationStore(activity).clear(pendingOpIdToClear)
                    }
                    // Merge freshly re-run pages into baseDocument so completed pages aren't discarded on resume.
                    val doc = if (baseDocument != null) {
                        val byPage = LinkedHashMap<Int, com.veilframe.app.pdf.operations.StructuredPage>()
                        for (p in baseDocument.pages) byPage[p.pageNumber] = p
                        for (p in freshDoc.pages) byPage[p.pageNumber] = p
                        baseDocument.copy(
                            pages = byPage.values.sortedBy { it.pageNumber },
                            warnings = freshDoc.warnings,
                            structuredWarnings = freshDoc.structuredWarnings,
                        )
                    } else {
                        freshDoc
                    }
                    extractedDocument = doc
                    extractedTextContent = doc.fullText

                    // Detect -> Prompt -> Download -> Refresh -> Resume orchestration for OCRia modular packs.
                    if (backend == OcrBackendKind.OCRIA_OPENCV51 && maybePromptForMissingPacks(doc, forceOcr, pageRange)) {
                        return@withContext
                    }

                    if (doc.fullText.isBlank() && doc.allTables.isEmpty()) {
                        val summary = HybridPdfAssessor.formatActionableSummary(doc.allStructuredWarnings, doc.pages.size)
                        showActionBanner(
                            title = "No Readable Text Detected",
                            body = summary.ifEmpty { "Pages may be blank, blurred, or contain unreadable handwriting. Try changing the OCR script or scanning a clearer page." },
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

    /**
     * Checks aggregated router evidence + structured missing-pack warnings and shows ONE combined
     * [OcrPackRequiredDialog] per session when validated optional packs are missing.
     */
    private fun maybePromptForMissingPacks(
        doc: StructuredDocument,
        forceOcr: Boolean,
        pageRange: IntRange?,
    ): Boolean {
        val repo = OcrBackendCoordinator.packRepository(activity)
        sessionAggregator.reconcileWithRepository(repo)
        val allObs = doc.pages.flatMap { it.routerObservations }
        val feature = activeFeatureKind()
        val advisory = if (feature.benefitsFromDocIntelligenceHeuristics) {
            doc.pages.firstOrNull { it.regions.isNotEmpty() && it.widthPx > 0 && it.heightPx > 0 }?.let { sample ->
                val boxes = sample.regions.map {
                    StructureBox(it.bboxPx.left, it.bboxPx.top, it.bboxPx.right, it.bboxPx.bottom)
                }
                OpenCvDocumentStructureDetector.analyzeStructureBoxes(
                    horizontalRuleCount = sample.horizontalRuleCount,
                    verticalRuleCount = sample.verticalRuleCount,
                    lineBoxes = boxes,
                    pageWidth = sample.widthPx.toFloat(),
                    pageHeight = sample.heightPx.toFloat(),
                )
            }
        } else {
            null
        }
        val req = OcrBackendCoordinator.resolveFeatureCapabilities(
            context = activity,
            feature = feature,
            routerObservations = allObs,
            structureAssessment = advisory,
        )
        sessionAggregator.record(req)
        val definiteMissing = doc.allStructuredWarnings
            .filter { it.code == OcrWarningCode.MISSING_LANGUAGE_PACK && it.requiredPackId != null }
            .mapNotNull { it.requiredPackId }
            .toSet()
        if (definiteMissing.isNotEmpty()) {
            val reasons = doc.allStructuredWarnings
                .filter { it.code == OcrWarningCode.MISSING_LANGUAGE_PACK && it.requiredPackId != null }
                .associate { it.requiredPackId!! to it.message }
            sessionAggregator.recordMissingPacks(definiteMissing, reasons)
        }
        sessionAggregator.reconcileWithRepository(repo)
        if (!sessionAggregator.shouldPromptNow()) return false

        val combined = sessionAggregator.buildCombinedPrompt(feature)
        val affectedPages = doc.pages
            .filter { p -> p.regions.any { it.status == OcrRegionStatus.MISSING_PACK } }
            .map { it.pageNumber - 1 }
            .distinct()
            .sorted()
        val completedPages = doc.pages.count { p -> p.regions.none { it.status == OcrRegionStatus.MISSING_PACK } }
        val opId = currentOperationId
        val pending = OcrPendingOperation(
            operationId = opId,
            toolKind = feature.name,
            documentUri = activeSourceUris.firstOrNull()?.toString().orEmpty(),
            pageRangeStart = pageRange?.first ?: 0,
            pageRangeEnd = pageRange?.last ?: (activeTotalPages - 1).coerceAtLeast(0),
            completedPageCount = completedPages,
            progressPercent = if (doc.pages.isEmpty()) 0 else (completedPages * 100) / doc.pages.size,
            requestedPackIds = combined.missingPacks,
            resumeAfterInstall = true,
            sourceUris = activeSourceUris.map { it.toString() },
            affectedPageNumbers = affectedPages.map { it + 1 },
        )

        packDialog?.dismiss()
        packDialog = OcrPackRequiredDialog(
            activity = activity,
            scope = activity.lifecycleScope,
            downloadManager = OcrBackendCoordinator.packDownloadManager(activity),
            pendingStore = OcrBackendCoordinator.pendingOperationStore(activity),
            requirement = combined,
            pendingOperation = pending,
            onDownloadAndResume = { installed, declined ->
                if (opId != currentOperationId) return@OcrPackRequiredDialog
                sessionAggregator.markInstalled(installed)
                sessionAggregator.markDeclined(declined)
                updateEngineButtonLabel()
                val needsFullDocIntel = OcrPackId.DOC_INTELLIGENCE in installed
                val resumeIndices = if (!needsFullDocIntel && affectedPages.isNotEmpty()) {
                    affectedPages
                } else {
                    null
                }
                val baseForMerge = if (resumeIndices != null) doc else null
                runStructuredExtraction(
                    forceOcr = forceOcr,
                    baseDocument = baseForMerge,
                    overridePages = if (resumeIndices == null) pageRange else null,
                    overridePageIndices = resumeIndices,
                    pendingOpIdToClear = opId,
                )
            },
            onContinueWithAvailable = { declined ->
                sessionAggregator.markDeclined(declined)
                displayResults(doc)
            },
            onCancel = {
                displayResults(doc)
            },
        ).show()
        return true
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

        val structuredSummary = HybridPdfAssessor.formatActionableSummary(
            doc.allStructuredWarnings,
            doc.pages.size,
        )
        val fallbackWarnings = if (structuredSummary.isEmpty()) {
            doc.warnings + doc.pages.flatMap { p -> p.warnings.map { "P${p.pageNumber}: $it" } }
        } else {
            emptyList()
        }
        val finalWarningsText = structuredSummary.ifEmpty { fallbackWarnings.joinToString(" • ") }
        if (finalWarningsText.isNotEmpty()) {
            binding.tvExtractTextWarnings.text = finalWarningsText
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
            if (!isExtracting) runStructuredExtraction(forceOcr = false)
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
