package com.veilframe.app.media

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageQualityRequestGateTest {
    @Test fun selectionAndAnalysisSupersedeEarlierCallbacks() {
        val gate = ImageQualityRequestGate()
        val firstDecode = gate.advance()
        val firstAnalysis = gate.advance()
        val secondDecode = gate.advance()
        assertFalse(gate.isCurrent(firstDecode))
        assertFalse(gate.isCurrent(firstAnalysis))
        assertTrue(gate.isCurrent(secondDecode))
    }

    @Test fun discardInvalidatesCurrentAnalysisEvenWithoutNewSource() {
        val gate = ImageQualityRequestGate()
        val analysis = gate.advance()
        gate.advance()
        assertFalse(gate.isCurrent(analysis))
    }
}
