package com.veilframe.app.media

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.annotation.StringRes
import com.veilframe.app.R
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
        val targetFps: Double?,
        @param:StringRes val labelRes: Int = 0,
        val labelArg1: Int = 0,
        val labelArg2: Int = 0,
        val argCount: Int = 0,
    ) {
        fun localizedLabel(context: Context): String {
            if (labelRes == 0) return label
            return when (argCount) {
                2 -> context.getString(labelRes, labelArg1, labelArg2)
                1 -> context.getString(labelRes, labelArg1)
                else -> context.getString(labelRes)
            }
        }
    }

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

        val cfrLabel: String
        val cfrRes: Int
        val cfrArg1: Int
        when {
            sourceFps != null && sourceFps >= HIGH_CFR_FPS - 0.5 -> {
                cfrArg1 = HIGH_CFR_FPS.toInt()
                cfrLabel = "$cfrArg1 fps (cap)"
                cfrRes = R.string.vf_ml_target_fps_cap
            }
            cfrTargetInt == 120 -> {
                cfrArg1 = 120
                cfrLabel = "120 fps (CFR)"
                cfrRes = R.string.vf_ml_target_fps_cfr
            }
            else -> {
                cfrArg1 = 60
                cfrLabel = "60 fps (CFR)"
                cfrRes = R.string.vf_ml_target_fps_cfr
            }
        }

        val x2Target = sourceFps?.times(2.0)
        val x2Allowed = sourceFps == null || x2Target!! <= MAX_OUTPUT_FPS + 0.5
        val x2Label: String
        val x2Res: Int
        val x2Arg2: Int
        val x2Args: Int
        when {
            sourceFps == null -> {
                x2Label = "2× cadence"
                x2Res = R.string.vf_ml_chip_cadence
                x2Arg2 = 0
                x2Args = 1
            }
            !x2Allowed -> {
                x2Label = "2× (>120 fps cap)"
                x2Res = R.string.vf_ml_chip_cap
                x2Arg2 = 0
                x2Args = 1
            }
            isVfr -> {
                x2Arg2 = x2Target!!.roundToInt()
                x2Label = "2× (VFR ~$x2Arg2 fps)"
                x2Res = R.string.vf_ml_chip_vfr_approx
                x2Args = 2
            }
            else -> {
                x2Arg2 = x2Target!!.roundToInt()
                x2Label = "2× (~$x2Arg2 fps)"
                x2Res = R.string.vf_ml_chip_approx
                x2Args = 2
            }
        }

        val x4Target = sourceFps?.times(4.0)
        val x4Allowed = sourceFps == null || x4Target!! <= MAX_OUTPUT_FPS + 0.5
        val x4Label: String
        val x4Res: Int
        val x4Arg2: Int
        val x4Args: Int
        when {
            sourceFps == null -> {
                x4Label = "4× cadence"
                x4Res = R.string.vf_ml_chip_cadence
                x4Arg2 = 0
                x4Args = 1
            }
            !x4Allowed -> {
                x4Label = "4× (>120 fps cap)"
                x4Res = R.string.vf_ml_chip_cap
                x4Arg2 = 0
                x4Args = 1
            }
            isVfr -> {
                x4Arg2 = x4Target!!.roundToInt()
                x4Label = "4× (VFR ~$x4Arg2 fps)"
                x4Res = R.string.vf_ml_chip_vfr_approx
                x4Args = 2
            }
            else -> {
                x4Arg2 = x4Target!!.roundToInt()
                x4Label = "4× (~$x4Arg2 fps)"
                x4Res = R.string.vf_ml_chip_approx
                x4Args = 2
            }
        }

        return DynamicRateUiState(
            cfrTargetFps = cfrTarget,
            cfrChip = RateChipSpec(
                label = cfrLabel,
                enabled = !isProcessing,
                targetFps = cfrTarget,
                labelRes = cfrRes,
                labelArg1 = cfrArg1,
                argCount = 1,
            ),
            x2Chip = RateChipSpec(
                label = x2Label,
                enabled = !isProcessing && x2Allowed,
                targetFps = x2Target?.coerceAtMost(MAX_OUTPUT_FPS),
                labelRes = x2Res,
                labelArg1 = 2,
                labelArg2 = x2Arg2,
                argCount = x2Args,
            ),
            x4Chip = RateChipSpec(
                label = x4Label,
                enabled = !isProcessing && x4Allowed,
                targetFps = x4Target?.coerceAtMost(MAX_OUTPUT_FPS),
                labelRes = x4Res,
                labelArg1 = 4,
                labelArg2 = x4Arg2,
                argCount = x4Args,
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
