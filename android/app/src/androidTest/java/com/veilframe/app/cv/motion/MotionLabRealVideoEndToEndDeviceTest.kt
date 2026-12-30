package com.veilframe.app.cv.motion

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.veilframe.app.VeilFrameProcessingService
import com.veilframe.app.cv.core.CvRuntime
import com.veilframe.app.media.rife.RifeModelManager
import com.veilframe.app.media.rife.RifeModelRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileInputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/**
 * Physical-device end-to-end verification of [VeilFrameProcessingService] Motion Lab pipelines
 * using real workspace videos (1080p + AAC audio, and 4K 3840x2160) on ARM64 hardware.
 */
@RunWith(AndroidJUnit4::class)
class MotionLabRealVideoEndToEndDeviceTest {

    companion object {
        private const val TAG = "MotionLabE2E"
        private val REAL_1080P_AAC = File("/data/local/tmp/veilframe_validation/motion_real/real_1080p_aac.mp4")
        private val REAL_4K_VIDEO = File("/data/local/tmp/veilframe_validation/motion_real/real_4k_video.mp4")
        private val STAGED_RIFE_DIR = File("/data/local/tmp/veilframe_validation/rife_models/rife-v4.15-lite")
    }

    private suspend fun runMotionJobAndAwaitCompletion(
        context: Context,
        inputFile: File,
        outputFile: File,
        method: String,
        multiplier: Int = 2,
        target60fps: Boolean = false
    ): Pair<String, File> {
        val targetJobId = UUID.randomUUID()
        val deferred = CompletableDeferred<Pair<String, File>>()
        val lastMessage = AtomicReference("")
        val previousCallback = VeilFrameProcessingService.jobCallback
        val listener = object : VeilFrameProcessingService.Companion.JobCallback {
            override fun onProgress(jobId: UUID, percent: Int, status: String) {
                if (jobId == targetJobId) {
                    lastMessage.set(status)
                    Log.i(TAG, "job=$jobId progress=$percent% msg=$status")
                }
            }

            override fun onCompleted(jobId: UUID, outputPath: String) {
                if (jobId == targetJobId) {
                    deferred.complete(lastMessage.get() to File(outputPath))
                }
            }

            override fun onFailed(jobId: UUID, error: String) {
                if (jobId == targetJobId && !deferred.isCompleted) {
                    deferred.completeExceptionally(AssertionError("Motion Lab job $jobId failed: $error"))
                }
            }
        }
        VeilFrameProcessingService.jobCallback = listener
        try {
            VeilFrameProcessingService.startMotionLab(
                context = context,
                inputUri = Uri.fromFile(inputFile),
                outputPath = outputFile.absolutePath,
                method = method,
                multiplier = multiplier,
                target60fps = target60fps,
                jobId = targetJobId
            )
            return withTimeout(120_000L) {
                deferred.await()
            }
        } finally {
            if (VeilFrameProcessingService.jobCallback === listener) {
                VeilFrameProcessingService.jobCallback = previousCallback
            }
        }
    }

    private fun extractVideoTrackDimensions(file: File): Pair<Int, Int> {
        val extractor = MediaExtractor()
        try {
            FileInputStream(file).use { extractor.setDataSource(it.fd) }
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                if (fmt.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true) {
                    return fmt.getInteger(MediaFormat.KEY_WIDTH) to fmt.getInteger(MediaFormat.KEY_HEIGHT)
                }
            }
            error("No video track in ${file.absolutePath}")
        } finally {
            extractor.release()
        }
    }

    @Test
    fun rifeZeroCopyRgb24WithHardwareEncoderProcessesReal1080pAudioMp4EndToEnd() = runBlocking {
        assumeTrue("Real 1080p+AAC fixture missing on device", REAL_1080P_AAC.isFile && REAL_1080P_AAC.length() > 0L)
        val paramSrc = File(STAGED_RIFE_DIR, "flownet.param")
        val binSrc = File(STAGED_RIFE_DIR, "flownet.bin")
        assumeTrue("Staged RIFE v4.15-lite weights missing on device", paramSrc.isFile && binSrc.isFile)

        CvRuntime.requireAvailable()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val rifeManager = RifeModelManager(context)
        val previousModel = rifeManager.getSelectedModel()
        val targetModelDir = File(context.filesDir, "models/${RifeModelRegistry.RIFE_V4_15_LITE.id}")
        val installedParamHere = !File(targetModelDir, "flownet.param").exists()
        val installedBinHere = !File(targetModelDir, "flownet.bin").exists()

        val localInput = File(context.cacheDir, "e2e_src_1080p_${UUID.randomUUID()}.mp4")
        val outFile = File(context.cacheDir, "e2e_rife_1080p_${UUID.randomUUID()}.mp4")
        try {
            REAL_1080P_AAC.copyTo(localInput, overwrite = true)
            targetModelDir.mkdirs()
            if (installedParamHere) paramSrc.copyTo(File(targetModelDir, "flownet.param"), overwrite = true)
            if (installedBinHere) binSrc.copyTo(File(targetModelDir, "flownet.bin"), overwrite = true)
            RifeModelManager.invalidateChecksumCache()
            assertTrue(
                "RIFE v4.15-lite checksum integrity verification failed",
                rifeManager.verifyModelIntegrity(RifeModelRegistry.RIFE_V4_15_LITE, forceFreshDigest = true)
            )
            rifeManager.setSelectedModel(RifeModelRegistry.RIFE_V4_15_LITE)

            val t0 = System.currentTimeMillis()
            val (completionMsg, produced) = runMotionJobAndAwaitCompletion(
                context = context,
                inputFile = localInput,
                outputFile = outFile,
                method = "RIFE",
                multiplier = 2,
                target60fps = false
            )
            val elapsedMs = System.currentTimeMillis() - t0
            Log.i(TAG, "Real 1080p+AAC RIFE 2x completed in ${elapsedMs}ms: $completionMsg")

            assertTrue("Expected RIFE completion without fallback, got '$completionMsg'",
                completionMsg.startsWith("Complete: RIFE interpolation succeeded"))
            assertTrue(produced.isFile && produced.length() > 0L)

            val (w, h) = extractVideoTrackDimensions(produced)
            assertEquals(1920, w)
            assertEquals(1080, h)

            val sourceTimeline = MotionLabTrackInspection.read(localInput)
            val retriever = MediaMetadataRetriever()
            val durationMs = try {
                FileInputStream(localInput).use { retriever.setDataSource(it.fd) }
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong()
            } finally {
                retriever.release()
            }
            val timing = MotionLabTimingContract.plan(
                presentationUs = sourceTimeline.presentationUs,
                durationMs = durationMs,
                target60Fps = false,
                requestedMultiplier = 2,
                videoDurationUs = sourceTimeline.durationUs
            )
            val outTimeline = MotionLabTrackInspection.read(produced, timing.expectedOutputFrames)
            MotionLabVfrMux.verify(outTimeline.presentationUs, outTimeline.durationUs, timing)
            assertEquals(sourceTimeline.audioTracks, outTimeline.audioTracks)
            val plannedDurMs = kotlin.math.ceil(MotionLabVfrMux.durationSeconds(timing) * 1000).toLong()
            MotionLabAudioTimeline.verifyTracks(
                source = MotionLabAudioInspection.read(localInput, sourceTimeline.presentationUs.first(), plannedDurMs * 1000L),
                output = MotionLabAudioInspection.read(produced, outTimeline.presentationUs.minOrNull() ?: 0L, plannedDurMs * 1000L),
                sourceVideoFirstUs = sourceTimeline.presentationUs.first(),
                outputVideoFirstUs = outTimeline.presentationUs.minOrNull() ?: 0L,
                durationMs = plannedDurMs
            )
        } finally {
            localInput.delete()
            outFile.delete()
            if (installedParamHere) File(targetModelDir, "flownet.param").delete()
            if (installedBinHere) File(targetModelDir, "flownet.bin").delete()
            rifeManager.setSelectedModel(previousModel)
            RifeModelManager.invalidateChecksumCache()
        }
    }

    @Test
    fun opticalFlowExact1920CapScalesReal4kVideoAndDisclosesDimensionsEndToEnd() = runBlocking {
        assumeTrue("Real 4K fixture missing on device", REAL_4K_VIDEO.isFile && REAL_4K_VIDEO.length() > 0L)

        CvRuntime.requireAvailable()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val localInput = File(context.cacheDir, "e2e_src_4k_${UUID.randomUUID()}.mp4")
        val outFile = File(context.cacheDir, "e2e_4k_optflow_${UUID.randomUUID()}.mp4")
        try {
            REAL_4K_VIDEO.copyTo(localInput, overwrite = true)
            val t0 = System.currentTimeMillis()
            val (completionMsg, produced) = runMotionJobAndAwaitCompletion(
                context = context,
                inputFile = localInput,
                outputFile = outFile,
                method = "DIS",
                multiplier = 2,
                target60fps = false
            )
            val elapsedMs = System.currentTimeMillis() - t0
            Log.i(TAG, "Real 4K Optical Flow 2x completed in ${elapsedMs}ms: $completionMsg")

            assertTrue(
                "Expected scaled dimension disclosure in completion message, got '$completionMsg'",
                completionMsg.contains("scaled from 3840×2160 to 1920×1080")
            )
            assertTrue(produced.isFile && produced.length() > 0L)

            val (w, h) = extractVideoTrackDimensions(produced)
            assertEquals("Optical Flow 4K must cap long edge to exact 1920", 1920, w)
            assertEquals("Optical Flow 4K must maintain 16:9 height 1080", 1080, h)

            val sourceTimeline = MotionLabTrackInspection.read(localInput)
            val retriever = MediaMetadataRetriever()
            val durationMs = try {
                FileInputStream(localInput).use { retriever.setDataSource(it.fd) }
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong()
            } finally {
                retriever.release()
            }
            val timing = MotionLabTimingContract.plan(
                presentationUs = sourceTimeline.presentationUs,
                durationMs = durationMs,
                target60Fps = false,
                requestedMultiplier = 2,
                videoDurationUs = sourceTimeline.durationUs
            )
            val outTimeline = MotionLabTrackInspection.read(produced, timing.expectedOutputFrames)
            MotionLabVfrMux.verify(outTimeline.presentationUs, outTimeline.durationUs, timing)
        } finally {
            localInput.delete()
            outFile.delete()
        }
    }
}
