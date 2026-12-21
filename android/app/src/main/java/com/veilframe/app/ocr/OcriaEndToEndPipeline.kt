package com.veilframe.app.ocr

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.veilframe.app.cv.core.CvRuntime
import com.veilframe.app.ocr.packs.OcrPackId
import com.veilframe.app.ocr.packs.OcrPackRepository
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
)

data class OcriaAssetsAvailability(
    val modelsDir: File,
    val packRepository: OcrPackRepository?,
    val hasCore: Boolean,
    val hasWorld: Boolean,
    val hasDocIntelligence: Boolean,
) {
    val isReadyForOcr: Boolean get() = hasCore
}

/**
 * Full end-to-end Android OCRia-nano-v1.5.2 pipeline executing on patched OpenCV 5.1.0
 * (`Dnn.ENGINE_OPENCV`) + native C++17 `libveilframe_ocria_axial.so` (`TNMX E`).
 *
 * Ports all 17 stages from `tools/ocria_pipeline/golden_ref/engine.py`:
 * 1. Detector (`det.onnx`) + adaptive fine pass + faint short-token recovery + gutter split
 * 2. Perspective quad rectification (`INTER_CUBIC` + `BORDER_REPLICATE`)
 * 3. Script & 180° orientation router (`router.onnx`)
 * 4. Width-bucketed CTC recognition (`rec_latin.onnx`, optional `rec_world.onnx`) with
 *    exact LiteParse `rec.rs:124` timestep slicing & confidence-aware alternate retry
 * 5. Multimodal LayoutNet (`tablenet_E_attn_ffn_int8_v152.onnx`) + native C++17 `TNMX E` axial head
 *
 * Never bundles restricted model weights inside git/APK; consumes either verified modular packs
 * via [OcrPackRepository] or a flat verified local dir (`files/ocria_models/`).
 */
class OcriaEndToEndPipeline(
    private val modelsDir: File,
    private val packRepository: OcrPackRepository? = null,
    private val profile: OcrProcessingProfile = OcrProcessingProfile.ACCURATE,
    private val detLongSide: Int = 1600,
    private val sequentialStageRelease: Boolean = true,
) {
    private val detMeta: JSONObject by lazy { readMeta("det.meta.json", OcrPackId.CORE_LATIN) }
    private val detThresh: Float by lazy { detMeta.optDouble("thresh", 0.55).toFloat() }
    private val latinMeta: JSONObject by lazy { readMeta("rec_latin.meta.json", OcrPackId.CORE_LATIN) }
    private val latinCharset: List<String> by lazy { readCharset("rec_latin.charset.json", OcrPackId.CORE_LATIN) }
    private val worldMeta: JSONObject? by lazy { readMetaOrNull("rec_world.meta.json", OcrPackId.LANG_WORLD) }
    private val worldCharset: List<String>? by lazy { readCharsetOrNull("rec_world.charset.json", OcrPackId.LANG_WORLD) }

    fun recognizePage(
        bitmap: Bitmap,
        pageNumber: Int,
        dpi: Float = 200f,
        runLayout: Boolean = true,
        cancelled: AtomicBoolean? = null,
        availableRamMib: Long = 2048L,
    ): OcriaPageResult {
        CvRuntime.requireAvailable()
        val imgW = bitmap.width
        val imgH = bitmap.height
        val rgba = Mat()
        val rgb = Mat()
        val warnings = mutableListOf<String>()
        try {
            Utils.bitmapToMat(bitmap, rgba)
            Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
            rgba.release()

            val rgbBytes = ByteArray(imgW * imgH * 3)
            rgb.get(0, 0, rgbBytes)
            val grayBytes = OcriaGeometryAndOps.rgbBytesToGray(rgbBytes, imgW, imgH)

            return OcrBackendCoordinator.withSharedSession(
                modelsDir = modelsDir,
                sequentialStageRelease = sequentialStageRelease,
                packRepository = packRepository,
            ) { mgr ->
                mgr.applyThreadPolicy(isLowThermalOrMemory = availableRamMib < 1200L)
                val sequential = mgr.prefersSequentialStageRelease(availableRamMib)

                // Stage 1-4: Detector (+ adaptive fine pass + faint recovery)
                val (rawMain, faintRaw) = runDetector(mgr, rgb, imgW, imgH, cancelled, availableRamMib)
                if (sequential) mgr.releaseStageAndPurge(OcrModelSlot.DETECTOR)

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
                    mainBounds.none { mb -> min(fb.x1, mb.x1) > max(fb.x0, mb.x0) && min(fb.y1, mb.y1) > max(fb.y0, mb.y0) }
                }

                if (mainBoxes.isEmpty()) {
                    warnings += "NO_OCR_TEXT_DETECTED: OCRia detector found zero text lines."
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
                        warnings = warnings,
                        usedLayoutNet = false,
                        usedAxialHead = false,
                    )
                }

                // Stage 5: Quad crop + grayscale conversion
                val mainRgbCrops = ArrayList<Mat>(mainBoxes.size)
                val mainGrayCrops = ArrayList<Mat>(mainBoxes.size)
                try {
                    for (q in mainBoxes) {
                        val c = OcriaGeometryAndOps.cropQuad(rgb, q)
                        mainRgbCrops += c
                        mainGrayCrops += OcriaGeometryAndOps.cropToGrayMat(c)
                    }

                    // Stage 6: Router (group shares + 180° orientation vote)
                    val (groupsInit, flipped180, shares, _) = runRouter(mgr, mainGrayCrops, cancelled, availableRamMib)
                    if (sequential) mgr.releaseStageAndPurge(OcrModelSlot.ROUTER)

                    if (flipped180) {
                        for (i in mainGrayCrops.indices) {
                            val r = Mat()
                            Core.rotate(mainGrayCrops[i], r, Core.ROTATE_180)
                            mainGrayCrops[i].release()
                            mainGrayCrops[i] = r
                        }
                    }

                    val enabledGroups = buildSet {
                        add("latin")
                        if (hasWorldRecognizer()) add("world")
                    }
                    warnings += OcrConfidenceRoutingPolicy.detectUnsupportedScriptsFromRouter(shares, enabledGroups)

                    val groups = groupsInit.toMutableList()
                    val recResults = arrayOfNulls<DecodedRec>(mainGrayCrops.size)
                    val hypothesesByLine = Array(mainGrayCrops.size) { ArrayList<OcrTextHypothesis>() }

                    // Stage 7a: Primary Latin recognizer pass
                    val latinIndices = groups.indices.filter { groups[it] == 0 || !hasWorldRecognizer() }
                    if (latinIndices.isNotEmpty()) {
                        val inputH = latinMeta.optInt("input_h", 48)
                        val xscale = latinMeta.optDouble("xscale", 1.0).toFloat()
                        val res = runRecognizer(
                            mgr, OcrModelSlot.REC_LATIN, latinCharset, inputH, xscale,
                            latinIndices.map { mainGrayCrops[it] }, "latin", cancelled, availableRamMib,
                        )
                        if (sequential) mgr.releaseStageAndPurge(OcrModelSlot.REC_LATIN)
                        latinIndices.forEachIndexed { pos, lineIdx ->
                            recResults[lineIdx] = res[pos]
                            groups[lineIdx] = 0
                            hypothesesByLine[lineIdx] += OcrTextHypothesis(
                                text = res[pos].text,
                                confidence = res[pos].conf,
                                source = "ocria_v152",
                                pageNumber = pageNumber,
                                routeGroup = "latin",
                            )
                        }
                    }

                    // Stage 7b: World recognizer pass (routed lines + conservative retry candidates)
                    if (hasWorldRecognizer()) {
                        val wc = worldCharset!!
                        val wm = worldMeta!!
                        val wH = wm.optInt("input_h", 48)
                        val wXs = wm.optDouble("xscale", 1.0).toFloat()
                        // Match golden_ref/engine.py: only retry Latin lines with `rec_world` when
                        // the router actually sees meaningful world-script evidence on the page.
                        val retryCandidates = ArrayList<Int>()
                        if (shares[3] >= 0.15f) {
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
                                    routerWorldShare = shares[3],
                                )
                                if (decision.shouldRetry && decision.targetGroup == "world") {
                                    retryCandidates += i
                                }
                            }
                        }
                        val directWorld = groups.indices.filter { groups[it] != 0 && recResults[it] == null }
                        val allWorld = (directWorld + retryCandidates).distinct()
                        if (allWorld.isNotEmpty()) {
                            val wRes = runRecognizer(
                                mgr, OcrModelSlot.REC_WORLD, wc, wH, wXs,
                                allWorld.map { mainGrayCrops[it] }, "world", cancelled, availableRamMib,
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
                                    reason = "alternate_retry",
                                )
                                val existing = recResults[lineIdx]
                                if (existing == null) {
                                    recResults[lineIdx] = alt
                                    groups[lineIdx] = 3
                                    hypothesesByLine[lineIdx] += altHyp
                                } else {
                                    val primHyp = hypothesesByLine[lineIdx].first()
                                    val sel = OcrConfidenceRoutingPolicy.selectPreferredLine(primHyp, altHyp, profile)
                                    hypothesesByLine[lineIdx].clear()
                                    hypothesesByLine[lineIdx].addAll(sel.allHypotheses)
                                    if (sel.swappedToAlternate) {
                                        recResults[lineIdx] = alt
                                        groups[lineIdx] = 3
                                    }
                                }
                            }
                        }
                    }

                    // Stage 7c: Faint short-token recovery (dominant recognizer, no router)
                    val allBoxes = ArrayList(mainBoxes)
                    val allGroups = ArrayList(groups)
                    val allRec = ArrayList<DecodedRec?>(recResults.toList())
                    val allHyps = ArrayList<List<OcrTextHypothesis>>(hypothesesByLine.map { it.toList() })
                    val isFaintFlag = MutableList(mainBoxes.size) { false }
                    val domGi = OcriaGeometryAndOps.majorityGroup(groups)
                    if (faintBoxes.isNotEmpty() && !flipped180) {
                        val fGrays = faintBoxes.map { fq ->
                            val c = OcriaGeometryAndOps.cropQuad(rgb, fq)
                            try { OcriaGeometryAndOps.cropToGrayMat(c) } finally { c.release() }
                        }
                        try {
                            val useWorld = domGi == 3 && hasWorldRecognizer()
                            val slot = if (useWorld) OcrModelSlot.REC_WORLD else OcrModelSlot.REC_LATIN
                            val cs = if (useWorld) worldCharset!! else latinCharset
                            val meta = if (useWorld) worldMeta!! else latinMeta
                            val fRes = runRecognizer(
                                mgr, slot, cs, meta.optInt("input_h", 48), meta.optDouble("xscale", 1.0).toFloat(),
                                fGrays, if (useWorld) "world" else "latin", cancelled, availableRamMib,
                            )
                            if (sequential) mgr.releaseStageAndPurge(slot)
                            for (fi in faintBoxes.indices) {
                                val rd = fRes[fi]
                                if ((rd.conf >= 0.9f && OcriaGeometryAndOps.isShortToken(rd.text)) ||
                                    OcriaGeometryAndOps.isTableSymbol(rd.text, rd.conf)
                                ) {
                                    allBoxes += faintBoxes[fi]
                                    allGroups += if (useWorld) 3 else 0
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
                                    isFaintFlag += true
                                }
                            }
                        } finally {
                            fGrays.forEach { it.release() }
                        }
                    }

                    // Stage 9-10: Build reading-order lines & word bounding boxes
                    val sideways = OcriaGeometryAndOps.looksSideways(mainBoxes)
                    val ocrLines = ArrayList<OcriaRecognizedLine>()
                    for (i in allBoxes.indices) {
                        val rd = allRec[i] ?: continue
                        val txt = rd.text.trim()
                        if (txt.isEmpty()) continue
                        val sym = OcriaGeometryAndOps.isTableSymbol(txt, rd.conf)
                        if (OcriaGeometryAndOps.isJunk(txt, rd.conf) && !sym) continue
                        val q = allBoxes[i]
                        val b = OcriaGeometryAndOps.boundsOfQuad(q)
                        val parts = txt.split(Regex("\\s+")).filter { it.isNotEmpty() }
                        val words = ArrayList<OcrWord>(parts.size)
                        if (rd.wordSpans.size == parts.size) {
                            parts.forEachIndexed { wi, pTxt ->
                                val (s0, s1) = rd.wordSpans[wi]
                                val wx0 = (b.x0 + s0 * b.width).toInt()
                                val wx1 = (b.x0 + s1 * b.width).toInt().coerceAtLeast(wx0 + 1)
                                words += OcrWord(
                                    text = pTxt,
                                    boundingBox = OcrBoundingBox(wx0, b.y0.toInt(), wx1, b.y1.toInt().coerceAtLeast(b.y0.toInt() + 1)),
                                    confidence = rd.conf,
                                )
                            }
                        } else {
                            // Even proportional split fallback when CTC spans count differs after NFC cleanup
                            val step = b.width / max(parts.size, 1).toFloat()
                            parts.forEachIndexed { wi, pTxt ->
                                val wx0 = (b.x0 + wi * step).toInt()
                                val wx1 = (b.x0 + (wi + 1) * step).toInt().coerceAtLeast(wx0 + 1)
                                words += OcrWord(
                                    text = pTxt,
                                    boundingBox = OcrBoundingBox(wx0, b.y0.toInt(), wx1, b.y1.toInt().coerceAtLeast(b.y0.toInt() + 1)),
                                    confidence = rd.conf,
                                )
                            }
                        }
                        ocrLines += OcriaRecognizedLine(
                            text = txt,
                            confidence = rd.conf,
                            group = OcriaGeometryAndOps.GROUPS[allGroups[i].coerceIn(0, 3)],
                            quad = q,
                            bbox = b,
                            words = words,
                            hypotheses = allHyps[i],
                        )
                    }

                    ocrLines.sortWith(
                        compareBy<OcriaRecognizedLine> {
                            Math.rint(OcriaGeometryAndOps.readingFrameTopLeft(it.quad, flipped180, sideways, imgW).second / 8.0)
                        }.thenBy {
                            OcriaGeometryAndOps.readingFrameTopLeft(it.quad, flipped180, sideways, imgW).first
                        }
                    )

                    val allWords = ocrLines.flatMap { it.words }
                    val meanConf = if (ocrLines.isEmpty()) null else ocrLines.map { it.confidence }.average().toFloat()

                    // Stage 12-16: Optional LayoutNet + native C++17 TNMX E axial head
                    val ptScale = 72f / dpi.coerceAtLeast(1f)
                    val ptToPx = dpi.coerceAtLeast(1f) / 72f
                    var tables = emptyList<StructuredTable>()
                    var blocks = emptyList<StructuredBlock>()
                    var usedLayoutNet = false
                    var usedAxial = false

                    val canLayout = runLayout && hasDocIntelligence() && ocrLines.size >= 2 &&
                        ocrLines.sumOf { it.text.length } >= 20 &&
                        OcrMemoryBudget.canLoadLayoutModels(true, availableRamMib)
                    if (canLayout) {
                        try {
                            val layoutRes = runLayoutAndTables(
                                mgr = mgr,
                                grayBytes = grayBytes,
                                imgW = imgW,
                                imgH = imgH,
                                ocrLines = ocrLines,
                                dpi = dpi,
                                ptScale = ptScale,
                                ptToPx = ptToPx,
                                pageNumber = pageNumber,
                                precomputedRules = pageRules,
                                cancelled = cancelled,
                                availableRamMib = availableRamMib,
                            )
                            tables = layoutRes.first
                            blocks = layoutRes.second
                            usedLayoutNet = true
                            usedAxial = layoutRes.third
                            if (sequential) {
                                mgr.releaseStageAndPurge(OcrModelSlot.TABLENET)
                                mgr.releaseStageAndPurge(OcrModelSlot.AXIAL_TNMX)
                            }
                        } catch (cancelledEx: CancellationException) {
                            throw cancelledEx
                        } catch (layoutErr: Throwable) {
                            Log.w(TAG, "LayoutNet/TNMX fallback to text lines: ${layoutErr.message}", layoutErr)
                            warnings += "LAYOUTNET_UNAVAILABLE: ${layoutErr.message}"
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
                        warnings = warnings,
                        usedLayoutNet = usedLayoutNet,
                        usedAxialHead = usedAxial,
                    )
                } finally {
                    mainRgbCrops.forEach { it.release() }
                    mainGrayCrops.forEach { it.release() }
                }
            }
        } finally {
            rgb.release()
            rgba.release()
        }
    }

    private fun runDetector(
        mgr: OcrNativeOcriaSessionManager,
        rgb: Mat,
        imgW: Int,
        imgH: Int,
        cancelled: AtomicBoolean?,
        availableRamMib: Long,
    ): Pair<List<OcriaQuad>, List<OcriaQuad>> {
        fun detectAt(side: Int): Pair<OcriaDetectorOutput, Float> {
            val (tw, th) = OcriaGeometryAndOps.detectorTargetSize(imgW, imgH, side)
            val detIn = OcriaGeometryAndOps.buildDetectorInputMat(rgb, tw, th)
            val outs = ArrayList<Mat>()
            try {
                mgr.forward(
                    slot = OcrModelSlot.DETECTOR,
                    inputs = mapOf("x" to detIn),
                    outputNames = listOf("prob"),
                    outputs = outs,
                    cancelled = cancelled,
                    availableRamMib = availableRamMib,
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
                    imgW = imgW,
                    imgH = imgH,
                    thresh = detThresh,
                    extractFaint = profile.enhancedFaintSmall,
                )
                val scale = min(1f, side.toFloat() / max(imgW, imgH).coerceAtLeast(1).toFloat())
                return detOut to scale
            } finally {
                outs.forEach { it.release() }
                detIn.release()
            }
        }

        val (d1, s1) = detectAt(detLongSide)
        if (!profile.adaptiveMultiRes) return d1.mainBoxes to d1.faintBoxes
        val newSide = OcriaGeometryAndOps.adaptiveScale(d1.mainBoxes, s1, detLongSide, imgW, imgH) ?: return d1.mainBoxes to d1.faintBoxes
        val (d2, _) = detectAt(newSide)
        return OcriaGeometryAndOps.mergeScales(d1.mainBoxes, d2.mainBoxes) to (d2.faintBoxes.ifEmpty { d1.faintBoxes })
    }

    private data class RouterRunResult(
        val groups: List<Int>,
        val flipped: Boolean,
        val shares: FloatArray,
        val orientShares: FloatArray,
    )

    private fun runRouter(
        mgr: OcrNativeOcriaSessionManager,
        grayCrops: List<Mat>,
        cancelled: AtomicBoolean?,
        availableRamMib: Long,
    ): RouterRunResult {
        val batchSize = 16
        val gpAll = ArrayList<FloatArray>(grayCrops.size)
        val opAll = ArrayList<FloatArray>(grayCrops.size)
        for (start in grayCrops.indices step batchSize) {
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
        val wSum = max(widths.sum(), 1.0)
        val share = FloatArray(4)
        val orient = FloatArray(4)
        for (i in grayCrops.indices) {
            for (k in 0..3) {
                share[k] += ((gpAll[i][k] * widths[i]) / wSum).toFloat()
                orient[k] += ((opAll[i][k] * widths[i]) / wSum).toFloat()
            }
        }
        var dom = (0..3).maxBy { share[it] }
        if (dom != 0 && share[dom] <= 0.65f) dom = 0

        val groups = ArrayList<Int>(grayCrops.size)
        for (i in grayCrops.indices) {
            val p = gpAll[i]
            val own = (0..3).maxBy { p[it] }
            val pmax = p[own]
            val ch = grayCrops[i].rows()
            val cw = grayCrops[i].cols()
            groups += if (own != dom && pmax > 0.9f && cw >= 4f * max(ch, 1)) own else dom
        }
        val flip = grayCrops.size >= 3 && orient[2] > 0.7f
        return RouterRunResult(groups, flip, share, orient)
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
    ): List<DecodedRec> {
        if (grayCrops.isEmpty()) return emptyList()
        val prepped = grayCrops.map { OcriaGeometryAndOps.prepRecognizerLine(it, inputH, xscale, stride = 4) }
        val order = prepped.indices.sortedBy { prepped[it].second }
        val results = arrayOfNulls<DecodedRec>(grayCrops.size)
        val batchSize = 8 // mobile RAM budget safe

        for (start in order.indices step batchSize) {
            val end = min(start + batchSize, order.size)
            val bIdx = order.subList(start, end)
            val b = bIdx.size
            val maxW = bIdx.maxOf { prepped[it].second }
            val wPad = ((maxW + OcriaGeometryAndOps.BUCKET_W - 1) / OcriaGeometryAndOps.BUCKET_W) * OcriaGeometryAndOps.BUCKET_W
            val xArr = FloatArray(b * inputH * wPad) { 1.0f } // white pad (+1.0)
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
                    )
                    val spans = OcriaGeometryAndOps.extractWordSpans(idsSlice, charset, lw, stride)
                    results[li] = DecodedRec(decoded, meanConf, spans)
                }
            } finally {
                outs.forEach { it.release() }
                inMat.release()
            }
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
        precomputedRules: OcriaRules? = null,
        cancelled: AtomicBoolean?,
        availableRamMib: Long,
    ): Triple<List<StructuredTable>, List<StructuredBlock>, Boolean> {
        val wPt = imgW * ptScale
        val hPt = imgH * ptScale
        val units = ocrLines.map { ln ->
            val pb = floatArrayOf(ln.bbox.x0 * ptScale, ln.bbox.y0 * ptScale, ln.bbox.x1 * ptScale, ln.bbox.y1 * ptScale)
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
            )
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

            val hasAxial = resolveFile("tablenet_axial_E_keep_heads_proj_v152.tnmx", OcrPackId.DOC_INTELLIGENCE) != null
            val axialFn: ((FloatArray, Int, Int) -> OcrAxialOutputs)? = if (hasAxial) {
                { gf, rows, cols ->
                    mgr.forwardAxial(gf, rows, cols, cancelled = cancelled, availableRamMib = availableRamMib, layoutRequested = true)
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
            )
            val blocksRaw = OcriaLayoutAndTableDecoder.buildLayoutBlocks(units, pairArr, clsArr, orderArr)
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
        CvType.CV_32F -> FloatArray(count).also { mat.get(intArrayOf(0, 0), it) }.let { f -> IntArray(count) { f[it].toInt() } }
        CvType.CV_64F -> DoubleArray(count).also { mat.get(intArrayOf(0, 0), it) }.let { d -> IntArray(count) { d[it].toInt() } }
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

    private fun resolveFile(name: String, packId: OcrPackId): File? {
        val fromRepo = packRepository?.artifactFile(packId, name)
        if (fromRepo != null && fromRepo.isFile && fromRepo.length() > 0L) return fromRepo
        val flat = File(modelsDir, name)
        return if (flat.isFile && flat.length() > 0L) flat else null
    }

    private fun hasWorldRecognizer(): Boolean =
        resolveFile("rec_world.onnx", OcrPackId.LANG_WORLD) != null && worldCharset != null && worldMeta != null

    private fun hasDocIntelligence(): Boolean =
        resolveFile("tablenet_E_attn_ffn_int8_v152.onnx", OcrPackId.DOC_INTELLIGENCE) != null

    private fun readMeta(name: String, packId: OcrPackId): JSONObject =
        JSONObject(requireNotNull(resolveFile(name, packId)) { "Missing $name" }.readText(Charsets.UTF_8))

    private fun readMetaOrNull(name: String, packId: OcrPackId): JSONObject? =
        resolveFile(name, packId)?.let { JSONObject(it.readText(Charsets.UTF_8)) }

    private fun readCharset(name: String, packId: OcrPackId): List<String> =
        readCharsetOrNull(name, packId) ?: error("Missing $name")

    private fun readCharsetOrNull(name: String, packId: OcrPackId): List<String>? {
        val f = resolveFile(name, packId) ?: return null
        val arr = JSONArray(f.readText(Charsets.UTF_8))
        return List(arr.length()) { arr.getString(it) }
    }

    companion object {
        private const val TAG = "OcriaEndToEndPipeline"

        /**
         * Probes whether a complete verified OCRia-nano-v1.5.2 core runtime is locally available
         * (either in modular [OcrPackRepository] or flat `files/ocria_models/` engineering dir).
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
                val hasDoc = File(flat, "tablenet_E_attn_ffn_int8_v152.onnx").let { it.isFile && it.length() > 0L }
                return OcriaAssetsAvailability(
                    modelsDir = flat,
                    packRepository = null,
                    hasCore = true,
                    hasWorld = hasWorld,
                    hasDocIntelligence = hasDoc,
                )
            }
            return null
        }
    }
}
