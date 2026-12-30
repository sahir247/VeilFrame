package com.veilframe.app.ocr

import android.graphics.RectF
import com.veilframe.app.ocr.packs.OcrFeatureKind
import com.veilframe.app.ocr.packs.OcrManifestValidationResult
import com.veilframe.app.ocr.packs.OcrPackArtifact
import com.veilframe.app.ocr.packs.OcrPackId
import com.veilframe.app.ocr.packs.OcrPackManifestValidator
import com.veilframe.app.ocr.packs.OcrPackOperationResult
import com.veilframe.app.ocr.packs.OcrPackRegistry
import com.veilframe.app.ocr.packs.OcrPackRepository
import com.veilframe.app.ocr.packs.OcrPackRequirementDetector
import com.veilframe.app.ocr.packs.OcrPackState
import com.veilframe.app.ocr.packs.OcrPendingOperation
import com.veilframe.app.ocr.packs.OcrRouterLineObservation
import com.veilframe.app.ocr.packs.OcrSessionRequirementAggregator
import com.veilframe.app.ocr.packs.OpenCvDocumentStructureDetector
import com.veilframe.app.ocr.packs.StructureBox
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Comprehensive JVM regression tests for the modular OCRia-nano-1.5.2 pack system,
 * requirement detection, structure heuristics, download security, archive safety,
 * active-lease protection, pending-operation recovery, and partial privacy safeguards.
 */
class OcrModularPacksTest {

    private fun withTempDir(block: (File) -> Unit) {
        val dir =
            File(System.getProperty("java.io.tmpdir"), "vf_ocr_packs_test_${System.nanoTime()}").apply { mkdirs() }
        try {
            block(dir)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun registryMatchesLocked28_938_689BytesAndOptionalCjkRtlPacksAreValidated() {
        assertEquals(6_914_110L, OcrPackRegistry.CORE_LATIN.exactBytesTotal)
        assertEquals(11_041_804L, OcrPackRegistry.LANG_WORLD.exactBytesTotal)
        assertEquals(10_982_775L, OcrPackRegistry.DOC_INTELLIGENCE.exactBytesTotal)
        assertEquals(28_938_689L, OcrPackRegistry.ACTIVE_COMBINED_BYTES)
        assertEquals(OcrPackRegistry.LOCKED_COMBINED_BYTES, OcrPackRegistry.ACTIVE_COMBINED_BYTES)

        assertEquals(5_577_273L, OcrPackRegistry.LANG_CJK.exactBytesTotal)
        assertEquals(4_711_754L, OcrPackRegistry.LANG_RTL.exactBytesTotal)
        for (optionalPack in listOf(OcrPackRegistry.LANG_CJK, OcrPackRegistry.LANG_RTL)) {
            assertFalse(optionalPack.isFuturePack)
            assertTrue(optionalPack.validatedForProduction)
            assertTrue(optionalPack.supportedScripts.isNotEmpty())
            assertFalse(optionalPack.isBundledByDefault)
            assertTrue(optionalPack.isOptional)
            assertTrue(optionalPack.licenseDistributionCleared)
        }
        assertTrue(OcrPackRegistry.ACTIVE_PACKS.all { it.licenseDistributionCleared })
        assertTrue(OcrPackRegistry.ALL_PACKS.all { it.licenseDistributionCleared })
        assertTrue(OcrPackRegistry.CORE_LATIN.isBundledByDefault)
        assertFalse(OcrPackRegistry.LANG_WORLD.isBundledByDefault)
        assertFalse(OcrPackRegistry.DOC_INTELLIGENCE.isBundledByDefault)
    }

    @Test
    fun requirementDetectionHandlesLatinOnlyMixedIndicOutliersAndDirectFeatures() = withTempDir { root ->
        val repo = OcrPackRepository(
            context = null,
            rootDir = root,
            availableBytesProvider = { 500L * 1024 * 1024 },
            bundledAssetExists = { true }, // Simulate built-in CORE_LATIN assets only
        )
        assertEquals(OcrPackState.INSTALLED, repo.inspectPackState(OcrPackId.CORE_LATIN, verifyHashes = false))
        assertEquals(OcrPackState.NOT_INSTALLED, repo.inspectPackState(OcrPackId.LANG_WORLD, verifyHashes = false))
        assertEquals(
            OcrPackState.NOT_INSTALLED,
            repo.inspectPackState(OcrPackId.DOC_INTELLIGENCE, verifyHashes = false)
        )

        // 1. Plain Latin OCR -> NO download prompt and NO LayoutNet required
        val latinObs = List(5) {
            OcrRouterLineObservation(
                floatArrayOf(0.95f, 0.01f, 0.01f, 0.03f),
                areaPx = 4000f,
                confidence = 0.94f
            )
        }
        val latinReq = OcrPackRequirementDetector.resolveRequirements(
            OcrFeatureKind.SEARCHABLE_PDF,
            repo,
            routerObservations = latinObs
        )
        assertEquals(setOf(OcrPackId.CORE_LATIN), latinReq.requiredPacks)
        assertTrue(latinReq.missingPacks.isEmpty())
        assertFalse(latinReq.requiresPrompt)

        // 2. Single low-confidence outlier world prediction must NOT trigger prompt
        val outlierObs = latinObs + OcrRouterLineObservation(
            floatArrayOf(0.10f, 0.0f, 0.0f, 0.90f),
            areaPx = 200f,
            confidence = 0.30f
        )
        val outlierReq = OcrPackRequirementDetector.resolveRequirements(
            OcrFeatureKind.PLAIN_OCR,
            repo,
            routerObservations = outlierObs
        )
        assertTrue(outlierReq.missingPacks.isEmpty())

        // 3. Mixed Latin + Indic document -> requests LANG_WORLD only
        val mixedObs = latinObs + listOf(
            OcrRouterLineObservation(floatArrayOf(0.08f, 0.0f, 0.0f, 0.92f), areaPx = 5000f, confidence = 0.91f),
            OcrRouterLineObservation(floatArrayOf(0.12f, 0.0f, 0.0f, 0.88f), areaPx = 4500f, confidence = 0.89f),
        )
        val mixedReq = OcrPackRequirementDetector.resolveRequirements(
            OcrFeatureKind.IMAGE_TO_TEXT,
            repo,
            routerObservations = mixedObs
        )
        assertEquals(setOf(OcrPackId.LANG_WORLD), mixedReq.missingPacks)
        assertTrue(mixedReq.detectedScriptSummary!!.contains("Mixed"))
        assertTrue(mixedReq.requiresPrompt)

        // 4. Native PDF text extraction skips OCR packs entirely when reliable text exists
        val nativeReq = OcrPackRequirementDetector.resolveRequirements(
            OcrFeatureKind.NATIVE_PDF_TEXT, repo, routerObservations = mixedObs, hasReliableNativePdfText = true,
        )
        assertTrue(nativeReq.requiredPacks.isEmpty())
        assertFalse(nativeReq.requiresPrompt)

        // 5. Direct table/Excel/form feature requests DOC_INTELLIGENCE directly
        for (feat in listOf(
            OcrFeatureKind.PDF_TO_EXCEL,
            OcrFeatureKind.TABLE_EXTRACTION,
            OcrFeatureKind.FORM_EXTRACTION,
            OcrFeatureKind.STRUCTURED_EXPORT
        )) {
            val req = OcrPackRequirementDetector.resolveRequirements(feat, repo, routerObservations = latinObs)
            assertTrue("$feat must require DOC_INTELLIGENCE", OcrPackId.DOC_INTELLIGENCE in req.missingPacks)
        }

        // 6. CJK & RTL now request their validated optional downloadable packs (not silently Latin-routed)
        val cjkObs = List(3) {
            OcrRouterLineObservation(
                floatArrayOf(0.05f, 0.90f, 0.0f, 0.05f),
                areaPx = 3000f,
                confidence = 0.92f
            )
        }
        val cjkReq =
            OcrPackRequirementDetector.resolveRequirements(OcrFeatureKind.PLAIN_OCR, repo, routerObservations = cjkObs)
        assertTrue(OcrPackId.LANG_CJK in cjkReq.missingPacks)
        assertTrue(cjkReq.futureUnsupportedScripts.isEmpty())
        assertTrue(cjkReq.requiresPrompt)

        val rtlObs = List(3) {
            OcrRouterLineObservation(
                floatArrayOf(0.05f, 0.0f, 0.90f, 0.05f),
                areaPx = 3000f,
                confidence = 0.92f
            )
        }
        val rtlReq =
            OcrPackRequirementDetector.resolveRequirements(OcrFeatureKind.PLAIN_OCR, repo, routerObservations = rtlObs)
        assertTrue(OcrPackId.LANG_RTL in rtlReq.missingPacks)
        assertTrue(rtlReq.futureUnsupportedScripts.isEmpty())
        assertTrue(rtlReq.requiresPrompt)
    }

    @Test
    fun sessionAggregatorCombinesMultipleMissingPacksAndRespectsDecline() = withTempDir { root ->
        val repo = OcrPackRepository(
            context = null,
            rootDir = root,
            availableBytesProvider = { 500L * 1024 * 1024 },
            bundledAssetExists = { true },
        )
        val agg = OcrSessionRequirementAggregator()
        val page1 = OcrPackRequirementDetector.resolveRequirements(
            OcrFeatureKind.PDF_TO_WORD,
            repo,
            routerObservations = List(2) { OcrRouterLineObservation(floatArrayOf(0.05f, 0f, 0f, 0.95f), 4000f, 0.92f) },
        )
        val page2 = OcrPackRequirementDetector.resolveRequirements(OcrFeatureKind.PDF_TO_EXCEL, repo)
        agg.record(page1)
        agg.record(page2)
        assertTrue(agg.shouldPromptNow())
        val combined = agg.buildCombinedPrompt(OcrFeatureKind.PDF_TO_EXCEL)
        assertEquals(setOf(OcrPackId.LANG_WORLD, OcrPackId.DOC_INTELLIGENCE), combined.missingPacks)
        assertEquals(11_041_804L + 10_982_775L, combined.totalMissingDownloadBytes)

        // Declining both prevents repeated popups on subsequent pages of the same session
        agg.markDeclined(setOf(OcrPackId.LANG_WORLD, OcrPackId.DOC_INTELLIGENCE))
        agg.record(page2)
        assertFalse(agg.shouldPromptNow())
    }

    @Test
    fun openCvStructureHeuristicsDistinguishTablesMultiColumnFormsAndCharts() {
        // Borderless aligned table (4 rows x 3 cols)
        val tableBoxes = ArrayList<StructureBox>()
        for (r in 0 until 4) {
            val top = 100f + r * 40f
            tableBoxes += StructureBox(40f, top, 180f, top + 24f)
            tableBoxes += StructureBox(260f, top, 380f, top + 24f)
            tableBoxes += StructureBox(460f, top, 560f, top + 24f)
        }
        val tbl = OpenCvDocumentStructureDetector.analyzeStructureBoxes(
            0,
            0,
            tableBoxes,
            600f,
            800f,
            figureOrChartRegionCount = 1
        )
        assertTrue(tbl.advisoryOnly)
        assertFalse(tbl.isChartDataExtractionSupported)
        assertTrue(tbl.recommendsDocIntelligencePack)
        assertTrue(tbl.potentialChartOrFigureRegions)
        assertTrue(tbl.summaryReasons.any { it.contains("borderless") })

        // Two-column layout
        val colBoxes = mutableListOf<StructureBox>()
        for (r in 0 until 4) {
            colBoxes += StructureBox(30f, 80f + r * 40f, 250f, 104f + r * 40f)
            colBoxes += StructureBox(340f, 80f + r * 40f, 570f, 104f + r * 40f)
        }
        val mc = OpenCvDocumentStructureDetector.analyzeStructureBoxes(0, 0, colBoxes, 600f, 800f)
        assertTrue(mc.metrics.multiColumnGutterScore >= 0.65f)
        assertTrue(mc.recommendsDocIntelligencePack)

        // Plain single-column paragraph -> does NOT recommend DOC_INTELLIGENCE
        val plain = OpenCvDocumentStructureDetector.analyzeStructureBoxes(
            0, 0, listOf(StructureBox(40f, 80f, 560f, 104f), StructureBox(40f, 114f, 540f, 138f)), 600f, 800f,
        )
        assertFalse(plain.recommendsDocIntelligencePack)
        assertFalse(plain.potentialChartOrFigureRegions)
    }

    @Test
    fun manifestValidationRejectsTraversalIncompatAndMalformedJson() {
        val validJson = OcrPackRegistry.LANG_WORLD.toJson().toString()
        assertTrue(OcrPackManifestValidator.parseAndValidate(validJson) is OcrManifestValidationResult.Valid)

        val badGen = validJson.replace("ocria-nano-1.5.2", "ocria-nano-9.9.9")
        val incompat = OcrPackManifestValidator.parseAndValidate(badGen)
        assertTrue(incompat is OcrManifestValidationResult.Invalid && incompat.incompatible)

        val traversal = validJson.replace("rec_world.onnx", "../evil.onnx")
        assertTrue(OcrPackManifestValidator.parseAndValidate(traversal) is OcrManifestValidationResult.Invalid)
        assertFalse(OcrPackManifestValidator.isSafeRelativeFileName("a/b.onnx"))
        assertFalse(OcrPackManifestValidator.isSafeRelativeFileName("..\\secret.bin"))
        assertTrue(OcrPackManifestValidator.isSafeRelativeFileName("rec_world.onnx"))
        assertTrue(OcrPackManifestValidator.parseAndValidate("{broken json") is OcrManifestValidationResult.Invalid)
    }

    @Test
    fun repositoryProtectsLeasesDetectsCorruptionPausedPartsAndZipTraversal() = withTempDir { root ->
        val repo = OcrPackRepository(
            context = null,
            rootDir = root,
            availableBytesProvider = { 100L * 1024 * 1024 },
            bundledAssetExists = { false },
        )
        // Paused partial download detected accurately
        val part = repo.partFile(OcrPackId.LANG_WORLD, "rec_world.onnx")
            .apply { parentFile!!.mkdirs(); writeBytes(ByteArray(128)) }
        assertTrue(part.exists())
        assertEquals(OcrPackState.PAUSED, repo.inspectPackState(OcrPackId.LANG_WORLD, verifyHashes = false))

        // Core pack cannot be deleted
        assertTrue(repo.deletePack(OcrPackId.CORE_LATIN) is OcrPackOperationResult.Failed)

        // Malicious ZIP with path traversal MUST be rejected
        val evilZip = File(root, "evil.zip")
        ZipOutputStream(FileOutputStream(evilZip)).use { zos ->
            zos.putNextEntry(ZipEntry("../escape.onnx"))
            zos.write("bad".toByteArray())
            zos.closeEntry()
        }
        val zipRes = repo.installFromZipArchive(OcrPackId.LANG_WORLD, evilZip, deleteArchiveAfterInstall = false)
        assertTrue(zipRes is OcrPackOperationResult.InvalidIntegrity)

        // Active lease strictly blocks deletePack and swapStagingDirAtomically
        val packDir = repo.packDir(OcrPackId.LANG_WORLD).apply { mkdirs() }
        File(packDir, "dummy.bin").writeBytes(byteArrayOf(1, 2, 3))
        val lease = repo.acquirePackLease(setOf(OcrPackId.LANG_WORLD))
        assertEquals(1, repo.activeLeaseCount(OcrPackId.LANG_WORLD))
        assertTrue(repo.deletePack(OcrPackId.LANG_WORLD) is OcrPackOperationResult.BusyInUse)
        val stageDir = File(root, "stage_dummy").apply { mkdirs(); File(this, "x").writeBytes(byteArrayOf(9)) }
        assertTrue(repo.swapStagingDirAtomically(OcrPackId.LANG_WORLD, stageDir) is OcrPackOperationResult.BusyInUse)
        lease.close()
        assertEquals(0, repo.activeLeaseCount(OcrPackId.LANG_WORLD))
        assertTrue(repo.deletePack(OcrPackId.LANG_WORLD) is OcrPackOperationResult.Success)

        // Insufficient storage blocks installation cleanly
        val lowRepo = OcrPackRepository(
            context = null,
            rootDir = File(root, "low"),
            availableBytesProvider = { 1024L },
            bundledAssetExists = { false },
        )
        val srcDir = File(root, "src").apply { mkdirs() }
        assertTrue(
            lowRepo.installFromVerifiedStagingDir(
                OcrPackId.LANG_WORLD,
                srcDir
            ) is OcrPackOperationResult.InsufficientStorage
        )
    }

    @Test
    fun repositoryDetectsCorruptedHashAndIncompatibleDictionary() = withTempDir { root ->
        val repo = OcrPackRepository(
            context = null,
            rootDir = root,
            availableBytesProvider = { 100L * 1024 * 1024 },
            bundledAssetExists = { false },
        )
        val dir = repo.packDir(OcrPackId.DOC_INTELLIGENCE).apply { mkdirs() }
        // Wrong size/content -> CORRUPTED
        File(dir, "tablenet_E_attn_ffn_int8_v152.onnx").writeBytes(ByteArray(16))
        assertEquals(OcrPackState.CORRUPTED, repo.inspectPackState(OcrPackId.DOC_INTELLIGENCE, verifyHashes = true))

        // Incompatible dictionary ID -> INCOMPATIBLE
        val badManifest = OcrPackRegistry.DOC_INTELLIGENCE.copy(dictionaryCompatId = "old-dict-v0").toJson().toString()
        repo.manifestFile(OcrPackId.DOC_INTELLIGENCE).writeText(badManifest)
        assertEquals(OcrPackState.INCOMPATIBLE, repo.inspectPackState(OcrPackId.DOC_INTELLIGENCE, verifyHashes = false))

        // Older version with corrupted/missing artifacts must remain CORRUPTED (never mask corruption as UPDATE_AVAILABLE)
        val oldVer = OcrPackRegistry.DOC_INTELLIGENCE.copy(version = "1.5.1").toJson().toString()
        repo.manifestFile(OcrPackId.DOC_INTELLIGENCE).writeText(oldVer)
        assertEquals(OcrPackState.CORRUPTED, repo.inspectPackState(OcrPackId.DOC_INTELLIGENCE, verifyHashes = false))

        // Older valid-sized artifacts -> UPDATE_AVAILABLE when hash check is deferred
        for (artifact in OcrPackRegistry.DOC_INTELLIGENCE.artifacts) {
            java.io.RandomAccessFile(File(dir, artifact.fileName), "rw").use { it.setLength(artifact.exactBytes) }
        }
        assertEquals(
            OcrPackState.UPDATE_AVAILABLE,
            repo.inspectPackState(OcrPackId.DOC_INTELLIGENCE, verifyHashes = false)
        )
    }

    @Test
    fun downloadRegistryAllowsValidatedPacksWithShaAndValidatesFutureFlags() {
        for (pack in OcrPackRegistry.ALL_PACKS) {
            assertTrue(
                "${pack.packId} should be eligible when distribution is cleared",
                OcrPackRegistry.checkDownloadEligibility(pack.packId, allowUnverifiedEngineeringMirror = false)
                        is com.veilframe.app.ocr.packs.OcrPackDownloadEligibility.Eligible,
            )
            assertTrue(
                "${pack.packId} should be eligible under engineering override",
                OcrPackRegistry.checkDownloadEligibility(pack.packId, allowUnverifiedEngineeringMirror = true)
                        is com.veilframe.app.ocr.packs.OcrPackDownloadEligibility.Eligible,
            )
            for (a in pack.artifacts) {
                assertTrue(
                    "GitHub URL rejected by allowlist: ${a.downloadUrl}",
                    com.veilframe.app.upscale.download.ModelDownloadManager.isAllowedModelUrl(a.downloadUrl),
                )
                assertTrue(
                    "Expected GitHub Releases host template for ${a.fileName}",
                    a.downloadUrl.startsWith(OcrPackManifestValidator.GITHUB_RELEASE_BASE_URL + "/"),
                )
                assertTrue("Invalid SHA-256 for ${a.fileName}", OcrPackManifestValidator.isValidSha256(a.sha256))
            }
        }
        // Synthetic unvalidated / uncleared manifest round-trip keeps fail-closed flags intact.
        val futureJson = OcrPackRegistry.LANG_CJK.copy(
            isFuturePack = true,
            validatedForProduction = false,
            licenseDistributionCleared = false,
        ).toJson().toString()
        val parsed = OcrPackManifestValidator.parseAndValidate(futureJson) as OcrManifestValidationResult.Valid
        assertTrue(parsed.manifest.isFuturePack)
        assertFalse(parsed.manifest.validatedForProduction)
        assertFalse(parsed.manifest.licenseDistributionCleared)
    }

    @Test
    fun pendingOperationRoundTripsAndPartialPrivacyNeverReturnsVerified() {
        val op = OcrPendingOperation(
            operationId = "op-123",
            toolKind = "SEARCHABLE_PDF",
            documentUri = "content://docs/42",
            pageRangeStart = 0,
            pageRangeEnd = 9,
            completedPageCount = 4,
            progressPercent = 40,
            requestedPackIds = setOf(OcrPackId.LANG_WORLD, OcrPackId.DOC_INTELLIGENCE),
            settingsJson = """{"dpi":200}""",
            resumeAfterInstall = true,
        )
        val decoded = OcrPendingOperation.fromJson(op.toJson().toString())
        assertNotNull(decoded)
        assertEquals(op, decoded)

        // Partial privacy assessment refuses VERIFIED when optional pack missing
        val assess = OcrBackendCoordinator.evaluatePartialPrivacyAssessment(
            profile = OcrProcessingProfile.PRIVACY,
            detectedLineCount = 15,
            meanConfidence = 0.96f,
            failedRegions = 0,
            missingPacks = setOf(OcrPackId.LANG_WORLD),
            futureUnsupportedScripts = emptyList(),
        )
        assertEquals(OcrCoverageStatus.PARTIAL, assess.status)
        assertFalse(assess.residualPiiGuaranteedAbsent)
        assertTrue(assess.warnings.any { it.contains("MISSING_OCR_PACKS") })

        // Verify SHA-256 helper sanity
        val sha = MessageDigest.getInstance("SHA-256").digest(byteArrayOf()).joinToString("") { "%02x".format(it) }
        assertTrue(OcrPackManifestValidator.isValidSha256(sha))
    }
}
