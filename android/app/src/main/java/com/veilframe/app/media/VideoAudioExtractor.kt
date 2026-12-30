package com.veilframe.app.media

import android.media.MediaExtractor
import android.media.MediaFormat
import com.arthenica.ffmpegkit.ReturnCode
import java.io.File
import java.util.Locale
import kotlin.math.abs

enum class AudioExtractFormat(
    val id: String,
    val label: String,
    val defaultExtension: String,
    val defaultMimeType: String,
    val ffmpegCodec: String?,
    val bitrate: String?,
) {
    M4A("m4a", "M4A (AAC)", "m4a", "audio/mp4", "aac", "192k"),
    MP3("mp3", "MP3", "mp3", "audio/mpeg", "libmp3lame", "192k"),
    WAV("wav", "WAV", "wav", "audio/wav", "pcm_s16le", null),
    COPY("copy", "Original", "m4a", "audio/mp4", "copy", null),
}

data class SourceAudioInfo(
    val hasAudio: Boolean,
    val codecMime: String? = null,
    val durationMs: Long = 0L,
    val sampleRate: Int = 0,
    val channelCount: Int = 0,
)

data class AudioExtractPlan(
    val startMs: Long,
    val endMs: Long,
    val durationMs: Long,
    val format: AudioExtractFormat,
    val extension: String,
    val mimeType: String,
    val fellBackFromCopy: Boolean,
    val args: List<String>,
)

sealed interface AudioExtractResult {
    data class Success(
        val file: File,
        val extension: String,
        val mimeType: String,
        val durationMs: Long,
        val sizeBytes: Long,
        val fellBackFromCopy: Boolean,
    ) : AudioExtractResult

    data class Failure(val message: String, val cancelled: Boolean = false) : AudioExtractResult
}

/**
 * Extracts a standalone audio clip from a video using an independent [startMs, endMs]
 * range so Video Studio trim, speed, and compression settings remain untouched.
 */
object VideoAudioExtractor {

    const val MIN_EXTRACT_DURATION_MS = 200L

    fun probeAudio(file: File): SourceAudioInfo {
        if (!file.isFile || file.length() <= 0L) return SourceAudioInfo(hasAudio = false)
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            val audioTrackIndex = (0 until extractor.trackCount).firstOrNull { index ->
                extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)
                    ?.startsWith("audio/") == true
            } ?: return SourceAudioInfo(hasAudio = false)
            val format = extractor.getTrackFormat(audioTrackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME)
            val durMs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                (format.getLong(MediaFormat.KEY_DURATION) / 1000L).coerceAtLeast(0L)
            } else 0L
            val sampleRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else 0
            val channels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            } else 0
            SourceAudioInfo(
                hasAudio = true,
                codecMime = mime,
                durationMs = durMs,
                sampleRate = sampleRate,
                channelCount = channels,
            )
        } catch (_: Exception) {
            SourceAudioInfo(hasAudio = false)
        } finally {
            runCatching { extractor.release() }
        }
    }

    fun resolveCopyContainer(codecMime: String?): Pair<String, String>? = when (codecMime?.lowercase(Locale.US)) {
        "audio/mp4a-latm", "audio/aac", "audio/x-aac" -> "m4a" to "audio/mp4"
        "audio/mpeg", "audio/mp3" -> "mp3" to "audio/mpeg"
        "audio/opus", "audio/vorbis", "audio/ogg" -> "ogg" to "audio/ogg"
        "audio/flac" -> "flac" to "audio/flac"
        "audio/raw", "audio/x-wav" -> "wav" to "audio/wav"
        else -> null
    }

    fun validateRange(startMs: Long, endMs: Long, videoDurationMs: Long): Result<Pair<Long, Long>> {
        if (videoDurationMs <= 0L) {
            return Result.failure(IllegalArgumentException("Video duration is unavailable."))
        }
        if (startMs < 0L || endMs < 0L) {
            return Result.failure(IllegalArgumentException("Start and end times cannot be negative."))
        }
        if (startMs >= videoDurationMs) {
            return Result.failure(IllegalArgumentException("Start time must be before the end of the video."))
        }
        if (endMs > videoDurationMs + 50L) {
            return Result.failure(IllegalArgumentException("End time exceeds the video length."))
        }
        val clampedEnd = endMs.coerceAtMost(videoDurationMs)
        if (clampedEnd <= startMs) {
            return Result.failure(IllegalArgumentException("End time must be after start time."))
        }
        if (clampedEnd - startMs < MIN_EXTRACT_DURATION_MS) {
            return Result.failure(IllegalArgumentException("Select at least 0.2 seconds of audio."))
        }
        return Result.success(startMs to clampedEnd)
    }

    fun buildPlan(
        srcPath: String,
        outPath: String,
        videoDurationMs: Long,
        startMs: Long,
        endMs: Long,
        format: AudioExtractFormat,
        sourceAudio: SourceAudioInfo,
    ): AudioExtractPlan {
        require(sourceAudio.hasAudio) { "This video has no audio track to extract." }
        val (safeStart, safeEnd) = validateRange(startMs, endMs, videoDurationMs).getOrThrow()
        val extractDurMs = safeEnd - safeStart

        val copyContainer = if (format == AudioExtractFormat.COPY) {
            resolveCopyContainer(sourceAudio.codecMime)
        } else null
        val fellBackFromCopy = format == AudioExtractFormat.COPY && copyContainer == null
        val effectiveFormat = if (fellBackFromCopy) AudioExtractFormat.M4A else format
        val (ext, mime) = copyContainer ?: (effectiveFormat.defaultExtension to effectiveFormat.defaultMimeType)

        val args = mutableListOf(
            "-y",
            "-nostdin",
        )
        if (safeStart > 0L) {
            args.add("-ss")
            args.add(String.format(Locale.US, "%.3f", safeStart / 1000.0))
        }
        args.add("-i")
        args.add(srcPath)
        args.add("-t")
        args.add(String.format(Locale.US, "%.3f", extractDurMs / 1000.0))
        args.add("-map")
        args.add("0:a:0")
        args.add("-vn")
        args.add("-sn")
        args.add("-dn")
        args.add("-map_metadata")
        args.add("-1")
        args.add("-map_chapters")
        args.add("-1")

        val codec = effectiveFormat.ffmpegCodec ?: "aac"
        args.add("-c:a")
        args.add(codec)
        if (effectiveFormat.bitrate != null && codec != "copy") {
            args.add("-b:a")
            args.add(effectiveFormat.bitrate)
        }
        if (ext == "m4a") {
            args.add("-movflags")
            args.add("+faststart")
        }
        args.add(outPath)

        return AudioExtractPlan(
            startMs = safeStart,
            endMs = safeEnd,
            durationMs = extractDurMs,
            format = effectiveFormat,
            extension = ext,
            mimeType = mime,
            fellBackFromCopy = fellBackFromCopy,
            args = args,
        )
    }

    suspend fun extract(
        srcFile: File,
        outputDir: File,
        stem: String,
        videoDurationMs: Long,
        startMs: Long,
        endMs: Long,
        format: AudioExtractFormat,
    ): AudioExtractResult {
        val sourceAudio = probeAudio(srcFile)
        if (!sourceAudio.hasAudio) {
            return AudioExtractResult.Failure("This video has no audio track to extract.")
        }
        val safeStem = VideoStudioIntake.safeStem(stem).ifBlank { "extracted_audio" }
        val copyContainer = if (format == AudioExtractFormat.COPY) resolveCopyContainer(sourceAudio.codecMime) else null
        val previewExt = copyContainer?.first ?: format.defaultExtension
        outputDir.mkdirs()
        val outFile = File(outputDir, "${safeStem}.$previewExt")
        if (outFile.exists()) outFile.delete()

        val plan = try {
            buildPlan(
                srcPath = srcFile.absolutePath,
                outPath = outFile.absolutePath,
                videoDurationMs = videoDurationMs,
                startMs = startMs,
                endMs = endMs,
                format = format,
                sourceAudio = sourceAudio,
            )
        } catch (e: Exception) {
            if (outputDir.list().isNullOrEmpty()) outputDir.delete()
            return AudioExtractResult.Failure(e.message ?: "Invalid audio extraction range.")
        }

        val session = try {
            executeOwnedFfmpeg(plan.args.toTypedArray())
        } catch (e: kotlinx.coroutines.CancellationException) {
            outFile.delete()
            if (outputDir.list().isNullOrEmpty()) outputDir.delete()
            throw e
        } catch (e: Exception) {
            outFile.delete()
            if (outputDir.list().isNullOrEmpty()) outputDir.delete()
            return AudioExtractResult.Failure(e.message ?: "Audio extraction failed.")
        }

        val rc = session.returnCode
        if (ReturnCode.isCancel(rc)) {
            outFile.delete()
            if (outputDir.list().isNullOrEmpty()) outputDir.delete()
            return AudioExtractResult.Failure("Audio extraction cancelled.", cancelled = true)
        }
        if (!ReturnCode.isSuccess(rc) || !outFile.isFile || outFile.length() <= 0L) {
            outFile.delete()
            if (outputDir.list().isNullOrEmpty()) outputDir.delete()
            val tail = session.allLogsAsString?.lines()?.takeLast(6)?.joinToString("\n").orEmpty()
            return AudioExtractResult.Failure("Could not extract audio (code $rc). $tail".trim())
        }

        val verified = probeAudio(outFile)
        if (!verified.hasAudio) {
            outFile.delete()
            if (outputDir.list().isNullOrEmpty()) outputDir.delete()
            return AudioExtractResult.Failure("Extracted file did not contain a playable audio track.")
        }
        if (verified.durationMs > 0L) {
            // Allow shorter audio stream when source audio itself ends before the video container end.
            val expectedDurMs = if (sourceAudio.durationMs > 0L) {
                minOf(plan.durationMs, (sourceAudio.durationMs - plan.startMs).coerceAtLeast(100L))
            } else {
                plan.durationMs
            }
            val tolerance = maxOf(600L, expectedDurMs / 10L)
            if (abs(verified.durationMs - expectedDurMs) > tolerance && format != AudioExtractFormat.COPY) {
                outFile.delete()
                if (outputDir.list().isNullOrEmpty()) outputDir.delete()
                return AudioExtractResult.Failure(
                    "Extracted duration (${verified.durationMs} ms) differed from requested range ($expectedDurMs ms)."
                )
            }
        }
        return AudioExtractResult.Success(
            file = outFile,
            extension = plan.extension,
            mimeType = plan.mimeType,
            durationMs = verified.durationMs.takeIf { it > 0L } ?: plan.durationMs,
            sizeBytes = outFile.length(),
            fellBackFromCopy = plan.fellBackFromCopy,
        )
    }
}
