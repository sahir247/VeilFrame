package com.veilframe.app.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrEnginePolicyTest {
    @Test
    fun candidate28MbCoreBytesMatchesVerifiedBundle() {
        // Locked OCRia-nano v1.5.2: 28,921,892 core bytes + 16,797 aux JSON = 28,938,689 B
        assertEquals(28_921_892L, OcrCandidateManifest28Mb.CORE_MODEL_BYTES)
        assertEquals(28_938_689L, OcrCandidateManifest28Mb.TOTAL_BUNDLE_BYTES)
    }

    @Test
    fun privacyProfileRefusesVerifiedOnIncompleteOrUnsupportedCoverage() {
        val empty = OcrCoverageEvaluator.evaluate(
            profile = OcrProcessingProfile.PRIVACY,
            detectedLineCount = 0,
            meanConfidence = null,
            failedRegions = 0,
            unsupportedScriptsDetected = emptyList(),
        )
        assertEquals(OcrCoverageStatus.UNVERIFIED_FAILED, empty.status)

        val failedTile = OcrCoverageEvaluator.evaluate(
            profile = OcrProcessingProfile.PRIVACY,
            detectedLineCount = 10,
            meanConfidence = 0.96f,
            failedRegions = 1,
            unsupportedScriptsDetected = emptyList(),
        )
        assertEquals(OcrCoverageStatus.UNVERIFIED_FAILED, failedTile.status)

        val unsupported = OcrCoverageEvaluator.evaluate(
            profile = OcrProcessingProfile.PRIVACY,
            detectedLineCount = 10,
            meanConfidence = 0.96f,
            failedRegions = 0,
            unsupportedScriptsDetected = listOf("CJK"),
        )
        assertEquals(OcrCoverageStatus.PARTIAL, unsupported.status)
        assertTrue(unsupported.warnings.any { it.contains("UNSUPPORTED_SCRIPT") })

        val lowConf = OcrCoverageEvaluator.evaluate(
            profile = OcrProcessingProfile.PRIVACY,
            detectedLineCount = 5,
            meanConfidence = 0.65f,
            failedRegions = 0,
            unsupportedScriptsDetected = emptyList(),
        )
        assertEquals(OcrCoverageStatus.PARTIAL, lowConf.status)

        val ok = OcrCoverageEvaluator.evaluate(
            profile = OcrProcessingProfile.PRIVACY,
            detectedLineCount = 12,
            meanConfidence = 0.91f,
            failedRegions = 0,
            unsupportedScriptsDetected = emptyList(),
        )
        assertEquals(OcrCoverageStatus.VERIFIED, ok.status)
    }

    @Test
    fun memoryBudgetProtectsInFlightModelsAndBoundsDensePages() {
        assertEquals(16, OcrMemoryBudget.maxRecognitionBatch(256, 2048L))
        assertEquals(4, OcrMemoryBudget.maxRecognitionBatch(1024, 2048L))
        assertEquals(2, OcrMemoryBudget.maxRecognitionBatch(1024, 384L))
        assertFalse(OcrMemoryBudget.canLoadLayoutModels(layoutRequested = false, availableRamMib = 4096L))
        assertFalse(OcrMemoryBudget.canLoadLayoutModels(layoutRequested = true, availableRamMib = 256L))
        assertTrue(OcrMemoryBudget.canLoadLayoutModels(layoutRequested = true, availableRamMib = 512L))

        val loaded = OcrModelSlot.entries.toSet()
        val inFlight = setOf(OcrModelSlot.TABLENET)
        val evict = OcrMemoryBudget.selectEvictionCandidates(loaded, inFlight, severeMemoryPressure = false)
        assertEquals(listOf(OcrModelSlot.AXIAL_TNMX), evict)
        assertFalse(OcrModelSlot.TABLENET in evict)

        // Pairwise attention scaling grows O(N^2) and dense pages split with overlapping windows
        val m128 = OcrMemoryBudget.estimatePairwiseFp32Bytes(128)
        val m512 = OcrMemoryBudget.estimatePairwiseFp32Bytes(512)
        assertEquals(16L * m128, m512)

        val windows = OcrMemoryBudget.partitionDenseLayoutUnits(420)
        assertTrue(windows.size >= 3)
        assertEquals(0, windows.first().startIndex)
        assertEquals(420, windows.last().endIndexExclusive)
        for (i in 0 until windows.lastIndex) {
            assertTrue(windows[i].endIndexExclusive - windows[i + 1].startIndex >= OcrMemoryBudget.DENSE_WINDOW_OVERLAP)
        }
        assertEquals(4, OcrMemoryBudget.computeThreadPlan(8, isLowThermalOrMemory = false, vulkanAvailable = false).cpuThreads)
        assertEquals(6, OcrMemoryBudget.computeThreadPlan(8, isLowThermalOrMemory = false, vulkanAvailable = false, allowBurst = true).cpuThreads)
        assertEquals(4, OcrMemoryBudget.computeThreadPlan(8, isLowThermalOrMemory = false, vulkanAvailable = false, moderateThermal = true, allowBurst = true).cpuThreads)
        assertEquals(2, OcrMemoryBudget.computeThreadPlan(8, isLowThermalOrMemory = true, vulkanAvailable = false).cpuThreads)
        assertTrue(OcrMemoryBudget.shouldUseSequentialStageRelease(availableRamMib = 1024L, strictMemoryTarget = false))
        assertTrue(OcrMemoryBudget.shouldUseSequentialStageRelease(availableRamMib = 4096L, strictMemoryTarget = true))
        assertFalse(OcrMemoryBudget.shouldUseSequentialStageRelease(availableRamMib = 4096L, strictMemoryTarget = false))
        assertEquals(1, OcrMemoryBudget.maxConcurrentPages(4096L))
        assertEquals(384, OcrMemoryBudget.widthBucketPx(300))
        assertEquals(128, OcrMemoryBudget.widthBucketPx(50))

        // Thermal hysteresis steps down immediately but waits dwell time before stepping back up
        val sched = OcrThermalThreadScheduler(availableProcessors = 8, dwellMs = 10_000L)
        assertEquals(4, sched.update(thermalStatus = 0, availableRamMib = 2048L, burstEnabled = false, nowMs = 0L).cpuThreads)
        assertEquals(6, sched.update(thermalStatus = 0, availableRamMib = 2048L, burstEnabled = true, nowMs = 12_000L).cpuThreads)
        assertEquals(2, sched.update(thermalStatus = 3, availableRamMib = 2048L, burstEnabled = true, nowMs = 13_000L).cpuThreads)
        assertEquals(2, sched.update(thermalStatus = 0, availableRamMib = 2048L, burstEnabled = true, nowMs = 15_000L).cpuThreads)
        assertEquals(6, sched.update(thermalStatus = 0, availableRamMib = 2048L, burstEnabled = true, nowMs = 25_000L).cpuThreads)
    }

    @Test
    fun overlappingDetectorTilingIsSelectiveBoundedAndDeduplicatesSeams() {
        assertFalse(OcrProcessingProfile.FAST.overlappingTiling)
        assertTrue(OcrProcessingProfile.ACCURATE.overlappingTiling)
        assertTrue(OcrProcessingProfile.PRIVACY.overlappingTiling)

        // Small or low-RAM pages skip extra tiling passes completely.
        assertFalse(OcriaGeometryAndOps.shouldRunOverlappingTiles(1280, 1600, availableRamMib = 2048L))
        assertFalse(OcriaGeometryAndOps.shouldRunOverlappingTiles(2400, 3200, availableRamMib = 384L))
        assertTrue(OcriaGeometryAndOps.shouldRunOverlappingTiles(2400, 3200, availableRamMib = 1024L))

        // Standard high-res A4/4:3 page splits into a 2x2 overlapping grid covering 100% of bounds.
        val tiles = OcriaGeometryAndOps.computeDetectorTiles(2400, 3200, overlapFraction = 0.14f)
        assertEquals(4, tiles.size)
        assertEquals(0, tiles.minOf { it.x0 })
        assertEquals(0, tiles.minOf { it.y0 })
        assertEquals(2400, tiles.maxOf { it.x1 })
        assertEquals(3200, tiles.maxOf { it.y1 })
        // Horizontal and vertical seam overlap strictly positive.
        assertTrue(tiles[0].x1 > tiles[1].x0)
        assertTrue(tiles[0].y1 > tiles[2].y0)

        // Extreme strip aspect ratios split into 2 overlapping tiles instead of 4 tiny ones.
        assertEquals(2, OcriaGeometryAndOps.computeDetectorTiles(3600, 900).size)
        assertEquals(2, OcriaGeometryAndOps.computeDetectorTiles(900, 3600).size)

        // Cross-tile offset + dedup keeps genuinely new small lines while suppressing seam duplicates.
        fun rectQuad(x0: Double, y0: Double, x1: Double, y1: Double) = OcriaQuad(
            org.opencv.core.Point(x0, y0),
            org.opencv.core.Point(x1, y0),
            org.opencv.core.Point(x1, y1),
            org.opencv.core.Point(x0, y1),
        )
        val existing = listOf(rectQuad(100.0, 100.0, 500.0, 140.0))
        val tiled = listOf(
            OcriaGeometryAndOps.offsetQuad(rectQuad(10.0, 10.0, 410.0, 50.0), 90, 90),   // exact dup at (100..500, 100..140)
            OcriaGeometryAndOps.offsetQuad(rectQuad(100.0, 500.0, 220.0, 524.0), 1200, 1500), // newly recovered small box
        )
        val merged = OcriaGeometryAndOps.mergeTiledBoxes(existing, tiled)
        assertEquals(2, merged.size)
        assertEquals(1300.0, merged[1].tl.x, 0.01)
        assertEquals(2000.0, merged[1].tl.y, 0.01)
    }

    @Test
    fun mlKitComparisonBucketsSeparateBengaliAndIndicScripts() {
        assertEquals("mlkit_supported_dedicated", MlKitComparisonPolicy.bucketForLanguage("en"))
        assertEquals("mlkit_supported_dedicated", MlKitComparisonPolicy.bucketForLanguage("hi"))
        assertEquals("indic_or_script_without_dedicated_mlkit", MlKitComparisonPolicy.bucketForLanguage("bn"))
        assertEquals("indic_or_script_without_dedicated_mlkit", MlKitComparisonPolicy.bucketForLanguage("te"))
    }

    @Test
    fun backendCoordinatorKeepsMlKitDefaultAndFailsClosedOnMissingModelsOrUnsupportedScripts() {
        assertFalse(OcrBackendCoordinator.MIGRATION_GATES_PASSED)
        assertFalse(OcrBackendCoordinator.LEGAL_DISTRIBUTION_CLEARED)
        assertEquals(OcrBackendKind.ML_KIT_ACTIVE, OcrBackendCoordinator.defaultBackend())
        assertTrue(OcrBackendCoordinator.preferNativePdfText("Embedded PDF text"))
        assertFalse(OcrBackendCoordinator.preferNativePdfText("   \n  "))

        val defaultRes = OcrBackendCoordinator.resolveBackend()
        assertEquals(OcrBackendKind.ML_KIT_ACTIVE, defaultRes.selected)
        assertTrue(defaultRes.availability is OcrBackendAvailability.Ready)

        val missingRes = OcrBackendCoordinator.resolveBackend(
            requested = OcrBackendKind.OCRIA_OPENCV51,
            modelsDir = null,
            scriptName = "LATIN",
            requireNativeRuntime = false,
        )
        assertTrue(missingRes.availability is OcrBackendAvailability.Unavailable)
        assertTrue(missingRes.warnings.any { it.contains("LEGAL_CLEARANCE_PENDING") })

        val cjkRes = OcrBackendCoordinator.resolveBackend(
            requested = OcrBackendKind.OCRIA_OPENCV51,
            modelsDir = null,
            scriptName = "CHINESE",
            requireNativeRuntime = false,
        )
        assertTrue(cjkRes.availability is OcrBackendAvailability.UnsupportedScript)
        assertFalse(OcrBackendCoordinator.isScriptSupportedByActiveOcriaBundle("ARABIC"))
        assertTrue(OcrBackendCoordinator.isScriptSupportedByActiveOcriaBundle("DEVANAGARI"))
    }

    @Test
    fun piiPreservationGuardBlocksPanEmailIfscAndGstinCorruption() {
        // PAN with only 4 digits must block swap when mutated by world recognizer
        assertFalse(
            OcrPiiPreservationGuard.preservesProtectedAsciiPii(
                originalText = "Tax Ref: XMGJQ6295C",
                alternateText = "करRef: XMGJQ629",
                alternateConfidence = 0.99f,
                originalConfidence = 0.80f,
            ),
        )
        // Swap allowed when PAN is preserved verbatim
        assertTrue(
            OcrPiiPreservationGuard.preservesProtectedAsciiPii(
                originalText = "XMGJQ6295C",
                alternateText = "कर संदर्भ XMGJQ6295C",
                alternateConfidence = 0.92f,
                originalConfidence = 0.80f,
            ),
        )
        // Email mutation blocked even when '@' survives
        assertFalse(
            OcrPiiPreservationGuard.preservesProtectedAsciiPii(
                originalText = "billing.513@kestrel-22.org",
                alternateText = "billing@kestrel.org",
                alternateConfidence = 0.99f,
                originalConfidence = 0.80f,
            ),
        )
        // IFSC and GSTIN protected
        assertFalse(
            OcrPiiPreservationGuard.preservesProtectedAsciiPii(
                originalText = "IFSC: HDFC0001234",
                alternateText = "IFSC: HDFC00012",
                alternateConfidence = 0.98f,
                originalConfidence = 0.70f,
            ),
        )
        assertFalse(
            OcrPiiPreservationGuard.preservesProtectedAsciiPii(
                originalText = "GST: 27AAPFU0939F1ZV",
                alternateText = "GST: 27AAPFU",
                alternateConfidence = 0.99f,
                originalConfidence = 0.70f,
            ),
        )
        // Plain Indic rescue with no ASCII PII allowed
        assertTrue(
            OcrPiiPreservationGuard.preservesProtectedAsciiPii(
                originalText = "59",
                alternateText = "ગુજરાતી 5920",
                alternateConfidence = 0.95f,
                originalConfidence = 0.82f,
            ),
        )
    }

    @Test
    fun multiHypothesisAnalyzerRetainsPiiAndSeparatesProcessingFromCoverage() {
        val box1 = OcrBenchmarkBox(10f, 20f, 300f, 52f)
        val quad1 = listOf(10f to 20f, 300f to 20f, 300f to 52f, 10f to 52f)
        val hyps = listOf(
            listOf(
                OcrTextHypothesis(
                    text = "Contact: billing.901@kestrel-65.org",
                    confidence = 0.81f,
                    source = "primary_latin",
                    pageNumber = 2,
                    routeGroup = "latin",
                    reason = "primary",
                    bboxPx = box1,
                    quadPx = quad1,
                ),
                OcrTextHypothesis(
                    text = "Contact: biling.901@kestrel-65.org",
                    confidence = 0.92f,
                    source = "alt_world",
                    pageNumber = 2,
                    routeGroup = "world",
                    reason = "alt_retry",
                    bboxPx = box1,
                    quadPx = quad1,
                ),
            ),
            listOf(
                OcrTextHypothesis(
                    text = "Ref: 7645 4104 8688 | RMXYM9898Y",
                    confidence = 0.79f,
                    source = "primary_latin",
                    pageNumber = 3,
                    routeGroup = "latin",
                    reason = "primary",
                ),
                OcrTextHypothesis(
                    text = "Ref: 7645 4104 8688 | RMXY9898Y",
                    confidence = 0.91f,
                    source = "alt_world",
                    pageNumber = 3,
                    routeGroup = "world",
                    reason = "alt_retry",
                ),
            ),
        )
        val detected = OcrMultiHypothesisPiiAnalyzer.collectAcrossHypotheses(hyps)
        val tokens = detected.map { it.token }.toSet()
        assertTrue("billing.901@kestrel-65.org" in tokens)
        assertTrue("RMXYM9898Y" in tokens)
        assertTrue("764541048688" in tokens)
        val emailHit = detected.first { it.token == "billing.901@kestrel-65.org" }
        assertEquals(2, emailHit.pageNumber)
        assertEquals("latin", emailHit.routeGroup)
        assertEquals("primary", emailHit.reason)
        assertEquals(box1, emailHit.bboxPx)
        assertEquals(quad1, emailHit.quadPx)
        assertEquals(listOf("primary_latin"), emailHit.hypothesisSources)

        val digitHit = detected.first { it.token == "764541048688" }
        assertEquals(3, digitHit.pageNumber)
        assertEquals(listOf("primary_latin", "alt_world"), digitHit.hypothesisSources)

        // Processing succeeded, yet coverage is PARTIAL (never falsely VERIFIED)
        val partial = OcrCoverageEvaluator.evaluate(
            profile = OcrProcessingProfile.PRIVACY,
            detectedLineCount = 4,
            meanConfidence = 0.65f,
            failedRegions = 0,
            unsupportedScriptsDetected = emptyList(),
        )
        assertTrue(partial.processingSucceeded)
        assertEquals(OcrCoverageStatus.PARTIAL, partial.status)
        assertFalse(partial.residualPiiGuaranteedAbsent)

        // Even VERIFIED coverage never claims zero remaining PII
        val ok = OcrCoverageEvaluator.evaluate(
            profile = OcrProcessingProfile.PRIVACY,
            detectedLineCount = 12,
            meanConfidence = 0.95f,
            failedRegions = 0,
            unsupportedScriptsDetected = emptyList(),
        )
        assertEquals(OcrCoverageStatus.VERIFIED, ok.status)
        assertFalse(ok.residualPiiGuaranteedAbsent)
        assertTrue(ok.coverageNote.contains("does not prove zero remaining sensitive information"))
    }

    @Test
    fun confidenceRoutingPolicySlicesPaddingPreservesIndicAndProtectsPii() {
        val charset = listOf("A", "B", "մ", "ক", "\u09CD", "ত", "\u200C")
        val ids = intArrayOf(1, 0, 2, 0, 0, 3, 0, 3)
        val confs = floatArrayOf(0.95f, 0.10f, 0.90f, 0.10f, 0.10f, 0.80f, 0.10f, 0.70f)
        val (slicedText, slicedConf) = OcrConfidenceRoutingPolicy.decodeCtcSliced(
            ids = ids,
            confidences = confs,
            charset = charset,
            scaledWidthPx = 16,
            stride = 4,
            routeGroup = "world",
        )
        assertEquals("AB", slicedText)
        assertEquals(0.925f, slicedConf, 1e-4f)

        // Indic NFC preserves virama and ZWNJ verbatim (never stripped by Latin cleanup)
        val indic = "ক\u09CD\u200Cত"
        assertEquals(indic, OcrConfidenceRoutingPolicy.normalizeUnicodeSafe(indic, "world"))
        // Predominantly Latin line folds Cyrillic lookalike, leaves pure Greek/Cyrillic intact
        assertEquals("TEST", OcrConfidenceRoutingPolicy.normalizeUnicodeSafe("TЕST", "latin"))
        assertEquals("привет", OcrConfidenceRoutingPolicy.normalizeUnicodeSafe("привет", "latin"))

        // Unsupported CJK/RTL shares from router fail closed even when decoded text looks ASCII
        val unsup = OcrConfidenceRoutingPolicy.detectUnsupportedScriptsFromRouter(floatArrayOf(0.55f, 0.35f, 0.05f, 0.05f))
        assertEquals(1, unsup.size)
        assertTrue(unsup[0].contains("CJK"))

        // Wide box producing short/digit-only output triggers world retry
        val retryDecision = OcrConfidenceRoutingPolicy.decideAlternateRetry(
            profile = OcrProcessingProfile.ACCURATE,
            primaryGroup = "latin",
            primaryText = "59",
            primaryConfidence = 0.96f,
            boxWidthPx = 420f,
            boxHeightPx = 40f,
            routerWorldShare = 0.01f,
        )
        assertTrue(retryDecision.shouldRetry)
        assertEquals("world", retryDecision.targetGroup)

        // PII guard blocks swap that mutates PAN while preserving BOTH hypotheses
        val primary = OcrTextHypothesis("Tax: XMGJQ6295C", 0.80f, "primary_latin", routeGroup = "latin")
        val corruptAlt = OcrTextHypothesis("कर XMGJQ629", 0.99f, "alt_world", routeGroup = "world")
        val blocked = OcrConfidenceRoutingPolicy.selectPreferredLine(primary, corruptAlt, OcrProcessingProfile.PRIVACY)
        assertFalse(blocked.swappedToAlternate)
        assertTrue(blocked.swapBlockedByPiiGuard)
        assertEquals(primary, blocked.chosen)
        assertEquals(2, blocked.allHypotheses.size)

        // Multi-script chimera hallucination (Georgian + Telugu + Kannada on Latin handwriting) must NOT swap
        val latinHandwriting = OcrTextHypothesis("St. roll = 101", 0.62f, "primary_latin", routeGroup = "latin")
        val chimeraAlt = OcrTextHypothesis("“უనమగ Si. 9cl(= 101)", 0.89f, "alt_world", routeGroup = "world")
        val chimeraBlocked = OcrConfidenceRoutingPolicy.selectPreferredLine(latinHandwriting, chimeraAlt, OcrProcessingProfile.ACCURATE)
        assertFalse(chimeraBlocked.swappedToAlternate)
        assertEquals(latinHandwriting, chimeraBlocked.chosen)
        assertTrue(OcrConfidenceRoutingPolicy.distinctWorldScriptBlocks(chimeraAlt.text) >= 2)

        // Single genuine Indic script swap remains allowed
        val singleIndicAlt = OcrTextHypothesis("বাংলা বাংলা", 0.91f, "alt_world", routeGroup = "world")
        val singleIndicAllowed = OcrConfidenceRoutingPolicy.selectPreferredLine(
            OcrTextHypothesis("bd", 0.55f, "primary_latin", routeGroup = "latin"),
            singleIndicAlt,
            OcrProcessingProfile.ACCURATE,
        )
        assertTrue(singleIndicAllowed.swappedToAlternate)
        assertEquals(1, OcrConfidenceRoutingPolicy.distinctWorldScriptBlocks(singleIndicAlt.text))

        // Coordinator sequential recommendation & scoped lease cleanup on exception
        assertTrue(OcrBackendCoordinator.shouldPreferSequential(availableRamMib = 1024L, strictMemoryTarget = false))
        val tmpDir = java.io.File(System.getProperty("java.io.tmpdir"), "vf_ocr_coord_test")
        tmpDir.mkdirs()
        try {
            var threw = false
            try {
                OcrBackendCoordinator.withSharedSession(tmpDir, sequentialStageRelease = true) { session ->
                    assertEquals(1, OcrBackendCoordinator.activeRefCountForTest())
                    // Re-entrant acquisition shares the same session instance (refCount == 2)
                    OcrBackendCoordinator.withSharedSession(tmpDir, sequentialStageRelease = true) { inner ->
                        assertTrue(session === inner)
                        assertEquals(2, OcrBackendCoordinator.activeRefCountForTest())
                    }
                    assertEquals(1, OcrBackendCoordinator.activeRefCountForTest())
                    throw IllegalStateException("boom")
                }
            } catch (_: IllegalStateException) {
                threw = true
            }
            assertTrue(threw)
            assertEquals(0, OcrBackendCoordinator.activeRefCountForTest())
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
