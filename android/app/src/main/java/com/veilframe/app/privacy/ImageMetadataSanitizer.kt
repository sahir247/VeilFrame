package com.veilframe.app.privacy

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import com.veilframe.app.media.transform.ExifOrientationTransform
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale

/**
 * Native Image Privacy and Metadata Sanitization Engine.
 * Provides pixel re-encoding for privacy-oriented metadata removal and a best-effort
 * AndroidX ExifInterface path for callers that explicitly require lossless EXIF editing.
 * ExifInterface alone does not guarantee removal of IPTC, Photoshop, or every XMP block.
 */
object ImageMetadataSanitizer {

    private const val TAG = "VeilFrame.ImageSanitizer"

    /**
     * Exhaustive list of EXIF metadata tags to scrub, derived from the Kompact
     * reference architecture for complete privacy protection.
     */
    @Suppress("DEPRECATION")
    val ALL_EXIF_TAGS = arrayOf(
        ExifInterface.TAG_APERTURE_VALUE,
        ExifInterface.TAG_ARTIST,
        ExifInterface.TAG_BITS_PER_SAMPLE,
        ExifInterface.TAG_BODY_SERIAL_NUMBER,
        ExifInterface.TAG_BRIGHTNESS_VALUE,
        ExifInterface.TAG_CAMERA_OWNER_NAME,
        ExifInterface.TAG_CFA_PATTERN,
        ExifInterface.TAG_COLOR_SPACE,
        ExifInterface.TAG_COMPONENTS_CONFIGURATION,
        ExifInterface.TAG_COMPRESSED_BITS_PER_PIXEL,
        ExifInterface.TAG_COMPRESSION,
        ExifInterface.TAG_CONTRAST,
        ExifInterface.TAG_COPYRIGHT,
        ExifInterface.TAG_CUSTOM_RENDERED,
        ExifInterface.TAG_DATETIME,
        ExifInterface.TAG_DATETIME_DIGITIZED,
        ExifInterface.TAG_DATETIME_ORIGINAL,
        ExifInterface.TAG_DEFAULT_CROP_SIZE,
        ExifInterface.TAG_DEVICE_SETTING_DESCRIPTION,
        ExifInterface.TAG_DIGITAL_ZOOM_RATIO,
        ExifInterface.TAG_DNG_VERSION,
        ExifInterface.TAG_EXIF_VERSION,
        ExifInterface.TAG_EXPOSURE_BIAS_VALUE,
        ExifInterface.TAG_EXPOSURE_INDEX,
        ExifInterface.TAG_EXPOSURE_MODE,
        ExifInterface.TAG_EXPOSURE_PROGRAM,
        ExifInterface.TAG_EXPOSURE_TIME,
        ExifInterface.TAG_FILE_SOURCE,
        ExifInterface.TAG_FLASH,
        ExifInterface.TAG_FLASHPIX_VERSION,
        ExifInterface.TAG_FLASH_ENERGY,
        ExifInterface.TAG_FOCAL_LENGTH,
        ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
        ExifInterface.TAG_FOCAL_PLANE_RESOLUTION_UNIT,
        ExifInterface.TAG_FOCAL_PLANE_X_RESOLUTION,
        ExifInterface.TAG_FOCAL_PLANE_Y_RESOLUTION,
        ExifInterface.TAG_F_NUMBER,
        ExifInterface.TAG_GAIN_CONTROL,
        ExifInterface.TAG_GAMMA,
        ExifInterface.TAG_GPS_ALTITUDE,
        ExifInterface.TAG_GPS_ALTITUDE_REF,
        ExifInterface.TAG_GPS_AREA_INFORMATION,
        ExifInterface.TAG_GPS_DATESTAMP,
        ExifInterface.TAG_GPS_DEST_BEARING,
        ExifInterface.TAG_GPS_DEST_BEARING_REF,
        ExifInterface.TAG_GPS_DEST_DISTANCE,
        ExifInterface.TAG_GPS_DEST_DISTANCE_REF,
        ExifInterface.TAG_GPS_DEST_LATITUDE,
        ExifInterface.TAG_GPS_DEST_LATITUDE_REF,
        ExifInterface.TAG_GPS_DEST_LONGITUDE,
        ExifInterface.TAG_GPS_DEST_LONGITUDE_REF,
        ExifInterface.TAG_GPS_DIFFERENTIAL,
        ExifInterface.TAG_GPS_DOP,
        ExifInterface.TAG_GPS_H_POSITIONING_ERROR,
        ExifInterface.TAG_GPS_IMG_DIRECTION,
        ExifInterface.TAG_GPS_IMG_DIRECTION_REF,
        ExifInterface.TAG_GPS_LATITUDE,
        ExifInterface.TAG_GPS_LATITUDE_REF,
        ExifInterface.TAG_GPS_LONGITUDE,
        ExifInterface.TAG_GPS_LONGITUDE_REF,
        ExifInterface.TAG_GPS_MAP_DATUM,
        ExifInterface.TAG_GPS_MEASURE_MODE,
        ExifInterface.TAG_GPS_PROCESSING_METHOD,
        ExifInterface.TAG_GPS_SATELLITES,
        ExifInterface.TAG_GPS_SPEED,
        ExifInterface.TAG_GPS_SPEED_REF,
        ExifInterface.TAG_GPS_STATUS,
        ExifInterface.TAG_GPS_TIMESTAMP,
        ExifInterface.TAG_GPS_TRACK,
        ExifInterface.TAG_GPS_TRACK_REF,
        ExifInterface.TAG_GPS_VERSION_ID,
        ExifInterface.TAG_IMAGE_DESCRIPTION,
        ExifInterface.TAG_IMAGE_LENGTH,
        ExifInterface.TAG_IMAGE_UNIQUE_ID,
        ExifInterface.TAG_IMAGE_WIDTH,
        ExifInterface.TAG_INTEROPERABILITY_INDEX,
        ExifInterface.TAG_ISO_SPEED,
        ExifInterface.TAG_ISO_SPEED_LATITUDE_YYY,
        ExifInterface.TAG_ISO_SPEED_LATITUDE_ZZZ,
        ExifInterface.TAG_ISO_SPEED_RATINGS,
        ExifInterface.TAG_JPEG_INTERCHANGE_FORMAT,
        ExifInterface.TAG_JPEG_INTERCHANGE_FORMAT_LENGTH,
        ExifInterface.TAG_LENS_MAKE,
        ExifInterface.TAG_LENS_MODEL,
        ExifInterface.TAG_LENS_SERIAL_NUMBER,
        ExifInterface.TAG_LENS_SPECIFICATION,
        ExifInterface.TAG_LIGHT_SOURCE,
        ExifInterface.TAG_MAKE,
        ExifInterface.TAG_MAKER_NOTE,
        ExifInterface.TAG_MAX_APERTURE_VALUE,
        ExifInterface.TAG_METERING_MODE,
        ExifInterface.TAG_MODEL,
        ExifInterface.TAG_NEW_SUBFILE_TYPE,
        ExifInterface.TAG_OECF,
        ExifInterface.TAG_OFFSET_TIME,
        ExifInterface.TAG_OFFSET_TIME_DIGITIZED,
        ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
        ExifInterface.TAG_ORF_ASPECT_FRAME,
        ExifInterface.TAG_ORF_PREVIEW_IMAGE_LENGTH,
        ExifInterface.TAG_ORF_PREVIEW_IMAGE_START,
        ExifInterface.TAG_ORF_THUMBNAIL_IMAGE,
        ExifInterface.TAG_ORIENTATION,
        ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
        ExifInterface.TAG_PHOTOMETRIC_INTERPRETATION,
        ExifInterface.TAG_PIXEL_X_DIMENSION,
        ExifInterface.TAG_PIXEL_Y_DIMENSION,
        ExifInterface.TAG_PLANAR_CONFIGURATION,
        ExifInterface.TAG_PRIMARY_CHROMATICITIES,
        ExifInterface.TAG_RECOMMENDED_EXPOSURE_INDEX,
        ExifInterface.TAG_REFERENCE_BLACK_WHITE,
        ExifInterface.TAG_RELATED_SOUND_FILE,
        ExifInterface.TAG_RESOLUTION_UNIT,
        ExifInterface.TAG_ROWS_PER_STRIP,
        ExifInterface.TAG_RW2_ISO,
        ExifInterface.TAG_RW2_JPG_FROM_RAW,
        ExifInterface.TAG_RW2_SENSOR_BOTTOM_BORDER,
        ExifInterface.TAG_RW2_SENSOR_LEFT_BORDER,
        ExifInterface.TAG_RW2_SENSOR_RIGHT_BORDER,
        ExifInterface.TAG_RW2_SENSOR_TOP_BORDER,
        ExifInterface.TAG_SAMPLES_PER_PIXEL,
        ExifInterface.TAG_SATURATION,
        ExifInterface.TAG_SCENE_CAPTURE_TYPE,
        ExifInterface.TAG_SCENE_TYPE,
        ExifInterface.TAG_SENSING_METHOD,
        ExifInterface.TAG_SENSITIVITY_TYPE,
        ExifInterface.TAG_SHARPNESS,
        ExifInterface.TAG_SHUTTER_SPEED_VALUE,
        ExifInterface.TAG_SOFTWARE,
        ExifInterface.TAG_SPATIAL_FREQUENCY_RESPONSE,
        ExifInterface.TAG_SPECTRAL_SENSITIVITY,
        ExifInterface.TAG_STANDARD_OUTPUT_SENSITIVITY,
        ExifInterface.TAG_STRIP_BYTE_COUNTS,
        ExifInterface.TAG_STRIP_OFFSETS,
        ExifInterface.TAG_SUBFILE_TYPE,
        ExifInterface.TAG_SUBJECT_AREA,
        ExifInterface.TAG_SUBJECT_DISTANCE,
        ExifInterface.TAG_SUBJECT_DISTANCE_RANGE,
        ExifInterface.TAG_SUBJECT_LOCATION,
        ExifInterface.TAG_SUBSEC_TIME,
        ExifInterface.TAG_SUBSEC_TIME_DIGITIZED,
        ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,
        ExifInterface.TAG_THUMBNAIL_IMAGE_LENGTH,
        ExifInterface.TAG_THUMBNAIL_IMAGE_WIDTH,
        ExifInterface.TAG_TRANSFER_FUNCTION,
        ExifInterface.TAG_USER_COMMENT,
        ExifInterface.TAG_WHITE_BALANCE,
        ExifInterface.TAG_WHITE_POINT,
        ExifInterface.TAG_XMP,
        ExifInterface.TAG_X_RESOLUTION,
        ExifInterface.TAG_Y_CB_CR_COEFFICIENTS,
        ExifInterface.TAG_Y_CB_CR_POSITIONING,
        ExifInterface.TAG_Y_CB_CR_SUB_SAMPLING,
        ExifInterface.TAG_Y_RESOLUTION
    )

    /**
     * Removes the listed EXIF tags without re-encoding pixels. This does not remove all
     * possible non-EXIF metadata blocks; callers requiring broader metadata removal must re-encode.
     */
    fun stripExifLossless(
        inputFile: File,
        outputFile: File,
        allowPixelReencode: Boolean = true,
        preserveOrientation: Boolean = false
    ): Boolean {
        val isSameFile = runCatching { inputFile.canonicalFile == outputFile.canonicalFile }.getOrDefault(false)
        return try {
            outputFile.parentFile?.mkdirs()
            if (!isSameFile) {
                inputFile.copyTo(outputFile, overwrite = true)
            }

            val exif = ExifInterface(outputFile.absolutePath)
            val failedTags = mutableListOf<String>()
            for (tag in ALL_EXIF_TAGS) {
                if (preserveOrientation && tag == ExifInterface.TAG_ORIENTATION) continue
                try {
                    exif.setAttribute(tag, null)
                } catch (_: Exception) {
                    failedTags += tag
                }
            }
            if (failedTags.isNotEmpty()) {
                throw IllegalStateException("Unable to clear ${failedTags.size} EXIF tag(s)")
            }
            exif.saveAttributes()
            true
        } catch (e: Exception) {
            if (!isSameFile && outputFile.exists()) {
                outputFile.delete()
            }
            if (!allowPixelReencode) {
                Log.w(TAG, "Lossless EXIF strip failed; pixel re-encode was not authorized", e)
                false
            } else {
                Log.w(TAG, "Lossless EXIF strip failed: ${e.message}. Falling back to pixel re-encode.")
                reencodePixels(inputFile, outputFile)
            }
        }
    }

    /** Computes a safe inSampleSize only when full ARGB decode would exceed 60% of free heap. */
    private fun decodeBoundedOptions(width: Int, height: Int): BitmapFactory.Options {
        val opts = BitmapFactory.Options().apply { inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888 }
        if (width <= 0 || height <= 0) return opts
        val rt = Runtime.getRuntime()
        val availBytes = (rt.maxMemory() - (rt.totalMemory() - rt.freeMemory())).coerceAtLeast(16L * 1024L * 1024L)
        val budget = (availBytes * 6L) / 10L
        var sample = 1
        while (sample < 16) {
            val est = ((width / sample).toLong().coerceAtLeast(1L) * (height / sample).toLong().coerceAtLeast(1L)) * 4L
            if (est <= budget) break
            sample *= 2
        }
        if (sample > 1) {
            opts.inSampleSize = sample
            Log.w(TAG, "Downsampling ${width}x${height} by inSampleSize=$sample to stay within heap budget")
        }
        return opts
    }

    /**
     * Re-encodes image pixels into a new container atomically via temp file, stripping any
     * non-standard or corrupt header structures that ExifInterface cannot parse.
     */
    fun reencodePixels(
        inputFile: File,
        outputFile: File,
        format: String? = null,
        quality: Int = 95
    ): Boolean {
        var bmp: android.graphics.Bitmap? = null
        var tempOut: File? = null
        return try {
            val parent = outputFile.parentFile ?: inputFile.parentFile ?: File(".")
            parent.mkdirs()
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(inputFile.absolutePath, bounds)
            val orientation = ExifOrientationTransform.readOrientation(inputFile)
            val decodeOpts = decodeBoundedOptions(bounds.outWidth, bounds.outHeight)
            val decoded = BitmapFactory.decodeFile(inputFile.absolutePath, decodeOpts) ?: return false
            bmp = ExifOrientationTransform.applyToBitmap(decoded, orientation, recycleSource = true)
            val resolvedFormat = resolveCompressFormat(format ?: outputFile.extension.ifBlank { inputFile.extension })
            tempOut = File.createTempFile("vf_reenc_", ".tmp", parent)
            val compressSuccess = FileOutputStream(tempOut).use { fos ->
                val ok = bmp.compress(resolvedFormat, quality.coerceIn(10, 100), fos)
                fos.flush()
                fos.fd.sync()
                ok
            }
            if (!compressSuccess || tempOut.length() == 0L) {
                Log.e(TAG, "Bitmap.compress failed during reencodePixels")
                tempOut.delete()
                return false
            }
            if (!tempOut.renameTo(outputFile)) {
                tempOut.copyTo(outputFile, overwrite = true)
                tempOut.delete()
            }
            outputFile.exists() && outputFile.length() > 0L
        } catch (e: Exception) {
            Log.e(TAG, "Pixel re-encode failed: ${e.message}", e)
            tempOut?.delete()
            false
        } finally {
            bmp?.let { if (!it.isRecycled) it.recycle() }
        }
    }

    /**
     * Streams directly from an Android SAF content URI, sanitizes all EXIF metadata,
     * and writes atomically via temp file to [outputFile].
     */
    fun sanitizeFromUri(
        resolver: ContentResolver,
        sourceUri: Uri,
        outputFile: File,
        targetFormat: String? = null,
        quality: Int = 95
    ): Boolean {
        var bmp: android.graphics.Bitmap? = null
        var tempOut: File? = null
        return try {
            val parent = outputFile.parentFile ?: File(".")
            parent.mkdirs()
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(sourceUri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            val orientation = ExifOrientationTransform.readOrientation(resolver, sourceUri)
            val decodeOpts = decodeBoundedOptions(bounds.outWidth, bounds.outHeight)
            val decoded = resolver.openInputStream(sourceUri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)
            } ?: return false
            bmp = ExifOrientationTransform.applyToBitmap(decoded, orientation, recycleSource = true)

            val ext = targetFormat ?: outputFile.extension.ifBlank { "jpg" }
            val compressFormat = resolveCompressFormat(ext)
            tempOut = File.createTempFile("vf_san_uri_", ".tmp", parent)

            val compressSuccess = FileOutputStream(tempOut).use { fos ->
                val ok = bmp.compress(compressFormat, quality.coerceIn(10, 100), fos)
                fos.flush()
                fos.fd.sync()
                ok
            }
            if (!compressSuccess || tempOut.length() == 0L) {
                Log.e(TAG, "Bitmap.compress failed during sanitizeFromUri")
                tempOut.delete()
                return false
            }
            if (!tempOut.renameTo(outputFile)) {
                tempOut.copyTo(outputFile, overwrite = true)
                tempOut.delete()
            }
            outputFile.exists() && outputFile.length() > 0L
        } catch (e: Exception) {
            Log.e(TAG, "Failed sanitizing image from URI: ${e.message}", e)
            tempOut?.delete()
            false
        } finally {
            bmp?.let { if (!it.isRecycled) it.recycle() }
        }
    }

    sealed class MetadataInspection {
        object Clean : MetadataInspection()
        data class Dirty(val foundAttributes: List<String>) : MetadataInspection()
        data class Uninspectable(val cause: Throwable) : MetadataInspection()
    }

    /**
     * Checks a limited set of common identifiable EXIF fields (GPS, make, model, and body serial).
     * This is not an exhaustive metadata audit and does not inspect IPTC/Photoshop or every XMP block.
     * Returns [MetadataInspection.Uninspectable] on parsing errors.
     */
    fun inspectIdentifiableMetadata(file: File): MetadataInspection {
        if (!file.exists() || file.length() == 0L) {
            return MetadataInspection.Uninspectable(IllegalArgumentException("File does not exist or is empty: ${file.absolutePath}"))
        }
        return try {
            val exif = ExifInterface(file.absolutePath)
            val found = mutableListOf<String>()
            if (exif.latLong != null || exif.getAttribute(ExifInterface.TAG_GPS_LATITUDE) != null) {
                found.add("GPS")
            }
            if (!exif.getAttribute(ExifInterface.TAG_MAKE).isNullOrBlank()) found.add(ExifInterface.TAG_MAKE)
            if (!exif.getAttribute(ExifInterface.TAG_MODEL).isNullOrBlank()) found.add(ExifInterface.TAG_MODEL)
            if (!exif.getAttribute(ExifInterface.TAG_BODY_SERIAL_NUMBER).isNullOrBlank()) found.add(ExifInterface.TAG_BODY_SERIAL_NUMBER)

            if (found.isNotEmpty()) {
                MetadataInspection.Dirty(found)
            } else {
                MetadataInspection.Clean
            }
        } catch (e: Exception) {
            MetadataInspection.Uninspectable(e)
        }
    }

    /**
     * Checks the limited EXIF fields covered by [inspectIdentifiableMetadata].
     * Returns true if one is detected or inspection fails; false means only those checked
     * fields were absent, not that every metadata block is absent.
     */
    fun hasIdentifiableMetadata(file: File): Boolean {
        return when (inspectIdentifiableMetadata(file)) {
            is MetadataInspection.Clean -> false
            is MetadataInspection.Dirty -> true
            is MetadataInspection.Uninspectable -> true
        }
    }

    private fun resolveCompressFormat(extension: String): Bitmap.CompressFormat {
        return when (extension.lowercase(Locale.US)) {
            "png" -> Bitmap.CompressFormat.PNG
            "webp" -> Bitmap.CompressFormat.WEBP_LOSSY
            else -> Bitmap.CompressFormat.JPEG
        }
    }
}
