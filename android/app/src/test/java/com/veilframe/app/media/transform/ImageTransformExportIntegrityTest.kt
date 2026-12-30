package com.veilframe.app.media.transform

import android.graphics.Bitmap
import android.graphics.Color
import com.veilframe.app.media.ImageEditState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ImageTransformExportIntegrityTest {
    @Test fun fractionalSolidRedactionCoversEveryIntersectingPixelAndKeepsSourceUnchanged() {
        val src=Bitmap.createBitmap(96,96,Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
        val det=com.veilframe.app.privacy.PiiDetection(android.graphics.RectF(10.8f,12.9f,20.1f,22.2f),
            com.veilframe.app.privacy.PiiClass.FACE,0.9f)
        val state=ImageEditState(piiDetections=listOf(det))
        var out: Bitmap?=null
        try {
            state.piiRedactionStyle=com.veilframe.app.privacy.PiiRedactionStyle.SOLID_BLACK
            out=ImageTransformEngine.transform(src,state,96,96,true)
            assertEquals(Color.BLACK,out.getPixel(10,12))
            assertEquals(Color.BLACK,out.getPixel(20,22))
            assertEquals(Color.GREEN,out.getPixel(9,12))
            assertEquals(Color.GREEN,out.getPixel(21,22))
            assertEquals(Color.GREEN,src.getPixel(10,12))
            org.junit.Assert.assertTrue(com.veilframe.app.privacy.PiiNcnnEngine.verifyZeroResidualSignals(out,listOf(det)))
        } finally { if(out!==src) out?.recycle();src.recycle() }
    }

    @Test fun unknownFilterCannotSilentlyExportUnfilteredPhoto() {
        val src = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.GREEN)
        }
        try {
            val edit = ImageEditState(filter = "Nonexistent Future Filter")
            assertThrows(IllegalStateException::class.java) {
                ImageTransformEngine.transform(src, edit, 96, 96, useFullRes = true)
            }
            assertEquals(Color.GREEN, src.getPixel(40, 40))
        } finally { src.recycle() }
    }

    @Test fun previewCanDegradeGracefullyWithoutPublishingWrongExport() {
        val src = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.GREEN)
        }
        try {
            val preview = ImageTransformEngine.transform(
                src, ImageEditState(filter = "Nonexistent Future Filter"),
                96, 96, useFullRes = false
            )
            assertEquals(Color.GREEN, preview.getPixel(40, 40))
            if (preview !== src) preview.recycle()
        } finally { src.recycle() }
    }
}
