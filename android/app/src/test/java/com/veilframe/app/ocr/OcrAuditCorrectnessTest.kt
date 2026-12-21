package com.veilframe.app.ocr

import com.veilframe.app.ocr.packs.OcrPackId
import com.veilframe.app.ocr.packs.OcrPackOperationResult
import com.veilframe.app.ocr.packs.OcrPackRegistry
import com.veilframe.app.ocr.packs.OcrPackRepository
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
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
        val (groups, _, ambiguous) = OcrStrictScriptRouter.assignGroups(probs, widths, heights)
        assertEquals(OcrStrictScriptRouter.GROUP_LATIN, groups[0])
        assertEquals(OcrStrictScriptRouter.GROUP_CJK, groups[2])
        assertEquals(OcrStrictScriptRouter.GROUP_RTL, groups[3])
        assertFalse(ambiguous[0])
        assertTrue(ambiguous[4])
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
}
