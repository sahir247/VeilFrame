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

/** Strict bounded read: replacement characters must never silently become
 * the editable source of an invalid UTF-8 document. */
internal object MarkdownTextInput {
    const val MAX_BYTES=8*1024*1024
    fun read(input: java.io.InputStream,checkpoint: ()->Unit): String {
        val output=java.io.ByteArrayOutputStream()
        val buffer=ByteArray(64*1024)
        while(true) {
            checkpoint()
            val n=input.read(buffer)
            if(n<0) break
            if(n==0) throw java.io.IOException("Markdown input made no progress")
            if(n>MAX_BYTES-output.size()) throw java.io.IOException("Markdown exceeds 8 MiB input limit")
            output.write(buffer,0,n)
        }
        checkpoint()
        return Charsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
            .decode(java.nio.ByteBuffer.wrap(output.toByteArray())).toString()
    }
}
