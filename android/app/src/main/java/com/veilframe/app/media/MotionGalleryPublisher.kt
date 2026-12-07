package com.veilframe.app.media

import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/** MediaStore ownership is independent from Activity/UI ownership. A row
 * remains unpublished until the source's complete byte count is copied and
 * its output stream successfully closes. Cancellation or any failure rolls
 * back the inserted row, including pre-Q publication failures. */
internal object MotionGalleryPublisher {
    internal interface Sink<T: Any> {
        fun insert(): T?
        fun open(target: T): OutputStream?
        fun commit(target: T): Boolean
        fun rollback(target: T)
    }
    internal fun <T: Any> publish(expected: Long, source: ()->InputStream,sink: Sink<T>,
        checkpoint: ()->Unit,cleanupFailure: (Exception)->Unit = {}): T {
        require(expected>0) { "Motion output unavailable" }
        checkpoint()
        val target=sink.insert() ?: error("MediaStore insert refused")
        var committed=false
        var primaryFailure: Throwable? = null
        try {
            checkpoint()
            val output=sink.open(target) ?: error("openOutputStream returned null")
            output.use { os ->
                source().use { input ->
                    val buffer=ByteArray(64*1024)
                    var copied=0L
                    while(true) {
                        checkpoint()
                        val n=input.read(buffer)
                        if(n<0) break
                        check(n>0 && n.toLong()<=expected-copied) { "Motion output changed during copy" }
                        os.write(buffer,0,n)
                        copied+=n
                    }
                    check(copied==expected) { "Incomplete motion output copy" }
                    os.flush()
                }
            }
            checkpoint()
            check(sink.commit(target)) { "MediaStore publication failed" }
            committed=true
            return target
        } catch (failure: Throwable) {
            primaryFailure = failure
            throw failure
        } finally {
            if(!committed) {
                try {
                    sink.rollback(target)
                } catch (cleanup: Exception) {
                    // Preserve the original error (including cancellation) and
                    // retain evidence that rollback itself did not complete.
                    val original = primaryFailure
                    if (original != null && original !== cleanup) original.addSuppressed(cleanup)
                    try {
                        cleanupFailure(cleanup)
                    } catch (reporting: Exception) {
                        if (original != null && original !== reporting) original.addSuppressed(reporting)
                    }
                }
            }
        }
    }

    fun publishVideo(resolver: ContentResolver,file: File,checkpoint: ()->Unit): Uri {
        check(file.isFile) { "Motion output unavailable" }
        val modern=Build.VERSION.SDK_INT>=Build.VERSION_CODES.Q
        val collection=if(modern) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            else MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val values=ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME,file.name)
            put(MediaStore.Video.Media.MIME_TYPE,"video/mp4")
            if(modern) {
                put(MediaStore.Video.Media.RELATIVE_PATH,"${Environment.DIRECTORY_MOVIES}/VeilFrame")
                put(MediaStore.Video.Media.IS_PENDING,1)
            }
        }
        return publish(file.length(),{ file.inputStream() },object: Sink<Uri> {
            override fun insert()=resolver.insert(collection,values)
            override fun open(target: Uri)=resolver.openOutputStream(target,"w")
            override fun commit(target: Uri): Boolean {
                if(!modern) return true
                val ready=ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING,0) }
                return resolver.update(target,ready,null,null)==1
            }
            override fun rollback(target: Uri) {
                check(resolver.delete(target,null,null)==1) { "Incomplete gallery entry was not removed" }
            }
        },checkpoint) { Log.w("MotionGalleryPublisher","Could not remove incomplete gallery entry",it) }
    }
}
