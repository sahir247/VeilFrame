package com.veilframe.app.document

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.util.AtomicFile
import android.util.Log
import com.veilframe.app.cv.document.DocumentScanner
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.Closeable
import java.util.UUID
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale

/** Keep replaced files readable if writing/encoding fails or the process dies. */
private val isWindowsHost: Boolean =
    System.getProperty("os.name").orEmpty().startsWith("Windows", ignoreCase = true)

private inline fun writeSessionFileAtomically(file: File, writer: (FileOutputStream) -> Unit) {
    if (isWindowsHost) {
        // AtomicFile.finishWrite relies on POSIX rename(2); on Windows NTFS File.renameTo refuses
        // to replace an existing manifest.json. Use fsync + Files.move(ATOMIC_MOVE) on Windows JVM
        // while keeping AtomicFile (.bak crash recovery + fsync) untouched on Android and Linux.
        val parent = file.parentFile ?: File(".")
        val temp = File.createTempFile("${file.name}.", ".tmp", parent)
        try {
            FileOutputStream(temp).use { stream ->
                writer(stream)
                stream.flush()
                stream.fd.sync()
            }
            val target = file.toPath()
            try {
                java.nio.file.Files.move(
                    temp.toPath(),
                    target,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                java.nio.file.Files.move(
                    temp.toPath(),
                    target,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                )
            }
        } catch (failure: Throwable) {
            temp.delete()
            throw failure
        }
        return
    }
    val atomic = AtomicFile(file)
    val stream = atomic.startWrite()
    try {
        writer(stream)
        atomic.finishWrite(stream)
    } catch (failure: Throwable) {
        atomic.failWrite(stream)
        throw failure
    }
}

/** Session manifests and caches may reference only nonempty files inside the owning directory. */
private fun ownedSessionFile(sessionDir: File, path: String): File? {
    if (path.isBlank()) return null
    val file = File(path).canonicalFile
    return file.takeIf { it.parentFile == sessionDir.canonicalFile && it.isFile && it.length() > 0L }
}

private fun isValidPageIdentity(id: String): Boolean =
    id.isNotBlank() && id.none { it == '/' || it == '\\' || it.code < 32 || it.code == 127 }

/** Validates the editor's ordered TL/TR/BR/BL boundary, not an auto-reordered polygon. */
internal fun isValidDocumentCrop(points: List<org.opencv.core.Point>, width: Int, height: Int): Boolean {
    if (width < 2 || height < 2 || points.size != 4 ||
        points.any { !it.x.isFinite() || !it.y.isFinite() ||
            it.x < 0.0 || it.y < 0.0 || it.x > width || it.y > height }) return false
    for (i in points.indices) {
        val a = points[i]
        val b = points[(i + 1) % 4]
        val c = points[(i + 2) % 4]
        val dx = b.x - a.x
        val dy = b.y - a.y
        if (dx * dx + dy * dy < 4.0 || dx * (c.y - b.y) - dy * (c.x - b.x) <= 1.0) return false
    }
    return true
}

/** Borrowed cached image or temporary export decode with explicit ownership. */
internal class ExportPageBitmap(val bitmap: Bitmap, private val temporary: Boolean) : Closeable {
    override fun close() {
        if (temporary && !bitmap.isRecycled) bitmap.recycle()
    }
}

/**
 * Single scanned page inside a multi-page document scanning session with disk persistence.
 */
data class ScannedPage(
    val id: String = UUID.randomUUID().toString(),
    val sourceUri: Uri? = null,
    var originalImagePath: String = "",
    val importedSourcePixels: Long = 0L,
    var processedImagePath: String? = null,
    var thumbnailPath: String? = null,
    var rotationDegrees: Int = 0,
    var mode: DocumentScanner.DocumentMode = DocumentScanner.DocumentMode.ORIGINAL,
    var corners: List<org.opencv.core.Point>? = null,
    var exposureStops: Double = 0.0,
    var contrast: Double = 1.0,
    var saturation: Double = 1.0,
    var adjustSharpen: Double = 0.0,
    var adjustDenoise: Double = 0.0,
    var generalUnblurApplied: Boolean = false,
    var deepUnblurApplied: Boolean = false,
    var warmth: Double = 0.0,
    var filterPreset: String = "None",
    var watermarkText: String = "",
    var watermarkPosition: String = "bottom-right",
    var watermarkSize: Int = 28,
    var watermarkColor: String = "#80FFFFFF",
    var watermarkOpacity: Float = 0.6f,
    var watermarkFont: String = "Sans-Serif",
    // Revision counter to discard stale async render jobs
    var editVersion: Long = 0L,
    // Old previews may remain visible; they must not be exported as current edits.
    @Transient var renderedVersion: Long = editVersion,
    @Transient var persistedRenderVersion: Long = editVersion,
    // Transient in-memory cached bitmaps for smooth rendering
    @Transient var originalBitmapCache: Bitmap? = null,
    @Transient var processedBitmapCache: Bitmap? = null,
    @Transient var thumbnailBitmapCache: Bitmap? = null
) {
    /** Atomically commit edit settings from a successfully rendered detached candidate (S06). */
    internal fun applyCommittedEditsFrom(candidate: ScannedPage) {
        rotationDegrees = candidate.rotationDegrees
        mode = candidate.mode
        corners = candidate.corners?.map { org.opencv.core.Point(it.x, it.y) }
        exposureStops = candidate.exposureStops
        contrast = candidate.contrast
        saturation = candidate.saturation
        adjustSharpen = candidate.adjustSharpen
        adjustDenoise = candidate.adjustDenoise
        generalUnblurApplied = candidate.generalUnblurApplied
        deepUnblurApplied = candidate.deepUnblurApplied
        warmth = candidate.warmth
        filterPreset = candidate.filterPreset
        watermarkText = candidate.watermarkText
        watermarkPosition = candidate.watermarkPosition
        watermarkSize = candidate.watermarkSize
        watermarkColor = candidate.watermarkColor
        watermarkOpacity = candidate.watermarkOpacity
        watermarkFont = candidate.watermarkFont
        editVersion++
    }

    /** Mark old preview and persisted pixels stale before a debounced render can begin. */
    internal fun stageWatermarkText(text: String): Long? {
        if (watermarkText == text) return null
        watermarkText = text
        return ++editVersion
    }

    var appliedQuad: List<org.opencv.core.Point>?
        get() = corners
        set(value) { corners = value }

    var appliedFilter: String
        get() = mode.name
        set(value) {
            mode = try {
                DocumentScanner.DocumentMode.valueOf(value)
            } catch (_: Throwable) {
                DocumentScanner.DocumentMode.ORIGINAL
            }
        }

    /**
     * Export without filling this page's persistent full-resolution bitmap caches.
     * A temporary bitmap must be closed by the export after it finishes with that page.
     * Already-cached UI bitmaps are borrowed and are never recycled by the export.
     */
    internal fun openBitmapForExport(context: Context): ExportPageBitmap? {
        if (renderedVersion == editVersion) {
            processedBitmapCache?.takeUnless { it.isRecycled }?.let {
                return ExportPageBitmap(it, temporary = false)
            }
        }
        if (persistedRenderVersion == editVersion) {
            processedImagePath?.takeIf { File(it).isFile }?.let { path ->
                BitmapFactory.decodeFile(path)?.let { return ExportPageBitmap(it, temporary = true) }
            }
        }

        // Render using a detached page object. Native rendering may decode the original,
        // but that decode is retained only by the detached object and freed in finally.
        val borrowedOriginal = originalBitmapCache?.takeUnless { it.isRecycled }
        val copyForExport = copy(
            originalBitmapCache = if (originalImagePath.isNotEmpty() && File(originalImagePath).isFile) {
                null
            } else borrowedOriginal,
            processedBitmapCache = null,
            thumbnailBitmapCache = null
        )
        return try {
            val rendered = copyForExport.render(context, updateCaches = false)
            if (rendered != null) {
                ExportPageBitmap(rendered, temporary = rendered !== borrowedOriginal)
            } else {
                throw java.io.IOException("Could not render current page edits")
            }
        } finally {
            copyForExport.originalBitmapCache?.takeIf { it !== borrowedOriginal && !it.isRecycled }?.recycle()
        }
    }

    fun getDisplayBitmap(context: Context): Bitmap? {
        if (processedBitmapCache != null && !processedBitmapCache!!.isRecycled) {
            return processedBitmapCache
        }
        if (processedImagePath != null && File(processedImagePath!!).exists()) {
            processedBitmapCache = BitmapFactory.decodeFile(processedImagePath)
            return processedBitmapCache
        }
        val rendered = render(context)
        if (rendered != null) {
            return rendered
        }
        return getOriginalBitmap(context)
    }

    fun getOriginalBitmap(context: Context): Bitmap? {
        if (originalBitmapCache != null && !originalBitmapCache!!.isRecycled) {
            return originalBitmapCache
        }
        if (originalImagePath.isNotEmpty() && File(originalImagePath).exists()) {
            originalBitmapCache = BitmapFactory.decodeFile(originalImagePath)
            return originalBitmapCache
        }
        return null
    }

    /**
     * Deterministic, non-destructive render pipeline.
     * Starts from the immutable original image and executes:
     * 1. Perspective warp crop (if valid 4 corners exist in original coordinates)
     * 2. Output rotation
     * 3. Document enhancement mode (ENHANCED, BLACK_AND_WHITE, GRAYSCALE, etc.)
     * 4. Fine adjustments (exposure, contrast, saturation, sharpen, denoise)
     */
    fun updateCaches(resultBmp: Bitmap) {
        processedBitmapCache = resultBmp
        renderedVersion = editVersion
        val maxThumbDim = 200
        val scale = (maxThumbDim.toFloat() / resultBmp.width.coerceAtLeast(resultBmp.height)).coerceAtMost(1f)
        val thumbW = (resultBmp.width * scale).toInt().coerceAtLeast(1)
        val thumbH = (resultBmp.height * scale).toInt().coerceAtLeast(1)
        thumbnailBitmapCache = resultBmp.scale(thumbW, thumbH)
    }

    fun render(
        context: Context,
        cvContext: com.veilframe.app.cv.core.CvContext? = null,
        updateCaches: Boolean = true
    ): Bitmap? {
        val orig = getOriginalBitmap(context) ?: return null
        var currentMat = com.veilframe.app.cv.core.BitmapBridge.toMat(orig)
        var pendingBitmap: Bitmap? = null
        try {
            cvContext?.ensureActive()

            // 1. Perspective Warp Crop (if 4 corners specified in original image coordinates)
            val quad = corners
            if (quad != null) {
                require(isValidDocumentCrop(quad, orig.width, orig.height)) {
                    "Invalid document crop: corners must form a convex, non-crossing boundary"
                }
                // The crop editor's selected coordinates are authoritative. Do not
                // silently nudge them with subpixel detection or rotate after warping.
                val warped = com.veilframe.app.cv.geometry.PerspectiveCorrector.correct(
                    currentMat, quad, refineSubPix = false, autoSkewCorrection = false
                )
                if (warped.empty()) {
                    warped.release()
                    throw java.io.IOException("Perspective correction returned no image")
                }
                currentMat.release()
                currentMat = warped
            }
            cvContext?.ensureActive()

            // 2. Rotation
            val rotAngle = (rotationDegrees % 360 + 360) % 360
            if (rotAngle != 0) {
                val rotCode = when (rotAngle) {
                    90 -> org.opencv.core.Core.ROTATE_90_CLOCKWISE
                    180 -> org.opencv.core.Core.ROTATE_180
                    270 -> org.opencv.core.Core.ROTATE_90_COUNTERCLOCKWISE
                    else -> null
                }
                if (rotCode != null) {
                    val rotMat = org.opencv.core.Mat()
                    org.opencv.core.Core.rotate(currentMat, rotMat, rotCode)
                    currentMat.release()
                    currentMat = rotMat
                }
            }
            cvContext?.ensureActive()

            // 2b. Optional single-page neural Deep Unblur (before general unblur & enhancement).
            if (deepUnblurApplied) {
                val preBmp = com.veilframe.app.cv.core.BitmapBridge.toBitmap(currentMat)
                val deblurredBmp = try {
                    com.veilframe.app.cv.document.DocumentDeepDeblurEngine.deblurBlocking(
                        context = context,
                        source = preBmp,
                        checkpoint = { cvContext?.ensureActive() },
                    ).getOrThrow()
                } finally {
                    if (!preBmp.isRecycled) preBmp.recycle()
                }
                val deblurredMat = try {
                    com.veilframe.app.cv.core.BitmapBridge.toMat(deblurredBmp)
                } finally {
                    if (!deblurredBmp.isRecycled) deblurredBmp.recycle()
                }
                currentMat.release()
                currentMat = deblurredMat
            }
            cvContext?.ensureActive()

            // 2c. Primary general-purpose blur-adaptive unblur (fast OpenCV path, works on any filter).
            if (generalUnblurApplied && mode != DocumentScanner.DocumentMode.SHARP_TEXT) {
                val unblurred = com.veilframe.app.cv.document.DocumentPostProcessor.applyAdaptiveUnblur(
                    src = currentMat,
                    preserveInkColor = mode != DocumentScanner.DocumentMode.GRAYSCALE &&
                        mode != DocumentScanner.DocumentMode.BLACK_AND_WHITE,
                )
                if (unblurred !== currentMat) {
                    currentMat.release()
                    currentMat = unblurred
                }
            }
            cvContext?.ensureActive()

            // 3. Document enhancement mode
            if (mode != DocumentScanner.DocumentMode.ORIGINAL) {
                val enhanced = DocumentScanner.process(currentMat, mode, cvContext)
                currentMat.release()
                currentMat = enhanced
            }
            cvContext?.ensureActive()

            // 4. Color & Detail Adjustments
            val colorEngine = com.veilframe.app.cv.color.ColorEngine
            if (exposureStops != 0.0) {
                val exposed = colorEngine.exposure(currentMat, exposureStops)
                currentMat.release()
                currentMat = exposed
            }
            if (contrast != 1.0) {
                val contrasted = colorEngine.contrast(currentMat, contrast)
                currentMat.release()
                currentMat = contrasted
            }
            if (saturation != 1.0) {
                val saturated = colorEngine.saturation(currentMat, saturation)
                currentMat.release()
                currentMat = saturated
            }
            if (adjustSharpen > 0.0) {
                val sharpened = com.veilframe.app.cv.sharpen.SmartSharpener.sharpen(
                    currentMat,
                    com.veilframe.app.cv.sharpen.SmartSharpener.Params(amount = adjustSharpen, radius = 1.0)
                )
                currentMat.release()
                currentMat = sharpened
            }
            if (adjustDenoise > 0.0) {
                val denoised = com.veilframe.app.cv.preprocess.Preprocessor.denoiseDocument(
                    currentMat,
                    level = adjustDenoise
                )
                currentMat.release()
                currentMat = denoised
            }
            cvContext?.ensureActive()

            var resultBmp = com.veilframe.app.cv.core.BitmapBridge.toBitmap(currentMat)
            pendingBitmap = resultBmp

            // 5. Warmth / Temperature Adjustment
            if (warmth != 0.0) {
                val wBmp = createBitmap(resultBmp.width, resultBmp.height, Bitmap.Config.ARGB_8888)
                try {
                    val canvas = android.graphics.Canvas(wBmp)
                    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
                    val rScale = (1.0 + warmth * 0.2).toFloat().coerceIn(0.5f, 1.5f)
                    val bScale = (1.0 - warmth * 0.2).toFloat().coerceIn(0.5f, 1.5f)
                    val cm = android.graphics.ColorMatrix(floatArrayOf(
                        rScale, 0f, 0f, 0f, 0f,
                        0f, 1f, 0f, 0f, 0f,
                        0f, 0f, bScale, 0f, 0f,
                        0f, 0f, 0f, 1f, 0f
                    ))
                    paint.colorFilter = android.graphics.ColorMatrixColorFilter(cm)
                    canvas.drawBitmap(resultBmp, 0f, 0f, paint)
                    if (wBmp !== resultBmp && !resultBmp.isRecycled) resultBmp.recycle()
                    resultBmp = wBmp
                    pendingBitmap = resultBmp
                } catch (failure: Throwable) {
                    wBmp.recycle()
                    throw failure
                }
            }

            // 6. Color Filter Presets (Sepia, Vintage, Cool, Warm)
            if (filterPreset != "None" && filterPreset != "Default") {
                val fBmp = createBitmap(resultBmp.width, resultBmp.height, Bitmap.Config.ARGB_8888)
                try {
                    val canvas = android.graphics.Canvas(fBmp)
                    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
                    val cm = android.graphics.ColorMatrix()
                    when (filterPreset) {
                        "Sepia" -> {
                            cm.postConcat(android.graphics.ColorMatrix(floatArrayOf(
                                0.393f, 0.769f, 0.189f, 0f, 0f,
                                0.349f, 0.686f, 0.168f, 0f, 0f,
                                0.272f, 0.534f, 0.131f, 0f, 0f,
                                0f, 0f, 0f, 1f, 0f
                            )))
                        }
                        "Cool" -> {
                            cm.postConcat(android.graphics.ColorMatrix(floatArrayOf(
                                0.8f, 0f, 0f, 0f, 0f,
                                0f, 0.9f, 0f, 0f, 0f,
                                0f, 0f, 1.2f, 0f, 0f,
                                0f, 0f, 0f, 1f, 0f
                            )))
                        }
                        "Warm" -> {
                            cm.postConcat(android.graphics.ColorMatrix(floatArrayOf(
                                1.2f, 0f, 0f, 0f, 0f,
                                0f, 1.0f, 0f, 0f, 0f,
                                0f, 0f, 0.8f, 0f, 0f,
                                0f, 0f, 0f, 1f, 0f
                            )))
                        }
                        "Vintage" -> {
                            cm.postConcat(android.graphics.ColorMatrix(floatArrayOf(
                                0.9f, 0f, 0f, 0f, 10f,
                                0f, 0.8f, 0f, 0f, 10f,
                                0f, 0.6f, 0f, 0f, 20f,
                                0f, 0f, 0f, 1f, 0f
                            )))
                        }
                    }
                    paint.colorFilter = android.graphics.ColorMatrixColorFilter(cm)
                    canvas.drawBitmap(resultBmp, 0f, 0f, paint)
                    if (fBmp !== resultBmp && !resultBmp.isRecycled) resultBmp.recycle()
                    resultBmp = fBmp
                    pendingBitmap = resultBmp
                } catch (failure: Throwable) {
                    fBmp.recycle()
                    throw failure
                }
            }

            // 7. Text Watermark / Document Stamp Overlay
            if (watermarkText.isNotBlank()) {
                val state = com.veilframe.app.media.ImageEditState(
                    watermarkText = watermarkText,
                    watermarkPosition = watermarkPosition,
                    watermarkSize = watermarkSize,
                    watermarkColor = watermarkColor,
                    watermarkOpacity = watermarkOpacity,
                    watermarkFont = watermarkFont
                )
                val stamped = com.veilframe.app.media.watermark.WatermarkEngine.applyWatermark(resultBmp, state)
                if (stamped !== resultBmp && !resultBmp.isRecycled) resultBmp.recycle()
                resultBmp = stamped
                pendingBitmap = resultBmp
            }

            if (updateCaches) {
                updateCaches(resultBmp)
            }

            pendingBitmap = null
            return resultBmp
        } finally {
            pendingBitmap?.takeUnless { it.isRecycled }?.recycle()
            currentMat.release()
        }
    }

    fun saveBitmapsToDisk(context: Context, sessionDir: File) {
        check(sessionDir.isDirectory || sessionDir.mkdirs()) { "Cannot create session directory" }
        require(isValidPageIdentity(id)) { "Invalid page identity" }
        // Existing source paths must be owned by this session, never an unrelated file.
        if (originalImagePath.isNotBlank() &&
            File(originalImagePath).canonicalFile.parentFile != sessionDir.canonicalFile) {
            throw java.io.IOException("Original path is outside the document session")
        }
        // The original is an immutable source for all later edits. Keep existing legacy
        // paths; new originals are stored losslessly rather than recompressed to JPEG.
        if (ownedSessionFile(sessionDir, originalImagePath) == null) {
            val source = originalBitmapCache?.takeUnless { it.isRecycled }
                ?: throw java.io.IOException("Original page image unavailable")
            val standard = File(sessionDir, "page_${id}_orig.png")
            // An orphan from a failed previous save is not proof that it
            // contains this source. Never overwrite or adopt it by filename.
            val origFile = if (standard.exists()) File(sessionDir, "page_${id}_orig_${UUID.randomUUID()}.png") else standard
            if (origFile.canonicalFile.parentFile != sessionDir.canonicalFile) {
                throw java.io.IOException("Original page destination is outside the session")
            }
            writeSessionFileAtomically(origFile) { fos ->
                check(source.compress(Bitmap.CompressFormat.PNG, 100, fos)) { "Original page encoding failed" }
            }
            check(ownedSessionFile(sessionDir, origFile.absolutePath) != null) { "Original page was not persisted" }
            originalImagePath = origFile.absolutePath
        }

        // Invalid optional caches must never be recorded as the current render.
        if (persistedRenderVersion == editVersion &&
            (ownedSessionFile(sessionDir, processedImagePath.orEmpty()) == null ||
                ownedSessionFile(sessionDir, thumbnailPath.orEmpty()) == null)) {
            processedImagePath = null
            thumbnailPath = null
            persistedRenderVersion = -1L
        }

        val processed = processedBitmapCache?.takeUnless { it.isRecycled }
        if (renderedVersion != editVersion || processed == null) return
        if (persistedRenderVersion == editVersion &&
            processedImagePath?.let { File(it).isFile } == true &&
            thumbnailPath?.let { File(it).isFile } == true) return

        // A committed manifest must never reference a file being overwritten by a
        // later, potentially failed, version. Only publish these new paths together.
        val generation = UUID.randomUUID().toString()
        val procFile = File(sessionDir, "page_${id}_proc_$generation.png")
        val thumbFile = File(sessionDir, "page_${id}_thumb_$generation.jpg")
        val existingThumb = thumbnailBitmapCache?.takeUnless { it.isRecycled }
        val thumb = existingThumb ?: run {
            val scale = (200f / processed.width.coerceAtLeast(processed.height)).coerceAtMost(1f)
            processed.scale((processed.width * scale).toInt().coerceAtLeast(1),
                (processed.height * scale).toInt().coerceAtLeast(1))
        }
        try {
            writeSessionFileAtomically(procFile) { fos ->
                check(processed.compress(Bitmap.CompressFormat.PNG, 100, fos)) { "Processed page encoding failed" }
            }
            writeSessionFileAtomically(thumbFile) { fos ->
                check(thumb.compress(Bitmap.CompressFormat.JPEG, 80, fos)) { "Page thumbnail encoding failed" }
            }
            check(ownedSessionFile(sessionDir, procFile.absolutePath) != null &&
                ownedSessionFile(sessionDir, thumbFile.absolutePath) != null) { "Render cache was not persisted" }
            processedImagePath = procFile.absolutePath
            thumbnailPath = thumbFile.absolutePath
            persistedRenderVersion = renderedVersion
        } catch (failure: Throwable) {
            procFile.delete()
            thumbFile.delete()
            throw failure
        } finally {
            if (thumb !== existingThumb && thumb !== processed && !thumb.isRecycled) thumb.recycle()
        }
    }
}

/**
 * Summary metadata for saved sessions displayed in Library.
 */
data class SavedSessionMeta(
    val sessionId: String,
    val title: String,
    val pageCount: Int,
    val lastModifiedAt: Long,
    val thumbnailPath: String?
)

/**
 * Persistent document session manager with process-death survival:
 * - Multi-page document management (reorder, duplicate, rotate, delete, insert)
 * - Serialization to private app storage: filesDir/document_sessions/{sessionId}/session.json
 * - Session restoration for Library hub integration
 */
class DocumentSession(
    var id: String = UUID.randomUUID().toString(),
    var title: String = "Scanned Document"
) {
    var sessionId: String
        get() = id
        set(value) { id = value }

    internal val _pages = mutableListOf<ScannedPage>()
    val pages: List<ScannedPage> get() = synchronized(_pages) { _pages.toList() }

    var createdAt: Long = System.currentTimeMillis()
    var lastModifiedAt: Long = System.currentTimeMillis()

    var activePageIndex: Int = 0

    fun replaceAllPages(newPages: List<ScannedPage>) = synchronized(_pages) {
        _pages.clear()
        _pages.addAll(newPages)
        activePageIndex = 0
        lastModifiedAt = System.currentTimeMillis()
    }

    fun addPage(page: ScannedPage) = synchronized(_pages) {
        _pages.add(page)
        activePageIndex = _pages.size - 1
        lastModifiedAt = System.currentTimeMillis()
    }

    fun addPages(newPages: List<ScannedPage>) = synchronized(_pages) {
        if (newPages.isNotEmpty()) {
            _pages.addAll(newPages)
            activePageIndex = _pages.size - 1
            lastModifiedAt = System.currentTimeMillis()
        }
    }

    fun insertPage(index: Int, page: ScannedPage) = synchronized(_pages) {
        val target = index.coerceIn(0, _pages.size)
        _pages.add(target, page)
        activePageIndex = target
        lastModifiedAt = System.currentTimeMillis()
    }

    fun removePage(index: Int) = synchronized(_pages) {
        if (index in _pages.indices) {
            _pages.removeAt(index)
            if (activePageIndex >= _pages.size) {
                activePageIndex = (_pages.size - 1).coerceAtLeast(0)
            }
            lastModifiedAt = System.currentTimeMillis()
        }
    }

    /** Atomically replaces the page identified by [expectedPageId] with split [left] and [right] pages. */
    fun replacePageWithSplit(expectedPageId: String, left: ScannedPage, right: ScannedPage): Boolean =
        synchronized(_pages) {
            val idx = _pages.indexOfFirst { it.id == expectedPageId }
            if (idx < 0) return@synchronized false
            _pages[idx] = left
            _pages.add(idx + 1, right)
            activePageIndex = idx
            lastModifiedAt = System.currentTimeMillis()
            true
        }

    fun movePage(fromIndex: Int, toIndex: Int) = synchronized(_pages) {
        if (fromIndex in _pages.indices && toIndex in _pages.indices && fromIndex != toIndex) {
            val item = _pages.removeAt(fromIndex)
            _pages.add(toIndex, item)
            activePageIndex = toIndex
            lastModifiedAt = System.currentTimeMillis()
        }
    }

    fun duplicatePage(index: Int, context: Context): ScannedPage? {
        val src = synchronized(_pages) { _pages.getOrNull(index) } ?: return null
        // The original is immutable. Share its same-session durable identity or
        // strong bitmap reference rather than allocating another full-size image.
        val sourcePath = ownedSessionFile(getSessionDirectory(context, id), src.originalImagePath)?.absolutePath.orEmpty()
        val sourceBitmap = src.originalBitmapCache?.takeUnless { it.isRecycled }
        if (sourcePath.isEmpty() && sourceBitmap == null) return null
        val rendered = src.processedBitmapCache?.takeIf {
            !it.isRecycled && src.renderedVersion == src.editVersion
        }
        val newPage = src.copy(
            id = UUID.randomUUID().toString(),
            sourceUri = null,
            originalImagePath = sourcePath,
            originalBitmapCache = sourceBitmap,
            // Render paths are revision-owned; never alias a disposable disk cache.
            processedImagePath = null,
            thumbnailPath = null,
            processedBitmapCache = rendered,
            thumbnailBitmapCache = null,
            corners = src.corners?.map { org.opencv.core.Point(it.x, it.y) },
            editVersion = 0L,
            renderedVersion = if (rendered != null) 0L else -1L,
            persistedRenderVersion = -1L
        )
        insertPage(index + 1, newPage)
        return newPage
    }

    fun rotatePage(index: Int, degreesDelta: Int, context: Context) {
        val page = synchronized(_pages) { _pages.getOrNull(index) } ?: return
        page.rotationDegrees = (page.rotationDegrees + degreesDelta) % 360
        if (page.rotationDegrees < 0) page.rotationDegrees += 360
        page.editVersion++
        lastModifiedAt = System.currentTimeMillis()
    }

    fun selectPage(index: Int) {
        synchronized(_pages) {
            if (index in _pages.indices) {
                activePageIndex = index
            }
        }
    }

    val currentPage: ScannedPage?
        get() = synchronized(_pages) { _pages.getOrNull(activePageIndex) }

    val pageCount: Int
        get() = synchronized(_pages) { _pages.size }

    val isEmpty: Boolean
        get() = synchronized(_pages) { _pages.isEmpty() }

    fun clear() = synchronized(_pages) {
        _pages.clear()
        activePageIndex = 0
        lastModifiedAt = System.currentTimeMillis()
    }

    // =========================================================================
    // DISK PERSISTENCE LAYER (Process-Death Survival)
    // =========================================================================

    internal data class SaveSnapshot(
        val sessionId: String,
        val sequence: Long,
        val pages: List<Pair<ScannedPage, ScannedPage>>,
        val title: String,
        val created: Long,
        val modified: Long,
        val active: Int
    )

    /** Capture on the UI owner before scheduling disk work. */
    /** Capture immutable edit metadata and strong bitmap references on the UI owner. */
    internal fun snapshotForExport(): DocumentSession = synchronized(_pages) {
        DocumentSession(id = id, title = title).also { snapshot ->
            snapshot._pages.addAll(_pages.map { page ->
                page.copy(corners = page.corners?.map { org.opencv.core.Point(it.x, it.y) })
            })
            snapshot.activePageIndex = activePageIndex
            snapshot.createdAt = createdAt
            snapshot.lastModifiedAt = lastModifiedAt
        }
    }

    internal fun captureSaveSnapshot(): SaveSnapshot = synchronized(_pages) {
        SaveSnapshot(id, saveSequence.incrementAndGet(),
            _pages.map { page -> page to page.copy(corners = page.corners?.map { org.opencv.core.Point(it.x, it.y) }) },
            title, createdAt, lastModifiedAt, activePageIndex.coerceIn(0, (_pages.size - 1).coerceAtLeast(0)))
    }

    fun saveToDisk(context: Context): Boolean = saveToDisk(context, captureSaveSnapshot())

    internal fun saveToDisk(context: Context, snapshot: SaveSnapshot): Boolean {
        val sessionId = snapshot.sessionId
        return synchronized(sessionLock(sessionId)) {
        val newRenderFiles = mutableListOf<File>()
        var manifestWriteStarted = false
        var manifestVerified = false
        try {
            val sessionDir = getSessionDirectory(context, sessionId)
            // Explicit deletion retires this identity for the lifetime of the process.
            // A queued snapshot must never recreate a deleted private document.
            if (retiredDirectories.contains(sessionDir.absolutePath)) return@synchronized false
            check(sessionDir.isDirectory || sessionDir.mkdirs()) { "Cannot create session directory" }
            val manifestFile = File(sessionDir, "manifest.json")
            // A queued snapshot from another controller/instance must not overwrite a
            // later committed snapshot. The epoch scopes monotonic tickets to this process.
            val current = try {
                JSONObject(AtomicFile(manifestFile).openRead().bufferedReader(Charsets.UTF_8).use { it.readText() })
            } catch (_: java.io.FileNotFoundException) { null }
            val integrityVersion = current?.optInt("imageIntegrityVersion", 0) ?: 0
            require(current == null || (current.getString("id") == sessionId && integrityVersion in 0..1)) {
                "Invalid previous recovery manifest"
            }
            if (current?.optString("writerEpoch") == writerEpoch &&
                current.optLong("writerSequence", -1L) > snapshot.sequence) return@synchronized true

            val pagePairs = snapshot.pages
            val pagesSnapshot = pagePairs.map { it.second }
            require(pagesSnapshot.isNotEmpty() && pagesSnapshot.all { isValidPageIdentity(it.id) } &&
                pagesSnapshot.map { it.id }.toSet().size == pagesSnapshot.size) { "Invalid or duplicate document page identity" }
            val snapshotTitle = snapshot.title
            val snapshotCreated = snapshot.created
            val snapshotModified = snapshot.modified
            val snapshotActive = snapshot.active

            // The manifest pins immutable originals and generation-specific caches.
            // Never bless changed bytes simply because another autosave ran.
            val previousDigests = HashMap<String, String>()
            val previousOriginals = HashMap<String, String>()
            val legacyPaths = HashSet<String>()
            fun canonicalPath(path: String): String = File(path).canonicalPath
            current?.getJSONArray("pages")?.let { prior ->
                for (i in 0 until prior.length()) {
                    val entry = prior.getJSONObject(i)
                    val pageId = entry.getString("id")
                    require(isValidPageIdentity(pageId) && pageId !in previousOriginals) {
                        "Invalid previous page identity"
                    }
                    val original = entry.getString("originalImagePath")
                    require(original.isNotBlank() && File(original).canonicalFile.parentFile == sessionDir.canonicalFile) {
                        "Invalid previously committed original"
                    }
                    previousOriginals[pageId] = canonicalPath(original)
                    for ((pathKey, digestKey) in listOf("originalImagePath" to "originalSha256",
                        "processedImagePath" to "processedSha256", "thumbnailPath" to "thumbnailSha256")) {
                        val path = entry.optString(pathKey, "")
                        if (path.isBlank()) continue
                        val canonical = canonicalPath(path)
                        val digest = entry.optString(digestKey, "")
                        if (integrityVersion == 1 || digest.isNotEmpty()) {
                            if (pathKey == "originalImagePath") {
                                require(digest.matches(Regex("[a-f0-9]{64}"))) { "Committed original digest missing or invalid" }
                            }
                            val existing = previousDigests.put(canonical, digest)
                            require(existing == null || existing == digest) { "Conflicting committed page digests" }
                        } else legacyPaths.add(canonical)
                    }
                }
            }
            val digests = HashMap<String, String>()
            fun checkedDigest(path: String): String {
                val canonical = canonicalPath(path)
                return digests.getOrPut(canonical) {
                    val file = requireNotNull(ownedSessionFile(sessionDir, canonical)) { "Saved page unavailable" }
                    val actual = PersistedPageIntegrity.digest(file)
                    val prior = previousDigests[canonical]
                    require(prior == null || actual == prior) { "Previously committed page bytes changed" }
                    require(canonical !in legacyPaths || PersistedPageIntegrity.legacyDecodes(file)) {
                        "Legacy image could not be decoded for digest migration"
                    }
                    actual
                }
            }

            // 1. Save all page images to session folder
            for (page in pagesSnapshot) {
                // Rebuild disposable caches rather than accepting corrupt old bytes.
                previousOriginals[page.id]?.let { pinned ->
                    if (page.originalImagePath.isBlank()) page.originalImagePath = pinned
                    require(canonicalPath(page.originalImagePath) == pinned) { "Committed original path changed" }
                    checkedDigest(pinned)
                }
                if (page.originalImagePath.isNotBlank() &&
                    (canonicalPath(page.originalImagePath) in previousDigests || canonicalPath(page.originalImagePath) in legacyPaths)) {
                    checkedDigest(page.originalImagePath)
                }
                val originalRender = page.processedImagePath
                val originalThumbnail = page.thumbnailPath
                if (listOfNotNull(originalRender, originalThumbnail).any { path ->
                        val canonical = canonicalPath(path)
                        val expected = previousDigests[canonical]
                        when {
                            expected != null -> ownedSessionFile(sessionDir, canonical)
                                ?.let { PersistedPageIntegrity.verify(it, expected) } != true
                            canonical in legacyPaths -> ownedSessionFile(sessionDir, canonical)
                                ?.let { PersistedPageIntegrity.legacyDecodes(it) } != true
                            else -> false
                        }
                    }) {
                    page.processedImagePath = null
                    page.thumbnailPath = null
                    page.persistedRenderVersion = -1L
                }
                page.saveBitmapsToDisk(context, sessionDir)
                page.processedImagePath?.takeIf { it != originalRender }?.let { newRenderFiles.add(File(it)) }
                page.thumbnailPath?.takeIf { it != originalThumbnail }?.let { newRenderFiles.add(File(it)) }
            }

            // 2. Write session JSON manifest
            val json = JSONObject().apply {
                put("id", sessionId)
                put("imageIntegrityVersion", 1)
                put("writerEpoch", writerEpoch)
                put("writerSequence", snapshot.sequence)
                put("title", snapshotTitle)
                put("createdAt", snapshotCreated)
                put("lastModifiedAt", snapshotModified)
                put("activePageIndex", snapshotActive)

                val pagesArray = JSONArray()
                for (page in pagesSnapshot) {
                    val pageJson = JSONObject().apply {
                        put("id", page.id)
                        put("originalImagePath", page.originalImagePath)
                        put("originalSha256", checkedDigest(page.originalImagePath))
                        val processed = if (page.persistedRenderVersion == page.editVersion) page.processedImagePath.orEmpty() else ""
                        val thumbnail = if (page.persistedRenderVersion == page.editVersion) page.thumbnailPath.orEmpty() else ""
                        put("processedImagePath", processed)
                        put("processedSha256", if (processed.isNotBlank()) checkedDigest(processed) else "")
                        put("thumbnailPath", thumbnail)
                        put("thumbnailSha256", if (thumbnail.isNotBlank()) checkedDigest(thumbnail) else "")
                        put("importedSourcePixels", page.importedSourcePixels)
                        put("rotationDegrees", page.rotationDegrees)
                        put("mode", page.mode.name)
                        put("exposureStops", page.exposureStops)
                        put("contrast", page.contrast)
                        put("saturation", page.saturation)
                        put("adjustSharpen", page.adjustSharpen)
                        put("adjustDenoise", page.adjustDenoise)
                        put("generalUnblurApplied", page.generalUnblurApplied)
                        put("deepUnblurApplied", page.deepUnblurApplied)
                        put("warmth", page.warmth)
                        put("filterPreset", page.filterPreset)
                        put("watermarkText", page.watermarkText)
                        put("watermarkPosition", page.watermarkPosition)
                        put("watermarkSize", page.watermarkSize)
                        put("watermarkColor", page.watermarkColor)
                        put("watermarkOpacity", page.watermarkOpacity.toDouble())
                        put("watermarkFont", page.watermarkFont)
                        page.corners?.let { pts ->
                            val cornersArray = JSONArray()
                            for (pt in pts) {
                                val ptObj = JSONObject().apply {
                                    put("x", pt.x)
                                    put("y", pt.y)
                                }
                                cornersArray.put(ptObj)
                            }
                            put("corners", cornersArray)
                        }
                    }
                    pagesArray.put(pageJson)
                }
                put("pages", pagesArray)
            }

            val serialized = json.toString()
            // AtomicFile.finishWrite is void on Android and may log a failed rename.
            // Verify the committed manifest before calling this a successful recovery save.
            manifestWriteStarted = true
            writeSessionFileAtomically(manifestFile) { stream ->
                stream.write(serialized.toByteArray(Charsets.UTF_8))
            }
            val stored = AtomicFile(manifestFile).openRead().bufferedReader(Charsets.UTF_8).use { it.readText() }
            check(stored == serialized) { "Manifest commit could not be verified" }
            manifestVerified = true
            // Hand committed paths back only to still-current page objects.
            if (id == sessionId) synchronized(_pages) {
                for ((live, saved) in pagePairs) {
                    if (_pages.none { it === live }) continue
                    if (live.originalImagePath.isBlank()) live.originalImagePath = saved.originalImagePath
                    if (live.editVersion == saved.editVersion) {
                        live.processedImagePath = saved.processedImagePath
                        live.thumbnailPath = saved.thumbnailPath
                        live.persistedRenderVersion = saved.persistedRenderVersion
                    }
                }
            }
            // Delete only obsolete generation-scoped render caches. Originals and
            // legacy paths are never deleted by this maintenance pass. If an export
            // races a removed cache, it can re-render from the retained original.
            val retained = pagesSnapshot.flatMap { listOfNotNull(it.processedImagePath, it.thumbnailPath) }.toHashSet()
            if (id == sessionId) synchronized(_pages) {
                retained.addAll(_pages.flatMap { listOfNotNull(it.processedImagePath, it.thumbnailPath) })
            }
            val generated = Regex("""page_.+_(?:proc|thumb)_[0-9a-fA-F-]{36}\.(?:png|jpg)""")
            sessionDir.listFiles()?.forEach { file ->
                if (generated.matches(file.name) && file.absolutePath !in retained) file.delete()
            }
            true
        } catch (e: Exception) {
            Log.e("DocumentSession", "Session $sessionId save or post-commit cache maintenance failed", e)
            // A confirmed manifest remains valid even if optional maintenance fails.
            manifestVerified
        } finally {
            if (!manifestWriteStarted) {
                // The prior manifest cannot reference these newly allocated generations.
                // If a manifest write was attempted, retain them conservatively until a
                // later verified commit can safely reclaim unreferenced files.
                newRenderFiles.forEach { file ->
                    try { file.delete() } catch (e: SecurityException) {
                        Log.w("DocumentSession", "Cannot remove abandoned render cache", e)
                    }
                }
            }
        }
        }
    }

    companion object {
        private val writerEpoch = UUID.randomUUID().toString()
        private val saveSequence = java.util.concurrent.atomic.AtomicLong()
        private val sessionLocks = Array(32) { Any() }
        private val retiredDirectories = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        private fun sessionLock(id: String): Any = sessionLocks[(id.hashCode() and Int.MAX_VALUE) % sessionLocks.size]
        fun getSessionsBaseDir(context: Context): File {
            return File(context.filesDir, "document_sessions").apply { mkdirs() }
        }

        fun getSessionDirectory(context: Context, sessionId: String): File {
            require(sessionId.isNotBlank() && sessionId != "." && sessionId != ".." &&
                !sessionId.contains('/') && !sessionId.contains('\\')) { "Invalid document session identity" }
            return File(getSessionsBaseDir(context), sessionId)
        }

        fun loadFromDisk(context: Context, sessionId: String): DocumentSession? = synchronized(sessionLock(sessionId)) {
            val sessionDir = getSessionDirectory(context, sessionId)
            val manifestFile = File(sessionDir, "manifest.json")
            if (retiredDirectories.contains(sessionDir.absolutePath)) return@synchronized null
            try {
                val json = JSONObject(AtomicFile(manifestFile).openRead().bufferedReader(Charsets.UTF_8).use { it.readText() })
                require(json.getString("id") == sessionId) { "Session manifest identity mismatch" }
                val session = DocumentSession(
                    id = sessionId,
                    title = json.optString("title", "Scanned Document")
                ).apply {
                    createdAt = json.optLong("createdAt", System.currentTimeMillis())
                    lastModifiedAt = json.optLong("lastModifiedAt", System.currentTimeMillis())
                }

                val integrityVersion = json.optInt("imageIntegrityVersion", 0)
                require(integrityVersion in 0..1) { "Unsupported recovery integrity contract" }
                val checkedFiles = HashMap<Pair<String, String>, Boolean>()
                fun checkedImage(page: JSONObject, pathKey: String, digestKey: String): File? {
                    val file = ownedSessionFile(sessionDir, page.optString(pathKey, "")) ?: return null
                    val expected = page.optString(digestKey, "")
                    val valid = checkedFiles.getOrPut(file.absolutePath to expected) {
                        if (integrityVersion == 1 || expected.isNotBlank()) PersistedPageIntegrity.verify(file, expected)
                        else PersistedPageIntegrity.legacyDecodes(file)
                    }
                    return file.takeIf { valid }
                }

                val pagesArray = json.getJSONArray("pages")
                require(pagesArray.length() > 0) { "Saved document has no pages" }
                val loadedPages = mutableListOf<ScannedPage>()
                val pageIds = HashSet<String>()
                for (i in 0 until pagesArray.length()) {
                    val p = pagesArray.getJSONObject(i)
                    val pageId = p.getString("id")
                    require(isValidPageIdentity(pageId) && pageIds.add(pageId)) { "Invalid or duplicate page identity" }
                    val original = requireNotNull(checkedImage(p, "originalImagePath", "originalSha256")) { "Saved original page unavailable or corrupt" }
                    val processed = checkedImage(p, "processedImagePath", "processedSha256")
                    val thumbnail = if (processed != null) checkedImage(p, "thumbnailPath", "thumbnailSha256") else null
                    val modeStr = p.optString("mode", DocumentScanner.DocumentMode.ORIGINAL.name)
                    val mode = try {
                        DocumentScanner.DocumentMode.valueOf(modeStr)
                    } catch (e: Exception) {
                        DocumentScanner.DocumentMode.ORIGINAL
                    }

                    val cornersList = p.optJSONArray("corners")?.let { arr ->
                        val list = mutableListOf<org.opencv.core.Point>()
                        for (j in 0 until arr.length()) {
                            val ptObj = arr.getJSONObject(j)
                            list.add(org.opencv.core.Point(ptObj.getDouble("x"), ptObj.getDouble("y")))
                        }
                        if (list.size == 4) list else null
                    }

                    val page = ScannedPage(
                        id = pageId,
                        originalImagePath = original.absolutePath,
                        importedSourcePixels = p.optLong("importedSourcePixels", 0L).coerceAtLeast(0L),
                        processedImagePath = processed?.absolutePath,
                        thumbnailPath = thumbnail?.absolutePath,
                        persistedRenderVersion = if (processed != null) 0L else -1L,
                        rotationDegrees = p.optInt("rotationDegrees", 0),
                        mode = mode,
                        corners = cornersList,
                        exposureStops = p.optDouble("exposureStops", 0.0),
                        contrast = p.optDouble("contrast", 1.0),
                        saturation = p.optDouble("saturation", 1.0),
                        adjustSharpen = p.optDouble("adjustSharpen", 0.0),
                        adjustDenoise = p.optDouble("adjustDenoise", 0.0),
                        generalUnblurApplied = p.optBoolean("generalUnblurApplied", false),
                        deepUnblurApplied = p.optBoolean("deepUnblurApplied", false),
                        warmth = p.optDouble("warmth", 0.0),
                        filterPreset = p.optString("filterPreset", "None"),
                        watermarkText = p.optString("watermarkText", ""),
                        watermarkPosition = p.optString("watermarkPosition", "bottom-right"),
                        watermarkSize = p.optInt("watermarkSize", 28),
                        watermarkColor = p.optString("watermarkColor", "#80FFFFFF"),
                        watermarkOpacity = run {
                            val raw = p.optDouble("watermarkOpacity", 0.6).toFloat()
                            if (raw > 1.0f) (raw / 100f).coerceIn(0.05f, 1.0f) else raw.coerceIn(0.05f, 1.0f)
                        },
                        watermarkFont = p.optString("watermarkFont", "Sans-Serif")
                    )
                    loadedPages.add(page)
                }
                session._pages.addAll(loadedPages)
                session.activePageIndex = json.optInt("activePageIndex", 0).coerceIn(0, (loadedPages.size - 1).coerceAtLeast(0))
                session
            } catch (e: Exception) {
                null
            }
        }

        fun listSavedSessions(context: Context): List<SavedSessionMeta> {
            val baseDir = getSessionsBaseDir(context)
            val list = mutableListOf<SavedSessionMeta>()
            val dirs = baseDir.listFiles() ?: return emptyList()

            for (dir in dirs) {
                if (dir.isDirectory) synchronized(sessionLock(dir.name)) {
                    if (retiredDirectories.contains(dir.absolutePath)) return@synchronized
                    val manifest = File(dir, "manifest.json")
                    if (manifest.exists() || File(dir, "manifest.json.bak").exists()) {
                        try {
                            val json = JSONObject(AtomicFile(manifest).openRead().bufferedReader(Charsets.UTF_8).use { it.readText() })
                            val id = json.getString("id")
                            require(id == dir.name) { "Session manifest identity mismatch" }
                            val title = json.optString("title", "Scanned Document")
                            val lastMod = json.optLong("lastModifiedAt", dir.lastModified())
                            val pagesArr = json.optJSONArray("pages")
                            val count = pagesArr?.length() ?: 0
                            val firstThumb = if (count > 0) {
                                val firstPage = pagesArr!!.getJSONObject(0)
                                ownedSessionFile(dir, firstPage.optString("thumbnailPath", ""))?.absolutePath
                            } else null

                            list.add(
                                SavedSessionMeta(
                                    sessionId = id,
                                    title = title,
                                    pageCount = count,
                                    lastModifiedAt = lastMod,
                                    thumbnailPath = firstThumb
                                )
                            )
                        } catch (_: Exception) {}
                    }
                }
            }
            return list.sortedByDescending { it.lastModifiedAt }
        }

        fun deleteSession(context: Context, sessionId: String): Boolean = synchronized(sessionLock(sessionId)) {
            try {
                val dir = getSessionDirectory(context, sessionId)
                retiredDirectories.add(dir.absolutePath)
                // Retry is allowed on deletion failure; autosaves cannot write here again.
                !dir.exists() || (dir.deleteRecursively() && !dir.exists())
            } catch (e: Exception) {
                Log.e("DocumentSession", "Could not delete recovery document", e)
                false
            }
        }
    }
}
