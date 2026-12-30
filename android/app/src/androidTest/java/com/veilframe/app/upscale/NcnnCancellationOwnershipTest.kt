package com.veilframe.app.upscale

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.veilframe.app.upscale.inference.NcnnNative
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NcnnCancellationOwnershipTest {
    @Test fun concurrentHandleCancellationIsIsolatedAndTerminal() {
        assertTrue(NcnnNative.isAvailable)
        val first=NcnnNative.createInstance(gpuid=-1,numThreads=1)
        val second=NcnnNative.createInstance(gpuid=-1,numThreads=1)
        val pool=java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            assertTrue(first>0 && second>0 && first!=second)
            val latch=java.util.concurrent.CountDownLatch(1)
            val cancelled=pool.submit<Int> {
                latch.await()
                NcnnNative.cancel(first)
                NcnnNative.loadModel(first,"missing.param","missing.bin",2,64)
            }
            val independent=pool.submit<Int> {
                latch.await()
                NcnnNative.loadModel(second,"missing.param","missing.bin",2,64)
            }
            latch.countDown()
            assertEquals(NcnnNative.STATUS_CANCELLED,cancelled.get(15,java.util.concurrent.TimeUnit.SECONDS).toInt())
            val secondStatus=independent.get(15,java.util.concurrent.TimeUnit.SECONDS)
            assertTrue(secondStatus<0 && secondStatus!=NcnnNative.STATUS_CANCELLED)
            NcnnNative.cancel(second)
            assertEquals(NcnnNative.STATUS_CANCELLED,
                NcnnNative.loadModel(second,"missing.param","missing.bin",2,64))
        } finally {
            pool.shutdownNow()
            if(first>0) NcnnNative.destroyInstance(first)
            if(second>0) NcnnNative.destroyInstance(second)
        }
    }

    @Test
    fun cancellationBeforeNativeWorkCannotBeResetByLaterCall() {
        assertTrue(NcnnNative.isAvailable)
        val handle = NcnnNative.createInstance(gpuid = -1, numThreads = 2)
        assertTrue(handle > 0)
        try {
            NcnnNative.cancel(handle)
            assertEquals(NcnnNative.STATUS_CANCELLED,
                NcnnNative.loadModel(handle, "missing.param", "missing.bin", 2, 64))
            assertEquals(NcnnNative.STATUS_CANCELLED,
                NcnnNative.processStripStreaming(handle, 16, 16, 3,
                    stripCallback = { _, _, _ -> fail("No strip expected"); -1 },
                    rowCallback = { _, _, _, _ -> fail("No row expected"); -1 }))
        } finally { NcnnNative.destroyInstance(handle) }
    }
}
