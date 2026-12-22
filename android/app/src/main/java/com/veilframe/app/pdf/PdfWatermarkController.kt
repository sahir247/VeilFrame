package com.veilframe.app.pdf

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.rendering.PDFRenderer
import com.veilframe.app.navigation.ToolWorkStateContract
import com.veilframe.app.pdf.operations.PdfWatermarker
import com.veilframe.app.pdf.operations.WatermarkConfig
import com.veilframe.app.pdf.operations.WatermarkFillPattern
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
 * Controller orchestrating live interactive PDF watermarking, multi-angle security mesh,
 * real-time opacity/angle/font-size controls, and Compose M3 Expressive UI.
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

    override fun hasPickedMedia(): Boolean = activePdfUri != null
    override fun hasUnsavedWork(): Boolean = activePdfUri != null && !isSaved
    override val isProcessing: Boolean get() = isApplying

    override fun discardAndReleaseAllResources() {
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
                        triggerLivePreviewUpdate()
                    },
                    onOpacityChange = {
                        uiState = uiState.copy(opacityPercent = it)
                        triggerLivePreviewUpdate()
                    },
                    onAngleChange = {
                        uiState = uiState.copy(angleDegrees = it)
                        triggerLivePreviewUpdate()
                    },
                    onFontSizeChange = {
                        uiState = uiState.copy(fontSizePt = it)
                        triggerLivePreviewUpdate()
                    },
                    onPatternChange = {
                        uiState = uiState.copy(pattern = it)
                        triggerLivePreviewUpdate()
                    },
                    onApplyAndExport = ::applyAndExport,
                )
            }
        }
    }

    fun onPdfSelected(uri: Uri) {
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
            previewBitmap = null,
            isLoadingPreview = true,
            isApplying = false,
        )
        oldLive?.takeUnless { it.isRecycled }?.recycle()
        oldBase?.takeUnless { it.isRecycled }?.recycle()
        renderBasePagePreview(uri)
    }

    private fun renderBasePagePreview(uri: Uri) {
        taskTracker.launch(Dispatchers.IO) {
            try {
                val preview = activity.contentResolver.openInputStream(uri)?.use { stream ->
                    PDDocument.load(stream).use { document ->
                        val pageCount = document.numberOfPages
                        require(pageCount > 0) { "PDF contains no pages" }
                        val box = document.getPage(0).mediaBox
                        val dpi = PdfFlattenPreviewSizing.dpi(box.width, box.height)
                        pageCount to PDFRenderer(document).renderImageWithDPI(0, dpi)
                    }
                } ?: throw java.io.IOException("Unable to open PDF for preview")

                val (pageCount, bitmap) = preview
                var displayed = false
                try {
                    withContext(Dispatchers.Main) {
                        totalPages = pageCount
                        basePageBitmap = bitmap
                        displayed = true
                        uiState = uiState.copy(
                            meta = "$pageCount pages • Page 1 preview ready",
                            pageIndicator = "PAGE 1 OF $pageCount",
                            isLoadingPreview = false,
                        )
                        triggerLivePreviewUpdate()
                    }
                } finally {
                    if (!displayed) bitmap.recycle()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    uiState = uiState.copy(
                        meta = "Failed to render preview: ${e.message}",
                        isLoadingPreview = false,
                    )
                }
            }
        }
    }

    private fun getCurrentConfig(): WatermarkConfig {
        val rawText = uiState.text.trim()
        val content = rawText.ifEmpty { "CONFIDENTIAL" }
        return WatermarkConfig(
            type = WatermarkType.Text(
                content = content,
                fontSize = uiState.fontSizePt,
                rotation = uiState.angleDegrees,
                colorHex = Color.DKGRAY,
            ),
            pattern = uiState.pattern,
            opacity = (uiState.opacityPercent / 100f).coerceIn(0.05f, 1.0f),
            applyToAllPages = true,
        )
    }

    private fun triggerLivePreviewUpdate() {
        val bmp = basePageBitmap ?: return
        val config = getCurrentConfig()
        previewJob?.cancel()
        previewJob = taskTracker.launch(Dispatchers.Default) {
            var rendered: Bitmap? = null
            try {
                delay(75)
                if (bmp.isRecycled) return@launch
                rendered = pdfWatermarker.renderLivePreview(bmp, config)
                withContext(Dispatchers.Main) {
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
        isApplying = true
        uiState = uiState.copy(isApplying = true)
        val config = getCurrentConfig()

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
                        isSaved = true
                    } else {
                        Toast.makeText(activity, result.errorMessage ?: "Failed to watermark document", Toast.LENGTH_LONG).show()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    isApplying = false
                    uiState = uiState.copy(isApplying = false)
                    Toast.makeText(activity, "Watermarking failed: ${e.message}", Toast.LENGTH_LONG).show()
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
