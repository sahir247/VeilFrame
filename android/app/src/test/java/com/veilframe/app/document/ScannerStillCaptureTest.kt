package com.veilframe.app.document

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageFormat
import android.util.Size
import androidx.camera.core.AspectRatio
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageInfo
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionStrategy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.lang.reflect.Proxy
import java.nio.ByteBuffer

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], manifest = Config.NONE, application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScannerStillCaptureTest {
    @Test
    fun fastShutterKeepsDocumentResolutionAndJpegQuality() {
        val capture = ScannerStillCapture.builder().build()
        assertEquals(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY, capture.captureMode)
        assertEquals(100, capture.jpegQuality)
        val selector = requireNotNull(capture.resolutionSelector)
        assertEquals(AspectRatio.RATIO_4_3, selector.aspectRatioStrategy.preferredAspectRatio)
        val strategy = requireNotNull(selector.resolutionStrategy)
        assertEquals(Size(4400, 3300), strategy.boundSize)
        assertEquals(ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER, strategy.fallbackRule)
    }

    @Test
    fun releasesJpegBeforeDecodeAndRotatesExactlyOnce() {
        val source = Bitmap.createBitmap(96, 64, Bitmap.Config.ARGB_8888)
        source.eraseColor(Color.BLUE)
        for (y in 0 until 64) for (x in 0 until 48) source.setPixel(x, y, Color.RED)
        val bytes = ByteArrayOutputStream().apply {
            assertTrue(source.compress(Bitmap.CompressFormat.JPEG, 100, this))
        }.toByteArray()
        source.recycle()
        for (rotation in listOf(0, 90, 180, 270)) {
            val buffer = ByteBuffer.wrap(bytes.clone())
            var closed = 0
            var released = false
            val image = jpegProxy(buffer, rotation) {
                closed++
                // Camera memory becomes invalid at close. The decoder needs its own bytes.
                buffer.array().fill(0)
            }
            val decoded = requireNotNull(ScannerStillCapture.decodeAndClose(image) {
                assertEquals(1, closed)
                released = true
            })
            try {
                assertTrue(released)
                assertEquals(1, closed)
                assertFalse(decoded.isRecycled)
                assertEquals(if (rotation % 180 == 0) 96 else 64, decoded.width)
                assertEquals(if (rotation % 180 == 0) 64 else 96, decoded.height)
                val topLeft = decoded.getPixel(10, 10)
                assertEquals(rotation == 0 || rotation == 90, Color.red(topLeft) > Color.blue(topLeft))
            } finally {
                decoded.recycle()
            }
        }
    }

    @Test
    fun malformedStillReleasesItsCameraBuffer() {
        var closed = 0
        val image = jpegProxy(ByteBuffer.wrap(byteArrayOf(1, 2, 3)), 0) { closed++ }
        assertNull(ScannerStillCapture.decodeAndClose(image) {})
        assertEquals(1, closed)
    }

    private fun jpegProxy(buffer: ByteBuffer, rotation: Int, onClose: () -> Unit): ImageProxy {
        val info = proxy<ImageInfo> { method ->
            check(method == "getRotationDegrees")
            rotation
        }
        val plane = proxy<ImageProxy.PlaneProxy> { method ->
            check(method == "getBuffer")
            buffer
        }
        return proxy { method ->
            when (method) {
                "getImageInfo" -> info
                "getFormat" -> ImageFormat.JPEG
                "getPlanes" -> arrayOf(plane)
                "close" -> onClose()
                else -> error("Unexpected proxy call: $method")
            }
        }
    }

    private inline fun <reified T> proxy(crossinline result: (String) -> Any): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
            result(method.name)
        } as T
}
