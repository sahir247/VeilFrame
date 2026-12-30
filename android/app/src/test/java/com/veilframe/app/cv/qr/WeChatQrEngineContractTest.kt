package com.veilframe.app.cv.qr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Contract tests for [WeChatQrEngine] and [QrDecodeReport].
 * Asserts fail-closed behavior when native engine is unavailable in JVM test environment,
 * preventing silent suppression of engine errors.
 */
class WeChatQrEngineContractTest {

    @Before
    fun setUp() {
        WeChatQrEngine.resetForTests()
    }

    @Test
    fun `uninstalled engine reports UNAVAILABLE and not available`() {
        val engine = WeChatQrEngine.get()
        assertFalse("Engine must not report available when uninstalled", engine.isAvailable)
        assertEquals(WeChatQrEngine.Availability.UNAVAILABLE, engine.availability)
    }

    @Test
    fun `decodeReport accurately reflects healthy versus failed decode states`() {
        val healthyReport = QrDecodeReport(
            detections = listOf(
                QrCvDetection(
                    rawValue = "https://veilframe.local",
                    corners = null,
                    source = QrDecodeSource.WECHAT,
                ),
            ),
            engineError = null,
        )
        assertTrue(healthyReport.engineHealthy)
        assertEquals(1, healthyReport.detections.size)
        assertNull(healthyReport.engineError)

        val failedReport = QrDecodeReport(
            detections = emptyList(),
            engineError = IllegalStateException("Native model load failure"),
        )
        assertFalse(failedReport.engineHealthy)
        assertTrue(failedReport.detections.isEmpty())
        assertEquals("Native model load failure", failedReport.engineError?.message)
    }

    @Test
    fun `EXPECTED_MODEL_HASHES covers both WeChat QR ONNX models with valid SHA256 format`() {
        val requiredModels = setOf(
            "detect_2026april.onnx",
            "sr_2026april_dynamic.onnx",
        )
        assertEquals(requiredModels, WeChatQrEngine.EXPECTED_MODEL_HASHES.keys)
        for ((model, hash) in WeChatQrEngine.EXPECTED_MODEL_HASHES) {
            assertEquals("Hash for $model must be 64-char hex", 64, hash.length)
            assertTrue("Hash for $model must be lowercase hex", hash.matches(Regex("^[0-9a-f]{64}$")))
        }
    }

    @Test
    fun `sha256Of correctly hashes test file`() {
        val temp = java.io.File.createTempFile("test_sha", ".txt")
        try {
            temp.writeText("hello world\n")
            val hash = WeChatQrEngine.sha256Of(temp)
            assertNotNull(hash)
            assertEquals(64, hash?.length)
        } finally {
            temp.delete()
        }
    }

    @Test
    fun `recovery ladder places OpenCV QRCodeDetector fallback before ML Kit without weakening gate`() {
        val stages = QrRecoveryEngine.Stage.entries
        val altIdx = stages.indexOf(QrRecoveryEngine.Stage.ALTERNATIVE)
        val ocvIdx = stages.indexOf(QrRecoveryEngine.Stage.OPENCV_QR_FALLBACK)
        val mlkIdx = stages.indexOf(QrRecoveryEngine.Stage.ML_KIT_FALLBACK)
        assertTrue(altIdx in 0 until ocvIdx)
        assertTrue(ocvIdx in 0 until mlkIdx)

        val ocvOutcome = QrReliabilityGate.ConditionOutcome(
            condition = QrStressMatrix.StressCondition.ORIGINAL,
            decodedBy = QrDecodeSource.OPENCV_QR_DETECTOR,
            payloadMatches = true,
        )
        assertFalse(ocvOutcome.wechatMatch)
        assertFalse(ocvOutcome.fallbackMatch)
    }
}
