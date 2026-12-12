package com.veilframe.app.storage

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/** Verify one immutable-length source snapshot and the actual bytes reopened
 * from a newly created destination. Stream factories must produce independent
 * streams positioned at byte zero. No claim of provider atomicity after return. */
internal object VerifiedMediaTransfer {
    fun snapshot(expected: Long, source: ()->InputStream, checkpoint: ()->Unit): ByteArray {
        require(expected>0L) { "Invalid source length" }
        return snapshotInternal(expected,source,checkpoint)
    }

    private fun snapshotInternal(expected: Long,source: ()->InputStream,checkpoint: ()->Unit): ByteArray {
        require(expected>=0L)
        return source().use { digest(it,null,expected,checkpoint) }.also { checkpoint() }
    }

    /** Empty text is legitimate, unlike an empty media/PDF artifact. Callers
     * must explicitly opt in; the original file contracts remain nonempty. */
    fun copyBytesAndVerify(bytes: ByteArray,allowEmpty: Boolean,
        open: ()->OutputStream?,reopen: ()->InputStream?,checkpoint: ()->Unit) {
        require(allowEmpty || bytes.isNotEmpty()) { "Invalid source length" }
        val frozen=bytes.copyOf()
        val expected=frozen.size.toLong()
        val source={ frozen.inputStream() }
        val admitted=snapshotInternal(expected,source,checkpoint)
        copyInternal(expected,admitted,source,open,reopen,checkpoint)
    }

    fun copyAndVerify(expected: Long, admittedDigest: ByteArray,
        source: ()->InputStream, open: ()->OutputStream?, reopen: ()->InputStream?,
        checkpoint: ()->Unit) {
        require(expected>0L)
        copyInternal(expected,admittedDigest,source,open,reopen,checkpoint)
    }

    private fun copyInternal(expected: Long,admittedDigest: ByteArray,
        source: ()->InputStream,open: ()->OutputStream?,reopen: ()->InputStream?,checkpoint: ()->Unit) {
        require(expected>=0L && admittedDigest.size==32)
        val expectedDigest=admittedDigest.copyOf()
        checkpoint()
        // Refuse an already changed source before opening/truncating the
        // external destination. The subsequent copy still checks its digest.
        if(!MessageDigest.isEqual(expectedDigest,snapshotInternal(expected,source,checkpoint)))
            throw IOException("Source content changed before transfer")
        checkpoint()
        val output=open() ?: throw IOException("Destination returned no output stream")
        val copied=output.use { sink ->
            val result=source().use { input -> digest(input,sink,expected,checkpoint) }
            sink.flush()
            result
        }
        checkpoint()
        if(!MessageDigest.isEqual(expectedDigest,copied))
            throw IOException("Source content changed during transfer")
        val input=reopen() ?: throw IOException("Destination cannot be reopened for verification")
        val saved=input.use { digest(it,null,expected,checkpoint) }
        checkpoint()
        if(!MessageDigest.isEqual(expectedDigest,saved))
            throw IOException("Destination content verification failed")
    }

    private fun digest(input: InputStream,output: OutputStream?,expected: Long,checkpoint: ()->Unit): ByteArray {
        val sha=MessageDigest.getInstance("SHA-256")
        val buffer=ByteArray(64*1024)
        var total=0L
        while(true) {
            checkpoint()
            val count=input.read(buffer)
            if(count<0) break
            if(count==0 || count.toLong()>expected-total)
                throw IOException("Transfer length changed or stream made no progress")
            sha.update(buffer,0,count)
            output?.write(buffer,0,count)
            total+=count
        }
        if(total!=expected) throw IOException("Incomplete transfer")
        checkpoint()
        return sha.digest()
    }
}
