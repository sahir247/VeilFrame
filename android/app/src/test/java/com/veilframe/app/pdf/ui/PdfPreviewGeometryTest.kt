package com.veilframe.app.pdf.ui

import android.graphics.Bitmap
import android.graphics.Color
import com.veilframe.app.pdf.operations.PageSize
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], manifest = Config.NONE, application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PdfPreviewGeometryTest {
    @Test fun quarterTurnsKeepAsymmetricCornersInsideOutput() {
        for ((angle, expected) in listOf(
            90 to floatArrayOf(400f, 0f, 400f, 200f, 0f, 200f, 0f, 0f),
            180 to floatArrayOf(200f, 400f, 0f, 400f, 0f, 0f, 200f, 0f),
            270 to floatArrayOf(0f, 200f, 0f, 0f, 400f, 0f, 400f, 200f),
        )) {
            val points = floatArrayOf(0f, 0f, 100f, 0f, 100f, 200f, 0f, 200f)
            val (w, h) = if (angle == 180) 200 to 400 else 400 to 200
            previewRotation(100, 200, w, h, angle).mapPoints(points)
            assertArrayEquals(expected, points, 0.01f)
        }
    }

    @Test fun landscapePhotoIsCentredAndUncroppedOnLetterPaper() {
        val source = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)
        source.eraseColor(Color.BLUE)
        val page = imageOnPaper(source, PageSize.LETTER, 792)
        try {
            assertEquals(612, page.width)
            assertEquals(792, page.height)
            assertEquals(Color.WHITE, page.getPixel(300, 200))
            assertEquals(Color.BLUE, page.getPixel(3, 246))
            assertEquals(Color.BLUE, page.getPixel(608, 545))
            assertEquals(Color.WHITE, page.getPixel(300, 570))
        } finally {
            source.recycle()
            page.recycle()
        }
    }
}
