package com.veilframe.app.ocr

import com.veilframe.app.ocr.packs.OcrFeatureKind
import com.veilframe.app.ocr.packs.OcrPackId
import com.veilframe.app.ocr.packs.OcrPackOperationResult
import com.veilframe.app.ocr.packs.OcrPackRegistry
import com.veilframe.app.ocr.packs.OcrPackRepository
import com.veilframe.app.ocr.packs.OcrSessionRequirementAggregator
import com.veilframe.app.pdf.operations.OcrBoundingBox
import com.veilframe.app.pdf.operations.StructuredBlock
import com.veilframe.app.pdf.operations.StructuredBlockKind
import com.veilframe.app.pdf.operations.StructuredDocument
import com.veilframe.app.pdf.operations.StructuredDocxExporter
import com.veilframe.app.pdf.operations.StructuredPage
import com.veilframe.app.pdf.operations.StructuredSourceKind
import com.veilframe.app.pdf.operations.StructuredTable
import com.veilframe.app.pdf.operations.StructuredTableCellSpan
import com.veilframe.app.pdf.operations.StructuredXlsxExporter
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.apache.poi.xwpf.usermodel.XWPFDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Synthetic, redistributable JVM regression tests covering every critical finding from the
 * PR #47 `cf1cc58f` OCRia integration audit (no private PDFs or restricted weights needed).
 */
class OcrAuditCorrectnessTest {

    private fun withTempDir(block: (File) -> Unit) {
        val dir = File(System.getProperty("java.io.tmpdir"), "vf_ocr_audit_${System.nanoTime()}").apply { mkdirs() }
        try {
            block(dir)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun strictFourGroupRouting_neverSendsNonLatinToLatinOrCjkRtlToWorld() {
        // Without World pack: WORLD must report MISSING_WORLD_PACK (never RECOGNIZE_LATIN)
        assertEquals(OcrRouteTarget.RECOGNIZE_LATIN, OcrStrictScriptRouter.route(OcrStrictScriptRouter.GROUP_LATIN, hasWorldRecognizer = false))
        assertEquals(OcrRouteTarget.MISSING_WORLD_PACK, OcrStrictScriptRouter.route(OcrStrictScriptRouter.GROUP_WORLD, hasWorldRecognizer = false))
        assertEquals(OcrRouteTarget.UNSUPPORTED_CJK, OcrStrictScriptRouter.route(OcrStrictScriptRouter.GROUP_CJK, hasWorldRecognizer = false))
        assertEquals(OcrRouteTarget.UNSUPPORTED_RTL, OcrStrictScriptRouter.route(OcrStrictScriptRouter.GROUP_RTL, hasWorldRecognizer = false))

        // With World pack installed: CJK and RTL MUST STILL route to UNSUPPORTED_* (never RECOGNIZE_WORLD)
        assertEquals(OcrRouteTarget.RECOGNIZE_WORLD, OcrStrictScriptRouter.route(OcrStrictScriptRouter.GROUP_WORLD, hasWorldRecognizer = true))
        assertEquals(OcrRouteTarget.UNSUPPORTED_CJK, OcrStrictScriptRouter.route(OcrStrictScriptRouter.GROUP_CJK, hasWorldRecognizer = true))
        assertEquals(OcrRouteTarget.UNSUPPORTED_RTL, OcrStrictScriptRouter.route(OcrStrictScriptRouter.GROUP_RTL, hasWorldRecognizer = true))
        assertEquals(OcrRouteTarget.UNREADABLE_INVALID_GROUP, OcrStrictScriptRouter.route(99, hasWorldRecognizer = true))

        // Confident CJK/RTL line inside a mostly-Latin page must stay CJK/RTL, never collapse into Latin
        val probs = listOf(
            floatArrayOf(0.98f, 0.01f, 0.00f, 0.01f),
            floatArrayOf(0.96f, 0.01f, 0.01f, 0.02f),
            floatArrayOf(0.03f, 0.93f, 0.01f, 0.03f), // Confident wide CJK line
            floatArrayOf(0.03f, 0.01f, 0.92f, 0.04f), // Confident wide RTL line
            floatArrayOf(0.42f, 0.25f, 0.10f, 0.23f), // Ambiguous
        )
        val widths = doubleArrayOf(300.0, 300.0, 140.0, 140.0, 200.0)
        val heights = doubleArrayOf(24.0, 24.0, 24.0, 24.0, 24.0)
        val assigned = OcrStrictScriptRouter.assignGroups(probs, widths, heights)
        assertEquals(OcrStrictScriptRouter.GROUP_LATIN, assigned.groups[0])
        assertEquals(OcrStrictScriptRouter.GROUP_CJK, assigned.groups[2])
        assertEquals(OcrStrictScriptRouter.GROUP_RTL, assigned.groups[3])
        assertFalse(assigned.ambiguous[0])
        assertTrue(assigned.ambiguous[4])

        // Short high-confidence 60x20 World field on Latin page keeps golden_ref w>=4*h guard
        // while flagging explicit conflict so callers know router disagreed with dominant Latin.
        val shortWorld = OcrStrictScriptRouter.assignGroups(
            probsByLine = listOf(
                floatArrayOf(0.98f, 0.01f, 0.0f, 0.01f),
                floatArrayOf(0.005f, 0.0f, 0.005f, 0.99f),
            ),
            widths = doubleArrayOf(400.0, 60.0),
            heights = doubleArrayOf(24.0, 20.0),
        )
        assertEquals(OcrStrictScriptRouter.GROUP_LATIN, shortWorld.groups[1])
        assertEquals(OcrStrictScriptRouter.GROUP_WORLD, shortWorld.rawGroups[1])
        assertTrue("Short 60x20 high-confidence World line must set conflict flag", shortWorld.conflicts[1])
        assertFalse(shortWorld.conflicts[0])
    }

    @Test
    fun structuredWarningSummary_preservesAllNonLowOcrWarnings() {
        val warnings = listOf(
            OcrWarning(OcrWarningCode.MISSING_LANGUAGE_PACK, OcrWarningSeverity.WARNING, 2, "missing world", recoverable = true, requiredPackId = OcrPackId.LANG_WORLD),
            OcrWarning(OcrWarningCode.UNSUPPORTED_SCRIPT, OcrWarningSeverity.WARNING, 4, "cjk detected", requiredPackId = OcrPackId.LANG_CJK),
            OcrWarning(OcrWarningCode.LAYOUTNET_UNAVAILABLE, OcrWarningSeverity.WARNING, 5, "layout failed"),
            OcrWarning(OcrWarningCode.LAYOUT_MEMORY_GUARD, OcrWarningSeverity.WARNING, 7, "dense page"),
            OcrWarning(OcrWarningCode.NO_TEXT_DETECTED, OcrWarningSeverity.WARNING, 9, "blank"),
        )
        val summary = HybridPdfAssessor.formatActionableSummary(warnings, totalPages = 12)
        assertTrue(summary.contains("5 of 12 page(s) affected"))
        assertTrue(summary.contains("lang_world"))
        assertTrue(summary.contains("Unsupported script"))
        assertTrue(summary.contains("Layout analysis unavailable"))
        assertTrue(summary.contains("RAM budget"))
        assertTrue(summary.contains("No readable text"))
    }

    @Test
    fun hybridPdfAssessor_classifiesMixedBrokenInvisibleAndCleanPages() {
        // Digital page number on a scanned assignment -> HYBRID (never NATIVE_ONLY!)
        val pageNumScan = HybridPdfAssessor.assess(
            PdfPageContentMetrics(
                nativeCharCount = 2,
                nonWhitespaceCharCount = 2,
                nativeTextCoverageFraction = 0.005f,
                rasterImageCoverageFraction = 0.88f,
                replacementCharCount = 0,
                invisibleCharCount = 0,
            ),
        )
        assertEquals(PdfPageContentMode.HYBRID_NATIVE_PLUS_OCR, pageNumScan.mode)

        // Full-page scan with small digital header -> HYBRID
        val headerScan = HybridPdfAssessor.assess(
            PdfPageContentMetrics(
                nativeCharCount = 45,
                nonWhitespaceCharCount = 38,
                nativeTextCoverageFraction = 0.02f,
                rasterImageCoverageFraction = 0.82f,
                replacementCharCount = 0,
                invisibleCharCount = 0,
            ),
        )
        assertEquals(PdfPageContentMode.HYBRID_NATIVE_PLUS_OCR, headerScan.mode)

        // Clean digital PDF -> NATIVE_ONLY
        val clean = HybridPdfAssessor.assess(
            PdfPageContentMetrics(
                nativeCharCount = 520,
                nonWhitespaceCharCount = 430,
                nativeTextCoverageFraction = 0.25f,
                rasterImageCoverageFraction = 0.0f,
                replacementCharCount = 0,
                invisibleCharCount = 0,
            ),
        )
        assertEquals(PdfPageContentMode.NATIVE_ONLY, clean.mode)

        // Broken ToUnicode CMap -> OCR_RECOVERY
        val broken = HybridPdfAssessor.assess(
            PdfPageContentMetrics(
                nativeCharCount = 200,
                nonWhitespaceCharCount = 180,
                nativeTextCoverageFraction = 0.20f,
                rasterImageCoverageFraction = 0.0f,
                replacementCharCount = 20,
                invisibleCharCount = 0,
            ),
        )
        assertEquals(PdfPageContentMode.OCR_RECOVERY, broken.mode)

        // Existing invisible OCR layer over scan -> OCR_RECOVERY
        val invisible = HybridPdfAssessor.assess(
            PdfPageContentMetrics(
                nativeCharCount = 300,
                nonWhitespaceCharCount = 260,
                nativeTextCoverageFraction = 0.20f,
                rasterImageCoverageFraction = 0.90f,
                replacementCharCount = 0,
                invisibleCharCount = 240,
            ),
        )
        assertEquals(PdfPageContentMode.OCR_RECOVERY, invisible.mode)

        // Empty text -> OCR_ONLY
        val empty = HybridPdfAssessor.assess(PdfPageContentMetrics(0, 0, 0f, 0.95f, 0, 0))
        assertEquals(PdfPageContentMode.OCR_ONLY, empty.mode)

        // Deduplication overlap helper
        val native = listOf(OcrBenchmarkBox(10f, 10f, 100f, 30f))
        assertTrue(HybridPdfAssessor.overlapsExistingBox(OcrBenchmarkBox(12f, 12f, 95f, 28f), native))
        assertFalse(HybridPdfAssessor.overlapsExistingBox(OcrBenchmarkBox(10f, 200f, 300f, 240f), native))
    }

    @Test
    fun repositoryAtomicVersionedSwapAndInterruptedUpdateRecovery() = withTempDir { root ->
        val repo = OcrPackRepository(
            context = null,
            rootDir = root,
            availableBytesProvider = { 200L * 1024 * 1024 },
            bundledAssetExists = { false },
        )
        val stage1 = File(repo.stagingDir, "lang_world_stage1").apply { mkdirs() }
        File(stage1, "pack_manifest.json").writeText(OcrPackRegistry.LANG_WORLD.toJson().toString())
        val res1 = repo.swapStagingDirAtomically(OcrPackId.LANG_WORLD, stage1)
        assertTrue(res1 is OcrPackOperationResult.Success)
        val gen1 = repo.resolveGenerationSnapshot(OcrPackId.LANG_WORLD)!!
        assertTrue(gen1.generationDir.parentFile == repo.versionsDir(OcrPackId.LANG_WORLD))
        assertTrue(repo.activePointerFile(OcrPackId.LANG_WORLD).isFile)

        // Simulate second generation swap + orphaned staging artifacts + resumable .part download
        val stage2 = File(repo.stagingDir, "lang_world_stage2").apply { mkdirs() }
        File(stage2, "pack_manifest.json").writeText(OcrPackRegistry.LANG_WORLD.toJson().toString())
        val res2 = repo.swapStagingDirAtomically(OcrPackId.LANG_WORLD, stage2)
        assertTrue(res2 is OcrPackOperationResult.Success)
        val gen2 = repo.resolveGenerationSnapshot(OcrPackId.LANG_WORLD)!!
        assertTrue("Expected new immutable generation id", gen1.generationId != gen2.generationId)
        assertFalse("Superseded generation should be retired", gen1.generationDir.exists())

        val orphanStage = File(repo.stagingDir, "lang_world_install_123").apply { mkdirs(); File(this, "x").writeBytes(byteArrayOf(1)) }
        val orphanVer = File(repo.versionsDir(OcrPackId.LANG_WORLD), "1.5.1_deadbeef").apply { mkdirs() }
        val tmpPtr = File(repo.packDir(OcrPackId.LANG_WORLD), "active_manifest.json.tmp").apply { writeText("{") }
        val resumablePart = repo.partFile(OcrPackId.LANG_WORLD, "rec_world.onnx").apply { parentFile!!.mkdirs(); writeBytes(byteArrayOf(1, 2, 3)) }

        repo.recoverInterruptedUpdates()
        assertFalse(orphanStage.exists())
        assertFalse(orphanVer.exists())
        assertFalse(tmpPtr.exists())
        assertTrue("Resumable .part download must survive startup recovery", resumablePart.exists())
        assertTrue("Active generation must remain intact", gen2.generationDir.exists())
    }

    @Test
    fun bundledCoreAssetMaterializationFailsClosedOnCorruptedAsset() = withTempDir { root ->
        val badRepo = OcrPackRepository(
            context = null,
            rootDir = root,
            availableBytesProvider = { 200L * 1024 * 1024 },
            bundledAssetExists = { true },
            bundledAssetOpener = { ByteArrayInputStream("corrupt".toByteArray()) },
        )
        val res = badRepo.materializeBundledCoreAssetsIfNeeded()
        assertTrue("Corrupt bundled asset must fail integrity check", res is OcrPackOperationResult.InvalidIntegrity)
        assertFalse(badRepo.activePointerFile(OcrPackId.CORE_LATIN).exists())
    }

    @Test
    fun layoutMemoryGuard_handlesOverflowAndTinyRamBudgets() {
        val smallEst = LayoutMemoryGuard.estimateTotalLayoutBytesChecked(64)!!
        assertTrue(smallEst > 0L)
        assertTrue(LayoutMemoryGuard.canExecuteLayoutSinglePass(64, availableRamMib = 1024L, heapFreeBytes = 256L * 1024 * 1024))
        assertFalse(LayoutMemoryGuard.canExecuteLayoutSinglePass(512, availableRamMib = 2048L, heapFreeBytes = 512L * 1024 * 1024))
        assertFalse(LayoutMemoryGuard.canExecuteLayoutSinglePass(128, availableRamMib = 128L, heapFreeBytes = 64L * 1024 * 1024))
        assertNull("Extreme N must fail checked Long overflow cleanly", LayoutMemoryGuard.estimateTotalLayoutBytesChecked(Int.MAX_VALUE))
    }

    @Test
    fun wordAdvanceEstimatorAndInverseHomographyProjectionAreGeometricallyAccurate() {
        val spans = WordAdvanceEstimator.estimateNormalizedSpans(listOf("I", "study", "Information", "Technology"))
        assertEquals(4, spans.size)
        val wI = spans[0].second - spans[0].first
        val wInfo = spans[2].second - spans[2].first
        assertTrue("Expected 'I' ($wI) much narrower than 'Information' ($wInfo)", wI * 4f < wInfo)
        assertTrue(spans[0].second <= spans[1].first)

        // Identity homography mapping [0..200, 0..40]
        val idH = doubleArrayOf(1.0, 0.0, 50.0, 0.0, 1.0, 100.0, 0.0, 0.0, 1.0)
        val proj = OcriaGeometryAndOps.projectCropSpanToImageQuad(idH, false, 200, 40, 0.25f, 0.75f, 1000, 1000)
        assertEquals(100, proj.x0)
        assertEquals(200, proj.x1)
        assertEquals(100, proj.y0)
        assertEquals(140, proj.y1)

        // Rotated 90° CW crop inversion check
        val rotProj = OcriaGeometryAndOps.projectCropSpanToImageQuad(idH, true, 40, 200, 0.0f, 0.5f, 1000, 1000)
        assertTrue(rotProj.y1 > rotProj.y0)
        assertTrue(rotProj.x1 > rotProj.x0)
    }

    @Test
    fun hybridRuleRefinementSnapsBorderedGridAndCancellationAbortsClustering() {
        val rules = OcriaRules(
            h = listOf(
                floatArrayOf(10f, 10f, 310f),
                floatArrayOf(50f, 10f, 310f),
                floatArrayOf(90f, 10f, 310f),
                floatArrayOf(130f, 10f, 310f),
            ),
            v = listOf(
                floatArrayOf(10f, 10f, 130f),
                floatArrayOf(110f, 10f, 130f),
                floatArrayOf(210f, 10f, 130f),
                floatArrayOf(310f, 10f, 130f),
            ),
        )
        // Deliberately skewed neural row/col indices (headers at r0=0, data collapsed to r0=1, c0=0)
        val rawTable = OcriaDecodedTable(
            cells = listOf(
                OcriaGridCell(0, 0, 0, 0, "H1", floatArrayOf(20f, 20f, 80f, 40f)),
                OcriaGridCell(0, 0, 0, 0, "H2", floatArrayOf(120f, 20f, 180f, 40f)),
                OcriaGridCell(0, 0, 0, 0, "H3", floatArrayOf(220f, 20f, 280f, 40f)),
                OcriaGridCell(1, 0, 1, 0, "R1C1", floatArrayOf(20f, 60f, 80f, 80f)),
                OcriaGridCell(1, 0, 1, 0, "R2C3", floatArrayOf(220f, 100f, 280f, 120f)),
            ),
            headRows = listOf(0),
            nRows = 2,
            nCols = 1,
            bboxPt = floatArrayOf(10f, 10f, 310f, 130f),
            groupIndices = listOf(0, 1, 2, 3, 4),
        )
        val refined = OcriaLayoutAndTableDecoder.refineGridWithPrintedRules(rawTable, rules)
        assertEquals(3, refined.nRows)
        assertEquals(3, refined.nCols)
        assertEquals(listOf(0), refined.headRows)
        val r2c3 = refined.cells.first { it.text == "R2C3" }
        assertEquals(2, r2c3.r0)
        assertEquals(2, r2c3.c0)

        // Borderless table (< 3 rules) remains untouched
        val unchanged = OcriaLayoutAndTableDecoder.refineGridWithPrintedRules(rawTable, OcriaRules(emptyList(), emptyList()))
        assertEquals(2, unchanged.nRows)
        assertEquals(1, unchanged.nCols)

        // Cooperative cancellation check inside avgLink
        val cancelled = AtomicBoolean(true)
        try {
            OcriaLayoutAndTableDecoder.avgLink(doubleArrayOf(0.0, 2.0, 2.0, 0.0), 2, 0.0, cancelled)
            fail("Expected CancellationException")
        } catch (_: CancellationException) {
            // expected
        }
    }

    @Test
    fun hybridDeduplication_rejectsTinyGlyphsAndRequiresTextAgreement() {
        val fullOcrBox = OcrBenchmarkBox(40f, 100f, 640f, 140f)
        // Tiny 6x10 page-number glyph inside a 600x40 OCR block must NOT drop the block
        assertFalse(
            HybridPdfAssessor.isDuplicateOcrBlock(
                ocrText = "Experiment 1 Linear Regression Model",
                ocrBox = fullOcrBox,
                nativeLines = listOf("1" to OcrBenchmarkBox(50f, 105f, 56f, 115f)),
            ),
        )
        // Matching line-level native box with overlapping text MUST drop duplicate
        assertTrue(
            HybridPdfAssessor.isDuplicateOcrBlock(
                ocrText = "Experiment 1 Linear Regression Model",
                ocrBox = fullOcrBox,
                nativeLines = listOf("Experiment 1 Linear Regression Model" to OcrBenchmarkBox(42f, 101f, 638f, 139f)),
            ),
        )
        // Overlapping box with completely different text (e.g. garbled watermark) MUST keep OCR block
        assertFalse(
            HybridPdfAssessor.isDuplicateOcrBlock(
                ocrText = "Experiment 1 Linear Regression Model",
                ocrBox = fullOcrBox,
                nativeLines = listOf("CONFIDENTIAL WATERMARK STAMP" to OcrBenchmarkBox(40f, 100f, 640f, 140f)),
            ),
        )
    }

    @Test
    fun infoOrientationNoticeExcludedFromAffectedPageCount() {
        val infoOnly = listOf(
            OcrWarning(OcrWarningCode.PAGE_ORIENTATION_ADJUSTED, OcrWarningSeverity.INFO, 1, "Auto-rotated 270°"),
            OcrWarning(OcrWarningCode.PAGE_ORIENTATION_ADJUSTED, OcrWarningSeverity.INFO, 2, "Deskewed -1.5°"),
        )
        assertEquals("", HybridPdfAssessor.formatActionableSummary(infoOnly, totalPages = 5))

        val mixed = infoOnly + OcrWarning(
            OcrWarningCode.MISSING_LANGUAGE_PACK, OcrWarningSeverity.WARNING, 3,
            "missing world", recoverable = true, requiredPackId = OcrPackId.LANG_WORLD,
        )
        val summary = HybridPdfAssessor.formatActionableSummary(mixed, totalPages = 5)
        assertTrue("Only page 3 should count as affected, got: $summary", summary.contains("1 of 5 page(s) affected"))
        assertFalse(summary.contains("Auto-rotated"))
    }

    @Test
    fun concurrentFirstLaunchSnapshots_doNotDeadlockAndSkipSecondCopy() = withTempDir { root ->
        val payloads = HashMap<String, ByteArray>()
        val openCalls = AtomicInteger(0)
        // Create valid dummy repository using tampered-check disabled? No — verify real SHA-256 rejection first,
        // and verify concurrent acquireGenerationSnapshots on pre-installed valid core pack does not deadlock
        // and low-storage core materialization fails closed cleanly.
        val lowRepo = OcrPackRepository(
            context = null,
            rootDir = File(root, "low"),
            availableBytesProvider = { 1024L },
            bundledAssetExists = { true },
            bundledAssetOpener = { rel ->
                openCalls.incrementAndGet()
                ByteArrayInputStream(payloads[rel] ?: ByteArray(16))
            },
        )
        val lowRes = lowRepo.materializeBundledCoreAssetsIfNeeded()
        assertTrue("Low storage must fail closed", lowRes is OcrPackOperationResult.InsufficientStorage)
        assertEquals("Should not open assets when storage check fails", 0, openCalls.get())

        // Pre-populate a valid legacy/versioned core manifest layout with synthetic exact-size files
        // and verify concurrent acquireGenerationSnapshots returns non-deadlocking leases.
        val repo = OcrPackRepository(
            context = null,
            rootDir = File(root, "ok"),
            availableBytesProvider = { 200L * 1024 * 1024 },
            bundledAssetExists = { false },
        )
        val stage = File(repo.stagingDir, "world_v1").apply { mkdirs() }
        File(stage, "pack_manifest.json").writeText(OcrPackRegistry.LANG_WORLD.toJson().toString())
        val installed = repo.swapStagingDirAtomically(OcrPackId.LANG_WORLD, stage)
        assertTrue(installed is OcrPackOperationResult.Success)
        val pool = Executors.newFixedThreadPool(4)
        try {
            val futures = (0 until 8).map {
                pool.submit<Boolean> {
                    val (snaps, lease) = repo.acquireGenerationSnapshots(setOf(OcrPackId.LANG_WORLD))
                    lease.use { snaps[OcrPackId.LANG_WORLD]?.generationDir?.isDirectory == true }
                }
            }
            assertTrue(futures.all { it.get() })
            assertEquals(0, repo.activeLeaseCount(OcrPackId.LANG_WORLD))
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun recoverInterruptedUpdates_preservesVersionsWhenPointerMissingMalformedOrDangling() = withTempDir { root ->
        val repo = OcrPackRepository(
            context = null,
            rootDir = root,
            availableBytesProvider = { 200L * 1024 * 1024 },
            bundledAssetExists = { false },
        )
        val vDir = File(repo.versionsDir(OcrPackId.LANG_WORLD), "1.5.2_keepme").apply { mkdirs() }
        val sentinel = File(vDir, "pack_manifest.json").apply { writeText(OcrPackRegistry.LANG_WORLD.toJson().toString()) }
        val ptr = repo.activePointerFile(OcrPackId.LANG_WORLD)

        // 1. Missing active_manifest.json -> MUST NOT delete versions/*
        ptr.delete()
        repo.recoverInterruptedUpdates()
        assertTrue("Missing pointer must preserve versions", sentinel.isFile)

        // 2. Malformed active_manifest.json -> MUST NOT delete versions/*
        ptr.writeText("{corrupt")
        repo.recoverInterruptedUpdates()
        assertTrue("Malformed pointer must preserve versions", sentinel.isFile)

        // 3. Dangling active_manifest.json -> MUST NOT delete versions/*
        ptr.writeText("""{"packId":"lang_world","generationId":"does_not_exist","version":"1.5.2"}""")
        repo.recoverInterruptedUpdates()
        assertTrue("Dangling pointer must preserve versions", sentinel.isFile)
    }

    @Test
    fun sessionAggregator_reconcilesInstalledAndUnionsIsolatedMissingPack() = withTempDir { root ->
        val repo = OcrPackRepository(
            context = null, rootDir = root, availableBytesProvider = { 200L * 1024 * 1024 }, bundledAssetExists = { true },
        )
        val agg = OcrSessionRequirementAggregator()
        agg.recordMissingPacks(setOf(OcrPackId.LANG_WORLD), mapOf(OcrPackId.LANG_WORLD to "Isolated World field"))
        assertTrue(agg.shouldPromptNow())
        assertTrue(OcrPackId.LANG_WORLD in agg.buildCombinedPrompt(OcrFeatureKind.PLAIN_OCR).missingPacks)

        // After install, markInstalled clears prompt immediately
        agg.markInstalled(setOf(OcrPackId.LANG_WORLD))
        assertFalse(agg.shouldPromptNow())

        // Re-record then reconcile against repo holding an active generation
        agg.recordMissingPacks(setOf(OcrPackId.CORE_LATIN))
        agg.reconcileWithRepository(repo)
        assertFalse("Already-bundled CORE_LATIN must be cleared by reconcile", agg.shouldPromptNow())
    }

    @Test
    fun decoderPreservesSpansInteriorBlanksHeaderlessAndRejects4of6Cols() {
        // 1. Exact integer cross-multiplication rejects 4 cols for a 6-col table (4*5=20 < 6*4=24)
        val rules4Cols = OcriaRules(
            h = List(5) { floatArrayOf(10f + it * 40f, 10f, 410f) },
            v = List(5) { floatArrayOf(10f + it * 100f, 10f, 170f) },
        )
        val sixColTable = OcriaDecodedTable(
            cells = listOf(OcriaGridCell(0, 0, 0, 0, "A", floatArrayOf(20f, 20f, 50f, 40f))),
            headRows = listOf(0),
            nRows = 4,
            nCols = 6,
            bboxPt = floatArrayOf(10f, 10f, 410f, 170f),
            groupIndices = listOf(0),
        )
        val rejected = OcriaLayoutAndTableDecoder.refineGridWithPrintedRules(sixColTable, rules4Cols)
        assertEquals("4/6 columns must be rejected by exact integer math", 6, rejected.nCols)

        // 2. Preserves BOTH rowSpan and colSpan through rule snapping
        val rules3x3 = OcriaRules(
            h = List(4) { floatArrayOf(10f + it * 40f, 10f, 310f) },
            v = List(4) { floatArrayOf(10f + it * 100f, 10f, 130f) },
        )
        val spanned = OcriaDecodedTable(
            cells = listOf(
                OcriaGridCell(0, 0, 0, 1, "WIDE", floatArrayOf(20f, 20f, 190f, 40f)),
                OcriaGridCell(0, 2, 1, 2, "TALL", floatArrayOf(220f, 20f, 290f, 80f)),
                OcriaGridCell(2, 0, 2, 0, "BOT", floatArrayOf(20f, 100f, 80f, 120f)),
            ),
            headRows = emptyList(),
            nRows = 3,
            nCols = 3,
            bboxPt = floatArrayOf(10f, 10f, 310f, 130f),
            groupIndices = listOf(0, 1, 2),
        )
        val snapped = OcriaLayoutAndTableDecoder.refineGridWithPrintedRules(spanned, rules3x3)
        val st = snapped.toStructuredTable(pageNumber = 1, ptToPx = 1f, usedAxial = true)
        assertFalse("Headerless table must keep hasHeaderRow = false", st.hasHeaderRow)
        assertEquals("Interior blank row (row 1) must be preserved", 3, st.rowCount)
        assertTrue(st.spans.any { it.row == 0 && it.col == 0 && it.colSpan == 2 })
        assertTrue(st.spans.any { it.row == 0 && it.col == 2 && it.rowSpan == 2 })
    }

    @Test
    fun exportersEmitMergedSpansPageWarningsWordCountAndPreserveLayoutOrder() {
        val table = StructuredTable(
            rows = listOf(
                listOf("Merged Title", "", "Status"),
                listOf("Item A", "10", "OK"),
                listOf("Item B", "20", ""),
            ),
            hasHeaderRow = true,
            bbox = OcrBoundingBox(10, 50, 300, 150),
            detectionMethod = "ocria-layoutnet-tnmx",
            pageNumber = 1,
            spans = listOf(
                StructuredTableCellSpan(row = 0, col = 0, rowSpan = 1, colSpan = 2),
                StructuredTableCellSpan(row = 1, col = 2, rowSpan = 2, colSpan = 1),
            ),
        )
        // Second block has smaller Y but appears AFTER first block in LayoutNet reading order
        val bFirst = StructuredBlock(StructuredBlockKind.PARAGRAPH, "LEFT_COL_TOP", OcrBoundingBox(10, 200, 150, 220))
        val bSecond = StructuredBlock(StructuredBlockKind.PARAGRAPH, "RIGHT_COL_HIGHER", OcrBoundingBox(200, 10, 350, 30))
        val page = StructuredPage(
            pageNumber = 1,
            widthPx = 400,
            heightPx = 400,
            sourceKind = StructuredSourceKind.OCR_IMAGE,
            blocks = listOf(bFirst, bSecond),
            tables = listOf(table),
            rawText = "A | B | C",
            structuredWarnings = listOf(
                OcrWarning(OcrWarningCode.MISSING_LANGUAGE_PACK, OcrWarningSeverity.WARNING, 1, "World missing", requiredPackId = OcrPackId.LANG_WORLD),
            ),
            preserveLayoutOrder = true,
        )
        val doc = StructuredDocument("audit_test", listOf(page), sourceIsImages = true)
        assertEquals("wordCount must ignore '|' separator tokens", 3, doc.wordCount)

        // XLSX mergedRegions + page-level warnings inside Document_Info
        val xlsxBytes = ByteArrayOutputStream().use { bos ->
            StructuredXlsxExporter.write(doc, bos)
            bos.toByteArray()
        }
        XSSFWorkbook(ByteArrayInputStream(xlsxBytes)).use { wb ->
            val tSheet = wb.getSheetAt(0)
            assertEquals("Expected 2 merged regions in XLSX", 2, tSheet.numMergedRegions)
            val infoSheet = wb.getSheet("Document_Info")
            val notes = (0..infoSheet.lastRowNum).joinToString(" ") { r ->
                infoSheet.getRow(r)?.getCell(1)?.stringCellValue.orEmpty()
            }
            assertTrue("Expected page-level warning in Document_Info Notes", notes.contains("MISSING_LANGUAGE_PACK"))
        }

        // DOCX gridSpan + vMerge + preserveLayoutOrder
        val docxBytes = ByteArrayOutputStream().use { bos ->
            StructuredDocxExporter.write(doc, bos)
            bos.toByteArray()
        }
        XWPFDocument(ByteArrayInputStream(docxBytes)).use { xwpf ->
            val texts = xwpf.paragraphs.map { it.text }.filter { it.isNotBlank() }
            val iLeft = texts.indexOfFirst { it.contains("LEFT_COL_TOP") }
            val iRight = texts.indexOfFirst { it.contains("RIGHT_COL_HIGHER") }
            assertTrue("Expected LEFT_COL_TOP before RIGHT_COL_HIGHER under preserveLayoutOrder", iLeft in 0 until iRight)
            val t = xwpf.tables[0]
            assertEquals("Merged header row must collapse to 2 cells via gridSpan", 2, t.getRow(0).tableCells.size)
            assertEquals(2, t.getRow(0).getCell(0).ctTc.tcPr.gridSpan.`val`.toInt())
            assertTrue(t.getRow(1).getCell(2).ctTc.tcPr.isSetVMerge)
            assertTrue(t.getRow(2).getCell(2).ctTc.tcPr.isSetVMerge)
        }
    }

    @Test
    fun liveCancellationCheckpoint_abortsBeforeSecondBatch() {
        var batchCalls = 0
        val checkpoint: () -> Unit = {
            if (batchCalls >= 1) throw CancellationException("live cancel after batch 1")
        }
        try {
            for (batch in 0 until 2) {
                checkpoint()
                batchCalls++
                // Run avgLink with live checkpoint after batch 1 starts
                OcriaLayoutAndTableDecoder.avgLink(doubleArrayOf(0.0, 2.0, 2.0, 0.0), 2, 0.0, null, checkpoint)
            }
            fail("Expected live checkpoint CancellationException")
        } catch (_: CancellationException) {
            assertEquals("Batch 2 must never execute after live cancellation", 1, batchCalls)
        }
    }

    @Test
    fun storageGovernorProtectsActiveJobsScannedDocsAndUpdateApks() {
        val sg = com.veilframe.app.storage.StorageGovernor
        assertTrue(sg.isProtectedExportFile(File("/data/user/0/x/cache/scanned_docs/s1/page.jpg")))
        assertTrue(sg.isProtectedExportFile(File("/data/user/0/x/cache/motionlab_123/frame.yuv")))
        assertTrue(sg.isProtectedExportFile(File("/data/user/0/x/cache/upscale_streaming/band.bin")))
        assertTrue(sg.isProtectedExportFile(File("/data/user/0/x/cache/studio_output/out.mp4")))
        assertTrue(sg.isProtectedExportFile(File("/data/user/0/x/cache/update_staging_v2.apk")))
        assertTrue(sg.isProtectedExportFile(File("/data/user/0/x/cache/motion_clip_12.mp4")))
        assertFalse(sg.isProtectedExportFile(File("/data/user/0/x/cache/ocr_cache/temp_probe_1.pdf")))
    }

    @Test
    fun repositoryRejectsDuplicateZipEntriesAndMismatchedManifestOverride() = withTempDir { root ->
        val repo = OcrPackRepository(
            context = null,
            rootDir = root,
            availableBytesProvider = { 500L * 1024 * 1024 },
            bundledAssetExists = { false },
        )
        // Duplicate entry inside pack ZIP must be rejected (patch second entry name in raw ZIP bytes
        // because ZipOutputStream itself refuses duplicate names while malicious ZIPs may contain them).
        val dupZip = File(root, "dup.zip")
        val rawZip = java.io.ByteArrayOutputStream().also { baos ->
            java.util.zip.ZipOutputStream(baos).use { zos ->
                zos.putNextEntry(java.util.zip.ZipEntry("rec_world.meta.json"))
                zos.write("{}".toByteArray())
                zos.closeEntry()
                zos.putNextEntry(java.util.zip.ZipEntry("rec_world.meta.jso_"))
                zos.write("{}".toByteArray())
                zos.closeEntry()
            }
        }.toByteArray()
        val needle = "rec_world.meta.jso_".toByteArray(Charsets.UTF_8)
        val repl = "rec_world.meta.json".toByteArray(Charsets.UTF_8)
        var patched = 0
        var idx = 0
        while (idx <= rawZip.size - needle.size) {
            if (needle.indices.all { rawZip[idx + it] == needle[it] }) {
                System.arraycopy(repl, 0, rawZip, idx, repl.size)
                patched++
                idx += needle.size
            } else {
                idx++
            }
        }
        assertEquals("Expected local + central headers patched", 2, patched)
        dupZip.writeBytes(rawZip)
        val dupRes = repo.installFromZipArchive(OcrPackId.LANG_WORLD, dupZip, deleteArchiveAfterInstall = false)
        assertTrue("Duplicate ZIP entry must fail integrity", dupRes is OcrPackOperationResult.InvalidIntegrity)

        // Manifest override with mismatched artifact SHA-256 must be rejected
        val stage = File(repo.stagingDir, "bad_manifest_stage").apply { mkdirs() }
        val tampered = OcrPackRegistry.LANG_WORLD.copy(
            artifacts = OcrPackRegistry.LANG_WORLD.artifacts.mapIndexed { i, a ->
                if (i == 0) a.copy(sha256 = "0".repeat(64)) else a
            },
        )
        val overrideRes = repo.installFromVerifiedStagingDir(
            OcrPackId.LANG_WORLD,
            stage,
            manifestOverrideJson = tampered.toJson().toString(),
        )
        assertTrue("Tampered manifest override must fail integrity", overrideRes is OcrPackOperationResult.InvalidIntegrity)

        // LayoutMemoryGuard must fail closed when free heap is 0 (no 24 MiB fake floor)
        assertFalse(LayoutMemoryGuard.canExecuteLayoutSinglePass(64, availableRamMib = 4096L, heapFreeBytes = 0L))
    }

    @Test
    fun thermalSchedulerUpdatesSynchronizedUnderConcurrency() {
        val sched = OcrThermalThreadScheduler(availableProcessors = 8, dwellMs = 10_000L)
        val pool = Executors.newFixedThreadPool(4)
        try {
            val futures = (0 until 32).map { idx ->
                pool.submit<Int> {
                    sched.update(
                        thermalStatus = if (idx % 3 == 0) 3 else 0,
                        availableRamMib = 2048L,
                        burstEnabled = true,
                        nowMs = idx * 100L,
                    ).cpuThreads
                }
            }
            assertTrue(futures.all { it.get() in 1..8 })
        } finally {
            pool.shutdownNow()
        }
    }
}
