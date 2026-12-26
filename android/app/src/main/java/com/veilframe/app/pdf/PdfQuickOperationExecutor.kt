package com.veilframe.app.pdf

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import com.veilframe.app.media.MotionGalleryPublisher
import com.veilframe.app.media.metadata.ImageDpiMetadata
import com.veilframe.app.pdf.operations.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Immutable, view-independent operations captured before dispatch to IO. */
internal sealed interface QuickPdfRequest {
    data class Merge(val uris: List<Uri>, val plan: List<MergePageItem>?, val inspected: List<MergeItem>? = null) : QuickPdfRequest
    data class SplitAll(val uri: Uri, val expectedPages: Int) : QuickPdfRequest
    data class SplitSelected(val uri: Uri, val pages: List<Int>) : QuickPdfRequest
    data class SplitRanges(val uri: Uri, val ranges: List<PageRange>) : QuickPdfRequest
    data class Delete(val uri: Uri, val pages: Set<Int>) : QuickPdfRequest
    data class Rotate(val uri: Uri, val pages: Set<Int>, val angle: RotationAngle) : QuickPdfRequest
    data class Reorder(val uri: Uri, val pages: List<Int>) : QuickPdfRequest
    data class Images(
        val uris: List<Uri>,
        val pageSize: PageSize = PageSize.A4,
        val quality: Int = 85,
        val dpi: Int = ImageDpiMetadata.DEFAULT_PDF_DPI,
    ) : QuickPdfRequest
    data class Compress(
        val uri: Uri,
        val quality: Int,
        val raster: Boolean,
        val targetSizeBytes: Long? = null,
    ) : QuickPdfRequest
    data class Lock(val uri: Uri, val options: PdfSecurityOptions) : QuickPdfRequest
    data class Metadata(val uri: Uri, val metadata: EditableMetadata) : QuickPdfRequest
    data class SignCanvas(val uri: Uri, val items: List<SignatureItemPlacement>) : QuickPdfRequest
    data class SignRelative(val uri: Uri, val bitmap: Bitmap, val pages: List<Int>,
        val x: Float, val y: Float, val scale: Float) : QuickPdfRequest
    data class Html(val input: String) : QuickPdfRequest
    data class Office(val uri: Uri, val name: String, val identity: OfficeSourceSnapshot.Identity,
        val savedPrint: Boolean) : QuickPdfRequest
    data class PdfImages(
        val uri: Uri,
        val expectedPages: Int,
        val format: ImageFormat = ImageFormat.WEBP,
        val dpi: Int = ImageDpiMetadata.DEFAULT_PDF_DPI,
        val pageNumbers: List<Int>? = null,
        val outputSize: PdfImageOutputSize = PdfImageOutputSize.Original,
        val saveIndividually: Boolean = false,
    ) : QuickPdfRequest
}

internal class PdfQuickOperationExecutor(private val context: Context, private val signer: PdfSigner) {
    private val merger by lazy { PdfMerger() }
    private val splitter by lazy { PdfSplitter() }
    private val organizer by lazy { PdfOrganizer() }
    private val rotator by lazy { PdfRotator() }
    private val compressor by lazy { PdfCompressor() }
    private val security by lazy { PdfSecurityManager() }
    private val metadataManager by lazy { PdfMetadataManager() }
    private val images by lazy { ImageConverter() }
    private val html by lazy { HtmlToPdfConverter() }
    private val office by lazy { OfficeConverter() }

    suspend fun execute(request: QuickPdfRequest, displayStem: String,
        expectedSourceHash: String? = null,
        onIndividualImagesSaved: (suspend (savedCount: Int, totalCount: Int, folderLabel: String) -> Unit)? = null,
        publish: suspend (Boolean, File, String, PdfQuickExportStage.Handoff) -> Unit) {
        val source = when (request) {
            is QuickPdfRequest.SplitAll -> request.uri
            is QuickPdfRequest.SplitSelected -> request.uri
            is QuickPdfRequest.SplitRanges -> request.uri
            is QuickPdfRequest.Delete -> request.uri
            is QuickPdfRequest.Rotate -> request.uri
            is QuickPdfRequest.Reorder -> request.uri
            is QuickPdfRequest.Compress -> request.uri
            is QuickPdfRequest.Lock -> request.uri
            is QuickPdfRequest.Metadata -> request.uri
            is QuickPdfRequest.SignCanvas -> request.uri
            is QuickPdfRequest.SignRelative -> request.uri
            is QuickPdfRequest.PdfImages -> request.uri
            else -> null
        }
        if (source == null) {
            executeVerified(request, displayStem, onIndividualImagesSaved, publish)
            return
        }
        val expected = requireNotNull(expectedSourceHash) { "Inspect the PDF again before exporting" }
        PdfExecutionSource.open(context, source, expected).use { snapshot ->
            val uri = snapshot.uri
            val verified = when (request) {
                is QuickPdfRequest.SplitAll -> request.copy(uri = uri)
                is QuickPdfRequest.SplitSelected -> request.copy(uri = uri)
                is QuickPdfRequest.SplitRanges -> request.copy(uri = uri)
                is QuickPdfRequest.Delete -> request.copy(uri = uri)
                is QuickPdfRequest.Rotate -> request.copy(uri = uri)
                is QuickPdfRequest.Reorder -> request.copy(uri = uri)
                is QuickPdfRequest.Compress -> request.copy(uri = uri)
                is QuickPdfRequest.Lock -> request.copy(uri = uri)
                is QuickPdfRequest.Metadata -> request.copy(uri = uri)
                is QuickPdfRequest.SignCanvas -> request.copy(uri = uri)
                is QuickPdfRequest.SignRelative -> request.copy(uri = uri)
                is QuickPdfRequest.PdfImages -> request.copy(uri = uri)
                else -> error("Unexpected verified operation")
            }
            executeVerified(verified, displayStem, onIndividualImagesSaved, publish)
        }
    }

    private suspend fun executeVerified(request: QuickPdfRequest, displayStem: String,
        onIndividualImagesSaved: (suspend (savedCount: Int, totalCount: Int, folderLabel: String) -> Unit)?,
        publish: suspend (Boolean, File, String, PdfQuickExportStage.Handoff) -> Unit) {
        val base = QuickPdfExportIntegrity.safeStem(displayStem)
        suspend fun pdf(name: String, generate: suspend (OutputStream) -> Unit) {
            PdfQuickExportStage.generateOwnedResult(context.cacheDir,{
                generate(it)
                true
            },{ it }) { _,success,file,handoff -> publish(success,file,name,handoff) }
        }
        suspend fun archive(name: String, expected: Int,
            generate: suspend (ZipOutputStream, QuickPdfExportIntegrity.Sequence) -> Int) {
            require(expected in 1..10_000) { "Unsupported archive entry count" }
            val file = File.createTempFile("quick_pdf_", ".zip", context.cacheDir)
            val handoff=PdfQuickExportStage.Handoff(true)
            try {
                val sequence = QuickPdfExportIntegrity.Sequence(expected)
                val reported = ZipOutputStream(file.outputStream().buffered()).use { generate(it, sequence) }
                sequence.requireComplete(reported)
                currentCoroutineContext().ensureActive()
                check(file.length() > 0) { "Archive is empty" }
                publish(true,file,name,handoff)
            } finally {
                if(!handoff.accepted) file.delete()
            }
        }
        when (request) {
            is QuickPdfRequest.Merge -> pdf("merged_document.pdf") {
                if (request.plan != null) merger.mergePageItems(context, request.plan, it).getOrThrow()
                else {
                    val items = requireNotNull(request.inspected) { "Inspect all merge sources before exporting" }
                    require(items.map { item -> item.uri } == request.uris && items.all { item -> item.sourceSha256 != null })
                    merger.mergeItems(context, items, it).getOrThrow()
                }
            }
            is QuickPdfRequest.SplitAll -> archive("${base}_split_pages.zip", request.expectedPages) { zip, sequence ->
                val result = splitter.splitAllPages(context, request.uri, outputCallback = { page, input ->
                    sequence.accept(page)
                    zip.putNextEntry(ZipEntry("${base}_page_$page.pdf"))
                    copyCancellable(input, zip)
                    zip.closeEntry()
                }).getOrThrow()
                check(result.totalPagesProcessed == request.expectedPages) { "Source page count changed" }
                result.totalFilesCreated
            }
            is QuickPdfRequest.SplitSelected -> pdf("${base}_split_selected.pdf") {
                val result = organizer.extractPagesAsPdf(context, request.uri, it, request.pages).getOrThrow()
                check(result.resultPageCount == request.pages.size) { "Incomplete page extraction" }
            }
            is QuickPdfRequest.SplitRanges -> {
                val expectedPages = request.ranges.sumOf { it.end.toLong() - it.start + 1L }
                require(expectedPages in 1..10_000) { "Split output page limit exceeded" }
                if (request.ranges.size == 1) {
                    pdf("${base}_split_part1.pdf") { output ->
                        val sequence = QuickPdfExportIntegrity.Sequence(1)
                        val result = splitter.splitByRanges(context, request.uri, request.ranges,
                            outputCallback = { part, input -> sequence.accept(part); copyCancellable(input, output) }).getOrThrow()
                        sequence.requireComplete(result.totalFilesCreated)
                        check(result.totalPagesProcessed.toLong() == expectedPages) { "Incomplete split" }
                    }
                } else {
                    archive("${base}_split_ranges.zip", request.ranges.size) { zip, sequence ->
                        val result = splitter.splitByRanges(context, request.uri, request.ranges,
                            outputCallback = { part, input ->
                                sequence.accept(part)
                                zip.putNextEntry(ZipEntry("${base}_part_$part.pdf"))
                                copyCancellable(input, zip)
                                zip.closeEntry()
                            }).getOrThrow()
                        check(result.totalPagesProcessed.toLong() == expectedPages) { "Incomplete split" }
                        result.totalFilesCreated
                    }
                }
            }
            is QuickPdfRequest.Delete -> pdf("${base}_pruned.pdf") {
                organizer.removePages(context, request.uri, it, request.pages).getOrThrow()
            }
            is QuickPdfRequest.Rotate -> pdf("${base}_rotated.pdf") {
                if (request.pages.isEmpty()) rotator.rotateAllPages(context, request.uri, it, request.angle).getOrThrow()
                else rotator.rotateSpecificPages(context, request.uri, it, request.pages.associateWith { request.angle }).getOrThrow()
            }
            is QuickPdfRequest.Reorder -> pdf("${base}_reordered.pdf") {
                val result = organizer.reorderPages(context, request.uri, it, request.pages).getOrThrow()
                check(result.resultPageCount == request.pages.size) { "Incomplete page reorder" }
            }
            is QuickPdfRequest.Images -> pdf("compiled_images.pdf") {
                images.imagesToPdf(
                    context = context,
                    imageUris = request.uris,
                    outputStream = it,
                    pageSize = request.pageSize,
                    quality = request.quality,
                    dpi = request.dpi,
                ).getOrThrow()
            }
            is QuickPdfRequest.Compress -> {
                val suffix = when {
                    request.raster -> "image_only"
                    request.targetSizeBytes != null -> "target_compressed"
                    else -> "compressed"
                }
                pdf("${base}_$suffix.pdf") {
                    when {
                        request.raster -> compressor.compressPdfRasterized(context, request.uri, it, request.quality).getOrThrow()
                        request.targetSizeBytes != null -> {
                            val res = compressor.compressPdfToTargetSizeStrict(
                                context, request.uri, it, request.targetSizeBytes
                            )
                            val err = res.exceptionOrNull()
                            if (err is TargetSizeNotReachedException) {
                                err.fallbackFile.delete()
                                val reqMb = String.format(java.util.Locale.US, "%.2f", request.targetSizeBytes / (1024.0 * 1024.0))
                                val bestMb = String.format(java.util.Locale.US, "%.2f", err.smallestAchievableSize / (1024.0 * 1024.0))
                                throw IllegalStateException(
                                    "Could not reach $reqMb MB. Smallest structure-preserving size is $bestMb MB."
                                )
                            }
                            res.getOrThrow()
                        }
                        else -> compressor.compressPdf(context, request.uri, it,
                            qualityPercent = qualitySliderToCompressionPercent(request.quality)).getOrThrow()
                    }
                }
            }
            is QuickPdfRequest.Lock -> pdf("${base}_locked.pdf") {
                security.encryptPdf(context, request.uri, it, request.options).getOrThrow()
            }
            is QuickPdfRequest.Metadata -> pdf("${base}_metadata.pdf") {
                metadataManager.updateMetadata(context, request.uri, it, request.metadata).getOrThrow()
            }
            is QuickPdfRequest.SignCanvas -> pdf("${base}_signed.pdf") {
                val result = signer.signPdfWithItems(request.uri, it, request.items)
                check(result.success) { result.errorMessage ?: "Signature export failed" }
            }
            is QuickPdfRequest.SignRelative -> pdf("${base}_signed.pdf") {
                val result = signer.addRelativeSignatureBitmaps(request.uri, it, request.bitmap,
                    request.pages, request.x, request.y, request.scale)
                check(result.success) { result.errorMessage ?: "Signature export failed" }
            }
            is QuickPdfRequest.Html -> pdf("html_document.pdf") {
                val input = request.input
                val content = if (!input.contains("<html", true) && !input.contains("<!doctype", true))
                    "<!DOCTYPE html><html><head><meta charset=\"UTF-8\"><style>body{font-family:sans-serif;padding:24px;line-height:1.6;color:#222;}</style></head><body>$input</body></html>"
                else input
                html.convertHtmlToPdf(context, content, it).getOrThrow()
            }
            is QuickPdfRequest.Office -> OfficeQuickExport.generateOwned(context,request.uri,request.name,
                request.identity,request.savedPrint,office) { file,handoff -> publish(true,file,"$base.pdf",handoff) }
            is QuickPdfRequest.PdfImages -> {
                val compressFmt = when (request.format) {
                    ImageFormat.PNG -> Bitmap.CompressFormat.PNG
                    ImageFormat.JPEG -> Bitmap.CompressFormat.JPEG
                    ImageFormat.WEBP -> Bitmap.CompressFormat.WEBP_LOSSY
                }
                val quality = when (request.format) {
                    ImageFormat.PNG -> 100
                    ImageFormat.JPEG -> 92
                    ImageFormat.WEBP -> 90
                }
                val selectedPages = request.pageNumbers
                val expectedCount = selectedPages?.size ?: request.expectedPages
                val sizeTag = when (val sz = request.outputSize) {
                    PdfImageOutputSize.Original -> ""
                    is PdfImageOutputSize.ScalePercent -> "_${sz.percent}pct"
                    is PdfImageOutputSize.MaxEdgePx -> "_max${sz.maxEdge}px"
                    is PdfImageOutputSize.CustomPx -> "_${sz.widthPx}x${sz.heightPx}"
                }
                if (request.saveIndividually) {
                    val tempDir = File(context.cacheDir, "pdf_img_export_${System.nanoTime()}").apply { mkdirs() }
                    try {
                        val savedCount = publishStagedImagesAtomically(
                            expectedCount = expectedCount,
                            stageAll = { emitFile ->
                                val rendered = images.pdfToImages(
                                    context = context,
                                    inputUri = request.uri,
                                    format = request.format,
                                    dpi = request.dpi,
                                    pageNumbers = selectedPages,
                                    outputSize = request.outputSize,
                                    outputCallback = { page, bitmap ->
                                        currentCoroutineContext().ensureActive()
                                        val outFile = File(tempDir, "${base}_page_${page}_${request.dpi}dpi$sizeTag.${request.format.extension}")
                                        var staged = false
                                        try {
                                            outFile.outputStream().buffered().use { fos ->
                                                check(bitmap.compress(compressFmt, quality, fos)) { "Could not encode page $page" }
                                            }
                                            ImageDpiMetadata.applyDpiToFile(outFile, request.format.extension, request.dpi)
                                            emitFile(outFile)
                                            staged = true
                                        } finally {
                                            if (!staged) outFile.delete()
                                        }
                                    },
                                ).getOrThrow()
                                rendered
                            },
                            publish = { file ->
                                val cc = currentCoroutineContext()
                                cc.ensureActive()
                                MotionGalleryPublisher.publishImage(context.contentResolver, file, request.format.mimeType) {
                                    cc.ensureActive()
                                }
                            },
                            rollback = { uri ->
                                check(context.contentResolver.delete(uri, null, null) >= 1) {
                                    "Could not delete incomplete gallery entry $uri"
                                }
                            },
                        )
                        onIndividualImagesSaved?.invoke(savedCount, expectedCount, "Pictures/VeilFrame")
                    } finally {
                        tempDir.deleteRecursively()
                    }
                } else {
                    archive("${base}_images_${request.format.extension}_${request.dpi}dpi$sizeTag.zip", expectedCount) { zip, sequence ->
                        var entryIndex = 0
                        images.pdfToImages(
                            context = context,
                            inputUri = request.uri,
                            format = request.format,
                            dpi = request.dpi,
                            pageNumbers = selectedPages,
                            outputSize = request.outputSize,
                            outputCallback = { page, bitmap ->
                                entryIndex++
                                sequence.accept(entryIndex)
                                currentCoroutineContext().ensureActive()
                                val entryName = "${base}_page_$page.${request.format.extension}"
                                val raw = java.io.ByteArrayOutputStream()
                                check(bitmap.compress(compressFmt, quality, raw)) { "Could not encode page $page" }
                                val encoded = ImageDpiMetadata.applyDpiToBytes(raw.toByteArray(), request.format.extension, request.dpi)
                                zip.putNextEntry(ZipEntry(entryName))
                                zip.write(encoded)
                                zip.closeEntry()
                            },
                        ).getOrThrow()
                    }
                }
            }
        }
    }

    private suspend fun copyCancellable(input: InputStream, output: OutputStream) {
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val n = input.read(buffer)
            if (n < 0) break
            check(n > 0) { "PDF part stream made no progress" }
            output.write(buffer, 0, n)
            total += n
        }
        check(total > 0) { "Empty PDF part" }
    }
}

/**
 * Two-phase gallery publish helper: renders and encodes every page before inserting the first
 * MediaStore entry, and rolls back every already-published entry if any later publish throws
 * (including [OutOfMemoryError] or [kotlinx.coroutines.CancellationException]).
 */
internal suspend fun <T : Any> publishStagedImagesAtomically(
    expectedCount: Int,
    stageAll: suspend (emitFile: (File) -> Unit) -> Int,
    publish: suspend (File) -> T,
    rollback: (T) -> Unit,
): Int {
    val stagedFiles = ArrayList<File>(expectedCount.coerceAtLeast(1))
    val rendered = stageAll { file -> stagedFiles += file }
    check(rendered == expectedCount && stagedFiles.size == expectedCount) {
        "Incomplete page export ($rendered of $expectedCount, staged ${stagedFiles.size})"
    }
    val published = ArrayList<T>(stagedFiles.size)
    try {
        for (file in stagedFiles) {
            currentCoroutineContext().ensureActive()
            published += publish(file)
        }
        return published.size
    } catch (failure: Throwable) {
        for (token in published.asReversed()) {
            try {
                rollback(token)
            } catch (cleanup: Throwable) {
                if (cleanup !== failure) failure.addSuppressed(cleanup)
            }
        }
        throw failure
    }
}
