package com.veilframe.app.media.preview

import android.graphics.Bitmap
import com.veilframe.app.media.ImageEditState
import com.veilframe.app.media.transform.ImageTransformEngine

/**
 * Rendering source/edit isolation for the authoritative main Image Studio
 * preview. Never mutates or recycles [source]. When [ImageTransformEngine] emits a new
 * Bitmap in stages 1-6, avoids an unnecessary upfront full-frame copy; copies only
 * when identity transforms return [source].
 */
object IsolatedImagePreviewRenderer {
    fun render(
        source: Bitmap,
        state: ImageEditState,
        originalWidth: Int,
        originalHeight: Int
    ): Bitmap {
        require(!source.isRecycled) { "Preview source was already retired" }
        val result = ImageTransformEngine.transform(
            src = source,
            state = state,
            origFullW = originalWidth,
            origFullH = originalHeight,
            useFullRes = false,
            mutateInputAllowed = false
        )
        return if (result === source) {
            source.copy(Bitmap.Config.ARGB_8888, false)
                ?: throw IllegalStateException("Unable to allocate an isolated preview bitmap")
        } else {
            result
        }
    }
}
