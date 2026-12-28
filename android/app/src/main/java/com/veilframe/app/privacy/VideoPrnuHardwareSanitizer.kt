package com.veilframe.app.privacy

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFmpegSession
import com.arthenica.ffmpegkit.ReturnCode
import com.veilframe.app.media.rife.RifeNcnnNative
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.IOException
import java.math.BigDecimal
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Hardware AVC (`MediaCodec`) PRNU sanitization encoder with C++ native temporal dithering
 * and YUV420 planar packing. Preserves exact sorted presentation timestamps (VFR/CFR),
 * strips container metadata/chapters cleanly, and optionally copies source audio without
 * running CPU libx264 encode.
 *
 * Returns `null` when hardware encoding is not applicable (e.g. `.webm`, metadata-only mode,
 * or non-Android/JVM without hardware AVC codecs) so callers can fall back deterministically.
 */
internal object VideoPrnuHardwareSanitizer {

    private const val TAG = "VeilFrame.VideoHwPrnu"
    private const val MAX_HARDWARE_FRAMES = 18_000
    private const val STALL_TIMEOUT_MS = 30_000L

    private data class NoiseSpec(
        val lumaAmp: Int,
        val chromaAmp: Int,
        val defaultCrf: Int,
        val scaleX: Double,
        val scaleY: Double
    )

    private data class MediaProbe(
        val displayWidth: Int,
        val displayHeight: Int,
        val relativePtsUs: LongArray,
        val firstVideoPtsUs: Long,
        val frameStepUs: Long,
        val nominalFps: Double,
        val hasAudio: Boolean
    )

    internal fun findHardwareAvcCodecName(): String? {
        return try {
            val infos = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            for (info in infos) {
                if (!info.isEncoder || info.isSoftwareOnly) continue
                val types = info.supportedTypes
                if (types.any { it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, ignoreCase = true) }) {
                    val caps = info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
                    if (caps.colorFormats.any {
                            it == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
                        }
                    ) {
                        return info.name
                    }
                }
            }
            null
        } catch (t: Throwable) {
            Log.d(TAG, "Hardware AVC lookup unavailable: ${t.message}")
            null
        }
    }

    internal fun targetBitrate(width: Int, height: Int, fps: Double, crf: Int): Int {
        val bpp = when (crf.coerceIn(14, 34)) {
            in 14..18 -> 0.24
            in 19..21 -> 0.18
            in 22..24 -> 0.14
            in 25..28 -> 0.10
            else -> 0.07
        }
        val pixelsPerSec = width.toLong() * height.toLong() * fps.coerceIn(1.0, 120.0)
        return (pixelsPerSec * bpp).toLong().coerceIn(1_500_000L, 35_000_000L).toInt()
    }

    private fun resolveNoiseSpec(noiseLevel: String, reencodeBitstream: Boolean): NoiseSpec? {
        return when (noiseLevel.lowercase(Locale.ROOT)) {
            "high", "stealth", "aggressive" -> NoiseSpec(8, 4, 23, 0.963, 0.957)
            "medium" -> NoiseSpec(4, 0, 22, 0.971, 0.967)
            "low" -> NoiseSpec(2, 0, 20, 0.982, 0.979)
            else -> if (reencodeBitstream) NoiseSpec(0, 0, 24, 1.0, 1.0) else null
        }
    }

    fun trySanitize(
        inputPath: String,
        outputPath: String,
        noiseLevel: String,
        scrubAudio: Boolean,
        crf: Int?,
        stripExif: Boolean,
        enableAsymmetricScale: Boolean,
        reencodeBitstream: Boolean,
        isCancelled: () -> Boolean = { false }
    ): VideoSanitizationResult? {
        if (outputPath.endsWith(".webm", ignoreCase = true)) return null
        val spec = resolveNoiseSpec(noiseLevel, reencodeBitstream) ?: return null
        val hwCodecName = findHardwareAvcCodecName() ?: return null

        val inFile = File(inputPath)
        val outFile = File(outputPath)
        if (!inFile.isFile || inFile.length() <= 0L) return null
        if (isCancelled()) return null

        val probe = probeMedia(inFile, isCancelled) ?: return null
        val sx = if (enableAsymmetricScale) spec.scaleX else 1.0
        val sy = if (enableAsymmetricScale) spec.scaleY else 1.0
        val scaledW = if (sx != 1.0) (probe.displayWidth * sx).roundToInt().coerceAtLeast(16) else probe.displayWidth
        val scaledH = if (sy != 1.0) (probe.displayHeight * sy).roundToInt().coerceAtLeast(16) else probe.displayHeight
        val encW = ((scaledW + 1) and 1.inv()).coerceIn(16, 8192)
        val encH = ((scaledH + 1) and 1.inv()).coerceIn(16, 8192)
        if (encW.toLong() * encH.toLong() > 16_777_216L) return null

        val vfFilter = when {
            scaledW != probe.displayWidth || scaledH != probe.displayHeight ->
                "scale=$scaledW:$scaledH:flags=bicubic,pad=$encW:$encH:(ow-iw)/2:(oh-ih)/2"
            encW != probe.displayWidth || encH != probe.displayHeight ->
                "pad=$encW:$encH:(ow-iw)/2:(oh-ih)/2"
            else -> null
        }

        outFile.parentFile?.mkdirs()
        val outExt = outFile.extension.lowercase(Locale.ROOT).ifEmpty { "mp4" }
        val stageMp4 = File.createTempFile("vf_hw_prnu_", ".mp4", outFile.parentFile)
        val stageFinal = File.createTempFile("vf_hw_final_", ".$outExt", outFile.parentFile)

        val activeDecodeSessionId = AtomicLong(-1L)
        var committed = false
        var codec: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false

        try {
            if (isCancelled()) return null
            val bitrate = targetBitrate(encW, encH, probe.nominalFps, crf ?: spec.defaultCrf)
            val fpsInt = probe.nominalFps.roundToInt().coerceIn(1, 120)
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, encW, encH).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE, fpsInt)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
                setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT601_NTSC)
                setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            }

            val activeCodec = MediaCodec.createByCodecName(hwCodecName)
            codec = activeCodec
            activeCodec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            activeCodec.start()

            val activeMuxer = MediaMuxer(stageMp4.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = activeMuxer
            var muxTrack = -1
            val bufferInfo = MediaCodec.BufferInfo()
            var emittedFrames = 0
            var lastEmittedPtsUs = Long.MIN_VALUE

            fun drainEncoder(timeoutUs: Long): Boolean {
                var eos = false
                while (true) {
                    val outIdx = activeCodec.dequeueOutputBuffer(bufferInfo, timeoutUs)
                    if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) break
                    if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        if (!muxerStarted) {
                            muxTrack = activeMuxer.addTrack(activeCodec.outputFormat)
                            activeMuxer.start()
                            muxerStarted = true
                        }
                        continue
                    }
                    if (outIdx < 0) continue

                    val outBuf = activeCodec.getOutputBuffer(outIdx)
                    try {
                        val isConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                        if (bufferInfo.size > 0 && outBuf != null && !isConfig) {
                            if (!muxerStarted) {
                                throw IOException("Hardware encoder emitted sample before output format changed")
                            }
                            if (bufferInfo.presentationTimeUs < lastEmittedPtsUs) {
                                throw IOException("Hardware encoder emitted non-monotonic PTS")
                            }
                            lastEmittedPtsUs = bufferInfo.presentationTimeUs
                            outBuf.position(bufferInfo.offset)
                            outBuf.limit(bufferInfo.offset + bufferInfo.size)
                            activeMuxer.writeSampleData(muxTrack, outBuf, bufferInfo)
                            emittedFrames++
                        }
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            eos = true
                        }
                    } finally {
                        activeCodec.releaseOutputBuffer(outIdx, false)
                    }
                    if (eos) break
                }
                return eos
            }

            val yuvBytesPerFrame = (encW * encH * 3) / 2
            val frameBuf = ByteBuffer.allocateDirect(yuvBytesPerFrame)
            var submittedFrames = 0
            var lastSubmittedPtsUs = 0L

            val pipe = ParcelFileDescriptor.createPipe()
            pipe[0].use { reader ->
                pipe[1].use { writer ->
                    val readerFd = reader.fileDescriptor
                    val flags = Os.fcntlInt(readerFd, OsConstants.F_GETFL, 0)
                    Os.fcntlInt(readerFd, OsConstants.F_SETFL, flags or OsConstants.O_NONBLOCK)

                    val decodeArgs = ArrayList<String>(24).apply {
                        add("-nostdin")
                        add("-xerror")
                        add("-loglevel"); add("error")
                        add("-threads:v"); add("4")
                        add("-i"); add(inputPath)
                        if (vfFilter != null) {
                            add("-vf"); add(vfFilter)
                        }
                        add("-map"); add("0:v:0")
                        add("-an"); add("-sn"); add("-dn")
                        add("-fps_mode"); add("passthrough")
                        add("-c:v"); add("rawvideo")
                        add("-pix_fmt"); add("yuv420p")
                        add("-f"); add("rawvideo")
                        add("pipe:${writer.fd}")
                    }

                    val decodeLatch = CountDownLatch(1)
                    var decodeSession: FFmpegSession? = null
                    val session = FFmpegKit.executeWithArgumentsAsync(decodeArgs.toTypedArray()) { completed ->
                        decodeSession = completed
                        try { writer.close() } catch (_: Throwable) {}
                        decodeLatch.countDown()
                    }
                    activeDecodeSessionId.set(session.sessionId)

                    try {
                        while (true) {
                            if (isCancelled() || Thread.currentThread().isInterrupted) {
                                FFmpegKit.cancel(session.sessionId)
                                return null
                            }
                            val readFrame = readRawFrame(readerFd, frameBuf, yuvBytesPerFrame, isCancelled)
                            if (!readFrame) break

                            val ptsUs = if (submittedFrames < probe.relativePtsUs.size) {
                                probe.relativePtsUs[submittedFrames]
                            } else {
                                lastSubmittedPtsUs + probe.frameStepUs
                            }.let { candidate ->
                                if (submittedFrames == 0) candidate else maxOf(candidate, lastSubmittedPtsUs + 1L)
                            }
                            lastSubmittedPtsUs = ptsUs

                            var queued = false
                            val submitStart = SystemClock.elapsedRealtime()
                            while (!queued) {
                                if (isCancelled() || Thread.currentThread().isInterrupted) {
                                    FFmpegKit.cancel(session.sessionId)
                                    return null
                                }
                                drainEncoder(0L)
                                val inIdx = activeCodec.dequeueInputBuffer(10_000L)
                                if (inIdx >= 0) {
                                    val inputImage = activeCodec.getInputImage(inIdx)
                                        ?: throw IOException("Hardware encoder returned null input Image")
                                    try {
                                        val planes = inputImage.planes
                                        if (planes.size < 3) throw IOException("Unexpected YUV420 plane count")
                                        val packed = RifeNcnnNative.nativeApplyTemporalNoiseAndPackYuv420(
                                            yuv420pBuf = frameBuf,
                                            width = encW,
                                            height = encH,
                                            frameIndex = submittedFrames,
                                            lumaNoiseAmp = spec.lumaAmp,
                                            chromaNoiseAmp = spec.chromaAmp,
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
                                        if (!packed) throw IOException("Native temporal noise YUV420 pack failed")
                                    } finally {
                                        inputImage.close()
                                    }
                                    activeCodec.queueInputBuffer(inIdx, 0, yuvBytesPerFrame, ptsUs, 0)
                                    submittedFrames++
                                    drainEncoder(0L)
                                    queued = true
                                } else if (SystemClock.elapsedRealtime() - submitStart > STALL_TIMEOUT_MS) {
                                    throw IOException("Hardware AVC input queue stalled")
                                }
                            }
                        }
                    } finally {
                        try { reader.close() } catch (_: Throwable) {}
                    }

                    if (!decodeLatch.await(15, TimeUnit.SECONDS)) {
                        FFmpegKit.cancel(session.sessionId)
                        decodeLatch.await(3, TimeUnit.SECONDS)
                        return null
                    }
                    val finishedDecode = decodeSession ?: return null
                    if (!ReturnCode.isSuccess(finishedDecode.returnCode) || submittedFrames == 0) {
                        Log.w(TAG, "Hardware pipe decode failed (rc=${finishedDecode.returnCode}, frames=$submittedFrames); falling back to software")
                        return null
                    }
                }
            }

            // Signal EOS cleanly and flush remaining hardware packets.
            val eosStart = SystemClock.elapsedRealtime()
            while (true) {
                if (isCancelled()) return null
                val inIdx = codec.dequeueInputBuffer(10_000L)
                if (inIdx >= 0) {
                    codec.queueInputBuffer(
                        inIdx, 0, 0, lastSubmittedPtsUs + probe.frameStepUs,
                        MediaCodec.BUFFER_FLAG_END_OF_STREAM
                    )
                    break
                }
                drainEncoder(5_000L)
                if (SystemClock.elapsedRealtime() - eosStart > STALL_TIMEOUT_MS) {
                    throw IOException("Hardware encoder EOS input buffer timed out")
                }
            }

            var eosSeen = false
            var emptyPolls = 0
            while (!eosSeen) {
                if (isCancelled()) return null
                eosSeen = drainEncoder(20_000L)
                if (!eosSeen && ++emptyPolls > 500) {
                    throw IOException("Hardware encoder EOS output timed out")
                }
            }

            if (muxerStarted) {
                muxer.stop()
                muxerStarted = false
            }
            muxer.release(); muxer = null
            codec.stop(); codec.release(); codec = null

            if (emittedFrames != submittedFrames || !stageMp4.isFile || stageMp4.length() <= 0L) {
                Log.w(TAG, "Hardware encoder frame count mismatch ($emittedFrames != $submittedFrames); falling back")
                return null
            }

            // Single-pass zero-reencode container mux: strips MediaMuxer creation_time/handler atoms when requested,
            // restores original audio track with aligned timing when scrubAudio=false, and writes faststart.
            val remuxArgs = ArrayList<String>(24).apply {
                add("-nostdin")
                add("-y")
                add("-i"); add(stageMp4.absolutePath)
                val keepAudio = !scrubAudio && probe.hasAudio
                if (keepAudio) {
                    val audioOffsetSec = BigDecimal.valueOf(-probe.firstVideoPtsUs, 6).toPlainString()
                    add("-itsoffset"); add(audioOffsetSec)
                    add("-i"); add(inputPath)
                } else if (!stripExif) {
                    add("-i"); add(inputPath)
                }
                add("-map"); add("0:v:0")
                add("-c:v"); add("copy")
                if (keepAudio) {
                    add("-map"); add("1:a:0")
                    add("-c:a"); add("copy")
                } else {
                    add("-an")
                }
                if (stripExif) {
                    add("-map_metadata"); add("-1")
                    add("-map_chapters"); add("-1")
                } else {
                    add("-map_metadata"); add("1")
                }
                if (outExt == "mp4" || outExt == "m4v" || outExt == "mov") {
                    add("-movflags"); add("+faststart")
                }
                add(stageFinal.absolutePath)
            }

            val remuxSession = FFmpegKit.executeWithArguments(remuxArgs.toTypedArray())
            if (!ReturnCode.isSuccess(remuxSession.returnCode) || !stageFinal.isFile || stageFinal.length() <= 0L) {
                Log.w(TAG, "Hardware PRNU container remux failed (rc=${remuxSession.returnCode}); falling back")
                return null
            }

            if (outFile.exists() && !outFile.delete()) {
                return null
            }
            if (!stageFinal.renameTo(outFile)) {
                stageFinal.copyTo(outFile, overwrite = true)
            }
            if (!outFile.isFile || outFile.length() <= 0L) return null

            committed = true
            Log.i(
                TAG,
                "Hardware PRNU video encode complete via $hwCodecName (${encW}x${encH}, $emittedFrames frames, noise=$noiseLevel, audioKept=${!scrubAudio && probe.hasAudio})"
            )
            return VideoSanitizationResult(
                status = VideoSanitizationStatus.TRANSCODED,
                errorMessage = null,
                encoderBackend = hwCodecName
            )
        } catch (t: Throwable) {
            val sid = activeDecodeSessionId.get()
            if (sid >= 0L) runCatching { FFmpegKit.cancel(sid) }
            Log.w(TAG, "Hardware PRNU encode failed (${t.message}); falling back to FFmpeg software", t)
            return null
        } finally {
            try { if (muxerStarted) muxer?.stop() } catch (_: Throwable) {}
            try { muxer?.release() } catch (_: Throwable) {}
            try { codec?.stop() } catch (_: Throwable) {}
            try { codec?.release() } catch (_: Throwable) {}
            stageMp4.delete()
            if (!committed) stageFinal.delete()
        }
    }

    private fun readRawFrame(
        fd: FileDescriptor,
        dst: ByteBuffer,
        frameByteCount: Int,
        isCancelled: () -> Boolean
    ): Boolean {
        dst.clear()
        dst.limit(frameByteCount)
        var lastReadAt = SystemClock.elapsedRealtime()
        val pollFd = android.system.StructPollfd().apply {
            this.fd = fd
            events = OsConstants.POLLIN.toShort()
        }
        val pollArray = arrayOf(pollFd)
        while (dst.hasRemaining()) {
            if (isCancelled() || Thread.currentThread().isInterrupted) return false
            val n = try {
                Os.read(fd, dst)
            } catch (e: ErrnoException) {
                if (e.errno != OsConstants.EAGAIN && e.errno != OsConstants.EINTR) {
                    throw IOException("Raw YUV pipe read failed", e)
                }
                -1
            }
            if (n == 0) {
                if (dst.position() == 0) return false
                throw IOException("Truncated raw YUV420p frame (${dst.position()}/$frameByteCount)")
            }
            if (n > 0) {
                lastReadAt = SystemClock.elapsedRealtime()
            } else {
                val elapsed = SystemClock.elapsedRealtime() - lastReadAt
                if (elapsed >= STALL_TIMEOUT_MS) {
                    throw IOException("Raw YUV decoder stalled")
                }
                val waitMs = (STALL_TIMEOUT_MS - elapsed).coerceIn(1L, 50L).toInt()
                try {
                    pollFd.revents = 0
                    Os.poll(pollArray, waitMs)
                } catch (e: ErrnoException) {
                    if (e.errno != OsConstants.EINTR) {
                        throw IOException("Raw YUV pipe poll failed", e)
                    }
                }
            }
        }
        dst.flip()
        return true
    }

    private fun probeMedia(file: File, isCancelled: () -> Boolean): MediaProbe? {
        val pts = ArrayList<Long>(512)
        var hasAudio = false
        var nominalTrackFps = 0.0
        var trackW = -1
        var trackH = -1
        var trackRot = 0
        var hasTrackRot = false
        val extractor = MediaExtractor()
        try {
            FileInputStream(file).use { extractor.setDataSource(it.fd) }
            var videoIndex = -1
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/") && videoIndex < 0) {
                    videoIndex = i
                    if (fmt.containsKey(MediaFormat.KEY_WIDTH)) trackW = fmt.getInteger(MediaFormat.KEY_WIDTH)
                    if (fmt.containsKey(MediaFormat.KEY_HEIGHT)) trackH = fmt.getInteger(MediaFormat.KEY_HEIGHT)
                    if (fmt.containsKey(MediaFormat.KEY_ROTATION)) {
                        trackRot = fmt.getInteger(MediaFormat.KEY_ROTATION)
                        hasTrackRot = true
                    }
                    if (fmt.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                        nominalTrackFps = runCatching { fmt.getFloat(MediaFormat.KEY_FRAME_RATE).toDouble() }
                            .getOrElse { fmt.getInteger(MediaFormat.KEY_FRAME_RATE).toDouble() }
                    }
                } else if (mime.startsWith("audio/")) {
                    hasAudio = true
                }
            }
            if (videoIndex < 0) return null
            extractor.selectTrack(videoIndex)
            while (extractor.sampleTrackIndex == videoIndex) {
                if (isCancelled()) return null
                if (pts.size >= MAX_HARDWARE_FRAMES) return null
                pts.add(extractor.sampleTime)
                if (!extractor.advance()) break
            }
        } catch (t: Throwable) {
            Log.w(TAG, "MediaExtractor probe failed: ${t.message}")
            return null
        } finally {
            runCatching { extractor.release() }
        }

        if (pts.isEmpty()) return null
        pts.sort()
        val firstPts = pts.first()
        val rel = LongArray(pts.size)
        for (i in pts.indices) {
            val shifted = pts[i] - firstPts
            rel[i] = if (i == 0) 0L else maxOf(shifted, rel[i - 1] + 1L)
        }
        val spanUs = if (rel.size > 1) rel.last() else 0L
        val fps = when {
            rel.size > 1 && spanUs > 0L -> ((rel.size - 1) * 1_000_000.0 / spanUs.toDouble()).coerceIn(1.0, 120.0)
            nominalTrackFps > 0.0 -> nominalTrackFps.coerceIn(1.0, 120.0)
            else -> 30.0
        }
        val frameStepUs = (1_000_000.0 / fps).roundToLong().coerceAtLeast(1L)

        var w = trackW
        var h = trackH
        var rot = trackRot
        if (w <= 0 || h <= 0 || !hasTrackRot) {
            val retriever = MediaMetadataRetriever()
            try {
                FileInputStream(file).use { retriever.setDataSource(it.fd) }
                if (w <= 0) w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: w
                if (h <= 0) h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: h
                if (!hasTrackRot) {
                    rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                }
            } catch (t: Throwable) {
                Log.w(TAG, "MediaMetadataRetriever probe failed: ${t.message}")
            } finally {
                runCatching { retriever.release() }
            }
        }
        if (w <= 0 || h <= 0) return null
        val displayW: Int
        val displayH: Int
        if (rot == 90 || rot == 270 || rot == -90 || rot == -270) {
            displayW = h
            displayH = w
        } else {
            displayW = w
            displayH = h
        }

        if (displayW !in 16..8192 || displayH !in 16..8192) return null
        return MediaProbe(
            displayWidth = displayW,
            displayHeight = displayH,
            relativePtsUs = rel,
            firstVideoPtsUs = firstPts,
            frameStepUs = frameStepUs,
            nominalFps = fps,
            hasAudio = hasAudio
        )
    }
}
