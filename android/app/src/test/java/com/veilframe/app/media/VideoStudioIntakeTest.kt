package com.veilframe.app.media

import kotlinx.coroutines.runBlocking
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
}
