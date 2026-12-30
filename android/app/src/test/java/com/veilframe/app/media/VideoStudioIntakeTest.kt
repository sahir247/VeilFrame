package com.veilframe.app.media

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException

class VideoStudioIntakeTest {
    @Test fun independentDraftsCannotLeakOnRemovalOrInitialImport() {
        val previous=VideoEditState(durationMs=1000,trimEndMs=1000,rotationAngle=90,isPiiBaked=true)
        val next=VideoEditState(durationMs=2000,trimEndMs=1800,rotationAngle=270)
        VideoStudioIntake.persistDraft(next,previous,false)
        assertEquals(270,next.rotationAngle)
        assertEquals(1800L,next.trimEndMs)
        assertFalse(next.isPiiBaked)
        VideoStudioIntake.persistDraft(next,previous,true)
        assertTrue(next.isPiiBaked)
        assertEquals(1000L,next.durationMs)
        assertFalse(VideoStudioIntake.safeStem("../../outside").contains('/'))
    }
    @Test fun providerFailureNeverLeavesAnAdmittedFile()=runBlocking<Unit> {
        val root=java.nio.file.Files.createTempDirectory("video_intake").toFile()
        try {
            assertThrows(IOException::class.java) { runBlocking { VideoStudioIntake.stage(root,"../../x.mp4"){null} } }
            val bad=object: ByteArrayInputStream(byteArrayOf(1)) {
                override fun close() { throw IOException("provider close failed") }
            }
            assertTrue(runCatching { VideoStudioIntake.stage(root,"x.mp4"){bad} }.isFailure)
            assertTrue(root.listFiles().orEmpty().isEmpty())
        } finally { root.deleteRecursively() }
    }

    @Test fun stagedVideoUsesUniqueFilesAndExactBytes() = runBlocking<Unit> {
        val root = java.nio.file.Files.createTempDirectory("video_stage").toFile()
        try {
            val bytes = ByteArray(12_345) { (it % 251).toByte() }
            val first = VideoStudioIntake.stage(root, "../../same.mp4") { bytes.inputStream() }
            val second = VideoStudioIntake.stage(root, "../../same.mp4") { bytes.inputStream() }
            assertNotEquals(first, second)
            assertEquals(root.canonicalFile, first.canonicalFile.parentFile)
            assertEquals("mp4", first.extension)
            assertArrayEquals(bytes, first.readBytes())
            assertArrayEquals(bytes, second.readBytes())
            val reserve = com.veilframe.app.storage.VideoSourceStaging.RESERVED_FREE_BYTES
            assertFalse(com.veilframe.app.storage.VideoSourceStaging.hasHeadroom(reserve, 1))
        } finally { root.deleteRecursively() }
    }

    @Test fun cancellationOnProviderCloseCannotAdmitAStagedFile() = runBlocking<Unit> {
        val root = java.nio.file.Files.createTempDirectory("video_cancel").toFile()
        try {
            var returned = false
            val job = launch {
                val owner = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]!!
                val input = object : ByteArrayInputStream(byteArrayOf(1, 2, 3)) {
                    override fun close() { owner.cancel() }
                }
                VideoStudioIntake.stage(root, "input.mp4") { input }
                returned = true
            }
            job.join()
            assertTrue(job.isCancelled)
            assertFalse(returned)
            assertTrue(root.listFiles().orEmpty().isEmpty())
        } finally { root.deleteRecursively() }
    }
}
