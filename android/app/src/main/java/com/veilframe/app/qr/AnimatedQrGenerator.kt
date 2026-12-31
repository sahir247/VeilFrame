package com.veilframe.app.qr

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import com.veilframe.app.qr.exporter.GifEncoder
import com.veilframe.app.qr.exporter.SvgExporter
import com.veilframe.app.qr.error.QrError
import com.veilframe.app.qr.model.QrDesign
import com.veilframe.app.qr.model.QrFrame
import com.veilframe.app.qr.model.QrGeometry
import com.veilframe.app.qr.model.QrMatrix
import com.veilframe.app.qr.model.QrOutputResult
import com.veilframe.app.qr.validation.ScanabilityReport
import com.veilframe.app.qr.validation.ScanabilityValidator
import kotlinx.coroutines.ensureActive
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.Locale
import androidx.core.graphics.createBitmap

/**
 * Multi-frame Animated QR Code engine for VeilFrame.
 *
 * Implements complete parity with reference animated QR features:
 * 1. Multi-frame QR rasterization: Renders each frame of a GIF/sequence through the QR engine.
 * 2. Animated SVG Export: Multi-frame vector SVG using native <animate> discrete frame switching.
 * 3. Native GIF Export: Pure-Kotlin GIF89a encoding with frame delays and infinite loop.
 * 4. Video QR Export: Encodes rendered QR frames into MP4/MOV using FFmpegKit.
 */
object AnimatedQrGenerator {

    data class ReconciledFrame(
        val imageBitmap: Bitmap?,
        val logoBitmap: Bitmap?,
        val durationMs: Int
    )

    /**
     * Reconciles two independent animation timelines (e.g. animated watermark/image source and animated logo)
     * into a synchronized sequence of frames by calculating the least common multiple (LCM) of total durations
     * and stepping through discrete time boundaries, matching reference multi-image animation synchronization.
     */
    fun reconcileAnimationTimelines(
        imageFrames: List<Bitmap>,
        imageDelaysMs: List<Int>,
        logoFrames: List<Bitmap>,
        logoDelaysMs: List<Int>,
        maxDurationMs: Long = 30000L,
        maxFrames: Int = 360
    ): List<ReconciledFrame> {
        val hasImg = imageFrames.isNotEmpty()
        val hasLogo = logoFrames.isNotEmpty()

        if (!hasImg && !hasLogo) return emptyList()

        if (hasImg && !hasLogo) {
            return imageFrames.mapIndexed { idx, bmp ->
                val delay = imageDelaysMs.getOrElse(idx) { imageDelaysMs.lastOrNull() ?: 100 }
                ReconciledFrame(bmp, null, delay)
            }
        }
        if (!hasImg && hasLogo) {
            return logoFrames.mapIndexed { idx, bmp ->
                val delay = logoDelaysMs.getOrElse(idx) { logoDelaysMs.lastOrNull() ?: 100 }
                ReconciledFrame(null, bmp, delay)
            }
        }

        val safeImgDelays = imageFrames.indices.map { idx ->
            maxOf(10, imageDelaysMs.getOrElse(idx) { imageDelaysMs.lastOrNull() ?: 100 })
        }
        val safeLogoDelays = logoFrames.indices.map { idx ->
            maxOf(10, logoDelaysMs.getOrElse(idx) { logoDelaysMs.lastOrNull() ?: 100 })
        }

        val totalImgDur = maxOf(1L, safeImgDelays.sumOf { it.toLong() })
        val totalLogoDur = maxOf(1L, safeLogoDelays.sumOf { it.toLong() })

        fun gcd(a: Long, b: Long): Long {
            var x = a
            var y = b
            while (y != 0L) {
                val t = y
                y = x % y
                x = t
            }
            return x
        }

        fun safeLcm(a: Long, b: Long): Long {
            if (a <= 0L || b <= 0L) return 0L
            val g = gcd(a, b)
            return try {
                Math.multiplyExact(a / g, b)
            } catch (_: ArithmeticException) {
                0L
            }
        }

        val rawLcm = safeLcm(totalImgDur, totalLogoDur)
        val targetDuration = if (rawLcm in 1..maxDurationMs) rawLcm else minOf(maxOf(totalImgDur, totalLogoDur), maxDurationMs)

        val result = mutableListOf<ReconciledFrame>()
        var currentTime = 0L

        while (currentTime < targetDuration && result.size < maxFrames) {
            val tImg = currentTime % totalImgDur
            val tLogo = currentTime % totalLogoDur

            var accImg = 0L
            var imgFrameIdx = 0
            var remImg = safeImgDelays[0].toLong()
            for ((idx, d) in safeImgDelays.withIndex()) {
                if (tImg < accImg + d) {
                    imgFrameIdx = idx
                    remImg = (accImg + d) - tImg
                    break
                }
                accImg += d
            }

            var accLogo = 0L
            var logoFrameIdx = 0
            var remLogo = safeLogoDelays[0].toLong()
            for ((idx, d) in safeLogoDelays.withIndex()) {
                if (tLogo < accLogo + d) {
                    logoFrameIdx = idx
                    remLogo = (accLogo + d) - tLogo
                    break
                }
                accLogo += d
            }

            val stepDur = minOf(remImg, remLogo, targetDuration - currentTime)
            if (stepDur <= 0L) break

            result.add(
                ReconciledFrame(
                    imageBitmap = imageFrames[imgFrameIdx],
                    logoBitmap = logoFrames[logoFrameIdx],
                    durationMs = stepDur.toInt()
                )
            )

            currentTime += stepDur
        }

        return result
    }

    /**
     * Returns true when [extractReconciledFrames] covers the entire LCM loop of animated image and
     * logo tracks without truncating at [maxFrames] or [maxDurationMs] (Q04).
     */
    fun isAnimationCycleFullyCovered(
        design: QrDesign,
        maxFrames: Int = 360,
        maxDurationMs: Long = 30_000L,
    ): Boolean {
        val imgFrames = design.imageSource.animatedFrames
        val logoFrames = design.logo?.animatedFrames
        if (imgFrames.isNullOrEmpty() || logoFrames.isNullOrEmpty()) {
            val count = maxOf(imgFrames?.size ?: 0, logoFrames?.size ?: 0)
            return count <= maxFrames
        }
        val imgDelays = design.imageSource.frameDelaysMs ?: emptyList()
        val logoDelays = design.logo?.frameDelaysMs ?: emptyList()
        // A-P1-10: Use the exact same fallback rule as reconcileAnimationTimelines and guard LCM overflow.
        val safeImgDur = imgFrames.indices.sumOf {
            imgDelays.getOrElse(it) { imgDelays.lastOrNull() ?: 100 }.coerceAtLeast(10).toLong()
        }
        val safeLogoDur = logoFrames.indices.sumOf {
            logoDelays.getOrElse(it) { logoDelays.lastOrNull() ?: 100 }.coerceAtLeast(10).toLong()
        }
        fun gcd(a: Long, b: Long): Long {
            var x = a; var y = b
            while (y != 0L) { val t = y; y = x % y; x = t }
            return x
        }
        val rawLcm = if (safeImgDur <= 0L || safeLogoDur <= 0L) {
            0L
        } else {
            try {
                Math.multiplyExact(safeImgDur / gcd(safeImgDur, safeLogoDur), safeLogoDur)
            } catch (_: ArithmeticException) {
                0L
            }
        }
        if (rawLcm <= 0L || rawLcm > maxDurationMs) return false
        val reconciled = reconcileAnimationTimelines(
            imageFrames = imgFrames,
            imageDelaysMs = imgDelays,
            logoFrames = logoFrames,
            logoDelaysMs = logoDelays,
            maxDurationMs = maxDurationMs,
            maxFrames = maxFrames + 1,
        )
        return reconciled.size <= maxFrames && reconciled.sumOf { it.durationMs.toLong() } == rawLcm
    }

    /**
     * Builds a `settb=1/1000,setpts=...` filter script using a balanced binary expression tree
     * (depth `O(log2(N))`, <= 10 for 360 frames) so FFmpeg `eval.c` `MAX_DEPTH=100` is never hit (A-P0-2).
     */
    internal fun buildExactPtsFilterScript(durationsMs: List<Int>): String {
        val safe = durationsMs.map { it.coerceAtLeast(1) }
        var acc = 0L
        val starts = LongArray(safe.size)
        for (i in safe.indices) {
            starts[i] = acc
            acc += safe[i]
        }
        fun buildTree(lo: Int, hi: Int): String {
            if (lo == hi) return starts[lo].toString()
            val mid = (lo + hi) ushr 1
            return "if(lt(N,${mid + 1}),${buildTree(lo, mid)},${buildTree(mid + 1, hi)})"
        }
        val expr = if (starts.isEmpty()) "0" else "if(lt(N,${starts.size}),${buildTree(0, starts.lastIndex)},$acc)"
        return "settb=1/1000,setpts='$expr'"
    }

    /**
     * Rewrites APNG `fcTL` delay_num/delay_den fields to exact durations and recomputes CRC32 (A-P1-19).
     * Validates PNG signature, `acTL`, `Long` bounds, and exact `fcTL` count before writing atomically.
     */
    internal fun patchApngFrameDurations(file: File, durationsMs: List<Int>) {
        if (durationsMs.isEmpty() || !file.isFile) return
        val bytes = file.readBytes()
        val pngSig = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        if (bytes.size < 8 || !pngSig.indices.all { bytes[it] == pngSig[it] }) return
        var pos = 8L
        val end = bytes.size.toLong()
        var hasActl = false
        var truncated = false
        var fctlIndex = 0
        while (pos + 12L <= end) {
            val p = pos.toInt()
            val len = ((bytes[p].toLong() and 0xFF) shl 24) or
                ((bytes[p + 1].toLong() and 0xFF) shl 16) or
                ((bytes[p + 2].toLong() and 0xFF) shl 8) or
                (bytes[p + 3].toLong() and 0xFF)
            val dataStart = pos + 8L
            val crcStart = dataStart + len
            if (len < 0L || crcStart + 4L > end) {
                truncated = true
                break
            }
            val t0 = bytes[p + 4]; val t1 = bytes[p + 5]; val t2 = bytes[p + 6]; val t3 = bytes[p + 7]
            if (t0 == 'a'.code.toByte() && t1 == 'c'.code.toByte() && t2 == 'T'.code.toByte() && t3 == 'L'.code.toByte()) {
                hasActl = true
            }
            val isFctl = t0 == 'f'.code.toByte() && t1 == 'c'.code.toByte() &&
                t2 == 'T'.code.toByte() && t3 == 'L'.code.toByte()
            if (isFctl && len == 26L) {
                if (fctlIndex >= durationsMs.size) {
                    return
                }
                val rawMs = durationsMs[fctlIndex].coerceAtLeast(1).toLong()
                var num = rawMs
                var den = 1000L
                while (num > 65535L && den > 1L) {
                    den = maxOf(1L, den / 10L)
                    num = (rawMs * den + 500L) / 1000L
                }
                val delayNum = num.coerceIn(1L, 65535L).toInt()
                val delayDen = den.coerceIn(1L, 65535L).toInt()
                val delayPos = dataStart.toInt() + 20
                bytes[delayPos] = ((delayNum ushr 8) and 0xFF).toByte()
                bytes[delayPos + 1] = (delayNum and 0xFF).toByte()
                bytes[delayPos + 2] = ((delayDen ushr 8) and 0xFF).toByte()
                bytes[delayPos + 3] = (delayDen and 0xFF).toByte()
                val crc = java.util.zip.CRC32()
                crc.update(bytes, p + 4, 4 + len.toInt())
                val crcVal = crc.value.toInt()
                val c = crcStart.toInt()
                bytes[c] = ((crcVal ushr 24) and 0xFF).toByte()
                bytes[c + 1] = ((crcVal ushr 16) and 0xFF).toByte()
                bytes[c + 2] = ((crcVal ushr 8) and 0xFF).toByte()
                bytes[c + 3] = (crcVal and 0xFF).toByte()
                fctlIndex++
            }
            pos = crcStart + 4L
        }
        if (truncated || !hasActl || fctlIndex != durationsMs.size) return
        writeBytesAtomically(file, bytes)
    }

    private fun writeBytesAtomically(target: File, bytes: ByteArray) {
        val tmp = File(target.parentFile ?: return, "${target.name}.patch.${System.nanoTime()}.tmp")
        try {
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(target)) {
                target.writeBytes(bytes)
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    /**
     * Adjusts MP4 video-track `stts` sample deltas and duration atoms (`mvhd`/`tkhd`/`mdhd`/`elst`)
     * with `Long`-safe box parsing, `hdlr == "vide"` filtering, timescale scaling, v0/v1 support,
     * RLE `stts` run handling, and atomic file replacement (A-P1-18).
     */
    internal fun patchMp4FinalDuration(file: File, durationsMs: List<Int>) {
        if (durationsMs.isEmpty() || !file.isFile) return
        val totalMs = durationsMs.sumOf { it.coerceAtLeast(1).toLong() }
        val bytes = file.readBytes()
        val fileEnd = bytes.size.toLong()
        fun u32(off: Long): Long {
            val o = off.toInt()
            return ((bytes[o].toLong() and 0xFF) shl 24) or
                ((bytes[o + 1].toLong() and 0xFF) shl 16) or
                ((bytes[o + 2].toLong() and 0xFF) shl 8) or
                (bytes[o + 3].toLong() and 0xFF)
        }
        fun u64(off: Long): Long = (u32(off) shl 32) or u32(off + 4L)
        fun putU32(off: Long, value: Long) {
            val o = off.toInt()
            bytes[o] = ((value ushr 24) and 0xFF).toByte()
            bytes[o + 1] = ((value ushr 16) and 0xFF).toByte()
            bytes[o + 2] = ((value ushr 8) and 0xFF).toByte()
            bytes[o + 3] = (value and 0xFF).toByte()
        }
        fun putU64(off: Long, value: Long) {
            putU32(off, value ushr 32)
            putU32(off + 4L, value)
        }
        fun boxName(off: Long): String = String(bytes, off.toInt(), 4, Charsets.ISO_8859_1)

        fun nextBox(pos: Long, end: Long): Triple<String, Long, Long>? {
            if (pos + 8L > end) return null
            var size = u32(pos)
            val type = boxName(pos + 4L)
            var header = 8L
            if (size == 1L) {
                if (pos + 16L > end) return null
                header = 16L
                size = u64(pos + 8L)
                if (size < 16L) return null
            } else if (size == 0L) {
                size = end - pos
            }
            if (size < header || pos > end - size) return null
            val body = pos + header
            val boxEnd = pos + size
            return Triple(type, body, boxEnd)
        }

        fun findTrakTimescaleAndHandler(trakBody: Long, trakEnd: Long): Pair<String?, Long> {
            var handler: String? = null
            var ts = 1000L
            var pos = trakBody
            while (pos + 8L <= trakEnd) {
                val box = nextBox(pos, trakEnd) ?: break
                val (type, body, boxEnd) = box
                if (type == "mdia") {
                    var mp = body
                    while (mp + 8L <= boxEnd) {
                        val mb = nextBox(mp, boxEnd) ?: break
                        val (mtype, mbody, mend) = mb
                        if (mtype == "hdlr" && mbody + 12L <= mend) {
                            handler = boxName(mbody + 8L)
                        } else if (mtype == "mdhd") {
                            val ver = bytes[mbody.toInt()].toInt() and 0xFF
                            if (ver == 0 && mbody + 20L <= mend) ts = u32(mbody + 12L).coerceAtLeast(1L)
                            else if (ver == 1 && mbody + 28L <= mend) ts = u32(mbody + 20L).coerceAtLeast(1L)
                        }
                        mp = mend
                    }
                }
                pos = boxEnd
            }
            return handler to ts
        }

        var patched = false
        var movieTimescale = 1000L
        fun walk(start: Long, end: Long, inVideoTrak: Boolean, trackTimescale: Long) {
            var pos = start
            while (pos + 8L <= end) {
                val box = nextBox(pos, end) ?: break
                val (type, body, boxEnd) = box
                when (type) {
                    "moov" -> walk(body, boxEnd, false, trackTimescale)
                    "trak" -> {
                        val (handler, ts) = findTrakTimescaleAndHandler(body, boxEnd)
                        if (handler == "vide") {
                            walk(body, boxEnd, true, ts)
                        }
                    }
                    "mdia", "minf", "stbl", "edts" -> if (inVideoTrak) walk(body, boxEnd, true, trackTimescale)
                    "mvhd" -> {
                        val ver = bytes[body.toInt()].toInt() and 0xFF
                        if (ver == 0 && body + 20L <= boxEnd) {
                            movieTimescale = u32(body + 12L).coerceAtLeast(1L)
                            val scaled = (totalMs * movieTimescale + 500L) / 1000L
                            if (scaled <= 0xFFFFFFFFL) {
                                putU32(body + 16L, scaled)
                                patched = true
                            }
                        } else if (ver == 1 && body + 32L <= boxEnd) {
                            movieTimescale = u32(body + 20L).coerceAtLeast(1L)
                            putU64(body + 24L, (totalMs * movieTimescale + 500L) / 1000L)
                            patched = true
                        }
                    }
                    "tkhd" -> if (inVideoTrak) {
                        val ver = bytes[body.toInt()].toInt() and 0xFF
                        val scaled = (totalMs * movieTimescale + 500L) / 1000L
                        if (ver == 0 && body + 24L <= boxEnd && scaled <= 0xFFFFFFFFL) {
                            putU32(body + 20L, scaled)
                            patched = true
                        } else if (ver == 1 && body + 36L <= boxEnd) {
                            putU64(body + 28L, scaled)
                            patched = true
                        }
                    }
                    "elst" -> if (inVideoTrak && body + 8L <= boxEnd) {
                        val ver = bytes[body.toInt()].toInt() and 0xFF
                        val entryCount = u32(body + 4L)
                        val scaled = (totalMs * movieTimescale + 500L) / 1000L
                        if (entryCount == 1L && ver == 0 && body + 20L <= boxEnd && scaled <= 0xFFFFFFFFL) {
                            val mediaTime = u32(body + 12L).toInt()
                            if (mediaTime >= 0) {
                                putU32(body + 8L, scaled)
                                patched = true
                            }
                        } else if (entryCount == 1L && ver == 1 && body + 28L <= boxEnd) {
                            val mediaTime = u64(body + 16L)
                            if (mediaTime >= 0L) {
                                putU64(body + 8L, scaled)
                                patched = true
                            }
                        }
                    }
                    "mdhd" -> if (inVideoTrak) {
                        val ver = bytes[body.toInt()].toInt() and 0xFF
                        if (ver == 0 && body + 20L <= boxEnd) {
                            val ts = u32(body + 12L).coerceAtLeast(1L)
                            val scaled = (totalMs * ts + 500L) / 1000L
                            if (scaled <= 0xFFFFFFFFL) {
                                putU32(body + 16L, scaled)
                                patched = true
                            }
                        } else if (ver == 1 && body + 32L <= boxEnd) {
                            val ts = u32(body + 20L).coerceAtLeast(1L)
                            putU64(body + 24L, (totalMs * ts + 500L) / 1000L)
                            patched = true
                        }
                    }
                    "stts" -> if (inVideoTrak && body + 8L <= boxEnd) {
                        val entryCount = u32(body + 4L)
                        if (entryCount > 0L && entryCount <= (boxEnd - body - 8L) / 8L) {
                            var sampleCount = 0L
                            var cursor = 0
                            var runsAlign = true
                            val runDeltas = LongArray(entryCount.toInt())
                            for (i in 0 until entryCount.toInt()) {
                                val cnt = u32(body + 8L + i * 8L)
                                sampleCount += cnt
                                if (cursor + cnt > durationsMs.size.toLong() || cnt <= 0L) {
                                    runsAlign = false
                                } else {
                                    val first = durationsMs[cursor].coerceAtLeast(1).toLong()
                                    for (k in 1 until cnt.toInt()) {
                                        if (durationsMs[cursor + k].coerceAtLeast(1).toLong() != first) {
                                            runsAlign = false
                                            break
                                        }
                                    }
                                    runDeltas[i] = ((first * trackTimescale + 500L) / 1000L).coerceAtLeast(1L)
                                    cursor += cnt.toInt()
                                }
                            }
                            if (runsAlign && sampleCount == durationsMs.size.toLong()) {
                                for (i in runDeltas.indices) {
                                    if (runDeltas[i] <= 0xFFFFFFFFL) {
                                        putU32(body + 8L + i * 8L + 4L, runDeltas[i])
                                    }
                                }
                                patched = true
                            }
                        }
                    }
                }
                pos = boxEnd
            }
        }
        walk(0L, fileEnd, false, 1000L)
        if (patched) writeBytesAtomically(file, bytes)
    }

    /**
     * Extracts reconciled frames across both animated image source and animated logo.
     */
    fun extractReconciledFrames(design: QrDesign, maxFrames: Int = 360): List<ReconciledFrame> {
        val imgFrames = design.imageSource.animatedFrames
        val logoFrames = design.logo?.animatedFrames
        val hasImgAnim = !imgFrames.isNullOrEmpty()
        val hasLogoAnim = !logoFrames.isNullOrEmpty()

        if (!hasImgAnim && !hasLogoAnim) {
            val singleImg = design.imageSource.bitmap
            val singleLogo = design.logo?.effectiveBitmap
            return if (singleImg != null || singleLogo != null) {
                listOf(ReconciledFrame(singleImg, singleLogo, 100))
            } else {
                emptyList()
            }
        }

        val imgDelays = design.imageSource.frameDelaysMs ?: emptyList()
        val logoDelays = design.logo?.frameDelaysMs ?: emptyList()

        if (hasImgAnim && hasLogoAnim) {
            return reconcileAnimationTimelines(
                imageFrames = imgFrames,
                imageDelaysMs = imgDelays,
                logoFrames = logoFrames,
                logoDelaysMs = logoDelays,
                maxFrames = maxFrames
            )
        }

        if (hasImgAnim) {
            val singleLogo = design.logo?.effectiveBitmap
            return imgFrames.mapIndexed { idx, bmp ->
                val delay = imgDelays.getOrElse(idx) { imgDelays.lastOrNull() ?: 100 }
                ReconciledFrame(bmp, singleLogo, delay)
            }
        }

        val singleImg = design.imageSource.bitmap
        return logoFrames!!.mapIndexed { idx, bmp ->
            val delay = logoDelays.getOrElse(idx) { logoDelays.lastOrNull() ?: 100 }
            ReconciledFrame(singleImg, bmp, delay)
        }
    }

    /**
     * Defines the failure handling contract when individual animation frames encounter allocation
     * or rendering failures (GUIDE.txt Issue 11).
     */
    sealed interface FrameDropPolicy {
        /** Fail the entire animation immediately if any frame fails to render/allocate. */
        object FailFast : FrameDropPolicy
        /** Intentionally skip failed frames and proceed with successful frames; fails only if all frames fail. */
        object SkipFailedFrames : FrameDropPolicy
    }

    /**
     * Renders a single animation frame at the specified [accumulatedMs] point in the timeline,
     * returning a typed [QrOutputResult].
     */
    fun renderFrameResultAt(
        matrix: QrMatrix,
        baseDesign: QrDesign,
        sourceFrame: QrFrame,
        accumulatedMs: Long,
        outputSize: Int = 512,
        geometry: QrGeometry = QrGeometry.fromDesign(matrix.size, outputSize, outputSize, baseDesign)
    ): QrOutputResult<QrFrame> {
        if (sourceFrame.bitmap.isRecycled) {
            return QrOutputResult.Failure(
                QrError.Rendering.CanvasRenderFailed("Animation frame bitmap is recycled", IllegalStateException("Frame bitmap is recycled"))
            )
        }
        val hasAnimatedImg = baseDesign.imageSource.isAnimated || !baseDesign.imageSource.animatedFrames.isNullOrEmpty()
        val imgSource = if (hasAnimatedImg) {
            baseDesign.imageSource.copy(
                source = com.veilframe.app.qr.model.ImageSource.Memory(sourceFrame.bitmap),
                overrideAnimatedFrames = null
            )
        } else {
            baseDesign.imageSource
        }

        val hasAnimatedLogo = baseDesign.logo?.isAnimated == true && !baseDesign.logo.animatedFrames.isNullOrEmpty()
        val logoSource = if (hasAnimatedLogo) {
            val lFrames = baseDesign.logo.animatedFrames!!
            val lDelays = baseDesign.logo.frameDelaysMs ?: emptyList()
            val safeLDelays = lFrames.indices.map { i ->
                maxOf(10, lDelays.getOrElse(i) { lDelays.lastOrNull() ?: 100 })
            }
            val totalLogoDur = maxOf(1L, safeLDelays.sumOf { it.toLong() })
            val tLogo = accumulatedMs % totalLogoDur
            var acc = 0L
            var targetFrame = lFrames[0]
            for ((lIdx, d) in safeLDelays.withIndex()) {
                if (tLogo < acc + d) {
                    targetFrame = lFrames[lIdx]
                    break
                }
                acc += d
            }
            baseDesign.logo.copy(
                bitmap = targetFrame,
                source = com.veilframe.app.qr.model.ImageSource.Memory(targetFrame)
            )
        } else {
            baseDesign.logo
        }

        val frameDesign = baseDesign.copy(
            outputSize = outputSize,
            imageSource = imgSource,
            logo = logoSource
        )
        return when (val renderedResult = QrGenerator.generateBitmapResult(matrix, frameDesign, geometry)) {
            is QrGenerator.BitmapRenderResult.Success -> QrOutputResult.Success(
                QrFrame(bitmap = renderedResult.bitmap, durationMs = sourceFrame.durationMs)
            )
            is QrGenerator.BitmapRenderResult.Failure -> QrOutputResult.Failure(renderedResult.error)
        }
    }

    /**
     * Renders a single animation frame at the specified [accumulatedMs] point in the timeline.
     * Accurately selects animated logo and artwork frames for that point in time.
     *
     * @deprecated Use [renderFrameResultAt] for fail-closed typed error handling. This legacy compatibility
     * method operates as a best-effort preview API and converts errors to null.
     */
    @Deprecated(
        message = "Use renderFrameResultAt for fail-closed typed error handling. This legacy compatibility method operates as a best-effort preview API and converts errors to null.",
        replaceWith = ReplaceWith("renderFrameResultAt(matrix, baseDesign, sourceFrame, accumulatedMs, outputSize, geometry)")
    )
    fun renderFrameAt(
        matrix: QrMatrix,
        baseDesign: QrDesign,
        sourceFrame: QrFrame,
        accumulatedMs: Long,
        outputSize: Int = 512,
        geometry: QrGeometry = QrGeometry.fromDesign(matrix.size, outputSize, outputSize, baseDesign)
    ): QrFrame? {
        return when (val res = renderFrameResultAt(matrix, baseDesign, sourceFrame, accumulatedMs, outputSize, geometry)) {
            is QrOutputResult.Success -> res.value
            is QrOutputResult.Failure -> null
        }
    }

    /**
     * Streams rendered QR frames one-by-one to a consumer callback with an explicit [FrameDropPolicy].
     * Enables encoders to write each frame to disk or stream immediately and release/recycle its bitmap,
     * maintaining low memory consumption regardless of frame count or resolution.
     */
    inline fun renderFramesStreaming(
        matrix: QrMatrix,
        baseDesign: QrDesign,
        sourceFrames: List<QrFrame>,
        outputSize: Int = 512,
        policy: FrameDropPolicy = FrameDropPolicy.FailFast,
        crossinline onFrameRendered: (index: Int, totalFrames: Int, frame: QrFrame) -> Unit
    ): QrOutputResult<Unit> {
        require(sourceFrames.isNotEmpty()) { "sourceFrames cannot be empty" }
        val geometry = QrGeometry.fromDesign(matrix.size, outputSize, outputSize, baseDesign)
        var accumulatedMs = 0L
        var successCount = 0
        var firstError: QrError? = null

        for ((idx, frame) in sourceFrames.withIndex()) {
            when (val frameRes = renderFrameResultAt(matrix, baseDesign, frame, accumulatedMs, outputSize, geometry)) {
                is QrOutputResult.Success -> {
                    successCount++
                    onFrameRendered(idx, sourceFrames.size, frameRes.value)
                }
                is QrOutputResult.Failure -> {
                    if (firstError == null) firstError = frameRes.error
                    if (policy == FrameDropPolicy.FailFast) {
                        return QrOutputResult.Failure(frameRes.error)
                    }
                    // For FrameDropPolicy.SkipFailedFrames, proceed with subsequent frames
                }
            }
            accumulatedMs += frame.durationMs
        }

        return if (successCount == 0 && firstError != null) {
            QrOutputResult.Failure(firstError)
        } else {
            QrOutputResult.Success(Unit)
        }
    }

    /**
     * Renders each frame in [sourceFrames] into a styled, scan-ready QR code bitmap.
     * Evaluates logo frames based on cumulative timeline playback time rather than naive modulo index.
     *
     * @deprecated Use [renderFramesResult] or [renderFramesStreaming] for fail-closed typed error handling.
     * Under [FrameDropPolicy.FailFast], throws [IllegalStateException] if a frame fails, ensuring no
     * silently truncated list is returned.
     */
    @Deprecated(
        message = "Use renderFramesResult or renderFramesStreaming for fail-closed typed error handling.",
        replaceWith = ReplaceWith("renderFramesResult(matrix, baseDesign, sourceFrames, outputSize, policy)")
    )
    fun renderFrames(
        matrix: QrMatrix,
        baseDesign: QrDesign,
        sourceFrames: List<QrFrame>,
        outputSize: Int = 512,
        policy: FrameDropPolicy = FrameDropPolicy.FailFast
    ): List<QrFrame> {
        val result = ArrayList<QrFrame>(sourceFrames.size)
        val streamRes = renderFramesStreaming(matrix, baseDesign, sourceFrames, outputSize, policy) { _, _, frame ->
            result.add(frame)
        }
        if (policy == FrameDropPolicy.FailFast && streamRes is QrOutputResult.Failure) {
            throw IllegalStateException("renderFrames failed under FailFast: ${streamRes.error}")
        }
        return result
    }

    /**
     * Typed result entry point for rendering [sourceFrames].
     */
    fun renderFramesResult(
        matrix: QrMatrix,
        baseDesign: QrDesign,
        sourceFrames: List<QrFrame>,
        outputSize: Int = 512,
        policy: FrameDropPolicy = FrameDropPolicy.FailFast
    ): QrOutputResult<List<QrFrame>> {
        val result = ArrayList<QrFrame>(sourceFrames.size)
        val streamRes = renderFramesStreaming(matrix, baseDesign, sourceFrames, outputSize, policy) { _, _, frame ->
            result.add(frame)
        }
        return when (streamRes) {
            is QrOutputResult.Success -> QrOutputResult.Success(result)
            is QrOutputResult.Failure -> QrOutputResult.Failure(streamRes.error)
        }
    }

    /**
     * Checks if the given [QrDesign] has an animated image source or animated logo.
     */
    fun isDesignAnimated(design: QrDesign): Boolean {
        return design.imageSource.isAnimated ||
            (design.imageSource.animatedFrames?.isNotEmpty() == true) ||
            (design.logo?.isAnimated == true) ||
            (design.logo?.animatedFrames?.isNotEmpty() == true)
    }

    /**
     * Extracts a list of [QrFrame] items from the given [QrDesign]'s animated image source or animated logo.
     * When both image source and logo are animated, returns the synchronized reconciled timeline sequence.
     */
    fun extractSourceFrames(design: QrDesign): List<QrFrame> {
        val reconciled = extractReconciledFrames(design)
        if (reconciled.isNotEmpty()) {
            return reconciled.map { rf ->
                QrFrame(
                    bitmap = rf.imageBitmap ?: rf.logoBitmap ?: design.imageSource.bitmap ?: design.logo?.effectiveBitmap ?: createBitmap(1, 1, Bitmap.Config.ARGB_8888),
                    durationMs = rf.durationMs
                )
            }
        }
        return emptyList()
    }

    /**
     * Renders each frame of an animated [QrDesign] into an animated sequence of QR code bitmaps,
     * returning a typed [QrOutputResult].
     *
     * In accordance with GUIDE.txt Issue 11:
     * - [FrameDropPolicy.FailFast]: Fails the entire animation immediately if any frame fails to allocate/render.
     * - [FrameDropPolicy.SkipFailedFrames]: Explicitly skips failed frames and proceeds; fails only if all frames fail.
     */
    fun renderDesignResult(
        matrix: QrMatrix,
        design: QrDesign,
        outputSize: Int = 512,
        policy: FrameDropPolicy = FrameDropPolicy.FailFast
    ): QrOutputResult<List<QrFrame>> {
        val reconciled = extractReconciledFrames(design)
        if (reconciled.isEmpty()) {
            val single = design.imageSource.bitmap ?: design.logo?.effectiveBitmap
            return if (single != null) {
                QrOutputResult.Success(listOf(QrFrame(single, 100)))
            } else {
                QrOutputResult.Failure(QrError.Animation.EmptyFrames)
            }
        }

        val geometry = QrGeometry.fromDesign(matrix.size, outputSize, outputSize, design)
        val renderedFrames = ArrayList<QrFrame>(reconciled.size)
        var accumulatedMs = 0L
        var firstError: QrError? = null

        for (rf in reconciled) {
            val sourceFrame = QrFrame(
                bitmap = rf.imageBitmap ?: rf.logoBitmap ?: design.imageSource.bitmap ?: design.logo?.effectiveBitmap ?: createBitmap(1, 1, Bitmap.Config.ARGB_8888),
                durationMs = rf.durationMs
            )
            val imgSource = if (rf.imageBitmap != null) {
                design.imageSource.copy(
                    source = com.veilframe.app.qr.model.ImageSource.Memory(rf.imageBitmap),
                    overrideAnimatedFrames = design.imageSource.animatedFrames
                )
            } else {
                design.imageSource
            }

            val logoSource = if (rf.logoBitmap != null) {
                design.logo?.copy(
                    bitmap = rf.logoBitmap,
                    source = com.veilframe.app.qr.model.ImageSource.Memory(rf.logoBitmap)
                )
            } else {
                design.logo
            }

            val frameDesign = design.copy(
                outputSize = outputSize,
                imageSource = imgSource,
                logo = logoSource
            )
            when (val renderedResult = renderFrameResultAt(matrix, frameDesign, sourceFrame, accumulatedMs, outputSize, geometry)) {
                is QrOutputResult.Success -> {
                    renderedFrames.add(renderedResult.value)
                }
                is QrOutputResult.Failure -> {
                    if (firstError == null) firstError = renderedResult.error
                    if (policy == FrameDropPolicy.FailFast) {
                        for (f in renderedFrames) {
                            if (!f.bitmap.isRecycled) {
                                f.bitmap.recycle()
                            }
                        }
                        renderedFrames.clear()
                        return QrOutputResult.Failure(renderedResult.error)
                    }
                    // For FrameDropPolicy.SkipFailedFrames, explicitly continue
                }
            }
            accumulatedMs += rf.durationMs
        }

        return if (renderedFrames.isEmpty() && firstError != null) {
            QrOutputResult.Failure(firstError)
        } else {
            QrOutputResult.Success(renderedFrames)
        }
    }

    /**
     * Renders each frame of an animated [QrDesign] into an animated sequence of QR code bitmaps.
     * Synchronizes timelines when both watermark/image source and logo are animated.
     *
     * @deprecated Use [renderDesignResult] for fail-closed typed error handling.
     * Under [FrameDropPolicy.FailFast], throws [IllegalStateException] if frame rendering fails
     * (except for empty source frames which returns an empty list for backward compatibility).
     */
    @Deprecated(
        message = "Use renderDesignResult for fail-closed typed error handling.",
        replaceWith = ReplaceWith("renderDesignResult(matrix, design, outputSize, policy)")
    )
    fun renderDesign(
        matrix: QrMatrix,
        design: QrDesign,
        outputSize: Int = 512,
        policy: FrameDropPolicy = FrameDropPolicy.FailFast
    ): List<QrFrame> {
        return when (val res = renderDesignResult(matrix, design, outputSize, policy)) {
            is QrOutputResult.Success -> res.value
            is QrOutputResult.Failure -> {
                if (policy == FrameDropPolicy.FailFast && res.error !is QrError.Animation.EmptyFrames) {
                    throw IllegalStateException("renderDesign failed under FailFast: ${res.error}")
                }
                emptyList()
            }
        }
    }

    /**
     * Generates an animated SVG document directly from an animated [QrDesign].
     */
    fun generateAnimatedSvg(
        matrix: QrMatrix,
        design: QrDesign,
        geometry: QrGeometry? = null
    ): String {
        // Native EF animated styles: SvgExporter generates static QR structure with animated image source
        if (design.style == com.veilframe.app.qr.QrStyle.IMAGE ||
            design.style == com.veilframe.app.qr.QrStyle.IMAGE_FILL ||
            design.style == com.veilframe.app.qr.QrStyle.IMAGE_RESAMPLE
        ) {
            if (isDesignAnimated(design)) {
                return SvgExporter.generateSvg(matrix, design, geometry = geometry)
            }
        }
        val sourceFrames = extractSourceFrames(design)
        if (sourceFrames.isEmpty()) {
            return SvgExporter.generateSvg(matrix, design, geometry = geometry)
        }
        return generateAnimatedSvg(matrix, design, sourceFrames, geometry = geometry)
    }

    /**
     * Generates a fully animated vector SVG document matching reference animated SVG format.
     *
     * Frames are encapsulated within <defs><g id="frame_N"> elements, and cycled via
     * SVG native <animate attributeName="xlink:href" calcMode="discrete">.
     */
    fun generateAnimatedSvg(
        matrix: QrMatrix,
        baseDesign: QrDesign,
        sourceFrames: List<QrFrame>,
        geometry: QrGeometry? = null
    ): String {
        require(sourceFrames.isNotEmpty()) { "sourceFrames cannot be empty" }

        // For EF parity with IMAGE_RESAMPLE: delegate to layer-isolated native generation
        // where only the resampled dots layer is animated while backdrop, finders, timing,
        // alignment, and icon remain completely static outside <animate>.
        if (baseDesign.style == com.veilframe.app.qr.QrStyle.IMAGE_RESAMPLE) {
            val animatedDesign = baseDesign.copy(
                imageSource = baseDesign.imageSource.copy(
                    source = com.veilframe.app.qr.model.ImageSource.Animated(
                        sourceFrames.map { it.bitmap },
                        sourceFrames.map { it.durationMs }
                    )
                )
            )
            return SvgExporter.generateSvg(matrix, animatedDesign, geometry = geometry)
        }

        val totalDurationMs = maxOf(1, sourceFrames.sumOf { it.durationMs })
        val totalDurationSec = totalDurationMs / 1000.0

        val frameDefs = StringBuilder()
        val frameIds = ArrayList<String>(sourceFrames.size)
        val keyTimes = ArrayList<String>(sourceFrames.size)

        var accumulatedMs = 0

        var baseSvgHeader = ""
        var baseSvgFooter = "</svg>"

        for ((idx, frame) in sourceFrames.withIndex()) {
            val frameId = "qr_frame_$idx"
            frameIds.add("#$frameId")

            val fraction = accumulatedMs.toDouble() / totalDurationMs
            keyTimes.add(String.format(Locale.US, "%.3f", fraction))
            accumulatedMs += frame.durationMs

            val frameDesign = baseDesign.copy(
                imageSource = baseDesign.imageSource.copy(
                    source = com.veilframe.app.qr.model.ImageSource.Memory(frame.bitmap),
                    overrideAnimatedFrames = baseDesign.imageSource.animatedFrames ?: sourceFrames.map { it.bitmap }
                )
            )

            val fullSvg = SvgExporter.generateSvg(matrix, frameDesign, geometry = geometry)

            // Extract SVG header and inner body
            val svgTagStart = fullSvg.indexOf("<svg")
            val svgOpenEnd = if (svgTagStart >= 0) fullSvg.indexOf('>', svgTagStart) else fullSvg.indexOf('>')
            val svgCloseStart = fullSvg.lastIndexOf("</svg>")

            if (idx == 0 && svgOpenEnd > 0) {
                baseSvgHeader = fullSvg.substring(0, svgOpenEnd + 1)
            }

            val innerContent = if (svgOpenEnd > 0 && svgCloseStart > svgOpenEnd) {
                fullSvg.substring(svgOpenEnd + 1, svgCloseStart).trim()
            } else {
                fullSvg
            }

            val scopedContent = scopeSvgIds(innerContent, "f$idx")

            frameDefs.append("    <g id=\"$frameId\">\n")
            frameDefs.append(scopedContent).append("\n")
            frameDefs.append("    </g>\n")
        }

        // EF parity (EFQRCodeStyle.swift:292): exactly N keyTimes corresponding to N values in discrete calcMode
        val valuesStr = frameIds.joinToString(";")
        val keyTimesStr = keyTimes.joinToString(";")
        val durStr = String.format(Locale.US, "%.3f", totalDurationSec)

        val sb = StringBuilder()
        if (baseSvgHeader.isNotEmpty()) {
            sb.append(baseSvgHeader).append("\n")
        } else {
            val resolvedQz = com.veilframe.app.qr.model.QrGeometry.resolveQuietZone(baseDesign, matrix.size)
            val totalW = matrix.size + resolvedQz.left + resolvedQz.right
            val totalH = matrix.size + resolvedQz.top + resolvedQz.bottom
            val twStr = SvgExporter.formatCoord(totalW.toDouble())
            val thStr = SvgExporter.formatCoord(totalH.toDouble())
            sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
            sb.append("<svg xmlns=\"http://www.w3.org/2000/svg\" xmlns:xlink=\"http://www.w3.org/1999/xlink\" viewBox=\"0 0 $twStr $thStr\" width=\"100%\" height=\"100%\">\n")
        }

        sb.append("  <defs>\n")
        sb.append(frameDefs)
        sb.append("  </defs>\n")

        sb.append("""  <use xlink:href="${frameIds.first()}">""").append("\n")
        sb.append("""    <animate""").append("\n")
        sb.append("""      attributeName="xlink:href"""").append("\n")
        sb.append("""      values="$valuesStr"""").append("\n")
        sb.append("""      keyTimes="$keyTimesStr"""").append("\n")
        sb.append("""      dur="${durStr}s"""").append("\n")
        sb.append("""      repeatCount="indefinite"""").append("\n")
        sb.append("""      calcMode="discrete"""").append("\n")
        sb.append("""    />""").append("\n")
        sb.append("  </use>\n")
        sb.append(baseSvgFooter)

        return sb.toString()
    }

    /**
     * Frame-scopes SVG element IDs and their references (url(#id), href="#id", xlink:href="#id")
     * with [prefix] (e.g. "f0", "f1") to prevent document-global ID collisions in animated SVGs.
     */
    fun scopeSvgIds(svgContent: String, prefix: String): String {
        val idRegex = Regex("""\bid=["']([^"']+)["']""")
        val ids = idRegex.findAll(svgContent).map { it.groupValues[1] }.toSet()
        if (ids.isEmpty()) return svgContent

        var result = svgContent
        for (id in ids) {
            val scopedId = "${prefix}_$id"
            // Replace definition: id="id" or id='id'
            result = result.replace(Regex("""\bid=(["'])${Regex.escape(id)}\1"""), "id=$1$scopedId$1")
            // Replace url(#id)
            result = result.replace(Regex("""url\(\s*#${Regex.escape(id)}\s*\)"""), "url(#$scopedId)")
            // Replace href="#id" and xlink:href="#id"
            result = result.replace(Regex("""\b(xlink:href|href)=(["'])#${Regex.escape(id)}\2"""), "$1=$2#$scopedId$2")
            // Replace clip-path, mask, fill, filter direct references if any format uses #id
            result = result.replace(Regex("""(["'])#${Regex.escape(id)}\1"""), "$1#$scopedId$1")
        }
        return result
    }

    /**
     * Typed GIF encoding pipeline returning [QrOutputResult].
     */
    fun encodeToGifResult(
        renderedFrames: List<QrFrame>,
        width: Int = renderedFrames.firstOrNull()?.bitmap?.width ?: 512,
        height: Int = renderedFrames.firstOrNull()?.bitmap?.height ?: 512,
        loops: Int = 0
    ): QrOutputResult<ByteArray> {
        if (renderedFrames.isEmpty()) {
            return QrOutputResult.Failure(QrError.Animation.EmptyFrames)
        }
        return try {
            val bytes = GifEncoder.encode(renderedFrames, width, height, loops)
            QrOutputResult.Success(bytes)
        } catch (t: Throwable) {
            QrOutputResult.Failure(QrError.Output.GifEncodingFailed(t.message ?: "GIF encoding failed", t))
        }
    }

    /**
     * Encodes rendered QR frames into an animated GIF byte array.
     * Pure Kotlin [GifEncoder] is authoritative for all GIF outputs, ensuring
     * exact centisecond Graphic Control Extension delay bytes and zero FPS drift.
     */
    fun encodeToGif(
        renderedFrames: List<QrFrame>,
        width: Int = renderedFrames.firstOrNull()?.bitmap?.width ?: 512,
        height: Int = renderedFrames.firstOrNull()?.bitmap?.height ?: 512,
        loops: Int = 0
    ): ByteArray {
        val res = encodeToGifResult(renderedFrames, width, height, loops)
        if (res is QrOutputResult.Failure) throw res.error
        return (res as QrOutputResult.Success).value
    }

    /**
     * Encodes rendered QR frames into an animated GIF written to [outputStream].
     */
    fun encodeToGif(
        renderedFrames: List<QrFrame>,
        outputStream: OutputStream,
        width: Int = renderedFrames.firstOrNull()?.bitmap?.width ?: 512,
        height: Int = renderedFrames.firstOrNull()?.bitmap?.height ?: 512,
        loops: Int = 0
    ) {
        val bytes = encodeToGif(renderedFrames, width, height, loops)
        outputStream.write(bytes)
    }

    /**
     * Strongly typed streaming GIF encoding pipeline (P2.2).
     * Renders frames one-by-one directly into [GifEncoder] and immediately recycles each bitmap,
     * maintaining peak memory at a single frame rather than buffering all full-resolution frames.
     */
    fun encodeToGifStreaming(
        matrix: QrMatrix,
        baseDesign: QrDesign,
        sourceFrames: List<QrFrame>,
        outputSize: Int = 512,
        loops: Int = 0
    ): QrOutputResult<ByteArray> {
        if (sourceFrames.isEmpty()) {
            return QrOutputResult.Failure(QrError.Animation.EmptyFrames)
        }
        val bos = ByteArrayOutputStream()
        val encoder = GifEncoder()
        encoder.start(bos, outputSize, outputSize, loops)
        var renderedCount = 0
        try {
            val streamRes = renderFramesStreaming(matrix, baseDesign, sourceFrames, outputSize) { _, _, frame ->
                renderedCount++
                try {
                    encoder.addFrame(frame.bitmap, frame.durationMs)
                } finally {
                    try {
                        if (!frame.bitmap.isRecycled) {
                            frame.bitmap.recycle()
                        }
                    } catch (_: Throwable) {}
                }
            }
            if (streamRes is QrOutputResult.Failure) {
                return QrOutputResult.Failure(streamRes.error)
            }
            if (renderedCount == 0) {
                return QrOutputResult.Failure(QrError.Rendering.BitmapAllocationFailed(outputSize, outputSize))
            }
            encoder.finish()
            return QrOutputResult.Success(bos.toByteArray())
        } catch (t: Throwable) {
            return QrOutputResult.Failure(QrError.Output.GifEncodingFailed(t.message ?: "GIF encoding failed", t))
        }
    }

    /**
     * Strongly typed APNG encoding pipeline matching EFQRCode animated PNG creation contract.
     * Encodes rendered QR frames into an APNG file using FFmpegKit.
     */
    fun encodeToApngResult(
        renderedFrames: List<QrFrame>,
        outputFile: File,
        fps: Int = 15,
        loops: Int = 0
    ): QrOutputResult<File> {
        if (renderedFrames.isEmpty()) {
            return QrOutputResult.Failure(QrError.Animation.EmptyFrames)
        }
        val parentDir = outputFile.parentFile ?: File(".")
        val tempDir = File(parentDir, "qr_apng_tmp_${System.currentTimeMillis()}")
        if (!tempDir.exists() && !tempDir.mkdirs()) {
            return QrOutputResult.Failure(QrError.Platform.StorageFailed(tempDir.absolutePath))
        }

        try {
            for ((idx, frame) in renderedFrames.withIndex()) {
                val frameFile = File(tempDir, String.format(Locale.US, "frame_%04d.png", idx))
                val writeSuccess = try {
                    FileOutputStream(frameFile).use { out ->
                        frame.bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                    }
                } catch (t: Throwable) {
                    return QrOutputResult.Failure(QrError.Output.ApngEncodingFailed("Failed writing frame $idx", t))
                }
                if (!writeSuccess) {
                    return QrOutputResult.Failure(QrError.Output.ApngEncodingFailed("Bitmap compression failed for frame $idx"))
                }
            }

            val cmd = buildApngFfmpegCommand(renderedFrames, tempDir, outputFile, fps, loops)
            val session = FFmpegKit.execute(cmd)
            val returnCode = session.returnCode
            return if (ReturnCode.isSuccess(returnCode)) {
                QrOutputResult.Success(outputFile)
            } else {
                QrOutputResult.Failure(
                    QrError.Output.ApngEncodingFailed(
                        "FFmpeg APNG encoding failed with return code ${returnCode?.value}"
                    )
                )
            }
        } catch (t: Throwable) {
            return QrOutputResult.Failure(QrError.Output.ApngEncodingFailed(t.message ?: "APNG encoding failed", t))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    /**
     * Strongly typed streaming APNG encoding pipeline (P2.2).
     * Renders frames one-by-one to temporary PNG files and immediately recycles each bitmap,
     * keeping peak memory at a single frame bitmap before delegating to FFmpeg.
     */
    fun encodeToApngStreaming(
        matrix: QrMatrix,
        baseDesign: QrDesign,
        sourceFrames: List<QrFrame>,
        outputFile: File,
        fps: Int = 15,
        loops: Int = 0,
        outputSize: Int = baseDesign.outputSize
    ): QrOutputResult<File> {
        if (sourceFrames.isEmpty()) {
            return QrOutputResult.Failure(QrError.Animation.EmptyFrames)
        }
        val parentDir = outputFile.parentFile ?: File(".")
        val tempDir = File(parentDir, "qr_apng_tmp_${System.currentTimeMillis()}")
        if (!tempDir.exists() && !tempDir.mkdirs()) {
            return QrOutputResult.Failure(QrError.Platform.StorageFailed(tempDir.absolutePath))
        }

        val frameDurations = mutableListOf<Int>()
        var renderedCount = 0

        try {
            val streamRes = renderFramesStreaming(matrix, baseDesign, sourceFrames, outputSize) { idx, _, frame ->
                renderedCount++
                frameDurations.add(frame.durationMs.coerceAtLeast(1))
                val frameFile = File(tempDir, String.format(Locale.US, "frame_%04d.png", idx))
                val writeSuccess = try {
                    FileOutputStream(frameFile).use { out ->
                        frame.bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                    }
                } catch (t: Throwable) {
                    throw IllegalStateException("Failed writing frame $idx: ${t.message}", t)
                } finally {
                    try {
                        if (!frame.bitmap.isRecycled) {
                            frame.bitmap.recycle()
                        }
                    } catch (_: Throwable) {}
                }
                if (!writeSuccess) {
                    throw IllegalStateException("Bitmap compression returned false for frame $idx")
                }
            }
            if (streamRes is QrOutputResult.Failure) {
                return QrOutputResult.Failure(streamRes.error)
            }

            if (renderedCount == 0) {
                return QrOutputResult.Failure(QrError.Rendering.BitmapAllocationFailed(outputSize, outputSize))
            }

            val isVariableTiming = frameDurations.distinct().size > 1
            val inputPattern = File(tempDir, "frame_%04d.png").absolutePath
            val cmd = if (isVariableTiming) {
                val filterScript = File(tempDir, "apng_pts.txt")
                filterScript.writeText(buildExactPtsFilterScript(frameDurations))
                // Q03: Exact N frames at millisecond PTS without repeating the last frame.
                "-y -framerate 1000 -i \"$inputPattern\" -filter_script:v \"${filterScript.absolutePath}\" -fps_mode passthrough -plays $loops -f apng \"${outputFile.absolutePath}\""
            } else {
                val frameDurMs = frameDurations.firstOrNull()?.coerceAtLeast(1) ?: (1000 / fps.coerceAtLeast(1))
                "-y -framerate 1000/$frameDurMs -i \"$inputPattern\" -plays $loops -f apng \"${outputFile.absolutePath}\""
            }

            val session = FFmpegKit.execute(cmd)
            val returnCode = session.returnCode
            return if (ReturnCode.isSuccess(returnCode)) {
                patchApngFrameDurations(outputFile, frameDurations.map { it.coerceAtLeast(1) })
                QrOutputResult.Success(outputFile)
            } else {
                QrOutputResult.Failure(
                    QrError.Output.ApngEncodingFailed(
                        "FFmpeg APNG encoding failed with return code ${returnCode?.value}"
                    )
                )
            }
        } catch (t: Throwable) {
            return QrOutputResult.Failure(QrError.Output.ApngEncodingFailed(t.message ?: "APNG encoding failed", t))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    /**
     * Constructs the FFmpeg command for APNG encoding.
     * When frames have variable durations, constructs an ffconcat manifest script
     * with exact per-frame durations to prevent APNG timing distortion.
     */
    fun buildApngFfmpegCommand(
        renderedFrames: List<QrFrame>,
        tempDir: File,
        outputFile: File,
        fps: Int = 15,
        loops: Int = 0
    ): String {
        val durations = renderedFrames.map { it.durationMs.coerceAtLeast(1) }
        val isVariableTiming = durations.distinct().size > 1
        val inputPattern = File(tempDir, "frame_%04d.png").absolutePath

        return if (isVariableTiming) {
            val filterScript = File(tempDir, "apng_pts.txt")
            filterScript.writeText(buildExactPtsFilterScript(durations))
            "-y -framerate 1000 -i \"$inputPattern\" -filter_script:v \"${filterScript.absolutePath}\" -fps_mode passthrough -plays $loops -f apng \"${outputFile.absolutePath}\""
        } else {
            val frameDurMs = durations.firstOrNull()?.coerceAtLeast(1) ?: (1000 / fps.coerceAtLeast(1))
            "-y -framerate 1000/$frameDurMs -i \"$inputPattern\" -plays $loops -f apng \"${outputFile.absolutePath}\""
        }
    }

    enum class VideoStage {
        VALIDATION,
        FRAME_WRITE,
        CONCAT_MANIFEST,
        FFMPEG_EXECUTION,
        FINALIZATION
    }

    /**
     * Strongly typed video encoding pipeline matching EFQRCode video creation contract.
     * Encodes rendered QR frames into an MP4 or MOV video file using FFmpegKit.
     *
     * @return [QrOutputResult.Success] with [outputFile] or [QrOutputResult.Failure] with structured [QrError.Output.VideoEncodingFailed].
     */
    fun encodeToVideoResult(
        renderedFrames: List<QrFrame>,
        outputFile: File,
        fps: Int = 15
    ): QrOutputResult<File> {
        if (renderedFrames.isEmpty()) {
            return QrOutputResult.Failure(QrError.Animation.EmptyFrames)
        }

        val parentDir = outputFile.parentFile ?: File(".")
        val tempDir = File(parentDir, "qr_vid_tmp_${System.currentTimeMillis()}")
        if (!tempDir.exists() && !tempDir.mkdirs()) {
            return QrOutputResult.Failure(
                QrError.Platform.StorageFailed(tempDir.absolutePath)
            )
        }

        try {
            // Write frames to temporary PNG sequence
            for ((idx, frame) in renderedFrames.withIndex()) {
                val frameFile = File(tempDir, String.format(Locale.US, "frame_%04d.png", idx))
                val writeSuccess = try {
                    FileOutputStream(frameFile).use { out ->
                        frame.bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                    }
                } catch (t: Throwable) {
                    return QrOutputResult.Failure(
                        QrError.Output.VideoEncodingFailed(
                            stage = VideoStage.FRAME_WRITE.name,
                            cause = t
                        )
                    )
                }
                if (!writeSuccess) {
                    return QrOutputResult.Failure(
                        QrError.Output.VideoEncodingFailed(
                            stage = VideoStage.FRAME_WRITE.name,
                            cause = IllegalStateException("Bitmap compression returned false for frame $idx")
                        )
                    )
                }
            }

            val durations = renderedFrames.map { it.durationMs.coerceAtLeast(1) }
            val isVariableTiming = durations.distinct().size > 1

            val cmd = if (isVariableTiming) {
                val concatFile = File(tempDir, "input.txt")
                val sb = StringBuilder()
                sb.append("ffconcat version 1.0\n")
                for ((idx, frame) in renderedFrames.withIndex()) {
                    val durSec = String.format(Locale.US, "%.4f", frame.durationMs.coerceAtLeast(1) / 1000.0)
                    sb.append("file '").append(String.format(Locale.US, "frame_%04d.png", idx)).append("'\n")
                    sb.append("duration ").append(durSec).append("\n")
                }
                sb.append("file '").append(String.format(Locale.US, "frame_%04d.png", renderedFrames.size - 1)).append("'\n")
                concatFile.writeText(sb.toString())
                "-y -f concat -safe 0 -i \"${concatFile.absolutePath}\" -vsync vfr -c:v libx264 -pix_fmt yuv420p -movflags +faststart \"${outputFile.absolutePath}\""
            } else {
                val frameDurMs = durations.firstOrNull() ?: 66
                val effectiveFps = if (fps > 0) fps else kotlin.math.round(1000.0 / frameDurMs).toInt().coerceIn(1, 120)
                val inputPattern = File(tempDir, "frame_%04d.png").absolutePath
                "-y -framerate $effectiveFps -i \"$inputPattern\" -c:v libx264 -pix_fmt yuv420p -movflags +faststart \"${outputFile.absolutePath}\""
            }

            val session = FFmpegKit.execute(cmd)
            val returnCode = session.returnCode
            return if (ReturnCode.isSuccess(returnCode)) {
                QrOutputResult.Success(outputFile)
            } else {
                QrOutputResult.Failure(
                    QrError.Output.VideoEncodingFailed(
                        stage = VideoStage.FFMPEG_EXECUTION.name,
                        exitCode = returnCode?.value
                    )
                )
            }
        } catch (t: Throwable) {
            return QrOutputResult.Failure(
                QrError.Output.VideoEncodingFailed(
                    stage = VideoStage.FFMPEG_EXECUTION.name,
                    cause = t
                )
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }

    /**
     * Strongly typed streaming Video encoding pipeline (P2.2).
     * Renders frames one-by-one to temporary PNG files and immediately recycles each bitmap,
     * maintaining peak memory at a single frame bitmap before invoking FFmpeg.
     */
    fun encodeToVideoStreaming(
        matrix: QrMatrix,
        baseDesign: QrDesign,
        sourceFrames: List<QrFrame>,
        outputFile: File,
        fps: Int = 15,
        outputSize: Int = baseDesign.outputSize
    ): QrOutputResult<File> {
        if (sourceFrames.isEmpty()) {
            return QrOutputResult.Failure(QrError.Animation.EmptyFrames)
        }
        val parentDir = outputFile.parentFile ?: File(".")
        val tempDir = File(parentDir, "qr_vid_tmp_${System.currentTimeMillis()}")
        if (!tempDir.exists() && !tempDir.mkdirs()) {
            return QrOutputResult.Failure(
                QrError.Platform.StorageFailed(tempDir.absolutePath)
            )
        }

        val frameDurations = mutableListOf<Int>()
        var renderedCount = 0

        try {
            val streamRes = renderFramesStreaming(matrix, baseDesign, sourceFrames, outputSize) { idx, _, frame ->
                renderedCount++
                frameDurations.add(frame.durationMs.coerceAtLeast(1))
                val frameFile = File(tempDir, String.format(Locale.US, "frame_%04d.png", idx))
                val writeSuccess = try {
                    FileOutputStream(frameFile).use { out ->
                        frame.bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                    }
                } catch (t: Throwable) {
                    throw IllegalStateException("Failed writing frame $idx: ${t.message}", t)
                } finally {
                    try {
                        if (!frame.bitmap.isRecycled) {
                            frame.bitmap.recycle()
                        }
                    } catch (_: Throwable) {}
                }
                if (!writeSuccess) {
                    throw IllegalStateException("Bitmap compression returned false for frame $idx")
                }
            }
            if (streamRes is QrOutputResult.Failure) {
                return QrOutputResult.Failure(streamRes.error)
            }

            if (renderedCount == 0) {
                return QrOutputResult.Failure(QrError.Rendering.BitmapAllocationFailed(outputSize, outputSize))
            }

            val isVariableTiming = frameDurations.distinct().size > 1
            val inputPattern = File(tempDir, "frame_%04d.png").absolutePath
            val cmd = if (isVariableTiming) {
                val filterScript = File(tempDir, "mp4_pts.txt")
                filterScript.writeText(buildExactPtsFilterScript(frameDurations))
                // Q03: Exact N frames at millisecond PTS without 25fps quantization or extra duplicate frame.
                "-y -framerate 1000 -i \"$inputPattern\" -filter_script:v \"${filterScript.absolutePath}\" -fps_mode vfr -video_track_timescale 1000 -c:v libx264 -pix_fmt yuv420p -movflags +faststart \"${outputFile.absolutePath}\""
            } else {
                val frameDurMs = frameDurations.firstOrNull()?.coerceAtLeast(1) ?: (1000 / fps.coerceAtLeast(1))
                // Q03: Exact rational CFR frame rate avoids integer rounding drift.
                "-y -framerate 1000/$frameDurMs -i \"$inputPattern\" -video_track_timescale 1000 -c:v libx264 -pix_fmt yuv420p -movflags +faststart \"${outputFile.absolutePath}\""
            }

            val session = FFmpegKit.execute(cmd)
            val returnCode = session.returnCode
            return if (ReturnCode.isSuccess(returnCode)) {
                patchMp4FinalDuration(outputFile, frameDurations.map { it.coerceAtLeast(1) })
                QrOutputResult.Success(outputFile)
            } else {
                QrOutputResult.Failure(
                    QrError.Output.VideoEncodingFailed(
                        stage = VideoStage.FFMPEG_EXECUTION.name,
                        exitCode = returnCode?.value
                    )
                )
            }
        } catch (t: Throwable) {
            return QrOutputResult.Failure(
                QrError.Output.VideoEncodingFailed(
                    stage = VideoStage.FRAME_WRITE.name,
                    cause = t
                )
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }

    /**
     * Encodes rendered QR frames into an MP4 or MOV video file using FFmpegKit.
     * Backwards-compatible facade returning boolean success.
     *
     * @param renderedFrames The sequence of rendered QR frames.
     * @param outputFile Target video file (.mp4 or .mov).
     * @param fps Frame rate in frames per second (defaults to 15, overridden if variable timing).
     * @return true if video encoding succeeded.
     */
    fun encodeToVideo(
        renderedFrames: List<QrFrame>,
        outputFile: File,
        fps: Int = 15
    ): Boolean = encodeToVideoResult(renderedFrames, outputFile, fps) is QrOutputResult.Success

    /**
     * Report summarizing scanability across all frames of an animated QR code.
     */
    data class AnimatedScanabilityReport(
        val isAllFramesScanReady: Boolean,
        val totalFrames: Int,
        val passedFrames: Int,
        val frameReports: List<ScanabilityReport>,
        val worstSeparation: Float,
        val worstQuietZoneMargin: Float,
        val failureReasons: List<String>,
        val sampledOnly: Boolean = false,
        val verifiedFrameCount: Int = frameReports.size,
        val transientBlinkFrames: List<Int> = emptyList(),
    )

    /**
     * Validates that every individual reconstructed/generated frame of an animated QR code satisfies
     * strict scanability requirements (Audit Item 6 & 16: True all-generated-frame scanability validation contract).
     *
     * Evaluates decode success, contrast distribution, finder integrity, and quiet-zone compliance
     * for every generated frame in the animated sequence prior to container encoding.
     *
     * Note: This strictly validates the engine's reconstructed bitmap frames. Validation of the exact final
     * encoded container artifact (e.g. decoding an exported GIF/MP4/WebP file and extracting its lossy frames)
     * is a post-export container verification step performed via [validateExportedArtifactStrict].
     */
    suspend fun validateAnimatedFramesStrict(
        matrix: QrMatrix,
        baseDesign: QrDesign,
        sourceFrames: List<QrFrame>,
        expectedContent: String,
        outputSize: Int = 512
    ): AnimatedScanabilityReport {
        if (sourceFrames.isEmpty()) {
            return AnimatedScanabilityReport(
                isAllFramesScanReady = false,
                totalFrames = 0,
                passedFrames = 0,
                frameReports = emptyList(),
                worstSeparation = 0f,
                worstQuietZoneMargin = 0f,
                failureReasons = listOf("Animated source frames must not be empty")
            )
        }

        val frameReports = mutableListOf<ScanabilityReport>()
        val failureReasons = mutableListOf<String>()
        var accumulatedMs = 0L
        val geometry = QrGeometry.fromDesign(matrix.size, outputSize, outputSize, baseDesign)

        for ((idx, frame) in sourceFrames.withIndex()) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val renderResult = renderFrameResultAt(matrix, baseDesign, frame, accumulatedMs, outputSize, geometry)
            when (renderResult) {
                is QrOutputResult.Failure -> {
                    failureReasons.add("Frame $idx failed to render: ${renderResult.error.description}")
                }
                is QrOutputResult.Success -> {
                    val frameDesign = baseDesign.copy(outputSize = outputSize)
                    val bitmap = renderResult.value.bitmap
                    val report = try {
                        ScanabilityValidator.validateStrict(bitmap, frameDesign, matrix, expectedContent)
                    } finally {
                        if (bitmap !== frame.bitmap) bitmap.recycle()
                    }
                    frameReports.add(report)
                    if (!com.veilframe.app.qr.exporter.QrExporter.isVerified(report, expectedContent)) {
                        failureReasons.add("Frame $idx failed strict validation: ${report.warnings.joinToString("; ")}")
                    }
                }
            }
            accumulatedMs += frame.durationMs
        }

        val allReady = frameReports.size == sourceFrames.size && frameReports.all { com.veilframe.app.qr.exporter.QrExporter.isVerified(it, expectedContent) }
        val worstSeparation = frameReports.minOfOrNull { it.contrast.separation } ?: 0f
        val worstMargin = frameReports.minOfOrNull { it.quietZone.minMargin } ?: 0f

        return AnimatedScanabilityReport(
            isAllFramesScanReady = allReady,
            totalFrames = sourceFrames.size,
            passedFrames = frameReports.count { com.veilframe.app.qr.exporter.QrExporter.isVerified(it, expectedContent) },
            frameReports = frameReports,
            worstSeparation = worstSeparation,
            worstQuietZoneMargin = worstMargin,
            failureReasons = failureReasons
        )
    }

    /**
     * Validates the exact decoded frames of an exported container artifact (GIF, WebP, MP4) from its [uri].
     * Extracts frames via [AnimatedMediaHelper] and evaluates each decoded frame against strict scanability standards.
     */
    suspend fun validateExportedArtifactStrict(
        context: Context,
        uri: Uri,
        matrix: QrMatrix,
        baseDesign: QrDesign,
        expectedContent: String
    ): AnimatedScanabilityReport {
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val file = File.createTempFile("qr_verify_input_", ".media", context.cacheDir)
            try {
                val input = context.contentResolver.openInputStream(uri)
                    ?: throw java.io.IOException("Cannot open encoded animation")
                input.use { stream ->
                    file.outputStream().use { output ->
                        val block = ByteArray(64 * 1024)
                        var size = 0L
                        while (true) {
                            kotlinx.coroutines.currentCoroutineContext().ensureActive()
                            val count = stream.read(block)
                            if (count < 0) break
                            size += count
                            require(size <= 128L * 1024 * 1024) { "Encoded animation input exceeds verification limit" }
                            output.write(block, 0, count)
                        }
                    }
                }
                com.veilframe.app.qr.exporter.AnimatedArtifactVerifier.verify(context, file, matrix, baseDesign, expectedContent)
            } finally { file.delete() }
        }
    }
}
