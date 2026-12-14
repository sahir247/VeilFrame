package com.veilframe.app.document

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ScannerCheckpointWriterTest {
    @Test fun newestPendingSnapshotReplacesIntermediateWithoutPrematureSuccess() = runTest {
        val gate = CompletableDeferred<Unit>()
        val writes = mutableListOf<Int>()
        val writer = ScannerCheckpointWriter<Int>(this) {
            writes.add(it)
            if (it == 1) gate.await()
            it != 3
        }
        val first = writer.submit("doc", 1)
        runCurrent()
        val second = writer.submit("doc", 2)
        val third = writer.submit("doc", 3)
        assertSame(second, third)
        assertFalse(third.isCompleted)
        gate.complete(Unit)
        runCurrent()
        assertTrue(first.await())
        assertFalse(third.await())
        assertEquals(listOf(1, 3), writes)
    }

    @Test fun awaitingLatestFollowsNewerCheckpointSubmittedDuringWait() = runTest {
        val firstGate = CompletableDeferred<Unit>()
        val secondGate = CompletableDeferred<Unit>()
        val writer = ScannerCheckpointWriter<Int>(this) {
            if (it == 1) firstGate.await() else secondGate.await()
            it == 2
        }
        writer.submit("doc", 1)
        runCurrent()
        val result = CompletableDeferred<Boolean?>()
        val waiter = launch { result.complete(writer.awaitLatest("doc")) }
        runCurrent()
        writer.submit("doc", 2)
        firstGate.complete(Unit)
        runCurrent()
        assertFalse(result.isCompleted)
        secondGate.complete(Unit)
        runCurrent()
        assertEquals(true, result.await())
        waiter.join()
    }

    @Test fun fastSuccessorStillWinsAfterWriterDrainsQueue() = runTest {
        val gate = CompletableDeferred<Unit>()
        val writer = ScannerCheckpointWriter<Int>(this) {
            if (it == 1) gate.await()
            it == 2
        }
        writer.submit("doc", 1)
        runCurrent()
        val result = CompletableDeferred<Boolean?>()
        val waiter = launch { result.complete(writer.awaitLatest("doc")) }
        runCurrent()
        writer.submit("doc", 2)
        gate.complete(Unit)
        runCurrent()
        assertEquals(true, result.await())
        waiter.join()
    }

    @Test fun failedWriteDoesNotBlockNextCheckpoint() = runTest {
        val writer = ScannerCheckpointWriter<Int>(this) {
            if (it == 1) throw java.io.IOException("synthetic failure")
            true
        }
        val first = writer.submit("doc", 1)
        runCurrent()
        assertFalse(first.await())
        val second = writer.submit("doc", 2)
        runCurrent()
        assertTrue(second.await())
    }
}
