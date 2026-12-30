package com.veilframe.app.ocr

import org.junit.Assert.assertEquals
import org.junit.Test

class OcrCjkRtlPolicyTest {

    @Test
    fun visualToLogicalRtlMatchesExpectedReadingOrder() {
        assertEquals("שלום עולם", OcrConfidenceRoutingPolicy.visualToLogicalRtl("םלוע םולש"))
        assertEquals("سلام abc 123", OcrConfidenceRoutingPolicy.visualToLogicalRtl("abc 123 مالس"))
        assertEquals("سلام 2026", OcrConfidenceRoutingPolicy.visualToLogicalRtl("2026 مالس"))
        assertEquals("hello world", OcrConfidenceRoutingPolicy.visualToLogicalRtl("hello world"))
    }

    @Test
    fun strictRouterRespectsCjkAndRtlAvailability() {
        assertEquals(
            OcrRouteTarget.UNSUPPORTED_CJK,
            OcrStrictScriptRouter.route(OcrStrictScriptRouter.GROUP_CJK, hasWorldRecognizer = true, hasCjkRecognizer = false),
        )
        assertEquals(
            OcrRouteTarget.RECOGNIZE_CJK,
            OcrStrictScriptRouter.route(OcrStrictScriptRouter.GROUP_CJK, hasWorldRecognizer = false, hasCjkRecognizer = true),
        )
        assertEquals(
            OcrRouteTarget.UNSUPPORTED_RTL,
            OcrStrictScriptRouter.route(OcrStrictScriptRouter.GROUP_RTL, hasWorldRecognizer = true, hasRtlRecognizer = false),
        )
        assertEquals(
            OcrRouteTarget.RECOGNIZE_RTL,
            OcrStrictScriptRouter.route(OcrStrictScriptRouter.GROUP_RTL, hasWorldRecognizer = false, hasRtlRecognizer = true),
        )
    }
}
