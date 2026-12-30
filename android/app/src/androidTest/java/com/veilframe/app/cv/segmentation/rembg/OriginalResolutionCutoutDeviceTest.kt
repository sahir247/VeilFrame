package com.veilframe.app.cv.segmentation.rembg

import com.veilframe.app.media.compression.StreamingRgbaPng
import com.veilframe.app.media.refine.CutoutStroke

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class OriginalResolutionCutoutDeviceTest {
    @Test fun lowAlphaStraightRgbDoesNotRoundThroughPremultiplication() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "rembg_straight").toFile()
        try {
            val source = File(dir, "source.png")
            val colors = intArrayOf(0x017B39CB, 0x027B39CB, 0x117B39CB, 0x807B39CB.toInt())
            // Construct straight-RGBA PNG directly, not from a premultiplied bitmap.
            source.outputStream().use { output ->
                StreamingRgbaPng.write(output, 4, 2) { _, row -> colors.copyInto(row) }
            }
            val destination = File(dir, "result.png")
            OriginalResolutionCutout.export(RembgImageSource.Staged(source),
                RembgSourceInfo(4, 2, "image/png", source.length()),
                RembgAlphaMatte.fromAlpha(1, 1, byteArrayOf(255.toByte())), destination)
            val decoded = checkNotNull(BitmapFactory.decodeFile(destination.absolutePath,
                BitmapFactory.Options().apply { inPremultiplied = false; inScaled = false }))
            try {
                for (x in colors.indices) assertEquals(colors[x], decoded.getPixel(x, 0))
            } finally { decoded.recycle() }
        } finally { dir.deleteRecursively() }
    }

    @Test fun originalJpegUsesTheSameCropAndBackdropPipeline() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "rembg_jpeg").toFile()
        val input = Bitmap.createBitmap(128, 96, Bitmap.Config.ARGB_8888)
        try {
            input.eraseColor(Color.TRANSPARENT)
            for (y in 16 until 80) for (x in 16 until 112) {
                input.setPixel(x, y, Color.argb(128, 255, 0, 0))
            }
            val source = File(dir, "source.png")
            source.outputStream().use { assertTrue(input.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            val out = File(dir, "cutout.jpg")
            OriginalResolutionCutout.export(RembgImageSource.Staged(source),
                RembgSourceInfo(128, 96, "image/png", source.length()),
                RembgAlphaMatte.fromAlpha(1, 1, byteArrayOf(255.toByte())), out,
                trim = true, backdrop = CutoutBackdrop.WHITE, jpeg = true)
            val decoded = checkNotNull(BitmapFactory.decodeFile(out.absolutePath))
            try {
                assertEquals(96, decoded.width)
                assertEquals(64, decoded.height)
                val pixel = decoded.getPixel(40, 30)
                assertEquals(255, Color.alpha(pixel))
                assertTrue(kotlin.math.abs(Color.red(pixel) - 255) <= 4)
                assertTrue(kotlin.math.abs(Color.green(pixel) - 127) <= 4)
                assertTrue(kotlin.math.abs(Color.blue(pixel) - 127) <= 4)
            } finally { decoded.recycle() }
        } finally { input.recycle(); dir.deleteRecursively() }
    }

    @Test fun trimUsesOriginalSourceAlphaAcrossStripBoundaries() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "rembg_trim").toFile()
        val width = 1024
        val height = 1100
        val input = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            input.eraseColor(Color.TRANSPARENT)
            input.setPixel(100, 499, Color.RED)
            input.setPixel(120, 1025, Color.argb(128, 0, 255, 0))
            val source = File(dir, "source.png")
            source.outputStream().use { assertTrue(input.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            val output = File(dir, "output.png")
            OriginalResolutionCutout.export(RembgImageSource.Staged(source),
                RembgSourceInfo(width, height, "image/png", source.length()),
                RembgAlphaMatte.fromAlpha(1, 1, byteArrayOf(255.toByte())), output, trim = true)
            val decoded = checkNotNull(BitmapFactory.decodeFile(output.absolutePath))
            try {
                assertEquals(21, decoded.width)
                assertEquals(527, decoded.height)
                assertEquals(Color.RED, decoded.getPixel(0, 0))
                assertEquals(Color.argb(128, 0, 255, 0), decoded.getPixel(20, 526))
                assertEquals(Color.TRANSPARENT, decoded.getPixel(7, 9))
            } finally { decoded.recycle() }
        } finally {
            input.recycle()
            dir.deleteRecursively()
        }
    }

    @Test fun trimPrecedesOpaqueBackdropAndKeepsOriginalPixelCoordinates() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "rembg_backdrop").toFile()
        val input = Bitmap.createBitmap(8, 6, Bitmap.Config.ARGB_8888)
        try {
            input.eraseColor(Color.TRANSPARENT)
            input.setPixel(2, 2, Color.RED)
            input.setPixel(5, 4, Color.argb(128, 255, 0, 0))
            val source = File(dir, "source.png")
            source.outputStream().use { assertTrue(input.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            val output = File(dir, "output.png")
            OriginalResolutionCutout.export(RembgImageSource.Staged(source),
                RembgSourceInfo(8, 6, "image/png", source.length()),
                RembgAlphaMatte.fromAlpha(1, 1, byteArrayOf(255.toByte())), output,
                trim = true, backdrop = CutoutBackdrop.WHITE)
            val decoded = checkNotNull(BitmapFactory.decodeFile(output.absolutePath))
            try {
                assertEquals(4, decoded.width)
                assertEquals(3, decoded.height)
                assertEquals(Color.RED, decoded.getPixel(0, 0))
                assertEquals(Color.WHITE, decoded.getPixel(1, 1))
                assertEquals(0xFFFF7F7F.toInt(), decoded.getPixel(3, 2))
            } finally { decoded.recycle() }
        } finally { input.recycle(); dir.deleteRecursively() }
    }

    @Test fun brushReplayRestoresOriginalAlphaAndErasesAcrossStripBoundary() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "rembg_replay").toFile()
        val width = 1024
        val height = 1024
        val input = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            input.eraseColor(Color.argb(128, 0, 255, 0))
            val source = File(dir, "source.png")
            source.outputStream().use { assertTrue(input.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            val output = File(dir, "output.png")
            val strokes = listOf(
                CutoutStroke(512, 512, 128f, 240f, 128f, 272f, 24f, false),
                CutoutStroke(512, 512, 128f, 256f, 128f, 256f, 8f, true)
            )
            OriginalResolutionCutout.export(RembgImageSource.Staged(source),
                RembgSourceInfo(width, height, "image/png", source.length()),
                RembgAlphaMatte.fromAlpha(1, 1, byteArrayOf(128.toByte())), output, strokes = strokes)
            val decoded = checkNotNull(BitmapFactory.decodeFile(output.absolutePath))
            try {
                assertEquals(64, Color.alpha(decoded.getPixel(10, 10)))
                assertEquals(0, Color.alpha(decoded.getPixel(256, 480)))
                assertEquals(0, Color.alpha(decoded.getPixel(256, 544)))
                assertEquals(Color.argb(128, 0, 255, 0), decoded.getPixel(256, 511))
                assertEquals(Color.argb(128, 0, 255, 0), decoded.getPixel(256, 512))
            } finally { decoded.recycle() }
        } finally { input.recycle(); dir.deleteRecursively() }
    }

    @Test fun multipleStripsKeepOriginalColorAndSourceAlpha() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "rembg_strips").toFile()
        val width = 1024
        val height = 600
        val input = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            input.eraseColor(Color.RED)
            input.setPixel(100, 550, Color.argb(128, 0, 255, 0))
            input.setPixel(900, 550, Color.TRANSPARENT)
            val source = File(dir, "source.png")
            source.outputStream().use { assertTrue(input.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            val output = File(dir, "output.png")
            OriginalResolutionCutout.export(RembgImageSource.Staged(source),
                RembgSourceInfo(width, height, "image/png", source.length()),
                RembgAlphaMatte.fromAlpha(1, 1, byteArrayOf(255.toByte())), output)
            val decoded = checkNotNull(BitmapFactory.decodeFile(output.absolutePath))
            try {
                assertEquals(width, decoded.width)
                assertEquals(height, decoded.height)
                assertEquals(Color.RED, decoded.getPixel(20, 20))
                assertEquals(Color.argb(128, 0, 255, 0), decoded.getPixel(100, 550))
                assertEquals(Color.TRANSPARENT, decoded.getPixel(900, 550))
            } finally { decoded.recycle() }
        } finally {
            input.recycle()
            dir.deleteRecursively()
        }
    }

    @Test fun webpAndFallbackBitmapCodecExportOriginalPixelsWithBrushes() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val dir=java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(),"rembg_codecs").toFile()
        val input=Bitmap.createBitmap(80,60,Bitmap.Config.ARGB_8888)
        try {
            input.eraseColor(Color.GREEN)
            val webp=File(dir,"source.webp")
            webp.outputStream().use { assertTrue(input.compress(Bitmap.CompressFormat.WEBP_LOSSLESS,100,it)) }
            // Use an uncompressed, bottom-up 24-bit BMP to exercise ImageDecoder crop.
            val bmp=File(dir,"source.bmp")
            val stride=((80*3+3)/4)*4
            val header=java.nio.ByteBuffer.allocate(54).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            header.put('B'.code.toByte()).put('M'.code.toByte())
                .putInt(54+stride*60).putInt(0).putInt(54).putInt(40)
                .putInt(80).putInt(60).putShort(1.toShort()).putShort(24.toShort()).putInt(0)
                .putInt(stride*60).putInt(0).putInt(0).putInt(0).putInt(0)
            bmp.outputStream().use { out ->
                out.write(header.array())
                val row=ByteArray(stride)
                repeat(80) { row[it*3+1]=255.toByte() }
                repeat(60) { out.write(row) }
            }
            for((source,mime) in listOf(webp to "image/webp",bmp to "image/bmp")) {
                val out=File(dir,source.name+".png")
                OriginalResolutionCutout.export(RembgImageSource.Staged(source),
                    RembgSourceInfo(80,60,mime,source.length()),
                    RembgAlphaMatte.fromAlpha(1,1,byteArrayOf(255.toByte())),out,
                    strokes=listOf(CutoutStroke(40,30,20f,15f,20f,15f,4f,false)))
                val result=checkNotNull(BitmapFactory.decodeFile(out.absolutePath))
                try {
                    assertEquals(80,result.width);assertEquals(60,result.height)
                    assertEquals(Color.GREEN,result.getPixel(5,5))
                    assertEquals(0,Color.alpha(result.getPixel(40,30)))
                } finally { result.recycle() }
            }
        } finally { input.recycle();dir.deleteRecursively() }
    }
}
