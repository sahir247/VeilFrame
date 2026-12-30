package com.veilframe.app.pdf

import android.graphics.Bitmap
import android.net.Uri
import android.view.View
import android.widget.ImageView
import androidx.activity.ComponentDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.mutableStateOf
import com.google.android.material.progressindicator.CircularProgressIndicator
import com.veilframe.app.R
import com.veilframe.app.pdf.operations.PageSize
import com.veilframe.app.pdf.ui.PdfThumbnailLoader
import com.veilframe.app.ui.compose.pdf.showPdfPagePreviewComposeDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class PdfPageComparison(val original: Bitmap, val sourceBytes: Long, val outputBytes: Long)
internal data class PdfPagePreviewResult(
    val bitmap: Bitmap?,
    val comparison: PdfPageComparison? = null,
    val error: String? = null,
)

/** Main-thread request identity, independent of the current document identity. */
internal class PdfPreviewRequestGate {
    private var generation = 0L
    fun next(): Long = ++generation
    fun isCurrent(request: Long): Boolean = request == generation
}

/** Owns quick-tool preview requests and dialog lifetime; views never own cached bitmaps. */
internal class PdfQuickPagePreviews(
    private val activity: AppCompatActivity,
    private val scope: CoroutineScope,
    private val thumbnails: PdfThumbnailLoader
) {
    private val signatureGate = PdfPreviewRequestGate()
    private var signatureJob: Job? = null
    private var dialogJob: Job? = null
    private var dialog: ComponentDialog? = null

    fun invalidate() {
        signatureGate.next()
        signatureJob?.cancel()
        signatureJob = null
        dismissDialog()
    }

    fun clearSignature() {
        signatureGate.next()
        signatureJob?.cancel()
        signatureJob = null
    }

    fun loadSignatureBitmap(
        uri: Uri,
        pageIndex: Int,
        onResult: (Bitmap?) -> Unit,
    ) {
        val request = signatureGate.next()
        signatureJob?.cancel()
        signatureJob = scope.launch(Dispatchers.Main) {
            val bitmap = thumbnails.loadPageThumbnail(uri, pageIndex, 600, useCache = false)
            if (!signatureGate.isCurrent(request)) return@launch
            onResult(bitmap)
        }
    }

    fun clearSignature(image: ImageView, loading: CircularProgressIndicator) {
        signatureGate.next()
        signatureJob?.cancel()
        signatureJob = null
        loading.visibility = View.GONE
        image.setImageResource(R.drawable.ic_pdf_file)
    }

    fun showSignature(uri: Uri, pageIndex: Int, image: ImageView, loading: CircularProgressIndicator) {
        val request = signatureGate.next()
        signatureJob?.cancel()
        image.setImageDrawable(null)
        loading.visibility = View.VISIBLE
        signatureJob = scope.launch(Dispatchers.Main) {
            val bitmap = thumbnails.loadPageThumbnail(uri, pageIndex, 600, useCache = false)
            if (!signatureGate.isCurrent(request)) return@launch
            loading.visibility = View.GONE
            if (bitmap != null) image.setImageBitmap(bitmap)
            else image.setImageResource(R.drawable.ic_pdf_file)
        }
    }

    private fun dismissDialog() {
        dialogJob?.cancel()
        dialogJob = null
        val previous = dialog
        dialog = null
        previous?.dismiss()
    }

    fun showDialog(uri: Uri, pageIndex: Int, rotationDegrees: Int = 0) =
        show(activity.getString(R.string.pdf_preview_page_title, pageIndex + 1)) {
            thumbnails.loadPageThumbnail(uri, pageIndex, 1080, useCache = false, rotationDegrees = rotationDegrees)
        }

    fun showImage(
        uri: Uri, title: String, expectedHash: String?, paper: PageSize?,
        onPreviewed: (String) -> Unit,
    ) {
        val label = if (paper == null) title else activity.getString(R.string.vf_pdf_layout_preview, title)
        show(label) {
            var hash: String? = null
            val image = thumbnails.loadImagePreview(uri, expectedHash, 1440, paper) { hash = it }
            // Resumption and publication both happen on Main. Cancelled dialogs
            // cannot update the identity of a later selection.
            if (image != null) hash?.let(onPreviewed)
            image
        }
    }

    fun showGeneratedFirstPage(load: suspend () -> Bitmap?) =
        show(activity.getString(R.string.vf_pdf_preview_output_first), load)

    fun showCompression(
        executor: PdfQuickOperationExecutor,
        request: QuickPdfRequest.Compress,
        expectedSourceHash: String,
    ) = showResult(activity.getString(R.string.vf_pdf_compare_page_one)) {
        withContext(Dispatchers.IO) {
            var preview = PdfPagePreviewResult(null)
            executor.previewCompression(request, expectedSourceHash) { source, sourceBytes, output ->
                val original = thumbnails.loadPageThumbnail(source, 0, 1080, useCache = false)
                    ?: return@previewCompression
                val compressed = thumbnails.loadPageThumbnail(Uri.fromFile(output), 0, 1080, useCache = false)
                    ?: return@previewCompression
                preview = PdfPagePreviewResult(compressed, PdfPageComparison(original, sourceBytes, output.length()))
            }
            preview
        }
    }

    private fun show(title: String, load: suspend () -> Bitmap?) =
        showResult(title) { PdfPagePreviewResult(load()) }

    private fun showResult(title: String, load: suspend () -> PdfPagePreviewResult) {
        dismissDialog()
        if (activity.isFinishing || activity.isDestroyed) return
        val result = mutableStateOf<PdfPagePreviewResult?>(null)
        lateinit var current: ComponentDialog
        current = showPdfPagePreviewComposeDialog(
            activity = activity,
            title = title,
            resultState = result,
            onDismissed = {
                if (dialog === current) {
                    dialog = null
                    dialogJob?.cancel()
                    dialogJob = null
                }
                result.value = null
            },
        )
        dialog = current
        dialogJob = scope.launch(Dispatchers.Main) {
            val loaded = try {
                load()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                PdfPagePreviewResult(null, error = (failure as? IllegalStateException)?.message)
            }
            if (dialog !== current || !current.isShowing) return@launch
            result.value = loaded
        }
    }
}
