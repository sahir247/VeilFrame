package com.veilframe.app.cv.segmentation.rembg

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import kotlin.math.max
import kotlin.math.min
import androidx.core.graphics.scale

/**
 * Image decoding, EXIF orientation correction, and aspect scaling utilities
 * ported 1:1 from Cel-Android.
 */
object RembgImageUtils {

    const val MAX_DISPLAY_PX = 2048
    const val MAX_MATTING_DIMENSION = 4096

    fun decodeOrientedBitmap(bytes: ByteArray, maxDimension: Int? = null, inMutable: Boolean = false): Bitmap =
        decodeOrientedBitmap(RembgImageSource.Bytes(bytes), maxDimension, inMutable)

    internal fun decodeOrientedBitmap(source: RembgImageSource, maxDimension: Int? = null, inMutable: Boolean = false): Bitmap {
        require(maxDimension == null || maxDimension > 0) { "maxDimension must be positive" }
        // EXIF parsing traverses metadata: read it once for bounds and orientation.
        val orientation = readOrientation(source)
        val options = BitmapFactory.Options().apply {
            this.inMutable = inMutable
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        if (maxDimension != null) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            source.decode(bounds)
            val orientedWidth = if (requiresSwap(orientation)) bounds.outHeight else bounds.outWidth
            val orientedHeight = if (requiresSwap(orientation)) bounds.outWidth else bounds.outHeight
            require(orientedWidth > 0 && orientedHeight > 0) { "Could not read image dimensions" }
            options.inSampleSize = sampleSizeForMax(orientedWidth, orientedHeight, maxDimension)
        }
        val bitmap = source.decode(options)
            ?: throw IllegalArgumentException("Could not decode image")
        val oriented = try {
            applyOrientation(orientation, bitmap)
        } catch (failure: Throwable) {
            if (!bitmap.isRecycled) bitmap.recycle()
            throw failure
        }
        if (maxDimension == null || (oriented.width <= maxDimension && oriented.height <= maxDimension)) {
            return oriented
        }
        return try {
            val scaled = scaleToFit(oriented, maxDimension, maxDimension)
            if (scaled !== oriented) oriented.recycle()
            scaled
        } catch (failure: Throwable) {
            if (!oriented.isRecycled) oriented.recycle()
            throw failure
        }
    }

    /** A preview/analysis decode may reduce quality, never the immutable staged original. */
    internal fun previewEdges(maxDimension: Int, availableBytes: Long): List<Int> {
        require(maxDimension > 0)
        val usable=(availableBytes-24L*1024*1024).coerceAtLeast(0)
        val budgetEdge=kotlin.math.sqrt(usable/12.0).toInt().coerceAtLeast(256)
        val first=minOf(maxDimension,budgetEdge)
        val floor=minOf(first,256)
        return generateSequence(first) { edge ->
            if(edge<=floor) null else maxOf(floor,edge/2)
        }.toList()
    }

    internal fun <T : Any> retryPreview(edges: List<Int>, checkpoint: () -> Unit = {},
        decode: (Int) -> T): T {
        require(edges.isNotEmpty())
        var failure: Throwable? = null
        for(edge in edges) {
            checkpoint()
            try { return decode(edge) }
            catch(e: OutOfMemoryError) { failure=e }
            catch(e: IllegalArgumentException) { failure=e }
            catch(e: java.io.IOException) { failure=e }
        }
        throw java.io.IOException("Could not decode even a reduced-resolution image preview",failure)
    }

    internal fun decodeAdaptivePreview(source: RembgImageSource,maxDimension: Int,inMutable: Boolean=false,
        checkpoint: () -> Unit = {}): Bitmap {
        val runtime=Runtime.getRuntime()
        val available=runtime.maxMemory()-runtime.totalMemory()+runtime.freeMemory()
        return retryPreview(previewEdges(maxDimension,available),checkpoint) { edge ->
            try { decodeOrientedBitmap(source,edge,inMutable) }
            catch(failure: IllegalArgumentException) {
                // BitmapFactory cannot decode every format supported by the platform.
                // ImageDecoder applies EXIF itself; cap its output before allocating.
                if(source !is RembgImageSource.Staged) throw failure
                android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(source.file)) { decoder,info,_ ->
                    val w=info.size.width;val h=info.size.height
                    require(w>0 && h>0)
                    val scale=minOf(1.0,edge.toDouble()/maxOf(w,h))
                    decoder.setTargetSize(maxOf(1,(w*scale).toInt()),maxOf(1,(h*scale).toInt()))
                    decoder.allocator=android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.isMutableRequired=inMutable
                }
            }
        }
    }

    // Reserve memory for EXIF rotation, original RGB, composited output and edge passes.
    // The cap is deliberately conservative; a Bitmap-returning API cannot promise arbitrary sizes.
    internal fun canCompositeOriginal(width: Int, height: Int, availableBytes: Long): Boolean {
        if (width <= 0 || height <= 0 || max(width, height) > 16384) return false
        val pixels = width.toLong() * height
        return pixels <= 24_000_000L && pixels * 16L <= (availableBytes - 24L * 1024 * 1024).coerceAtLeast(0)
    }

    internal fun decodeCompositeSource(
        source: RembgImageSource,
        analysis: Bitmap,
        info: RembgSourceInfo,
        warnings: MutableList<String>
    ): Bitmap {
        if (analysis.width == info.width && analysis.height == info.height) return analysis
        val runtime = Runtime.getRuntime()
        val available = runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory())
        if (canCompositeOriginal(info.width, info.height, available)) {
            val original = try { decodeOrientedBitmap(source) }
                catch (_: OutOfMemoryError) { null }
                catch (_: IllegalArgumentException) { null }
            if (original != null) {
                if (original.width == info.width && original.height == info.height) return original
                original.recycle()
            }
        }
        warnings.add(0, "Memory-limited output before trim: ${analysis.width}×${analysis.height}; original: ${info.width}×${info.height}.")
        return analysis
    }

    fun orientedDimensions(bytes: ByteArray): Pair<Int, Int> =
        orientedDimensions(RembgImageSource.Bytes(bytes))

    internal fun orientedDimensions(source: RembgImageSource): Pair<Int, Int> {
        val info = sourceInfo(source)
        return info.width to info.height
    }

    internal fun sourceInfo(source: RembgImageSource): RembgSourceInfo {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        source.decode(options)
        val swap = requiresSwap(readOrientation(source))
        val width = if (swap) options.outHeight else options.outWidth
        val height = if (swap) options.outWidth else options.outHeight
        if(width>0 && height>0) return RembgSourceInfo(width,height,options.outMimeType ?: "unknown",source.size)
        // Keep import and inference admission consistent when only ImageDecoder
        // understands the staged codec. Its header already reflects orientation.
        if(source is RembgImageSource.Staged) {
            var result: RembgSourceInfo?=null
            val probe=android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(source.file)) { decoder,info,_ ->
                require(info.size.width>0 && info.size.height>0)
                result=RembgSourceInfo(info.size.width,info.size.height,info.mimeType,source.size)
                decoder.setTargetSize(1,1)
                decoder.allocator=android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
            }
            probe.recycle()
            return checkNotNull(result)
        }
        throw IllegalArgumentException("Could not read image dimensions")
    }

    fun scaleToFit(bitmap: Bitmap, maxWidth: Int, maxHeight: Int): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= maxWidth && h <= maxHeight) return bitmap
        val scale = min(maxWidth.toFloat() / w, maxHeight.toFloat() / h)
        val nw = max(1, (w * scale).toInt())
        val nh = max(1, (h * scale).toInt())
        return bitmap.scale(nw, nh)
    }

    private fun applyOrientation(orientation: Int, bitmap: Bitmap): Bitmap {
        if (orientation == ExifInterface.ORIENTATION_NORMAL ||
            orientation == ExifInterface.ORIENTATION_UNDEFINED
        ) {
            return bitmap
        }
        val matrix = orientationMatrix(orientation)
        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (rotated !== bitmap) {
            bitmap.recycle()
        }
        return rotated
    }

    internal fun sampleSizeForMax(width: Int, height: Int, maxDimension: Int): Int {
        require(width > 0 && height > 0 && maxDimension > 0)
        var sample = 1L
        val largest = max(width, height).toLong()
        // Bound the actual decoder intermediate, not only the final scaled bitmap.
        while ((largest + sample - 1) / sample > maxDimension) sample *= 2
        return sample.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    internal fun readOrientation(source: RembgImageSource): Int =
        try {
            source.open().use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            }
        } catch (_: java.io.IOException) {
            ExifInterface.ORIENTATION_NORMAL
        }

    private fun requiresSwap(orientation: Int): Boolean =
        orientation == ExifInterface.ORIENTATION_ROTATE_90 ||
            orientation == ExifInterface.ORIENTATION_ROTATE_270 ||
            orientation == ExifInterface.ORIENTATION_TRANSPOSE ||
            orientation == ExifInterface.ORIENTATION_TRANSVERSE

    private fun orientationMatrix(orientation: Int): Matrix {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL ->
                matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 ->
                matrix.postRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL ->
                matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 ->
                matrix.postRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(-90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 ->
                matrix.postRotate(-90f)
        }
        return matrix
    }
}
