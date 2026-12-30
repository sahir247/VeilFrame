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
import com.veilframe.app.navigation.ToolWorkStateContract
import com.veilframe.app.pdf.operations.PdfWatermarker
import com.veilframe.app.pdf.operations.WatermarkConfig
import com.veilframe.app.pdf.operations.WatermarkType
import com.veilframe.app.ui.compose.pdf.PdfWatermarkComposeScreen
import com.veilframe.app.ui.compose.pdf.PdfWatermarkUiState
import com.veilframe.app.ui.compose.theme.VeilFrameExpressiveTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Controller orchestrating live interactive PDF watermarking with PDFium preview rendering,
 * multi-angle security mesh, color presets, page-range targeting, multi-page preview navigation,
 * and Compose M3 Expressive UI.
 */
class PdfWatermarkController(
    private val activity: AppCompatActivity,
    private val composeView: ComposeView,
    private val scope: CoroutineScope,
    private val onPickPdfRequest: () -> Unit,
    private val onSavePdfRequest: (ByteArray, String) -> Unit,
    private val onNavigateBack: () -> Unit,
    private val onSaveFileFromDiskRequest: ((File, String) -> Unit)? = null,
) : ToolWorkStateContract {

    private val taskTracker = PdfTaskTracker(scope)
    private val pdfWatermarker by lazy { PdfWatermarker() }

    private var uiState by mutableStateOf(PdfWatermarkUiState())
    private var activePdfUri: Uri? = null
    private var activePdfName: String = "document.pdf"
    private var basePageBitmap: Bitmap? = null
    private var livePreviewBitmap: Bitmap? = null
    private var previewJob: Job? = null
    private var isApplying: Boolean = false
    private var isSaved: Boolean = false
    private var totalPages: Int = 1
    private var generation: Long = 0L

    override fun hasPickedMedia(): Boolean = activePdfUri != null
    override fun hasUnsavedWork(): Boolean = activePdfUri != null && !isSaved
    override val isProcessing: Boolean get() = isApplying

    fun onSaveResult(success: Boolean) {
        if (success) {
            isSaved = true
        }
    }

    override fun discardAndReleaseAllResources() {
        generation++
        taskTracker.cancelAll()
        previewJob?.cancel()
        val oldLive = livePreviewBitmap
        val oldBase = basePageBitmap
        livePreviewBitmap = null
        basePageBitmap = null
        uiState = PdfWatermarkUiState()
        oldLive?.takeUnless { it.isRecycled }?.recycle()
        oldBase?.takeUnless { it.isRecycled }?.recycle()
        activePdfUri = null
        activePdfName = "document.pdf"
        totalPages = 1
        isApplying = false
        isSaved = false
    }

    fun init() {
        composeView.setContent {
            VeilFrameExpressiveTheme(context = activity) {
                PdfWatermarkComposeScreen(
                    state = uiState,
                    onBack = onNavigateBack,
                    onReset = ::discardAndReleaseAllResources,
                    onPickPdf = onPickPdfRequest,
                    onTextChange = {
                        uiState = uiState.copy(text = it)
                        isSaved = false
                        triggerLivePreviewUpdate()
                    },
                    onOpacityChange = {
                        uiState = uiState.copy(opacityPercent = it)
                        isSaved = false
                        triggerLivePreviewUpdate()
                    },
                    onAngleChange = {
                        uiState = uiState.copy(angleDegrees = it)
                        isSaved = false
                        triggerLivePreviewUpdate()
                    },
                    onFontSizeChange = {
                        uiState = uiState.copy(fontSizePt = it)
                        isSaved = false
                        triggerLivePreviewUpdate()
                    },
                    onPatternChange = {
                        uiState = uiState.copy(pattern = it)
                        isSaved = false
                        triggerLivePreviewUpdate()
                    },
                    onColorChange = {
                        uiState = uiState.copy(colorHex = it)
                        isSaved = false
                        triggerLivePreviewUpdate()
                    },
                    onApplyToAllPagesChange = {
                        uiState = uiState.copy(applyToAllPages = it)
                        isSaved = false
                    },
                    onPageRangeTextChange = {
                        uiState = uiState.copy(pageRangeText = it)
                        isSaved = false
                    },
                    onPrevPage = {
                        val uri = activePdfUri ?: return@PdfWatermarkComposeScreen
                        if (uiState.pageIndex > 0) {
                            uiState = uiState.copy(pageIndex = uiState.pageIndex - 1, isLoadingPreview = true)
                            renderBasePagePreview(uri, uiState.pageIndex)
                        }
                    },
                    onNextPage = {
                        val uri = activePdfUri ?: return@PdfWatermarkComposeScreen
                        if (uiState.pageIndex < totalPages - 1) {
                            uiState = uiState.copy(pageIndex = uiState.pageIndex + 1, isLoadingPreview = true)
                            renderBasePagePreview(uri, uiState.pageIndex)
                        }
                    },
                    onApplyAndExport = ::applyAndExport,
                )
            }
        }
    }

    fun onPdfSelected(uri: Uri) {
        generation++
        taskTracker.cancelAll()
        previewJob = null
        val oldLive = livePreviewBitmap
        val oldBase = basePageBitmap
        livePreviewBitmap = null
        basePageBitmap = null
        isApplying = false
        activePdfUri = uri
        activePdfName = queryPdfDisplayName(uri) ?: "document.pdf"
        isSaved = false
        uiState = uiState.copy(
            hasDocument = true,
            fileName = activePdfName,
            meta = "Rendering preview…",
            pageIndicator = "",
            pageIndex = 0,
            pageCount = 0,
            previewBitmap = null,
            isLoadingPreview = true,
            isApplying = false,
        )
        oldLive?.takeUnless { it.isRecycled }?.recycle()
        oldBase?.takeUnless { it.isRecycled }?.recycle()
        renderBasePagePreview(uri, 0)
    }

    private fun renderBasePagePreview(uri: Uri, pageIndex: Int) {
        val owner = generation
        taskTracker.launch(Dispatchers.IO) {
            var tempFile: File? = null
            var displayed = false
            var renderedBmp: Bitmap? = null
            try {
                tempFile = File.createTempFile("wm_preview_", ".pdf", activity.cacheDir)
                activity.contentResolver.openInputStream(uri)?.use { input ->
                    tempFile.outputStream().buffered().use { output -> input.copyTo(output) }
                } ?: throw java.io.IOException("Unable to open PDF for preview")

                val (pageCount, bitmap) = PdfFlattenPreviewSizing.renderPageWithPdfium(tempFile, pageIndex)
                renderedBmp = bitmap
                val safeIndex = pageIndex.coerceIn(0, (pageCount - 1).coerceAtLeast(0))

                withContext(Dispatchers.Main) {
                    if (owner != generation || activePdfUri != uri) return@withContext
                    val oldBase = basePageBitmap
                    totalPages = pageCount
                    basePageBitmap = bitmap
                    displayed = true
                    uiState = uiState.copy(
                        meta = "$pageCount page${if (pageCount == 1) "" else "s"} • Page ${safeIndex + 1} preview ready",
                        pageIndicator = "PAGE ${safeIndex + 1} OF $pageCount",
                        pageIndex = safeIndex,
                        pageCount = pageCount,
                        isLoadingPreview = false,
                    )
                    oldBase?.takeUnless { it.isRecycled }?.recycle()
                    triggerLivePreviewUpdate()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    if (owner == generation) {
                        uiState = uiState.copy(
                            meta = "Failed to render preview: ${e.message}",
                            isLoadingPreview = false,
                        )
                    }
                }
            } finally {
                tempFile?.delete()
                if (!displayed) renderedBmp?.takeUnless { it.isRecycled }?.recycle()
            }
        }
    }

    private fun getCurrentConfig(): WatermarkConfig? {
        val rawText = uiState.text.trim()
        val content = rawText.ifEmpty { "CONFIDENTIAL" }
        val specificPages = if (uiState.applyToAllPages) {
            emptyList()
        } else {
            val parsed = PdfPageSequenceParser.parse(uiState.pageRangeText, totalPages)
            if (parsed.isEmpty()) return null
            parsed.map { it - 1 }
        }
        return WatermarkConfig(
            type = WatermarkType.Text(
                content = content,
                fontSize = uiState.fontSizePt,
                rotation = uiState.angleDegrees,
                colorHex = uiState.colorHex,
            ),
            pattern = uiState.pattern,
            opacity = (uiState.opacityPercent / 100f).coerceIn(0.05f, 1.0f),
            applyToAllPages = uiState.applyToAllPages,
            specificPages = specificPages,
        )
    }

    private fun triggerLivePreviewUpdate() {
        val bmp = basePageBitmap ?: return
        val rawText = uiState.text.trim().ifEmpty { "CONFIDENTIAL" }
        val config = WatermarkConfig(
            type = WatermarkType.Text(
                content = rawText,
                fontSize = uiState.fontSizePt,
                rotation = uiState.angleDegrees,
                colorHex = uiState.colorHex,
            ),
            pattern = uiState.pattern,
            opacity = (uiState.opacityPercent / 100f).coerceIn(0.05f, 1.0f),
            applyToAllPages = true,
        )
        previewJob?.cancel()
        val owner = generation
        previewJob = taskTracker.launch(Dispatchers.Default) {
            var rendered: Bitmap? = null
            try {
                delay(75)
                if (bmp.isRecycled) return@launch
                rendered = pdfWatermarker.renderLivePreview(bmp, config)
                withContext(Dispatchers.Main) {
                    if (owner != generation) return@withContext
                    val previous = livePreviewBitmap
                    livePreviewBitmap = rendered
                    uiState = uiState.copy(previewBitmap = rendered)
                    rendered = null
                    previous?.takeUnless { it.isRecycled }?.recycle()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: RuntimeException) {
                android.util.Log.w("VeilFrame.PdfWatermark", "Preview rendering failed", error)
            } finally {
                rendered?.recycle()
            }
        }
    }

    private fun applyAndExport() {
        val uri = activePdfUri ?: return
        if (isApplying) return
        val config = getCurrentConfig()
        if (config == null) {
            Toast.makeText(activity, "Enter valid page numbers between 1 and $totalPages", Toast.LENGTH_LONG).show()
            return
        }
        val owner = generation
        isApplying = true
        uiState = uiState.copy(isApplying = true)

        taskTracker.launch(Dispatchers.IO) {
            var tempOut: File? = null
            try {
                val outputFile = File.createTempFile("watermarked_", ".pdf", activity.cacheDir)
                tempOut = outputFile
                val result = pdfWatermarker.addWatermark(
                    context = activity,
                    inputUri = uri,
                    outputUri = Uri.fromFile(outputFile),
                    config = config,
                )
                val complete = result.success && outputFile.isFile && outputFile.length() > 0L
                val outputBytes = if (complete && onSaveFileFromDiskRequest == null) outputFile.readBytes() else null

                withContext(Dispatchers.Main) {
                    if (owner != generation) {
                        outputFile.delete()
                        return@withContext
                    }
                    isApplying = false
                    uiState = uiState.copy(isApplying = false)
                    if (complete) {
                        val exportName = "${activePdfName.removeSuffix(".pdf")}_watermarked.pdf"
                        val diskSave = onSaveFileFromDiskRequest
                        if (diskSave != null) {
                            diskSave(outputFile, exportName)
                            tempOut = null
                        } else {
                            onSavePdfRequest(requireNotNull(outputBytes), exportName)
                        }
                    } else {
                        Toast.makeText(activity, result.errorMessage ?: "Failed to watermark document", Toast.LENGTH_LONG).show()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    if (owner == generation) {
                        isApplying = false
                        uiState = uiState.copy(isApplying = false)
                        Toast.makeText(activity, "Watermarking failed: ${e.message}", Toast.LENGTH_LONG).show()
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
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index != -1) return cursor.getString(index)
            }
        }
        return uri.lastPathSegment
    }
}
