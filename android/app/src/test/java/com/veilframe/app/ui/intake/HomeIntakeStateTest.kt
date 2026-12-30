package com.veilframe.app.ui.intake

import com.veilframe.app.ui.compose.home.HomeIntakeKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeIntakeStateTest {

    @Test
    fun `monotonic token gate rejects delayed A after B picked and after clear`() {
        val gate = HomeIntakeTokenGate()
        val tokenA = gate.begin()
        assertTrue(gate.isCurrent(tokenA))

        val tokenB = gate.begin()
        assertFalse("Delayed A must be rejected after B starts", gate.isCurrent(tokenA))
        assertTrue(gate.isCurrent(tokenB))

        gate.invalidate()
        assertFalse("Delayed B must be rejected after explicit clear", gate.isCurrent(tokenB))
    }

    @Test
    fun `resolveHomeIntakeKind classifies media documents markdown and unknown files`() {
        assertEquals(HomeIntakeKind.PHOTO, resolveHomeIntakeKind("image/jpeg", "IMG_001.JPG"))
        assertEquals(HomeIntakeKind.PHOTO, resolveHomeIntakeKind("", "photo.heic"))
        assertEquals(HomeIntakeKind.VIDEO, resolveHomeIntakeKind("video/mp4", "clip.mp4"))
        assertEquals(HomeIntakeKind.PDF, resolveHomeIntakeKind("application/pdf", "doc.pdf"))
        assertEquals(HomeIntakeKind.MARKDOWN, resolveHomeIntakeKind("text/markdown", "notes.md"))
        assertEquals(HomeIntakeKind.DOCUMENT, resolveHomeIntakeKind("", "budget.xlsx"))
        assertEquals(HomeIntakeKind.DOCUMENT, resolveHomeIntakeKind("", "letter.docx"))
        assertEquals(HomeIntakeKind.OTHER, resolveHomeIntakeKind("application/octet-stream", "archive.bin"))
    }
}
