package com.veilframe.app.document

import com.veilframe.app.cv.geometry.QuadDetector
import com.veilframe.app.ui.compose.scanner.ScannerFlashMode
import com.veilframe.app.ui.compose.scanner.ScannerShutterState
import com.veilframe.app.ui.compose.scanner.ScannerTrackingState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.opencv.core.Point

class ScannerModernUpgradeTest {

    @Test
    fun flashModeCyclesThroughAllFourModesAndWraps() {
        assertEquals(ScannerFlashMode.AUTO, ScannerFlashMode.OFF.next())
        assertEquals(ScannerFlashMode.ON, ScannerFlashMode.AUTO.next())
        assertEquals(ScannerFlashMode.TORCH, ScannerFlashMode.ON.next())
        assertEquals(ScannerFlashMode.OFF, ScannerFlashMode.TORCH.next())
    }

    @Test
    fun autoScanArmsOnlyWhenSteadyArmedReadyAndPastCooldown() {
        assertTrue(
            DocumentScannerController.shouldArmAutoScan(
                autoScanEnabled = true,
                cameraOpen = true,
                isCapturing = false,
                shutterState = ScannerShutterState.READY,
                tracking = ScannerTrackingState.STABLE,
                hasQuad = true,
                nowMs = 5_000L,
                cooldownUntilMs = 4_000L,
            ),
        )
        assertFalse(
            DocumentScannerController.shouldArmAutoScan(
                autoScanEnabled = false,
                cameraOpen = true,
                isCapturing = false,
                shutterState = ScannerShutterState.READY,
                tracking = ScannerTrackingState.STABLE,
                hasQuad = true,
                nowMs = 5_000L,
                cooldownUntilMs = 4_000L,
            ),
        )
        assertFalse(
            DocumentScannerController.shouldArmAutoScan(
                autoScanEnabled = true,
                cameraOpen = true,
                isCapturing = false,
                shutterState = ScannerShutterState.READY,
                tracking = ScannerTrackingState.STABLE,
                hasQuad = true,
                nowMs = 3_999L,
                cooldownUntilMs = 4_000L,
            ),
        )
        assertFalse(
            DocumentScannerController.shouldArmAutoScan(
                autoScanEnabled = true,
                cameraOpen = true,
                isCapturing = false,
                shutterState = ScannerShutterState.SETTLING,
                tracking = ScannerTrackingState.STABLE,
                hasQuad = true,
                nowMs = 5_000L,
                cooldownUntilMs = 4_000L,
            ),
        )
        assertFalse(
            DocumentScannerController.shouldArmAutoScan(
                autoScanEnabled = true,
                cameraOpen = true,
                isCapturing = false,
                shutterState = ScannerShutterState.READY,
                tracking = ScannerTrackingState.TRACKING,
                hasQuad = true,
                nowMs = 5_000L,
                cooldownUntilMs = 4_000L,
            ),
        )
        assertFalse(
            DocumentScannerController.shouldArmAutoScan(
                autoScanEnabled = true,
                cameraOpen = true,
                isCapturing = false,
                shutterState = ScannerShutterState.READY,
                tracking = ScannerTrackingState.STABLE,
                hasQuad = false,
                nowMs = 5_000L,
                cooldownUntilMs = 4_000L,
            ),
        )
    }

    @Test
    fun replacePageWithSplitIsAtomicAndRejectsStalePageId() {
        val session = DocumentSession()
        val p1 = ScannedPage(id = "p1")
        val p2 = ScannedPage(id = "p2")
        val p3 = ScannedPage(id = "p3")
        session.addPages(listOf(p1, p2, p3))

        assertFalse(session.replacePageWithSplit("missing", ScannedPage(id = "l"), ScannedPage(id = "r")))
        assertEquals(listOf("p1", "p2", "p3"), session.pages.map { it.id })

        val left = ScannedPage(id = "p2-left")
        val right = ScannedPage(id = "p2-right")
        assertTrue(session.replacePageWithSplit("p2", left, right))
        assertEquals(listOf("p1", "p2-left", "p2-right", "p3"), session.pages.map { it.id })
        assertEquals(1, session.activePageIndex)
    }

    @Test
    fun ossCosineAndScoringPreferOrthogonalLargerQuads() {
        val rightAngle = QuadDetector.absCornerCosine(Point(1.0, 0.0), Point(0.0, 1.0), Point(0.0, 0.0))
        assertEquals(0.0, rightAngle, 1e-5)
        val acute = QuadDetector.absCornerCosine(Point(1.0, 0.0), Point(1.0, 1.0), Point(0.0, 0.0))
        assertEquals(0.70710678, acute, 1e-4)

        val rectScore = QuadDetector.ossCandidateScore(area = 1000.0, weight = 3_000_000.0, maxCosine = 0.05)
        val skewedScore = QuadDetector.ossCandidateScore(area = 1200.0, weight = 3_000_000.0, maxCosine = 0.35)
        assertTrue(rectScore > skewedScore)
    }

    @Test
    fun defaultsStayOriginalWithoutSilentAutoFiltering() {
        val page = ScannedPage()
        assertEquals(com.veilframe.app.cv.document.DocumentScanner.DocumentMode.ORIGINAL, page.mode)
        assertEquals(
            com.veilframe.app.ui.compose.scanner.ScannerFilterOption.ORIGINAL,
            com.veilframe.app.ui.compose.scanner.DocumentScannerUiState().filterOption,
        )
        assertEquals(
            com.veilframe.app.ui.compose.scanner.ScannerFilterOption.ORIGINAL,
            scannerFilterFor(com.veilframe.app.cv.document.DocumentScanner.DocumentMode.AUTO, "None"),
        )
    }

    @Test
    fun autoScanRequiresMeteringAndRespectsSameDocumentLatch() {
        assertFalse(
            DocumentScannerController.shouldArmAutoScan(
                autoScanEnabled = true,
                cameraOpen = true,
                isCapturing = false,
                shutterState = ScannerShutterState.READY,
                tracking = ScannerTrackingState.STABLE,
                hasQuad = true,
                nowMs = 5_000L,
                cooldownUntilMs = 4_000L,
                meteringReady = false,
                isLatched = false,
            ),
        )
        assertFalse(
            DocumentScannerController.shouldArmAutoScan(
                autoScanEnabled = true,
                cameraOpen = true,
                isCapturing = false,
                shutterState = ScannerShutterState.READY,
                tracking = ScannerTrackingState.STABLE,
                hasQuad = true,
                nowMs = 5_000L,
                cooldownUntilMs = 4_000L,
                meteringReady = true,
                isLatched = true,
            ),
        )

        val base = listOf(Point(100.0, 100.0), Point(500.0, 100.0), Point(500.0, 700.0), Point(100.0, 700.0))
        val slightShake = listOf(Point(112.0, 108.0), Point(508.0, 96.0), Point(495.0, 710.0), Point(105.0, 695.0))
        val nextPage = listOf(Point(220.0, 100.0), Point(600.0, 100.0), Point(600.0, 700.0), Point(220.0, 700.0))
        // Frame 640x480 -> diag 800 -> 10% = 80px max drift
        assertTrue(DocumentScannerController.isSameAutoScanDocument(slightShake, base, 640, 480))
        assertFalse(DocumentScannerController.isSameAutoScanDocument(nextPage, base, 640, 480))
    }

    @Test
    fun whiteboardFilterMapsAndLoupeCentersAvoidEdges() {
        assertEquals(
            com.veilframe.app.cv.document.DocumentScanner.DocumentMode.WHITEBOARD,
            com.veilframe.app.ui.compose.scanner.ScannerFilterOption.WHITEBOARD.documentMode,
        )
        assertEquals(
            com.veilframe.app.ui.compose.scanner.ScannerFilterOption.WHITEBOARD,
            scannerFilterFor(com.veilframe.app.cv.document.DocumentScanner.DocumentMode.WHITEBOARD, "None"),
        )

        val above = com.veilframe.app.ui.views.InteractiveDocumentCropView.computeLoupeCenterPx(
            anchorX = 500f, anchorY = 600f, loupeRadiusPx = 60f, offsetPx = 40f,
            marginPx = 8f, containerWidthPx = 1000f, containerHeightPx = 1200f,
        )
        assertEquals(500f, above.first, 1e-3f)
        assertEquals(500f, above.second, 1e-3f)

        val left = com.veilframe.app.ui.views.InteractiveDocumentCropView.computeLoupeCenterPx(
            anchorX = 500f, anchorY = 80f, loupeRadiusPx = 60f, offsetPx = 40f,
            marginPx = 8f, containerWidthPx = 1000f, containerHeightPx = 1200f,
        )
        assertEquals(400f, left.first, 1e-3f)
        assertEquals(80f, left.second, 1e-3f)

        val right = com.veilframe.app.ui.views.InteractiveDocumentCropView.computeLoupeCenterPx(
            anchorX = 40f, anchorY = 40f, loupeRadiusPx = 60f, offsetPx = 40f,
            marginPx = 8f, containerWidthPx = 1000f, containerHeightPx = 1200f,
        )
        assertEquals(140f, right.first, 1e-3f)
        assertEquals(68f, right.second, 1e-3f)
    }
}
