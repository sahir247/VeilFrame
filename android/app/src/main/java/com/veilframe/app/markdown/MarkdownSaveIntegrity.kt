package com.veilframe.app.markdown

import com.veilframe.app.storage.VerifiedMediaTransfer
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Main-thread document identity; equal contents and equal paths do not
 * make a previous document generation current again. */
internal class MarkdownDocumentEpoch {
    var current=0L
        private set
    fun advance(): Long { current=Math.addExact(current,1L);return current }
    fun matches(generation: Long)=generation==current
}

/** Private local document writes stage and verify before atomic replacement.
 * On filesystems without atomic replacement, fail instead of truncating. */
internal object MarkdownAtomicSave {
    fun write(target: File,bytes: ByteArray,checkpoint: ()->Unit) {
        require(target.isFile)
        val parent=requireNotNull(target.absoluteFile.parentFile)
        val staged=File.createTempFile(".markdown-save-",".tmp",parent)
        try {
            VerifiedMediaTransfer.copyBytesAndVerify(bytes,true,
                {staged.outputStream()},{staged.inputStream()},checkpoint)
            checkpoint()
            Files.move(staged.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
        } finally { staged.delete() }
    }
}
