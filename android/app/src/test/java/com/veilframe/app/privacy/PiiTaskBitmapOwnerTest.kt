package com.veilframe.app.privacy

import android.graphics.Bitmap
import com.google.android.gms.tasks.TaskCompletionSource
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

@RunWith(RobolectricTestRunner::class)
class PiiTaskBitmapOwnerTest {
    @Test fun timeoutRetainsPrivateInputUntilTaskCompletionAndNeverRecyclesCaller() {
        val source=Bitmap.createBitmap(16,16,Bitmap.Config.ARGB_8888)
        val task=TaskCompletionSource<String>()
        val worker=Executors.newSingleThreadExecutor()
        var copy: Bitmap?=null
        val closed=java.util.concurrent.atomic.AtomicInteger()
        try {
            worker.submit {
                assertThrows(TimeoutException::class.java) {
                    PiiTaskBitmapOwner.await<String>(source,20,{closed.incrementAndGet()}) { owned ->
                        copy=owned;task.task
                    }
                }
            }.get(5,TimeUnit.SECONDS)
            assertNotSame(source,copy)
            assertFalse(copy!!.isRecycled)
            assertEquals(0,closed.get())
            assertFalse(source.isRecycled)
            task.setResult("done")
            assertTrue(copy!!.isRecycled)
            assertEquals(1,closed.get())
            assertFalse(source.isRecycled)
        } finally {
            task.trySetResult("cleanup")
            worker.shutdownNow()
            source.recycle()
        }
    }
}
