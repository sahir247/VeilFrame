package com.veilframe.app.media

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Computes dynamic target frame rate labels, availability, and CFR output targets
 * independently of the selected interpolation method.
 */
object MotionLabCadencePlanner {

    const val DEFAULT_CFR_FPS = 60.0
    const val HIGH_CFR_FPS = 120.0
    const val MAX_OUTPUT_FPS = 120.0

    data class SourceCadenceInfo(
        val measuredFps: Double?,
        val isVfr: Boolean,
        val sampledFrameCount: Int
    )

    data class RateChipSpec(
        val label: String,
        val enabled: Boolean,
        val targetFps: Double?
    )

    data class DynamicRateUiState(
        val cfrTargetFps: Double,
        val cfrChip: RateChipSpec,
        val x2Chip: RateChipSpec,
        val x4Chip: RateChipSpec
    )

    /**
     * Picks a meaningful CFR target above high-frame-rate inputs instead of no-op 60->60.
     * Inputs below 48 fps normalize to 60 fps CFR; 48..120 fps target 120 fps CFR.
     */
    fun chooseDynamicCfrTargetFps(sourceFps: Double?): Double {
        if (sourceFps == null || !sourceFps.isFinite() || sourceFps <= 0.0) return DEFAULT_CFR_FPS
        return if (sourceFps < 48.0) DEFAULT_CFR_FPS else HIGH_CFR_FPS
    }

    fun computeRateOptions(
        sourceFps: Double?,
        isVfr: Boolean,
        isProcessing: Boolean
    ): DynamicRateUiState {
        val cfrTarget = chooseDynamicCfrTargetFps(sourceFps)
        val cfrTargetInt = cfrTarget.roundToInt()

        val cfrLabel = when {
            sourceFps != null && sourceFps >= HIGH_CFR_FPS - 0.5 -> "${HIGH_CFR_FPS.toInt()} fps (cap)"
            cfrTargetInt == 120 -> "120 fps (CFR)"
            else -> "60 fps (CFR)"
        }

        val x2Target = sourceFps?.times(2.0)
        val x2Allowed = sourceFps == null || x2Target!! <= MAX_OUTPUT_FPS + 0.5
        val x2Label = when {
            sourceFps == null -> "2× cadence"
            !x2Allowed -> "2× (>120 fps cap)"
            isVfr -> "2× (VFR ~${x2Target!!.roundToInt()} fps)"
            else -> "2× (~${x2Target!!.roundToInt()} fps)"
        }

        val x4Target = sourceFps?.times(4.0)
        val x4Allowed = sourceFps == null || x4Target!! <= MAX_OUTPUT_FPS + 0.5
        val x4Label = when {
            sourceFps == null -> "4× cadence"
            !x4Allowed -> "4× (>120 fps cap)"
            isVfr -> "4× (VFR ~${x4Target!!.roundToInt()} fps)"
            else -> "4× (~${x4Target!!.roundToInt()} fps)"
        }

        return DynamicRateUiState(
            cfrTargetFps = cfrTarget,
            cfrChip = RateChipSpec(
                label = cfrLabel,
                enabled = !isProcessing,
                targetFps = cfrTarget
            ),
            x2Chip = RateChipSpec(
                label = x2Label,
                enabled = !isProcessing && x2Allowed,
                targetFps = x2Target?.coerceAtMost(MAX_OUTPUT_FPS)
            ),
            x4Chip = RateChipSpec(
                label = x4Label,
                enabled = !isProcessing && x4Allowed,
                targetFps = x4Target?.coerceAtMost(MAX_OUTPUT_FPS)
            )
        )
    }

    /**
     * Inspects compressed packet timestamps via MediaExtractor (zero frame decoding)
     * to measure source FPS and detect VFR vs CFR cadence directly on content:// or file:// URIs.
     */
    fun probeVideoCadence(context: Context, uri: Uri, maxProbePackets: Int = 240): SourceCadenceInfo {
        val extractor = MediaExtractor()
        try {
            if (uri.scheme == "file" && uri.path != null) {
                extractor.setDataSource(uri.path!!)
            } else {
                extractor.setDataSource(context, uri, null)
            }
            var videoTrack = -1
            var trackFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/")) {
                    videoTrack = i
                    trackFormat = fmt
                    break
                }
            }
            if (videoTrack < 0 || trackFormat == null) {
                return SourceCadenceInfo(measuredFps = null, isVfr = false, sampledFrameCount = 0)
            }
            extractor.selectTrack(videoTrack)

            val ptsList = ArrayList<Long>(maxProbePackets)
            var reachedEof = false
            while (ptsList.size < maxProbePackets) {
                val pts = extractor.sampleTime
                if (pts < 0L) {
                    reachedEof = true
                    break
                }
                ptsList.add(pts)
                if (!extractor.advance()) {
                    reachedEof = true
                    break
                }
            }
            val sortedRaw = ptsList.sorted()
            // If we stopped mid-GOP before EOF, drop the last 8 packets so delayed B-frames
            // don't leave a false gap at the truncation boundary.
            val sorted = if (!reachedEof && sortedRaw.size > 32) {
                sortedRaw.dropLast(8)
            } else {
                sortedRaw
            }
            if (sorted.size >= 3) {
                val deltas = sorted.zipWithNext { a, b -> b - a }.filter { it > 0L }
                if (deltas.isNotEmpty()) {
                    val nominalPeriod = deltas.sorted()[deltas.size / 2].toDouble()
                    val isVfr = deltas.any { abs(it - nominalPeriod) > 2.0 }
                    val spanUs = (sorted.last() - sorted.first()).toDouble()
                    val fps = if (isVfr && spanUs > 0.0) {
                        (sorted.size - 1) * 1_000_000.0 / spanUs
                    } else {
                        1_000_000.0 / nominalPeriod
                    }
                    val snappedFps = when {
                        !isVfr && abs(nominalPeriod - 1_000_000.0 / 10.0) <= 1.0 -> 10.0
                        !isVfr && abs(nominalPeriod - 1_000_000.0 / 120.0) <= 1.0 -> 120.0
                        else -> fps
                    }
                    if (snappedFps.isFinite() && snappedFps in 1.0..240.0) {
                        return SourceCadenceInfo(
                            measuredFps = snappedFps,
                            isVfr = isVfr,
                            sampledFrameCount = sorted.size
                        )
                    }
                }
            }
            val metaFps = if (trackFormat.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                runCatching { trackFormat.getInteger(MediaFormat.KEY_FRAME_RATE).toDouble() }.getOrNull()
                    ?: runCatching { trackFormat.getFloat(MediaFormat.KEY_FRAME_RATE).toDouble() }.getOrNull()
            } else null
            return SourceCadenceInfo(
                measuredFps = metaFps?.takeIf { it.isFinite() && it in 1.0..240.0 },
                isVfr = false,
                sampledFrameCount = sorted.size
            )
        } catch (_: Exception) {
            return SourceCadenceInfo(measuredFps = null, isVfr = false, sampledFrameCount = 0)
        } finally {
            runCatching { extractor.release() }
        }
    }

    fun formatCadenceSummary(durationS: Long, info: SourceCadenceInfo?): String {
        val fps = info?.measuredFps
        if (fps == null || !fps.isFinite() || fps <= 0.0) return "${durationS}s"
        val fpsText = String.format(Locale.US, "%.1f", fps)
        val vfrTag = if (info.isVfr) " (VFR)" else ""
        return "${durationS}s · ~$fpsText fps$vfrTag"
    }

    fun readOutputResolution(file: File): String? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
            val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
            val rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (w == null || h == null || w <= 0 || h <= 0) null
            else if (rot == 90 || rot == 270) "${h}×${w}" else "${w}×${h}"
        } catch (_: Exception) {
            null
        } finally {
            try { retriever.release() } catch (_: Exception) {}
        }
    }
}
