package com.veilframe.app.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.graphics.RectF
import android.util.Log
import com.veilframe.app.media.preview.ImagePreviewEngine
import com.veilframe.app.media.transform.ExifOrientationTransform
import com.veilframe.app.media.transform.ExifRasterGeometry
import com.veilframe.app.privacy.PiiDetection
import com.veilframe.app.privacy.PiiMultiModalDetector
import com.veilframe.app.privacy.PiiNcnnEngine
import com.veilframe.app.privacy.PiiScanSummary
import java.io.File

/**
 * Two-stage EXIF-aligned PII coverage:
 * 1. Global Stage-1 scan on an EXIF-oriented letterboxed/sampled preview (<= 1920px).
 * 2. Priority Stage-2 native-resolution tile refinement (capped at [MAX_SCAN_TILES])
 *    on regions around Stage-1 candidates plus stratified anchors, falling back cleanly
 *    when BitmapRegionDecoder cannot open non-tileable containers (HEIC/AVIF/GIF).
 *
 * Always reports partial coverage explicitly and tolerates single-tile transient
 * engine failures when that engine succeeded globally, while failing loudly when
 * an engine never succeeded across the image.
 */
object ImagePiiRegionScanner {
    private const val TAG = "VeilFrame.PiiScanner"
    const val TILE_EDGE = 1280
    const val OVERLAP = 160
    const val MAX_TILES = 256
    const val MAX_SCAN_TILES = 12
    const val STAGE1_PREVIEW_EDGE = 1920
    const val STAGE1_CANDIDATE_FLOOR = 0.22f
    const val MAX_DETECTIONS = 8000

    data class Tile(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val rect: Rect get() = Rect(left, top, right, bottom)
        val width: Int get() = right - left
        val height: Int get() = bottom - top
    }

    fun planTiles(width: Int, height: Int): List<Tile> = planTilesInternal(width, height, enforceHardCap = true)

    internal fun planUnboundedGridTiles(width: Int, height: Int): List<Tile> =
        planTilesInternal(width, height, enforceHardCap = false)

    private fun planTilesInternal(width: Int, height: Int, enforceHardCap: Boolean): List<Tile> {
        require(width > 0 && height > 0) { "Invalid image dimensions for PII coverage" }
        val step = TILE_EDGE - OVERLAP
        fun starts(length: Int): List<Int> {
            val last = (length - TILE_EDGE).coerceAtLeast(0)
            val result = ArrayList<Int>()
            var start = 0
            while (true) {
                result += start
                if (start == last) return result
                if (enforceHardCap) {
                    require(result.size <= MAX_TILES) { "Image exceeds bounded PII region budget" }
                }
                start = (start + step).coerceAtMost(last)
            }
        }
        val columns = starts(width)
        val rows = starts(height)
        if (enforceHardCap) {
            require(columns.size.toLong() * rows.size <= MAX_TILES) {
                "Image requires more than $MAX_TILES PII regions; no incomplete scan may succeed"
            }
        }
        return rows.flatMap { y ->
            columns.map { x ->
                Tile(x, y, minOf(x + TILE_EDGE, width), minOf(y + TILE_EDGE, height))
            }
        }
    }

    /**
     * Prioritizes tiles intersecting Stage-1 candidates first, then fills remaining budget
     * with evenly spaced anchor tiles across the grid. Never exceeds [maxBudget].
     */
    internal fun selectPriorityTiles(
        tiles: List<Tile>,
        candidates: List<PiiDetection>,
        maxBudget: Int = MAX_SCAN_TILES
    ): List<Tile> {
        require(maxBudget >= 1)
        if (tiles.size <= maxBudget && candidates.isEmpty()) return tiles
        val selected = LinkedHashSet<Tile>()
        // 1. Prioritize tiles intersecting any coarse Stage-1 detection/candidate region
        for (tile in tiles) {
            val tileRect = RectF(tile.left.toFloat(), tile.top.toFloat(), tile.right.toFloat(), tile.bottom.toFloat())
            if (candidates.any { RectF.intersects(tileRect, it.rect) }) {
                selected += tile
                if (selected.size >= maxBudget) return selected.toList()
            }
        }
        // 2. If budget remains (including zero-candidate scans), add stratified sample tiles across image
        if (selected.size < maxBudget) {
            val remaining = tiles.filterNot { it in selected }
            val slots = (maxBudget - selected.size).coerceAtMost(remaining.size)
            if (slots == remaining.size) {
                selected.addAll(remaining)
            } else if (slots > 0) {
                for (i in 0 until slots) {
                    val idx = ((i.toLong() * (remaining.size - 1)) / maxOf(1, slots - 1)).toInt()
                    selected += remaining[idx]
                }
            }
        }
        return selected.toList()
    }

    /**
     * Aggregate engine health across Stage-1 and Stage-2 passes: an engine that succeeded
     * on full-image or other tiles is not marked globally failed due to a single empty/transient tile error.
     */
    internal fun aggregateEngineHealth(
        successCounts: Map<String, Int>,
        globalFailures: Map<String, String>
    ): Pair<Set<String>, Map<String, String>> {
        val successful = successCounts.filterValues { it > 0 }.keys.toSet()
        val fatalFailures = globalFailures.filterKeys { (successCounts[it] ?: 0) == 0 }
        return successful to fatalFailures
    }

    fun toSource(detection: PiiDetection, tile: Tile, fullWidth: Int, fullHeight: Int): PiiDetection {
        val local = detection.rect
        require(fullWidth > 0 && fullHeight > 0 && tile.left >= 0 && tile.top >= 0 &&
            tile.right in (tile.left + 1)..fullWidth && tile.bottom in (tile.top + 1)..fullHeight)
        require(listOf(local.left, local.top, local.right, local.bottom).all { it.isFinite() } &&
            local.right > local.left && local.bottom > local.top) { "Invalid local PII box" }
        val width = (tile.right - tile.left).toFloat()
        val height = (tile.bottom - tile.top).toFloat()
        val clipped = RectF(
            local.left.coerceIn(0f, width), local.top.coerceIn(0f, height),
            local.right.coerceIn(0f, width), local.bottom.coerceIn(0f, height)
        )
        require(clipped.width() > 0 && clipped.height() > 0) { "PII box is outside decoded tile" }
        clipped.offset(tile.left.toFloat(), tile.top.toFloat())
        return detection.copy(rect = clipped)
    }

    /** Merge duplicate detections conservatively: unlike ordinary NMS,
     * the retained redaction rectangle must contain every suppressed box.
     * Uses both IoU and IoMin (containment) against the growing union until fixpoint
     * so clipped/nested detections from overlapping multi-scale tiles collapse to one box. */
    internal fun mergeRegionDetections(
        detections: List<PiiDetection>,
        threshold: Float = 0.45f,
        ioMinThreshold: Float = 0.65f,
    ): List<PiiDetection> {
        require(threshold.isFinite() && threshold in 0f..1f)
        require(ioMinThreshold.isFinite() && ioMinThreshold in 0f..1f)
        if (detections.size > MAX_DETECTIONS) {
            // A-P1-4: Merge every chunk BEFORE any cap so overlapping boxes combine before score pruning.
            var merged = emptyList<PiiDetection>()
            val chunkSize = MAX_DETECTIONS / 2
            var offset = 0
            while (offset < detections.size) {
                val end = minOf(detections.size, offset + chunkSize)
                val mergedChunk = mergeRegionDetections(detections.subList(offset, end), threshold, ioMinThreshold)
                val combined = ArrayList<PiiDetection>(merged.size + mergedChunk.size)
                combined.addAll(merged)
                combined.addAll(mergedChunk)
                merged = if (combined.size > MAX_DETECTIONS) {
                    // Merge again across chunk boundaries with relaxed non-recursive cap, then bound only post-merge.
                    mergeUnbounded(combined, threshold, ioMinThreshold)
                        .sortedByDescending { it.score }
                        .take(MAX_DETECTIONS)
                } else {
                    mergeRegionDetections(combined, threshold, ioMinThreshold)
                }
                offset = end
            }
            return merged
        }
        return mergeUnbounded(detections, threshold, ioMinThreshold)
    }

    private fun mergeUnbounded(
        detections: List<PiiDetection>,
        threshold: Float,
        ioMinThreshold: Float,
    ): List<PiiDetection> {
        val remaining = detections.sortedByDescending { it.score }.toMutableList()
        val result = mutableListOf<PiiDetection>()
        while (remaining.isNotEmpty()) {
            val best = remaining.removeAt(0)
            val union = RectF(best.rect)
            var mergedAny: Boolean
            do {
                mergedAny = false
                val iterator = remaining.iterator()
                while (iterator.hasNext()) {
                    val next = iterator.next()
                    if (
                        next.piiClass == best.piiClass &&
                        (
                            PiiNcnnEngine.calculateIoU(union, next.rect) > threshold ||
                                PiiNcnnEngine.calculateIoMin(union, next.rect) > ioMinThreshold
                            )
                    ) {
                        union.union(next.rect)
                        iterator.remove()
                        mergedAny = true
                    }
                }
            } while (mergedAny)
            result.add(best.copy(rect = union))
        }
        return result
    }

    @Suppress("DEPRECATION")
    fun scan(
        context: Context,
        file: File,
        expectedWidth: Int,
        expectedHeight: Int,
        ncnnEngine: PiiNcnnEngine?,
        confThreshold: Float,
        checkActive: () -> Unit = {}
    ): PiiScanSummary {
        require(file.isFile && file.length() > 0L) { "PII source file unavailable" }
        checkActive()

        val probe = ImagePreviewEngine.probeInfo(file)
            ?: throw IllegalStateException("PII source dimensions unreadable")
        check(probe.displayWidth == expectedWidth && probe.displayHeight == expectedHeight) {
            "PII source dimensions changed since import; refusing stale detections"
        }

        val found = mutableListOf<PiiDetection>()
        var droppedDetections = 0
        val successCounts = mutableMapOf<String, Int>()
        val firstFailureReason = mutableMapOf<String, String>()
        val missingPacks = LinkedHashSet<com.veilframe.app.ocr.packs.OcrPackId>()
        var anySummaryPartial = false
        var skippedTilePasses = 0

        fun recordSummary(summary: PiiScanSummary, countTransientErrors: Boolean) {
            summary.successfulEngines.forEach { engine ->
                successCounts[engine] = (successCounts[engine] ?: 0) + 1
            }
            summary.failedEngines.forEach { (engine, reason) ->
                if (!firstFailureReason.containsKey(engine)) {
                    firstFailureReason[engine] = reason
                }
                if (countTransientErrors) skippedTilePasses++
            }
            missingPacks.addAll(summary.missingOcrPacks)
            if (summary.partialCoverage) anySummaryPartial = true
        }

        // Stage 1: EXIF-upright full-image scan first (letterboxed/sampled <= 1920px).
        val stage1Bitmap = ImagePreviewEngine.decodePreviewBitmap(file, maxDim = STAGE1_PREVIEW_EDGE)
            ?: throw IllegalStateException("Cannot decode PII source image")
        val stage1Candidates = try {
            checkActive()
            val stage1Floor = minOf(confThreshold, STAGE1_CANDIDATE_FLOOR)
            val stage1Summary = PiiMultiModalDetector.detectAllSummary(
                context = context,
                ncnnEngine = ncnnEngine,
                bitmap = stage1Bitmap,
                targetWidth = probe.displayWidth,
                targetHeight = probe.displayHeight,
                confThreshold = stage1Floor,
                includeNcnn = true,
                includeBarcodes = true,
                includeOcrText = true
            )
            recordSummary(stage1Summary, countTransientErrors = false)
            for (det in stage1Summary.detections) {
                if (det.score >= confThreshold) {
                    if (found.size < MAX_DETECTIONS) found += det else droppedDetections++
                }
            }
            stage1Summary.detections
        } finally {
            stage1Bitmap.recycle()
        }

        // Small/HD images fit completely in Stage 1 without loss of detail.
        if (probe.displayWidth <= TILE_EDGE && probe.displayHeight <= TILE_EDGE) {
            val (successful, fatalFailures) = aggregateEngineHealth(successCounts, firstFailureReason)
            val isTruncated = droppedDetections > 0
            val isPartial = anySummaryPartial || missingPacks.isNotEmpty() || fatalFailures.isNotEmpty() || isTruncated
            return PiiScanSummary(
                detections = mergeRegionDetections(found),
                successfulEngines = successful,
                failedEngines = fatalFailures,
                partialCoverage = isPartial,
                scannedRegions = 1,
                totalRegions = 1,
                coverageNote = if (isPartial) {
                    buildString {
                        append("Scan incomplete")
                        if (isTruncated) append(" (truncated: $droppedDetections candidate(s) dropped at cap $MAX_DETECTIONS)")
                        if (missingPacks.isNotEmpty()) append(" (missing packs=${missingPacks.joinToString(",") { it.id }})")
                        if (fatalFailures.isNotEmpty()) append(" (failed=${fatalFailures.keys.joinToString(",")})")
                        append("; manual review required.")
                    }
                } else {
                    "Automated scan completed; manual review is still recommended because heuristic detection cannot prove zero remaining PII."
                },
                residualPiiGuaranteedAbsent = false,
                missingOcrPacks = missingPacks,
                truncated = isTruncated,
                droppedDetectionCount = droppedDetections,
            )
        }

        val allGridTiles = planUnboundedGridTiles(probe.displayWidth, probe.displayHeight)
        val decoder = try {
            BitmapRegionDecoder.newInstance(file.absolutePath, false)
        } catch (e: Exception) {
            Log.w(TAG, "BitmapRegionDecoder unavailable for ${file.name}: ${e.message}")
            null
        }

        if (decoder == null) {
            val (successful, fatalFailures) = aggregateEngineHealth(successCounts, firstFailureReason)
            return PiiScanSummary(
                detections = mergeRegionDetections(found),
                successfulEngines = successful,
                failedEngines = fatalFailures,
                partialCoverage = true,
                scannedRegions = 1,
                totalRegions = allGridTiles.size,
                coverageNote = "Full-frame preview scanned (<= ${STAGE1_PREVIEW_EDGE}px); container does not support region decoding."
            )
        }

        var scannedTiles = 0
        try {
            val (decDisplayW, decDisplayH) = ExifOrientationTransform.displayDimensions(
                decoder.width, decoder.height, probe.exifOrientation
            )
            check(decDisplayW == expectedWidth && decDisplayH == expectedHeight) {
                "PII source region geometry changed since import; refusing stale detections"
            }
            val geometry = ExifRasterGeometry(decoder.width, decoder.height, probe.exifOrientation)
            val selectedTiles = selectPriorityTiles(allGridTiles, stage1Candidates, MAX_SCAN_TILES)
            val regionOpts = BitmapFactory.Options().apply {
                inSampleSize = 1
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }

            for ((index, tile) in selectedTiles.withIndex()) {
                checkActive()
                val rawRect = geometry.rawBounds(tile.left, tile.top, tile.right, tile.bottom)
                val rawTileBitmap = decoder.decodeRegion(rawRect, regionOpts)
                    ?: run {
                        Log.w(TAG, "Tile ${index + 1}/${selectedTiles.size} decode returned null; marking partial coverage")
                        skippedTilePasses++
                        continue
                    }
                val orientedTile = try {
                    ExifOrientationTransform.applyToBitmap(rawTileBitmap, probe.exifOrientation, recycleSource = true)
                } catch (t: Throwable) {
                    if (!rawTileBitmap.isRecycled) rawTileBitmap.recycle()
                    throw t
                }
                try {
                    check(orientedTile.width == tile.width && orientedTile.height == tile.height) {
                        "PII region decoded at reduced resolution (${orientedTile.width}x${orientedTile.height} vs ${tile.width}x${tile.height})"
                    }
                    val tileSummary = PiiMultiModalDetector.detectAllSummary(
                        context = context,
                        ncnnEngine = ncnnEngine,
                        bitmap = orientedTile,
                        targetWidth = orientedTile.width,
                        targetHeight = orientedTile.height,
                        confThreshold = confThreshold,
                        includeNcnn = true,
                        includeBarcodes = true,
                        includeOcrText = true
                    )
                    recordSummary(tileSummary, countTransientErrors = true)
                    val mapped = tileSummary.detections.map {
                        toSource(it, tile, probe.displayWidth, probe.displayHeight)
                    }
                    for (det in mapped) {
                        if (found.size < MAX_DETECTIONS) {
                            found += det
                        } else {
                            droppedDetections++
                        }
                    }
                    scannedTiles++
                } finally {
                    orientedTile.recycle()
                }
                checkActive()
            }
        } finally {
            decoder.recycle()
        }

        val (successful, fatalFailures) = aggregateEngineHealth(successCounts, firstFailureReason)
        val isTruncated = droppedDetections > 0
        val isPartial = scannedTiles < allGridTiles.size || skippedTilePasses > 0 || anySummaryPartial || missingPacks.isNotEmpty() || fatalFailures.isNotEmpty() || isTruncated
        val note = if (isPartial) {
            buildString {
                append("Full preview + $scannedTiles of ${allGridTiles.size} native-resolution tiles scanned")
                if (isTruncated) {
                    append(" • truncated: $droppedDetections candidate(s) dropped at cap $MAX_DETECTIONS")
                }
                if (skippedTilePasses > 0) {
                    append(" ($skippedTilePasses localized pass error(s) bypassed because engines succeeded elsewhere)")
                }
                if (missingPacks.isNotEmpty()) {
                    append(" • missing pack(s): ${missingPacks.joinToString(",") { it.id }}")
                }
                append(". Inspect image before exporting.")
            }
        } else {
            "Automated tiled scan completed ($scannedTiles/${allGridTiles.size} native-resolution tiles); manual review is still recommended because heuristic detection cannot prove zero remaining PII."
        }

        return PiiScanSummary(
            detections = mergeRegionDetections(found),
            successfulEngines = successful,
            failedEngines = fatalFailures,
            partialCoverage = isPartial,
            scannedRegions = scannedTiles,
            totalRegions = allGridTiles.size,
            coverageNote = note,
            missingOcrPacks = missingPacks,
            truncated = isTruncated,
            droppedDetectionCount = droppedDetections,
        )
    }
}
