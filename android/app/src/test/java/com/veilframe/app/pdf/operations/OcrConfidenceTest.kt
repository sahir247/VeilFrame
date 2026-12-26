package com.veilframe.app.pdf.operations

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OcrConfidenceTest {
    @Test
    fun aggregatesActualWordConfidence() {
        val words = listOf(OcrWord("first", null, 0.2f), OcrWord("second", null, 0.6f))
        assertEquals(0.4f, pageOcrConfidence(words) ?: -1f, 0.0001f)
    }

    @Test
    fun missingOrInvalidConfidenceIsUnknown() {
        assertNull(pageOcrConfidence(emptyList()))
        assertNull(pageOcrConfidence(listOf(OcrWord("word", null, null))))
        assertNull(pageOcrConfidence(listOf(OcrWord("good", null, 0.95f), OcrWord("unknown", null, null))))
        assertNull(pageOcrConfidence(listOf(OcrWord("invalid", null, Float.NaN))))
    }

    @Test
    fun detectsSingleTokenMultiScriptChimerasWithoutBlockingMultilingualLines() {
        val policy = com.veilframe.app.ocr.OcrConfidenceRoutingPolicy
        // Exact observed Thai + Malayalam chimera emitted by rec_world on raw Latin header noise.
        org.junit.Assert.assertTrue(policy.hasMultiScriptChimeraToken("กนമ"))
        org.junit.Assert.assertFalse(policy.hasMultiScriptChimeraToken("বাংলা English"))
        org.junit.Assert.assertFalse(policy.hasMultiScriptChimeraToken("বাংলা"))
        org.junit.Assert.assertFalse(policy.hasMultiScriptChimeraToken("Social Science"))

        val shortLatinNoise = com.veilframe.app.ocr.OcrTextHypothesis(
            text = "p",
            confidence = 0.55f,
            source = "ocria_v152",
            pageNumber = 1,
            routeGroup = "latin",
        )
        val worldChimera = com.veilframe.app.ocr.OcrTextHypothesis(
            text = "กนമ",
            confidence = 0.92f,
            source = "ocria_v152",
            pageNumber = 1,
            routeGroup = "world",
        )
        val sel = policy.selectPreferredLine(
            primary = shortLatinNoise,
            alternate = worldChimera,
            profile = com.veilframe.app.ocr.OcrProcessingProfile.ACCURATE,
        )
        org.junit.Assert.assertFalse("Chimera alternate must be rejected", sel.swappedToAlternate)
        assertEquals("p", sel.chosen.text)

        val directChimera = worldChimera.copy(confidence = 0.65f)
        val reverseAlt = shortLatinNoise.copy(text = "pg", confidence = 0.62f)
        val reverseSel = policy.selectPreferredLine(
            primary = directChimera,
            alternate = reverseAlt,
            profile = com.veilframe.app.ocr.OcrProcessingProfile.ACCURATE,
        )
        org.junit.Assert.assertTrue("Direct world chimera should swap to clean Latin alt", reverseSel.swappedToAlternate)
        assertEquals("pg", reverseSel.chosen.text)
    }
}
