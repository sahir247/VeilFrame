package com.veilframe.app.cv.geometry

import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.geometry.Geometry as CvGeometry
import org.opencv.imgproc.Imgproc

/**
 * QuadDetector — finds the document quadrilateral in a photograph.
 *
 * Pipeline (as specified in the VeilFrame CV plan):
 *   downscale → grayscale → Gaussian blur → Canny → contours →
 *   polygon approximation → largest plausible quadrilateral
 *
 * Detection runs on a working image (~1280–1600 px) for speed and stable
 * contour behaviour; returned corners are already in SOURCE coordinates.
 */
object QuadDetector {

    operator fun invoke(): QuadDetector = this

    data class Detection(
        /** TL, TR, BR, BL in SOURCE-image coordinates (already scaled back). */
        val corners: List<Point>,
        /** Quad area / image area, 0..1. */
        val coverage: Double,
        /** Heuristic 0..1: quad shape regularity + edge support. */
        val confidence: Double,
        /** Ratio such that SOURCE = working × workingScale (info only — corners
         *  are already source coordinates; do NOT rescale them again). */
        val workingScale: Double,
    )

    /**
     * Detects the dominant document-like quad.
     * Returns null when no plausible quadrilateral exists.
     */
    fun detect(
        source: Mat,
        workingMaxEdge: Int = 1280,
        minCoverage: Double = 0.08,
        cannyLow: Double = 40.0,
        cannyHigh: Double = 140.0,
        context: com.veilframe.app.cv.core.CvContext? = null,
    ): Detection? = detectWithBuffers(
        source = source,
        blurredMat = null,
        edgesMat = null,
        workingMaxEdge = workingMaxEdge,
        minCoverage = minCoverage,
        cannyLow = cannyLow,
        cannyHigh = cannyHigh,
        context = context,
    )

    /**
     * Detects the dominant document-like quad using optional pre-allocated buffers.
     * When [blurredMat] and [edgesMat] are provided, intermediate Mat allocations are eliminated.
     */
    fun detectWithBuffers(
        source: Mat,
        blurredMat: Mat? = null,
        edgesMat: Mat? = null,
        workingMaxEdge: Int = 1280,
        minCoverage: Double = 0.08,
        cannyLow: Double = 40.0,
        cannyHigh: Double = 140.0,
        context: com.veilframe.app.cv.core.CvContext? = null,
    ): Detection? {
        com.veilframe.app.cv.core.CvContracts.requireNonEmpty(source, "source")
        com.veilframe.app.cv.core.CvContracts.requirePositive(workingMaxEdge, "workingMaxEdge")
        com.veilframe.app.cv.core.CvContracts.requireInRange(minCoverage, 0.0, 1.0, "minCoverage")
        com.veilframe.app.cv.core.CvContracts.requireNonNegative(cannyLow, "cannyLow")
        com.veilframe.app.cv.core.CvContracts.requirePositive(cannyHigh, "cannyHigh")
        require(cannyHigh >= cannyLow) { "cannyHigh ($cannyHigh) must be >= cannyLow ($cannyLow)" }

        context?.ensureActive() // B6: checkpoint before the heavy stage chain
        val isAlreadyWorkingRes = maxOf(source.cols(), source.rows()) <= workingMaxEdge
        val working = if (isAlreadyWorkingRes) source else workingImage(source, workingMaxEdge)
        val scale = source.cols().toDouble() / working.cols()

        val isWorkingGray = working.channels() == 1
        val gray = if (isWorkingGray) working else Mat()
        val blurred = blurredMat ?: Mat()
        val edges = edgesMat ?: Mat()
        val contours = ArrayList<MatOfPoint>()
        try {
            if (!isWorkingGray) {
                Imgproc.cvtColor(working, gray, grayCode(working))
            }
            Imgproc.GaussianBlur(gray, blurred, Size(5.0, 5.0), 0.0)
            Imgproc.Canny(blurred, edges, cannyLow, cannyHigh)
            // Close small gaps in the document border before contouring.
            val closeKernel = Mat.ones(3, 3, CvType8u)
            Imgproc.morphologyEx(edges, edges, Imgproc.MORPH_CLOSE, closeKernel)
            closeKernel.release()
            val hierarchy = Mat()
            try {
                Imgproc.findContours(edges, contours, hierarchy, Imgproc.RETR_LIST, Imgproc.CHAIN_APPROX_SIMPLE)
            } finally {
                hierarchy.release()
            }

            val workingArea = working.rows().toDouble() * working.cols()
            var best: Detection? = null

            // Sort contours descending by area to check the most prominent document candidates first
            val sortedContours = contours.sortedByDescending { CvGeometry.contourArea(it) }

            for (contour in sortedContours) {
                // B6: noisy frames yield thousands of contours; stay cancellable.
                context?.ensureActive()
                val contourArea = CvGeometry.contourArea(contour)
                if (contourArea < workingArea * minCoverage) continue

                val contourPts = contour.toList()

                // Cascade 1: FairScan ContourOrientation (dominant side orientation fitting & line intersection)
                var candidatePoints: List<Point>? = ContourOrientation.findQuadFromContourOrientation(contourPts)
                if (candidatePoints != null && (!Geometry.isValidQuad(candidatePoints) || !isInsideWorking(candidatePoints, working.cols(), working.rows()))) {
                    candidatePoints = null
                }

                // Cascade 2: Multi-epsilon approxPolyDP
                if (candidatePoints == null) {
                    val contour2f = MatOfPoint2f(*contourPts.toTypedArray())
                    val arcLen = CvGeometry.arcLength(contour2f, true)
                    for (epsRatio in doubleArrayOf(0.02, 0.015, 0.03, 0.04)) {
                        val approx = MatOfPoint2f()
                        CvGeometry.approxPolyDP(contour2f, approx, epsRatio * arcLen, true)
                        val pts = approx.toList()
                        approx.release()
                        if (pts.size == 4) {
                            val approxMat = MatOfPoint(*pts.toTypedArray())
                            val isConvex = CvGeometry.isContourConvex(approxMat)
                            approxMat.release()
                            if (isConvex && Geometry.isValidQuad(pts) && isInsideWorking(pts, working.cols(), working.rows())) {
                                candidatePoints = pts
                                break
                            }
                        }
                    }
                    contour2f.release()
                }

                // Cascade 3: MinAreaRect bounding quad fallback for high-coverage contours
                if (candidatePoints == null && contourArea > workingArea * 0.15) {
                    val minRect = MinAreaRect.minAreaRect(contourPts, working.cols(), working.rows())
                    if (minRect != null && minRect.size == 4 && Geometry.isValidQuad(minRect)) {
                        candidatePoints = minRect
                    }
                }

                if (candidatePoints == null || candidatePoints.size != 4) continue

                val ordered = Geometry.ordered(candidatePoints)
                val area = Geometry.quadArea(ordered)
                val coverage = area / workingArea
                // Reject quads covering > 98% of the frame (camera frame border contours)
                if (coverage > 0.98 || coverage < minCoverage) continue

                val confidence = shapeConfidence(ordered, area)
                val candidate = Detection(
                    corners = Geometry.scalePoints(ordered, scale),
                    coverage = coverage,
                    confidence = confidence,
                    workingScale = scale,
                )
                if (best == null || candidate.score() > best.score()) {
                    best = candidate
                }
            }
            // Candidate 4: CIELab bright-paper chroma segmentation rescues low-edge white pages
            // lying on patterned/colored surfaces where grayscale Canny can clip or slip.
            val chromaCandidate = detectPaperChromaQuad(working, scale, minCoverage)
            if (chromaCandidate != null && (best == null || chromaCandidate.score() > best.score())) {
                best = chromaCandidate
            }
            return best
        } finally {
            if (working !== source) working.release()
            if (gray !== working) gray.release()
            if (blurredMat == null) blurred.release()
            if (edgesMat == null) edges.release()
            contours.forEach { it.release() }
        }
    }

    data class QuadMetrics(
        val coverage: Double,
        val widthRatio: Double,
        val heightRatio: Double,
        val shapeConfidence: Double,
    )

    internal fun quadMetrics(quad: List<Point>, imgW: Int, imgH: Int): QuadMetrics {
        if (quad.size != 4 || imgW <= 0 || imgH <= 0) return QuadMetrics(0.0, 0.0, 0.0, 0.0)
        val ordered = Geometry.ordered(quad)
        val (tl, tr, br, bl) = ordered
        val top = dist(tl, tr)
        val bottom = dist(bl, br)
        val left = dist(tl, bl)
        val right = dist(tr, br)
        val area = Geometry.quadArea(ordered)
        val coverage = (area / (imgW.toDouble() * imgH.toDouble())).coerceIn(0.0, 1.0)
        val widthRatio = minOf(top, bottom) / maxOf(top, bottom).coerceAtLeast(1e-6)
        val heightRatio = minOf(left, right) / maxOf(left, right).coerceAtLeast(1e-6)
        return QuadMetrics(
            coverage = coverage,
            widthRatio = widthRatio,
            heightRatio = heightRatio,
            shapeConfidence = shapeConfidence(ordered, area),
        )
    }

    /** Pure-Kotlin ray-casting test checking whether [p] lies inside or within [marginPx] of [poly]. */
    internal fun isPointInsideQuad(p: Point, poly: List<Point>, marginPx: Double = 16.0): Boolean {
        if (poly.size != 4) return false
        var inside = false
        var j = poly.lastIndex
        for (i in poly.indices) {
            val pi = poly[i]
            val pj = poly[j]
            val intersects = ((pi.y > p.y) != (pj.y > p.y)) &&
                (p.x < (pj.x - pi.x) * (p.y - pi.y) / (pj.y - pi.y + 1e-12) + pi.x)
            if (intersects) inside = !inside
            j = i
        }
        if (inside) return true
        // Allow small boundary tolerance when corners kiss the outer edge.
        for (i in poly.indices) {
            val a = poly[i]
            val b = poly[(i + 1) % poly.size]
            val abx = b.x - a.x
            val aby = b.y - a.y
            val len2 = (abx * abx + aby * aby).coerceAtLeast(1e-9)
            val t = (((p.x - a.x) * abx + (p.y - a.y) * aby) / len2).coerceIn(0.0, 1.0)
            val dx = p.x - (a.x + t * abx)
            val dy = p.y - (a.y + t * aby)
            if (dx * dx + dy * dy <= marginPx * marginPx) return true
        }
        return false
    }

    /**
     * Authoritative pure-Kotlin selector comparing a neural segmentation quad against
     * classical/paper-chroma candidate [classic]. Prevents narrow interior ink-column
     * segmentations (e.g. a 437x1404 strip inside a 1200x1599 notebook page) from
     * masquerading as `confidence = 0.95`.
     */
    internal fun choosePreferredQuad(
        neural: List<Point>?,
        classic: Detection?,
        imgW: Int,
        imgH: Int,
        minCoverage: Double = 0.08,
    ): Pair<List<Point>, Double>? {
        val validNeural = neural?.takeIf { it.size == 4 && Geometry.isValidQuad(it) }
        val validClassic = classic?.takeIf { it.corners.size == 4 && Geometry.isValidQuad(it.corners) }
        if (validNeural == null && validClassic == null) return null
        if (validNeural == null) return validClassic!!.corners to validClassic.confidence
        val nm = quadMetrics(validNeural, imgW, imgH)
        val neuralConf = (0.45 + 0.50 * nm.shapeConfidence).coerceIn(0.10, 0.95)
        if (validClassic == null) {
            return if (nm.coverage >= minCoverage * 0.5) validNeural to neuralConf else null
        }

        val cm = quadMetrics(validClassic.corners, imgW, imgH)
        val containedCorners = validNeural.count { isPointInsideQuad(it, validClassic.corners, marginPx = maxOf(imgW, imgH) * 0.03) }
        val neuralCollapsedInsideClassic = containedCorners >= 3 &&
            cm.coverage >= nm.coverage * 1.6 &&
            cm.shapeConfidence >= 0.72 &&
            (
                nm.widthRatio < 0.72 ||
                    nm.heightRatio < 0.72 ||
                    nm.coverage < 0.35 ||
                    cm.shapeConfidence > nm.shapeConfidence + 0.08
                )
        if (neuralCollapsedInsideClassic) {
            return validClassic.corners to validClassic.confidence
        }
        val classicScore = cm.shapeConfidence * (0.45 + 0.55 * cm.coverage)
        val neuralScore = nm.shapeConfidence * (0.45 + 0.55 * nm.coverage)
        return if (nm.coverage < minCoverage && cm.coverage >= minCoverage) {
            validClassic.corners to validClassic.confidence
        } else if (classicScore > neuralScore + 0.14 && cm.shapeConfidence >= 0.78) {
            validClassic.corners to validClassic.confidence
        } else {
            validNeural to neuralConf
        }
    }

    /**
     * Clean-room Candidate 4: CIELab bright-paper chroma segmentation.
     * Separates neutral/uniform paper planes from colored surfaces (e.g. a notebook
     * resting on a patterned bedsheet or wooden desk) where grayscale Canny can drop out.
     * Uses the top-20% brightest pixels to estimate paper chromaticity, segments pixels
     * within chroma distance 12 and luminance > p20, takes the largest convex hull, and
     * rejects candidates that lack real background or rectangularity.
     */
    private fun detectPaperChromaQuad(working: Mat, scale: Double, minCoverage: Double): Detection? {
        if (working.channels() < 3 || working.empty()) return null
        val maxDim = maxOf(working.cols(), working.rows()).toDouble()
        val pScale = minOf(1.0, 640.0 / maxOf(1.0, maxDim))
        val pw = maxOf(1, Math.round(working.cols() * pScale).toInt())
        val ph = maxOf(1, Math.round(working.rows() * pScale).toInt())

        val small = Mat()
        val bgr = Mat()
        val lab = Mat()
        val labPlanes = ArrayList<Mat>(3)
        val lF = Mat()
        val aF = Mat()
        val bF = Mat()
        val brightMask = Mat()
        val distA = Mat()
        val distB = Mat()
        val distSq = Mat()
        val chromaDist = Mat()
        val paperL = Mat()
        val paperC = Mat()
        val mask = Mat()
        val contours = ArrayList<MatOfPoint>()
        val hierarchy = Mat()
        try {
            Imgproc.resize(working, small, Size(pw.toDouble(), ph.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
            if (small.channels() == 4) {
                Imgproc.cvtColor(small, bgr, Imgproc.COLOR_BGRA2BGR)
            } else {
                small.copyTo(bgr)
            }
            Imgproc.cvtColor(bgr, lab, Imgproc.COLOR_BGR2Lab)
            Core.split(lab, labPlanes)

            labPlanes[0].convertTo(lF, org.opencv.core.CvType.CV_32F)
            labPlanes[1].convertTo(aF, org.opencv.core.CvType.CV_32F)
            labPlanes[2].convertTo(bF, org.opencv.core.CvType.CV_32F)

            val flatL = Mat()
            val sortedL = Mat()
            val (lP20, lP80) = try {
                lF.reshape(1, 1).copyTo(flatL)
                Core.sort(flatL, sortedL, Core.SORT_ASCENDING)
                val n = sortedL.cols()
                sortedL.get(0, (n * 0.20).toInt().coerceIn(0, n - 1))[0] to
                    sortedL.get(0, (n * 0.80).toInt().coerceIn(0, n - 1))[0]
            } finally {
                flatL.release()
                sortedL.release()
            }
            if (lP80 < 90.0) return null

            Core.compare(lF, org.opencv.core.Scalar(lP80), brightMask, Core.CMP_GE)
            if (Core.countNonZero(brightMask) < (pw * ph) / 20) return null

            val refA = medianMasked(aF, brightMask)
            val refB = medianMasked(bF, brightMask)

            Core.subtract(aF, org.opencv.core.Scalar(refA), distA)
            Core.subtract(bF, org.opencv.core.Scalar(refB), distB)
            Core.multiply(distA, distA, distA)
            Core.multiply(distB, distB, distB)
            Core.add(distA, distB, distSq)
            Core.sqrt(distSq, chromaDist)

            Core.compare(lF, org.opencv.core.Scalar(lP20), paperL, Core.CMP_GT)
            Core.compare(chromaDist, org.opencv.core.Scalar(12.0), paperC, Core.CMP_LT)
            Core.bitwise_and(paperL, paperC, mask)

            val se = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(15.0, 15.0))
            try {
                Imgproc.morphologyEx(mask, mask, Imgproc.MORPH_CLOSE, se)
                Imgproc.morphologyEx(mask, mask, Imgproc.MORPH_OPEN, se)
            } finally {
                se.release()
            }

            val paperFrac = Core.countNonZero(mask).toDouble() / (pw.toDouble() * ph.toDouble())
            if (paperFrac < minCoverage || paperFrac > 0.96) return null

            Imgproc.findContours(mask, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)
            val biggest = contours.maxByOrNull { CvGeometry.contourArea(it) } ?: return null
            val hullIdx = org.opencv.core.MatOfInt()
            val hullPts: List<Point> = try {
                CvGeometry.convexHull(biggest, hullIdx)
                val bPts = biggest.toList()
                hullIdx.toArray().map { bPts[it] }
            } finally {
                hullIdx.release()
            }
            if (hullPts.size < 4) return null

            val hull2f = MatOfPoint2f(*hullPts.toTypedArray())
            val quadInP: List<Point>? = try {
                val peri = CvGeometry.arcLength(hull2f, true)
                var found: List<Point>? = null
                for (eps in doubleArrayOf(0.02, 0.03, 0.015, 0.04)) {
                    val approx = MatOfPoint2f()
                    CvGeometry.approxPolyDP(hull2f, approx, eps * peri, true)
                    val pts = approx.toList()
                    approx.release()
                    if (pts.size == 4 && Geometry.isValidQuad(pts)) {
                        found = pts
                        break
                    }
                }
                found ?: ContourOrientation.findQuadFromContourOrientation(hullPts)
                    ?.takeIf { it.size == 4 && Geometry.isValidQuad(it) }
            } finally {
                hull2f.release()
            }
            if (quadInP == null || quadInP.size != 4) return null

            val orderedP = Geometry.ordered(quadInP)
            val areaP = Geometry.quadArea(orderedP)
            val coverage = areaP / (pw.toDouble() * ph.toDouble())
            if (coverage < minCoverage || coverage > 0.97) return null

            // Validate distinct chromatic/luminance background exists outside the paper quad.
            val insideMask = Mat.zeros(ph, pw, org.opencv.core.CvType.CV_8UC1)
            val outsideMask = Mat()
            val bgChromaMean = try {
                val polyMat = MatOfPoint(*orderedP.toTypedArray())
                Imgproc.fillPoly(insideMask, listOf(polyMat), org.opencv.core.Scalar(255.0))
                polyMat.release()
                Core.bitwise_not(insideMask, outsideMask)
                if (Core.countNonZero(outsideMask) < (pw * ph) / 30) 0.0 else Core.mean(chromaDist, outsideMask).`val`[0]
            } finally {
                insideMask.release()
                outsideMask.release()
            }
            val shapeConf = shapeConfidence(orderedP, areaP)
            val metrics = quadMetrics(orderedP, pw, ph)
            if (shapeConf < 0.72 || metrics.widthRatio < 0.65 || metrics.heightRatio < 0.65 || bgChromaMean < 8.0) {
                return null
            }

            // Slight bonus only when background clearly differs from paper chromaticity.
            val chromaBonus = ((bgChromaMean - 8.0) / 30.0).coerceIn(0.0, 0.08)
            val confidence = (shapeConf + chromaBonus).coerceIn(0.0, 0.97)
            val scaledToSource = Geometry.scalePoints(orderedP, scale / pScale)
            return Detection(
                corners = scaledToSource,
                coverage = coverage,
                confidence = confidence,
                workingScale = scale,
            )
        } finally {
            small.release()
            bgr.release()
            lab.release()
            labPlanes.forEach { it.release() }
            lF.release()
            aF.release()
            bF.release()
            brightMask.release()
            distA.release()
            distB.release()
            distSq.release()
            chromaDist.release()
            paperL.release()
            paperC.release()
            mask.release()
            contours.forEach { it.release() }
            hierarchy.release()
        }
    }

    private fun medianMasked(channelF: Mat, mask: Mat): Double {
        val hist = Mat()
        val ch = org.opencv.core.MatOfInt(0)
        val size = org.opencv.core.MatOfInt(256)
        val range = org.opencv.core.MatOfFloat(0f, 256f)
        return try {
            Imgproc.calcHist(listOf(channelF), ch, mask, hist, size, range)
            val bins = com.veilframe.app.cv.document.DocumentPostProcessor.readHistogramBins256(hist)
            var total = 0.0
            for (i in 0 until 256) total += bins[i].toDouble()
            var acc = 0.0
            for (i in 0 until 256) {
                acc += bins[i].toDouble()
                if (acc >= total * 0.5) return i.toDouble()
            }
            128.0
        } finally {
            ch.release()
            size.release()
            range.release()
            hist.release()
        }
    }

    private fun isInsideWorking(pts: List<Point>, w: Int, h: Int): Boolean =
        pts.all { it.x >= -5.0 && it.x <= w + 5.0 && it.y >= -5.0 && it.y <= h + 5.0 }

    private fun Detection.score(): Double = confidence * (0.5 + 0.5 * coverage)

    /**
     * Regularity score: penalises quads that are extremely thin, have
     * grossly unequal opposite edges, or deviate excessively from rectangular corners.
     */
    private fun shapeConfidence(quad: List<Point>, area: Double): Double {
        val (tl, tr, br, bl) = quad
        val top = dist(tl, tr)
        val bottom = dist(bl, br)
        val left = dist(tl, bl)
        val right = dist(tr, br)
        val widthRatio = minOf(top, bottom) / maxOf(top, bottom).coerceAtLeast(1e-6)
        val heightRatio = minOf(left, right) / maxOf(left, right).coerceAtLeast(1e-6)
        val aspect = maxOf(top, bottom) / maxOf(left, right).coerceAtLeast(1e-6)
        val aspectPenalty = when {
            aspect in 0.5..2.5 -> 1.0 // Standard paper/card/receipt range
            aspect in 0.3..3.5 -> 0.8
            else -> 0.4
        }
        val areaScore = (area / ((top + bottom) * (left + right) / 4.0).coerceAtLeast(1e-6))
            .coerceIn(0.0, 1.0)

        // Corner orthogonality score: average cosine deviation from 90 degrees
        var orthogonalScore = 0.0
        val pts = listOf(tl, tr, br, bl)
        for (i in 0 until 4) {
            val prev = pts[(i + 3) % 4]
            val curr = pts[i]
            val next = pts[(i + 1) % 4]
            val v1x = prev.x - curr.x
            val v1y = prev.y - curr.y
            val v2x = next.x - curr.x
            val v2y = next.y - curr.y
            val l1 = kotlin.math.sqrt(v1x * v1x + v1y * v1y).coerceAtLeast(1e-6)
            val l2 = kotlin.math.sqrt(v2x * v2x + v2y * v2y).coerceAtLeast(1e-6)
            val cosAngle = kotlin.math.abs((v1x * v2x + v1y * v2y) / (l1 * l2))
            orthogonalScore += (1.0 - cosAngle).coerceIn(0.0, 1.0)
        }
        val avgOrthogonal = orthogonalScore / 4.0

        return (0.25 * widthRatio + 0.25 * heightRatio + 0.25 * areaScore + 0.25 * avgOrthogonal) * aspectPenalty
    }

    private val CvType8u: Int get() = org.opencv.core.CvType.CV_8UC1

    private fun workingImage(source: Mat, maxEdge: Int): Mat {
        val srcEdge = maxOf(source.cols(), source.rows())
        if (srcEdge <= maxEdge) return source.clone()
        val out = Mat()
        val scale = maxEdge.toDouble() / srcEdge
        Imgproc.resize(
            source,
            out,
            Size(
                maxOf(1, Math.round(source.cols() * scale).toInt()).toDouble(),
                maxOf(1, Math.round(source.rows() * scale).toInt()).toDouble(),
            ),
            0.0, 0.0, Imgproc.INTER_AREA,
        )
        return out
    }

    private fun grayCode(source: Mat): Int = when (source.channels()) {
        4 -> Imgproc.COLOR_BGRA2GRAY
        else -> Imgproc.COLOR_BGR2GRAY
    }

    private fun dist(a: Point, b: Point): Double {
        val dx = a.x - b.x
        val dy = a.y - b.y
        return kotlin.math.sqrt(dx * dx + dy * dy)
    }

    /**
     * FairScan neural segmentation-driven quadrilateral detection.
     * Evaluates multi-threshold masks, extracts dominant contours,
     * fits edges via [ContourOrientation], and scores candidates directly against
     * the continuous probability map [segmentation].
     */
    fun detectFromSegmentation(
        segmentation: com.veilframe.app.cv.segmentation.DocumentSegmentation,
        originalWidth: Int,
        originalHeight: Int,
        isCaptureMode: Boolean = false
    ): List<Point>? {
        if (!com.veilframe.app.cv.core.CvRuntime.isNativeAvailable) return null

        val mode = if (isCaptureMode) com.veilframe.app.cv.document.Mode.CAPTURE else com.veilframe.app.cv.document.Mode.LIVE_ANALYSIS
        val originalSize = ImageSize(originalWidth, originalHeight)
        val quadInMask = com.veilframe.app.cv.document.detectDocumentQuad(segmentation, originalSize, mode) ?: return null

        val scaledQuad = quadInMask.scaledTo(
            fromWidth = segmentation.width,
            fromHeight = segmentation.height,
            toWidth = originalWidth,
            toHeight = originalHeight
        )
        val pts = listOf(
            scaledQuad.topLeft.toCv(),
            scaledQuad.topRight.toCv(),
            scaledQuad.bottomRight.toCv(),
            scaledQuad.bottomLeft.toCv()
        )
        return Geometry.orderCorners(pts)
    }
}
