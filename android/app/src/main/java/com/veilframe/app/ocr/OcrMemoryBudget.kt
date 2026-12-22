package com.veilframe.app.ocr

import kotlin.math.max
import kotlin.math.min

/**
 * Memory, concurrency, lazy-loading, and dense-page pairwise attention guard contract
 * for the primary ~28.97 MB OCRia-nano-1.5 candidate on Android ARM64.
 *
 * Weights alone are ~29 MB on disk; peak runtime RAM is dominated by activation buffers
 * and LayoutNet `O(N^2)` pairwise tensors. This policy bounds batches, gates layout loading,
 * and partitions dense pages with overlap while preserving reading-order monotonicity.
 */
object OcrCandidateManifest28Mb {
    const val PROFILE_ID = "storage_optimized_det_fp32_v152_28_94mb"
    const val DET_FP32_BYTES = 1_841_589L
    const val ROUTER_FP32_BYTES = 159_029L
    const val REC_LATIN_QDQ_BYTES = 4_908_333L
    const val REC_WORLD_QDQ_BYTES = 11_030_166L
    const val TABLENET_E_ATTN_FFN_INT8_BYTES = 10_485_831L
    const val AXIAL_TNMX_E_BYTES = 496_944L
    const val REC_CJK_QDQ_BYTES = 5_533_963L
    const val REC_RTL_QDQ_BYTES = 4_709_843L
    const val AUX_METADATA_BYTES = 16_797L

    val CORE_MODEL_BYTES: Long =
        DET_FP32_BYTES +
            ROUTER_FP32_BYTES +
            REC_LATIN_QDQ_BYTES +
            REC_WORLD_QDQ_BYTES +
            TABLENET_E_ATTN_FFN_INT8_BYTES +
            AXIAL_TNMX_E_BYTES

    val TOTAL_BUNDLE_BYTES: Long = CORE_MODEL_BYTES + AUX_METADATA_BYTES
}

enum class OcrModelSlot(val approxDiskBytes: Long, val lazyOnlyForLayout: Boolean) {
    DETECTOR(OcrCandidateManifest28Mb.DET_FP32_BYTES, false),
    ROUTER(OcrCandidateManifest28Mb.ROUTER_FP32_BYTES, false),
    REC_LATIN(OcrCandidateManifest28Mb.REC_LATIN_QDQ_BYTES, false),
    REC_WORLD(OcrCandidateManifest28Mb.REC_WORLD_QDQ_BYTES, false),
    REC_CJK(OcrCandidateManifest28Mb.REC_CJK_QDQ_BYTES, false),
    REC_RTL(OcrCandidateManifest28Mb.REC_RTL_QDQ_BYTES, false),
    TABLENET(OcrCandidateManifest28Mb.TABLENET_E_ATTN_FFN_INT8_BYTES, true),
    AXIAL_TNMX(OcrCandidateManifest28Mb.AXIAL_TNMX_E_BYTES, true),
}

data class LayoutWindow(val startIndex: Int, val endIndexExclusive: Int)

data class OcrThreadPlan(val cpuThreads: Int, val allowVulkan: Boolean)

object OcrMemoryBudget {
    const val MAX_SINGLE_PASS_LAYOUT_UNITS = 256
    const val DENSE_WINDOW_SIZE = 192
    const val DENSE_WINDOW_OVERLAP = 48
    const val LAYOUT_MIN_AVAILABLE_RAM_MIB = 384L
    const val PEAK_PSS_TARGET_MIB = 350L
    /** Minimum dwell time between thermal thread-count transitions to prevent oscillation. */
    const val THERMAL_HYSTERESIS_MS = 10_000L
    private val WIDTH_BUCKETS_PX = intArrayOf(128, 192, 256, 384, 512, 640, 768, 1024, 1280, 1536, 2048)

    /** Quantizes dynamic crop widths into reusable buckets to avoid per-width OpenCV blob churn. */
    fun widthBucketPx(rawWidthPx: Int): Int {
        val w = rawWidthPx.coerceAtLeast(32)
        for (b in WIDTH_BUCKETS_PX) {
            if (w <= b) return b
        }
        return ((w + 127) / 128) * 128
    }

    /** Width-aware recognition batching to prevent 328+ MiB wide-line CNN buffers on Android. */
    fun maxRecognitionBatch(paddedWidthPx: Int, availableRamMib: Long): Int {
        val bucket = widthBucketPx(paddedWidthPx)
        val base = when {
            bucket <= 256 -> 16
            bucket <= 512 -> 8
            bucket <= 1024 -> 4
            else -> 2
        }
        return if (availableRamMib < 512L) max(1, base / 2) else base
    }

    /**
     * Thermal-adaptive thread policy calibrated from sustained CPH2767 benchmarks
     * (OpenCV 5.1 NEON_DOTPROD):
     * - balanced default (moderate/sustained): 4 threads (~5.4 C cooler than t=6)
     * - burst mode (opt-in when thermal status NONE/LIGHT and high RAM): 6 threads
     * - severe thermal / low-RAM fallback: 2 threads
     */
    fun computeThreadPlan(
        availableProcessors: Int,
        isLowThermalOrMemory: Boolean,
        vulkanAvailable: Boolean,
        moderateThermal: Boolean = false,
        allowBurst: Boolean = false,
    ): OcrThreadPlan {
        val safeCores = availableProcessors.coerceAtLeast(1)
        val threads = when {
            isLowThermalOrMemory -> min(2, safeCores)
            (moderateThermal || !allowBurst) && safeCores >= 8 -> 4
            safeCores >= 8 -> 6
            safeCores >= 4 -> 3
            else -> safeCores
        }
        return OcrThreadPlan(cpuThreads = threads, allowVulkan = vulkanAvailable && !isLowThermalOrMemory)
    }

    /** True only when layout reconstruction is requested and headroom allows loading ~11 MB + arenas. */
    fun canLoadLayoutModels(layoutRequested: Boolean, availableRamMib: Long): Boolean {
        return layoutRequested && availableRamMib >= LAYOUT_MIN_AVAILABLE_RAM_MIB
    }

    /**
     * Exact analytical estimate for LayoutNet FP32 pairwise buffers (`pairf`, `pair`, `order`,
     * `pair_refiner` 3x intermediate, 4-head attention scores).
     */
    fun estimatePairwiseFp32Bytes(unitCount: Int, pairDim: Int = 48, heads: Int = 4): Long {
        if (unitCount <= 0) return 0L
        val n2 = unitCount.toLong() * unitCount.toLong()
        val pairf = n2 * 2L * 4L
        val pairOut = n2 * 5L * 4L
        val orderOut = n2 * 4L
        val pairRef3x = n2 * pairDim.toLong() * 3L * 4L
        val attn = n2 * heads.toLong() * 4L
        return pairf + pairOut + orderOut + pairRef3x + attn
    }

    /**
     * Deterministic overlapping window partition for dense pages (`N > MAX_SINGLE_PASS_LAYOUT_UNITS`),
     * keeping every adjacent pair of units co-resident inside at least one window for reading-order
     * and table-edge continuity.
     */
    fun partitionDenseLayoutUnits(unitCount: Int): List<LayoutWindow> {
        if (unitCount <= 0) return emptyList()
        if (unitCount <= MAX_SINGLE_PASS_LAYOUT_UNITS) {
            return listOf(LayoutWindow(0, unitCount))
        }
        val step = (DENSE_WINDOW_SIZE - DENSE_WINDOW_OVERLAP).coerceAtLeast(1)
        val windows = mutableListOf<LayoutWindow>()
        var start = 0
        while (start < unitCount) {
            val end = min(unitCount, start + DENSE_WINDOW_SIZE)
            windows += LayoutWindow(start, end)
            if (end == unitCount) break
            start += step
        }
        return windows
    }

    /** Determines eviction candidates under memory pressure without dropping an in-flight model. */
    fun selectEvictionCandidates(
        loaded: Set<OcrModelSlot>,
        activeInFlight: Set<OcrModelSlot>,
        severeMemoryPressure: Boolean,
    ): List<OcrModelSlot> {
        val eligible = loaded - activeInFlight
        val layoutFirst = eligible.filter { it.lazyOnlyForLayout }
        if (!severeMemoryPressure) {
            return layoutFirst.sortedByDescending { it.approxDiskBytes }
        }
        return eligible.sortedWith(
            compareByDescending<OcrModelSlot> { it.lazyOnlyForLayout }
                .thenByDescending { it.approxDiskBytes }
        )
    }

    /**
     * Bounded page-by-page concurrency ceiling.
     * Kept at 1 under the `<350 MiB` peak PSS target because each concurrent `det` arena uses ~192 MiB.
     */
    fun maxConcurrentPages(availableRamMib: Long): Int {
        return if (availableRamMib >= 2048L) 1 else 1
    }

    /** True when sequential stage release + allocator purge is preferred to hold peak PSS < 350 MiB. */
    fun shouldUseSequentialStageRelease(availableRamMib: Long, strictMemoryTarget: Boolean = true): Boolean {
        return strictMemoryTarget || availableRamMib < 1536L
    }
}

/**
 * Hysteresis controller preventing repeated thread-count oscillation around thermal thresholds.
 * Maps Android `PowerManager.THERMAL_STATUS_*` constants (NONE=0, LIGHT=1, MODERATE=2, SEVERE+=3+).
 * Stepping down (cooling) reacts immediately; stepping back up requires [dwellMs] elapsed.
 */
class OcrThermalThreadScheduler(
    private val availableProcessors: Int = Runtime.getRuntime().availableProcessors(),
    private val dwellMs: Long = OcrMemoryBudget.THERMAL_HYSTERESIS_MS,
) {
    private var currentThreads: Int = -1
    private var lastChangeMs: Long = Long.MIN_VALUE / 4

    @Synchronized
    fun update(
        thermalStatus: Int,
        availableRamMib: Long,
        burstEnabled: Boolean,
        nowMs: Long,
    ): OcrThreadPlan {
        val severe = thermalStatus >= 3 || availableRamMib < 512L
        val moderate = thermalStatus == 2
        val targetPlan = OcrMemoryBudget.computeThreadPlan(
            availableProcessors = availableProcessors,
            isLowThermalOrMemory = severe,
            vulkanAvailable = false,
            moderateThermal = moderate,
            allowBurst = burstEnabled && thermalStatus <= 1 && availableRamMib >= 1024L,
        )
        if (currentThreads < 0) {
            currentThreads = targetPlan.cpuThreads
            lastChangeMs = nowMs
            return targetPlan
        }
        // Step down immediately when hotter or low RAM; delay step-up to prevent oscillation.
        return if (targetPlan.cpuThreads < currentThreads || (targetPlan.cpuThreads > currentThreads && (nowMs - lastChangeMs) >= dwellMs)) {
            currentThreads = targetPlan.cpuThreads
            lastChangeMs = nowMs
            targetPlan
        } else {
            OcrThreadPlan(cpuThreads = currentThreads, allowVulkan = targetPlan.allowVulkan)
        }
    }
}
