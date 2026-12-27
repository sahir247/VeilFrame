package com.veilframe.app.pdf.operations

import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSObject
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import java.io.File
import java.security.MessageDigest
import java.util.IdentityHashMap

/**
 * Defines compression levels for PDF compression.
 * Different levels use different strategies based on content type.
 */
enum class CompressionLevel(val dpi: Float, val jpegQuality: Float, val description: String) {
    LOW(150f, 0.85f, "Low - Minor size reduction"),
    MEDIUM(135f, 0.70f, "Medium - Balanced"),
    HIGH(110f, 0.55f, "High - Significant reduction"),
    MAXIMUM(85f, 0.40f, "Maximum - Smallest size"),
}

/**
 * Compression mode determines the compression strategy.
 */
enum class CompressionMode {
    HYBRID,      // Legacy enum name; current default is structure-preserving image optimization
    TARGET_SIZE, // Progressively compress until the target is reached or no smaller result remains
}

/**
 * Compression strategy based on PDF content analysis.
 */
enum class CompressionStrategy {
    IMAGE_OPTIMIZATION, // Optimize embedded images only (best for text-heavy PDFs)
    FULL_RERENDER,      // Re-render as images (best for scanned/image-heavy PDFs)
}

/**
 * Result of a compression operation.
 */
data class CompressionResult(
    val originalSize: Long,
    val compressedSize: Long,
    val compressionRatio: Float,
    val timeTakenMs: Long,
    val pagesProcessed: Int,
    val strategyUsed: CompressionStrategy = CompressionStrategy.IMAGE_OPTIMIZATION,
) {
    val savedBytes: Long get() = originalSize - compressedSize
    val savedPercentage: Float get() = if (originalSize > 0) (savedBytes.toFloat() / originalSize) * 100 else 0f
    val wasReduced: Boolean get() = compressedSize < originalSize
}

/**
 * Result of a target-size compression operation.
 */
data class TargetSizeResult(
    val base: CompressionResult,
    val targetBytes: Long,
    val targetAchieved: Boolean,
)

data class CompressionProfile(
    val dpi: Float,
    val jpegQuality: Float,
    val scaleFactor: Float,
)

class TargetSizeNotReachedException(
    message: String,
    val smallestAchievableSize: Long,
    val fallbackFile: File,
    val originalSize: Long,
    val strategyUsed: CompressionStrategy,
    val pagesProcessed: Int,
) : Exception(message)

/**
 * Preflight every source, including passthrough paths. A full PDFBox save invalidates
 * existing digital signatures and can violate document modification permissions.
 */
internal fun inspectCompressionSource(document: PDDocument): Int {
    require(document.numberOfPages > 0) { "PDF contains no pages" }
    require(
        document.signatureDictionaries.isEmpty() &&
            !document.documentCatalog.cosObject.containsKey(COSName.getPDFName("Perms")),
    ) {
        "Digitally signed or rights-enabled PDF cannot be safely rewritten. Preserve the original."
    }
    require(document.currentAccessPermission.canModify()) { "PDF does not permit modification" }
    require(!document.isEncrypted) { "Encrypted PDF cannot be safely compressed in this workspace" }
    return document.numberOfPages
}

/**
 * Only known plain RGB image dictionaries can be safely replaced with JPEG.
 * Identical decoded bytes alone do not establish equivalent image semantics.
 */
internal fun isPlainRgbCompressionImage(dictionary: COSDictionary): Boolean {
    val allowed = setOf("Type", "Subtype", "Width", "Height", "ColorSpace", "BitsPerComponent", "Filter", "DecodeParms", "Length")
    return dictionary.getDictionaryObject(COSName.getPDFName("ColorSpace")) == COSName.getPDFName("DeviceRGB") &&
        dictionary.getInt(COSName.getPDFName("BitsPerComponent")) == 8 &&
        dictionary.keySet().all { it.name in allowed }
}

/**
 * DefaultRGB can reinterpret the same DeviceRGB image differently in different
 * resource scopes. Do not re-encode these documents without color-managed parity.
 */
internal fun hasDefaultRgbOverride(document: PDDocument): Boolean {
    val seen = java.util.Collections.newSetFromMap(IdentityHashMap<COSBase, Boolean>())
    val pending = java.util.ArrayDeque<COSBase>()
    pending.add(document.documentCatalog.cosObject)
    val key = COSName.getPDFName("DefaultRGB")
    while (pending.isNotEmpty()) {
        val node = pending.removeLast()
        if (!seen.add(node)) continue
        when (node) {
            is COSObject -> node.getObject()?.let { pending.add(it) }
            is COSDictionary -> {
                if (node.containsKey(key)) return true
                for (name in node.keySet()) node.getItem(name)?.let { pending.add(it) }
            }
            is COSArray -> for (i in 0 until node.size()) node.get(i)?.let { pending.add(it) }
        }
    }
    return false
}

/**
 * A structural optimizer is allowed to change eligible image resources, not page
 * drawing commands, boxes, rotation, or annotation identity/geometry.
 */
internal fun requireCompressionStructure(
    source: PDDocument,
    candidate: PDDocument,
    checkpoint: () -> Unit = {},
) {
    check(source.numberOfPages == candidate.numberOfPages) { "Compressed PDF page count changed" }
    check(source.isEncrypted == candidate.isEncrypted) { "PDF encryption state changed" }

    fun box(rect: PDRectangle?): List<Float>? = rect?.let {
        listOf(it.lowerLeftX, it.lowerLeftY, it.upperRightX, it.upperRightY)
    }
    fun geometry(page: PDPage) = listOf(
        box(page.mediaBox), box(page.cropBox), box(page.bleedBox), box(page.trimBox), box(page.artBox),
    )
    fun annotations(page: PDPage) = page.annotations.map {
        Triple(it.cosObject.getNameAsString(COSName.SUBTYPE), box(it.rectangle), it.cosObject.getString(COSName.getPDFName("NM")))
    }
    fun digest(page: PDPage): ByteArray {
        val sha = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        page.contents?.use { input ->
            while (true) {
                checkpoint()
                val count = input.read(buffer)
                if (count < 0) break
                if (count > 0) sha.update(buffer, 0, count)
            }
        }
        return sha.digest()
    }

    for (i in 0 until source.numberOfPages) {
        checkpoint()
        val before = source.getPage(i)
        val after = candidate.getPage(i)
        check(
            before.rotation == after.rotation && before.userUnit == after.userUnit &&
                geometry(before) == geometry(after),
        ) { "Compression altered page ${i + 1} geometry" }
        check(annotations(before) == annotations(after)) { "Compression altered page ${i + 1} annotations" }
        check(digest(before).contentEquals(digest(after))) { "Compression altered page ${i + 1} drawing commands" }
    }
}

/** UI expresses quality (0..100, higher = better); legacy engine profile uses compression intensity (0..100, higher = smaller). */
internal fun qualitySliderToCompressionPercent(quality: Int): Int = 100 - quality.coerceIn(0, 100)

/**
 * Search the inclusive 0..100 intensity range. 101 choices take up to seven
 * probes. The progress estimate must never decide when to stop searching.
 * Return true from [fits] only for an actual candidate within the byte limit.
 */
internal inline fun searchTargetCompression(fits: (intensity: Int, progress: Float) -> Boolean) {
    var low = 0
    var high = 100
    val maxProbes = Int.SIZE_BITS - (high - low + 1).countLeadingZeroBits()
    var probes = 0
    while (low <= high) {
        val mid = (low + high) / 2
        probes++
        if (fits(mid, probes.toFloat() / maxProbes)) high = mid - 1 else low = mid + 1
    }
}

internal object PdfCompressionProfiles {
    fun fromLevel(level: CompressionLevel): CompressionProfile {
        val scale = when (level) {
            CompressionLevel.LOW -> 1.0f
            CompressionLevel.MEDIUM -> 0.85f
            CompressionLevel.HIGH -> 0.70f
            CompressionLevel.MAXIMUM -> 0.55f
        }
        return CompressionProfile(
            dpi = level.dpi,
            jpegQuality = level.jpegQuality,
            scaleFactor = scale,
        )
    }

    /** [compressionPercent]: 0 = best quality (minimal reduction), 100 = max compression. */
    fun fromCompressionPercent(compressionPercent: Int?): CompressionProfile? {
        if (compressionPercent == null) return null
        val clamped = compressionPercent.coerceIn(0, 100)
        val ratio = clamped / 100f
        val dpi = 150f - (65f * ratio)
        val jpegQuality = 0.9f - (0.52f * ratio)
        val scaleFactor = (1.0f - (0.45f * ratio)).coerceAtLeast(0.55f)
        return CompressionProfile(
            dpi = dpi.coerceIn(85f, 150f),
            jpegQuality = jpegQuality.coerceIn(0.35f, 0.92f),
            scaleFactor = scaleFactor.coerceIn(0.55f, 1.0f),
        )
    }

    fun fromTargetRatio(targetRatio: Float): CompressionProfile {
        val clampedRatio = targetRatio.coerceIn(0.1f, 1.0f)
        val aggression = 1f - clampedRatio
        val dpi = (150f - 65f * aggression).coerceIn(85f, 150f)
        val jpegQuality = (0.85f - 0.45f * aggression).coerceIn(0.40f, 0.85f)
        val scaleFactor = (1.0f - 0.45f * aggression).coerceIn(0.55f, 1.0f)
        return CompressionProfile(dpi = dpi, jpegQuality = jpegQuality, scaleFactor = scaleFactor)
    }

    fun forTargetRatio(targetRatio: Float): List<CompressionProfile> {
        val initial = fromTargetRatio(targetRatio)
        return listOf(
            initial,
            CompressionProfile(85f, 0.40f, 0.55f),
            CompressionProfile(65f, 0.28f, 0.42f),
            CompressionProfile(45f, 0.18f, 0.30f),
        ).distinct()
    }

    fun estimateSize(originalSize: Long, level: CompressionLevel): Long {
        val reductionFactor = when (level) {
            CompressionLevel.LOW -> 0.85f
            CompressionLevel.MEDIUM -> 0.60f
            CompressionLevel.HIGH -> 0.40f
            CompressionLevel.MAXIMUM -> 0.30f
        }
        return (originalSize * reductionFactor).toLong()
    }

    fun estimateSize(originalSize: Long, compressionPercent: Int): Long {
        val clamped = compressionPercent.coerceIn(0, 100)
        val reductionFactor = 0.85f - (0.55f * (clamped / 100f))
        return (originalSize * reductionFactor).toLong()
    }
}
