package com.veilframe.app.media

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.io.IOException
import kotlinx.coroutines.CancellationException

class MotionGalleryPublisherTest {
    private class Sink: MotionGalleryPublisher.Sink<String> {
        var inserted=0;var commits=0;var rollbacks=0
        var permitCommit=true;var permitOpen=true;var throwOnClose=false;var throwOnRollback=false
        val bytes=ByteArrayOutputStream()
        override fun insert(): String { inserted++;return "row" }
        override fun open(target: String): OutputStream? {
            if(!permitOpen) return null
            return object: OutputStream() {
                override fun write(b: Int)=bytes.write(b)
                override fun write(b: ByteArray,off: Int,len: Int)=bytes.write(b,off,len)
                override fun close() { if(throwOnClose) throw IOException("close failure") }
            }
        }
        override fun commit(target: String): Boolean { commits++;return permitCommit }
        override fun rollback(target: String) {
            rollbacks++
            if (throwOnRollback) throw IOException("rollback failure")
        }
    }
    private val payload=byteArrayOf(1,2,3,4)
    private fun publish(s: Sink,size: Long=4,checkpoint: ()->Unit={}): String =
        MotionGalleryPublisher.publish(size,{ ByteArrayInputStream(payload) },s,checkpoint)

    @Test fun commitsOnlyAfterExactCopyAndClose() {
        val s=Sink()
        assertEquals("row",publish(s))
        assertArrayEquals(payload,s.bytes.toByteArray())
        assertEquals(1,s.commits)
        assertEquals(0,s.rollbacks)
    }
    @Test fun nullOutputShortOrGrowingSourceAndCloseFailureRollBack() {
        for(s in listOf(Sink().apply { permitOpen=false },Sink().apply { throwOnClose=true })) {
            assertTrue(runCatching { publish(s) }.isFailure)
            assertEquals(0,s.commits);assertEquals(1,s.rollbacks)
        }
        for(size in listOf(3L,5L)) {
            val s=Sink()
            assertTrue(runCatching { publish(s,size) }.isFailure)
            assertEquals(0,s.commits);assertEquals(1,s.rollbacks)
        }
    }
    @Test fun rollbackFailurePreservesOriginalFailureAndDiagnostic() {
        val s = Sink().apply { permitOpen = false; throwOnRollback = true }
        var reported: Exception? = null
        val error = assertThrows(IllegalStateException::class.java) {
            MotionGalleryPublisher.publish(4, { ByteArrayInputStream(payload) }, s, {},
                { reported = it })
        }
        assertEquals("openOutputStream returned null", error.message)
        assertEquals("rollback failure", error.suppressed.single().message)
        assertSame(error.suppressed.single(), reported)
        assertEquals(0, s.commits)
        assertEquals(1, s.rollbacks)
    }

    @Test fun cancellationBeforeCommitAndFailedCommitRollBackExactlyOnce() {
        val cancelled=Sink()
        var calls=0
        assertThrows(CancellationException::class.java) {
            publish(cancelled) { if(++calls==5) throw CancellationException("cancel") }
        }
        assertEquals(0,cancelled.commits);assertEquals(1,cancelled.rollbacks)
        val refused=Sink().apply { permitCommit=false }
        assertTrue(runCatching { publish(refused) }.isFailure)
        assertEquals(1,refused.commits);assertEquals(1,refused.rollbacks)
    }
}
