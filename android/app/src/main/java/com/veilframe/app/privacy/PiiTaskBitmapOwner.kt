package com.veilframe.app.privacy

import android.graphics.Bitmap
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import java.io.IOException
import java.util.concurrent.Executor
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** ML Kit's timed wait does not cancel its task. The task owns a private
 * bitmap and client until completion, even after the caller times out.
 * A global nonblocking admission gate bounds outstanding copies. */
internal object PiiTaskBitmapOwner {
    private val permits=Semaphore(2)
    private val direct=Executor { it.run() }
    fun <T> await(source: Bitmap,timeoutMs: Long,close: ()->Unit,start: (Bitmap)->Task<T>): T {
        require(timeoutMs>0)
        if(!permits.tryAcquire()) {
            runCatching(close)
            throw IOException("PII detector task capacity exhausted")
        }
        var owned: Bitmap?=null
        val released=AtomicBoolean()
        fun release() {
            if(released.compareAndSet(false,true)) {
                try { runCatching(close) } finally {
                    try { owned?.recycle() } finally { permits.release() }
                }
            }
        }
        var registered=false
        try {
            require(source.width.toLong()*source.height<=4_000_000L) { "PII task bitmap exceeds budget" }
            val copy=source.copy(Bitmap.Config.ARGB_8888,false) ?: throw IOException("Cannot allocate PII task bitmap")
            owned=copy
            val task=start(copy)
            task.addOnCompleteListener(direct) { release() }
            registered=true
            return Tasks.await(task,timeoutMs,TimeUnit.MILLISECONDS)
        } finally {
            if(!registered) release()
        }
    }
}
