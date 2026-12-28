package com.veilframe.app.qr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.veilframe.app.media.executeOwnedFfmpeg
import com.arthenica.ffmpegkit.ReturnCode
import com.veilframe.app.qr.model.QrFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

/**
 * Robust extractor for animated media (GIFs, WebP animations, MP4/MOV videos)
 * to support multi-frame animated QR code generation.
 */
object AnimatedMediaHelper {

    enum class MediaKind {
        GIF,
        WEBP,
        VIDEO,
        STATIC_IMAGE,
    }

    private const val MAX_INPUT_BYTES = 512L * 1024 * 1024
    private const val FRAME_DISK_ALLOWANCE = 2L * 1024 * 1024

    internal fun inputBudget(freeBytes: Long, frames: Int): Long =
        (freeBytes.coerceAtLeast(0) / 2 - frames.coerceIn(1, 600) * FRAME_DISK_ALLOWANCE)
            .coerceIn(0L, MAX_INPUT_BYTES)

    private val videoExtensions = listOf(".mp4", ".mov", ".m4v", ".webm", ".mkv", ".avi", ".3gp")

    /**
     * Determines media kind using MIME type, SAF display filename, URI path, and header bytes.
     * Avoids misclassifying SAF document URIs whose MIME is missing or application/octet-stream.
     */
    fun detectMediaKind(context: Context, uri: Uri): MediaKind {
        val cr = context.contentResolver
        val mimeType = (cr.getType(uri) ?: "").lowercase(Locale.ROOT)
        val displayName = try {
            DocumentFile.fromSingleUri(context, uri)?.name?.lowercase(Locale.ROOT)
        } catch (_: Exception) {
            null
        } ?: ""
        val uriStr = uri.toString().lowercase(Locale.ROOT)
        val candidates = listOf(displayName, uriStr)

        if (mimeType == "image/gif" || candidates.any { it.endsWith(".gif") }) return MediaKind.GIF
        if (mimeType == "image/webp" || candidates.any { it.endsWith(".webp") }) {
            return if (isAnimatedWebp(context, uri)) MediaKind.WEBP else MediaKind.STATIC_IMAGE
        }
        if (mimeType.startsWith("video/") || candidates.any { path -> videoExtensions.any { path.endsWith(it) } }) {
            return MediaKind.VIDEO
        }
        if (mimeType.startsWith("image/")) return MediaKind.STATIC_IMAGE

        return when (val sniffed = sniffHeaderKind(context, uri)) {
            MediaKind.WEBP -> if (isAnimatedWebp(context, uri)) MediaKind.WEBP else MediaKind.STATIC_IMAGE
            else -> sniffed ?: MediaKind.STATIC_IMAGE
        }
    }

    private fun isAnimatedWebp(context: Context, uri: Uri): Boolean = try {
        val header = ByteArray(64 * 1024)
        val read = context.contentResolver.openInputStream(uri)?.use { stream ->
            var offset = 0
            while (offset < header.size) {
                val n = stream.read(header, offset, header.size - offset)
                if (n <= 0) break
                offset += n
            }
            offset
        } ?: 0
        if (read <= 0) false else isAnimatedWebp(header.copyOf(read))
    } catch (_: Throwable) {
        false
    }

    /**
     * Checks RIFF WEBP chunks for either the VP8X animation flag (bit 1 = 0x02) or an ANMF frame chunk.
     * Static WebP images return false so callers decode them directly without spawning FFmpeg.
     */
    internal fun isAnimatedWebp(bytes: ByteArray): Boolean {
        if (bytes.size < 20) return false
        if (bytes[0] != 'R'.code.toByte() || bytes[1] != 'I'.code.toByte() ||
            bytes[2] != 'F'.code.toByte() || bytes[3] != 'F'.code.toByte() ||
            bytes[8] != 'W'.code.toByte() || bytes[9] != 'E'.code.toByte() ||
            bytes[10] != 'B'.code.toByte() || bytes[11] != 'P'.code.toByte()
        ) return false
        var offset = 12
        while (offset <= bytes.size - 8) {
            val chunkFourCC = String(bytes, offset, 4, Charsets.US_ASCII)
            val chunkSize = (bytes[offset + 4].toInt() and 0xFF) or
                ((bytes[offset + 5].toInt() and 0xFF) shl 8) or
                ((bytes[offset + 6].toInt() and 0xFF) shl 16) or
                ((bytes[offset + 7].toInt() and 0xFF) shl 24)
            val payloadOffset = offset + 8
            if (chunkSize < 0) return false
            if (chunkFourCC == "VP8X" && chunkSize >= 1 && payloadOffset < bytes.size) {
                return (bytes[payloadOffset].toInt() and 0x02) != 0
            }
            if (chunkFourCC == "ANMF") return true
            val next = payloadOffset.toLong() + chunkSize + (chunkSize and 1)
            if (next <= offset || next > bytes.size) return false
            offset = next.toInt()
        }
        return false
    }

    private fun sniffHeaderKind(context: Context, uri: Uri): MediaKind? {
        return try {
            val header = ByteArray(12)
            val read = context.contentResolver.openInputStream(uri)?.use { it.read(header) } ?: return null
            if (read < 4) return null
            val ascii4 = String(header, 0, 4, Charsets.US_ASCII)
            if (read >= 6) {
                val ascii6 = String(header, 0, 6, Charsets.US_ASCII)
                if (ascii6 == "GIF87a" || ascii6 == "GIF89a") return MediaKind.GIF
            }
            if (read >= 12 && ascii4 == "RIFF" && String(header, 8, 4, Charsets.US_ASCII) == "WEBP") {
                return MediaKind.WEBP
            }
            if (read >= 8 && String(header, 4, 4, Charsets.US_ASCII) == "ftyp") {
                return MediaKind.VIDEO
            }
            // EBML container magic bytes (WebM / Matroska)
            if (header[0] == 0x1A.toByte() && header[1] == 0x45.toByte() &&
                header[2] == 0xDF.toByte() && header[3] == 0xA3.toByte()
            ) {
                return MediaKind.VIDEO
            }
            null
        } catch (_: Throwable) {
            null
        }
    }

    suspend fun extractFrames(
        context: Context,
        uri: Uri,
        maxFrames: Int = 120
    ): List<QrFrame> {
        val resultFrames = mutableListOf<QrFrame>()
        var delivered = false
        try {
            val result = withContext(Dispatchers.IO) {
                val clampedMax = maxFrames.coerceIn(1, 600)
                val kind = detectMediaKind(context, uri)
                val isGif = kind == MediaKind.GIF
                val isWebp = kind == MediaKind.WEBP
                val isVideo = kind == MediaKind.VIDEO
                if (!isGif && !isWebp && !isVideo) return@withContext emptyList()
                val budget = inputBudget(context.cacheDir.usableSpace, clampedMax)
                if (budget <= 0) return@withContext emptyList()

                val tempDir = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "anim_extract_").toFile()
                val ext = when {
                    isGif -> "gif"
                    isWebp -> "webp"
                    else -> "mp4"
                }
                val inputFile = File(tempDir, "input.$ext")
                try {
                    val input = context.contentResolver.openInputStream(uri) ?: return@withContext emptyList()
                    input.use { source ->
                        FileOutputStream(inputFile).use { output ->
                            val buffer = ByteArray(64 * 1024)
                            var total = 0L
                            while (true) {
                                coroutineContext.ensureActive()
                                val read = source.read(buffer)
                                if (read == -1) break
                                if (read == 0 || read > budget - total) return@withContext emptyList()
                                output.write(buffer, 0, read)
                                total += read
                            }
                            if (total == 0L) return@withContext emptyList()
                        }
                    }
                    val framesDir = File(tempDir, "frames")
                    if (!framesDir.mkdir()) return@withContext emptyList()
                    val framePattern = File(framesDir, "frame_%04d.png").absolutePath
                    val videoFps = 15
                    val videoDelayMs = (1000.0 / videoFps).toInt()
                    val scale = if (isVideo)
                        "scale=512:512:force_original_aspect_ratio=decrease,pad=512:512:(ow-iw)/2:(oh-ih)/2"
                    else "scale=512:512:force_original_aspect_ratio=decrease,pad=512:512:(ow-iw)/2:(oh-ih)/2:color=black@0"
                    val args = mutableListOf("-y", "-i", inputFile.absolutePath, "-map", "0:v:0",
                        "-an", "-sn", "-dn", "-vf", scale)
                    if (isVideo) args += listOf("-r", videoFps.toString())
                    else args += listOf("-vsync", "0")
                    args += listOf("-vframes", clampedMax.toString(), framePattern)
                    val extracted = try {
                        withTimeoutOrNull(120_000L) {
                            ReturnCode.isSuccess(executeOwnedFfmpeg(args.toTypedArray()).returnCode)
                        } == true
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        false
                    }

                    if (extracted) {
                        val files = framesDir.listFiles()?.filter { it.extension.equals("png", ignoreCase = true) }
                            ?.sortedBy { it.name }.orEmpty()
                        if (files.size > clampedMax) return@withContext emptyList()
                        val delays = when {
                            isGif -> parseGifDelays(inputFile)
                            isWebp -> parseWebpDelays(inputFile)
                            else -> emptyList()
                        }
                        for ((idx, file) in files.withIndex()) {
                            coroutineContext.ensureActive()
                            val bitmap = BitmapFactory.decodeFile(file.absolutePath) ?: return@withContext emptyList()
                            if (bitmap.width > 512 || bitmap.height > 512) {
                                bitmap.recycle()
                                return@withContext emptyList()
                            }
                            val delay = if ((isGif || isWebp) && delays.isNotEmpty())
                                delays.getOrElse(idx) { delays.last() }
                            else if (isVideo) videoDelayMs else 100
                            resultFrames.add(QrFrame(bitmap, delay))
                        }
                    }

                    // Keep video fallback, but never decode a full-resolution source frame.
                    if (resultFrames.isEmpty() && isVideo) {
                        val retriever = MediaMetadataRetriever()
                        try {
                            retriever.setDataSource(inputFile.absolutePath)
                            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                                ?.toLongOrNull()?.takeIf { it > 0 } ?: return@withContext emptyList()
                            val targetCount = (durationMs / 67L).coerceIn(1L, clampedMax.toLong()).toInt()
                            val stepMs = (durationMs / targetCount).coerceIn(33L, 500L)
                            for (i in 0 until targetCount) {
                                coroutineContext.ensureActive()
                                val frame = retriever.getScaledFrameAtTime(i * stepMs * 1000L,
                                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 512, 512)
                                    ?: return@withContext emptyList()
                                resultFrames.add(QrFrame(frame, stepMs.toInt()))
                            }
                        } finally {
                            retriever.release()
                        }
                    }
                    coroutineContext.ensureActive()
                    resultFrames
                } finally {
                    // Owned FFmpeg session has terminated before its scratch files are removed.
                    tempDir.deleteRecursively()
                }
            }
            delivered = result === resultFrames
            return result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: OutOfMemoryError) {
            return emptyList()
        } catch (_: Exception) {
            return emptyList()
        } finally {
            if (!delivered) resultFrames.map { it.bitmap }.distinct().forEach { if (!it.isRecycled) it.recycle() }
        }
    }

    /**
     * Parses per-frame delay timings from GIF Graphic Control Extension blocks (0x21 0xF9 0x04).
     * Format: Byte 4 (delay low), Byte 5 (delay high) in hundredths of a second (10ms units).
     */
    fun parseGifDelays(file: File): List<Int> {
        val delays = mutableListOf<Int>()
        try {
            val bytes = file.readBytes()
            var i = 0
            while (i < bytes.size - 7) {
                if (bytes[i] == 0x21.toByte() && bytes[i + 1] == 0xF9.toByte() && bytes[i + 2] == 0x04.toByte()) {
                    val delayLow = bytes[i + 4].toInt() and 0xFF
                    val delayHigh = bytes[i + 5].toInt() and 0xFF
                    val delayHundredths = delayLow or (delayHigh shl 8)
                    val delayMs = if (delayHundredths > 0) delayHundredths * 10 else 100
                    delays.add(delayMs.coerceIn(20, 10000))
                    i += 7
                } else {
                    i++
                }
            }
        } catch (_: Throwable) {
        }
        return delays
    }

    /**
     * Parses per-frame delay timings from WebP ANMF (Animation Frame) chunks.
     * WebP container format: RIFF....WEBP chunks.
     * ANMF chunk payload offset 12..14 is uint24 frame duration in milliseconds.
     */
    fun parseWebpDelays(file: File): List<Int> {
        return try {
            parseWebpDelays(file.readBytes())
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun parseWebpDelays(bytes: ByteArray): List<Int> {
        val delays = mutableListOf<Int>()
        if (bytes.size < 12) return delays
        // Validate RIFF and WEBP signatures
        if (bytes[0] != 'R'.code.toByte() || bytes[1] != 'I'.code.toByte() ||
            bytes[2] != 'F'.code.toByte() || bytes[3] != 'F'.code.toByte() ||
            bytes[8] != 'W'.code.toByte() || bytes[9] != 'E'.code.toByte() ||
            bytes[10] != 'B'.code.toByte() || bytes[11] != 'P'.code.toByte()
        ) {
            return delays
        }
        var offset = 12
        while (offset <= bytes.size - 8) {
            val chunkFourCC = String(bytes, offset, 4, Charsets.US_ASCII)
            val chunkSize = (bytes[offset + 4].toInt() and 0xFF) or
                    ((bytes[offset + 5].toInt() and 0xFF) shl 8) or
                    ((bytes[offset + 6].toInt() and 0xFF) shl 16) or
                    ((bytes[offset + 7].toInt() and 0xFF) shl 24)
            val payloadOffset = offset + 8
            if (chunkSize < 0 || chunkSize.toLong() > bytes.size.toLong() - payloadOffset) return emptyList()
            if (chunkFourCC == "ANMF" && chunkSize >= 16) {
                // ANMF Chunk duration is at offset 12..14 of payload (uint24 little-endian in ms)
                val durLow = bytes[payloadOffset + 12].toInt() and 0xFF
                val durMid = bytes[payloadOffset + 13].toInt() and 0xFF
                val durHigh = bytes[payloadOffset + 14].toInt() and 0xFF
                val durationMs = durLow or (durMid shl 8) or (durHigh shl 16)
                delays.add(if (durationMs > 0) durationMs.coerceIn(10, 10000) else 100)
            }
            // Chunks in RIFF are padded to 2-byte boundary if size is odd
            val next = payloadOffset.toLong() + chunkSize + (chunkSize and 1)
            if (next > bytes.size) return emptyList()
            offset = next.toInt()
        }
        return delays
    }
}
