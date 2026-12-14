package com.veilframe.app.pdf.operations

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Path
import android.graphics.RectF
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PptxEffectRasterTest {
    @Test fun anchorRemainsFixedApartFromAuthoredTranslation() {
        val bounds=RectF(10f,20f,110f,70f)
        val sh=PptxTablePaint.Shadow(0f,5f,7f,Color.BLACK,
            sx=-0.5f,sy=1.5f,kx=.2f,ky=-.1f,alignment="tr")
        val points=floatArrayOf(110f,20f,110f,30f)
        PptxTablePaint.shadowAffine(bounds,sh).mapPoints(points)
        assertEquals(115f,points[0],.001f)
        assertEquals(27f,points[1],.001f)
        assertEquals(118f,points[2],.001f)
        assertEquals(42f,points[3],.001f)
    }

    @Test fun gradientShadowUsesSourceAlphaInsteadOfOpaqueSilhouette() {
        val image=Bitmap.createBitmap(160,80,Bitmap.Config.ARGB_8888)
        try {
            val canvas=Canvas(image)
            val bounds=RectF(10f,10f,110f,40f)
            val path=Path().apply { addRect(bounds,Path.Direction.CW) }
            val gradient=PptxTablePaint.Fill.Linear(listOf(
                PptxTablePaint.Stop(0f,0),PptxTablePaint.Stop(1f,Color.BLACK)),0,true)
            PptxTablePaint.drawShadow(canvas,path,PptxTablePaint.Shadow(0f,20f,20f,Color.RED),gradient,bounds)
            val left=Color.alpha(image.getPixel(32,45))
            val right=Color.alpha(image.getPixel(127,45))
            assertTrue("Gradient shadow must retain varying source alpha",right>left+100)
            assertEquals(0,Color.alpha(image.getPixel(20,20)))
            assertTrue(Color.red(image.getPixel(127,45))>200)
        } finally { image.recycle() }
    }

    @Test fun obliqueSideInkDoesNotOverpaintTheFrontFace() {
        val face=Path().apply { addRect(10f,10f,60f,50f,Path.Direction.CW) }
        val image=Bitmap.createBitmap(100,100,Bitmap.Config.ARGB_8888)
        try {
            PptxObliqueExtrusion.draw(Canvas(image),face,PptxObliqueExtrusion.Spec(20f,10f,Color.BLUE))
            assertEquals(0,Color.alpha(image.getPixel(30,30)))
            assertEquals(Color.BLUE,image.getPixel(70,35))
            assertEquals(0,Color.alpha(image.getPixel(5,5)))
        } finally { image.recycle() }
    }
}
