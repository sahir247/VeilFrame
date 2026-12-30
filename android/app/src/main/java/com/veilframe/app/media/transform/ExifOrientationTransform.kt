package com.veilframe.app.media.transform

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Rect
import android.net.Uri
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.InputStream

/**
 * Output-to-raw-sensor coordinate mapper for all eight TIFF/EXIF orientation tags.
 * Shared across image preview/export baking, region-decoded PII scanning, strip export,
 * and background removal so every subsystem agrees on upright pixel geometry.
 */
internal class ExifRasterGeometry(
    val rawWidth: Int,
    val rawHeight: Int,
    orientation: Int
) {
    val orientation: Int = ExifOrientationTransform.normalizeCode(orientation)
    val width: Int = if (this.orientation in 5..8) rawHeight else rawWidth
    val height: Int = if (this.orientation in 5..8) rawWidth else rawHeight

    fun rawX(x: Int, y: Int): Int = when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL,
        ExifInterface.ORIENTATION_ROTATE_180 -> rawWidth - 1 - x
        ExifInterface.ORIENTATION_TRANSPOSE,
        ExifInterface.ORIENTATION_ROTATE_90 -> y
        ExifInterface.ORIENTATION_TRANSVERSE,
        ExifInterface.ORIENTATION_ROTATE_270 -> rawWidth - 1 - y
        else -> x
    }

    fun rawY(x: Int, y: Int): Int = when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_180,
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> rawHeight - 1 - y
        ExifInterface.ORIENTATION_TRANSPOSE,
        ExifInterface.ORIENTATION_ROTATE_270 -> x
        ExifInterface.ORIENTATION_ROTATE_90,
        ExifInterface.ORIENTATION_TRANSVERSE -> rawHeight - 1 - x
        else -> y
    }

    /** Maps an upright display-space horizontal strip [y, y + rows) back to raw decoder coordinates. */
    fun strip(y: Int, rows: Int): Rect {
        require(y >= 0 && rows > 0 && y + rows <= height) {
            "Invalid EXIF strip [$y, ${y + rows}) for upright height $height"
        }
        return rawBounds(0, y, width, y + rows)
    }

    /** Maps an arbitrary upright display-space rectangle [left, top, right, bottom) into raw coordinates. */
    fun rawBounds(left: Int, top: Int, right: Int, bottom: Int): Rect {
        require(left in 0 until right && right <= width && top in 0 until bottom && bottom <= height) {
            "Invalid EXIF display rect [$left,$top,$right,$bottom] for ${width}x${height}"
        }
        val lastX = right - 1
        val lastY = bottom - 1
        val xs = intArrayOf(rawX(left, top), rawX(lastX, top), rawX(left, lastY), rawX(lastX, lastY))
        val ys = intArrayOf(rawY(left, top), rawY(lastX, top), rawY(left, lastY), rawY(lastX, lastY))
        return Rect(xs.min(), ys.min(), xs.max() + 1, ys.max() + 1)
    }
}

/**
 * Authoritative EXIF orientation reader and pixel-baking helper.
 * Android BitmapFactory leaves camera JPEG pixels unrotated and leaves orientation in EXIF metadata.
 * Baking orientation once at import/decode ensures preview, PII detection, and stripped exports align.
 */
object ExifOrientationTransform {
    private const val TAG = "VeilFrame.ExifOrientation"

    fun normalizeCode(orientation: Int): Int =
        if (orientation in ExifInterface.ORIENTATION_NORMAL..ExifInterface.ORIENTATION_ROTATE_270) {
            orientation
        } else {
            ExifInterface.ORIENTATION_NORMAL
        }

    fun swapsAxes(orientation: Int): Boolean = normalizeCode(orientation) in 5..8

    fun displayDimensions(rawWidth: Int, rawHeight: Int, orientation: Int): Pair<Int, Int> {
        return if (swapsAxes(orientation)) rawHeight to rawWidth else rawWidth to rawHeight
    }

    fun readOrientation(file: File): Int {
        if (!file.isFile || file.length() <= 0L) return ExifInterface.ORIENTATION_NORMAL
        return try {
            val exif = ExifInterface(file.absolutePath)
            normalizeCode(
                exif.getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            )
        } catch (e: Exception) {
            Log.d(TAG, "Unable to read EXIF orientation from ${file.name}: ${e.message}")
            ExifInterface.ORIENTATION_NORMAL
        }
    }

    fun readOrientation(resolver: ContentResolver, uri: Uri): Int {
        return try {
            resolver.openInputStream(uri)?.use { stream ->
                readOrientation(stream)
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (e: Exception) {
            Log.d(TAG, "Unable to read EXIF orientation from $uri: ${e.message}")
            ExifInterface.ORIENTATION_NORMAL
        }
    }

    fun readOrientation(stream: InputStream): Int {
        return try {
            val exif = ExifInterface(stream)
            normalizeCode(
                exif.getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            )
        } catch (e: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
    }

    /**
     * AndroidX ExifInterface convention: horizontal flip applies before clockwise rotation.
     * Returns null when [orientation] is identity ([ExifInterface.ORIENTATION_NORMAL] or invalid/0).
     */
    fun matrixFor(orientation: Int): Matrix? {
        val matrix = Matrix()
        when (normalizeCode(orientation)) {
            ExifInterface.ORIENTATION_NORMAL -> return null
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> {
                matrix.postScale(-1f, 1f)
                matrix.postRotate(180f)
            }
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postScale(-1f, 1f)
                matrix.postRotate(270f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postScale(-1f, 1f)
                matrix.postRotate(90f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            else -> return null
        }
        return matrix
    }

    /**
     * Applies [orientation] to [bitmap], returning an upright Bitmap.
     * If [orientation] is normal/identity, returns [bitmap] directly without copying.
     * When [recycleSource] is true and a new rotated bitmap is created, recycles [bitmap] cleanly.
     */
    fun applyToBitmap(bitmap: Bitmap, orientation: Int, recycleSource: Boolean = false): Bitmap {
        val matrix = matrixFor(orientation) ?: return bitmap
        return try {
            val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            if (recycleSource && rotated !== bitmap && !bitmap.isRecycled) {
                bitmap.recycle()
            }
            rotated
        } catch (t: Throwable) {
            if (t is OutOfMemoryError && recycleSource && !bitmap.isRecycled) {
                bitmap.recycle()
            }
            throw t
        }
    }
}
