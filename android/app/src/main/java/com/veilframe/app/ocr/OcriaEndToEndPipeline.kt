package com.veilframe.app.ocr

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.veilframe.app.cv.core.CvRuntime
import com.veilframe.app.ocr.packs.OcrPackGenerationSnapshot
import com.veilframe.app.ocr.packs.OcrPackId
import com.veilframe.app.ocr.packs.OcrPackLease
import com.veilframe.app.ocr.packs.OcrPackRepository
import com.veilframe.app.ocr.packs.OcrRouterLineObservation
import com.veilframe.app.pdf.operations.OcrBoundingBox
import com.veilframe.app.pdf.operations.OcrWord
import com.veilframe.app.pdf.operations.StructuredBlock
import com.veilframe.app.pdf.operations.StructuredTable
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min
import org.json.JSONArray
import org.json.JSONObject
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

data class OcriaRecognizedLine(
    val text: String,
    val confidence: Float,
    val group: String,
    val quad: OcriaQuad,
    val bbox: OcriaBounds,
    val words: List<OcrWord>,
    val hypotheses: List<OcrTextHypothesis> = emptyList(),
    val approximateWordCoords: Boolean = false,
)

data class OcriaPageResult(
    val words: List<OcrWord>,
    val lines: List<OcriaRecognizedLine>,
    val tables: List<StructuredTable>,
    val blocks: List<StructuredBlock>,
    val fullText: String,
    val meanConfidence: Float?,
    val flipped180: Boolean,
    val sideways: Boolean,
    val groupShares: FloatArray,
    val warnings: List<String>,
    val usedLayoutNet: Boolean,
    val usedAxialHead: Boolean,
    val structuredWarnings: List<OcrWarning> = emptyList(),
    val regions: List<OcrRegionRecord> = emptyList(),
    val routerObservations: List<OcrRouterLineObservation> = emptyList(),
    val horizontalRuleCount: Int = 0,
    val verticalRuleCount: Int = 0,
)

data class OcriaAssetsAvailability(
    val modelsDir: File,
    val packRepository: OcrPackRepository?,
    val hasCore: Boolean,
    val hasWorld: Boolean,
    val hasDocIntelligence: Boolean,
    val hasCjk: Boolean = false,
    val hasRtl: Boolean = false,
) {
    val isReadyForOcr: Boolean get() = hasCore
}

/** Lightweight inverse homography metadata retained without keeping RGB crop `Mat`s alive. */
private data class CropTransformMeta(
    val invHomography: DoubleArray,
    val rotated90Cw: Boolean,
    val preRotW: Int,
    val preRotH: Int,
)

/** Per-invocation snapshot of metadata + charsets loaded inside an active pack lease. */
private data class ModelMetadataSnapshot(
    val detThresh: Float,
    val latinMeta: JSONObject,
    val latinCharset: List<String>,
    val worldMeta: JSONObject?,
    val worldCharset: List<String>?,
    val cjkMeta: JSONObject?,
    val cjkCharset: List<String>?,
    val rtlMeta: JSONObject?,
    val rtlCharset: List<String>?,
    val hasDocIntelligence: Boolean,
    val hasAxialHead: Boolean,
)

/**
 * Full end-to-end Android OCRia-nano-v1.5.2 pipeline executing on patched OpenCV 5.1.0
 * (`Dnn.ENGINE_OPENCV`) + native C++17 `libveilframe_ocria_axial.so` (`TNMX E`).
 *
 * Guarantees enforced on every call:
 * - Strict 4-group routing (`LATIN`, `WORLD`, `CJK`, `RTL`): never sends non-Latin scripts into
 *   `rec_latin` when `rec_world` is absent, and never sends `CJK`/`RTL` into `rec_world`.
 * - Dynamic generation-aware metadata loading inside active [OcrPackLease] (no stale `lazy` null).
 * - Crop mats released before entering LayoutNet; checked `Long` memory admission guard prevents
 *   quadratic OOM allocations on dense pages.
 * - Cooperative coroutine/atomic cancellation checks across every stage, batch, and clustering loop.
 * - Inverse perspective homography projection for exact word quads with glyph-advance-weighted
 *   fallback explicitly flagged as approximate.
 * - Hybrid LayoutNet + OpenCV printed-rule refinement while retaining neural layout blocks.
 */
class OcriaEndToEndPipeline(
    private val modelsDir: File,
    private val packRepository: OcrPackRepository? = null,
    private val profile: OcrProcessingProfile = OcrProcessingProfile.ACCURATE,
    private val detLongSide: Int = 1600,
    private val sequentialStageRelease: Boolean = true,
) {
    fun recognizePage(
        bitmap: Bitmap,
        pageNumber: Int,
        dpi: Float = 200f,
        runLayout: Boolean = true,
        cancelled: AtomicBoolean? = null,
        availableRamMib: Long,
        contextForThermal: Context? = null,
        checkpoint: (() -> Unit)? = null,
        runLayoutIf: ((lines: List<OcriaRecognizedLine>, flipped180: Boolean) -> Boolean)? = null,
        skipRecognitionIfSideways: Boolean = false,
    ): OcriaPageResult {
        checkCancelled(cancelled, checkpoint)
        CvRuntime.requireAvailable()
        val imgW = bitmap.width
        val imgH = bitmap.height
        val rgba = Mat()
        val rgb = Mat()
        val structuredWarnings = mutableListOf<OcrWarning>()
        val regions = mutableListOf<OcrRegionRecord>()
        val routerObservations = mutableListOf<OcrRouterLineObservation>()
        var metaLease: OcrPackLease? = null
        var snapshots: Map<OcrPackId, OcrPackGenerationSnapshot> = emptyMap()

        try {
            Utils.bitmapToMat(bitmap, rgba)
            Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
            rgba.release()

            val rgbBytes = ByteArray(imgW * imgH * 3)
            rgb.get(0, 0, rgbBytes)
            val grayBytes = OcriaGeometryAndOps.rgbBytesToGray(rgbBytes, imgW, imgH)
            checkCancelled(cancelled, checkpoint)

            // Materialize bundled core assets & acquire immutable generation snapshots BEFORE any lease
            // so first launch on an empty data directory never self-deadlocks with BusyInUse.
            val repo = packRepository
            if (repo != null) {
                val candidateIds = buildSet {
                    add(OcrPackId.CORE_LATIN)
                    if (repo.isPackInstalled(OcrPackId.LANG_WORLD, verifyHashes = false)) add(OcrPackId.LANG_WORLD)
                    if (repo.isPackInstalled(OcrPackId.LANG_CJK, verifyHashes = false)) add(OcrPackId.LANG_CJK)
                    if (repo.isPackInstalled(OcrPackId.LANG_RTL, verifyHashes = false)) add(OcrPackId.LANG_RTL)
                    if (repo.isPackInstalled(
                            OcrPackId.DOC_INTELLIGENCE,
                            verifyHashes = false
                        )
                    ) add(OcrPackId.DOC_INTELLIGENCE)
                }
                val (snaps, lease) = repo.acquireGenerationSnapshots(candidateIds)
                snapshots = snaps
                metaLease = lease
            }
            val metaSnap = loadMetadataSnapshot(snapshots)
            val hasWorld = metaSnap.worldMeta != null && metaSnap.worldCharset != null &&
                    resolveFile("rec_world.onnx", OcrPackId.LANG_WORLD, snapshots) != null
            val hasCjk = metaSnap.cjkMeta != null && metaSnap.cjkCharset != null &&
                    resolveFile("rec_cjk.onnx", OcrPackId.LANG_CJK, snapshots) != null
            val hasRtl = metaSnap.rtlMeta != null && metaSnap.rtlCharset != null &&
                    resolveFile("rec_rtl.onnx", OcrPackId.LANG_RTL, snapshots) != null

            return OcrBackendCoordinator.withSharedSession(
                modelsDir = modelsDir,
                sequentialStageRelease = sequentialStageRelease,
                packRepository = packRepository,
            ) { mgr ->
                contextForThermal?.let { ctx ->
                    runCatching {
                        mgr.bindThermalMonitor(ctx) {
                            com.veilframe.app.pdf.operations.OcrEngine.queryAvailableRamMib(ctx)
                        }
                    }
                }
                mgr.applyInitialThermalAwarePolicy(contextForThermal, availableRamMib)
                val sequential = mgr.prefersSequentialStageRelease(availableRamMib)

                // Stage 1-4: Detector (+ adaptive fine pass + faint recovery) + vertical-rule splitting
                val detRes = runDetector(
                    mgr,
                    rgb,
                    imgW,
                    imgH,
                    metaSnap.detThresh,
                    cancelled,
                    availableRamMib,
                    checkpoint,
                    skipRecognitionIfSideways = skipRecognitionIfSideways,
                )
                if (sequential) mgr.releaseStageAndPurge(OcrModelSlot.DETECTOR)
                checkCancelled(cancelled, checkpoint)
                if (detRes.abortedSideways) {
                    return@withSharedSession OcriaPageResult(
                        words = emptyList(),
                        lines = emptyList(),
                        tables = emptyList(),
                        blocks = emptyList(),
                        fullText = "",
                        meanConfidence = null,
                        flipped180 = false,
                        sideways = true,
                        groupShares = FloatArray(4),
                        warnings = listOf("SIDEWAYS_PRECHECK_DEFERRED: detector base pass indicated sideways text (${detRes.mainBoxes.size} boxes)"),
                        usedLayoutNet = false,
                        usedAxialHead = false,
                        structuredWarnings = emptyList(),
                        regions = emptyList(),
                        routerObservations = emptyList(),
                    )
                }
                val rawMain = detRes.mainBoxes
                val faintRaw = detRes.faintBoxes

                val pageRules = OcriaLayoutAndTableDecoder.detectRules(grayBytes, imgW, imgH, dpi / 72f)
                val gutterSplit = OcriaGeometryAndOps.splitGutters(grayBytes, imgW, imgH, rawMain)
                val mainBoxes = OcriaGeometryAndOps.splitByVerticalRules(
                    gray = grayBytes,
                    imgW = imgW,
                    imgH = imgH,
                    boxes = gutterSplit,
                    verticalRulesPt = pageRules.v,
                    scalePtToPx = dpi / 72f,
                )
                val mainBounds = mainBoxes.map { OcriaGeometryAndOps.boundsOfQuad(it) }
                val faintBoxes = faintRaw.filter { fq ->
                    val fb = OcriaGeometryAndOps.boundsOfQuad(fq)
                    mainBounds.none { mb ->
                        min(fb.x1, mb.x1) > max(fb.x0, mb.x0) && min(fb.y1, mb.y1) > max(
                            fb.y0,
                            mb.y0
                        )
                    }
                }

                if (mainBoxes.isEmpty()) {
                    val w = OcrWarning(
                        code = OcrWarningCode.NO_TEXT_DETECTED,
                        severity = OcrWarningSeverity.WARNING,
                        pageNumber = pageNumber,
                        message = "OCRia detector found zero text lines on page $pageNumber.",
                    )
                    structuredWarnings += w
                    return@withSharedSession OcriaPageResult(
                        words = emptyList(),
                        lines = emptyList(),
                        tables = emptyList(),
                        blocks = emptyList(),
                        fullText = "",
                        meanConfidence = null,
                        flipped180 = false,
                        sideways = false,
                        groupShares = FloatArray(4),
                        warnings = structuredWarnings.map { it.message },
                        usedLayoutNet = false,
                        usedAxialHead = false,
                        structuredWarnings = structuredWarnings,
                        regions = emptyList(),
                        routerObservations = emptyList(),
                    )
                }

                // Stage 5-8: Crop with inverse homography, route, recognize, then RELEASE ALL CROPS before LayoutNet.
                val ocrLines = ArrayList<OcriaRecognizedLine>(mainBoxes.size + faintBoxes.size)
                val flipped180: Boolean
                val shares: FloatArray
                val sideways = OcriaGeometryAndOps.looksSideways(mainBoxes)
                if (skipRecognitionIfSideways && (sideways || OcriaGeometryAndOps.looksSidewaysDetectorGeometry(mainBoxes))) {
                    return@withSharedSession OcriaPageResult(
                        words = emptyList(),
                        lines = emptyList(),
                        tables = emptyList(),
                        blocks = emptyList(),
                        fullText = "",
                        meanConfidence = null,
                        flipped180 = false,
                        sideways = true,
                        groupShares = FloatArray(4),
                        warnings = listOf("SIDEWAYS_PRECHECK_DEFERRED: detector geometry indicated sideways text (${mainBoxes.size} boxes)"),
                        usedLayoutNet = false,
                        usedAxialHead = false,
                        structuredWarnings = emptyList(),
                        regions = emptyList(),
                        routerObservations = emptyList(),
                        horizontalRuleCount = pageRules.h.size,
                        verticalRuleCount = pageRules.v.size,
                    )
                }
                var missingWorldBoxes = ArrayList<OcrBenchmarkBox>()
                var unsupportedCjkBoxes = ArrayList<OcrBenchmarkBox>()
                var unsupportedRtlBoxes = ArrayList<OcrBenchmarkBox>()
                var ambiguousBoxes = ArrayList<OcrBenchmarkBox>()
                var approxWordCount = 0

                val mainTransforms = ArrayList<CropTransformMeta>(mainBoxes.size)
                val mainGrayCrops = ArrayList<Mat>(mainBoxes.size)
                try {
                    for (q in mainBoxes) {
                        checkCancelled(cancelled, checkpoint)
                        val c = OcriaGeometryAndOps.cropQuadWithTransform(rgb, q)
                        try {
                            mainTransforms += CropTransformMeta(c.invHomography, c.rotated90Cw, c.preRotW, c.preRotH)
                            mainGrayCrops += OcriaGeometryAndOps.cropToGrayMat(c.rgb)
                        } finally {
                            // Release RGB crop immediately so peak memory holds only 1-channel grayscale crops.
                            c.rgb.release()
                        }
                    }

                    // Stage 6: Strict 4-group router
                    val routerOut = runRouter(mgr, mainGrayCrops, cancelled, availableRamMib, checkpoint)
                    if (sequential) mgr.releaseStageAndPurge(OcrModelSlot.ROUTER)
                    checkCancelled(cancelled, checkpoint)
                    flipped180 = routerOut.flipped
                    shares = routerOut.shares
                    routerObservations += routerOut.observations

                    if (flipped180) {
                        for (i in mainGrayCrops.indices) {
                            val r = Mat()
                            Core.rotate(mainGrayCrops[i], r, Core.ROTATE_180)
                            mainGrayCrops[i].release()
                            mainGrayCrops[i] = r
                        }
                    }

                    val groups = routerOut.groups.toMutableList()
                    val recResults = arrayOfNulls<DecodedRec>(mainGrayCrops.size)
                    val hypothesesByLine = Array(mainGrayCrops.size) { ArrayList<OcrTextHypothesis>() }

                    // Strict routing partition — NO cross-script fallback into Latin or World.
                    val latinIndices = ArrayList<Int>()
                    val directWorldIndices = ArrayList<Int>()
                    val directCjkIndices = ArrayList<Int>()
                    val directRtlIndices = ArrayList<Int>()
                    for (i in groups.indices) {
                        val b = OcriaGeometryAndOps.boundsOfQuad(mainBoxes[i])
                        val box = OcrBenchmarkBox(b.x0, b.y0, b.x1, b.y1)
                        val quadList = mainBoxes[i].toList().map { it.x.toFloat() to it.y.toFloat() }
                        if (routerOut.ambiguous[i] || routerOut.conflicts[i]) ambiguousBoxes += box
                        when (OcrStrictScriptRouter.route(groups[i], hasWorld, hasCjk, hasRtl)) {
                            OcrRouteTarget.RECOGNIZE_LATIN -> latinIndices += i
                            OcrRouteTarget.RECOGNIZE_WORLD -> directWorldIndices += i
                            OcrRouteTarget.RECOGNIZE_CJK -> directCjkIndices += i
                            OcrRouteTarget.RECOGNIZE_RTL -> directRtlIndices += i
                            OcrRouteTarget.MISSING_WORLD_PACK -> {
                                missingWorldBoxes += box
                                regions += OcrRegionRecord(
                                    status = OcrRegionStatus.MISSING_PACK,
                                    scriptGroup = "world",
                                    bboxPx = box,
                                    quadPx = quadList,
                                    requiredPackId = OcrPackId.LANG_WORLD,
                                    reason = "World & Indian Language Pack is not installed",
                                )
                            }

                            OcrRouteTarget.UNSUPPORTED_CJK -> {
                                unsupportedCjkBoxes += box
                                regions += OcrRegionRecord(
                                    status = OcrRegionStatus.MISSING_PACK,
                                    scriptGroup = "cjk",
                                    bboxPx = box,
                                    quadPx = quadList,
                                    requiredPackId = OcrPackId.LANG_CJK,
                                    reason = "CJK Language Pack is not installed",
                                )
                            }

                            OcrRouteTarget.UNSUPPORTED_RTL -> {
                                unsupportedRtlBoxes += box
                                regions += OcrRegionRecord(
                                    status = OcrRegionStatus.MISSING_PACK,
                                    scriptGroup = "rtl",
                                    bboxPx = box,
                                    quadPx = quadList,
                                    requiredPackId = OcrPackId.LANG_RTL,
                                    reason = "RTL Language Pack is not installed",
                                )
                            }

                            OcrRouteTarget.UNREADABLE_INVALID_GROUP -> {
                                regions += OcrRegionRecord(
                                    status = OcrRegionStatus.UNREADABLE,
                                    scriptGroup = "unknown",
                                    bboxPx = box,
                                    quadPx = quadList,
                                    reason = "Unrecognized router group id=${groups[i]}",
                                )
                            }
                        }
                    }

                    // Stage 7a: Latin recognizer strictly on LATIN lines
                    if (latinIndices.isNotEmpty()) {
                        val inputH = metaSnap.latinMeta.optInt("input_h", 48)
                        val xscale = metaSnap.latinMeta.optDouble("xscale", 1.0).toFloat()
                        val res = runRecognizer(
                            mgr, OcrModelSlot.REC_LATIN, metaSnap.latinCharset, inputH, xscale,
                            latinIndices.map { mainGrayCrops[it] }, "latin", cancelled, availableRamMib, checkpoint,
                        )
                        if (sequential) mgr.releaseStageAndPurge(OcrModelSlot.REC_LATIN)
                        latinIndices.forEachIndexed { pos, lineIdx ->
                            recResults[lineIdx] = res[pos]
                            groups[lineIdx] = OcrStrictScriptRouter.GROUP_LATIN
                            hypothesesByLine[lineIdx] += OcrTextHypothesis(
                                text = res[pos].text,
                                confidence = res[pos].conf,
                                source = "ocria_v152",
                                pageNumber = pageNumber,
                                routeGroup = "latin",
                            )
                        }
                    }

                    // Stage 7b: World recognizer strictly on WORLD lines (+ policy-driven retry across all Indic shares)
                    if (hasWorld) {
                        val wc = metaSnap.worldCharset
                        val wm = metaSnap.worldMeta
                        val wH = wm.optInt("input_h", 48)
                        val wXs = wm.optDouble("xscale", 1.0).toFloat()
                        val retryCandidates = ArrayList<Int>()
                        for (i in latinIndices) {
                            val prim = recResults[i] ?: continue
                            val b = OcriaGeometryAndOps.boundsOfQuad(mainBoxes[i])
                            val decision = OcrConfidenceRoutingPolicy.decideAlternateRetry(
                                profile = profile,
                                primaryGroup = "latin",
                                primaryText = prim.text,
                                primaryConfidence = prim.conf,
                                boxWidthPx = b.width,
                                boxHeightPx = b.height,
                                routerWorldShare = shares[OcrStrictScriptRouter.GROUP_WORLD],
                            )
                            if (decision.shouldRetry && decision.targetGroup == "world") {
                                retryCandidates += i
                            }
                        }
                        val allWorld = (directWorldIndices + retryCandidates).distinct()
                        if (allWorld.isNotEmpty()) {
                            val wRes = runRecognizer(
                                mgr, OcrModelSlot.REC_WORLD, wc, wH, wXs,
                                allWorld.map { mainGrayCrops[it] }, "world", cancelled, availableRamMib, checkpoint,
                            )
                            if (sequential) mgr.releaseStageAndPurge(OcrModelSlot.REC_WORLD)
                            allWorld.forEachIndexed { pos, lineIdx ->
                                val alt = wRes[pos]
                                val altHyp = OcrTextHypothesis(
                                    text = alt.text,
                                    confidence = alt.conf,
                                    source = "ocria_v152",
                                    pageNumber = pageNumber,
                                    routeGroup = "world",
                                    reason = if (recResults[lineIdx] == null) "primary" else "alternate_retry",
                                )
                                val existing = recResults[lineIdx]
                                if (existing == null) {
                                    recResults[lineIdx] = alt
                                    groups[lineIdx] = OcrStrictScriptRouter.GROUP_WORLD
                                    hypothesesByLine[lineIdx] += altHyp
                                } else {
                                    val primHyp = hypothesesByLine[lineIdx].first()
                                    val sel = OcrConfidenceRoutingPolicy.selectPreferredLine(primHyp, altHyp, profile)
                                    hypothesesByLine[lineIdx].clear()
                                    hypothesesByLine[lineIdx].addAll(sel.allHypotheses)
                                    if (sel.swappedToAlternate) {
                                        recResults[lineIdx] = alt
                                        groups[lineIdx] = OcrStrictScriptRouter.GROUP_WORLD
                                    }
                                }
                            }
                        }
                    }

                    // Stage 7b-2 (collect): Reverse retry candidates (world -> latin) for low-confidence World lines.
                    val worldToLatin = ArrayList<Int>()
                    if (hasWorld && directWorldIndices.isNotEmpty()) {
                        for (i in directWorldIndices) {
                            val prim = recResults[i] ?: continue
                            val b = OcriaGeometryAndOps.boundsOfQuad(mainBoxes[i])
                            val decision = OcrConfidenceRoutingPolicy.decideAlternateRetry(
                                profile = profile,
                                primaryGroup = "world",
                                primaryText = prim.text,
                                primaryConfidence = prim.conf,
                                boxWidthPx = b.width,
                                boxHeightPx = b.height,
                                routerWorldShare = shares[OcrStrictScriptRouter.GROUP_WORLD],
                            )
                            if (decision.shouldRetry && decision.targetGroup == "latin") {
                                worldToLatin += i
                            }
                        }
                    }

                    // Stage 7b-3: CJK recognizer strictly on CJK lines
                    if (hasCjk && directCjkIndices.isNotEmpty()) {
                        val cc = metaSnap.cjkCharset
                        val cm = metaSnap.cjkMeta
                        val cRes = runRecognizer(
                            mgr, OcrModelSlot.REC_CJK, cc,
                            cm.optInt("input_h", 48), cm.optDouble("xscale", 1.0).toFloat(),
                            directCjkIndices.map { mainGrayCrops[it] }, "cjk",
                            cancelled, availableRamMib, checkpoint,
                            visualRtl = cm.optBoolean("visual_rtl", false),
                        )
                        if (sequential) mgr.releaseStageAndPurge(OcrModelSlot.REC_CJK)
                        directCjkIndices.forEachIndexed { pos, lineIdx ->
                            recResults[lineIdx] = cRes[pos]
                            groups[lineIdx] = OcrStrictScriptRouter.GROUP_CJK
                            hypothesesByLine[lineIdx] += OcrTextHypothesis(
                                text = cRes[pos].text,
                                confidence = cRes[pos].conf,
                                source = "ocria_v152",
                                pageNumber = pageNumber,
                                routeGroup = "cjk",
                                reason = "primary",
                            )
                        }
                    }

                    // Stage 7b-4: RTL recognizer strictly on RTL lines (with BiDi visual->logical)
                    val rtlRetryCandidates = ArrayList<Int>()
                    if (hasRtl && directRtlIndices.isNotEmpty()) {
                        val rc = metaSnap.rtlCharset
                        val rm = metaSnap.rtlMeta
                        val rRes = runRecognizer(
                            mgr, OcrModelSlot.REC_RTL, rc,
                            rm.optInt("input_h", 48), rm.optDouble("xscale", 1.0).toFloat(),
                            directRtlIndices.map { mainGrayCrops[it] }, "rtl",
                            cancelled, availableRamMib, checkpoint,
                            visualRtl = rm.optBoolean("visual_rtl", true),
                        )
                        if (sequential) mgr.releaseStageAndPurge(OcrModelSlot.REC_RTL)
                        directRtlIndices.forEachIndexed { pos, lineIdx ->
                            recResults[lineIdx] = rRes[pos]
                            groups[lineIdx] = OcrStrictScriptRouter.GROUP_RTL
                            hypothesesByLine[lineIdx] += OcrTextHypothesis(
                                text = rRes[pos].text,
                                confidence = rRes[pos].conf,
                                source = "ocria_v152",
                                pageNumber = pageNumber,
                                routeGroup = "rtl",
                                reason = "primary",
                            )
                        }
                        for (i in directRtlIndices) {
                            val prim = recResults[i] ?: continue
                            val b = OcriaGeometryAndOps.boundsOfQuad(mainBoxes[i])
                            val decision = OcrConfidenceRoutingPolicy.decideAlternateRetry(
                                profile = profile,
                                primaryGroup = "rtl",
                                primaryText = prim.text,
                                primaryConfidence = prim.conf,
                                boxWidthPx = b.width,
                                boxHeightPx = b.height,
                                routerWorldShare = shares[OcrStrictScriptRouter.GROUP_WORLD],
                            )
                            if (decision.shouldRetry) rtlRetryCandidates += i
                        }
                    }

                    // Stage 7b-5: Batched single REC_LATIN load covering both world->latin and rtl->latin
                    // sanity retries (avoids reloading + purging REC_LATIN twice while keeping 1 net resident).
                    val combinedLatinRetry = (worldToLatin + rtlRetryCandidates).distinct()
                    val worldFollowUp = ArrayList<Int>()
                    if (combinedLatinRetry.isNotEmpty()) {
                        val lH = metaSnap.latinMeta.optInt("input_h", 48)
                        val lXs = metaSnap.latinMeta.optDouble("xscale", 1.0).toFloat()
                        val lRes = runRecognizer(
                            mgr, OcrModelSlot.REC_LATIN, metaSnap.latinCharset, lH, lXs,
                            combinedLatinRetry.map { mainGrayCrops[it] }, "latin", cancelled, availableRamMib, checkpoint,
                        )
                        if (sequential) mgr.releaseStageAndPurge(OcrModelSlot.REC_LATIN)
                        val rtlSet = rtlRetryCandidates.toHashSet()
                        combinedLatinRetry.forEachIndexed { pos, lineIdx ->
                            val alt = lRes[pos]
                            val primHyp = hypothesesByLine[lineIdx].firstOrNull() ?: return@forEachIndexed
                            val isFromRtl = lineIdx in rtlSet
                            val altHyp = OcrTextHypothesis(
                                text = alt.text,
                                confidence = alt.conf,
                                source = "ocria_v152",
                                pageNumber = pageNumber,
                                routeGroup = "latin",
                                reason = if (isFromRtl) "rtl_to_latin_retry" else "world_to_latin_retry",
                            )
                            val sel = OcrConfidenceRoutingPolicy.selectPreferredLine(primHyp, altHyp, profile)
                            hypothesesByLine[lineIdx].clear()
                            hypothesesByLine[lineIdx].addAll(sel.allHypotheses)
                            if (sel.swappedToAlternate) {
                                recResults[lineIdx] = alt
                                groups[lineIdx] = OcrStrictScriptRouter.GROUP_LATIN
                            } else if (isFromRtl && hasWorld &&
                                (shares[OcrStrictScriptRouter.GROUP_WORLD] >= 0.05f || primHyp.confidence < OcrConfidenceRoutingPolicy.RTL_LOW_CONF_RETRY_THRESHOLD)
                            ) {
                                worldFollowUp += lineIdx
                            }
                        }
                    }

                    if (hasWorld && worldFollowUp.isNotEmpty()) {
                        val wc = metaSnap.worldCharset
                        val wm = metaSnap.worldMeta
                        val wRes = runRecognizer(
                            mgr, OcrModelSlot.REC_WORLD, wc,
                            wm.optInt("input_h", 48), wm.optDouble("xscale", 1.0).toFloat(),
                            worldFollowUp.map { mainGrayCrops[it] }, "world", cancelled, availableRamMib, checkpoint,
                        )
                        if (sequential) mgr.releaseStageAndPurge(OcrModelSlot.REC_WORLD)
                        worldFollowUp.forEachIndexed { pos, lineIdx ->
                            val alt = wRes[pos]
                            val primHyp = hypothesesByLine[lineIdx].firstOrNull() ?: return@forEachIndexed
                            val altHyp = OcrTextHypothesis(
                                text = alt.text,
                                confidence = alt.conf,
                                source = "ocria_v152",
                                pageNumber = pageNumber,
                                routeGroup = "world",
                                reason = "rtl_to_world_retry",
                            )
                            val sel = OcrConfidenceRoutingPolicy.selectPreferredLine(primHyp, altHyp, profile)
                            if (sel.swappedToAlternate) {
                                hypothesesByLine[lineIdx].add(altHyp)
                                recResults[lineIdx] = alt
                                groups[lineIdx] = OcrStrictScriptRouter.GROUP_WORLD
                            } else if (alt.conf >= OcrConfidenceRoutingPolicy.ALT_HYPOTHESIS_MIN_KEEP_CONF) {
                                hypothesesByLine[lineIdx].add(altHyp)
                            }
                        }
                    }

                    // Stage 7c: Faint short-token recovery (only if dominant group's recognizer is available)
                    val allBoxes = ArrayList(mainBoxes)
                    val allTransforms = ArrayList<CropTransformMeta?>(mainTransforms)
                    val allGroups = ArrayList(groups)
                    val allRec = ArrayList<DecodedRec?>(recResults.toList())
                    val allHyps = ArrayList<List<OcrTextHypothesis>>(hypothesesByLine.map { it.toList() })
                    val domGi = OcriaGeometryAndOps.majorityGroup(groups)
                    val canRunFaintForDom = when (OcrStrictScriptRouter.route(domGi, hasWorld)) {
                        OcrRouteTarget.RECOGNIZE_LATIN, OcrRouteTarget.RECOGNIZE_WORLD -> true
                        else -> false
                    }
                    if (faintBoxes.isNotEmpty() && !flipped180 && canRunFaintForDom) {
                        val fTransforms = ArrayList<CropTransformMeta>(faintBoxes.size)
                        val fGrays = ArrayList<Mat>(faintBoxes.size)
                        try {
                            for (fq in faintBoxes) {
                                checkCancelled(cancelled, checkpoint)
                                val ct = OcriaGeometryAndOps.cropQuadWithTransform(rgb, fq)
                                try {
                                    fTransforms += CropTransformMeta(
                                        ct.invHomography,
                                        ct.rotated90Cw,
                                        ct.preRotW,
                                        ct.preRotH
                                    )
                                    fGrays += OcriaGeometryAndOps.cropToGrayMat(ct.rgb)
                                } finally {
                                    ct.rgb.release()
                                }
                            }
                            val useWorld = domGi == OcrStrictScriptRouter.GROUP_WORLD && hasWorld
                            val slot = if (useWorld) OcrModelSlot.REC_WORLD else OcrModelSlot.REC_LATIN
                            val cs = if (useWorld) metaSnap.worldCharset else metaSnap.latinCharset
                            val meta = if (useWorld) metaSnap.worldMeta else metaSnap.latinMeta
                            val fRes = runRecognizer(
                                mgr, slot, cs, meta.optInt("input_h", 48), meta.optDouble("xscale", 1.0).toFloat(),
                                fGrays, if (useWorld) "world" else "latin", cancelled, availableRamMib, checkpoint,
                            )
                            if (sequential) mgr.releaseStageAndPurge(slot)
                            for (fi in faintBoxes.indices) {
                                val rd = fRes[fi]
                                if ((rd.conf >= 0.9f && OcriaGeometryAndOps.isShortToken(rd.text)) ||
                                    OcriaGeometryAndOps.isTableSymbol(rd.text, rd.conf)
                                ) {
                                    allBoxes += faintBoxes[fi]
                                    allTransforms += fTransforms[fi]
                                    allGroups += if (useWorld) OcrStrictScriptRouter.GROUP_WORLD else OcrStrictScriptRouter.GROUP_LATIN
                                    allRec += rd
                                    allHyps += listOf(
                                        OcrTextHypothesis(
                                            text = rd.text,
                                            confidence = rd.conf,
                                            source = "ocria_v152_faint",
                                            pageNumber = pageNumber,
                                            routeGroup = if (useWorld) "world" else "latin",
                                            reason = "faint_recovery",
                                        ),
                                    )
                                }
                            }
                        } finally {
                            fGrays.forEach { it.release() }
                        }
                    }

                    // Build reading-order lines with exact inverse-homography word quads (or glyph-advance fallback)
                    for (i in allBoxes.indices) {
                        val rd = allRec[i] ?: continue
                        val txt = rd.text.trim()
                        if (txt.isEmpty()) continue
                        val sym = OcriaGeometryAndOps.isTableSymbol(txt, rd.conf)
                        val q = allBoxes[i]
                        val b = OcriaGeometryAndOps.boundsOfQuad(q)
                        val box = OcrBenchmarkBox(b.x0, b.y0, b.x1, b.y1)
                        val quadList = q.toList().map { it.x.toFloat() to it.y.toFloat() }
                        if (OcriaGeometryAndOps.isJunk(txt, rd.conf) && !sym) {
                            regions += OcrRegionRecord(
                                status = OcrRegionStatus.UNREADABLE,
                                scriptGroup = OcriaGeometryAndOps.GROUPS[allGroups[i].coerceIn(0, 3)],
                                bboxPx = box,
                                quadPx = quadList,
                                text = txt,
                                confidence = rd.conf,
                                reason = "low_confidence_junk_filtered",
                            )
                            continue
                        }
                        if (allGroups[i] == OcrStrictScriptRouter.GROUP_WORLD &&
                            OcrConfidenceRoutingPolicy.hasMultiScriptChimeraToken(txt)
                        ) {
                            regions += OcrRegionRecord(
                                status = OcrRegionStatus.UNREADABLE,
                                scriptGroup = "world",
                                bboxPx = box,
                                quadPx = quadList,
                                text = txt,
                                confidence = rd.conf,
                                reason = "multi_script_chimera_filtered",
                            )
                            continue
                        }

                        val parts = txt.split(Regex("[\\s\\u00A0]+")).filter { it.isNotEmpty() }
                        val ct = allTransforms[i]
                        val exactSpans = rd.wordSpans.size == parts.size
                        val spans =
                            if (exactSpans) rd.wordSpans else WordAdvanceEstimator.estimateNormalizedSpans(parts)
                        val isApprox = !exactSpans
                        if (isApprox) approxWordCount++

                        val words = ArrayList<OcrWord>(parts.size)
                        parts.forEachIndexed { wi, pTxt ->
                            val (s0, s1) = spans[wi]
                            val (eff0, eff1) = if (flipped180) (1f - s1) to (1f - s0) else s0 to s1
                            val bbox = if (ct != null) {
                                val proj = OcriaGeometryAndOps.projectCropSpanToImageQuad(
                                    invHomography = ct.invHomography,
                                    rotated90Cw = ct.rotated90Cw,
                                    preRotW = ct.preRotW,
                                    preRotH = ct.preRotH,
                                    s0 = eff0,
                                    s1 = eff1,
                                    imgW = imgW,
                                    imgH = imgH,
                                )
                                OcrBoundingBox(proj.x0, proj.y0, proj.x1, proj.y1)
                            } else {
                                val wx0 = (b.x0 + eff0 * b.width).toInt()
                                val wx1 = (b.x0 + eff1 * b.width).toInt().coerceAtLeast(wx0 + 1)
                                OcrBoundingBox(wx0, b.y0.toInt(), wx1, b.y1.toInt().coerceAtLeast(b.y0.toInt() + 1))
                            }
                            words += OcrWord(text = pTxt, boundingBox = bbox, confidence = rd.conf)
                        }

                        val status = when {
                            routerOut.ambiguous.getOrNull(i) == true -> OcrRegionStatus.AMBIGUOUS_SCRIPT
                            rd.conf < 0.55f -> OcrRegionStatus.LOW_CONFIDENCE
                            else -> OcrRegionStatus.RECOGNIZED
                        }
                        regions += OcrRegionRecord(
                            status = status,
                            scriptGroup = OcriaGeometryAndOps.GROUPS[allGroups[i].coerceIn(0, 3)],
                            bboxPx = box,
                            quadPx = quadList,
                            text = txt,
                            confidence = rd.conf,
                            approximateWordCoords = isApprox,
                        )
                        ocrLines += OcriaRecognizedLine(
                            text = txt,
                            confidence = rd.conf,
                            group = OcriaGeometryAndOps.GROUPS[allGroups[i].coerceIn(0, 3)],
                            quad = q,
                            bbox = b,
                            words = words,
                            hypotheses = allHyps[i],
                            approximateWordCoords = isApprox,
                        )
                    }
                } finally {
                    // Explicitly release ALL grayscale recognition crops before entering LayoutNet!
                    mainGrayCrops.forEach { it.release() }
                }

                // Emit structured warnings for every missing/unsupported/ambiguous/approximate finding.
                if (missingWorldBoxes.isNotEmpty()) {
                    structuredWarnings += OcrWarning(
                        code = OcrWarningCode.MISSING_LANGUAGE_PACK,
                        severity = OcrWarningSeverity.WARNING,
                        pageNumber = pageNumber,
                        message = "${missingWorldBoxes.size} non-Latin region(s) skipped because World & Indian Language Pack is not installed.",
                        affectedRegions = missingWorldBoxes,
                        recoverable = true,
                        requiredPackId = OcrPackId.LANG_WORLD,
                    )
                }
                if (unsupportedCjkBoxes.isNotEmpty()) {
                    structuredWarnings += OcrWarning(
                        code = OcrWarningCode.MISSING_LANGUAGE_PACK,
                        severity = OcrWarningSeverity.WARNING,
                        pageNumber = pageNumber,
                        message = "${unsupportedCjkBoxes.size} CJK region(s) skipped because CJK Language Pack is not installed.",
                        affectedRegions = unsupportedCjkBoxes,
                        recoverable = true,
                        requiredPackId = OcrPackId.LANG_CJK,
                    )
                }
                if (unsupportedRtlBoxes.isNotEmpty()) {
                    structuredWarnings += OcrWarning(
                        code = OcrWarningCode.MISSING_LANGUAGE_PACK,
                        severity = OcrWarningSeverity.WARNING,
                        pageNumber = pageNumber,
                        message = "${unsupportedRtlBoxes.size} RTL region(s) skipped because RTL Language Pack is not installed.",
                        affectedRegions = unsupportedRtlBoxes,
                        recoverable = true,
                        requiredPackId = OcrPackId.LANG_RTL,
                    )
                }
                if (ambiguousBoxes.isNotEmpty()) {
                    structuredWarnings += OcrWarning(
                        code = OcrWarningCode.AMBIGUOUS_SCRIPT,
                        severity = OcrWarningSeverity.INFO,
                        pageNumber = pageNumber,
                        message = "${ambiguousBoxes.size} line(s) had ambiguous script routing on page $pageNumber.",
                        affectedRegions = ambiguousBoxes,
                        recoverable = false,
                    )
                }
                if (approxWordCount > 0) {
                    structuredWarnings += OcrWarning(
                        code = OcrWarningCode.APPROXIMATE_WORD_COORDS,
                        severity = OcrWarningSeverity.INFO,
                        pageNumber = pageNumber,
                        message = "$approxWordCount line(s) used glyph-advance-weighted word coordinates.",
                        recoverable = false,
                    )
                }

                ocrLines.sortWith(
                    compareBy<OcriaRecognizedLine> {
                        Math.rint(
                            OcriaGeometryAndOps.readingFrameTopLeft(
                                it.quad,
                                flipped180,
                                sideways,
                                imgW
                            ).second / 8.0
                        )
                    }.thenBy {
                        OcriaGeometryAndOps.readingFrameTopLeft(it.quad, flipped180, sideways, imgW).first
                    },
                )

                val allWords = ocrLines.flatMap { it.words }
                val meanConf = if (ocrLines.isEmpty()) null else ocrLines.map { it.confidence }.average().toFloat()

                // Stage 12-16: Optional LayoutNet + native C++17 TNMX E with checked Long memory guard
                val ptScale = 72f / dpi.coerceAtLeast(1f)
                val ptToPx = dpi.coerceAtLeast(1f) / 72f
                var tables = emptyList<StructuredTable>()
                var blocks = emptyList<StructuredBlock>()
                var usedLayoutNet = false
                var usedAxial = false

                val wantsLayout = runLayout && metaSnap.hasDocIntelligence && ocrLines.size >= 2 &&
                        ocrLines.sumOf { it.text.length } >= 20 &&
                        (runLayoutIf?.invoke(ocrLines, flipped180) != false)
                if (wantsLayout) {
                    checkCancelled(cancelled, checkpoint)
                    val rt = Runtime.getRuntime()
                    val heapFree = (rt.maxMemory() - (rt.totalMemory() - rt.freeMemory())).coerceAtLeast(0L)
                    val singlePassAllowed =
                        LayoutMemoryGuard.canExecuteLayoutSinglePass(ocrLines.size, availableRamMib, heapFree)
                    val windows =
                        if (!singlePassAllowed && ocrLines.size > OcrMemoryBudget.MAX_SINGLE_PASS_LAYOUT_UNITS) {
                            OcrMemoryBudget.partitionDenseLayoutUnits(ocrLines.size)
                        } else {
                            emptyList()
                        }
                    val allWindowsFit = windows.isNotEmpty() && windows.all { w ->
                        LayoutMemoryGuard.canExecuteLayoutSinglePass(
                            w.endIndexExclusive - w.startIndex,
                            availableRamMib,
                            heapFree,
                        )
                    }
                    if (!OcrMemoryBudget.canLoadLayoutModels(
                            true,
                            availableRamMib
                        ) || (!singlePassAllowed && !allWindowsFit)
                    ) {
                        structuredWarnings += OcrWarning(
                            code = OcrWarningCode.LAYOUT_MEMORY_GUARD,
                            severity = OcrWarningSeverity.WARNING,
                            pageNumber = pageNumber,
                            message = "LayoutNet skipped on page $pageNumber (${ocrLines.size} lines) to stay within RAM budget ($availableRamMib MiB free).",
                            recoverable = false,
                        )
                    } else {
                        try {
                            // Ensure LayoutNet sees upright image, rules, and boxes when the page was 180° flipped.
                            val layoutGray = if (flipped180) {
                                ByteArray(grayBytes.size) { idx -> grayBytes[grayBytes.lastIndex - idx] }
                            } else {
                                grayBytes
                            }
                            val layoutLines = if (flipped180) {
                                ocrLines.map { ln ->
                                    val b = ln.bbox
                                    ln.copy(bbox = OcriaBounds(imgW - b.x1, imgH - b.y1, imgW - b.x0, imgH - b.y0))
                                }
                            } else {
                                ocrLines
                            }
                            val layoutRules = if (flipped180) null else pageRules
                            if (singlePassAllowed) {
                                val layoutRes = runLayoutAndTables(
                                    mgr = mgr,
                                    grayBytes = layoutGray,
                                    imgW = imgW,
                                    imgH = imgH,
                                    ocrLines = layoutLines,
                                    dpi = dpi,
                                    ptScale = ptScale,
                                    ptToPx = ptToPx,
                                    pageNumber = pageNumber,
                                    precomputedRules = layoutRules,
                                    hasAxialHead = metaSnap.hasAxialHead,
                                    cancelled = cancelled,
                                    availableRamMib = availableRamMib,
                                    checkpoint = checkpoint,
                                )
                                tables = layoutRes.first
                                blocks = layoutRes.second
                                usedLayoutNet = true
                                usedAxial = layoutRes.third
                            } else {
                                val mergedTables = mutableListOf<StructuredTable>()
                                val mergedBlocks = mutableListOf<StructuredBlock>()
                                val seenBlockKeys = HashSet<String>()
                                var anyAxial = false
                                for (win in windows) {
                                    checkCancelled(cancelled, checkpoint)
                                    val subLines = layoutLines.subList(win.startIndex, win.endIndexExclusive)
                                    val winRes = runLayoutAndTables(
                                        mgr = mgr,
                                        grayBytes = layoutGray,
                                        imgW = imgW,
                                        imgH = imgH,
                                        ocrLines = subLines,
                                        dpi = dpi,
                                        ptScale = ptScale,
                                        ptToPx = ptToPx,
                                        pageNumber = pageNumber,
                                        precomputedRules = layoutRules,
                                        hasAxialHead = metaSnap.hasAxialHead,
                                        cancelled = cancelled,
                                        availableRamMib = availableRamMib,
                                        checkpoint = checkpoint,
                                    )
                                    if (winRes.third) anyAxial = true
                                    for (tbl in winRes.first) {
                                        val isDup = mergedTables.any { existing ->
                                            val eb = existing.bbox
                                            val tb = tbl.bbox
                                            if (eb != null && tb != null) {
                                                val ix0 = max(eb.left, tb.left)
                                                val iy0 = max(eb.top, tb.top)
                                                val ix1 = min(eb.right, tb.right)
                                                val iy1 = min(eb.bottom, tb.bottom)
                                                val inter = (ix1 - ix0).coerceAtLeast(0) * (iy1 - iy0).coerceAtLeast(0)
                                                val areaE =
                                                    (eb.right - eb.left).coerceAtLeast(1) * (eb.bottom - eb.top).coerceAtLeast(
                                                        1
                                                    )
                                                val areaT =
                                                    (tb.right - tb.left).coerceAtLeast(1) * (tb.bottom - tb.top).coerceAtLeast(
                                                        1
                                                    )
                                                val union = (areaE + areaT - inter).coerceAtLeast(1)
                                                inter.toFloat() / union.toFloat() >= 0.5f
                                            } else {
                                                existing.rows == tbl.rows
                                            }
                                        }
                                        if (!isDup) mergedTables += tbl
                                    }
                                    for (blk in winRes.second) {
                                        val key =
                                            "${blk.kind}|${blk.text.trim().lowercase().replace(Regex("\\s+"), " ")}"
                                        if (seenBlockKeys.add(key)) mergedBlocks += blk
                                    }
                                }
                                tables = mergedTables
                                blocks = mergedBlocks
                                usedLayoutNet = true
                                usedAxial = anyAxial
                            }
                            if (sequential) {
                                mgr.releaseStageAndPurge(OcrModelSlot.TABLENET)
                                mgr.releaseStageAndPurge(OcrModelSlot.AXIAL_TNMX)
                            }
                        } catch (cancelledEx: CancellationException) {
                            throw cancelledEx
                        } catch (layoutErr: Exception) {
                            Log.w(TAG, "LayoutNet/TNMX fallback: ${layoutErr.javaClass.simpleName}: ${layoutErr.message}")
                            structuredWarnings += OcrWarning(
                                code = OcrWarningCode.LAYOUTNET_UNAVAILABLE,
                                severity = OcrWarningSeverity.WARNING,
                                pageNumber = pageNumber,
                                message = "LayoutNet unavailable on page $pageNumber (${layoutErr.javaClass.simpleName}); geometric fallback used.",
                                recoverable = false,
                            )
                        }
                    }
                }

                val fullText = ocrLines.joinToString("\n") { it.text }
                OcriaPageResult(
                    words = allWords,
                    lines = ocrLines,
                    tables = tables,
                    blocks = blocks,
                    fullText = fullText,
                    meanConfidence = meanConf,
                    flipped180 = flipped180,
                    sideways = sideways,
                    groupShares = shares,
                    warnings = structuredWarnings.map { it.message },
                    usedLayoutNet = usedLayoutNet,
                    usedAxialHead = usedAxial,
                    structuredWarnings = structuredWarnings,
                    regions = regions,
                    routerObservations = routerObservations,
                    horizontalRuleCount = pageRules.h.size,
                    verticalRuleCount = pageRules.v.size,
                )
            }
        } finally {
            metaLease?.close()
            rgb.release()
            rgba.release()
        }
    }

    private fun loadMetadataSnapshot(snapshots: Map<OcrPackId, OcrPackGenerationSnapshot>): ModelMetadataSnapshot {
        val detMeta = readMeta("det.meta.json", OcrPackId.CORE_LATIN, snapshots)
        val latinMeta = readMeta("rec_latin.meta.json", OcrPackId.CORE_LATIN, snapshots)
        val latinCharset = readCharset("rec_latin.charset.json", OcrPackId.CORE_LATIN, snapshots)
        val (worldMeta, worldCharset) = loadOptionalPackMeta("rec_world", OcrPackId.LANG_WORLD, snapshots)
        val (cjkMeta, cjkCharset) = loadOptionalPackMeta("rec_cjk", OcrPackId.LANG_CJK, snapshots)
        val (rtlMeta, rtlCharset) = loadOptionalPackMeta("rec_rtl", OcrPackId.LANG_RTL, snapshots)
        val hasTable = resolveFile("tablenet_E_attn_ffn_int8_v152.onnx", OcrPackId.DOC_INTELLIGENCE, snapshots) != null
        val hasAxial =
            resolveFile("tablenet_axial_E_keep_heads_proj_v152.tnmx", OcrPackId.DOC_INTELLIGENCE, snapshots) != null
        // Require BOTH LayoutNet + matching Axial Head when declaring DOC_INTELLIGENCE ready.
        return ModelMetadataSnapshot(
            detThresh = detMeta.optDouble("thresh", 0.55).toFloat(),
            latinMeta = latinMeta,
            latinCharset = latinCharset,
            worldMeta = worldMeta,
            worldCharset = worldCharset,
            cjkMeta = cjkMeta,
            cjkCharset = cjkCharset,
            rtlMeta = rtlMeta,
            rtlCharset = rtlCharset,
            hasDocIntelligence = hasTable && hasAxial,
            hasAxialHead = hasAxial,
        )
    }

    /**
     * Runs LayoutNet + Axial Head (+ printed rule snapping) directly on already-recognized lines
     * from an orientation probe pass so rotated pages never pay a second det+router+rec pass.
     */
    fun attachLayoutToExistingResult(
        bitmap: Bitmap,
        existing: OcriaPageResult,
        pageNumber: Int,
        dpi: Float = 200f,
        cancelled: AtomicBoolean? = null,
        availableRamMib: Long,
        contextForThermal: Context? = null,
        checkpoint: (() -> Unit)? = null,
    ): OcriaPageResult {
        if (existing.lines.size < 2 || existing.lines.sumOf { it.text.length } < 20) return existing
        checkCancelled(cancelled, checkpoint)
        CvRuntime.requireAvailable()
        val imgW = bitmap.width
        val imgH = bitmap.height
        val rgba = Mat()
        val rgb = Mat()
        var metaLease: OcrPackLease? = null
        var snapshots: Map<OcrPackId, OcrPackGenerationSnapshot> = emptyMap()
        try {
            Utils.bitmapToMat(bitmap, rgba)
            Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
            rgba.release()
            val rgbBytes = ByteArray(imgW * imgH * 3)
            rgb.get(0, 0, rgbBytes)
            val grayBytes = OcriaGeometryAndOps.rgbBytesToGray(rgbBytes, imgW, imgH)
            val repo = packRepository
            if (repo != null) {
                val ids = buildSet {
                    add(OcrPackId.CORE_LATIN)
                    if (repo.isPackInstalled(OcrPackId.DOC_INTELLIGENCE, verifyHashes = false)) add(OcrPackId.DOC_INTELLIGENCE)
                }
                val (snaps, lease) = repo.acquireGenerationSnapshots(ids)
                snapshots = snaps
                metaLease = lease
            }
            val metaSnap = loadMetadataSnapshot(snapshots)
            if (!metaSnap.hasDocIntelligence) return existing
            val rt = Runtime.getRuntime()
            val heapFree = (rt.maxMemory() - (rt.totalMemory() - rt.freeMemory())).coerceAtLeast(0L)
            if (!OcrMemoryBudget.canLoadLayoutModels(true, availableRamMib) ||
                !LayoutMemoryGuard.canExecuteLayoutSinglePass(existing.lines.size, availableRamMib, heapFree)
            ) {
                return existing
            }
            val ptScale = 72f / dpi.coerceAtLeast(1f)
            val ptToPx = dpi.coerceAtLeast(1f) / 72f
            val layoutGray = if (existing.flipped180) {
                ByteArray(grayBytes.size) { idx -> grayBytes[grayBytes.lastIndex - idx] }
            } else grayBytes
            val layoutLines = if (existing.flipped180) {
                existing.lines.map { ln ->
                    val b = ln.bbox
                    ln.copy(bbox = OcriaBounds(imgW - b.x1, imgH - b.y1, imgW - b.x0, imgH - b.y0))
                }
            } else existing.lines
            return OcrBackendCoordinator.withSharedSession(
                modelsDir = modelsDir,
                sequentialStageRelease = sequentialStageRelease,
                packRepository = packRepository,
            ) { mgr ->
                contextForThermal?.let { ctx ->
                    runCatching {
                        mgr.bindThermalMonitor(ctx) {
                            com.veilframe.app.pdf.operations.OcrEngine.queryAvailableRamMib(ctx)
                        }
                    }
                }
                mgr.applyInitialThermalAwarePolicy(contextForThermal, availableRamMib)
                val sequential = mgr.prefersSequentialStageRelease(availableRamMib)
                try {
                    val (tables, blocks, usedAxial) = runLayoutAndTables(
                        mgr = mgr,
                        grayBytes = layoutGray,
                        imgW = imgW,
                        imgH = imgH,
                        ocrLines = layoutLines,
                        dpi = dpi,
                        ptScale = ptScale,
                        ptToPx = ptToPx,
                        pageNumber = pageNumber,
                        precomputedRules = null,
                        hasAxialHead = metaSnap.hasAxialHead,
                        cancelled = cancelled,
                        availableRamMib = availableRamMib,
                        checkpoint = checkpoint,
                    )
                    if (sequential) {
                        mgr.releaseStageAndPurge(OcrModelSlot.TABLENET)
                        mgr.releaseStageAndPurge(OcrModelSlot.AXIAL_TNMX)
                    }
                    existing.copy(
                        tables = tables,
                        blocks = blocks,
                        usedLayoutNet = true,
                        usedAxialHead = usedAxial,
                    )
                } catch (cancelledEx: CancellationException) {
                    throw cancelledEx
                } catch (layoutErr: Exception) {
                    Log.w(TAG, "LayoutNet/TNMX fallback (attach): ${layoutErr.javaClass.simpleName}: ${layoutErr.message}")
                    val w = OcrWarning(
                        code = OcrWarningCode.LAYOUTNET_UNAVAILABLE,
                        severity = OcrWarningSeverity.WARNING,
                        pageNumber = pageNumber,
                        message = "LayoutNet unavailable on page $pageNumber (${layoutErr.javaClass.simpleName}); geometric fallback used.",
                        recoverable = false,
                    )
                    existing.copy(
                        warnings = existing.warnings + w.message,
                        structuredWarnings = existing.structuredWarnings + w,
                    )
                }
            }
        } finally {
            metaLease?.close()
            rgb.release()
            rgba.release()
        }
    }

    private data class DetectorRunResult(
        val mainBoxes: List<OcriaQuad>,
        val faintBoxes: List<OcriaQuad>,
        val abortedSideways: Boolean = false,
    )

    private fun runDetector(
        mgr: OcrNativeOcriaSessionManager,
        rgb: Mat,
        imgW: Int,
        imgH: Int,
        detThresh: Float,
        cancelled: AtomicBoolean?,
        availableRamMib: Long,
        checkpoint: (() -> Unit)? = null,
        skipRecognitionIfSideways: Boolean = false,
    ): DetectorRunResult {
        fun detectAt(
            side: Int,
            sourceRgb: Mat = rgb,
            srcW: Int = imgW,
            srcH: Int = imgH
        ): Pair<OcriaDetectorOutput, Float> {
            checkCancelled(cancelled, checkpoint)
            val (tw, th) = OcriaGeometryAndOps.detectorTargetSize(srcW, srcH, side)
            val detIn = OcriaGeometryAndOps.buildDetectorInputMat(sourceRgb, tw, th)
            val outs = ArrayList<Mat>()
            try {
                mgr.forward(
                    slot = OcrModelSlot.DETECTOR,
                    inputs = mapOf("x" to detIn),
                    outputNames = listOf("prob"),
                    outputs = outs,
                    cancelled = cancelled,
                    availableRamMib = availableRamMib,
                    checkpoint = checkpoint,
                )
                val pMat = outs[0]
                val ph = pMat.size(2)
                val pw = pMat.size(3)
                val pArr = FloatArray(ph * pw)
                pMat.get(intArrayOf(0, 0, 0, 0), pArr)
                val detOut = OcriaGeometryAndOps.extractDetectorBoxes(
                    pmap = pArr,
                    ph = ph,
                    pw = pw,
                    tw = tw,
                    th = th,
                    imgW = srcW,
                    imgH = srcH,
                    thresh = detThresh,
                    extractFaint = profile.enhancedFaintSmall,
                )
                val scale = min(1f, side.toFloat() / max(srcW, srcH).coerceAtLeast(1).toFloat())
                return detOut to scale
            } finally {
                outs.forEach { it.release() }
                detIn.release()
            }
        }

        val (d1, s1) = detectAt(detLongSide)
        if (skipRecognitionIfSideways &&
            (OcriaGeometryAndOps.looksSideways(d1.mainBoxes) || OcriaGeometryAndOps.looksSidewaysDetectorGeometry(d1.mainBoxes))
        ) {
            return DetectorRunResult(d1.mainBoxes, emptyList(), abortedSideways = true)
        }
        var mainBoxes = d1.mainBoxes
        var faintBoxes = d1.faintBoxes

        if (profile.adaptiveMultiRes) {
            val newSide = OcriaGeometryAndOps.adaptiveScale(mainBoxes, s1, detLongSide, imgW, imgH)
            if (newSide != null) {
                val (d2, _) = detectAt(newSide)
                mainBoxes = OcriaGeometryAndOps.mergeScales(mainBoxes, d2.mainBoxes)
                if (d2.faintBoxes.isNotEmpty()) faintBoxes = d2.faintBoxes
            }
        }

        // Selective overlapping tile pass (bounded to max 4 tiles, high-res + sufficient RAM only)
        if (profile.overlappingTiling && OcriaGeometryAndOps.shouldRunOverlappingTiles(imgW, imgH, availableRamMib)) {
            val tiles = OcriaGeometryAndOps.computeDetectorTiles(imgW, imgH)
            val tiledMain = ArrayList<OcriaQuad>()
            val tiledFaint = ArrayList<OcriaQuad>()
            val tileLongSide = min(detLongSide, 1280)
            for (tile in tiles) {
                checkCancelled(cancelled, checkpoint)
                val roi = Mat(rgb, org.opencv.core.Rect(tile.x0, tile.y0, tile.width, tile.height))
                try {
                    val (dt, _) = detectAt(tileLongSide, sourceRgb = roi, srcW = tile.width, srcH = tile.height)
                    for (q in dt.mainBoxes) tiledMain += OcriaGeometryAndOps.offsetQuad(q, tile.x0, tile.y0)
                    for (q in dt.faintBoxes) tiledFaint += OcriaGeometryAndOps.offsetQuad(q, tile.x0, tile.y0)
                } finally {
                    roi.release()
                }
            }
            mainBoxes = OcriaGeometryAndOps.mergeTiledBoxes(mainBoxes, tiledMain)
            if (tiledFaint.isNotEmpty()) {
                faintBoxes = OcriaGeometryAndOps.mergeTiledBoxes(faintBoxes, tiledFaint)
                    .take(OcriaGeometryAndOps.FAINT_MAX_COUNT)
            }
        }
        return DetectorRunResult(mainBoxes, faintBoxes, abortedSideways = false)
    }

    private data class RouterRunResult(
        val groups: List<Int>,
        val flipped: Boolean,
        val shares: FloatArray,
        val orientShares: FloatArray,
        val ambiguous: BooleanArray,
        val conflicts: BooleanArray,
        val observations: List<OcrRouterLineObservation>,
    )

    private fun runRouter(
        mgr: OcrNativeOcriaSessionManager,
        grayCrops: List<Mat>,
        cancelled: AtomicBoolean?,
        availableRamMib: Long,
        checkpoint: (() -> Unit)? = null,
    ): RouterRunResult {
        val batchSize = 16
        val gpAll = ArrayList<FloatArray>(grayCrops.size)
        val opAll = ArrayList<FloatArray>(grayCrops.size)
        for (start in grayCrops.indices step batchSize) {
            checkCancelled(cancelled, checkpoint)
            val end = min(start + batchSize, grayCrops.size)
            val b = end - start
            val buf = FloatArray(b * OcriaGeometryAndOps.ROUTER_H * OcriaGeometryAndOps.ROUTER_W)
            for (i in 0 until b) {
                val cropArr = OcriaGeometryAndOps.prepRouterCrop(grayCrops[start + i])
                System.arraycopy(cropArr, 0, buf, i * cropArr.size, cropArr.size)
            }
            val inMat = Mat(intArrayOf(b, 1, OcriaGeometryAndOps.ROUTER_H, OcriaGeometryAndOps.ROUTER_W), CvType.CV_32F)
            val outs = ArrayList<Mat>()
            try {
                inMat.put(intArrayOf(0, 0, 0, 0), buf)
                mgr.forward(
                    slot = OcrModelSlot.ROUTER,
                    inputs = mapOf("x" to inMat),
                    outputNames = listOf("group", "flip"),
                    outputs = outs,
                    cancelled = cancelled,
                    availableRamMib = availableRamMib,
                    checkpoint = checkpoint,
                )
                val gArr = FloatArray(b * 4)
                outs[0].get(intArrayOf(0, 0), gArr)
                val fCols = outs[1].size(1)
                val fArr = FloatArray(b * fCols)
                outs[1].get(intArrayOf(0, 0), fArr)
                for (i in 0 until b) {
                    gpAll += OcriaGeometryAndOps.softmax(gArr.copyOfRange(i * 4, i * 4 + 4))
                    val pf = OcriaGeometryAndOps.softmax(fArr.copyOfRange(i * fCols, (i + 1) * fCols))
                    opAll += if (pf.size >= 4) pf else floatArrayOf(pf[0], 0f, pf[1], 0f)
                }
            } finally {
                outs.forEach { it.release() }
                inMat.release()
            }
        }

        val widths = DoubleArray(grayCrops.size) { grayCrops[it].cols().toDouble() }
        val heights = DoubleArray(grayCrops.size) { grayCrops[it].rows().toDouble() }
        val assigned = OcrStrictScriptRouter.assignGroups(gpAll, widths, heights)
        val wSum = max(widths.sum(), 1.0)
        val orient = FloatArray(4)
        val observations = ArrayList<OcrRouterLineObservation>(grayCrops.size)
        for (i in grayCrops.indices) {
            for (k in 0..3) orient[k] += ((opAll[i][k] * widths[i]) / wSum).toFloat()
            val conf = gpAll[i].maxOrNull() ?: 0f
            observations += OcrRouterLineObservation(
                shares = gpAll[i],
                areaPx = (widths[i] * heights[i]).toFloat(),
                confidence = conf,
            )
        }
        val flip = grayCrops.size >= 3 && orient[2] > 0.7f
        return RouterRunResult(
            assigned.groups,
            flip,
            assigned.shares,
            orient,
            assigned.ambiguous,
            assigned.conflicts,
            observations
        )
    }

    private data class DecodedRec(
        val text: String,
        val conf: Float,
        val wordSpans: List<Pair<Float, Float>>,
    )

    private fun runRecognizer(
        mgr: OcrNativeOcriaSessionManager,
        slot: OcrModelSlot,
        charset: List<String>,
        inputH: Int,
        xscale: Float,
        grayCrops: List<Mat>,
        routeGroup: String,
        cancelled: AtomicBoolean?,
        availableRamMib: Long,
        checkpoint: (() -> Unit)? = null,
        visualRtl: Boolean = false,
    ): List<DecodedRec> {
        if (grayCrops.isEmpty()) return emptyList()
        val prepped = grayCrops.map { OcriaGeometryAndOps.prepRecognizerLine(it, inputH, xscale, stride = 4) }
        val order = prepped.indices.sortedBy { prepped[it].second }
        val results = arrayOfNulls<DecodedRec>(grayCrops.size)

        var start = 0
        while (start < order.size) {
            checkCancelled(cancelled, checkpoint)
            // Bound batch size by the WIDEST line included (prevents 8x padding blowup when narrow and wide lines share a batch).
            val firstW = prepped[order[start]].second
            val maxBatch = OcrMemoryBudget.maxRecognitionBatch(firstW, availableRamMib).coerceAtMost(8)
            var end = start + 1
            while (end < order.size && (end - start) < maxBatch) {
                val candW = prepped[order[end]].second
                val candPad =
                    ((candW + OcriaGeometryAndOps.BUCKET_W - 1) / OcriaGeometryAndOps.BUCKET_W) * OcriaGeometryAndOps.BUCKET_W
                val allowedAtCand = OcrMemoryBudget.maxRecognitionBatch(candPad, availableRamMib).coerceAtMost(8)
                if ((end - start + 1) > allowedAtCand) break
                end++
            }
            val bIdx = order.subList(start, end)
            val b = bIdx.size
            val maxW = bIdx.maxOf { prepped[it].second }
            val wPad =
                ((maxW + OcriaGeometryAndOps.BUCKET_W - 1) / OcriaGeometryAndOps.BUCKET_W) * OcriaGeometryAndOps.BUCKET_W
            val xArr = FloatArray(b * inputH * wPad) { 1.0f }
            for (j in 0 until b) {
                val (lineBytes, lw) = prepped[bIdx[j]]
                val bOff = j * inputH * wPad
                for (r in 0 until inputH) {
                    val sOff = r * lw
                    val dOff = bOff + r * wPad
                    for (c in 0 until lw) {
                        xArr[dOff + c] = ((lineBytes[sOff + c].toInt() and 0xFF) / 127.5f) - 1.0f
                    }
                }
            }
            val inMat = Mat(intArrayOf(b, 1, inputH, wPad), CvType.CV_32F)
            val outs = ArrayList<Mat>()
            try {
                inMat.put(intArrayOf(0, 0, 0, 0), xArr)
                mgr.forward(
                    slot = slot,
                    inputs = mapOf("x" to inMat),
                    outputNames = listOf("ids", "conf"),
                    outputs = outs,
                    cancelled = cancelled,
                    availableRamMib = availableRamMib,
                    checkpoint = checkpoint,
                )
                val tAll = outs[0].size(1)
                val idsFlat = readMatAsIntArray(outs[0], b * tAll)
                val confFlat = FloatArray(b * tAll)
                outs[1].get(intArrayOf(0, 0), confFlat)
                val stride = (wPad / max(tAll, 1)).coerceAtLeast(1)

                for (j in 0 until b) {
                    val li = bIdx[j]
                    val lw = prepped[li].second
                    val idsSlice = idsFlat.copyOfRange(j * tAll, (j + 1) * tAll)
                    val confSlice = confFlat.copyOfRange(j * tAll, (j + 1) * tAll)
                    val (decoded, meanConf) = OcrConfidenceRoutingPolicy.decodeCtcSliced(
                        ids = idsSlice,
                        confidences = confSlice,
                        charset = charset,
                        scaledWidthPx = lw,
                        stride = stride,
                        routeGroup = routeGroup,
                        visualRtl = visualRtl,
                    )
                    val spans = OcriaGeometryAndOps.extractWordSpans(idsSlice, charset, lw, stride)
                    results[li] = DecodedRec(decoded, meanConf, spans)
                }
            } finally {
                outs.forEach { it.release() }
                inMat.release()
            }
            start = end
        }
        return results.map { it ?: DecodedRec("", 0f, emptyList()) }
    }

    private fun runLayoutAndTables(
        mgr: OcrNativeOcriaSessionManager,
        grayBytes: ByteArray,
        imgW: Int,
        imgH: Int,
        ocrLines: List<OcriaRecognizedLine>,
        dpi: Float,
        ptScale: Float,
        ptToPx: Float,
        pageNumber: Int,
        precomputedRules: OcriaRules?,
        hasAxialHead: Boolean,
        cancelled: AtomicBoolean?,
        availableRamMib: Long,
        checkpoint: (() -> Unit)? = null,
    ): Triple<List<StructuredTable>, List<StructuredBlock>, Boolean> {
        checkCancelled(cancelled, checkpoint)
        val wPt = imgW * ptScale
        val hPt = imgH * ptScale
        val units = ocrLines.map { ln ->
            val pb =
                floatArrayOf(ln.bbox.x0 * ptScale, ln.bbox.y0 * ptScale, ln.bbox.x1 * ptScale, ln.bbox.y1 * ptScale)
            OcriaLayoutUnit(bx = pb, pbox = pb, text = ln.text, h = max(pb[3] - pb[1], 1f))
        }
        val n = units.size
        val rules = precomputedRules ?: OcriaLayoutAndTableDecoder.detectRules(grayBytes, imgW, imgH, dpi / 72f)
        val featsArr = OcriaLayoutAndTableDecoder.buildUnitFeatures(units, wPt, hPt, rules)
        val pairfArr = OcriaLayoutAndTableDecoder.buildPairRuleFeatures(units, rules)
        val maskArr = ByteArray(n) { 1 }

        val side = OcriaLayoutAndTableDecoder.DEFAULT_IMG_SIDE
        val s = side.toFloat() / max(imgW, imgH).coerceAtLeast(1).toFloat()
        val tw = (imgW * s).toInt().coerceIn(8, side)
        val th = (imgH * s).toInt().coerceIn(8, side)
        val fullGrayMat = Mat(imgH, imgW, CvType.CV_8U)
        val smallGrayMat = Mat()
        val resizedBytes = ByteArray(tw * th)
        try {
            fullGrayMat.put(0, 0, grayBytes)
            Imgproc.resize(fullGrayMat, smallGrayMat, Size(tw.toDouble(), th.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
            smallGrayMat.get(0, 0, resizedBytes)
        } finally {
            fullGrayMat.release()
            smallGrayMat.release()
        }
        val (imgCanvas, boxesArr, validArr) = OcriaLayoutAndTableDecoder.buildLayoutImageInputs(
            resizedBytes, tw, th, imgW, imgH, units, dpi, side,
        )

        val featsMat = Mat(intArrayOf(1, n, OcriaLayoutAndTableDecoder.FEAT_DIM), CvType.CV_32F)
        val maskMat = Mat(intArrayOf(1, n), CvType.CV_8U)
        val pairfMat = Mat(intArrayOf(1, n, n, 2), CvType.CV_32F)
        val imgMat = Mat(intArrayOf(1, 1, side, side), CvType.CV_32F)
        val boxesMat = Mat(intArrayOf(1, n, 4), CvType.CV_32F)
        val validMat = Mat(intArrayOf(1, 2), CvType.CV_32F)
        val outs = ArrayList<Mat>()
        try {
            featsMat.put(intArrayOf(0, 0, 0), featsArr)
            maskMat.put(intArrayOf(0, 0), maskArr)
            pairfMat.put(intArrayOf(0, 0, 0, 0), pairfArr)
            imgMat.put(intArrayOf(0, 0, 0, 0), imgCanvas)
            boxesMat.put(intArrayOf(0, 0, 0), boxesArr)
            validMat.put(intArrayOf(0, 0), validArr)
            mgr.forward(
                slot = OcrModelSlot.TABLENET,
                inputs = mapOf(
                    "feats" to featsMat,
                    "mask" to maskMat,
                    "pairf" to pairfMat,
                    "image" to imgMat,
                    "boxes" to boxesMat,
                    "valid" to validMat,
                ),
                outputNames = listOf("node", "pair", "cls", "order", "x"),
                outputs = outs,
                cancelled = cancelled,
                availableRamMib = availableRamMib,
                layoutRequested = true,
                checkpoint = checkpoint,
            )
            checkCancelled(cancelled, checkpoint)
            val nodeArr = FloatArray(n * 2)
            outs[0].get(intArrayOf(0, 0, 0), nodeArr)
            val pairArr = FloatArray(5 * n * n)
            outs[1].get(intArrayOf(0, 0, 0, 0), pairArr)
            val clsArr = FloatArray(n * OcriaLayoutAndTableDecoder.BLOCK_CLASSES.size)
            outs[2].get(intArrayOf(0, 0, 0), clsArr)
            val orderArr = FloatArray(n * n)
            outs[3].get(intArrayOf(0, 0, 0), orderArr)
            val embDim = outs[4].size(2)
            val xArr = FloatArray(n * embDim)
            outs[4].get(intArrayOf(0, 0, 0), xArr)

            val axialFn: ((FloatArray, Int, Int) -> OcrAxialOutputs)? = if (hasAxialHead) {
                { gf, rows, cols ->
                    mgr.forwardAxial(
                        gf,
                        rows,
                        cols,
                        cancelled = cancelled,
                        availableRamMib = availableRamMib,
                        layoutRequested = true,
                        checkpoint = checkpoint
                    )
                }
            } else {
                null
            }

            val (decodedTables, usedAxial) = OcriaLayoutAndTableDecoder.decodeTablesFromLogits(
                units = units,
                nodeLogits = nodeArr,
                pairLogits = pairArr,
                xEmb = xArr,
                embDim = embDim,
                axialForward = axialFn,
                rules = rules,
                cancelled = cancelled,
                checkpoint = checkpoint,
            )
            val blocksRaw =
                OcriaLayoutAndTableDecoder.buildLayoutBlocks(units, pairArr, clsArr, orderArr, cancelled, checkpoint)
            val structTables = decodedTables.map { it.toStructuredTable(pageNumber, ptToPx, usedAxial) }
            val structBlocks = blocksRaw
                .filter { it.className != "Table" }
                .map { it.toStructuredBlock(ptToPx) }
            return Triple(structTables, structBlocks, usedAxial)
        } finally {
            outs.forEach { it.release() }
            listOf(featsMat, maskMat, pairfMat, imgMat, boxesMat, validMat).forEach { it.release() }
        }
    }

    private fun readMatAsIntArray(mat: Mat, count: Int): IntArray = when (mat.depth()) {
        CvType.CV_32S -> IntArray(count).also { mat.get(intArrayOf(0, 0), it) }
        CvType.CV_32F -> FloatArray(count).also { mat.get(intArrayOf(0, 0), it) }
            .let { f -> IntArray(count) { f[it].toInt() } }

        CvType.CV_64F -> DoubleArray(count).also { mat.get(intArrayOf(0, 0), it) }
            .let { d -> IntArray(count) { d[it].toInt() } }

        else -> {
            val f = Mat()
            try {
                mat.convertTo(f, CvType.CV_32S)
                IntArray(count).also { f.get(intArrayOf(0, 0), it) }
            } finally {
                f.release()
            }
        }
    }

    private fun checkCancelled(cancelled: AtomicBoolean?, checkpoint: (() -> Unit)? = null) {
        checkpoint?.invoke()
        if (cancelled?.get() == true) throw CancellationException("OCRia pipeline cancelled")
    }

    private fun resolveFile(
        name: String,
        packId: OcrPackId,
        snapshots: Map<OcrPackId, OcrPackGenerationSnapshot>,
    ): File? {
        val snap = snapshots[packId]
        val repo = packRepository
        if (snap != null && repo != null) {
            repo.artifactFileInSnapshot(snap, name)?.let { return it }
        }
        val fromRepo = repo?.artifactFile(packId, name)
        if (fromRepo != null && fromRepo.isFile && fromRepo.length() > 0L) return fromRepo
        val flat = File(modelsDir, name)
        return if (flat.isFile && flat.length() > 0L) flat else null
    }

    private fun readMeta(
        name: String,
        packId: OcrPackId,
        snapshots: Map<OcrPackId, OcrPackGenerationSnapshot>,
    ): JSONObject =
        JSONObject(requireNotNull(resolveFile(name, packId, snapshots)) { "Missing $name" }.readText(Charsets.UTF_8))

    private fun loadOptionalPackMeta(
        stem: String,
        packId: OcrPackId,
        snapshots: Map<OcrPackId, OcrPackGenerationSnapshot>,
    ): Pair<JSONObject?, List<String>?> = try {
        val meta = readMetaOrNull("$stem.meta.json", packId, snapshots)
        val charset = readCharsetOrNull("$stem.charset.json", packId, snapshots)
        if (meta != null && charset != null) meta to charset else null to null
    } catch (e: Exception) {
        Log.w(TAG, "Ignoring unreadable optional OCR pack metadata for $packId ($stem): ${e.message}")
        null to null
    }

    private fun readMetaOrNull(
        name: String,
        packId: OcrPackId,
        snapshots: Map<OcrPackId, OcrPackGenerationSnapshot>,
    ): JSONObject? = resolveFile(name, packId, snapshots)?.let { JSONObject(it.readText(Charsets.UTF_8)) }

    private fun readCharset(
        name: String,
        packId: OcrPackId,
        snapshots: Map<OcrPackId, OcrPackGenerationSnapshot>,
    ): List<String> = readCharsetOrNull(name, packId, snapshots) ?: error("Missing $name")

    private fun readCharsetOrNull(
        name: String,
        packId: OcrPackId,
        snapshots: Map<OcrPackId, OcrPackGenerationSnapshot>,
    ): List<String>? {
        val f = resolveFile(name, packId, snapshots) ?: return null
        val arr = JSONArray(f.readText(Charsets.UTF_8))
        return List(arr.length()) { arr.getString(it) }
    }

    companion object {
        private const val TAG = "OcriaEndToEndPipeline"

        /**
         * Probes whether a complete OCRia-nano-v1.5.2 core runtime is locally available
         * (either in modular [OcrPackRepository] — including bundled APK assets — or flat
         * debug-only `files/ocria_models/`). Requires BOTH LayoutNet and matching Axial Head
         * to report `hasDocIntelligence = true`.
         */
        fun probeAvailableAssets(context: Context): OcriaAssetsAvailability? {
            val repo = OcrBackendCoordinator.packRepository(context)
            val repoCore = repo.isPackInstalled(OcrPackId.CORE_LATIN, verifyHashes = false)
            if (repoCore) {
                return OcriaAssetsAvailability(
                    modelsDir = repo.rootDir,
                    packRepository = repo,
                    hasCore = true,
                    hasWorld = repo.isPackInstalled(OcrPackId.LANG_WORLD, verifyHashes = false),
                    hasDocIntelligence = repo.isPackInstalled(OcrPackId.DOC_INTELLIGENCE, verifyHashes = false),
                    hasCjk = repo.isPackInstalled(OcrPackId.LANG_CJK, verifyHashes = false),
                    hasRtl = repo.isPackInstalled(OcrPackId.LANG_RTL, verifyHashes = false),
                )
            }
            val flat = File(context.applicationContext.filesDir, "ocria_models")
            val coreFiles = listOf(
                "det.onnx", "det.meta.json", "router.onnx",
                "rec_latin.onnx", "rec_latin.charset.json", "rec_latin.meta.json",
            )
            if (flat.isDirectory && coreFiles.all { File(flat, it).let { f -> f.isFile && f.length() > 0L } }) {
                val hasWorld = listOf("rec_world.onnx", "rec_world.charset.json", "rec_world.meta.json")
                    .all { File(flat, it).let { f -> f.isFile && f.length() > 0L } }
                val hasCjk = listOf("rec_cjk.onnx", "rec_cjk.charset.json", "rec_cjk.meta.json")
                    .all { File(flat, it).let { f -> f.isFile && f.length() > 0L } }
                val hasRtl = listOf("rec_rtl.onnx", "rec_rtl.charset.json", "rec_rtl.meta.json")
                    .all { File(flat, it).let { f -> f.isFile && f.length() > 0L } }
                val hasDoc = listOf("tablenet_E_attn_ffn_int8_v152.onnx", "tablenet_axial_E_keep_heads_proj_v152.tnmx")
                    .all { File(flat, it).let { f -> f.isFile && f.length() > 0L } }
                return OcriaAssetsAvailability(
                    modelsDir = flat,
                    packRepository = null,
                    hasCore = true,
                    hasWorld = hasWorld,
                    hasDocIntelligence = hasDoc,
                    hasCjk = hasCjk,
                    hasRtl = hasRtl,
                )
            }
            return null
        }
    }
}
