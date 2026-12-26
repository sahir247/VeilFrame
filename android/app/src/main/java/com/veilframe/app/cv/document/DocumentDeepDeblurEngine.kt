package com.veilframe.app.cv.document

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.TensorBuffer
import com.veilframe.app.cv.core.LiteRtEnvironment
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import androidx.core.graphics.createBitmap

/**
 * Explicit opt-in single-page neural document deblurring backed by the bundled
 * `assets/models/deblur/Deblurring_0209_BCHW.tflite` LiteRT model (1,902,704 bytes).
 *
 * Model contract verified directly against the TFLite FlatBuffer and ColorOS `libscan_engine_decode.so`
 * (`SRModel::SRModel` / `SRModel::forward`):
 * - Input tensor `[0]`: `serving_default_input.1:0`, `FLOAT32 [1, 1, 127, 127]` (single-channel luma)
 * - Output tensor `[2]`: `PartitionedCall:0` (`114`), `FLOAT32 [1, 1, 127, 127]`
 *   (indices `0` and `1` are auxiliary `31x31` and `63x63` heads)
 * - Input normalization: `((grayU8 / 255f) - 0.576f) / 0.322f`
 * - Output denormalization: `clamp(((y * 0.322f) + 0.576f) * 255f, 0f, 255f)`
 *
 * Applies seamless 2D raised-cosine (Hann) overlap-add tiling across luminance only, shifting
 * RGB channels uniformly by `(Y_out - Y_in)` so neutral paper stays neutral and colored ink/stamps
 * preserve hue. Pages larger than [MAX_WORK_EDGE] apply the bilinearly upsampled luma delta so
 * full-resolution detail is never blurred by downscaling.
 */
object DocumentDeepDeblurEngine {
    private const val TAG = "DocumentDeepDeblur"
    const val MODEL_ASSET_PATH = "models/deblur/Deblurring_0209_BCHW.tflite"
    const val EXPECTED_MODEL_BYTES = 1_902_704L
    const val EXPECTED_MODEL_SHA256 = "aecbb563c2e4b6a71037aa2d4a94ffb9ceafca1528265d98e98997579a5e4dd1"

    const val TILE_SIZE = 127
    const val TILE_STRIDE = 96
    const val TILE_ELEMENTS = TILE_SIZE * TILE_SIZE
    const val OUTPUT_TENSOR_INDEX = 2
    const val MAX_WORK_EDGE = 1280

    const val INPUT_MEAN = 0.576f
    const val INPUT_STD = 0.322f
    const val INPUT_INV_STD = 3.1055901f // 1f / 0.322f

    private const val MIN_WINDOW_WEIGHT = 1e-3f

    private val modelLock = ReentrantLock()
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "vf-deblur-litert").apply { isDaemon = true }
    }

    @Volatile private var compiledModel: CompiledModel? = null
    private var inputBuffers: List<TensorBuffer> = emptyList()
    private var outputBuffers: List<TensorBuffer> = emptyList()
    private var modelFile: File? = null

    @Volatile
    var isGpuAccelerated: Boolean = false
        private set

    @Volatile
    var lastInferenceTimeMs: Long = 0L
        private set

    private val hannWindow1D: FloatArray = buildWindow1D(TILE_SIZE)

    fun isModelAvailable(context: Context): Boolean {
        val appContext = context.applicationContext
        val privateCopy = File(appContext.filesDir, MODEL_ASSET_PATH)
        if (privateCopy.isFile && privateCopy.length() == EXPECTED_MODEL_BYTES) return true
        return try {
            appContext.assets.openFd(MODEL_ASSET_PATH).use { it.length == EXPECTED_MODEL_BYTES }
        } catch (_: Exception) {
            try {
                appContext.assets.open(MODEL_ASSET_PATH).use { true }
            } catch (_: Exception) {
                false
            }
        }
    }

    internal fun normalizeInput(gray0to255: Float): Float =
        ((gray0to255 / 255f) - INPUT_MEAN) * INPUT_INV_STD

    internal fun denormalizeOutput(normValue: Float): Float =
        (((normValue * INPUT_STD) + INPUT_MEAN) * 255f).coerceIn(0f, 255f)

    internal fun buildWindow1D(size: Int = TILE_SIZE): FloatArray {
        require(size >= 1)
        if (size == 1) return floatArrayOf(1f)
        return FloatArray(size) { i ->
            val phase = 2.0 * PI * (i + 0.5) / size.toDouble()
            (0.5 - 0.5 * cos(phase)).toFloat().coerceAtLeast(MIN_WINDOW_WEIGHT)
        }
    }

    internal fun buildTileStarts(
        length: Int,
        tileSize: Int = TILE_SIZE,
        stride: Int = TILE_STRIDE,
    ): IntArray {
        require(length >= 1 && tileSize >= 1 && stride in 1..tileSize)
        if (length <= tileSize) return intArrayOf(0)
        val starts = ArrayList<Int>()
        var pos = 0
        val lastStart = length - tileSize
        while (pos < lastStart) {
            starts += pos
            pos += stride
        }
        starts += lastStart
        return starts.toIntArray()
    }

    /**
     * Pure-Kotlin tiled overlap-add luminance deblurring with border clamp-to-edge padding
     * and 2D raised-cosine Hann blending. Unit-testable without LiteRT or Android runtime.
     */
    internal fun deblurLumaTiled(
        luma: FloatArray,
        width: Int,
        height: Int,
        runTile: (FloatArray) -> FloatArray,
        checkpoint: () -> Unit = {},
    ): FloatArray {
        require(width > 0 && height > 0 && luma.size == width * height) {
            "Invalid luma plane dimensions: ${width}x$height (size=${luma.size})"
        }
        val xs = buildTileStarts(width, TILE_SIZE, TILE_STRIDE)
        val ys = buildTileStarts(height, TILE_SIZE, TILE_STRIDE)
        val accum = FloatArray(width * height)
        val weights = FloatArray(width * height)
        val tileIn = FloatArray(TILE_ELEMENTS)

        for (y0 in ys) {
            for (x0 in xs) {
                checkpoint()
                for (ty in 0 until TILE_SIZE) {
                    val sy = (y0 + ty).coerceIn(0, height - 1)
                    val srcRow = sy * width
                    val dstRow = ty * TILE_SIZE
                    for (tx in 0 until TILE_SIZE) {
                        val sx = (x0 + tx).coerceIn(0, width - 1)
                        tileIn[dstRow + tx] = normalizeInput(luma[srcRow + sx])
                    }
                }
                val tileOut = runTile(tileIn)
                require(tileOut.size == TILE_ELEMENTS) {
                    "Deblur output tensor size mismatch: expected $TILE_ELEMENTS, got ${tileOut.size}"
                }
                for (ty in 0 until TILE_SIZE) {
                    val sy = y0 + ty
                    if (sy >= height) break
                    val wy = hannWindow1D[ty]
                    val srcRow = ty * TILE_SIZE
                    val dstRow = sy * width
                    for (tx in 0 until TILE_SIZE) {
                        val sx = x0 + tx
                        if (sx >= width) break
                        val raw = tileOut[srcRow + tx]
                        check(raw.isFinite()) { "Deblur model emitted non-finite output value" }
                        val w = wy * hannWindow1D[tx]
                        val idx = dstRow + sx
                        accum[idx] += denormalizeOutput(raw) * w
                        weights[idx] += w
                    }
                }
            }
        }
        return FloatArray(width * height) { i ->
            val w = weights[i]
            if (w > 0f) (accum[i] / w).coerceIn(0f, 255f) else luma[i].coerceIn(0f, 255f)
        }
    }

    /** Bilinear area-safe downsample of a single-channel float luma plane. */
    internal fun resizeBilinear(src: FloatArray, srcW: Int, srcH: Int, dstW: Int, dstH: Int): FloatArray {
        if (srcW == dstW && srcH == dstH) return src.copyOf()
        val dst = FloatArray(dstW * dstH)
        val scaleX = if (dstW > 1) (srcW - 1).toFloat() / (dstW - 1).toFloat() else 0f
        val scaleY = if (dstH > 1) (srcH - 1).toFloat() / (dstH - 1).toFloat() else 0f
        for (y in 0 until dstH) {
            val fy = y * scaleY
            val y0 = fy.toInt().coerceIn(0, srcH - 1)
            val y1 = min(y0 + 1, srcH - 1)
            val wy = fy - y0
            val r0 = y0 * srcW
            val r1 = y1 * srcW
            val dstRow = y * dstW
            for (x in 0 until dstW) {
                val fx = x * scaleX
                val x0 = fx.toInt().coerceIn(0, srcW - 1)
                val x1 = min(x0 + 1, srcW - 1)
                val wx = fx - x0
                val top = src[r0 + x0] * (1f - wx) + src[r0 + x1] * wx
                val bot = src[r1 + x0] * (1f - wx) + src[r1 + x1] * wx
                dst[dstRow + x] = top * (1f - wy) + bot * wy
            }
        }
        return dst
    }

    /** Compute full-resolution luma by adding the upsampled delta `(deblurWork - origWork)`. */
    internal fun applyResidualDelta(
        fullLuma: FloatArray,
        fullW: Int,
        fullH: Int,
        origWork: FloatArray,
        deblurWork: FloatArray,
        workW: Int,
        workH: Int,
    ): FloatArray {
        if (fullW == workW && fullH == workH) return deblurWork
        val deltaWork = FloatArray(origWork.size) { i -> deblurWork[i] - origWork[i] }
        val deltaFull = resizeBilinear(deltaWork, workW, workH, fullW, fullH)
        return FloatArray(fullLuma.size) { i -> (fullLuma[i] + deltaFull[i]).coerceIn(0f, 255f) }
    }

    /**
     * Blocking, cancellable single-page Deep Unblur call safe from CvRuntime worker threads.
     * Always serializes LiteRT model creation/inference/close onto [executor].
     */
    fun deblurBlocking(
        context: Context,
        source: Bitmap,
        checkpoint: () -> Unit = {},
    ): Result<Bitmap> {
        require(!source.isRecycled && source.width > 0 && source.height > 0) {
            "Invalid bitmap for Deep Unblur"
        }
        val appContext = context.applicationContext
        val future = executor.submit<Result<Bitmap>> {
            val startMs = SystemClock.elapsedRealtime()
            try {
                checkpoint()
                val model = modelLock.withLock {
                    getOrInitCompiledModelLocked(appContext, checkpoint)
                }
                val srcW = source.width
                val srcH = source.height
                val pixels = IntArray(srcW * srcH)
                source.getPixels(pixels, 0, srcW, 0, 0, srcW, srcH)

                val fullLuma = FloatArray(pixels.size) { i ->
                    val p = pixels[i]
                    val r = (p ushr 16) and 0xFF
                    val g = (p ushr 8) and 0xFF
                    val b = p and 0xFF
                    0.299f * r + 0.587f * g + 0.114f * b
                }

                val longEdge = max(srcW, srcH)
                val (workW, workH) = if (longEdge > MAX_WORK_EDGE) {
                    val scale = MAX_WORK_EDGE.toFloat() / longEdge.toFloat()
                    (srcW * scale).roundToInt().coerceAtLeast(1) to
                        (srcH * scale).roundToInt().coerceAtLeast(1)
                } else {
                    srcW to srcH
                }
                val workLuma = if (workW != srcW || workH != srcH) {
                    resizeBilinear(fullLuma, srcW, srcH, workW, workH)
                } else {
                    fullLuma
                }

                val deblurredWork = modelLock.withLock {
                    val inBuf = inputBuffers[0]
                    val outBuf = outputBuffers[OUTPUT_TENSOR_INDEX]
                    deblurLumaTiled(
                        luma = workLuma,
                        width = workW,
                        height = workH,
                        runTile = { tile ->
                            inBuf.writeFloat(tile)
                            model.run(inputBuffers, outputBuffers)
                            outBuf.readFloat()
                        },
                        checkpoint = checkpoint,
                    )
                }
                checkpoint()

                val targetLuma = applyResidualDelta(
                    fullLuma = fullLuma,
                    fullW = srcW,
                    fullH = srcH,
                    origWork = workLuma,
                    deblurWork = deblurredWork,
                    workW = workW,
                    workH = workH,
                )

                // Uniform deltaY preserves chroma differences (Cr/Cb) and neutral gray paper.
                val outPixels = IntArray(pixels.size) { i ->
                    val p = pixels[i]
                    val a = p and 0xFF000000.toInt()
                    val r = (p ushr 16) and 0xFF
                    val g = (p ushr 8) and 0xFF
                    val b = p and 0xFF
                    val delta = targetLuma[i] - fullLuma[i]
                    val nr = (r + delta).roundToInt().coerceIn(0, 255)
                    val ng = (g + delta).roundToInt().coerceIn(0, 255)
                    val nb = (b + delta).roundToInt().coerceIn(0, 255)
                    a or (nr shl 16) or (ng shl 8) or nb
                }
                val outBmp = createBitmap(srcW, srcH, Bitmap.Config.ARGB_8888)
                outBmp.setPixels(outPixels, 0, srcW, 0, 0, srcW, srcH)
                lastInferenceTimeMs = SystemClock.elapsedRealtime() - startMs
                Log.i(
                    TAG,
                    "Deep Unblur finished ${srcW}x$srcH (work=${workW}x$workH, gpu=$isGpuAccelerated) in ${lastInferenceTimeMs}ms",
                )
                Result.success(outBmp)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (oom: OutOfMemoryError) {
                Result.failure(IllegalStateException("Deep Unblur ran out of memory", oom))
            } catch (t: Throwable) {
                Result.failure(t)
            }
        }
        return try {
            future.get()
        } catch (interrupted: InterruptedException) {
            future.cancel(true)
            Thread.currentThread().interrupt()
            Result.failure(kotlinx.coroutines.CancellationException("Deep Unblur interrupted"))
        } catch (exec: java.util.concurrent.ExecutionException) {
            val cause = exec.cause ?: exec
            if (cause is kotlinx.coroutines.CancellationException) throw cause
            Result.failure(cause)
        }
    }

    fun release() {
        executor.execute {
            modelLock.withLock { closeLocked() }
        }
    }

    private fun ensureVerifiedModelFile(context: Context, checkpoint: () -> Unit): File {
        val target = File(context.filesDir, MODEL_ASSET_PATH)
        if (target.isFile && target.length() == EXPECTED_MODEL_BYTES && sha256Hex(target) == EXPECTED_MODEL_SHA256) {
            return target
        }
        checkpoint()
        target.parentFile?.mkdirs()
        val temp = File(target.parentFile, "${target.name}.${System.nanoTime()}.tmp")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            context.assets.open(MODEL_ASSET_PATH).use { input ->
                temp.outputStream().buffered().use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        checkpoint()
                        val n = input.read(buf)
                        if (n < 0) break
                        digest.update(buf, 0, n)
                        output.write(buf, 0, n)
                        total += n
                    }
                    output.flush()
                }
            }
            val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
            check(total == EXPECTED_MODEL_BYTES && actualHash == EXPECTED_MODEL_SHA256) {
                "Bundled Deep Unblur model verification failed (bytes=$total)"
            }
            if (target.exists()) target.delete()
            check(temp.renameTo(target)) { "Could not commit verified Deep Unblur model file" }
            return target
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    private fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun getOrInitCompiledModelLocked(context: Context, checkpoint: () -> Unit): CompiledModel {
        compiledModel?.let { return it }
        val verifiedFile = ensureVerifiedModelFile(context, checkpoint)
        val environment = LiteRtEnvironment.get(context)
        val gpuAvailable = LiteRtEnvironment.isGpuAcceleratorSafe() && runCatching {
            environment.getAvailableAccelerators().contains(Accelerator.GPU)
        }.getOrDefault(false)
        val cpuThreads = minOf(4, maxOf(2, Runtime.getRuntime().availableProcessors() / 2))

        data class ReadyModel(
            val model: CompiledModel,
            val inputs: List<TensorBuffer>,
            val outputs: List<TensorBuffer>,
            val gpu: Boolean,
        )

        fun createAndWarm(options: CompiledModel.Options, gpu: Boolean): ReadyModel {
            var model: CompiledModel? = null
            var inputs: List<TensorBuffer> = emptyList()
            var outputs: List<TensorBuffer> = emptyList()
            try {
                model = CompiledModel.create(verifiedFile.absolutePath, options, environment)
                inputs = model.createInputBuffers()
                outputs = model.createOutputBuffers()
                check(inputs.isNotEmpty() && outputs.size > OUTPUT_TENSOR_INDEX) {
                    "Deep Unblur model must expose >=1 input and >=${OUTPUT_TENSOR_INDEX + 1} outputs (got ${inputs.size}/${outputs.size})"
                }
                inputs[0].writeFloat(FloatArray(TILE_ELEMENTS))
                model.run(inputs, outputs)
                val warm = outputs[OUTPUT_TENSOR_INDEX].readFloat()
                check(warm.size == TILE_ELEMENTS && warm.all { it.isFinite() }) {
                    "Invalid Deep Unblur warm-up output (size=${warm.size})"
                }
                checkpoint()
                return ReadyModel(model, inputs, outputs, gpu)
            } catch (t: Throwable) {
                outputs.forEach { runCatching { it.close() } }
                inputs.forEach { runCatching { it.close() } }
                runCatching { model?.close() }
                throw t
            }
        }

        val ready = if (gpuAvailable) {
            try {
                val gpuOpts = CompiledModel.Options(Accelerator.GPU, Accelerator.CPU).apply {
                    cpuOptions = CompiledModel.CpuOptions(numThreads = cpuThreads, xnnPackFlags = 0x23)
                }
                createAndWarm(gpuOpts, gpu = true)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (gpuError: Exception) {
                checkpoint()
                Log.w(TAG, "LiteRT GPU setup failed for Deep Unblur; falling back to CPU", gpuError)
                val cpuOpts = CompiledModel.Options(Accelerator.CPU).apply {
                    cpuOptions = CompiledModel.CpuOptions(numThreads = cpuThreads, xnnPackFlags = 0x23)
                }
                createAndWarm(cpuOpts, gpu = false)
            }
        } else {
            val cpuOpts = CompiledModel.Options(Accelerator.CPU).apply {
                cpuOptions = CompiledModel.CpuOptions(numThreads = cpuThreads, xnnPackFlags = 0x23)
            }
            createAndWarm(cpuOpts, gpu = false)
        }

        compiledModel = ready.model
        inputBuffers = ready.inputs
        outputBuffers = ready.outputs
        isGpuAccelerated = ready.gpu
        modelFile = verifiedFile
        Log.i(TAG, "Deep Unblur CompiledModel ready (gpu=$isGpuAccelerated, threads=$cpuThreads)")
        return ready.model
    }

    private fun closeLocked() {
        outputBuffers.forEach { runCatching { it.close() } }
        inputBuffers.forEach { runCatching { it.close() } }
        outputBuffers = emptyList()
        inputBuffers = emptyList()
        runCatching { compiledModel?.close() }
        compiledModel = null
        modelFile = null
    }
}
