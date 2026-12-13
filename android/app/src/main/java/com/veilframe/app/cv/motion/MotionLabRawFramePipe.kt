package com.veilframe.app.cv.motion

import android.graphics.Bitmap
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.arthenica.ffmpegkit.FFmpegSession
import com.arthenica.ffmpegkit.ReturnCode
import com.veilframe.app.cv.segmentation.rembg.StreamingJpeg
import com.veilframe.app.media.executeOwnedFfmpeg
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import org.opencv.core.CvType
import org.opencv.core.Mat
import java.io.IOException
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.coroutines.coroutineContext

/**
 * In-process FFmpeg 8.1 descriptor transport. Unlike named FIFOs, creating both
 * ends cannot block waiting for another process to open a path. FFmpeg's pipe
 * protocol duplicates the read descriptor; keep the original alive until its
 * owned session has actually terminated. Only the caller-owned ends are nonblocking.
 *
 * Uses bulk frame transfers (direct ByteBuffer Os.read/Os.write or single-call Mat/Bitmap
 * transfers) instead of per-row JNI crossings. Retains row-wise fallback for non-continuous
 * submat ROIs.
 */
internal object MotionLabRawFramePipe {
    internal data class Geometry(val width: Int, val height: Int) {
        init {
            require(width in 1..8192 && height in 1..8192 &&
                width.toLong() * height <= 16_777_216L) { "Unsupported raw frame geometry" }
        }
        val rowBytes: Int get() = width * 3
        val frameBytes: Long get() = rowBytes.toLong() * height
    }

    /**
     * Additional arguments are owned by the caller (output mapping, codecs etc.).
     * No frame limit that makes FFmpeg stop reading before EOF may be supplied.
     */
    suspend fun encode(
        geometry: Geometry,
        fps: Double,
        expectedFrames: Int,
        outputArguments: Array<String>,
        stallTimeoutMs: Long = 30_000L,
        pixelFormat: String = "bgr24",
        produce: suspend Writer.() -> Unit
    ): FFmpegSession {
        require(pixelFormat == "bgr24" || pixelFormat == "rgb24") { "Unsupported raw pixel format: $pixelFormat" }
        require(fps.isFinite() && fps in 1.0..120.0)
        require(expectedFrames in 1..MotionLabTimingContract.MAX_SOURCE_FRAMES * 4)
        require(stallTimeoutMs in 100L..120_000L)
        coroutineContext.ensureActive()
        val ends = ParcelFileDescriptor.createPipe()
        // Outer ownership outlives coroutineScope, including cancellation of
        // the async session, which awaits native retirement.
        ends[0].use { reader ->
            ends[1].use { writer ->
                val fd = writer.fileDescriptor
                setPipeNonBlocking(writer)
                val args = arrayOf(
                    "-nostdin", "-y", "-f", "rawvideo", "-pixel_format", pixelFormat,
                    "-video_size", "${geometry.width}x${geometry.height}",
                    "-framerate", String.format(Locale.ROOT, "%.8f", fps),
                    "-i", "pipe:${reader.fd}"
                ) + outputArguments
                return coroutineScope {
                    val session = async(Dispatchers.IO) {
                        val completed = executePipeSession(args)
                        if (!ReturnCode.isSuccess(completed.returnCode)) {
                            throw IOException("Raw frame encoder failed (rc=${completed.returnCode})")
                        }
                        completed
                    }
                    val frames = Writer(geometry, expectedFrames, stallTimeoutMs, fd) { session.isCompleted }
                    try {
                        frames.produce()
                        frames.requireComplete()
                    } finally {
                        // Crucial: deliver EOF before waiting for a native read
                        // to retire, even when producer fails or is cancelled.
                        writer.close()
                    }
                    session.await()
                }
            }
        }
    }

    // Each end has its own native execution thread. A saturated shared
    // FFmpegKit executor cannot serialize the two mutually dependent sessions.
    private suspend fun executePipeSession(args: Array<String>): FFmpegSession {
        val executor = Executors.newSingleThreadExecutor()
        return try { executeOwnedFfmpeg(args, executor) }
        finally { executor.shutdown() }
    }

    /**
     * The decoder owns the write descriptor until its native duplicate has
     * retired. The consumer owns the nonblocking read end and closes it
     * before cancellation joins a potentially blocked native writer.
     */
    suspend fun <T> decode(
        geometry: Geometry,
        expectedFrames: Int,
        inputArguments: Array<String>,
        stallTimeoutMs: Long = 30_000L,
        expectedPresentationUs: List<Long>? = null,
        pixelFormat: String = "bgr24",
        consume: suspend Reader.() -> T
    ): T {
        require(pixelFormat == "bgr24" || pixelFormat == "rgb24") { "Unsupported raw pixel format: $pixelFormat" }
        require(expectedFrames in 1..MotionLabTimingContract.MAX_SOURCE_FRAMES)
        require(stallTimeoutMs in 100L..120_000L)
        coroutineContext.ensureActive()
        val ends = ParcelFileDescriptor.createPipe()
        return ends[0].use { reader ->
            ends[1].use { writer ->
                val fd = reader.fileDescriptor
                setPipeNonBlocking(reader)
                val inspectedInput = if (expectedPresentationUs == null) inputArguments else {
                    require(expectedPresentationUs.size == expectedFrames)
                    val filters = inputArguments.indices.filter { inputArguments[it] == "-vf" }
                    require(filters.size <= 1) { "Ambiguous raw decoder filter" }
                    if (filters.isEmpty()) inputArguments + arrayOf("-vf", "settb=1/1000000,showinfo=checksum=0")
                    else inputArguments.copyOf().also {
                        val index = filters.single() + 1
                        require(index < it.size)
                        it[index] += ",settb=1/1000000,showinfo=checksum=0"
                    }
                }
                // Let FFmpeg use native decoder/scaler threads; pipe writes remain serialized in PTS order.
                val args = arrayOf("-nostdin", "-xerror", "-loglevel", "info") + inspectedInput + arrayOf(
                    "-map", "0:v:0", "-an", "-sn", "-dn", "-fps_mode", "passthrough",
                    "-c:v", "rawvideo", "-pix_fmt", pixelFormat,
                    "-f", "rawvideo", "pipe:${writer.fd}"
                )
                coroutineScope {
                    val session = async(Dispatchers.IO) {
                        try {
                            val result = executePipeSession(args)
                            if (!ReturnCode.isSuccess(result.returnCode)) {
                                throw IOException("Raw frame decoder failed (rc=${result.returnCode})")
                            }
                            if (expectedPresentationUs != null) {
                                MotionLabDecodedTimeline.verify(result.getAllLogsAsString(5000), expectedPresentationUs)
                            }
                        } finally {
                            // EOF means the native writer is no longer alive.
                            writer.close()
                        }
                    }
                    val frames = Reader(geometry, expectedFrames, stallTimeoutMs, fd)
                    val result = try {
                        frames.consume().also { frames.requireComplete() }
                    } finally {
                        reader.close()
                    }
                    session.await()
                    result
                }
            }
        }
    }

    internal class Reader(
        val geometry: Geometry,
        private val expectedFrames: Int,
        private val stallTimeoutMs: Long,
        private val descriptor: java.io.FileDescriptor
    ) {
        private val frameByteCount = geometry.frameBytes.toInt()
        private var bulkFrameBytes: ByteArray? = null
        private var bulkPixels: IntArray? = null
        private val eofCheck = ByteArray(1)
        var framesRead = 0
            private set

        private fun frameBuffer(): ByteArray {
            return bulkFrameBytes ?: ByteArray(frameByteCount).also { bulkFrameBytes = it }
        }

        private fun pixelBuffer(): IntArray {
            val count = geometry.width * geometry.height
            return bulkPixels ?: IntArray(count).also { bulkPixels = it }
        }

        /**
         * Reads an entire raw frame directly into native [dst] ByteBuffer via Os.read,
         * avoiding JVM heap array allocation and per-row JNI calls.
         */
        suspend fun readDirectBuffer(dst: ByteBuffer) {
            check(framesRead < expectedFrames) { "Unexpected additional source frame request" }
            require(dst.isDirect && dst.capacity() >= frameByteCount) {
                "Direct frame buffer requires capacity >= $frameByteCount"
            }
            dst.clear()
            dst.limit(frameByteCount)
            var start = SystemClock.elapsedRealtime()
            while (dst.hasRemaining()) {
                coroutineContext.ensureActive()
                val n = try {
                    Os.read(descriptor, dst)
                } catch (failure: ErrnoException) {
                    if (failure.errno != OsConstants.EAGAIN && failure.errno != OsConstants.EINTR) {
                        throw IOException("Raw source direct pipe read failed", failure)
                    }
                    -1
                }
                if (n == 0) throw IOException("Raw source ended in frame ${framesRead + 1}")
                if (n > 0) {
                    start = SystemClock.elapsedRealtime()
                } else {
                    if (SystemClock.elapsedRealtime() - start >= stallTimeoutMs) {
                        throw IOException("Raw source decoder stopped producing bytes")
                    }
                    delay(1)
                }
            }
            dst.flip()
            framesRead++
        }

        suspend fun readBitmap(): Bitmap {
            check(framesRead < expectedFrames) { "Unexpected additional source frame request" }
            val bytes = frameBuffer()
            readFully(bytes, frameByteCount)
            val bitmap = Bitmap.createBitmap(geometry.width, geometry.height, Bitmap.Config.ARGB_8888)
            try {
                val pixels = pixelBuffer()
                unpackBgrToArgb(bytes, pixels)
                bitmap.setPixels(pixels, 0, geometry.width, 0, 0, geometry.width, geometry.height)
                framesRead++
                return bitmap
            } catch (failure: Throwable) {
                bitmap.recycle()
                throw failure
            }
        }

        suspend fun readMat(): Mat {
            check(framesRead < expectedFrames) { "Unexpected additional source frame request" }
            val bytes = frameBuffer()
            readFully(bytes, frameByteCount)
            val mat = Mat(geometry.height, geometry.width, CvType.CV_8UC3)
            try {
                check(mat.put(0, 0, bytes) == frameByteCount) { "Incomplete bulk raw Mat upload" }
                framesRead++
                return mat
            } catch (failure: Throwable) {
                mat.release()
                throw failure
            }
        }

        private suspend fun readFully(bytes: ByteArray, totalBytes: Int) {
            var offset = 0
            var start = SystemClock.elapsedRealtime()
            while (offset < totalBytes) {
                coroutineContext.ensureActive()
                val n = try {
                    Os.read(descriptor, bytes, offset, totalBytes - offset)
                } catch (failure: ErrnoException) {
                    if (failure.errno != OsConstants.EAGAIN && failure.errno != OsConstants.EINTR) {
                        throw IOException("Raw source pipe read failed", failure)
                    }
                    -1
                }
                if (n == 0) throw IOException("Raw source ended in frame ${framesRead + 1}")
                if (n > 0) {
                    offset += n
                    start = SystemClock.elapsedRealtime()
                } else {
                    if (SystemClock.elapsedRealtime() - start >= stallTimeoutMs) {
                        throw IOException("Raw source decoder stopped producing bytes")
                    }
                    delay(1)
                }
            }
        }

        private suspend fun readProgress(bytes: ByteArray, offset: Int, length: Int): Int {
            val start = SystemClock.elapsedRealtime()
            while (true) {
                coroutineContext.ensureActive()
                try {
                    return Os.read(descriptor, bytes, offset, length)
                } catch (failure: ErrnoException) {
                    if (failure.errno != OsConstants.EAGAIN && failure.errno != OsConstants.EINTR) {
                        throw IOException("Raw source pipe read failed", failure)
                    }
                }
                if (SystemClock.elapsedRealtime() - start >= stallTimeoutMs) {
                    throw IOException("Raw source decoder stopped producing bytes")
                }
                delay(1)
            }
        }

        internal suspend fun requireComplete() {
            check(framesRead == expectedFrames) { "Raw source delivered $framesRead of $expectedFrames expected frames" }
            check(readProgress(eofCheck, 0, 1) == 0) { "Raw source contains unexpected extra bytes or frames" }
        }
    }

    internal class Writer(
        val geometry: Geometry,
        private val expectedFrames: Int,
        private val stallTimeoutMs: Long,
        private val descriptor: java.io.FileDescriptor,
        private val encoderFinished: () -> Boolean
    ) {
        private val frameByteCount = geometry.frameBytes.toInt()
        private var bulkPixels: IntArray? = null
        private var bulkFrameBytes: ByteArray? = null
        private var nonContiguousRow: ByteArray? = null
        var framesWritten: Int = 0
            private set

        private fun pixelBuffer(): IntArray =
            bulkPixels ?: IntArray(geometry.width * geometry.height).also { bulkPixels = it }

        private fun frameBuffer(): ByteArray =
            bulkFrameBytes ?: ByteArray(frameByteCount).also { bulkFrameBytes = it }

        private fun requireGeometry(width: Int, height: Int) {
            require(width == geometry.width && height == geometry.height) { "Raw frame geometry changed" }
            check(framesWritten < expectedFrames) { "Too many raw frames" }
        }

        /** Writes an entire packed direct [ByteBuffer] frame straight to pipe via Os.write. */
        suspend fun writeDirectBuffer(src: ByteBuffer) {
            check(framesWritten < expectedFrames) { "Too many raw frames" }
            require(src.isDirect && src.capacity() >= frameByteCount) {
                "Direct output frame buffer requires capacity >= $frameByteCount"
            }
            val view = src.duplicate()
            view.position(0)
            view.limit(frameByteCount)
            var lastProgress = SystemClock.elapsedRealtime()
            while (view.hasRemaining()) {
                coroutineContext.ensureActive()
                if (encoderFinished()) throw IOException("Raw frame encoder exited before the producer finished")
                val count = try {
                    Os.write(descriptor, view)
                } catch (e: ErrnoException) {
                    when (e.errno) {
                        OsConstants.EAGAIN, OsConstants.EINTR -> 0
                        else -> throw IOException("Raw frame direct pipe write failed", e)
                    }
                }
                if (count > 0) {
                    lastProgress = SystemClock.elapsedRealtime()
                } else {
                    if (SystemClock.elapsedRealtime() - lastProgress >= stallTimeoutMs) {
                        throw IOException("Raw frame encoder stopped consuming bytes")
                    }
                    delay(1)
                }
            }
            framesWritten++
        }

        suspend fun writeBitmap(bitmap: Bitmap) {
            require(!bitmap.isRecycled && bitmap.config == Bitmap.Config.ARGB_8888) {
                "Raw transport requires a live ARGB_8888 bitmap"
            }
            requireGeometry(bitmap.width, bitmap.height)
            val pixels = pixelBuffer()
            val bytes = frameBuffer()
            bitmap.getPixels(pixels, 0, geometry.width, 0, 0, geometry.width, geometry.height)
            packArgbAsBgr(pixels, bytes)
            writeFully(bytes, frameByteCount)
            framesWritten++
        }

        suspend fun writeMat(mat: Mat) {
            require(!mat.empty() && mat.type() == CvType.CV_8UC3) { "Raw transport requires a BGR CV_8UC3 Mat" }
            requireGeometry(mat.cols(), mat.rows())
            if (mat.isContinuous) {
                val bytes = frameBuffer()
                check(mat.get(0, 0, bytes) == frameByteCount) { "Incomplete bulk OpenCV raw frame" }
                writeFully(bytes, frameByteCount)
            } else {
                // Non-continuous submat ROIs must read row-by-row rather than bulk.
                val row = nonContiguousRow ?: ByteArray(geometry.rowBytes).also { nonContiguousRow = it }
                val bytes = frameBuffer()
                var offset = 0
                for (y in 0 until geometry.height) {
                    coroutineContext.ensureActive()
                    check(mat.get(y, 0, row) == row.size) { "Incomplete OpenCV raw frame row" }
                    row.copyInto(bytes, offset)
                    offset += row.size
                }
                writeFully(bytes, frameByteCount)
            }
            framesWritten++
        }

        private suspend fun writeFully(bytes: ByteArray, length: Int) {
            var offset = 0
            var lastProgress = SystemClock.elapsedRealtime()
            while (offset < length) {
                coroutineContext.ensureActive()
                if (encoderFinished()) throw IOException("Raw frame encoder exited before the producer finished")
                val count = try {
                    Os.write(descriptor, bytes, offset, length - offset)
                } catch (e: ErrnoException) {
                    when (e.errno) {
                        OsConstants.EAGAIN, OsConstants.EINTR -> 0
                        else -> throw IOException("Raw frame pipe write failed", e)
                    }
                }
                if (count > 0) {
                    offset += count
                    lastProgress = SystemClock.elapsedRealtime()
                } else {
                    if (SystemClock.elapsedRealtime() - lastProgress >= stallTimeoutMs) {
                        throw IOException("Raw frame encoder stopped consuming bytes")
                    }
                    delay(1)
                }
            }
        }

        internal fun requireComplete() {
            check(framesWritten == expectedFrames) {
                "Raw stream contains $framesWritten of $expectedFrames expected frames"
            }
        }
    }

    internal fun packArgbAsBgr(pixels: IntArray, destination: ByteArray) {
        require(destination.size == pixels.size * 3)
        var offset = 0
        for (pixel in pixels) {
            destination[offset++] = pixel.toByte()
            destination[offset++] = (pixel ushr 8).toByte()
            destination[offset++] = (pixel ushr 16).toByte()
        }
    }

    internal fun unpackBgrToArgb(source: ByteArray, pixels: IntArray) {
        require(source.size == pixels.size * 3)
        var offset = 0
        for (i in pixels.indices) {
            val b = source[offset++].toInt() and 255
            val g = source[offset++].toInt() and 255
            val r = source[offset++].toInt() and 255
            pixels[i] = (0xff shl 24) or (r shl 16) or (g shl 8) or b
        }
    }

    private fun setPipeNonBlocking(pfd: ParcelFileDescriptor) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val fd = pfd.fileDescriptor
            Os.fcntlInt(
                fd, OsConstants.F_SETFL,
                Os.fcntlInt(fd, OsConstants.F_GETFL, 0) or OsConstants.O_NONBLOCK
            )
        } else {
            StreamingJpeg.setNonBlocking(pfd)
        }
    }
}
