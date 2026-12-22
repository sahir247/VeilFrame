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
import com.tom_roush.pdfbox.rendering.PDFRenderer
import com.veilframe.app.navigation.ToolWorkStateContract
import com.veilframe.app.pdf.operations.FlattenConfig
import com.veilframe.app.pdf.operations.PdfActiveContentSanitizer
import com.veilframe.app.pdf.operations.PdfFlattener
import com.veilframe.app.pdf.operations.requirePdfRewriteAllowed
import com.veilframe.app.ui.compose.pdf.PdfFlattenComposeScreen
import com.veilframe.app.ui.compose.pdf.PdfFlattenUiState
import com.veilframe.app.ui.compose.theme.VeilFrameExpressiveTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Screen-only PDF flatten preview scale. PDF points are converted to pixels via DPI / 72.
 * The maximum scale prevents tiny pages looking poor while the edge cap prevents huge previews.
 */
internal object PdfFlattenPreviewSizing {
    fun dpi(pageWidthPoints: Float, pageHeightPoints: Float, maxEdgePx: Float = 1280f): Float {
        require(
            pageWidthPoints.isFinite() && pageHeightPoints.isFinite() && maxEdgePx.isFinite() &&
                    pageWidthPoints > 0f && pageHeightPoints > 0f && maxEdgePx in 1f..4096f,
        ) { "Invalid preview dimensions" }
        val scale = minOf(1.5f, maxEdgePx / pageWidthPoints, maxEdgePx / pageHeightPoints)
        return scale * 72f
    }
}

/**
 * Controller orchestrating interactive AcroForm & annotation flattening with
 * real-time Before vs After live visual comparison and Compose M3 Expressive UI.
 */
class PdfFlattenController(
    private val activity: AppCompatActivity,
    private val composeView: ComposeView,
    private val scope: CoroutineScope,
    private val onPickPdfRequest: () -> Unit,
    private val onSavePdfRequest: (File, String) -> Unit,
    private val onNavigateBack: () -> Unit,
) : ToolWorkStateContract {

    private val taskTracker = PdfTaskTracker(scope)
    private val pdfFlattener by lazy { PdfFlattener() }

    private var uiState by mutableStateOf(PdfFlattenUiState())
    private var activePdfUri: Uri? = null
    private var activePdfName: String = "document.pdf"
    private var beforeBitmap: Bitmap? = null
    private var afterBitmap: Bitmap? = null
    private var previewJob: Job? = null
    private var isFlattening: Boolean = false
    private var isSaved: Boolean = false
    private var generation: Long = 0

    override fun hasPickedMedia(): Boolean = activePdfUri != null
    override fun hasUnsavedWork(): Boolean = activePdfUri != null && !isSaved
    override val isProcessing: Boolean get() = isFlattening

    override fun discardAndReleaseAllResources() {
        generation++
        taskTracker.cancelAll()
        previewJob?.cancel()
        val oldBefore = beforeBitmap
        val oldAfter = afterBitmap
        beforeBitmap = null
        afterBitmap = null
        uiState = PdfFlattenUiState()
        oldBefore?.takeUnless { it.isRecycled }?.recycle()
        oldAfter?.takeUnless { it.isRecycled }?.recycle()
        activePdfUri = null
        activePdfName = "document.pdf"
        isFlattening = false
        isSaved = false
    }

    fun init() {
        composeView.setContent {
            VeilFrameExpressiveTheme(context = activity) {
                PdfFlattenComposeScreen(
                    state = uiState,
                    onBack = onNavigateBack,
                    onReset = ::discardAndReleaseAllResources,
                    onPickPdf = onPickPdfRequest,
                    onToggleShowAfter = { showAfter -> uiState = uiState.copy(showAfter = showAfter) },
                    onExecuteFlatten = ::executeFlatten,
                )
            }
        }
    }

    private fun executeFlatten() {
        val uri = activePdfUri ?: return
        if (isFlattening) return
        val owner = ++generation
        previewJob?.cancel()
        val sourceName = activePdfName
        isFlattening = true
        uiState = uiState.copy(isLoadingPreview = false, isFlattening = true)

        taskTracker.launch(Dispatchers.IO) {
            var tempOutFile: File? = null
            try {
                val cacheDir = File(activity.cacheDir, "pdf_flatten_temp").apply { mkdirs() }
                val outputFile = File.createTempFile("flattened_", ".pdf", cacheDir)
                tempOutFile = outputFile
                val result = pdfFlattener.flattenPdf(
                    context = activity,
                    inputUri = uri,
                    outputUri = Uri.fromFile(outputFile),
                    config = FlattenConfig(
                        flattenAnnotations = true,
                        flattenForms = true,
                        removeJavaScript = true,
                        removeEmbeddedFiles = false,
                    ),
                )
                val flattenedFile = outputFile.takeIf { result.success && it.isFile && it.length() > 0L }

                withContext(Dispatchers.Main) {
                    if (owner != generation || activePdfUri != uri) return@withContext
                    isFlattening = false
                    uiState = uiState.copy(isFlattening = false)
                    if (flattenedFile != null) {
                        val exportName = "${sourceName.removeSuffix(".pdf")}_flattened.pdf"
                        onSavePdfRequest(flattenedFile, exportName)
                        tempOutFile = null
                    } else {
                        Toast.makeText(activity, result.errorMessage ?: "Failed to flatten PDF", Toast.LENGTH_LONG)
                            .show()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    if (owner != generation || activePdfUri != uri) return@withContext
                    isFlattening = false
                    uiState = uiState.copy(isFlattening = false)
                    Toast.makeText(activity, "Flatten failed: ${e.message}", Toast.LENGTH_LONG).show()
                }
            } finally {
                tempOutFile?.delete()
            }
        }
    }

    fun onPdfSelected(uri: Uri) {
        generation++
        taskTracker.cancelAll()
        previewJob = null
        val oldBefore = beforeBitmap
        val oldAfter = afterBitmap
        beforeBitmap = null
        afterBitmap = null
        isFlattening = false
        activePdfUri = uri
        activePdfName = queryPdfDisplayName(uri) ?: "document.pdf"
        isSaved = false
        uiState = PdfFlattenUiState(
            hasDocument = true,
            fileName = activePdfName,
            meta = "Inspecting form fields and annotations…",
            isLoadingPreview = true,
        )
        oldBefore?.takeUnless { it.isRecycled }?.recycle()
        oldAfter?.takeUnless { it.isRecycled }?.recycle()
        renderLivePreviews(uri)
    }

    private fun renderLivePreviews(uri: Uri) {
        previewJob?.cancel()
        val owner = generation
        previewJob = taskTracker.launch(Dispatchers.IO) {
            var before: Bitmap? = null
            var after: Bitmap? = null
            var pageCount = 0
            var fields = 0
            try {
                val document = activity.contentResolver.openInputStream(uri)?.use {
                    PDDocument.load(it, MemoryUsageSetting.setupTempFileOnly())
                } ?: throw IllegalStateException("Unable to open the selected PDF for preview")

                document.use { doc ->
                    pageCount = doc.numberOfPages
                    check(pageCount > 0) { "PDF has no pages to preview" }
                    fields = doc.documentCatalog.getAcroForm(null)?.fields?.size ?: 0
                    val renderer = PDFRenderer(doc)
                    val pageBox = doc.getPage(0).cropBox
                    val previewDpi = PdfFlattenPreviewSizing.dpi(pageBox.width, pageBox.height)
                    before = renderer.renderImageWithDPI(0, previewDpi)

                    requirePdfRewriteAllowed(doc)
                    pdfFlattener.flattenForms(doc)
                    coroutineContext.ensureActive()
                    pdfFlattener.flattenPageAnnotations(doc, doc.getPage(0))
                    PdfActiveContentSanitizer.remove(doc, javascript = true, attachments = false)
                    after = PDFRenderer(doc).renderImageWithDPI(0, previewDpi)
                }

                coroutineContext.ensureActive()
                withContext(Dispatchers.Main) {
                    if (owner != generation || activePdfUri != uri) return@withContext
                    val oldBefore = beforeBitmap
                    val oldAfter = afterBitmap
                    beforeBitmap = before
                    afterBitmap = after
                    before = null
                    after = null
                    uiState = uiState.copy(
                        meta = "$pageCount pages • $fields form fields detected",
                        summary = if (fields > 0) {
                            "$fields interactive AcroForm fields detected. Flattening will bake them permanently into page streams."
                        } else {
                            "No form fields detected. Annotations and markups will be permanently flattened."
                        },
                        beforeBitmap = beforeBitmap,
                        afterBitmap = afterBitmap,
                        showAfter = false,
                        isLoadingPreview = false,
                    )
                    oldBefore?.takeUnless { it.isRecycled }?.recycle()
                    oldAfter?.takeUnless { it.isRecycled }?.recycle()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    if (owner != generation || activePdfUri != uri) return@withContext
                    uiState = uiState.copy(
                        meta = "Error rendering preview: ${e.message}",
                        isLoadingPreview = false,
                    )
                }
            } finally {
                before?.takeUnless { it.isRecycled }?.recycle()
                after?.takeUnless { it.isRecycled }?.recycle()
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
