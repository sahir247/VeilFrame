package com.veilframe.app.media

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class BatchMediaShareHelperTest {
    @Test
    fun commonMimeTypePreservesExactOrPrefixMime() {
        assertEquals(
            "image/jpeg",
            BatchMediaShareHelper.commonMimeType(listOf(File("a.jpg"), File("b.jpeg")), "image/*"),
        )
        assertEquals(
            "image/*",
            BatchMediaShareHelper.commonMimeType(listOf(File("a.jpg"), File("b.png")), "image/*"),
        )
        assertEquals(
            "video/mp4",
            BatchMediaShareHelper.commonMimeType(listOf(File("a.mp4"), File("b.mp4")), "video/*"),
        )
        assertEquals(
            "video/*",
            BatchMediaShareHelper.commonMimeType(listOf(File("a.mp4"), File("b.mkv")), "video/*"),
        )
        assertEquals(
            "*/*",
            BatchMediaShareHelper.commonMimeType(listOf(File("a.mp4"), File("b.gif")), "*/*"),
        )
    }
}
