package com.veilframe.app.pdf

import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.veilframe.app.navigation.ToolWorkStateContract
import com.veilframe.app.pdf.imposition.BindingDirection
import com.veilframe.app.pdf.imposition.ImpositionConfig
import com.veilframe.app.pdf.imposition.ImpositionEngine
import com.veilframe.app.pdf.imposition.ImpositionPdfExporter
import com.veilframe.app.pdf.imposition.ImpositionToolMode
import com.veilframe.app.pdf.imposition.NUpLayoutMode
import com.veilframe.app.pdf.imposition.PaperPreset
import com.veilframe.app.pdf.imposition.PaperSize
import com.veilframe.app.pdf.imposition.SheetLayout
import com.veilframe.app.pdf.imposition.ZineType
import com.veilframe.app.ui.compose.pdf.ImpositionSchemeOption
import com.veilframe.app.ui.compose.pdf.PdfImpositionComposeScreen
import com.veilframe.app.ui.compose.pdf.PdfImpositionUiState
import com.veilframe.app.ui.compose.theme.VeilFrameExpressiveTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Controller orchestrating Print Imposition Studio (Booklets, N-Up, Cut & Stack, 8-Page Mini-Zines)
 * with live sheet previews and Compose M3 Expressive UI.
 */
class PdfImpositionController(
    private val activity: AppCompatActivity,
    private val composeView: ComposeView,
    private val scope: CoroutineScope,
    private val onPickPdfRequest: () -> Unit,
    private val onSavePdfRequest: (ByteArray, String) -> Unit,
    private val onNavigateBack: () -> Unit,
    private val onSaveFileFromDiskRequest: ((File, String) -> Unit)? = null,
) : ToolWorkStateContract {

    private val taskTracker = PdfTaskTracker(scope)

    private var uiState by mutableStateOf(PdfImpositionUiState())
    private var activePdfUri: Uri? = null
    private var activePdfName: String = "document.pdf"
    private var totalPages: Int = 1
    private var sourceWidthPt: Float = 595.28f
    private var sourceHeightPt: Float = 841.89f
    private var isGenerating: Boolean = false
    private var isSaved: Boolean = false
    private var activeJob: Job? = null
    private var previewJob: Job? = null
    private var sourceGeneration: Long = 0L
    private var activeSheetLayouts: List<SheetLayout> = emptyList()
    private var currentSheetIndex: Int = 0
    private var currentPreviewBitmap: Bitmap? = null

    override fun hasPickedMedia(): Boolean = activePdfUri != null
    override fun hasUnsavedWork(): Boolean = activePdfUri != null && !isSaved
    override val isProcessing: Boolean get() = isGenerating

    override fun discardAndReleaseAllResources() {
        sourceGeneration++
        taskTracker.cancelAll()
        activeJob?.cancel()
        previewJob?.cancel()
        val old = currentPreviewBitmap
        currentPreviewBitmap = null
        activePdfUri = null
        activePdfName = "document.pdf"
        activeSheetLayouts = emptyList()
        currentSheetIndex = 0
        isGenerating = false
        isSaved = false
        uiState = PdfImpositionUiState()
        old?.takeUnless { it.isRecycled }?.recycle()
    }

    fun init() {
        composeView.setContent {
            VeilFrameExpressiveTheme(context = activity) {
                PdfImpositionComposeScreen(
                    state = uiState,
                    onBack = onNavigateBack,
                    onReset = ::discardAndReleaseAllResources,
                    onPickPdf = onPickPdfRequest,
                    onSchemeChange = { scheme ->
                        uiState = uiState.copy(scheme = scheme)
                        updatePlanSummary(scheme)
                        calculateAndRenderLivePreview(resetIndex = true)
                    },
                    onPaperPresetChange = { preset ->
                        uiState = uiState.copy(paperPreset = preset)
                        calculateAndRenderLivePreview(resetIndex = false)
                    },
                    onDrawGuidesChange = { guides ->
                        uiState = uiState.copy(drawGuides = guides)
                        calculateAndRenderLivePreview(resetIndex = false)
                    },
                    onPrevSheet = {
                        if (currentSheetIndex > 0) {
                            currentSheetIndex--
                            updateSheetPaginationUI()
                            renderCurrentSheetPreview()
                        }
                    },
                    onNextSheet = {
                        if (currentSheetIndex < activeSheetLayouts.size - 1) {
                            currentSheetIndex++
                            updateSheetPaginationUI()
                            renderCurrentSheetPreview()
                        }
                    },
                    onGenerate = ::executeImposition,
                )
            }
        }
    }

    fun onPdfSelected(uri: Uri) {
        taskTracker.cancelAll()
        activeJob = null
        previewJob = null
        isGenerating = false
        activeSheetLayouts = emptyList()
        currentSheetIndex = 0
        val old = currentPreviewBitmap
        currentPreviewBitmap = null
        activePdfUri = uri
        activePdfName = queryPdfDisplayName(uri) ?: "document.pdf"
        isSaved = false
        uiState = uiState.copy(
            hasDocument = true,
            fileName = activePdfName,
            meta = "Reading document geometry…",
            previewBitmap = null,
            sheetCount = 0,
            sheetIndex = 0,
            sheetIndicator = "",
            isLoadingPreview = true,
            isGenerating = false,
        )
        old?.takeUnless { it.isRecycled }?.recycle()

        val generation = ++sourceGeneration
        taskTracker.launch(Dispatchers.IO) {
            try {
                var pages = 1
                var wPt = 595.28f
                var hPt = 841.89f
                activity.contentResolver.openInputStream(uri)?.use { inputStream ->
                    PDDocument.load(inputStream, MemoryUsageSetting.setupTempFileOnly()).use { document ->
                        pages = document.numberOfPages
                        if (pages > 0) {
                            val firstPage = document.getPage(0)
                            wPt = firstPage.mediaBox.width
                            hPt = firstPage.mediaBox.height
                        }
                    }
                } ?: throw java.io.IOException("Could not open selected PDF")

                withContext(Dispatchers.Main) {
                    if (generation != sourceGeneration || activePdfUri != uri) return@withContext
                    totalPages = pages
                    sourceWidthPt = wPt
                    sourceHeightPt = hPt
                    val wMm = (sourceWidthPt * 25.4f / 72f).toInt()
                    val hMm = (sourceHeightPt * 25.4f / 72f).toInt()
                    uiState = uiState.copy(meta = "$totalPages pages • ${wMm}×${hMm} mm")
                    updatePlanSummary(uiState.scheme)
                    calculateAndRenderLivePreview(resetIndex = true)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    if (generation == sourceGeneration) {
                        uiState = uiState.copy(
                            meta = "Failed to inspect geometry: ${e.message}",
                            isLoadingPreview = false,
                        )
                    }
                }
            }
        }
    }

    private fun updatePlanSummary(scheme: ImpositionSchemeOption) {
        if (activePdfUri == null) return
        val (title, details) = when (scheme) {
            ImpositionSchemeOption.BOOKLET -> {
                val sheets = (totalPages + 3) / 4
                val totalPositions = sheets * 4
                "Saddle-Stitch Booklet (4 Pages / Sheet)" to
                    "Requires $sheets sheets ($totalPositions booklet positions). ${totalPositions - totalPages} blank pad pages added automatically."
            }
            ImpositionSchemeOption.TWO_UP -> {
                val sheets = (totalPages + 1) / 2
                "2-Up Side-by-Side (2 Pages / Sheet)" to
                    "Will produce $sheets target sheets with 2 pages side-by-side in Z-reading order."
            }
            ImpositionSchemeOption.FOUR_UP -> {
                val sheets = (totalPages + 3) / 4
                "4-Up Grid (2×2 Pages / Sheet)" to
                    "Will produce $sheets target sheets with 4 pages per sheet in a 2×2 grid."
            }
            ImpositionSchemeOption.CUT_STACK -> "Cut & Stack Pocket Booklet" to
                "$totalPages pages permuted so cutting sheets into quarters and stacking preserves sequential order."
            ImpositionSchemeOption.MINI_ZINE -> "8-Page Mini-Zine (1 Sheet)" to
                "First 8 pages imposed onto a single sheet with center slit guideline. Fold without glue or staples."
        }
        uiState = uiState.copy(planTitle = title, planDetails = details)
    }

    private fun getCurrentConfig(): ImpositionConfig {
        val scheme = uiState.scheme
        val mode = when (scheme) {
            ImpositionSchemeOption.BOOKLET -> ImpositionToolMode.BOOKLET
            ImpositionSchemeOption.MINI_ZINE -> ImpositionToolMode.ZINE
            else -> ImpositionToolMode.N_UP
        }
        val (cols, rows) = when (scheme) {
            ImpositionSchemeOption.FOUR_UP, ImpositionSchemeOption.CUT_STACK -> 2 to 2
            ImpositionSchemeOption.TWO_UP -> 2 to 1
            else -> 2 to 2
        }
        return ImpositionConfig(
            mode = mode,
            targetPaperSize = PaperSize(preset = uiState.paperPreset),
            isLandscape = mode == ImpositionToolMode.BOOKLET || (cols > rows),
            gridCols = cols,
            gridRows = rows,
            nUpLayoutMode = if (scheme == ImpositionSchemeOption.CUT_STACK) NUpLayoutMode.CUT_STACK_LTR else NUpLayoutMode.STANDARD,
            bindingDirection = BindingDirection.LEFT_WESTERN,
            zineType = ZineType.ONE_SHEET_8PAGE,
            showCropMarks = uiState.drawGuides,
        )
    }

    private fun calculateAndRenderLivePreview(resetIndex: Boolean) {
        if (activePdfUri == null || totalPages <= 0) return
        activeSheetLayouts = try {
            ImpositionEngine.calculateLayout(totalPages, sourceWidthPt, sourceHeightPt, getCurrentConfig())
        } catch (_: Exception) {
            emptyList()
        }
        if (resetIndex || currentSheetIndex !in activeSheetLayouts.indices) currentSheetIndex = 0
        updateSheetPaginationUI()
        renderCurrentSheetPreview()
    }

    private fun updateSheetPaginationUI() {
        val totalSheets = activeSheetLayouts.size
        if (totalSheets <= 0) {
            uiState = uiState.copy(sheetCount = 0, sheetIndex = 0, sheetIndicator = "")
            return
        }
        val num = currentSheetIndex + 1
        val indicator = if (uiState.scheme == ImpositionSchemeOption.BOOKLET) {
            "Sheet $num of $totalSheets (${if (num % 2 == 1) "Front" else "Back"})"
        } else {
            "Sheet $num of $totalSheets"
        }
        uiState = uiState.copy(sheetCount = totalSheets, sheetIndex = currentSheetIndex, sheetIndicator = indicator)
    }

    private fun renderCurrentSheetPreview() {
        val uri = activePdfUri ?: return
        if (currentSheetIndex !in activeSheetLayouts.indices) return
        val sheet = activeSheetLayouts[currentSheetIndex]
        val drawGuides = uiState.drawGuides
        previewJob?.cancel()
        uiState = uiState.copy(isLoadingPreview = true)

        previewJob = taskTracker.launch(Dispatchers.IO) {
            val bitmap = ImpositionPdfExporter.renderSheetPreview(activity, uri, sheet, drawGuides, 900)
            withContext(Dispatchers.Main) {
                val old = currentPreviewBitmap
                if (bitmap != null) {
                    currentPreviewBitmap = bitmap
                    uiState = uiState.copy(previewBitmap = bitmap, isLoadingPreview = false)
                    old?.takeUnless { it.isRecycled }?.recycle()
                } else {
                    uiState = uiState.copy(isLoadingPreview = false)
                }
            }
        }
    }

    private fun executeImposition() {
        val uri = activePdfUri ?: return
        if (isGenerating) return
        isGenerating = true
        uiState = uiState.copy(isGenerating = true)
        val config = getCurrentConfig()

        activeJob = taskTracker.launch(Dispatchers.IO) {
            var tempOut: File? = null
            try {
                val layouts = ImpositionEngine.calculateLayout(totalPages, sourceWidthPt, sourceHeightPt, config)
                val outputFile = File.createTempFile("imposed_", ".pdf", activity.cacheDir)
                tempOut = outputFile
                ImpositionPdfExporter.exportImposedPdf(activity, uri, layouts, outputFile)

                val complete = outputFile.isFile && outputFile.length() > 0L
                val bytes = if (complete && onSaveFileFromDiskRequest == null) outputFile.readBytes() else null

                withContext(Dispatchers.Main) {
                    isGenerating = false
                    uiState = uiState.copy(isGenerating = false)
                    check(complete) { "Imposition generated an empty PDF" }
                    val exportName = "${activePdfName.removeSuffix(".pdf")}_imposed.pdf"
                    val diskSave = onSaveFileFromDiskRequest
                    if (diskSave != null) {
                        diskSave(outputFile, exportName)
                        tempOut = null
                    } else {
                        onSavePdfRequest(requireNotNull(bytes), exportName)
                    }
                    isSaved = true
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    isGenerating = false
                    uiState = uiState.copy(isGenerating = false)
                    Toast.makeText(activity, "Imposition failed: ${e.message}", Toast.LENGTH_LONG).show()
                }
            } finally {
                tempOut?.delete()
            }
        }
    }

    private fun queryPdfDisplayName(uri: Uri): String? {
        activity.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx != -1) return cursor.getString(idx)
            }
        }
        return uri.lastPathSegment
    }
}
