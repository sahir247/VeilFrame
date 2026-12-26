package com.veilframe.app.pdf

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.core.graphics.createBitmap
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.veilframe.app.navigation.ToolWorkStateContract
import com.veilframe.app.pdf.operations.FlattenConfig
import com.veilframe.app.pdf.operations.OcrDpiUtil
import com.veilframe.app.pdf.operations.PdfActiveContentSanitizer
import com.veilframe.app.pdf.operations.PdfFlattener
import com.veilframe.app.pdf.operations.rasterPlacement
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
import java.io.IOException

/**
 * Screen-only PDF preview sizing and PDFium (`android.graphics.pdf.PdfRenderer`) page renderer.
 * Avoids `pdfbox-android` `PageDrawer` clip-path drops (`re W n`).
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

    fun renderPageWithPdfium(file: File, pageIndex: Int, maxEdgePx: Float = 1280f): Pair<Int, Bitmap> {
        var pfd: ParcelFileDescriptor? = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        var renderer: PdfRenderer? = null
        try {
            renderer = PdfRenderer(pfd!!)
            // PdfRenderer owns pfd once constructed.
            pfd = null
            val pageCount = renderer.pageCount
            if (pageCount <= 0) throw IOException("PDF contains no pages")
            val safeIndex = pageIndex.coerceIn(0, pageCount - 1)
            renderer.openPage(safeIndex).use { page ->
                val targetDpi = dpi(page.width.toFloat(), page.height.toFloat(), maxEdgePx)
                val scale = (targetDpi / 72f).coerceIn(0.25f, 3f)
                val bmpW = (page.width * scale).toInt().coerceAtLeast(1)
                val bmpH = (page.height * scale).toInt().coerceAtLeast(1)
                val bitmap = createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                return pageCount to bitmap
            }
        } finally {
            try { renderer?.close() } catch (_: Exception) {}
            try { pfd?.close() } catch (_: Exception) {}
        }
    }
}

/**
 * Controller orchestrating interactive AcroForm & annotation flattening with
 * real-time Before vs After PDFium visual comparison, full [FlattenConfig] toggles,
 * multi-page preview navigation, and Compose M3 Expressive UI.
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

    fun onSaveResult(success: Boolean) {
        if (success) {
            isSaved = true
        }
    }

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
                    onPrevPage = {
                        if (uiState.pageIndex > 0) {
                            uiState = uiState.copy(pageIndex = uiState.pageIndex - 1)
                            activePdfUri?.let(::renderLivePreviews)
                        }
                    },
                    onNextPage = {
                        if (uiState.pageIndex < uiState.pageCount - 1) {
                            uiState = uiState.copy(pageIndex = uiState.pageIndex + 1)
                            activePdfUri?.let(::renderLivePreviews)
                        }
                    },
                    onFlattenFormsChange = { enabled ->
                        val nextAnnots = if (!enabled) false else uiState.flattenAnnotations
                        val nextRaster = if (!enabled) false else uiState.rasterizeContent
                        uiState = uiState.copy(
                            flattenForms = enabled,
                            flattenAnnotations = nextAnnots,
                            rasterizeContent = nextRaster,
                        )
                        isSaved = false
                        activePdfUri?.let(::renderLivePreviews)
                    },
                    onFlattenAnnotationsChange = { enabled ->
                        val nextForms = if (enabled) true else uiState.flattenForms
                        val nextRaster = if (!enabled) false else uiState.rasterizeContent
                        uiState = uiState.copy(
                            flattenForms = nextForms,
                            flattenAnnotations = enabled,
                            rasterizeContent = nextRaster,
                        )
                        isSaved = false
                        activePdfUri?.let(::renderLivePreviews)
                    },
                    onRemoveJavaScriptChange = {
                        uiState = uiState.copy(removeJavaScript = it)
                        isSaved = false
                    },
                    onRemoveEmbeddedFilesChange = {
                        uiState = uiState.copy(removeEmbeddedFiles = it)
                        isSaved = false
                    },
                    onRasterizeContentChange = { enabled ->
                        uiState = uiState.copy(
                            rasterizeContent = enabled,
                            flattenForms = if (enabled) true else uiState.flattenForms,
                            flattenAnnotations = if (enabled) true else uiState.flattenAnnotations,
                        )
                        isSaved = false
                        activePdfUri?.let(::renderLivePreviews)
                    },
                    onExecuteFlatten = ::executeFlatten,
                )
            }
        }
    }

    private fun currentConfig(): FlattenConfig = FlattenConfig(
        flattenAnnotations = uiState.flattenAnnotations,
        flattenForms = uiState.flattenForms,
        removeJavaScript = uiState.removeJavaScript,
        removeEmbeddedFiles = uiState.removeEmbeddedFiles,
        rasterizeContent = uiState.rasterizeContent,
    )

    private fun executeFlatten() {
        val uri = activePdfUri ?: return
        if (isFlattening) return
        val config = currentConfig()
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
                    config = config,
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
        val requestedPage = uiState.pageIndex
        val config = currentConfig()
        uiState = uiState.copy(isLoadingPreview = true)

        previewJob = taskTracker.launch(Dispatchers.IO) {
            var before: Bitmap? = null
            var after: Bitmap? = null
            var sourceTemp: File? = null
            var afterTemp: File? = null
            var pageCount = 0
            var fields = 0
            var safePageIdx = 0
            try {
                val cacheDir = File(activity.cacheDir, "pdf_flatten_preview").apply { mkdirs() }
                sourceTemp = File.createTempFile("src_", ".pdf", cacheDir)
                afterTemp = File.createTempFile("after_", ".pdf", cacheDir)
                activity.contentResolver.openInputStream(uri)?.use { input ->
                    sourceTemp.outputStream().buffered().use { output -> input.copyTo(output) }
                } ?: throw IllegalStateException("Unable to open the selected PDF for preview")

                val (count, beforeBmp) = PdfFlattenPreviewSizing.renderPageWithPdfium(sourceTemp, requestedPage)
                pageCount = count
                safePageIdx = requestedPage.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
                before = beforeBmp

                PDDocument.load(sourceTemp, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
                    fields = doc.documentCatalog.getAcroForm(null)?.fields?.size ?: 0
                    requirePdfRewriteAllowed(doc)
                    if (config.flattenForms) {
                        pdfFlattener.flattenForms(doc)
                    }
                    coroutineContext.ensureActive()
                    if (config.flattenAnnotations) {
                        pdfFlattener.flattenPageAnnotations(doc, doc.getPage(safePageIdx))
                    }
                    if (config.rasterizeContent) {
                        val page = doc.getPage(safePageIdx)
                        val crop = page.cropBox
                        val (_, pageBmp) = PdfFlattenPreviewSizing.renderPageWithPdfium(
                            sourceTemp,
                            safePageIdx,
                            maxEdgePx = OcrDpiUtil.getSafeOcrDpi(crop.width, crop.height) * maxOf(crop.width, crop.height) / 72f,
                        )
                        try {
                            val imgXObj = com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory.createFromImage(doc, pageBmp)
                            com.tom_roush.pdfbox.pdmodel.PDPageContentStream(
                                doc, page,
                                com.tom_roush.pdfbox.pdmodel.PDPageContentStream.AppendMode.OVERWRITE,
                                true, true,
                            ).use { cs -> cs.drawImage(imgXObj, rasterPlacement(crop, page.rotation)) }
                            page.setAnnotations(emptyList())
                        } finally {
                            pageBmp.recycle()
                        }
                    }
                    PdfActiveContentSanitizer.remove(
                        doc,
                        javascript = config.removeJavaScript,
                        attachments = config.removeEmbeddedFiles,
                    )
                    afterTemp.outputStream().buffered().use { out -> doc.save(out) }
                }

                after = PdfFlattenPreviewSizing.renderPageWithPdfium(afterTemp, safePageIdx).second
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
                        meta = "$pageCount page${if (pageCount == 1) "" else "s"} • $fields form field${if (fields == 1) "" else "s"} detected",
                        pageIndex = safePageIdx,
                        pageCount = pageCount,
                        summary = if (fields > 0) {
                            "$fields interactive AcroForm field(s) detected. Enabled options will be applied to all pages on export."
                        } else {
                            "No form fields detected. Enabled annotation and sanitization options will be applied on export."
                        },
                        beforeBitmap = beforeBitmap,
                        afterBitmap = afterBitmap,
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
                sourceTemp?.delete()
                afterTemp?.delete()
                before?.takeUnless { it.isRecycled }?.recycle()
                after?.takeUnless { it.isRecycled }?.recycle()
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
