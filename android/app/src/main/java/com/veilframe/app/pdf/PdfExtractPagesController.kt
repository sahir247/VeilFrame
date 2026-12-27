package com.veilframe.app.pdf

import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import com.veilframe.app.navigation.ToolWorkStateContract
import com.veilframe.app.pdf.operations.ImageConverter
import com.veilframe.app.pdf.operations.ImageFormat
import com.veilframe.app.pdf.operations.PdfImageOutputSize
import com.veilframe.app.pdf.operations.loadMergePdf
import com.veilframe.app.pdf.operations.PdfOrganizer
import com.veilframe.app.pdf.ui.PdfThumbnailLoader
import com.veilframe.app.ui.compose.pdf.PdfExtractPagesComposeScreen
import com.veilframe.app.ui.compose.pdf.PdfExtractPagesUiState
import com.veilframe.app.ui.compose.theme.VeilFrameExpressiveTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipOutputStream

/**
 * Controller orchestrating visual PDF Page Extraction (to new PDF or images) with
 * Compose M3 Expressive UI, bidirectional range/grid sync, and disk-backed export.
 */
class PdfExtractPagesController(
    private val activity: AppCompatActivity,
    private val composeView: ComposeView,
    private val scope: CoroutineScope,
    private val onPickPdfRequest: () -> Unit,
    private val onSaveFileRequest: (data: ByteArray, fileName: String) -> Unit,
    private val onNavigateBack: () -> Unit,
    private val onSaveFileFromDiskRequest: ((File, String) -> Unit)? = null,
) : ToolWorkStateContract {

    private val taskTracker = PdfTaskTracker(scope)
    private val pdfOrganizer by lazy { PdfOrganizer() }
    private val thumbnailLoader by lazy { PdfThumbnailLoader(activity) }

    private var uiState by mutableStateOf(PdfExtractPagesUiState())
    private var activePdfUri: Uri? = null
    private var activePdfName: String = "document.pdf"
    private val pagePreviews by lazy { PdfQuickPagePreviews(activity, scope, thumbnailLoader) }
    private var inspectedHash: String? = null
    private var pageBoxes: List<Pair<Float, Float>> = emptyList()
    private val totalPages get() = pageBoxes.size
    private var isExtracting: Boolean = false
    private var isSaved: Boolean = false
    private var activeJob: Job? = null

    override fun hasPickedMedia(): Boolean = activePdfUri != null
    override fun hasUnsavedWork(): Boolean = activePdfUri != null && !isSaved
    override val isProcessing: Boolean get() = isExtracting

    fun onSaveResult(success: Boolean) {
        if (success) {
            isSaved = true
        }
    }

    override fun discardAndReleaseAllResources() {
        taskTracker.cancelAll()
        activeJob?.cancel()
        activePdfUri = null
        activePdfName = "document.pdf"
        pageBoxes = emptyList()
        inspectedHash = null
        pagePreviews.invalidate()
        isExtracting = false
        isSaved = false
        thumbnailLoader.clearCache()
        uiState = PdfExtractPagesUiState()
    }

    fun init() {
        composeView.setContent {
            VeilFrameExpressiveTheme(context = activity) {
                PdfExtractPagesComposeScreen(
                    state = uiState,
                    thumbnailLoader = thumbnailLoader,
                    onBack = onNavigateBack,
                    onReset = ::discardAndReleaseAllResources,
                    onPickPdf = onPickPdfRequest,
                    onPreviewPage = { index ->
                        activePdfUri?.let { uri -> pagePreviews.showDialog(uri, index) }
                    },
                    onRangeTextChange = { text ->
                        val pages = PdfPageSequenceParser.parse(text, totalPages).toSet()
                        uiState = uiState.copy(rangeText = text, selectedPages = pages)
                    },
                    onTogglePage = { page ->
                        val next = uiState.selectedPages.toMutableSet().apply {
                            if (!add(page)) remove(page)
                        }
                        uiState = uiState.copy(
                            selectedPages = next,
                            rangeText = formatPagesToRangeString(next),
                        )
                    },
                    onSelectAll = {
                        val all = (1..totalPages).toSet()
                        uiState = uiState.copy(selectedPages = all, rangeText = formatPagesToRangeString(all))
                    },
                    onDeselectAll = {
                        uiState = uiState.copy(selectedPages = emptySet(), rangeText = "")
                    },
                    onSelectPreset = { pages ->
                        val filtered = pages.filter { it in 1..totalPages }.toSet()
                        uiState = uiState.copy(
                            selectedPages = filtered,
                            rangeText = formatPagesToRangeString(filtered),
                        )
                    },
                    onImageModeChange = { uiState = uiState.copy(isImageMode = it) },
                    onImageFormatChange = { uiState = uiState.copy(imageFormat = it) },
                    onDpiChange = { uiState = uiState.copy(dpi = it) },
                    onExecute = ::executeExtraction,
                )
            }
        }
    }

    fun handlePdfSelected(uri: Uri) {
        taskTracker.cancelAll()
        activeJob = null
        isExtracting = false
        pageBoxes = emptyList()
        inspectedHash = null
        pagePreviews.invalidate()
        activePdfUri = uri
        isSaved = false
        uiState = PdfExtractPagesUiState(
            hasDocument = true,
            pdfUri = uri,
            meta = "Reading document pages…",
        )

        taskTracker.launch(Dispatchers.IO) {
            try {
                val docName = queryDocumentName(uri)
                val (boxes, hash) = loadMergePdf(activity, uri).use { source ->
                    source.pageBoxes() to source.sha256
                }
                val count = boxes.size
                withContext(Dispatchers.Main) {
                    if (activePdfUri != uri) return@withContext
                    pageBoxes = boxes
                    activePdfName = docName
                    inspectedHash = hash
                    val initial = (1..minOf(3, count)).toSet()
                    uiState = uiState.copy(
                        fileName = docName,
                        meta = "$count pages total",
                        totalPages = count,
                        selectedPages = initial,
                        rangeText = formatPagesToRangeString(initial),
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    if (activePdfUri != uri) return@withContext
                    Toast.makeText(activity, "Failed to inspect PDF: ${e.message}", Toast.LENGTH_LONG).show()
                    discardAndReleaseAllResources()
                }
            }
        }
    }

    private fun executeExtraction() {
        val uri = activePdfUri ?: return
        val expectedHash = inspectedHash ?: return
        val boxes = pageBoxes
        val selectedPages = uiState.selectedPages.sorted()
        if (selectedPages.isEmpty()) {
            Toast.makeText(activity, "Please select at least one page to extract", Toast.LENGTH_SHORT).show()
            return
        }
        if (isExtracting) return
        isExtracting = true
        val isImageMode = uiState.isImageMode
        val format = uiState.imageFormat
        val dpi = uiState.dpi
        val base = QuickPdfExportIntegrity.safeStem(activePdfName.substringBeforeLast('.'))
        uiState = uiState.copy(isExtracting = true)

        activeJob = taskTracker.launch(Dispatchers.IO) {
            var outputFile: File? = null
            var handedOff = false
            try {
                val single = selectedPages.size == 1
                val extension = when {
                    !isImageMode -> "pdf"
                    single -> format.extension
                    else -> "zip"
                }
                val exportName = when {
                    !isImageMode -> "${base}_extracted_pages.pdf"
                    single -> "${base}_page_${selectedPages.first()}.$extension"
                    else -> "${base}_extracted_images.zip"
                }
                val generated = File.createTempFile("extracted_pages_", ".$extension", activity.cacheDir)
                outputFile = generated
                PdfExecutionSource.open(activity, uri, expectedHash).use { snapshot ->
                    if (!isImageMode) {
                        generated.outputStream().buffered().use { stream ->
                            val result = pdfOrganizer.extractPagesAsPdf(activity, snapshot.uri, stream, selectedPages).getOrThrow()
                            check(result.resultPageCount == selectedPages.size) { "Incomplete page export" }
                        }
                    } else {
                        extractImages(snapshot.uri, selectedPages, format, dpi, generated, base, boxes)
                    }
                }
                check(generated.length() > 0L) { "Empty page export" }
                val legacyBytes = if (onSaveFileFromDiskRequest == null) {
                    check(generated.length() <= 16L * 1024 * 1024) { "Export requires disk-backed saving" }
                    generated.readBytes()
                } else null

                withContext(Dispatchers.Main) {
                    isExtracting = false
                    uiState = uiState.copy(isExtracting = false)
                    val diskSave = onSaveFileFromDiskRequest
                    if (diskSave != null) {
                        diskSave(generated, exportName)
                        handedOff = true
                    } else {
                        onSaveFileRequest(requireNotNull(legacyBytes), exportName)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                withContext(Dispatchers.Main) {
                    isExtracting = false
                    uiState = uiState.copy(isExtracting = false)
                    Toast.makeText(activity, "Extraction failed: ${error.message}", Toast.LENGTH_LONG).show()
                }
            } finally {
                if (!handedOff) outputFile?.delete()
            }
        }
    }

    private fun formatPagesToRangeString(pages: Set<Int>): String {
        if (pages.isEmpty()) return ""
        val sorted = pages.sorted()
        val ranges = mutableListOf<String>()
        var start = sorted[0]
        var end = start
        for (i in 1 until sorted.size) {
            val current = sorted[i]
            if (current == end + 1) end = current
            else {
                ranges.add(if (start == end) "$start" else "$start-$end")
                start = current
                end = current
            }
        }
        ranges.add(if (start == end) "$start" else "$start-$end")
        return ranges.joinToString(", ")
    }

    private suspend fun extractImages(
        source: Uri,
        pages: List<Int>,
        format: ImageFormat,
        dpi: Int,
        output: File,
        base: String,
        boxes: List<Pair<Float, Float>>,
    ) {
        suspend fun encode(file: File, consume: suspend (Int, File) -> Unit) {
            val count = ImageConverter().pdfToImageFiles(
                activity, source, format, dpi, pages, PdfImageOutputSize.Original,
                destination = { file }, onEncoded = consume, pageBoxesPt = boxes,
            ).getOrThrow()
            check(count == pages.size) { "Incomplete page export" }
        }
        if (pages.size == 1) {
            encode(output) { _, _ -> }
            return
        }
        val stage = File.createTempFile("extract_image_", ".${format.extension}", activity.cacheDir)
        try {
            ZipOutputStream(output.outputStream().buffered()).use { zip ->
                encode(stage) { page, file ->
                    zip.appendPageImage("${base}_page_$page.${format.extension}", file)
                }
            }
        } finally {
            stage.delete()
        }
    }

    private fun queryDocumentName(uri: Uri): String {
        var name = "document.pdf"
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
