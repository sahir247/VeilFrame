package com.veilframe.app.qr

import com.veilframe.app.launchers.MainActivityLaunchers
import org.junit.Assert.*
import org.junit.Test

class AnimatedMediaAdmissionTest {
    @Test fun copyBudgetReservesFramesAndFreeSpace() {
        val mib = 1024L * 1024
        assertEquals(0L, AnimatedMediaHelper.inputBudget(100 * mib, 120))
        assertEquals(260 * mib, AnimatedMediaHelper.inputBudget(1000 * mib, 120))
        assertEquals(512 * mib, AnimatedMediaHelper.inputBudget(4000 * mib, 120))
    }

    @Test fun truncatedUnsignedWebpChunkCannotSupplyFrameTiming() {
        val bytes = ByteArray(36)
        "RIFF".toByteArray().copyInto(bytes, 0)
        "WEBP".toByteArray().copyInto(bytes, 8)
        "ANMF".toByteArray().copyInto(bytes, 12)
        // Claims more than the file contains, despite a plausible duration prefix.
        bytes[16] = 100
        bytes[32] = 50
        assertTrue(AnimatedMediaHelper.parseWebpDelays(bytes).isEmpty())
        bytes[16] = 0xff.toByte()
        bytes[17] = 0xff.toByte()
        bytes[18] = 0xff.toByte()
        bytes[19] = 0xff.toByte()
        assertTrue(AnimatedMediaHelper.parseWebpDelays(bytes).isEmpty())
    }

    @Test fun distinguishesStaticFromAnimatedWebpContainers() {
        fun webp(fourCc: String, chunkSize: Int, firstPayloadByte: Int = 0): ByteArray {
            val bytes = ByteArray(20 + maxOf(chunkSize, 10))
            "RIFF".toByteArray().copyInto(bytes, 0)
            "WEBP".toByteArray().copyInto(bytes, 8)
            fourCc.toByteArray().copyInto(bytes, 12)
            bytes[16] = (chunkSize and 0xFF).toByte()
            bytes[17] = ((chunkSize ushr 8) and 0xFF).toByte()
            bytes[18] = ((chunkSize ushr 16) and 0xFF).toByte()
            bytes[19] = ((chunkSize ushr 24) and 0xFF).toByte()
            bytes[20] = firstPayloadByte.toByte()
            return bytes
        }

        assertFalse(AnimatedMediaHelper.isAnimatedWebp(webp("VP8 ", 12, 0x00)))
        assertFalse(AnimatedMediaHelper.isAnimatedWebp(webp("VP8L", 12, 0x2F)))
        // VP8X with alpha (0x10) only — still a static WebP image.
        assertFalse(AnimatedMediaHelper.isAnimatedWebp(webp("VP8X", 10, 0x10)))
        // VP8X with animation flag (0x02).
        assertTrue(AnimatedMediaHelper.isAnimatedWebp(webp("VP8X", 10, 0x02)))
        assertTrue(AnimatedMediaHelper.isAnimatedWebp(webp("ANMF", 16, 0x00)))
        assertFalse(AnimatedMediaHelper.isAnimatedWebp(ByteArray(12)))
    }

    @Test fun qrImagePickersAreImageScopedAndIncludeWebp() {
        val images = MainActivityLaunchers.QR_IMAGE_MIME_TYPES.toList()
        assertTrue(images.contains("image/webp"))
        assertTrue(images.contains("image/*"))
        assertTrue(images.all { it.startsWith("image/") })

        val animated = MainActivityLaunchers.QR_ANIMATED_MEDIA_MIME_TYPES.toList()
        assertTrue(animated.contains("image/webp"))
        assertTrue(animated.contains("image/gif"))
        assertTrue(animated.contains("video/*"))
    }
}
