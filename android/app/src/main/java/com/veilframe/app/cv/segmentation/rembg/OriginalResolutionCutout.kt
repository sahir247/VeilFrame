package com.veilframe.app.cv.segmentation.rembg

import com.veilframe.app.media.compression.StreamingJpeg
import com.veilframe.app.media.compression.StreamingPngVerifier
import com.veilframe.app.media.compression.StreamingRgbaPng
import com.veilframe.app.media.refine.CutoutStroke

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.graphics.ImageDecoder
import android.graphics.ColorSpace
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal typealias ExifRasterGeometry = com.veilframe.app.media.transform.ExifRasterGeometry

/** Bounded original-color region decoding and row-wise transparent PNG encoding. */
internal object OriginalResolutionCutout {
    // A common bound for the baseline JPEG codec and bounded full-width row buffers.
    // Total pixels are admitted by actual storage, not an arbitrary megapixel limit.
    internal const val MAX_EDGE = 65500
    private const val STRIP_PIXELS = 512 * 1024
    private const val FREE_SPACE_RESERVE = 128L * 1024 * 1024

    fun supports(info: RembgSourceInfo): Boolean =
        info.width in 1..MAX_EDGE && info.height in 1..MAX_EDGE

    private fun checkStraight(bitmap: Bitmap,width: Int,height: Int) {
        check(bitmap.width==width && bitmap.height==height) { "Decoder changed original crop dimensions" }
        if(bitmap.hasAlpha() && bitmap.isPremultiplied)
            throw IOException("Source decoder did not preserve straight alpha")
    }

    @Suppress("DEPRECATION")
    fun export(source: RembgImageSource.Staged, info: RembgSourceInfo, matte: RembgAlphaMatte,
               destination: File, trim: Boolean = false, backdrop: CutoutBackdrop = CutoutBackdrop.TRANSPARENT,
               strokes: List<CutoutStroke> = emptyList(), jpeg: Boolean = false,
               checkpoint: () -> Unit = {}) {
        require(supports(info)) { "Original dimensions exceed the streaming encoder's 65500-pixel edge limit" }
        require(!jpeg || backdrop != CutoutBackdrop.TRANSPARENT) { "JPEG requires an opaque backdrop" }
        require(source.file.canonicalFile != destination.canonicalFile)
        val parent = requireNotNull(destination.absoluteFile.parentFile)
        check(parent.isDirectory || parent.mkdirs())
        val rawBytes = info.width.toLong() * info.height * 4 + info.height
        // Conservative allowance for incompressible rows, chunk framing and zlib overhead.
        check(parent.usableSpace >= rawBytes + rawBytes / 100 + 1024 * 1024 + FREE_SPACE_RESERVE) {
            "Insufficient storage for original-resolution export"
        }
        val stage = File.createTempFile("cutout_stage_", if (jpeg) ".jpg" else ".png", parent)
        try {
            checkpoint()
            // Prefer the fast region decoder for codecs with known raw EXIF geometry.
            // Other codecs use the platform's upright, unscaled crop decoder.
            var decoder: BitmapRegionDecoder? = null
            var geometry: ExifRasterGeometry? = null
            if(info.format in setOf("image/jpeg","image/png","image/webp")) {
                try {
                    decoder=BitmapRegionDecoder.newInstance(source.file.absolutePath)
                    geometry=ExifRasterGeometry(decoder.width,decoder.height,RembgImageUtils.readOrientation(source))
                    if(geometry.width!=info.width || geometry.height!=info.height) {
                        decoder.recycle();decoder=null;geometry=null
                    }
                } catch(e: IOException) { decoder?.recycle();decoder=null;geometry=null }
                catch(e: IllegalArgumentException) { decoder?.recycle();decoder=null;geometry=null }
                catch(e: OutOfMemoryError) { decoder?.recycle();decoder=null;geometry=null }
            }
            var brushReplay: OriginalBrushReplay? = null
            try {
                val width = info.width
                val height = info.height
                val bandHeight = (STRIP_PIXELS / width).coerceAtLeast(1)
                val tilePixels = IntArray(width * minOf(bandHeight, height))
                val sampler = matte.sampler(width, height)
                if (strokes.isNotEmpty()) {
                    brushReplay = OriginalBrushReplay(width, height, minOf(bandHeight, height), sampler, strokes)
                }
                var bandStart = -1
                var bandEnd = 0
                val options = BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                    inSampleSize = 1
                    inScaled = false
                    // Region output is read as straight pixels only, never drawn on Canvas.
                    // Avoid rounding RGB through premultiplication at low source alpha.
                    inPremultiplied = false
                    inPreferredColorSpace = android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB)
                }
                fun readCompositeRow(y: Int, row: IntArray) {
                    check(row.size == width && y in 0 until height)
                    if (y < bandStart || y >= bandEnd) {
                        checkpoint()
                        val rows = minOf(bandHeight, height - y)
                        val region=decoder
                        val g=geometry
                        var loaded=false
                        if(region!=null && g!=null) {
                            try {
                                val tile=g.strip(y,rows)
                                val decoded=region.decodeRegion(tile,options)
                                    ?: throw IOException("Source region could not be decoded")
                                try {
                                    checkStraight(decoded,tile.width(),tile.height())
                                    val raw=IntArray(tile.width()*tile.height())
                                    decoded.getPixels(raw,0,tile.width(),0,0,tile.width(),tile.height())
                                    for(r in 0 until rows) {
                                        checkpoint()
                                        val sy=y+r
                                        var index=(g.rawY(0,sy)-tile.top)*tile.width()+g.rawX(0,sy)-tile.left
                                        val step=if(width==1) 0 else
                                            (g.rawY(1,sy)-g.rawY(0,sy))*tile.width()+g.rawX(1,sy)-g.rawX(0,sy)
                                        for(x in 0 until width) { tilePixels[r*width+x]=raw[index];index+=step }
                                    }
                                    loaded=true
                                } finally { decoded.recycle() }
                            } catch(e: kotlinx.coroutines.CancellationException) { throw e }
                            catch(e: Exception) { region.recycle();decoder=null;geometry=null }
                            catch(e: OutOfMemoryError) { region.recycle();decoder=null;geometry=null }
                        }
                        if(!loaded) {
                            // Smaller crops reduce output allocation without reducing resolution.
                            // The platform codec may still use internal full-frame memory.
                            var offset=0
                            var chunk=rows
                            while(offset<rows) {
                                checkpoint()
                                val count=minOf(chunk,rows-offset)
                                try {
                                    val crop=Rect(0,y+offset,width,y+offset+count)
                                    val decoded=ImageDecoder.decodeBitmap(ImageDecoder.createSource(source.file)) { d,header,_ ->
                                        check(header.size.width==width && header.size.height==height) { "Source geometry changed" }
                                        d.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
                                        d.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                                        d.setUnpremultipliedRequired(true)
                                        d.setCrop(crop)
                                    }
                                    try {
                                        checkStraight(decoded,width,count)
                                        decoded.getPixels(tilePixels,offset*width,width,0,0,width,count)
                                    } finally { decoded.recycle() }
                                    offset+=count
                                } catch(e: OutOfMemoryError) {
                                    if(count==1) throw IOException("Device cannot decode even one original-resolution row",e)
                                    chunk=maxOf(1,count/2)
                                }
                            }
                        }
                        bandStart = y
                        bandEnd = y + rows
                    }
                    tilePixels.copyInto(row,0,(y-bandStart)*width,(y-bandStart+1)*width)
                    val replay = brushReplay
                    if (replay == null) sampler.apply(row, y) else replay.apply(row, y, checkpoint)
                }
                // The final multiplied alpha determines the exact visible bounds.
                // In particular, the source might already be transparent.
                val crop = if (trim) CutoutBounds.find(width, height, checkpoint, ::readCompositeRow)
                    else CutoutBounds(0, 0, width, height)
                val fullRow = if (crop.left != 0 || crop.width != width) IntArray(width) else null
                fun readOutputRow(y: Int, row: IntArray) {
                    val srcY = crop.top + y
                    if (fullRow == null) readCompositeRow(srcY, row)
                    else {
                        readCompositeRow(srcY, fullRow)
                        fullRow.copyInto(row, 0, crop.left, crop.left + crop.width)
                    }
                    backdrop.apply(row)
                }
                if (jpeg) {
                    StreamingJpeg.write(stage, crop.width, crop.height, checkpoint = checkpoint, readRow = ::readOutputRow)
                    checkpoint()
                    StreamingJpeg.verify(stage, crop.width, crop.height, checkpoint)
                } else {
                    stage.outputStream().buffered().use { output ->
                        StreamingRgbaPng.write(output, crop.width, crop.height, checkpoint = checkpoint, readRow = ::readOutputRow)
                    }
                    checkpoint()
                    stage.inputStream().buffered().use { input ->
                        StreamingPngVerifier.verify(input, crop.width, crop.height, checkpoint)
                    }
                }
            } finally {
                brushReplay?.close()
                decoder?.recycle()
            }
            checkpoint()
            Files.move(stage.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally { stage.delete() }
    }
}
