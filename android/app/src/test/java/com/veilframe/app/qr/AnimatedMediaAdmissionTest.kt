package com.veilframe.app.qr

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
}
