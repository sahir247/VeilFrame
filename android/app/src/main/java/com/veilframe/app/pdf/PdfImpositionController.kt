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
import com.veilframe.app.pdf.imposition.CardMode
import com.veilframe.app.pdf.imposition.ImpositionConfig
import com.veilframe.app.pdf.imposition.ImpositionEngine
import com.veilframe.app.pdf.imposition.ImpositionPdfExporter
import com.veilframe.app.pdf.imposition.ImpositionToolMode
import com.veilframe.app.pdf.imposition.NUpLayoutMode
import com.veilframe.app.pdf.imposition.NormalizedCropBox
import com.veilframe.app.pdf.imposition.PaperPreset
import com.veilframe.app.pdf.imposition.PaperSize
import com.veilframe.app.pdf.imposition.SheetLayout
import com.veilframe.app.pdf.imposition.ZineType
import com.veilframe.app.ui.compose.pdf.ImpositionOrientationOption
import com.veilframe.app.ui.compose.pdf.ImpositionOutputMode
import com.veilframe.app.ui.compose.pdf.ImpositionSchemeOption
import com.veilframe.app.ui.compose.pdf.PdfImpositionCallbacks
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
import kotlin.math.ceil

/**
 * Controller orchestrating Print Imposition Studio (Booklets, N-Up, Custom Grids, Cut & Stack,
 * Cards/Flashcards, Mini-Zines, Crop & Resize, Bleed & Registration Marks)
 * with live sheet previews, SHA-256 source verification, and Compose M3 Expressive UI.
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
    private var activeSourceSha256: String? = null
    private var activePdfName: String = "document.pdf"
    private var totalPages: Int = 1
    private var sourceWidthPt: Float = 595.28f
    private var sourceHeightPt: Float = 841.89f
    private var isGenerating: Boolean = false
    private var isSaved: Boolean = false
    private var activeJob: Job? = null
    private var previewJob: Job? = null
    private var sourceGeneration: Long = 0L
    private var previewRequestId: Long = 0L
    private var activeSheetLayouts: List<SheetLayout> = emptyList()
    private var currentSheetIndex: Int = 0
    private var currentPreviewBitmap: Bitmap? = null

    override fun hasPickedMedia(): Boolean = activePdfUri != null
    override fun hasUnsavedWork(): Boolean = activePdfUri != null && !isSaved
    override val isProcessing: Boolean get() = isGenerating

    fun onSaveResult(success: Boolean) {
        if (success) {
            isSaved = true
        }
    }

    override fun discardAndReleaseAllResources() {
        sourceGeneration++
        previewRequestId++
        taskTracker.cancelAll()
        activeJob?.cancel()
        previewJob?.cancel()
        val old = currentPreviewBitmap
        currentPreviewBitmap = null
        activePdfUri = null
        activeSourceSha256 = null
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
                    callbacks = PdfImpositionCallbacks(
                        onBack = onNavigateBack,
                        onReset = ::discardAndReleaseAllResources,
                        onPickPdf = onPickPdfRequest,
                        onSchemeChange = { scheme ->
                            uiState = uiState.copy(scheme = scheme)
                            updatePlanSummary()
                            calculateAndRenderLivePreview(resetIndex = true)
                        },
                        onPaperPresetChange = { preset ->
                            uiState = uiState.copy(paperPreset = preset)
                            calculateAndRenderLivePreview(resetIndex = false)
                        },
                        onCustomWidthMmChange = {
                            uiState = uiState.copy(customWidthMmText = it)
                            calculateAndRenderLivePreview(resetIndex = false)
                        },
                        onCustomHeightMmChange = {
                            uiState = uiState.copy(customHeightMmText = it)
                            calculateAndRenderLivePreview(resetIndex = false)
                        },
                        onOrientationChange = {
                            uiState = uiState.copy(orientation = it)
                            calculateAndRenderLivePreview(resetIndex = false)
                        },
                        onFitModeChange = {
                            uiState = uiState.copy(fitMode = it)
                            calculateAndRenderLivePreview(resetIndex = false)
                        },
                        onAutoRotateChange = {
                            uiState = uiState.copy(autoRotateToFit = it)
                            calculateAndRenderLivePreview(resetIndex = false)
                        },
                        onGridColsChange = {
                            uiState = uiState.copy(gridCols = it.coerceIn(1, 6))
                            updatePlanSummary()
                            calculateAndRenderLivePreview(resetIndex = true)
                        },
                        onGridRowsChange = {
                            uiState = uiState.copy(gridRows = it.coerceIn(1, 6))
                            updatePlanSummary()
                            calculateAndRenderLivePreview(resetIndex = true)
                        },
                        onCutStackModeChange = {
                            uiState = uiState.copy(cutStackMode = it)
                            updatePlanSummary()
                            calculateAndRenderLivePreview(resetIndex = true)
                        },
                        onBindingDirectionChange = {
                            uiState = uiState.copy(bindingDirection = it)
                            updatePlanSummary()
                            calculateAndRenderLivePreview(resetIndex = true)
                        },
                        onSignatureSizeChange = {
                            uiState = uiState.copy(signatureSize = it)
                            updatePlanSummary()
                            calculateAndRenderLivePreview(resetIndex = true)
                        },
                        onCardModeChange = {
                            uiState = uiState.copy(cardMode = it)
                            updatePlanSummary()
                            calculateAndRenderLivePreview(resetIndex = true)
                        },
                        onZineTypeChange = {
                            uiState = uiState.copy(zineType = it)
                            updatePlanSummary()
                            calculateAndRenderLivePreview(resetIndex = true)
                        },
                        onCropChange = { l, t, r, b ->
                            uiState = uiState.copy(
                                cropLeftPctText = l,
                                cropTopPctText = t,
                                cropRightPctText = r,
                                cropBottomPctText = b,
                            )
                            calculateAndRenderLivePreview(resetIndex = false)
                        },
                        onMarginMmChange = {
                            uiState = uiState.copy(marginMmText = it)
                            calculateAndRenderLivePreview(resetIndex = false)
                        },
                        onGutterXMmChange = {
                            uiState = uiState.copy(gutterXMmText = it)
                            calculateAndRenderLivePreview(resetIndex = false)
                        },
                        onGutterYMmChange = {
                            uiState = uiState.copy(gutterYMmText = it)
                            calculateAndRenderLivePreview(resetIndex = false)
                        },
                        onBleedMmChange = {
                            val nextBleed = it.toFloatOrNull() ?: 0f
                            val nextMode = if (uiState.outputMode == ImpositionOutputMode.VECTOR &&
                                uiState.bleedMethod != com.veilframe.app.pdf.imposition.BleedMethod.WHITE_BORDER &&
                                nextBleed > 0.01f
                            ) ImpositionOutputMode.RASTER_LOSSLESS else uiState.outputMode
                            uiState = uiState.copy(bleedMmText = it, outputMode = nextMode)
                            calculateAndRenderLivePreview(resetIndex = false)
                        },
                        onBleedMethodChange = {
                            val bleedVal = uiState.bleedMmText.toFloatOrNull() ?: 0f
                            val nextMode = if (uiState.outputMode == ImpositionOutputMode.VECTOR &&
                                it != com.veilframe.app.pdf.imposition.BleedMethod.WHITE_BORDER &&
                                bleedVal > 0.01f
                            ) ImpositionOutputMode.RASTER_LOSSLESS else uiState.outputMode
                            uiState = uiState.copy(bleedMethod = it, outputMode = nextMode)
                            calculateAndRenderLivePreview(resetIndex = false)
                        },
                        onDrawGuidesChange = {
                            uiState = uiState.copy(drawGuides = it)
                            calculateAndRenderLivePreview(resetIndex = false)
                        },
                        onRegistrationTargetsChange = {
                            uiState = uiState.copy(showRegistrationTargets = it)
                            calculateAndRenderLivePreview(resetIndex = false)
                        },
                        onSafeZonesChange = {
                            uiState = uiState.copy(showSafeZones = it)
                            calculateAndRenderLivePreview(resetIndex = false)
                        },
                        onShowPageNumbersChange = {
                            uiState = uiState.copy(showPageNumbers = it)
                            calculateAndRenderLivePreview(resetIndex = false)
                        },
                        onExportDpiChange = {
                            uiState = uiState.copy(exportDpi = it.coerceIn(36, 600))
                        },
                        onOutputModeChange = { mode ->
                            uiState = uiState.copy(
                                outputMode = mode,
                                useJpeg = mode == ImpositionOutputMode.RASTER_JPEG,
                            )
                        },
                        onUseJpegChange = { jpeg ->
                            uiState = uiState.copy(
                                useJpeg = jpeg,
                                outputMode = if (jpeg) ImpositionOutputMode.RASTER_JPEG else ImpositionOutputMode.RASTER_LOSSLESS,
                            )
                        },
                        onJpegQualityChange = {
                            uiState = uiState.copy(jpegQuality = it.coerceIn(40, 100))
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
                    ),
                )
            }
        }
    }

    fun onPdfSelected(uri: Uri) {
        taskTracker.cancelAll()
        previewRequestId++
        activeJob = null
        previewJob = null
        isGenerating = false
        activeSheetLayouts = emptyList()
        currentSheetIndex = 0
        val old = currentPreviewBitmap
        currentPreviewBitmap = null
        activePdfUri = uri
        activeSourceSha256 = null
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
                val sha256 = PdfExecutionSource.hash(activity, uri)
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
                    activeSourceSha256 = sha256
                    totalPages = pages
                    sourceWidthPt = wPt
                    sourceHeightPt = hPt
                    val wMm = (sourceWidthPt * 25.4f / 72f).toInt()
                    val hMm = (sourceHeightPt * 25.4f / 72f).toInt()
                    uiState = uiState.copy(meta = "$totalPages pages • ${wMm}×${hMm} mm")
                    updatePlanSummary()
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

    private fun updatePlanSummary() {
        if (activePdfUri == null) return
        val s = uiState
        val sheetCount = activeSheetLayouts.size.takeIf { it > 0 }
        val (title, details) = when (s.scheme) {
            ImpositionSchemeOption.BOOKLET -> {
                val padded = ceil(totalPages / 4.0).toInt() * 4
                val sheets = sheetCount ?: (padded / 2)
                val sigLabel = if (s.signatureSize > 0) "${s.signatureSize}-page signatures" else "single signature"
                "Saddle-Stitch Booklet ($sigLabel)" to
                    "$sheets sheet sides (${padded - totalPages} blank pad page(s)). Fold & staple along ${s.bindingDirection.displayName.lowercase()}."
            }
            ImpositionSchemeOption.TWO_UP -> {
                val sheets = (totalPages + 1) / 2
                "2-Up Side-by-Side (2 Pages / Sheet)" to
                    "Produces $sheets target sheets in Z-reading order."
            }
            ImpositionSchemeOption.FOUR_UP -> {
                val sheets = (totalPages + 3) / 4
                "4-Up Grid (2×2 Pages / Sheet)" to
                    "Produces $sheets target sheets with 4 pages per sheet."
            }
            ImpositionSchemeOption.CUSTOM_GRID -> {
                val perSheet = s.gridCols * s.gridRows
                val sheets = ceil(totalPages.toDouble() / perSheet).toInt()
                "Custom N-Up (${s.gridCols}×${s.gridRows} = $perSheet / Sheet)" to
                    "Produces $sheets target sheets across $totalPages source pages."
            }
            ImpositionSchemeOption.CUT_STACK -> {
                val dir = if (s.cutStackMode == NUpLayoutMode.CUT_STACK_RTL) "RTL" else "LTR"
                "Cut & Stack Pocket Booklet ($dir)" to
                    "$totalPages pages permuted in 2×2 groups so cutting into quarters and stacking stays sequential."
            }
            ImpositionSchemeOption.CARDS -> {
                val perSheet = s.gridCols * s.gridRows
                val modeDesc = when (s.cardMode) {
                    CardMode.REPEAT -> "$totalPages sheets repeating each page $perSheet times."
                    CardMode.SEQUENTIAL -> "${ceil(totalPages.toDouble() / perSheet).toInt()} sheets in reading order."
                    CardMode.DUPLEX -> "Mirrored back columns for double-sided long-edge printing."
                }
                "Cards & Flashcards (${s.gridCols}×${s.gridRows})" to modeDesc
            }
            ImpositionSchemeOption.MINI_ZINE -> {
                if (s.zineType == ZineType.ONE_SHEET_8PAGE) {
                    val sheets = ceil(totalPages / 8.0).toInt()
                    "8-Page Mini-Zine ($sheets sheet${if (sheets == 1) "" else "s"})" to
                        "Imposes all $totalPages pages across $sheets landscape sheet(s) of 8 panels with a center slit guide."
                } else {
                    "Cut-Stack-Fold Zine" to
                        "Multi-sheet folded booklet layout across $totalPages pages."
                }
            }
            ImpositionSchemeOption.CROP_RESIZE ->
                "Crop & Resize ($totalPages sheets)" to
                    "Applies normalized crop percentages (${s.cropLeftPctText}% L, ${s.cropTopPctText}% T, ${s.cropRightPctText}% R, ${s.cropBottomPctText}% B) onto ${s.paperPreset.name}."
            ImpositionSchemeOption.BLEED_MARKS ->
                "Bleed & Registration Marks ($totalPages sheets)" to
                    "Adds ${s.bleedMmText.ifBlank { "0" }} mm ${s.bleedMethod.displayName.lowercase()} bleed + 15 mm mark margins around each source page."
        }
        uiState = uiState.copy(planTitle = title, planDetails = details)
    }

    private fun parseMm(text: String, fallback: Float, min: Float = 0f, max: Float = 1000f): Float =
        text.toFloatOrNull()?.takeIf { it.isFinite() }?.coerceIn(min, max) ?: fallback

    private fun parsePct(text: String): Float =
        (text.toFloatOrNull()?.takeIf { it.isFinite() }?.coerceIn(0f, 45f) ?: 0f) / 100f

    private fun getCurrentConfig(): ImpositionConfig {
        val s = uiState
        val mode = when (s.scheme) {
            ImpositionSchemeOption.BOOKLET -> ImpositionToolMode.BOOKLET
            ImpositionSchemeOption.CARDS -> ImpositionToolMode.CARDS
            ImpositionSchemeOption.MINI_ZINE -> ImpositionToolMode.ZINE
            ImpositionSchemeOption.CROP_RESIZE -> ImpositionToolMode.CROP_RESIZE
            ImpositionSchemeOption.BLEED_MARKS -> ImpositionToolMode.BLEED_GENERATOR
            else -> ImpositionToolMode.N_UP
        }
        val (cols, rows) = when (s.scheme) {
            ImpositionSchemeOption.FOUR_UP, ImpositionSchemeOption.CUT_STACK -> 2 to 2
            ImpositionSchemeOption.TWO_UP -> 2 to 1
            ImpositionSchemeOption.CUSTOM_GRID, ImpositionSchemeOption.CARDS -> s.gridCols to s.gridRows
            else -> 2 to 2
        }
        val isLandscape = when (s.orientation) {
            ImpositionOrientationOption.PORTRAIT -> false
            ImpositionOrientationOption.LANDSCAPE -> true
            ImpositionOrientationOption.AUTO -> mode == ImpositionToolMode.BOOKLET || (cols > rows)
        }
        val paperSize = if (s.paperPreset == PaperPreset.CUSTOM) {
            val wMm = parseMm(s.customWidthMmText, 210f, min = 30f, max = 1200f)
            val hMm = parseMm(s.customHeightMmText, 297f, min = 30f, max = 1200f)
            PaperSize(
                preset = PaperPreset.CUSTOM,
                customWidthPt = PaperSize.mmToPoints(wMm),
                customHeightPt = PaperSize.mmToPoints(hMm),
            )
        } else {
            PaperSize(preset = s.paperPreset)
        }
        val marginMm = parseMm(s.marginMmText, 10f, min = 0f, max = 100f)
        val gutterXMm = parseMm(s.gutterXMmText, 5f, min = 0f, max = 60f)
        val gutterYMm = parseMm(s.gutterYMmText, 5f, min = 0f, max = 60f)
        val bleedMm = parseMm(s.bleedMmText, 3f, min = 0f, max = 30f)

        return ImpositionConfig(
            mode = mode,
            targetPaperSize = paperSize,
            isLandscape = isLandscape,
            fitMode = s.fitMode,
            gridCols = cols,
            gridRows = rows,
            nUpLayoutMode = if (s.scheme == ImpositionSchemeOption.CUT_STACK) s.cutStackMode else NUpLayoutMode.STANDARD,
            autoRotateToFit = s.autoRotateToFit,
            marginTopMm = marginMm,
            marginBottomMm = marginMm,
            marginLeftMm = marginMm,
            marginRightMm = marginMm,
            gutterXMm = gutterXMm,
            gutterYMm = gutterYMm,
            bindingDirection = s.bindingDirection,
            signatureSize = s.signatureSize,
            cardMode = s.cardMode,
            cropBox = NormalizedCropBox(
                leftPct = parsePct(s.cropLeftPctText),
                topPct = parsePct(s.cropTopPctText),
                rightPct = parsePct(s.cropRightPctText),
                bottomPct = parsePct(s.cropBottomPctText),
            ),
            bleedMm = bleedMm,
            bleedMethod = s.bleedMethod,
            showCropMarks = s.drawGuides,
            showRegistrationTargets = s.showRegistrationTargets,
            showSafeZones = s.showSafeZones,
            showPageNumbers = s.showPageNumbers,
            zineType = s.zineType,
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
        updatePlanSummary()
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
        val showFrontBack = uiState.scheme == ImpositionSchemeOption.BOOKLET ||
            (uiState.scheme == ImpositionSchemeOption.CARDS && uiState.cardMode == CardMode.DUPLEX)
        val indicator = if (showFrontBack) {
            "Sheet $num of $totalSheets (${if (num % 2 == 1) "Front" else "Back"})"
        } else {
            "Sheet $num of $totalSheets"
        }
        uiState = uiState.copy(sheetCount = totalSheets, sheetIndex = currentSheetIndex, sheetIndicator = indicator)
    }

    private fun renderCurrentSheetPreview() {
        val uri = activePdfUri ?: return
        if (currentSheetIndex !in activeSheetLayouts.indices) return
        val sheetIndexSnapshot = currentSheetIndex
        val genSnapshot = sourceGeneration
        val reqId = ++previewRequestId
        val sheet = activeSheetLayouts[sheetIndexSnapshot]
        val drawGuides = uiState.drawGuides || uiState.showRegistrationTargets || uiState.showSafeZones
        previewJob?.cancel()
        uiState = uiState.copy(isLoadingPreview = true)

        previewJob = taskTracker.launch(Dispatchers.IO) {
            val bitmap = ImpositionPdfExporter.renderSheetPreview(activity, uri, sheet, drawGuides, 900)
            withContext(Dispatchers.Main) {
                if (reqId != previewRequestId || genSnapshot != sourceGeneration || sheetIndexSnapshot != currentSheetIndex) {
                    bitmap?.takeUnless { it.isRecycled }?.recycle()
                    return@withContext
                }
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
        val expectedHash = activeSourceSha256 ?: run {
            Toast.makeText(activity, "Please wait for PDF inspection to finish", Toast.LENGTH_SHORT).show()
            return
        }
        if (isGenerating) return
        isGenerating = true
        uiState = uiState.copy(isGenerating = true)
        val config = getCurrentConfig()
        val exportDpi = uiState.exportDpi
        val outputMode = uiState.outputMode
        val useJpeg = outputMode == ImpositionOutputMode.RASTER_JPEG
        val jpegQuality = uiState.jpegQuality
        val exportName = "${activePdfName.removeSuffix(".pdf")}_imposed.pdf"
        val owner = sourceGeneration

        activeJob = taskTracker.launch(Dispatchers.IO) {
            var tempOut: File? = null
            try {
                PdfExecutionSource.open(activity, uri, expectedHash).use { snapshot ->
                    val layouts = ImpositionEngine.calculateLayout(totalPages, sourceWidthPt, sourceHeightPt, config)
                    val outputFile = File.createTempFile("imposed_", ".pdf", activity.cacheDir)
                    tempOut = outputFile
                    if (outputMode == ImpositionOutputMode.VECTOR) {
                        ImpositionPdfExporter.exportImposedPdfVector(
                            context = activity,
                            inputUri = snapshot.uri,
                            sheetLayouts = layouts,
                            outputFile = outputFile,
                        )
                    } else {
                        ImpositionPdfExporter.exportImposedPdf(
                            context = activity,
                            inputUri = snapshot.uri,
                            sheetLayouts = layouts,
                            outputFile = outputFile,
                            exportDpi = exportDpi,
                            useJpeg = useJpeg,
                            jpegQuality = jpegQuality,
                        )
                    }

                    val complete = outputFile.isFile && outputFile.length() > 0L
                    val bytes = if (complete && onSaveFileFromDiskRequest == null) outputFile.readBytes() else null

                    withContext(Dispatchers.Main) {
                        if (owner != sourceGeneration) {
                            outputFile.delete()
                            return@withContext
                        }
                        isGenerating = false
                        uiState = uiState.copy(isGenerating = false)
                        check(complete) { "Imposition generated an empty PDF" }
                        val diskSave = onSaveFileFromDiskRequest
                        if (diskSave != null) {
                            diskSave(outputFile, exportName)
                            tempOut = null
                        } else {
                            onSavePdfRequest(requireNotNull(bytes), exportName)
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    if (owner == sourceGeneration) {
                        isGenerating = false
                        uiState = uiState.copy(isGenerating = false)
                        Toast.makeText(activity, "Imposition failed: ${e.message}", Toast.LENGTH_LONG).show()
                    }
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
