package com.veilframe.app.cv.segmentation.rembg

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException

class RembgImageSourceTest {
    @Test fun actualInputBytesAreBounded() {
        val payload = ByteArray(100_000) { (it % 251).toByte() }
        val out = ByteArrayOutputStream()
        assertEquals(payload.size.toLong(), RembgImageSource.copyBounded(payload.inputStream(), out, payload.size.toLong()))
        assertArrayEquals(payload, out.toByteArray())
        assertThrows(IOException::class.java) {
            RembgImageSource.copyBounded(payload.inputStream(), ByteArrayOutputStream(), 99_999)
        }
        assertThrows(IOException::class.java) {
            RembgImageSource.copyBounded(ByteArray(0).inputStream(), ByteArrayOutputStream(), 10)
        }
    }

    @Test fun cancellationCheckpointPreventsFurtherCopies() {
        val input = ByteArray(120_000).inputStream()
        val out = ByteArrayOutputStream()
        var calls = 0
        assertThrows(kotlinx.coroutines.CancellationException::class.java) {
            RembgImageSource.copyBounded(input, out, 120_000) {
                if (++calls == 2) throw kotlinx.coroutines.CancellationException("cancel")
            }
        }
        assertEquals(65_536, out.size())
    }

    @Test fun previewRetryPreservesCancellationAndReducesResolution() {
        val edges=RembgImageUtils.previewEdges(2048,128L*1024*1024)
        assertEquals(listOf(2048,1024,512,256),edges)
        val tried=mutableListOf<Int>()
        val result=RembgImageUtils.retryPreview(edges) { edge ->
            tried.add(edge)
            if(edge>512) throw OutOfMemoryError("fixture")
            edge
        }
        assertEquals(512,result)
        assertEquals(listOf(2048,1024,512),tried)
        assertThrows(kotlinx.coroutines.CancellationException::class.java) {
            RembgImageUtils.retryPreview(edges,{ throw kotlinx.coroutines.CancellationException("cancel") }) { error("must not decode") }
        }
        assertEquals(listOf(256),RembgImageUtils.previewEdges(2048,0L))
    }

    @Test fun largeComparisonBitmapUsesBoundedAspectPreservingDisplayGeometry() {
        val (w,h)=com.veilframe.app.ui.views.BeforeAfterSplitView.previewDimensions(12000,8000)
        assertTrue(w<=2048 && h<=2048 && w.toLong()*h<=2_000_000L)
        assertEquals(1.5,w.toDouble()/h,0.01)
        assertEquals(500 to 400,com.veilframe.app.ui.views.BeforeAfterSplitView.previewDimensions(500,400))
    }

    @Test fun originalExportAdmissionIsNotLimitedToJpegPngOr128Megapixels() {
        for(format in listOf("image/webp","image/heic","image/avif","image/bmp","image/gif","image/jpeg","image/png")) {
            assertTrue(OriginalResolutionCutout.supports(RembgSourceInfo(20000,10000,format,1L)))
        }
        assertTrue(OriginalResolutionCutout.supports(RembgSourceInfo(65500,1,"image/png",1L)))
        assertFalse(OriginalResolutionCutout.supports(RembgSourceInfo(65501,1,"image/png",1L)))
    }
}
