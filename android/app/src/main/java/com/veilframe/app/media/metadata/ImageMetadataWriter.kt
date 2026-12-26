package com.veilframe.app.media.metadata

import android.util.Log
import androidx.exifinterface.media.ExifInterface
import com.veilframe.app.media.ImageEditState
import java.io.File

/**
 * Dedicated metadata writer for Image Studio exports.
 * Writes user-selected EXIF tags (Make, Model, Software, DateTime, GPS) to output JPEG files.
 * Architecturally separated from ImageMetadataSanitizer (which strips metadata).
 */
object ImageMetadataWriter {

    private const val TAG = "VeilFrame.ImageMetadataWriter"

    fun hasCustomTags(state: ImageEditState): Boolean =
        state.exifMake.isNotBlank() || state.exifModel.isNotBlank() ||
            state.exifSoftware.isNotBlank() || state.exifDateTime.isNotBlank() || state.exifGps.isNotBlank()

    fun applyMetadata(file: File, state: ImageEditState, dpi: Int? = null): Boolean {
        if (!file.exists()) return false
        if (state.stripExif) return true // Handled by sanitization path

        if (!hasCustomTags(state) && dpi == null) return true

        return try {
            val exif = ExifInterface(file.absolutePath)

            if (state.exifMake.isNotBlank()) {
                exif.setAttribute(ExifInterface.TAG_MAKE, state.exifMake.trim())
            }
            if (state.exifModel.isNotBlank()) {
                exif.setAttribute(ExifInterface.TAG_MODEL, state.exifModel.trim())
            }
            if (state.exifSoftware.isNotBlank()) {
                exif.setAttribute(ExifInterface.TAG_SOFTWARE, state.exifSoftware.trim())
            }
            if (state.exifDateTime.isNotBlank()) {
                exif.setAttribute(ExifInterface.TAG_DATETIME, state.exifDateTime.trim())
            }
            if (state.exifGps.isNotBlank()) {
                val parts = state.exifGps.split(",")
                require(parts.size == 2) { "GPS requires latitude, longitude" }
                val lat = parts[0].trim().toDoubleOrNull()
                val lon = parts[1].trim().toDoubleOrNull()
                require(lat != null && lon != null && lat in -90.0..90.0 && lon in -180.0..180.0) {
                    "Invalid GPS coordinates"
                }
                exif.setLatLong(lat, lon)
            }
            if (dpi != null) {
                exif.setAttribute(ExifInterface.TAG_X_RESOLUTION, "$dpi/1")
                exif.setAttribute(ExifInterface.TAG_Y_RESOLUTION, "$dpi/1")
                exif.setAttribute(ExifInterface.TAG_RESOLUTION_UNIT, "2")
            }
            // Pixels were baked upright before encoding; keep orientation normal so viewers never double-rotate.
            exif.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())

            exif.saveAttributes()
            Log.d(TAG, "Successfully wrote custom EXIF attributes to: ${file.name}")
            true
        } catch (e: Exception) {
            Log.w(TAG, "Failed to write EXIF attributes: ${e.message}", e)
            false
        }
    }
}
