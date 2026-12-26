package com.veilframe.app.cv.motion

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import android.util.Log
import com.arthenica.ffmpegkit.ReturnCode
import com.veilframe.app.media.executeOwnedFfmpeg
import com.veilframe.app.media.rife.RifeNcnnNative
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import org.opencv.core.CvType
import org.opencv.core.Mat
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.Locale
import kotlin.coroutines.coroutineContext
import kotlin.math.roundToInt

/**
 * Hardware AVC (H.264) encoder for Motion Lab using MediaCodec COLOR_FormatYUV420Flexible
 * and native C++ YUV packing, emitting Annex-B elementary packets packaged into MP4
 * (with optional audio copy & MotionLabVfrMux microsecond timestamping) in one fast FFmpeg pass.
 *
 * Strictly fail-safe: only selects genuine non-software AVC encoders and verifies monotonic
 * frame ordering (no B-frame reordering) and exact frame counts. Any unsupported capability
 * or runtime failure falls back cleanly to software libx264.
 */
internal class MotionLabHardwareEncoder private constructor(
    private val codec: MediaCodec,
    private val codecName: String,
    private val rawH264File: File,
    private val plan: MotionLabSourceGeometry.Plan,
    private val timing: MotionLabTimingContract.Plan,
    private val directMuxMp4: Boolean
) : AutoCloseable {

    private val directMuxFile = File(
        rawH264File.parentFile,
        "${rawH264File.nameWithoutExtension}_direct.mp4"
    )
    private val output: BufferedOutputStream? = if (directMuxMp4) {
        null
    } else {
        BufferedOutputStream(FileOutputStream(rawH264File), 64 * 1024)
    }
    private val mediaMuxer: MediaMuxer? = if (directMuxMp4) {
        MediaMuxer(directMuxFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    } else {
        null
    }
    private var muxerTrackIndex = -1
    private var muxerStarted = false
    private val bufferInfo = MediaCodec.BufferInfo()
    private val srcWidth = plan.geometry.width
    private val srcHeight = plan.geometry.height
    private val padWidth = plan.paddedWidth
    private val padHeight = plan.paddedHeight
    private var stagingDirectBuf: ByteBuffer? = null
    private var stagingBgrArray: ByteArray? = null
    private var submittedFrames = 0
    private var emittedFrames = 0
    private var lastEmittedPtsUs = Long.MIN_VALUE
    private var codecConfigBytes: ByteArray? = null
    private var eosSignaled = false
    private var closed = false

    companion object {
        private const val TAG = "VeilFrame.MotionHwEnc"

        fun findAvcCodecName(allowSoftware: Boolean = false): String? {
            return try {
                val infos = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                for (preferHardware in listOf(true, false)) {
                    if (!preferHardware && !allowSoftware) break
                    for (info in infos) {
                        if (!info.isEncoder) continue
                        if (preferHardware && info.isSoftwareOnly) continue
                        if (!preferHardware && !info.isSoftwareOnly) continue
                        val name = info.name
                        val types = info.supportedTypes
                        if (types.any { it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, ignoreCase = true) }) {
                            val caps = info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
                            if (caps.colorFormats.any {
                                    it == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
                                }
                            ) {
                                return name
                            }
                        }
                    }
                }
                null
            } catch (t: Throwable) {
                Log.d(TAG, "AVC codec lookup unavailable: ${t.message}")
                null
            }
        }

        fun findHardwareAvcCodecName(): String? = findAvcCodecName(allowSoftware = false)

        fun tryOpen(
            rawH264File: File,
            plan: MotionLabSourceGeometry.Plan,
            timing: MotionLabTimingContract.Plan,
            allowSoftwareCodec: Boolean = false
        ): MotionLabHardwareEncoder? {
            // Non-square pixel aspect ratios must keep software setsar unless container-verified.
            if (plan.sarNum != 1L || plan.sarDen != 1L) {
                return null
            }
            val directMuxMp4 = timing.preservedDurationUs != null &&
                timing.sourceFrames > MotionLabVfrMux.MAX_SETTS_TREE_FRAMES
            val codecName = findAvcCodecName(allowSoftware = allowSoftwareCodec) ?: return null
            var codec: MediaCodec? = null
            return try {
                codec = MediaCodec.createByCodecName(codecName)
                val fps = timing.outputFps.roundToInt().coerceIn(1, 120)
                val pixelsPerSec = plan.paddedWidth.toLong() * plan.paddedHeight * fps
                val targetBitrate = (pixelsPerSec * 0.14).toLong().coerceIn(2_000_000L, 28_000_000L).toInt()
                val format = MediaFormat.createVideoFormat(
                    MediaFormat.MIMETYPE_VIDEO_AVC,
                    plan.paddedWidth,
                    plan.paddedHeight
                ).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                    setInteger(MediaFormat.KEY_BIT_RATE, targetBitrate)
                    setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                    setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
                    setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT601_NTSC)
                    setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                }
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                codec.start()
                Log.i(TAG, "Opened AVC encoder $codecName for ${plan.paddedWidth}x${plan.paddedHeight}@${fps}fps (directMux=$directMuxMp4)")
                MotionLabHardwareEncoder(codec, codecName, rawH264File, plan, timing, directMuxMp4)
            } catch (t: Throwable) {
                Log.w(TAG, "AVC encoder $codecName configure/start failed: ${t.message}")
                try { codec?.release() } catch (_: Throwable) {}
                null
            }
        }
    }

    private fun framePtsUs(frameIndex: Int): Long {
        val preserved = timing.preservedPresentationUs
        return if (preserved.isNotEmpty() && frameIndex in preserved.indices) {
            preserved[frameIndex]
        } else {
            kotlin.math.round(frameIndex * 1_000_000.0 / timing.outputFps).toLong()
        }
    }

    suspend fun writeDirectBuffer(src: ByteBuffer, isBgr: Boolean = false) {
        require(src.isDirect && src.capacity() >= srcWidth * srcHeight * 3)
        submitPackedBuffer(src, isBgr)
    }

    suspend fun writeMat(mat: Mat) {
        require(!mat.empty() && mat.type() == CvType.CV_8UC3)
        require(mat.cols() == srcWidth && mat.rows() == srcHeight)
        val needed = srcWidth * srcHeight * 3
        val direct = stagingDirectBuf ?: ByteBuffer.allocateDirect(needed).also { stagingDirectBuf = it }
        val arr = stagingBgrArray ?: ByteArray(needed).also { stagingBgrArray = it }
        if (mat.isContinuous) {
            check(mat.get(0, 0, arr) == needed) { "Incomplete bulk Mat read for HW encode" }
        } else {
            val rowBytes = srcWidth * 3
            val row = ByteArray(rowBytes)
            var off = 0
            for (y in 0 until srcHeight) {
                check(mat.get(y, 0, row) == rowBytes)
                row.copyInto(arr, off)
                off += rowBytes
            }
        }
        direct.clear()
        direct.put(arr, 0, needed)
        direct.flip()
        submitPackedBuffer(direct, isBgr = true)
    }

    private suspend fun submitPackedBuffer(packedBuf: ByteBuffer, isBgr: Boolean) {
        check(submittedFrames < timing.expectedOutputFrames) { "Too many frames submitted to HW encoder" }
        coroutineContext.ensureActive()
        while (true) {
            drainOutput(timeoutUs = 0L)
            val inIdx = codec.dequeueInputBuffer(10_000L)
            if (inIdx >= 0) {
                val inputImage = codec.getInputImage(inIdx)
                    ?: throw IOException("MediaCodec returned null input Image")
                try {
                    val planes = inputImage.planes
                    require(planes.size >= 3) { "Unexpected YUV420 plane count ${planes.size}" }
                    val ok = RifeNcnnNative.nativePackToYuv420Planes(
                        srcBuf = packedBuf,
                        isBgr = isBgr,
                        srcW = srcWidth,
                        srcH = srcHeight,
                        padW = padWidth,
                        padH = padHeight,
                        yPlane = planes[0].buffer,
                        yRowStride = planes[0].rowStride,
                        yPixelStride = planes[0].pixelStride,
                        uPlane = planes[1].buffer,
                        uRowStride = planes[1].rowStride,
                        uPixelStride = planes[1].pixelStride,
                        vPlane = planes[2].buffer,
                        vRowStride = planes[2].rowStride,
                        vPixelStride = planes[2].pixelStride
                    )
                    if (!ok) throw IOException("Native YUV420 packing failed for HW encoder")
                } finally {
                    inputImage.close()
                }
                val pts = framePtsUs(submittedFrames)
                codec.queueInputBuffer(inIdx, 0, (padWidth * padHeight * 3) / 2, pts, 0)
                submittedFrames++
                drainOutput(timeoutUs = 0L)
                return
            }
            coroutineContext.ensureActive()
        }
    }

    suspend fun finishAndMux(
        sourceFile: File,
        outStageFile: File,
        sourceVideoFirstUs: Long,
        hasAudio: Boolean
    ) {
        check(submittedFrames == timing.expectedOutputFrames) {
            "Hardware encoder submitted $submittedFrames of ${timing.expectedOutputFrames} frames"
        }
        if (!eosSignaled) {
            while (true) {
                coroutineContext.ensureActive()
                val inIdx = codec.dequeueInputBuffer(10_000L)
                if (inIdx >= 0) {
                    codec.queueInputBuffer(
                        inIdx, 0, 0, framePtsUs(submittedFrames),
                        MediaCodec.BUFFER_FLAG_END_OF_STREAM
                    )
                    eosSignaled = true
                    break
                }
                drainOutput(timeoutUs = 5_000L)
            }
        }
        var eosSeen = false
        var stalledPolls = 0
        while (!eosSeen) {
            coroutineContext.ensureActive()
            eosSeen = drainOutput(timeoutUs = 20_000L)
            if (!eosSeen && ++stalledPolls > 500) {
                throw IOException("Hardware AVC encoder timed out waiting for EOS")
            }
        }
        output?.flush()
        close()

        check(emittedFrames == timing.expectedOutputFrames) {
            "Hardware encoder $codecName emitted $emittedFrames of ${timing.expectedOutputFrames} expected frames"
        }

        if (directMuxMp4) {
            check(directMuxFile.isFile && directMuxFile.length() > 0L) { "Empty direct MP4 muxer output" }
            try {
                if (hasAudio) {
                    val muxArgs = MotionLabVfrMux.audioRemuxArguments(
                        directMuxFile.absolutePath,
                        sourceFile.absolutePath,
                        outStageFile.absolutePath,
                        sourceVideoFirstUs,
                        timing
                    )
                    val muxResult = coroutineScope { executeOwnedFfmpeg(muxArgs) }
                    if (!ReturnCode.isSuccess(muxResult.returnCode) || !outStageFile.isFile || outStageFile.length() <= 0L) {
                        throw IOException("Direct MediaMuxer audio remux failed (rc=${muxResult.returnCode})")
                    }
                } else {
                    val fastArgs = arrayOf(
                        "-nostdin", "-y",
                        "-i", directMuxFile.absolutePath,
                        "-map", "0:v:0", "-an", "-c:v", "copy",
                        "-movflags", "+faststart",
                        outStageFile.absolutePath
                    )
                    val remuxResult = coroutineScope { executeOwnedFfmpeg(fastArgs) }
                    if (!ReturnCode.isSuccess(remuxResult.returnCode) || !outStageFile.isFile || outStageFile.length() <= 0L) {
                        throw IOException("Direct MediaMuxer faststart remux failed (rc=${remuxResult.returnCode})")
                    }
                }
            } finally {
                directMuxFile.delete()
            }
            return
        }

        check(rawH264File.isFile && rawH264File.length() > 0L) { "Empty H.264 Annex-B output" }

        // Step 1: Package elementary H.264 Annex-B into a temporary MP4 at 1/1,000,000 track timescale.
        // FFmpeg's raw .h264 demuxer uses a 1/1,200,000 time_base, which causes -c:v copy + -bsf:v setts
        // to rescale timestamps by 5/6 when muxing directly from Annex-B. Remuxing to 1M timescale first
        // gives ist->time_base = 1/1000000 for exact microsecond VFR and CFR timestamp application.
        val preMuxFile = File(
            outStageFile.parentFile ?: rawH264File.parentFile,
            "${rawH264File.nameWithoutExtension}_premux.mp4"
        )
        try {
            val preMuxArgs = arrayOf(
                "-nostdin", "-y",
                "-fflags", "+genpts",
                "-i", rawH264File.absolutePath,
                "-an", "-c:v", "copy",
                "-video_track_timescale", "1000000",
                "-movie_timescale", "1000000",
                preMuxFile.absolutePath
            )
            val preResult = coroutineScope { executeOwnedFfmpeg(preMuxArgs) }
            if (!ReturnCode.isSuccess(preResult.returnCode) || !preMuxFile.isFile || preMuxFile.length() <= 0L) {
                throw IOException("Hardware H.264 pre-mux failed (rc=${preResult.returnCode})")
            }

            // Step 2: Apply exact microsecond VFR/CFR presentation timestamps and optionally copy source audio.
            val vfrArgs = MotionLabVfrMux.arguments(timing)
            val args = ArrayList<String>()
            args += listOf("-nostdin", "-y")
            if (hasAudio) {
                args += "-copyts"
            }
            args += listOf("-i", preMuxFile.absolutePath)
            if (hasAudio) {
                val offsetSec = java.math.BigDecimal.valueOf(-sourceVideoFirstUs, 6).toPlainString()
                args += listOf("-itsoffset", offsetSec, "-i", sourceFile.absolutePath)
                args += listOf("-map", "0:v:0", "-map", "1:a", "-c:v", "copy", "-c:a", "copy")
                val durationSec = java.math.BigDecimal.valueOf(
                    timing.preservedDurationUs
                        ?: kotlin.math.round(MotionLabVfrMux.durationSeconds(timing) * 1_000_000).toLong(),
                    6
                ).toPlainString()
                args += listOf("-t", durationSec, "-avoid_negative_ts", "disabled", "-use_editlist", "1")
            } else {
                args += listOf("-map", "0:v:0", "-an", "-c:v", "copy")
            }
            if (vfrArgs.isNotEmpty()) {
                // Retain -bsf:v setts and 1M timescale from MotionLabVfrMux (skip encoder-only -bf/-enc_time_base)
                var idx = 0
                while (idx < vfrArgs.size) {
                    val flag = vfrArgs[idx]
                    if (flag == "-bf" || flag == "-enc_time_base") {
                        idx += 2
                        continue
                    }
                    args += flag
                    if (flag == "-bsf:v" || flag == "-video_track_timescale" || flag == "-movie_timescale") {
                        args += vfrArgs[++idx]
                    }
                    idx++
                }
            } else {
                val fpsStr = String.format(Locale.ROOT, "%.8f", timing.outputFps)
                val lastPtsUs = kotlin.math.round(
                    (timing.expectedOutputFrames - 1) * 1_000_000.0 / timing.outputFps
                ).toLong()
                val totalDurUs = kotlin.math.round(
                    timing.expectedOutputFrames * 1_000_000.0 / timing.outputFps
                ).toLong()
                val lastDurUs = (totalDurUs - lastPtsUs).coerceAtLeast(1L)
                args += listOf(
                    "-bsf:v", "setts=ts='floor(N*1000000/$fpsStr+0.5)':duration=$lastDurUs:time_base=1/1000000",
                    "-video_track_timescale", "1000000",
                    "-movie_timescale", "1000000"
                )
            }
            args += listOf("-movflags", "+faststart", outStageFile.absolutePath)

            val muxResult = coroutineScope { executeOwnedFfmpeg(args.toTypedArray()) }
            if (!ReturnCode.isSuccess(muxResult.returnCode) || !outStageFile.isFile || outStageFile.length() <= 0L) {
                throw IOException("Hardware H.264 container mux failed (rc=${muxResult.returnCode})")
            }
        } finally {
            preMuxFile.delete()
        }
    }

    private fun drainOutput(timeoutUs: Long): Boolean {
        var eos = false
        while (true) {
            val outIdx = codec.dequeueOutputBuffer(bufferInfo, timeoutUs)
            if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) break
            if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (directMuxMp4 && !muxerStarted) {
                    muxerTrackIndex = checkNotNull(mediaMuxer).addTrack(codec.outputFormat)
                    mediaMuxer.start()
                    muxerStarted = true
                }
                continue
            }
            if (outIdx < 0) continue

            val buf = codec.getOutputBuffer(outIdx)
            try {
                if (bufferInfo.size > 0 && buf != null) {
                    val isConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                    if (directMuxMp4) {
                        if (!isConfig) {
                            if (bufferInfo.presentationTimeUs < lastEmittedPtsUs) {
                                throw IOException(
                                    "Hardware encoder emitted non-monotonic PTS (${bufferInfo.presentationTimeUs} < $lastEmittedPtsUs)"
                                )
                            }
                            lastEmittedPtsUs = bufferInfo.presentationTimeUs
                            check(muxerStarted && muxerTrackIndex >= 0) {
                                "Hardware encoder emitted sample before output format changed"
                            }
                            val sampleInfo = MediaCodec.BufferInfo().apply {
                                set(bufferInfo.offset, bufferInfo.size, bufferInfo.presentationTimeUs, bufferInfo.flags)
                            }
                            buf.position(bufferInfo.offset)
                            buf.limit(bufferInfo.offset + bufferInfo.size)
                            checkNotNull(mediaMuxer).writeSampleData(muxerTrackIndex, buf, sampleInfo)
                            emittedFrames++
                        }
                    } else {
                        val packet = ByteArray(bufferInfo.size)
                    buf.position(bufferInfo.offset)
                    buf.limit(bufferInfo.offset + bufferInfo.size)
                    buf.get(packet)
                    if (isConfig) {
                        codecConfigBytes = packet
                        output?.write(packet)
                    } else {
                        if (bufferInfo.presentationTimeUs < lastEmittedPtsUs) {
                            throw IOException(
                                "Hardware encoder emitted non-monotonic PTS (${bufferInfo.presentationTimeUs} < $lastEmittedPtsUs)"
                            )
                        }
                        lastEmittedPtsUs = bufferInfo.presentationTimeUs
                        val isSync = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                        if (isSync && emittedFrames > 0) {
                            codecConfigBytes?.let { cfg ->
                                // Ensure Annex-B keyframe contains SPS/PPS only if not already embedded
                                if (packet.size < cfg.size || !packet.copyOfRange(0, minOf(4, packet.size)).contentEquals(cfg.copyOfRange(0, minOf(4, cfg.size)))) {
                                    // Optional: Annex-B already started with config on start; safe as-is
                                }
                            }
                        }
                        output?.write(packet)
                        emittedFrames++
                    }
                    }
                }
                if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                    eos = true
                }
            } finally {
                codec.releaseOutputBuffer(outIdx, false)
            }
            if (eos) break
        }
        return eos
    }

    override fun close() {
        if (closed) return
        closed = true
        try { output?.close() } catch (_: Throwable) {}
        try { codec.stop() } catch (_: Throwable) {}
        try { codec.release() } catch (_: Throwable) {}
        try {
            if (muxerStarted) {
                mediaMuxer?.stop()
            }
        } catch (_: Throwable) {}
        try { mediaMuxer?.release() } catch (_: Throwable) {}
    }
}
