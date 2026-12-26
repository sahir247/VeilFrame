package com.veilframe.app.media

import java.io.File
import java.io.IOException
import java.io.InputStream

/** Copy provider input into a unique app-owned file. The untrusted display
 * name never participates in the path; only a short safe suffix is retained. */
internal object ImageStudioInputStager {
    const val MAX_BYTES=512L*1024*1024
    fun stage(directory: File,displayName: String,open: ()->InputStream?,
        maxBytes: Long=MAX_BYTES,checkpoint: ()->Unit={}): File {
        require(maxBytes in 1..MAX_BYTES)
        checkpoint()
        val ext=displayName.substringAfterLast('.',"").takeIf {
            it.length in 1..8 && it.all { c -> c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' }
        } ?: "img"
        val file=File.createTempFile("studio_input_",".$ext",directory)
        var complete=false
        try {
            val input=open() ?: throw IOException("Image provider returned no input")
            var copied=0L
            input.use { source ->
                file.outputStream().use { output ->
                    val buffer=ByteArray(64*1024)
                    while(true) {
                        checkpoint()
                        val n=source.read(buffer)
                        if(n<0) break
                        if(n==0 || n.toLong()>maxBytes-copied) throw IOException("Image input stalled or exceeds import byte limit")
                        output.write(buffer,0,n)
                        copied+=n
                    }
                    output.flush()
                }
            }
            checkpoint()
            if(copied==0L || file.length()!=copied) throw IOException("Incomplete image input")
            complete=true
            return file
        } finally {
            if(!complete) file.delete()
        }
    }
}
