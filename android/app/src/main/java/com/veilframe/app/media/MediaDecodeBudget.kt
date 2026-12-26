package com.veilframe.app.media

import android.graphics.Bitmap

internal object MediaDecodeBudget {
    fun sample(width: Int, height: Int, cap: Long): Int {
        require(width > 0 && height > 0 && cap > 0)
        var factor = 1
        fun pixels(): Long = ((width.toLong() + factor - 1) / factor) *
            ((height.toLong() + factor - 1) / factor)
        while (pixels() > cap && factor < (1 shl 30)) factor *= 2
        // BitmapFactory accepts power-of-two factors. Refuse a mathematically
        // impossible request rather than wrapping into a negative sample.
        require(pixels() <= cap) { "Image dimensions exceed decode budget" }
        return factor
    }

    fun admit(bitmap: Bitmap?, cap: Long): Bitmap? {
        if (bitmap == null) return null
        if (bitmap.width.toLong() * bitmap.height > cap) {
            bitmap.recycle()
            return null
        }
        return bitmap
    }
}
