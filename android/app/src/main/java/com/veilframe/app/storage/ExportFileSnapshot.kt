package com.veilframe.app.storage

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Private, verified copy admitted before an external destination picker opens.
 * The digest is kept for the entire picker lifetime; never re-admit changed
 * bytes at result time. No promise of external provider atomicity. */
internal class ExportFileSnapshot private constructor(
    private val staged: File, private val length: Long, private val digest: ByteArray
) {
    private val released=java.util.concurrent.atomic.AtomicBoolean(false)
    companion object {
        // Retain a small working reserve for the rest of the application.
        private const val RESERVE=32L*1024*1024
        internal fun hasHeadroom(usable: Long,upcoming: Long): Boolean =
            usable>=RESERVE && upcoming>=0 && upcoming<=usable-RESERVE

        /** The caller owns an immutable byte copy and a fresh staging file.
         * Bind the destination to this digest before the picker is launched. */
        fun prepareBytes(bytes: ByteArray,target: File,checkpoint: ()->Unit): ExportFileSnapshot {
            if(bytes.isEmpty() || !target.isFile || target.length()!=0L)
                throw IOException("Invalid byte export staging input")
            val frozen=bytes.copyOf()
            val length=frozen.size.toLong()
            val directory=target.absoluteFile.parentFile ?: throw IOException("Missing export staging directory")
            if(!hasHeadroom(directory.usableSpace,length))
                throw IOException("Insufficient space for verified export staging")
            val source={frozen.inputStream()}
            val digest=VerifiedMediaTransfer.snapshot(length,source,checkpoint)
            VerifiedMediaTransfer.copyAndVerify(length,digest,source,
                {target.outputStream()},{target.inputStream()}) {
                    checkpoint()
                    if(!hasHeadroom(directory.usableSpace,0))
                        throw IOException("Export staging storage reserve exhausted")
                }
            checkpoint()
            return ExportFileSnapshot(target,length,digest)
        }

        /** The caller owns a newly created empty staging file and its cleanup,
         * including cancellation that discards the result of withContext. */
        fun prepare(source: File, target: File, expectedLength: Long, expectedModified: Long,
            checkpoint: ()->Unit): ExportFileSnapshot {
            if(expectedLength<=0 || !target.isFile || target.length()!=0L ||
                source.canonicalFile==target.canonicalFile) throw IOException("Invalid export staging input")
            fun checkSource() {
                checkpoint()
                if(!source.isFile || source.length()!=expectedLength || source.lastModified()!=expectedModified)
                    throw IOException("Export source changed or disappeared")
            }
            val directory=target.absoluteFile.parentFile ?: throw IOException("Missing export staging directory")
            if(!hasHeadroom(directory.usableSpace,expectedLength))
                throw IOException("Insufficient space for verified export staging")
            checkSource()
            val input={source.inputStream()}
            val admitted=VerifiedMediaTransfer.snapshot(expectedLength,input,checkpoint)
            checkSource()
            VerifiedMediaTransfer.copyAndVerify(expectedLength,admitted,input,
                {target.outputStream()},{target.inputStream()}) {
                    checkpoint()
                    if(!hasHeadroom(directory.usableSpace,0L))
                        throw IOException("Export staging storage reserve exhausted")
                }
            checkSource()
            return ExportFileSnapshot(target,expectedLength,admitted)
        }
    }

    fun publish(open: ()->OutputStream?,reopen: ()->InputStream?,checkpoint: ()->Unit) {
        if(released.get() || !staged.isFile || staged.length()!=length)
            throw IOException("Staged export changed or released")
        val input={staged.inputStream()}
        // Shared transfer already checks the admitted digest before open,
        // during copy and after reopening; avoid an additional full read.
        VerifiedMediaTransfer.copyAndVerify(length,digest,input,open,reopen) {
            checkpoint()
            if(released.get()) throw IOException("Staged export released")
        }
    }

    fun release() { if(released.compareAndSet(false,true)) staged.delete() }
}
