package com.veilframe.app.pdf.ui

import kotlin.math.sqrt

/** Bound both dimensions and pixels before allocating a canvas preview. */
internal object SignatureCanvasRenderBudget {
    fun dimensions(width: Int, height: Int, maxPixels: Long=4_000_000L): Pair<Int,Int> {
        require(width > 0 && height > 0 && maxPixels>0)
        val limit=minOf(4_000_000L,maxPixels)
        val scale = minOf(1.6,4096.0/width,4096.0/height,
            sqrt(limit.toDouble()/(width.toDouble()*height)))
        val w=(width*scale).toInt().coerceAtLeast(1).coerceAtMost(limit.toInt())
        val h=(height*scale).toInt().coerceAtLeast(1).coerceAtMost((limit/w).toInt())
        return w to h
    }

    fun attempts(width: Int,height: Int,cacheKiB: Int): List<Pair<Int,Int>> {
        require(cacheKiB>0)
        // Reserve half the cache for neighbouring visible pages.
        val pixels=minOf(4_000_000L,cacheKiB.toLong()*1024/8).coerceAtLeast(1)
        return listOf(pixels,pixels/4,pixels/16,pixels/64).map {
            dimensions(width,height,it.coerceAtLeast(1))
        }.distinct()
    }

    internal fun <T: Any> renderWithFallback(attempts: List<Pair<Int,Int>>,
        render: (Pair<Int,Int>)->T): T {
        require(attempts.isNotEmpty())
        var failure: Throwable?=null
        for(size in attempts) {
            try { return render(size) }
            catch(e: OutOfMemoryError) { failure=e }
            catch(e: IllegalArgumentException) { failure=e }
            catch(e: kotlinx.coroutines.CancellationException) { throw e }
            catch(e: IllegalStateException) { failure=e }
        }
        throw java.io.IOException("Could not render reduced-resolution PDF preview",failure)
    }
}
