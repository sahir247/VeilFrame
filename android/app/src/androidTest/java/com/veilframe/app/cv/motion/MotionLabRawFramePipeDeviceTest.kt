package com.veilframe.app.cv.motion

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.veilframe.app.cv.core.CvRuntime
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import java.io.File
import java.io.IOException

@RunWith(AndroidJUnit4::class)
class MotionLabRawFramePipeDeviceTest {
    private fun temp() = File.createTempFile("raw_pipe_", ".bgr",
        InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)

    private fun rawOutput(file: File) = arrayOf("-map", "0:v:0", "-c:v", "rawvideo",
        "-pix_fmt", "bgr24", "-threads", "1", "-f", "rawvideo", file.absolutePath)

    @Test fun ffmpegReadsExactBitmapAndNonContiguousMatBytesWithBackpressure() = runBlocking {
        withTimeout(60_000) {
            CvRuntime.requireAvailable()
            val geometry = MotionLabRawFramePipe.Geometry(320, 240)
            val bitmap = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(0xff123456.toInt())
            val parent = Mat(242, 324, CvType.CV_8UC3, Scalar(7.0, 19.0, 231.0))
            val roi = parent.submat(1, 241, 2, 322)
            val output = temp()
            try {
                assertFalse(roi.isContinuous)
                MotionLabRawFramePipe.encode(geometry, 30.0, 2, rawOutput(output)) {
                    writeBitmap(bitmap)
                    writeMat(roi)
                }
                val frameSize = geometry.frameBytes.toInt()
                val first = byteArrayOf(0x56, 0x34, 0x12)
                val second = byteArrayOf(7, 19, 231.toByte())
                val expected = ByteArray(frameSize * 2) { index ->
                    if (index < frameSize) first[index % 3]
                    else second[(index-frameSize) % 3]
                }
                assertArrayEquals(expected, output.readBytes())
                assertFalse(bitmap.isRecycled)
                assertFalse(roi.empty())
            } finally {
                roi.release()
                parent.release()
                bitmap.recycle()
                output.delete()
            }
        }
    }

    @Test fun incompleteProducerClosesPipeAndRetiresNativeSession() = runBlocking {
        withTimeout(60_000) {
            val geometry = MotionLabRawFramePipe.Geometry(64, 64)
            val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            val output = temp()
            try {
                val failure = runCatching {
                    MotionLabRawFramePipe.encode(geometry, 24.0, 2, rawOutput(output)) {
                        writeBitmap(bitmap)
                    }
                }.exceptionOrNull()
                assertTrue("Expected incomplete producer rejection, got $failure", failure is IllegalStateException)
                // A new independent session must still work after the failed producer.
                MotionLabRawFramePipe.encode(geometry, 24.0, 1, rawOutput(output)) { writeBitmap(bitmap) }
                assertEquals(geometry.frameBytes, output.length())
            } finally {
                bitmap.recycle()
                output.delete()
            }
        }
    }

    @Test fun explicitCancellationDeliversEofAndRetiresOwnedSession() = runBlocking {
        withTimeout(60_000) {
            val geometry = MotionLabRawFramePipe.Geometry(320, 240)
            val bitmap = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888)
            val output = temp()
            val ready = CompletableDeferred<Unit>()
            try {
                val worker = launch(Dispatchers.IO) {
                    MotionLabRawFramePipe.encode(geometry, 24.0, 10, rawOutput(output)) {
                        writeBitmap(bitmap)
                        ready.complete(Unit)
                        awaitCancellation()
                    }
                }
                ready.await()
                worker.cancelAndJoin()
                assertTrue(worker.isCancelled)
                MotionLabRawFramePipe.encode(geometry, 24.0, 1, rawOutput(output)) { writeBitmap(bitmap) }
                assertEquals(geometry.frameBytes, output.length())
            } finally {
                bitmap.recycle()
                output.delete()
            }
        }
    }

    @Test fun simultaneousDecoderAndEncoderPreserveFramesAndRetireBothSessions() = runBlocking {
        withTimeout(60_000) {
            CvRuntime.requireAvailable()
            val geometry = MotionLabRawFramePipe.Geometry(320,240)
            val source = temp()
            val target = temp()
            val frameBytes = geometry.frameBytes.toInt()
            val expected = ByteArray(frameBytes*2) { (it*37).toByte() }
            source.writeBytes(expected)
            try {
                MotionLabRawFramePipe.encode(geometry,24.0,2,rawOutput(target)) {
                    val output = this
                    MotionLabRawFramePipe.decode(geometry,2,arrayOf("-f","rawvideo",
                        "-pixel_format","bgr24","-video_size","320x240","-framerate","24",
                        "-i",source.absolutePath)) {
                        repeat(2) {
                            val mat = readMat()
                            try { output.writeMat(mat) } finally { mat.release() }
                        }
                    }
                }
                assertArrayEquals(expected,target.readBytes())
            } finally { source.delete(); target.delete() }
        }
    }

    @Test fun decoderRejectsExtraFramesRatherThanDiscardingThem() = runBlocking {
        withTimeout(60_000) {
            CvRuntime.requireAvailable()
            val geometry = MotionLabRawFramePipe.Geometry(64,64)
            val source = temp()
            source.writeBytes(ByteArray(geometry.frameBytes.toInt()*2))
            try {
                val result = runCatching {
                    MotionLabRawFramePipe.decode(geometry,1,arrayOf("-f","rawvideo",
                        "-pixel_format","bgr24","-video_size","64x64","-framerate","24",
                        "-i",source.absolutePath)) { readMat().release() }
                }
                assertTrue(result.isFailure)
            } finally { source.delete() }
        }
    }

    @Test fun streamedH264RoundTripRetainsFrameCountAndEvenGeometry() = runBlocking {
        withTimeout(60_000) {
            CvRuntime.requireAvailable()
            val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
            val output = File.createTempFile("motion_h264_",".mp4",dir)
            val plan = MotionLabSourceGeometry(65,49,0).plan(false)
            val frame = Mat(49,65,CvType.CV_8UC3,Scalar(24.0,90.0,170.0))
            try {
                MotionLabRawFramePipe.encode(plan.geometry,24.0,4,arrayOf(
                    "-map","0:v:0","-an","-c:v","libx264","-preset","ultrafast","-crf","21",
                    "-vf",plan.encodeFilter,"-pix_fmt","yuv420p","-fps_mode","passthrough",
                    output.absolutePath)) { repeat(4) { writeMat(frame) } }
                val extractor = android.media.MediaExtractor()
                try {
                    extractor.setDataSource(output.absolutePath)
                    val format = extractor.getTrackFormat(0)
                    assertEquals(66,format.getInteger(android.media.MediaFormat.KEY_WIDTH))
                    assertEquals(50,format.getInteger(android.media.MediaFormat.KEY_HEIGHT))
                    extractor.selectTrack(0)
                    val pts = mutableListOf<Long>()
                    while (extractor.sampleTime >= 0) {
                        pts.add(extractor.sampleTime)
                        if (!extractor.advance()) break
                    }
                    MotionLabSequenceVerifier.verifyPresentation(pts,4,24.0)
                } finally { extractor.release() }
                MotionLabRawFramePipe.decode(MotionLabRawFramePipe.Geometry(66,50),4,
                    arrayOf("-i",output.absolutePath)) {
                    repeat(4) {
                        val decoded = readBitmap()
                        try {
                            assertEquals(66,decoded.width)
                            assertEquals(50,decoded.height)
                            val rgb = decoded.getPixel(16,16)
                            assertTrue(kotlin.math.abs(android.graphics.Color.red(rgb)-170) < 15)
                            assertTrue(kotlin.math.abs(android.graphics.Color.green(rgb)-90) < 15)
                            assertTrue(kotlin.math.abs(android.graphics.Color.blue(rgb)-24) < 15)
                        } finally { decoded.recycle() }
                    }
                }
            } finally { frame.release(); output.delete() }
        }
    }

    @Test fun variableCadenceH264DecodeMatchesSourcePtsAndResamplesToSixtyFps() = runBlocking {
        withTimeout(60_000) {
            CvRuntime.requireAvailable()
            val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
            val source = File.createTempFile("vfr_source_",".mp4",dir)
            val output = File.createTempFile("vfr_output_",".mp4",dir)
            val geometry = MotionLabRawFramePipe.Geometry(64,48)
            val frame = Mat(48,64,CvType.CV_8UC3,Scalar(24.0,90.0,170.0))
            fun pts(file: File): Pair<List<Long>,Long> {
                val extractor = android.media.MediaExtractor()
                try {
                    extractor.setDataSource(file.absolutePath)
                    val format = extractor.getTrackFormat(0)
                    val duration = format.getLong(android.media.MediaFormat.KEY_DURATION)
                    extractor.selectTrack(0)
                    val list = mutableListOf<Long>()
                    while (extractor.sampleTime >= 0) {
                        list.add(extractor.sampleTime)
                        if (!extractor.advance()) break
                    }
                    return list to duration
                } finally { extractor.release() }
            }
            try {
                // Input grid 100 Hz; output VFR PTS 0,30,100,140 ms; duration 150 ms.
                // executeWithArgumentsAsync passes argv directly; quotes here belong to
                // the filtergraph parser, not a shell. Do not double-escape its commas.
                MotionLabRawFramePipe.encode(geometry,100.0,4,arrayOf(
                    "-map","0:v:0","-an","-vf","settb=1/1000,setpts='if(eq(N,0),0,if(eq(N,1),30,if(eq(N,2),100,140)))'",
                    "-c:v","libx264","-preset","ultrafast","-pix_fmt","yuv420p",
                    // Supply a final 10 ms packet duration explicitly in the encoder time base.
                    // MP4 derives earlier durations from the adjacent DTS values (no B frames).
                    "-bf","0","-enc_time_base","1:1000","-bsf:v","setts=duration=10",
                    "-video_track_timescale","1000","-fps_mode","passthrough",source.absolutePath)) {
                    repeat(4) { writeMat(frame) }
                }
                val (sourcePts,durationUs) = pts(source)
                assertEquals("VFR fixture presentation order",listOf(0L,30_000L,100_000L,140_000L),sourcePts)
                assertEquals("VFR fixture duration",150_000L,durationUs)
                val plan = MotionLabTimingContract.plan(sourcePts,durationUs/1000,true,2,durationUs)
                assertTrue(plan.variableCadence)
                assertEquals(60.0,plan.outputFps,0.0)
                assertEquals(9,plan.expectedOutputFrames)
                MotionLabRawFramePipe.encode(geometry,plan.outputFps,plan.expectedOutputFrames,arrayOf(
                    "-map","0:v:0","-an","-c:v","libx264","-preset","ultrafast",
                    "-pix_fmt","yuv420p","-fps_mode","passthrough",output.absolutePath)) {
                    val sink = this
                    MotionLabRawFramePipe.decode(geometry,4,arrayOf("-i",source.absolutePath),
                        expectedPresentationUs=sourcePts) {
                        // Uniform pixels isolate the timeline test from optical-flow quality.
                        repeat(4) { index ->
                            val mat = readMat()
                            try {
                                val count = if (index == 3) plan.tailFrames else plan.pairFractions[index].size
                                repeat(count) { sink.writeMat(mat) }
                            } finally { mat.release() }
                        }
                    }
                }
                MotionLabSequenceVerifier.verifyPresentation(pts(output).first,plan.expectedOutputFrames,60.0)
            } finally { frame.release(); source.delete(); output.delete() }
        }
    }

    /** Exercise the actual provider, not just a fake stream sink. Only
     * uniquely named synthetic files created by this test are removed. */
    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test fun galleryPublicationVerifiesBytesAndRollsBackPendingOrJustPublishedRows() =
        runBlocking<Unit> { assertGalleryPublication(image = false) }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test fun imageGalleryPublicationVerifiesBytesAndRollsBackPendingOrJustPublishedRows() =
        runBlocking<Unit> { assertGalleryPublication(image = true) }

    @Suppress("DEPRECATION")
    private suspend fun assertGalleryPublication(image: Boolean) {
        withTimeout(60_000) {
            if (!image) CvRuntime.requireAvailable()
            val context=InstrumentationRegistry.getInstrumentation().targetContext
            val resolver=context.contentResolver
            val volume = android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY
            val store = if (image) android.provider.MediaStore.Images.Media.getContentUri(volume)
                else android.provider.MediaStore.Video.Media.getContentUri(volume)
            val id=android.provider.BaseColumns._ID
            val name=android.provider.MediaStore.MediaColumns.DISPLAY_NAME
            val pending=android.provider.MediaStore.MediaColumns.IS_PENDING
            data class Row(val uri: android.net.Uri,val pending: Boolean)
            fun rows(file: File): List<Row> {
                val projection=arrayOf(id,pending)
                val cursor=if(android.os.Build.VERSION.SDK_INT>=30) {
                    val args=android.os.Bundle().apply {
                        putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION,"$name=?")
                        putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,arrayOf(file.name))
                        putInt(android.provider.MediaStore.QUERY_ARG_MATCH_PENDING,android.provider.MediaStore.MATCH_INCLUDE)
                    }
                    resolver.query(store,projection,args,null)
                } else resolver.query(android.provider.MediaStore.setIncludePending(store),projection,
                    "$name=?",arrayOf(file.name),null)
                return requireNotNull(cursor) { "MediaStore query unavailable" }.use { c ->
                    buildList {
                        while(c.moveToNext()) add(Row(android.content.ContentUris.withAppendedId(store,c.getLong(0)),c.getInt(1)!=0))
                    }
                }
            }
            val source=File.createTempFile("vf_gallery_accept_",if (image) ".png" else ".mp4",context.cacheDir)
            val bitmap=Bitmap.createBitmap(64,48,Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(0xff185aaa.toInt())
            try {
                if (image) {
                    source.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                } else {
                    MotionLabRawFramePipe.encode(MotionLabRawFramePipe.Geometry(64,48),24.0,4,arrayOf(
                        "-map","0:v:0","-an","-c:v","libx264","-preset","ultrafast",
                        "-pix_fmt","yuv420p",source.absolutePath)) { repeat(4) { writeBitmap(bitmap) } }
                }
                fun publish(checkpoint: () -> Unit): android.net.Uri =
                    if (image) com.veilframe.app.media.MotionGalleryPublisher.publishImage(resolver,source,"image/png",checkpoint)
                    else com.veilframe.app.media.MotionGalleryPublisher.publishVideo(resolver,source,checkpoint)
                assertTrue(source.length() in 1..1_000_000L)
                assertTrue(rows(source).isEmpty())
                val published=publish {}
                val ready=rows(source).single()
                assertEquals(published,ready.uri)
                assertFalse(ready.pending)
                val reopened=requireNotNull(resolver.openInputStream(published)).use { it.readBytes() }
                assertArrayEquals(source.readBytes(),reopened)
                assertEquals(1,resolver.delete(published,null,null))
                assertTrue(rows(source).isEmpty())
                for(cancelPending in listOf(true,false)) {
                    var observed=false
                    assertThrows(kotlinx.coroutines.CancellationException::class.java) {
                        publish {
                            if(rows(source).any { it.pending==cancelPending }) {
                                observed=true
                                throw kotlinx.coroutines.CancellationException("synthetic publication cancellation")
                            }
                        }
                    }
                    assertTrue("Cancellation must occur at the intended real provider state",observed)
                    assertTrue("Cancelled gallery export left a row behind",rows(source).isEmpty())
                }
            } finally {
                try {
                    rows(source).forEach { row -> resolver.delete(row.uri,null,null) }
                } finally { bitmap.recycle();source.delete() }
            }
        }
    }

    @Test fun invalidEncoderDoesNotLeaveProducerBlocked() = runBlocking {
        withTimeout(60_000) {
            val bitmap = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888)
            val output = temp()
            try {
                val failure = runCatching {
                    MotionLabRawFramePipe.encode(
                        MotionLabRawFramePipe.Geometry(320, 240), 24.0, 10,
                        arrayOf("-c:v", "veilframe_nonexistent_codec", output.absolutePath),
                        stallTimeoutMs = 5_000
                    ) { repeat(10) { writeBitmap(bitmap) } }
                }.exceptionOrNull()
                assertTrue("Expected native encoder failure, got $failure", failure is IOException)
            } finally {
                bitmap.recycle()
                output.delete()
            }
        }
    }

    @Test fun explicitMultiplierPreservesVariablePacketCadenceThroughAudioRemux() = runBlocking<Unit> {
        withTimeout(60_000) {
            CvRuntime.requireAvailable()
            val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
            val video = File.createTempFile("vfr_preserve_",".mp4",dir)
            val muxed = File.createTempFile("vfr_audio_",".mp4",dir)
            val remuxed = File.createTempFile("vfr_audio_copy_",".mp4",dir)
            val geometry = MotionLabRawFramePipe.Geometry(64,48)
            val frame = Mat(48,64,CvType.CV_8UC3,Scalar(24.0,90.0,170.0))
            try {
                for(factor in listOf(2,4)) {
                val sourcePts=listOf(0L,31_111L,81_234L,120_001L)
                val plan=MotionLabTimingContract.plan(sourcePts,160,false,factor,160_001L)
                MotionLabRawFramePipe.encode(geometry,plan.outputFps,plan.expectedOutputFrames,arrayOf(
                    "-map","0:v:0","-an","-c:v","libx264","-preset","ultrafast",
                    "-pix_fmt","yuv420p","-fps_mode","passthrough") + MotionLabVfrMux.arguments(plan) +
                    arrayOf(video.absolutePath)) { repeat(plan.expectedOutputFrames) { writeMat(frame) } }
                fun verify(file: File, audio: Boolean) {
                    val extractor = android.media.MediaExtractor()
                    try {
                        extractor.setDataSource(file.absolutePath)
                        val formats = (0 until extractor.trackCount).map { extractor.getTrackFormat(it) }
                        val index = formats.indexOfFirst { it.getString(android.media.MediaFormat.KEY_MIME)?.startsWith("video/")==true }
                        assertTrue(index>=0)
                        assertEquals(audio,formats.any { it.getString(android.media.MediaFormat.KEY_MIME)?.startsWith("audio/")==true })
                        val duration = formats[index].getLong(android.media.MediaFormat.KEY_DURATION)
                        extractor.selectTrack(index)
                        val pts = mutableListOf<Long>()
                        while (extractor.sampleTime>=0) {
                            pts.add(extractor.sampleTime)
                            if (!extractor.advance()) break
                        }
                        MotionLabVfrMux.verify(pts,duration,plan)
                    } finally { extractor.release() }
                }
                verify(video,false)
                val result = com.veilframe.app.media.executeOwnedFfmpeg(arrayOf(
                    "-nostdin","-y","-i",video.absolutePath,"-f","lavfi","-i","anullsrc=r=48000:cl=mono",
                    "-map","0:v:0","-map","1:a:0","-c:v","copy","-c:a","aac","-t","0.160001",
                    "-video_track_timescale","1000000","-movie_timescale","1000000","-movflags","+faststart",muxed.absolutePath))
                assertTrue(com.arthenica.ffmpegkit.ReturnCode.isSuccess(result.returnCode))
                verify(muxed,true)
                // Test the actual production remux and extractor evidence,
                // not merely an audio stream created directly in the output.
                val before=MotionLabAudioInspection.read(muxed,0L,160_001L)
                assertTrue(before.single().packets.orEmpty().isNotEmpty())
                val remux=com.veilframe.app.media.executeOwnedFfmpeg(
                    MotionLabVfrMux.audioRemuxArguments(video.absolutePath,muxed.absolutePath,
                        remuxed.absolutePath,0L,plan))
                assertTrue(com.arthenica.ffmpegkit.ReturnCode.isSuccess(remux.returnCode))
                verify(remuxed,true)
                val after=MotionLabAudioInspection.read(remuxed,0L,160_001L)
                MotionLabAudioTimeline.verifyTracks(before,after,0L,0L,161L)
                }
            } finally { frame.release(); video.delete(); muxed.delete(); remuxed.delete() }
        }
    }

    @Test fun directBufferRgb24PipeRoundTripsZeroCopy() = runBlocking {
        withTimeout(60_000) {
            CvRuntime.requireAvailable()
            val geometry = MotionLabRawFramePipe.Geometry(320, 240)
            val frameBytes = geometry.frameBytes.toInt()
            val expected = ByteArray(frameBytes * 2) { ((it * 19 + 7) and 255).toByte() }
            val source = temp()
            val target = temp()
            source.writeBytes(expected)
            val directBuf = java.nio.ByteBuffer.allocateDirect(frameBytes)
            try {
                MotionLabRawFramePipe.encode(
                    geometry = geometry,
                    fps = 24.0,
                    expectedFrames = 2,
                    outputArguments = arrayOf(
                        "-map", "0:v:0", "-c:v", "rawvideo",
                        "-pix_fmt", "rgb24", "-f", "rawvideo", target.absolutePath
                    ),
                    pixelFormat = "rgb24"
                ) {
                    val output = this
                    MotionLabRawFramePipe.decode(
                        geometry = geometry,
                        expectedFrames = 2,
                        inputArguments = arrayOf(
                            "-f", "rawvideo", "-pixel_format", "rgb24",
                            "-video_size", "320x240", "-framerate", "24",
                            "-i", source.absolutePath
                        ),
                        pixelFormat = "rgb24"
                    ) {
                        repeat(2) {
                            readDirectBuffer(directBuf)
                            output.writeDirectBuffer(directBuf)
                        }
                    }
                }
                assertArrayEquals(expected, target.readBytes())
            } finally {
                source.delete()
                target.delete()
            }
        }
    }

    @Test fun hardwareMediaCodecEncoderGeneratesVerifiedVfrAndCfrMp4WithNativeYuvPack() = runBlocking {
        withTimeout(60_000) {
            CvRuntime.requireAvailable()
            System.loadLibrary("veilframe_ncnn")
            val codecName = MotionLabHardwareEncoder.findHardwareAvcCodecName()
            org.junit.Assume.assumeTrue("Device lacks hardware AVC encoder", codecName != null)
            val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
            val rawH264Vfr = File.createTempFile("hw_vfr_", ".h264", dir)
            val stageOutVfr = File.createTempFile("hw_mux_vfr_", ".mp4", dir)
            val rawH264Cfr = File.createTempFile("hw_cfr_", ".h264", dir)
            val stageOutCfr = File.createTempFile("hw_mux_cfr_", ".mp4", dir)
            val sourceDummy = File.createTempFile("hw_src_", ".mp4", dir)
            try {
                val planGeo = MotionLabSourceGeometry(320, 240, 0).plan(true)
                val frameBytes = planGeo.geometry.frameBytes.toInt()
                val rgbBuf = java.nio.ByteBuffer.allocateDirect(frameBytes)
                for (i in 0 until frameBytes step 3) {
                    rgbBuf.put(180.toByte())
                    rgbBuf.put(90.toByte())
                    rgbBuf.put(30.toByte())
                }

                // 1. VFR 1us contract verification
                val vfrTiming = MotionLabTimingContract.plan(
                    presentationUs = listOf(0L, 40_000L, 90_000L),
                    durationMs = 130L,
                    target60Fps = false,
                    requestedMultiplier = 2,
                    videoDurationUs = 130_000L
                )
                val encVfr = requireNotNull(MotionLabHardwareEncoder.tryOpen(rawH264Vfr, planGeo, vfrTiming))
                try {
                    for (idx in 0 until vfrTiming.expectedOutputFrames) {
                        val v = ((idx * 35 + 25) % 230).toByte()
                        rgbBuf.clear()
                        for (i in 0 until frameBytes step 3) {
                            rgbBuf.put(v)
                            rgbBuf.put(((idx * 50 + 40) % 230).toByte())
                            rgbBuf.put(30.toByte())
                        }
                        rgbBuf.rewind()
                        encVfr.writeDirectBuffer(rgbBuf, isBgr = false)
                    }
                    encVfr.finishAndMux(
                        sourceFile = sourceDummy,
                        outStageFile = stageOutVfr,
                        sourceVideoFirstUs = 0L,
                        hasAudio = false
                    )
                } finally {
                    encVfr.close()
                }
                val inspectedVfr = MotionLabTrackInspection.read(stageOutVfr, vfrTiming.expectedOutputFrames)
                android.util.Log.i(
                    "MotionHwTest",
                    "VFR codec=$codecName expectedPts=${vfrTiming.preservedPresentationUs} actualPts=${inspectedVfr.presentationUs} " +
                        "expectedDur=${vfrTiming.preservedDurationUs} actualDur=${inspectedVfr.durationUs}"
                )
                MotionLabVfrMux.verify(inspectedVfr.presentationUs, inspectedVfr.durationUs, vfrTiming)

                // Independent FFmpeg/libavformat verification of packet PTS & frame count (separate from MediaExtractor)
                val probeSession = com.arthenica.ffmpegkit.FFprobeKit.executeWithArguments(
                    arrayOf(
                        "-v", "error",
                        "-select_streams", "v:0",
                        "-show_entries", "packet=pts_time,dts_time,duration_time",
                        "-of", "csv=p=0",
                        stageOutVfr.absolutePath
                    )
                )
                assertTrue(
                    "FFprobe independent check must succeed: ${probeSession.failStackTrace} ${probeSession.allLogsAsString}",
                    com.arthenica.ffmpegkit.ReturnCode.isSuccess(probeSession.returnCode)
                )
                val ffprobePtsUs = probeSession.output.orEmpty()
                    .lineSequence()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .map { line ->
                        val ptsSec = line.substringBefore(',').toDouble()
                        kotlin.math.round(ptsSec * 1_000_000.0).toLong()
                    }
                    .toList()
                assertEquals(
                    "Independent FFprobe packet count must match expected output frames",
                    vfrTiming.expectedOutputFrames,
                    ffprobePtsUs.size
                )
                vfrTiming.preservedPresentationUs.zip(ffprobePtsUs).forEach { (expUs, gotUs) ->
                    assertTrue(
                        "Independent FFprobe PTS $gotUs us drifted from expected $expUs us",
                        kotlin.math.abs(gotUs - expUs) <= 1L
                    )
                }
                // Independent decoded frame sequence via FFmpeg showinfo (verifies no dropped/duplicate B-reorder frames)
                val showInfoSession = com.arthenica.ffmpegkit.FFmpegKit.executeWithArguments(
                    arrayOf("-v", "info", "-i", stageOutVfr.absolutePath, "-vf", "showinfo", "-f", "null", "-")
                )
                assertTrue(
                    "FFmpeg independent decode must succeed",
                    com.arthenica.ffmpegkit.ReturnCode.isSuccess(showInfoSession.returnCode)
                )
                val decodedFramePtsTimes = Regex("""pts_time:([0-9.]+)""")
                    .findAll(showInfoSession.allLogsAsString)
                    .map { kotlin.math.round(it.groupValues[1].toDouble() * 1_000_000.0).toLong() }
                    .toList()
                assertEquals(vfrTiming.expectedOutputFrames, decodedFramePtsTimes.size)
                vfrTiming.preservedPresentationUs.zip(decodedFramePtsTimes).forEach { (expUs, decUs) ->
                    assertTrue(
                        "Independent FFmpeg decoded frame PTS $decUs us drifted from $expUs us",
                        kotlin.math.abs(decUs - expUs) <= 10L
                    )
                }

                // 2. CFR 60fps contract verification
                val cfrTiming = MotionLabTimingContract.plan(
                    presentationUs = listOf(0L, 33_333L, 66_667L, 100_000L),
                    durationMs = 133L,
                    target60Fps = true,
                    requestedMultiplier = 2,
                    videoDurationUs = 133_333L
                )
                val encCfr = requireNotNull(MotionLabHardwareEncoder.tryOpen(rawH264Cfr, planGeo, cfrTiming))
                try {
                    repeat(cfrTiming.expectedOutputFrames) {
                        rgbBuf.rewind()
                        encCfr.writeDirectBuffer(rgbBuf, isBgr = false)
                    }
                    encCfr.finishAndMux(
                        sourceFile = sourceDummy,
                        outStageFile = stageOutCfr,
                        sourceVideoFirstUs = 0L,
                        hasAudio = false
                    )
                } finally {
                    encCfr.close()
                }
                val inspectedCfr = MotionLabTrackInspection.read(stageOutCfr, cfrTiming.expectedOutputFrames)
                android.util.Log.i(
                    "MotionHwTest",
                    "CFR codec=$codecName expectedFps=${cfrTiming.outputFps} actualPts=${inspectedCfr.presentationUs} " +
                        "actualDur=${inspectedCfr.durationUs}"
                )
                MotionLabVfrMux.verify(inspectedCfr.presentationUs, inspectedCfr.durationUs, cfrTiming)
            } finally {
                rawH264Vfr.delete()
                stageOutVfr.delete()
                rawH264Cfr.delete()
                stageOutCfr.delete()
                sourceDummy.delete()
            }
        }
    }
}
