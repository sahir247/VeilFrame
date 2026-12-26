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
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.veilframe.app.navigation.ToolWorkStateContract
import com.veilframe.app.pdf.operations.ImageFormat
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
import java.util.zip.ZipEntry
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
    private var totalPages: Int = 1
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
        totalPages = 1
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
                    onRangeTextChange = { text ->
                        val pages = parseSelectedPages(text).toSet()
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
        totalPages = 1
        activePdfUri = uri
        isSaved = false
        val docName = queryDocumentName(uri)
        activePdfName = docName
        thumbnailLoader.clearCache()
        uiState = PdfExtractPagesUiState(
            hasDocument = true,
            pdfUri = uri,
            fileName = docName,
            meta = "Reading document pages…",
        )

        taskTracker.launch(Dispatchers.IO) {
            try {
                activity.contentResolver.openInputStream(uri)?.use { stream ->
                    PDDocument.load(stream).use { doc ->
                        val count = doc.numberOfPages
                        withContext(Dispatchers.Main) {
                            if (activePdfUri != uri) return@withContext
                            totalPages = count
                            val initial = if (count > 1) (1..minOf(3, count)).toSet() else setOf(1)
                            uiState = uiState.copy(
                                meta = "$count pages total",
                                totalPages = count,
                                selectedPages = initial,
                                rangeText = formatPagesToRangeString(initial),
                            )
                        }
                    }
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
        val base = activePdfName.removeSuffix(".pdf")
        uiState = uiState.copy(isExtracting = true)

        activeJob = taskTracker.launch(Dispatchers.IO) {
            var outputFile: File? = null
            var handedOff = false
            try {
                val extension = when (format) {
                    ImageFormat.PNG -> "png"
                    ImageFormat.JPEG -> "jpg"
                    ImageFormat.WEBP -> "webp"
                }
                val compressFormat = when (format) {
                    ImageFormat.PNG -> Bitmap.CompressFormat.PNG
                    ImageFormat.JPEG -> Bitmap.CompressFormat.JPEG
                    ImageFormat.WEBP -> Bitmap.CompressFormat.WEBP_LOSSY
                }
                val exportName: String
                val success: Boolean
                val generated: File
                if (!isImageMode) {
                    generated = File.createTempFile("extracted_pages_", ".pdf", activity.cacheDir)
                    outputFile = generated
                    success = generated.outputStream().buffered().use { stream ->
                        pdfOrganizer.extractPagesAsPdf(activity, uri, stream, selectedPages).isSuccess
                    }
                    exportName = "${base}_extracted_pages.pdf"
                } else if (selectedPages.size == 1) {
                    generated = File.createTempFile("extracted_page_", ".$extension", activity.cacheDir)
                    outputFile = generated
                    success = generated.outputStream().buffered().use { stream ->
                        pdfOrganizer.extractPagesAsImages(
                            context = activity,
                            inputUri = uri,
                            pagesToExtract = selectedPages,
                            format = format,
                            dpi = dpi,
                            outputCallback = { pageNum, bmp ->
                                check(
                                    bmp.compress(
                                        compressFormat,
                                        90,
                                        stream
                                    )
                                ) { "Unable to compress extracted page $pageNum" }
                            },
                        ).isSuccess
                    }
                    if (success) {
                        com.veilframe.app.media.metadata.ImageDpiMetadata.applyDpiToFile(generated, extension, dpi)
                    }
                    exportName = "${base}_page_${selectedPages.first()}.$extension"
                } else {
                    generated = File.createTempFile("extracted_images_", ".zip", activity.cacheDir)
                    outputFile = generated
                    success = ZipOutputStream(generated.outputStream().buffered()).use { zip ->
                        pdfOrganizer.extractPagesAsImages(
                            context = activity,
                            inputUri = uri,
                            pagesToExtract = selectedPages,
                            format = format,
                            dpi = dpi,
                            outputCallback = { pageNum, bmp ->
                                val raw = java.io.ByteArrayOutputStream()
                                check(
                                    bmp.compress(
                                        compressFormat,
                                        90,
                                        raw
                                    )
                                ) { "Unable to compress extracted page $pageNum" }
                                val patched = com.veilframe.app.media.metadata.ImageDpiMetadata.applyDpiToBytes(
                                    raw.toByteArray(),
                                    extension,
                                    dpi
                                )
                                zip.putNextEntry(ZipEntry("${base}_page_$pageNum.$extension"))
                                zip.write(patched)
                                zip.closeEntry()
                            },
                        ).isSuccess
                    }
                    exportName = "${base}_extracted_images.zip"
                }

                val complete = success && generated.isFile && generated.length() > 0L
                val legacyBytes = if (complete && onSaveFileFromDiskRequest == null) generated.readBytes() else null

                withContext(Dispatchers.Main) {
                    isExtracting = false
                    uiState = uiState.copy(isExtracting = false)
                    if (complete) {
                        val diskSave = onSaveFileFromDiskRequest
                        if (diskSave != null) {
                            diskSave(generated, exportName)
                            handedOff = true
                        } else {
                            onSaveFileRequest(requireNotNull(legacyBytes), exportName)
                        }
                    } else {
                        Toast.makeText(activity, "Unable to extract pages", Toast.LENGTH_LONG).show()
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

    private fun parseSelectedPages(rangeInput: String): List<Int> {
        val result = mutableSetOf<Int>()
        if (rangeInput.isBlank()) return emptyList()
        for (part in rangeInput.split(",", ";", " ")) {
            val clean = part.trim()
            if (clean.isEmpty()) continue
            if (clean.contains("-")) {
                val bounds = clean.split("-")
                if (bounds.size == 2) {
                    val s = bounds[0].toIntOrNull() ?: continue
                    val e = bounds[1].toIntOrNull() ?: continue
                    for (p in minOf(s, e)..maxOf(s, e)) if (p in 1..totalPages) result.add(p)
                }
            } else {
                val p = clean.toIntOrNull()
                if (p != null && p in 1..totalPages) result.add(p)
            }
        }
        return result.sorted()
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
