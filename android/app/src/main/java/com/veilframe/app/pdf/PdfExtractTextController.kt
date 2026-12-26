package com.veilframe.app.pdf

import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.core.graphics.createBitmap
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.lifecycleScope
import com.veilframe.app.ui.compose.components.VfDialogOption
import com.veilframe.app.ui.compose.components.showVfChoiceDialog
import com.veilframe.app.navigation.ToolWorkStateContract
import com.veilframe.app.ocr.HybridPdfAssessor
import com.veilframe.app.ocr.OcrBackendCoordinator
import com.veilframe.app.ocr.OcrBackendKind
import com.veilframe.app.ocr.OcrRegionStatus
import com.veilframe.app.ocr.OcrWarningCode
import com.veilframe.app.ocr.OcriaEndToEndPipeline
import com.veilframe.app.ocr.packs.OcrFeatureKind
import com.veilframe.app.ocr.packs.OcrPackId
import com.veilframe.app.ocr.packs.OcrPendingOperation
import com.veilframe.app.ocr.packs.OcrSessionRequirementAggregator
import com.veilframe.app.ocr.packs.OpenCvDocumentStructureDetector
import com.veilframe.app.ocr.packs.StructureBox
import com.veilframe.app.ocr.ui.OcrPackRequiredDialog
import com.veilframe.app.pdf.operations.DocumentExportPreset
import com.veilframe.app.pdf.operations.OcrLanguage
import com.veilframe.app.pdf.operations.PdfOcrProcessor
import com.veilframe.app.pdf.operations.StructuredDocument
import com.veilframe.app.pdf.operations.StructuredDocumentLayout
import com.veilframe.app.pdf.operations.StructuredDocxExporter
import com.veilframe.app.pdf.operations.StructuredXlsxExporter
import com.veilframe.app.pdf.operations.TextExtractor
import com.veilframe.app.ui.compose.pdf.PdfExtractTextComposeScreen
import com.veilframe.app.ui.compose.pdf.PdfExtractTextUiState
import com.veilframe.app.ui.compose.theme.VeilFrameExpressiveTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * Unified OCR & document conversion controller with Compose M3 Expressive UI:
 * - PDF / Image(s) -> TXT, Word (.docx), Excel (.xlsx), Searchable PDF (.pdf)
 * Preserves native text preference, auto-rotation, and OCRia modular pack download/resume.
 */
class PdfExtractTextController(
    private val activity: AppCompatActivity,
    private val composeView: ComposeView,
    private val scope: CoroutineScope,
    private val onPickPdfRequest: () -> Unit,
    private val onPickImagesRequest: () -> Unit = onPickPdfRequest,
    private val onSaveTextRequest: (ByteArray, String) -> Unit,
    private val onSaveFileFromDiskRequest: ((File, String, String) -> Unit)? = null,
    private val onNavigateBack: () -> Unit,
) : ToolWorkStateContract {

    private var uiState by mutableStateOf(PdfExtractTextUiState())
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
    private var previewJob: Job? = null
    private var previewBitmap: Bitmap? = null
    private var isExtracting: Boolean = false
    private var isSaved: Boolean = false
    private var generation = 0L
    private var sourceGeneration = 0L
    private var scriptDialog: Dialog? = null
    private var sourceChooserDialog: Dialog? = null
    private var packDialog: Dialog? = null
    private var sessionAggregator = OcrSessionRequirementAggregator()
    private var currentOperationId: String = UUID.randomUUID().toString()

    private val textExtractor by lazy { TextExtractor() }

    override fun hasPickedMedia(): Boolean = activeSourceUris.isNotEmpty()
    override fun hasUnsavedWork(): Boolean =
        (extractedTextContent.isNotEmpty() || extractedDocument != null) && !isSaved

    override val isProcessing: Boolean get() = isExtracting

    fun onSaveResult(success: Boolean) {
        if (success) {
            isSaved = true
        }
    }

    override fun discardAndReleaseAllResources() {
        generation++
        sourceGeneration++
        scriptDialog?.dismiss(); scriptDialog = null
        sourceChooserDialog?.dismiss(); sourceChooserDialog = null
        packDialog?.dismiss(); packDialog = null
        sessionAggregator = OcrSessionRequirementAggregator()
        currentOperationId = UUID.randomUUID().toString()
        extractionJob?.cancel()
        previewJob?.cancel()
        val oldPreview = previewBitmap
        previewBitmap = null
        activeSourceUris = emptyList()
        activeSourceIsImages = false
        activeSourceName = "document.pdf"
        activeTotalPages = 1
        extractedDocument = null
        extractedTextContent = ""
        isExtracting = false
        isSaved = false
        uiState = PdfExtractTextUiState(
            title = activity.getString(activePreset.titleRes),
            subtitle = activity.getString(activePreset.subtitleRes),
            engineLabel = currentEngineLabel(),
            scriptLabel = selectedLanguage.displayName,
            ocrDpi = uiState.ocrDpi,
            bannerActionLabel = activity.getString(activePreset.defaultActionLabelRes),
        )
        oldPreview?.takeUnless { it.isRecycled }?.recycle()
    }

    fun setPreset(preset: DocumentExportPreset) {
        activePreset = preset
        uiState = uiState.copy(
            title = activity.getString(preset.titleRes),
            subtitle = activity.getString(preset.subtitleRes),
            bannerActionLabel = activity.getString(preset.defaultActionLabelRes),
        )
    }

    fun init() {
        composeView.setContent {
            VeilFrameExpressiveTheme(context = activity) {
                PdfExtractTextComposeScreen(
                    state = uiState,
                    onBack = onNavigateBack,
                    onReset = ::discardAndReleaseAllResources,
                    onPickPdf = { if (!isExtracting) onPickPdfRequest() },
                    onPickImages = { if (!isExtracting) onPickImagesRequest() },
                    onChangeSource = ::promptSourceChooser,
                    onChooseEngine = ::chooseOcrEngine,
                    onChooseScript = ::chooseOcrScript,
                    onOcrDpiChange = { dpi -> uiState = uiState.copy(ocrDpi = dpi) },
                    onPrevPreviewPage = {
                        if (uiState.previewPageIndex > 0) loadSourcePreview(uiState.previewPageIndex - 1)
                    },
                    onNextPreviewPage = {
                        if (uiState.previewPageIndex < uiState.previewPageCount - 1) loadSourcePreview(uiState.previewPageIndex + 1)
                    },
                    onPageRangeChange = { uiState = uiState.copy(pageRangeText = it) },
                    onRunPrimaryOcr = { if (!isExtracting) runStructuredExtraction(forceOcr = false) },
                    onForceOcr = { if (!isExtracting) runStructuredExtraction(forceOcr = true) },
                    onCopyText = ::copyExtractedText,
                    onSaveTxt = ::saveExtractedTxt,
                    onSaveDocx = { exportStructuredFile(isExcel = false) },
                    onSaveXlsx = { exportStructuredFile(isExcel = true) },
                    onSaveSearchablePdf = ::exportSearchablePdf,
                )
            }
        }
        setPreset(activePreset)
        uiState = uiState.copy(
            engineLabel = currentEngineLabel(),
            scriptLabel = selectedLanguage.displayName,
        )
    }

    private fun promptSourceChooser() {
        if (isExtracting) return
        sourceChooserDialog?.dismiss()
        val dialog = showVfChoiceDialog(
            activity = activity,
            title = "Choose source",
            options = listOf(
                VfDialogOption(
                    title = "PDF document",
                    onClick = onPickPdfRequest,
                ),
                VfDialogOption(
                    title = "Image(s) (JPG, PNG, WebP)",
                    onClick = onPickImagesRequest,
                ),
            ),
        )
        sourceChooserDialog = dialog
        dialog?.setOnDismissListener { if (sourceChooserDialog === dialog) sourceChooserDialog = null }
    }

    fun handlePdfSelected(uri: Uri) = handleSourcesSelected(listOf(uri), isImages = false)

    fun handleImagesSelected(uris: List<Uri>) {
        if (uris.isNotEmpty()) handleSourcesSelected(uris, isImages = true)
    }

    private fun handleSourcesSelected(uris: List<Uri>, isImages: Boolean) {
        if (uris.isEmpty()) return
        sourceGeneration++
        scriptDialog?.dismiss(); scriptDialog = null
        packDialog?.dismiss(); packDialog = null
        sessionAggregator = OcrSessionRequirementAggregator()
        currentOperationId = UUID.randomUUID().toString()
        activeSourceUris = uris
        activeSourceIsImages = isImages
        extractedDocument = null
        extractedTextContent = ""
        isSaved = false

        val firstName = queryDocumentName(uris.first())
        activeSourceName = if (isImages && uris.size > 1) {
            "${firstName.substringBeforeLast('.')}_${uris.size}_images"
        } else {
            firstName
        }
        val displayName = if (isImages && uris.size > 1) "${uris.size} images selected ($firstName…)" else firstName

        val oldPreview = previewBitmap
        previewBitmap = null
        uiState = uiState.copy(
            hasSource = true,
            sourceIsImages = isImages,
            sourceDisplayName = displayName,
            sourceMeta = if (isImages) "${uris.size} image(s) • Ready for OCR & table extraction" else "Reading document metadata…",
            previewBitmap = null,
            previewPageIndex = 0,
            previewPageCount = if (isImages) uris.size else 0,
            isLoadingPreview = true,
            showPageRange = false,
            pageRangeText = "",
            hasResults = false,
            extractedText = "",
            tablePreview = "",
            warningsText = "",
            bannerTitle = null,
        )
        oldPreview?.takeUnless { it.isRecycled }?.recycle()
        loadSourcePreview(0)

        if (isImages) {
            activeTotalPages = uris.size
            showActionBanner(
                title = "Ready to Scan Image(s)",
                body = "Auto-orients sideways photos, detects ruled & aligned tables, and exports TXT, Word (.docx), Excel (.xlsx), or Searchable PDF.",
                buttonLabel = activity.getString(activePreset.defaultActionLabelRes),
            )
            if (activePreset != DocumentExportPreset.TEXT_AND_OCR) {
                runStructuredExtraction(forceOcr = true)
            }
        } else {
            runInitialPdfProbe(uris.first())
        }
    }

    private fun runInitialPdfProbe(uri: Uri) {
        val owner = ++generation
        extractionJob?.cancel()
        isExtracting = true
        uiState = uiState.copy(
            isLoading = true,
            loadingStatus = "Checking embedded text streams…",
            bannerTitle = null,
            hasResults = false,
        )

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
                uiState = uiState.copy(isLoading = false)

                if (probeRes.isSuccess) {
                    val summary = probeRes.getOrThrow()
                    val text = summary.page1Inspection.text.trim()
                    val pageCount = summary.pageCount
                    activeTotalPages = pageCount
                    uiState = uiState.copy(
                        showPageRange = pageCount > 1,
                        sourceMeta = "$pageCount page(s) • Ready",
                    )

                    val rangeHint =
                        if (pageCount > 1) " Tip: enter a page range (e.g. 1 or 1-3) above to scan just what you need." else ""
                    val needsOcrCount = summary.ocrOnlyCount + summary.hybridCount + summary.recoveryCount
                    when {
                        summary.allNativeOnly -> {
                            if (activePreset == DocumentExportPreset.EXCEL || activePreset == DocumentExportPreset.WORD) {
                                runStructuredExtraction(forceOcr = false)
                            } else {
                                val extracted = textExtractor.extractText(activity, uri).getOrNull()
                                val allText = extracted?.text?.trim().orEmpty().ifEmpty { text }
                                val pages = if (extracted != null && extracted.pageTexts.isNotEmpty()) {
                                    extracted.pageTexts.mapIndexed { idx, pText ->
                                        StructuredDocumentLayout.buildNativePage(idx + 1, pText)
                                    }
                                } else {
                                    listOf(StructuredDocumentLayout.buildNativePage(1, allText))
                                }
                                val doc = StructuredDocument(
                                    sourceTitle = activeSourceName,
                                    pages = pages,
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
                                body = "No embedded text stream found across $pageCount page(s). Run on-device OCR to export TXT, Word (.docx), Excel (.xlsx), or Searchable PDF.$rangeHint",
                                buttonLabel = activity.getString(activePreset.defaultActionLabelRes),
                            )
                        }

                        else -> {
                            extractedTextContent = ""
                            extractedDocument = null
                            showActionBanner(
                                title = "Hybrid / Mixed PDF Detected",
                                body = "$needsOcrCount of $pageCount page(s) require OCR or hybrid merging (${summary.nativeOnlyCount} digital, ${summary.hybridCount} hybrid, ${summary.ocrOnlyCount} scanned, ${summary.recoveryCount} recovery).$rangeHint",
                                buttonLabel = activity.getString(activePreset.defaultActionLabelRes),
                            )
                        }
                    }
                } else {
                    Toast.makeText(
                        activity,
                        "Failed to read PDF: ${probeRes.exceptionOrNull()?.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun showActionBanner(title: String, body: String, buttonLabel: String) {
        uiState = uiState.copy(
            bannerTitle = title,
            bannerBody = body,
            bannerActionLabel = buttonLabel,
            hasResults = false,
        )
    }

    private fun currentEngineLabel(): String = when (selectedBackend) {
        OcrBackendKind.ML_KIT_ACTIVE -> "Google ML Kit"
        OcrBackendKind.OCRIA_OPENCV51 -> "OCRia-nano v1.5.2"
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
            arrayOf("Google ML Kit (Default — printed text)", "OCRia-nano v1.5.2 ($extras — local eval pack)")
        } else {
            arrayOf("Google ML Kit (Default — OCRia local pack not installed)")
        }
        val currentIdx = if (selectedBackend == OcrBackendKind.OCRIA_OPENCV51 && ocriaAvail != null) 1 else 0
        scriptDialog?.dismiss()
        val dialog = showVfChoiceDialog(
            activity = activity,
            title = "Choose OCR engine",
            selectedIndex = currentIdx,
            options = items.mapIndexed { index, label ->
                VfDialogOption(
                    title = label,
                    onClick = {
                        selectedBackend =
                            if (index == 1 && ocriaAvail != null) OcrBackendKind.OCRIA_OPENCV51 else OcrBackendKind.ML_KIT_ACTIVE
                        uiState = uiState.copy(engineLabel = currentEngineLabel())
                    },
                )
            },
        )
        scriptDialog = dialog
        dialog?.setOnDismissListener { if (scriptDialog === dialog) scriptDialog = null }
    }

    private fun chooseOcrScript() {
        if (isExtracting) return
        val scripts = OcrLanguage.entries
        val currentIdx = scripts.indexOf(selectedLanguage).coerceAtLeast(0)
        scriptDialog?.dismiss()
        val dialog = showVfChoiceDialog(
            activity = activity,
            title = "Choose OCR script",
            selectedIndex = currentIdx,
            options = scripts.map { lang ->
                VfDialogOption(
                    title = lang.displayName,
                    onClick = {
                        selectedLanguage = lang
                        uiState = uiState.copy(scriptLabel = selectedLanguage.displayName)
                    },
                )
            },
        )
        scriptDialog = dialog
        dialog?.setOnDismissListener { if (scriptDialog === dialog) scriptDialog = null }
    }

    private fun validatePageRangeOrToast(): Pair<Boolean, IntRange?> {
        if (activeSourceIsImages) return true to null
        val raw = uiState.pageRangeText
        if (raw.isBlank()) return true to null
        val parsed = StructuredDocumentLayout.parsePageRange(raw, activeTotalPages)
        if (parsed.isFailure) {
            Toast.makeText(activity, parsed.exceptionOrNull()?.message ?: "Invalid page range", Toast.LENGTH_LONG)
                .show()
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
        val (validRange, parsedRange) = if (overridePages != null || overridePageIndices != null) true to overridePages else validatePageRangeOrToast()
        if (!validRange) return
        val owner = ++generation
        val isImages = activeSourceIsImages
        val title = activeSourceName
        val language = selectedLanguage
        val backend = selectedBackend
        val ocrDpi = uiState.ocrDpi?.toFloat()
        extractionJob?.cancel()
        if (baseDocument == null) {
            extractedDocument = null
            extractedTextContent = ""
        }
        isSaved = false
        isExtracting = true
        uiState = uiState.copy(
            bannerTitle = null,
            hasResults = false,
            isLoading = true,
            progressPercent = 0,
            loadingStatus = if (backend == OcrBackendKind.OCRIA_OPENCV51) "Preparing OCRia-nano v1.5.2 native engine…" else "Preparing ${language.displayName} OCR & table detector…",
        )

        extractionJob = scope.launch(Dispatchers.IO) {
            val processor = PdfOcrProcessor(
                activity,
                language,
                requestedBackend = backend,
                featureKind = activeFeatureKind(),
                requestedOcrDpi = ocrDpi
            )
            try {
                val result = processor.extractStructuredDocument(
                    sourceUris = uris,
                    sourceIsImages = isImages,
                    sourceTitle = title,
                    pageRange = parsedRange,
                    pageIndices = overridePageIndices,
                    preferNativePdfText = !forceOcr && !isImages,
                    autoRotate = true,
                    autoDeskew = true,
                ) { pct, msg ->
                    scope.launch(Dispatchers.Main) {
                        if (owner == generation && isExtracting) {
                            uiState = uiState.copy(
                                loadingStatus = "$msg ($pct%)",
                                progressPercent = pct.coerceIn(0, 100),
                            )
                        }
                    }
                }
                withContext(Dispatchers.Main) {
                    if (owner != generation) return@withContext
                    isExtracting = false
                    uiState = uiState.copy(isLoading = false)
                    val freshDoc = result.getOrNull()
                    if (result.isFailure || freshDoc == null) {
                        showActionBanner(
                            "Extraction Failed",
                            result.exceptionOrNull()?.message ?: "Extraction failed",
                            "Retry Scan"
                        )
                        return@withContext
                    }
                    if (pendingOpIdToClear != null) {
                        OcrBackendCoordinator.pendingOperationStore(activity).clear(pendingOpIdToClear)
                    }
                    val doc = if (baseDocument != null) {
                        val byPage = LinkedHashMap<Int, com.veilframe.app.pdf.operations.StructuredPage>()
                        for (p in baseDocument.pages) byPage[p.pageNumber] = p
                        for (p in freshDoc.pages) byPage[p.pageNumber] = p
                        baseDocument.copy(
                            pages = byPage.values.sortedBy { it.pageNumber },
                            warnings = freshDoc.warnings,
                            structuredWarnings = freshDoc.structuredWarnings,
                        )
                    } else freshDoc
                    extractedDocument = doc
                    extractedTextContent = doc.fullText

                    if (backend == OcrBackendKind.OCRIA_OPENCV51 && maybePromptForMissingPacks(
                            doc,
                            forceOcr,
                            parsedRange
                        )
                    ) {
                        return@withContext
                    }
                    if (doc.fullText.isBlank() && doc.allTables.isEmpty()) {
                        val summary =
                            HybridPdfAssessor.formatActionableSummary(doc.allStructuredWarnings, doc.pages.size)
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
                    uiState = uiState.copy(isLoading = false)
                    showActionBanner("OCR Error", e.message ?: "Unexpected failure", "Retry Scan")
                }
            } finally {
                processor.close()
            }
        }
    }

    private fun maybePromptForMissingPacks(doc: StructuredDocument, forceOcr: Boolean, pageRange: IntRange?): Boolean {
        val repo = OcrBackendCoordinator.packRepository(activity)
        sessionAggregator.reconcileWithRepository(repo)
        val allObs = doc.pages.flatMap { it.routerObservations }
        val feature = activeFeatureKind()
        val advisory = if (feature.benefitsFromDocIntelligenceHeuristics) {
            doc.pages.firstOrNull { it.regions.isNotEmpty() && it.widthPx > 0 && it.heightPx > 0 }?.let { sample ->
                val boxes = sample.regions.map {
                    StructureBox(
                        it.bboxPx.left,
                        it.bboxPx.top,
                        it.bboxPx.right,
                        it.bboxPx.bottom
                    )
                }
                OpenCvDocumentStructureDetector.analyzeStructureBoxes(
                    horizontalRuleCount = sample.horizontalRuleCount,
                    verticalRuleCount = sample.verticalRuleCount,
                    lineBoxes = boxes,
                    pageWidth = sample.widthPx.toFloat(),
                    pageHeight = sample.heightPx.toFloat(),
                )
            }
        } else null
        val req = OcrBackendCoordinator.resolveFeatureCapabilities(activity, feature, allObs, advisory)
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
        val affectedPages = doc.pages.filter { p -> p.regions.any { it.status == OcrRegionStatus.MISSING_PACK } }
            .map { it.pageNumber - 1 }.distinct().sorted()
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
                uiState = uiState.copy(engineLabel = currentEngineLabel())
                val needsFullDocIntel = OcrPackId.DOC_INTELLIGENCE in installed
                val resumeIndices = if (!needsFullDocIntel && affectedPages.isNotEmpty()) affectedPages else null
                runStructuredExtraction(
                    forceOcr = forceOcr,
                    baseDocument = if (resumeIndices != null) doc else null,
                    overridePages = if (resumeIndices == null) pageRange else null,
                    overridePageIndices = resumeIndices,
                    pendingOpIdToClear = opId,
                )
            },
            onContinueWithAvailable = { declined ->
                sessionAggregator.markDeclined(declined)
                displayResults(doc)
            },
            onCancel = { displayResults(doc) },
        ).show()
        return true
    }

    private fun displayResults(doc: StructuredDocument) {
        val tableCount = doc.allTables.size
        val rotatedCount = doc.pages.count { it.rotationAppliedDegrees != 0 }
        val stats = buildString {
            append("${doc.pages.size} pg")
            if (tableCount > 0) append(" • $tableCount table${if (tableCount == 1) "" else "s"}")
            append(" • ${doc.wordCount} words")
            if (rotatedCount > 0) append(" • $rotatedCount auto-rotated")
        }
        val structuredSummary = HybridPdfAssessor.formatActionableSummary(doc.allStructuredWarnings, doc.pages.size)
        val fallbackWarnings =
            if (structuredSummary.isEmpty()) doc.warnings + doc.pages.flatMap { p -> p.warnings.map { "P${p.pageNumber}: $it" } } else emptyList()
        uiState = uiState.copy(
            bannerTitle = null,
            hasResults = true,
            statsLine = stats,
            warningsText = structuredSummary.ifEmpty { fallbackWarnings.joinToString(" • ") },
            tableCount = tableCount,
            tablePreview = doc.buildTablePreview(),
            extractedText = doc.fullText,
        )
    }

    private fun copyExtractedText() {
        if (extractedTextContent.isEmpty()) {
            Toast.makeText(activity, "No text to copy", Toast.LENGTH_SHORT).show()
            return
        }
        val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Extracted Document Text", extractedTextContent))
        Toast.makeText(activity, "Copied ${extractedTextContent.length} characters", Toast.LENGTH_SHORT).show()
    }

    private fun saveExtractedTxt() {
        if (extractedTextContent.isEmpty()) {
            Toast.makeText(activity, "No text to save", Toast.LENGTH_SHORT).show()
            return
        }
        onSaveTextRequest(extractedTextContent.toByteArray(StandardCharsets.UTF_8), "${exportStem()}_extracted.txt")
    }

    private fun exportStructuredFile(isExcel: Boolean) {
        val doc = extractedDocument ?: run {
            Toast.makeText(activity, "Run extraction first", Toast.LENGTH_SHORT).show()
            return
        }
        if (isExtracting) return
        val diskSave = onSaveFileFromDiskRequest ?: run {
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
        uiState = uiState.copy(isLoading = true, loadingStatus = "Generating $fileName…")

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
                        fileToSave.delete(); return@withContext
                    }
                    isExtracting = false
                    uiState = uiState.copy(isLoading = false)
                    handedOff = true
                    diskSave(fileToSave, fileName, mime)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    if (owner != generation) return@withContext
                    isExtracting = false
                    uiState = uiState.copy(isLoading = false)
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
        val diskSave = onSaveFileFromDiskRequest ?: run {
            Toast.makeText(activity, "File export handler unavailable", Toast.LENGTH_SHORT).show()
            return
        }
        val (validRange, pageRange) = validatePageRangeOrToast()
        if (!validRange) return
        val isImages = activeSourceIsImages
        val fileName = "${exportStem()}_searchable.pdf"
        val language = selectedLanguage
        val backend = selectedBackend
        val ocrDpi = uiState.ocrDpi?.toFloat()
        val owner = ++generation
        isExtracting = true
        uiState = uiState.copy(
            isLoading = true,
            progressPercent = 0,
            loadingStatus = "Building searchable PDF with table bookmarks…",
        )

        extractionJob = scope.launch(Dispatchers.IO) {
            val processor = PdfOcrProcessor(
                activity,
                language,
                requestedBackend = backend,
                featureKind = activeFeatureKind(),
                requestedOcrDpi = ocrDpi
            )
            var temp: File? = null
            var handedOff = false
            try {
                val outDir = File(activity.cacheDir, "doc_exports").apply { if (!exists()) mkdirs() }
                temp = File.createTempFile("vf_searchable_", ".pdf", outDir)
                val progress: (Int, String) -> Unit = { pct, msg ->
                    scope.launch(Dispatchers.Main) {
                        if (owner == generation && isExtracting) {
                            uiState = uiState.copy(
                                loadingStatus = "$msg ($pct%)",
                                progressPercent = pct.coerceIn(0, 100),
                            )
                        }
                    }
                }
                val result = if (isImages) {
                    processor.imagesToSearchablePdfFile(uris, temp, true, true, true, progress)
                } else {
                    processor.makeSearchableWithTablesToFile(uris.first(), temp, pageRange, true, true, progress)
                }
                val fileToSave = temp
                withContext(Dispatchers.Main) {
                    if (owner != generation) {
                        fileToSave.delete(); return@withContext
                    }
                    isExtracting = false
                    uiState = uiState.copy(isLoading = false)
                    if (!result.success) {
                        Toast.makeText(activity, "Searchable PDF failed: ${result.errorMessage}", Toast.LENGTH_LONG)
                            .show()
                        return@withContext
                    }
                    handedOff = true
                    diskSave(fileToSave, fileName, "application/pdf")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    if (owner != generation) return@withContext
                    isExtracting = false
                    uiState = uiState.copy(isLoading = false)
                    Toast.makeText(activity, "Searchable PDF error: ${e.message}", Toast.LENGTH_LONG).show()
                }
            } finally {
                processor.close()
                if (!handedOff) temp?.delete()
            }
        }
    }

    private fun loadSourcePreview(pageIndex: Int) {
        val uris = activeSourceUris
        if (uris.isEmpty()) return
        val isImages = activeSourceIsImages
        val owner = sourceGeneration
        previewJob?.cancel()
        uiState = uiState.copy(isLoadingPreview = true, previewPageIndex = pageIndex.coerceAtLeast(0))

        previewJob = scope.launch(Dispatchers.IO) {
            val result: Pair<Int, Bitmap>? = try {
                if (isImages) {
                    val safeIdx = pageIndex.coerceIn(0, uris.lastIndex)
                    val bmp = decodeBoundedImagePreview(uris[safeIdx], maxEdgePx = 1024)
                    if (bmp != null) uris.size to bmp else null
                } else {
                    renderPdfPreviewWithPdfium(uris.first(), pageIndex, maxEdgePx = 1024f)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }

            withContext(Dispatchers.Main) {
                if (owner != sourceGeneration || activeSourceUris != uris) {
                    result?.second?.takeUnless { it.isRecycled }?.recycle()
                    return@withContext
                }
                if (result != null) {
                    val (pageCount, bmp) = result
                    val safeIdx = pageIndex.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
                    val old = previewBitmap
                    previewBitmap = bmp
                    uiState = uiState.copy(
                        previewBitmap = bmp,
                        previewPageIndex = safeIdx,
                        previewPageCount = pageCount,
                        isLoadingPreview = false,
                    )
                    if (old !== bmp) old?.takeUnless { it.isRecycled }?.recycle()
                } else {
                    uiState = uiState.copy(isLoadingPreview = false)
                }
            }
        }
    }

    private fun renderPdfPreviewWithPdfium(uri: Uri, pageIndex: Int, maxEdgePx: Float): Pair<Int, Bitmap>? {
        var pfd: ParcelFileDescriptor? = activity.contentResolver.openFileDescriptor(uri, "r") ?: return null
        var renderer: PdfRenderer? = null
        try {
            renderer = PdfRenderer(pfd!!)
            // PdfRenderer owns pfd once constructed.
            pfd = null
            val pageCount = renderer.pageCount
            if (pageCount <= 0) return null
            val safeIdx = pageIndex.coerceIn(0, pageCount - 1)
            renderer.openPage(safeIdx).use { page ->
                val targetDpi = PdfFlattenPreviewSizing.dpi(page.width.toFloat(), page.height.toFloat(), maxEdgePx)
                val scale = (targetDpi / 72f).coerceIn(0.25f, 3f)
                val bmpW = (page.width * scale).toInt().coerceAtLeast(1)
                val bmpH = (page.height * scale).toInt().coerceAtLeast(1)
                val bitmap = createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                return pageCount to bitmap
            }
        } finally {
            try {
                renderer?.close()
            } catch (_: Exception) {
            }
            try {
                pfd?.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun decodeBoundedImagePreview(uri: Uri, maxEdgePx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        activity.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val srcW = bounds.outWidth
        val srcH = bounds.outHeight
        if (srcW <= 0 || srcH <= 0) return null
        var sample = 1
        while (srcW / (sample * 2) >= maxEdgePx || srcH / (sample * 2) >= maxEdgePx) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return activity.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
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
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx != -1 && cursor.moveToFirst()) name = cursor.getString(idx) ?: name
            }
        } catch (_: Exception) {
        }
        return name
    }
}
