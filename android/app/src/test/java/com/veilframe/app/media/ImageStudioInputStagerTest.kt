package com.veilframe.app.media

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class ImageStudioInputStagerTest {
    private fun fixture(block: (File)->Unit) {
        val dir=java.nio.file.Files.createTempDirectory("image_intake").toFile()
        try { block(dir) } finally { dir.deleteRecursively() }
    }
    @Test fun providerNamesCannotEscapeAndIdenticalNamesNeverOverwrite()=fixture { root ->
        val a=ImageStudioInputStager.stage(root,"../../private.png",{byteArrayOf(1).inputStream()})
        val b=ImageStudioInputStager.stage(root,"../../private.png",{byteArrayOf(2).inputStream()})
        assertEquals(root.canonicalFile,a.canonicalFile.parentFile)
        assertEquals(root.canonicalFile,b.canonicalFile.parentFile)
        assertNotEquals(a,b)
        assertArrayEquals(byteArrayOf(1),a.readBytes())
        assertArrayEquals(byteArrayOf(2),b.readBytes())
    }
    @Test fun failedEmptyOversizeAndCancelledIntakeLeaveNoFile()=fixture { root ->
        assertThrows(IOException::class.java) { ImageStudioInputStager.stage(root,"x.png",{null}) }
        assertThrows(IOException::class.java) { ImageStudioInputStager.stage(root,"x.png",{ByteArray(0).inputStream()}) }
        assertThrows(IOException::class.java) {
            ImageStudioInputStager.stage(root,"x.png",{ByteArray(11).inputStream()},maxBytes=10)
        }
        var cancelled=false
        val source=object: ByteArrayInputStream(byteArrayOf(1,2,3)) {
            override fun close() { cancelled=true }
        }
        assertThrows(kotlinx.coroutines.CancellationException::class.java) {
            ImageStudioInputStager.stage(root,"x.png",{source}) {
                if(cancelled) throw kotlinx.coroutines.CancellationException("cancelled")
            }
        }
        assertTrue(root.listFiles().orEmpty().isEmpty())
    }
}
