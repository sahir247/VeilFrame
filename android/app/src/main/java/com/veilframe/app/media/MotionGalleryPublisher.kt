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
import com.veilframe.app.storage.VerifiedMediaTransfer

/** MediaStore ownership is independent from Activity/UI ownership. A row
 * remains unpublished until the copied bytes match the admitted source
 * digest and the provider's reopened bytes. Cancellation or failure rolls
 * back the inserted row, including pre-Q publication failures. */
internal object MotionGalleryPublisher {
    internal interface Sink<T: Any> {
        fun insert(): T?
        fun open(target: T): OutputStream?
        fun reopen(target: T): InputStream?
        fun commit(target: T): Boolean
        fun rollback(target: T)
    }
    internal fun <T: Any> publish(expected: Long, source: ()->InputStream,sink: Sink<T>,
        checkpoint: ()->Unit,cleanupFailure: (Exception)->Unit = {}): T {
        require(expected>0) { "Motion output unavailable" }
        checkpoint()
        val admitted=VerifiedMediaTransfer.snapshot(expected,source,checkpoint)
        val target=sink.insert() ?: error("MediaStore insert refused")
        var committed=false
        var primaryFailure: Throwable? = null
        try {
            checkpoint()
            VerifiedMediaTransfer.copyAndVerify(expected,admitted,source,
                { sink.open(target) ?: error("openOutputStream returned null") },
                { sink.reopen(target) },checkpoint)
            checkpoint()
            check(sink.commit(target)) { "MediaStore publication failed" }
            // A blocking provider can finish publication after cancellation.
            // Until this checkpoint returns, the inserted row is still owned
            // by the operation and must be removed on failure.
            checkpoint()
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

    fun publishVideo(resolver: ContentResolver, file: File, checkpoint: () -> Unit): Uri =
        publishVideo(resolver, file, "video/mp4", checkpoint)

    fun publishVideo(
        resolver: ContentResolver,
        file: File,
        mime: String,
        checkpoint: () -> Unit,
    ): Uri {
        val allowedVideo = setOf(
            "video/mp4", "video/x-matroska", "video/webm",
            "video/quicktime", "video/x-msvideo", "video/3gpp", "video/x-flv",
        )
        return when {
            mime == "image/gif" -> publishMedia(resolver, file, mime, image = true, checkpoint = checkpoint)
            mime in allowedVideo -> publishMedia(resolver, file, mime, image = false, checkpoint = checkpoint)
            else -> throw IllegalArgumentException("Unsupported gallery video MIME: $mime")
        }
    }

    fun publishImage(resolver: ContentResolver,file: File,mime: String,checkpoint: ()->Unit): Uri {
        require(
            mime in setOf(
                "image/png", "image/jpeg", "image/webp", "image/bmp", "image/tiff",
                "image/heif", "image/heic", "image/avif", "image/gif",
            )
        ) { "Unsupported gallery image MIME: $mime" }
        return publishMedia(resolver,file,mime,true,checkpoint)
    }

    private fun publishMedia(resolver: ContentResolver,file: File,mime: String,image: Boolean,checkpoint: ()->Unit): Uri {
        check(file.isFile) { "Media output unavailable" }
        val collection=if(image) {
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }
        val values=ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME,file.name)
            put(MediaStore.MediaColumns.MIME_TYPE,mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH,(if(image) Environment.DIRECTORY_PICTURES else Environment.DIRECTORY_MOVIES)+"/VeilFrame")
            put(MediaStore.MediaColumns.IS_PENDING,1)
        }
        return publish(file.length(),{ file.inputStream() },object: Sink<Uri> {
            override fun insert()=resolver.insert(collection,values)
            override fun open(target: Uri)=resolver.openOutputStream(target,"w")
            override fun reopen(target: Uri)=resolver.openInputStream(target)
            override fun commit(target: Uri): Boolean {
                val ready=ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING,0) }
                return resolver.update(target,ready,null,null)==1
            }
            override fun rollback(target: Uri) {
                check(resolver.delete(target,null,null)==1) { "Incomplete gallery entry was not removed" }
            }
        },checkpoint) { Log.w("MotionGalleryPublisher","Could not remove incomplete gallery entry",it) }
    }
}
