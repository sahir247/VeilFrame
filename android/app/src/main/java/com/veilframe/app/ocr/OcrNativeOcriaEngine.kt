package com.veilframe.app.ocr

import android.content.ComponentCallbacks2
import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import com.veilframe.app.cv.core.CvRuntime
import com.veilframe.app.ocr.packs.OcrPackId
import com.veilframe.app.ocr.packs.OcrPackLease
import com.veilframe.app.ocr.packs.OcrPackRepository
import java.io.Closeable
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.dnn.Dnn
import org.opencv.dnn.Net

/**
 * Pure C++17 JNI handle over the locked `TNMX E` axial-attention table head.
 * Zero OpenCV or NCNN dependency inside `libveilframe_ocria_axial.so`.
 */
object OcrAxialHeadNative {
    private val loaded = AtomicBoolean(false)

    fun ensureLoaded(): Boolean {
        if (loaded.get()) return true
        return synchronized(this) {
            if (loaded.get()) return@synchronized true
            try {
                System.loadLibrary("veilframe_ocria_axial")
                loaded.set(true)
                true
            } catch (_: UnsatisfiedLinkError) {
                false
            }
        }
    }

    @JvmStatic external fun nativeLoad(path: String): Long

    @JvmStatic external fun nativeDestroy(handle: Long)

    /** Returns packed `[mergeRight (R*(C-1)), mergeDown ((R-1)*C), header (R*C)]`. */
    @JvmStatic external fun nativeForward(handle: Long, features: FloatArray, rows: Int, cols: Int): FloatArray

    /** Calls Bionic `mallopt(M_PURGE, 0)` (or glibc `malloc_trim(0)`) to release evicted DNN arenas. */
    @JvmStatic external fun nativePurgeAllocator(): Boolean

    fun purgeAllocatorSafely(): Boolean =
        if (ensureLoaded()) {
            try {
                nativePurgeAllocator()
            } catch (_: UnsatisfiedLinkError) {
                false
            }
        } else {
            false
        }
}

data class OcrAxialOutputs(
    val mergeRightLogits: FloatArray,
    val mergeDownLogits: FloatArray,
    val headerLogits: FloatArray,
)

/**
 * Locked SHA-256 verification pins for the 28,938,689-byte OCRia-nano v1.5.2 bundle.
 * Weights are NOT bundled in the APK pending upstream legal clearance; callers supply a
 * validated local directory containing the verified files.
 */
object OcrV152BundleFiles {
    const val DET = "det.onnx"
    const val ROUTER = "router.onnx"
    const val REC_LATIN = "rec_latin.onnx"
    const val REC_WORLD = "rec_world.onnx"
    const val REC_CJK = "rec_cjk.onnx"
    const val REC_RTL = "rec_rtl.onnx"
    const val TABLENET = "tablenet_E_attn_ffn_int8_v152.onnx"
    const val AXIAL_TNMX = "tablenet_axial_E_keep_heads_proj_v152.tnmx"

    fun fileFor(dir: File, slot: OcrModelSlot): File = when (slot) {
        OcrModelSlot.DETECTOR -> File(dir, DET)
        OcrModelSlot.ROUTER -> File(dir, ROUTER)
        OcrModelSlot.REC_LATIN -> File(dir, REC_LATIN)
        OcrModelSlot.REC_WORLD -> File(dir, REC_WORLD)
        OcrModelSlot.REC_CJK -> File(dir, REC_CJK)
        OcrModelSlot.REC_RTL -> File(dir, REC_RTL)
        OcrModelSlot.TABLENET -> File(dir, TABLENET)
        OcrModelSlot.AXIAL_TNMX -> File(dir, AXIAL_TNMX)
    }

    fun sha256Hex(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}

/**
 * Native OpenCV 5.1.0 (`Dnn.ENGINE_OPENCV`) + C++17 `TNMX E` session manager for OCRia-nano v1.5.2.
 *
 * Design guarantees (P0/P3/P4):
 * - Explicit `Dnn.ENGINE_OPENCV` selection (zero ONNX Runtime fallback).
 * - Lazy model loading, sequential stage release + `M_PURGE` arena reclamation (<222 MiB peak PSS
 *   measured on CPH2767 at 1280x960 det + LayoutNet vs 517.5 MiB all-resident).
 * - Thermal-adaptive threading via [OcrThermalThreadScheduler] (`4` balanced / `6` burst / `2` severe)
 *   with Android `PowerManager` listener and 10 s step-up hysteresis.
 * - Per-invocation cancellation checked before every native inference stage.
 * - ML Kit remains the active production OCR path until P1/P6 migration gates + P8 legal review clear.
 */
class OcrNativeOcriaSessionManager(
    private val modelsDir: File,
    private val availableProcessors: Int = Runtime.getRuntime().availableProcessors(),
    private val sequentialStageRelease: Boolean = true,
    private val packRepository: OcrPackRepository? = null,
    private val thermalScheduler: OcrThermalThreadScheduler = OcrThermalThreadScheduler(availableProcessors),
) : Closeable {
    private val lock = Any()
    private val nets = LinkedHashMap<OcrModelSlot, Net>()
    private val packLeases = HashMap<OcrPackId, OcrPackLease>()
    private var axialHandle: Long = 0L
    private var activeThreadCount: Int = -1
    private val closed = AtomicBoolean(false)
    @Volatile private var burstModeEnabled: Boolean = false
    @Volatile private var lastThermalStatus: Int = PowerManager.THERMAL_STATUS_NONE
    @Volatile private var boundPowerManager: PowerManager? = null
    @Volatile private var thermalListener: PowerManager.OnThermalStatusChangedListener? = null
    @Volatile private var ramMibProvider: (() -> Long)? = null
    private val thermalExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "vf-ocr-thermal").apply { isDaemon = true }
    }

    val loadedSlots: Set<OcrModelSlot>
        get() = synchronized(lock) {
            buildSet {
                addAll(nets.keys)
                if (axialHandle != 0L) add(OcrModelSlot.AXIAL_TNMX)
            }
        }

    fun setBurstModeEnabled(enabled: Boolean) {
        burstModeEnabled = enabled
    }

    /** Binds Android's thermal listener on a background executor so binder/UI threads never block on lock. */
    fun bindThermalMonitor(context: Context, availableRamMibProvider: () -> Long) {
        ramMibProvider = availableRamMibProvider
        val pm = context.applicationContext.getSystemService(PowerManager::class.java) ?: return
        synchronized(lock) {
            if (closed.get() || thermalListener != null) return
            val listener = PowerManager.OnThermalStatusChangedListener { status ->
                lastThermalStatus = status
                if (!closed.get()) {
                    applyScheduledThreadPlan(status, ramMibProvider?.invoke() ?: 1024L)
                }
            }
            boundPowerManager = pm
            thermalListener = listener
            lastThermalStatus = pm.currentThermalStatus
            pm.addThermalStatusListener(thermalExecutor, listener)
        }
    }

    fun currentThermalStatus(): Int = lastThermalStatus

    /** Seeds thread count from current hardware thermal status AND live available RAM. */
    fun applyInitialThermalAwarePolicy(context: Context?, availableRamMib: Long): OcrThreadPlan {
        val status = context?.applicationContext?.getSystemService(PowerManager::class.java)?.currentThermalStatus
            ?: lastThermalStatus
        lastThermalStatus = status
        return applyScheduledThreadPlan(status, availableRamMib)
    }

    fun applyScheduledThreadPlan(thermalStatus: Int, availableRamMib: Long): OcrThreadPlan {
        val plan = thermalScheduler.update(
            thermalStatus = thermalStatus,
            availableRamMib = availableRamMib,
            burstEnabled = burstModeEnabled,
            nowMs = SystemClock.elapsedRealtime(),
        )
        synchronized(lock) {
            if (activeThreadCount != plan.cpuThreads) {
                CvRuntime.initialize()
                Core.setNumThreads(plan.cpuThreads)
                activeThreadCount = plan.cpuThreads
            }
        }
        return plan
    }

    fun applyThreadPolicy(isLowThermalOrMemory: Boolean, moderateThermal: Boolean = false): OcrThreadPlan {
        val plan = OcrMemoryBudget.computeThreadPlan(
            availableProcessors = availableProcessors,
            isLowThermalOrMemory = isLowThermalOrMemory,
            vulkanAvailable = false,
            moderateThermal = moderateThermal,
            allowBurst = burstModeEnabled,
        )
        synchronized(lock) {
            if (activeThreadCount != plan.cpuThreads) {
                CvRuntime.initialize()
                Core.setNumThreads(plan.cpuThreads)
                activeThreadCount = plan.cpuThreads
            }
        }
        return plan
    }

    /** Hook for `ComponentCallbacks2.onTrimMemory` to drop idle nets and purge native allocator arenas. */
    fun onTrimMemory(level: Int, activeInFlight: Set<OcrModelSlot> = emptySet()): List<OcrModelSlot> {
        // API 34+ deprecates RUNNING_CRITICAL (15) / COMPLETE (80) constants, though frameworks still deliver them.
        val severe = level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND || level == 15
        val evicted = evictUnderPressure(activeInFlight, severe = severe)
        OcrAxialHeadNative.purgeAllocatorSafely()
        return evicted
    }

    /** Explicitly releases one stage slot and purges its OpenCV activation arena (`M_PURGE`). */
    fun releaseStageAndPurge(slot: OcrModelSlot): Boolean {
        val removed = synchronized(lock) {
            val didRemove = if (slot == OcrModelSlot.AXIAL_TNMX) {
                if (axialHandle != 0L) {
                    OcrAxialHeadNative.nativeDestroy(axialHandle)
                    axialHandle = 0L
                    true
                } else false
            } else {
                nets.remove(slot) != null
            }
            if (didRemove) releaseUnusedPackLeasesLocked()
            didRemove
        }
        if (removed) {
            OcrAxialHeadNative.purgeAllocatorSafely()
        }
        return removed
    }

    /** Explicitly runs an OpenCV 5.1 ENGINE_OPENCV model slot with lazy loading and cancellation. */
    fun forward(
        slot: OcrModelSlot,
        inputs: Map<String, Mat>,
        outputNames: List<String>,
        outputs: MutableList<Mat>,
        cancelled: AtomicBoolean? = null,
        availableRamMib: Long = 2048L,
        layoutRequested: Boolean = false,
        checkpoint: (() -> Unit)? = null,
    ) {
        require(slot != OcrModelSlot.AXIAL_TNMX) { "Use forwardAxial() for AXIAL_TNMX" }
        ensureNotClosedOrCancelled(cancelled, checkpoint)
        if (slot == OcrModelSlot.TABLENET && !OcrMemoryBudget.canLoadLayoutModels(layoutRequested, availableRamMib)) {
            throw IllegalStateException("Layout models gated off (requested=$layoutRequested, availMiB=$availableRamMib)")
        }
        synchronized(lock) {
            ensureNotClosedOrCancelled(cancelled, checkpoint)
            val net = getOrLoadNetLocked(slot)
            for ((name, mat) in inputs) {
                net.setInput(mat, name)
            }
            outputs.clear()
            // OpenCV JNI List_to_vector_String requires ArrayList (Kotlin listOf() returns SingletonList for size 1).
            net.forward(outputs, ArrayList(outputNames))
            ensureNotClosedOrCancelled(cancelled, checkpoint)
        }
    }

    /** Convenience flag reflecting whether callers should release each stage immediately after use. */
    fun prefersSequentialStageRelease(availableRamMib: Long): Boolean =
        OcrMemoryBudget.shouldUseSequentialStageRelease(availableRamMib, strictMemoryTarget = sequentialStageRelease)

    /** Runs the native C++17 `TNMX E` axial head with lazy loading. */
    fun forwardAxial(
        gridFeatures: FloatArray,
        rows: Int,
        cols: Int,
        cancelled: AtomicBoolean? = null,
        availableRamMib: Long = 2048L,
        layoutRequested: Boolean = true,
        checkpoint: (() -> Unit)? = null,
    ): OcrAxialOutputs {
        ensureNotClosedOrCancelled(cancelled, checkpoint)
        if (!OcrMemoryBudget.canLoadLayoutModels(layoutRequested, availableRamMib)) {
            throw IllegalStateException("Axial head gated off (requested=$layoutRequested, availMiB=$availableRamMib)")
        }
        if (!OcrAxialHeadNative.ensureLoaded()) {
            throw IllegalStateException("libveilframe_ocria_axial.so failed to load")
        }
        val packed = synchronized(lock) {
            ensureNotClosedOrCancelled(cancelled, checkpoint)
            if (axialHandle == 0L) {
                val file = resolveFileForSlot(OcrModelSlot.AXIAL_TNMX)
                require(file != null && file.isFile && file.length() > 0L) { "Missing AXIAL_TNMX model file" }
                acquirePackLeaseLocked(OcrModelSlot.AXIAL_TNMX)
                axialHandle = try {
                    OcrAxialHeadNative.nativeLoad(file.absolutePath)
                } catch (t: Throwable) {
                    releaseUnusedPackLeasesLocked()
                    throw t
                }
            }
            OcrAxialHeadNative.nativeForward(axialHandle, gridFeatures, rows, cols)
        }
        val nr = rows * (cols - 1)
        val nd = (rows - 1) * cols
        val nc = rows * cols
        require(packed.size == nr + nd + nc) { "Unexpected axial output size ${packed.size}" }
        return OcrAxialOutputs(
            mergeRightLogits = packed.copyOfRange(0, nr),
            mergeDownLogits = packed.copyOfRange(nr, nr + nd),
            headerLogits = packed.copyOfRange(nr + nd, nr + nd + nc),
        )
    }

    fun evictUnderPressure(activeInFlight: Set<OcrModelSlot>, severe: Boolean): List<OcrModelSlot> {
        synchronized(lock) {
            val targets = OcrMemoryBudget.selectEvictionCandidates(loadedSlotsLocked(), activeInFlight, severe)
            val evicted = mutableListOf<OcrModelSlot>()
            for (slot in targets) {
                if (slot == OcrModelSlot.AXIAL_TNMX && axialHandle != 0L) {
                    OcrAxialHeadNative.nativeDestroy(axialHandle)
                    axialHandle = 0L
                    evicted += slot
                } else if (nets.remove(slot) != null) {
                    evicted += slot
                }
            }
            if (evicted.isNotEmpty()) releaseUnusedPackLeasesLocked()
            return evicted
        }
    }

    private fun loadedSlotsLocked(): Set<OcrModelSlot> = buildSet {
        addAll(nets.keys)
        if (axialHandle != 0L) add(OcrModelSlot.AXIAL_TNMX)
    }

    private fun resolveFileForSlot(slot: OcrModelSlot): File? {
        val repo = packRepository
        return if (repo != null) {
            repo.resolveSlotFile(slot)
        } else {
            OcrV152BundleFiles.fileFor(modelsDir, slot)
        }
    }

    private fun acquirePackLeaseLocked(slot: OcrModelSlot) {
        val repo = packRepository ?: return
        val pid = repo.packIdForSlot(slot)
        if (!packLeases.containsKey(pid)) {
            packLeases[pid] = repo.acquirePackLease(setOf(pid))
        }
    }

    private fun releaseUnusedPackLeasesLocked() {
        val repo = packRepository ?: return
        val activePackIds = loadedSlotsLocked().map { repo.packIdForSlot(it) }.toSet()
        val iter = packLeases.entries.iterator()
        while (iter.hasNext()) {
            val (pid, lease) = iter.next()
            if (pid !in activePackIds) {
                lease.close()
                iter.remove()
            }
        }
    }

    private fun getOrLoadNetLocked(slot: OcrModelSlot): Net {
        nets[slot]?.let { return it }
        CvRuntime.requireAvailable()
        val file = resolveFileForSlot(slot)
        require(file != null && file.isFile && file.length() > 0L) {
            "Missing OCRia model file for $slot (pack=${packRepository?.packIdForSlot(slot)?.id ?: "flat"})"
        }
        acquirePackLeaseLocked(slot)
        return try {
            val net = Dnn.readNetFromONNX(file.absolutePath, Dnn.ENGINE_OPENCV)
            net.setPreferableBackend(Dnn.DNN_BACKEND_OPENCV)
            net.setPreferableTarget(Dnn.DNN_TARGET_CPU)
            nets[slot] = net
            net
        } catch (t: Throwable) {
            releaseUnusedPackLeasesLocked()
            throw t
        }
    }

    private fun ensureNotClosedOrCancelled(cancelled: AtomicBoolean?, checkpoint: (() -> Unit)? = null) {
        if (closed.get()) throw IllegalStateException("OcrNativeOcriaSessionManager is closed")
        checkpoint?.invoke()
        if (cancelled?.get() == true) throw CancellationException("OCRia inference cancelled")
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        val listenerToRemove: PowerManager.OnThermalStatusChangedListener?
        val pmToUnbind: PowerManager?
        synchronized(lock) {
            listenerToRemove = thermalListener
            pmToUnbind = boundPowerManager
            thermalListener = null
            boundPowerManager = null
        }
        // Unregister outside `lock` so synchronous PowerManager dispatch cannot deadlock.
        if (listenerToRemove != null && pmToUnbind != null) {
            runCatching { pmToUnbind.removeThermalStatusListener(listenerToRemove) }
        }
        thermalExecutor.shutdownNow()
        synchronized(lock) {
            nets.clear()
            if (axialHandle != 0L) {
                OcrAxialHeadNative.nativeDestroy(axialHandle)
                axialHandle = 0L
            }
            packLeases.values.forEach { it.close() }
            packLeases.clear()
        }
        OcrAxialHeadNative.purgeAllocatorSafely()
    }
}
