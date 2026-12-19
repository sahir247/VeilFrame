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

    @Test fun displacedInnerShadowPreservesVariableFaceAlpha() {
        val image=Bitmap.createBitmap(140,80,Bitmap.Config.ARGB_8888)
        val baseline=Bitmap.createBitmap(140,80,Bitmap.Config.ARGB_8888)
        try {
            val bounds=RectF(20f,10f,120f,70f)
            val face=Path().apply { addRect(bounds,Path.Direction.CW) }
            val fill=PptxTablePaint.Fill.Linear(listOf(PptxTablePaint.Stop(0f,0x40808080),
                PptxTablePaint.Stop(1f,0xc0808080.toInt())),0,true)
            PptxTablePaint.draw(Canvas(baseline),bounds,fill)
            val canvas=Canvas(image)
            PptxTablePaint.drawFaceWithInnerEffects(canvas,face,
                listOf(PptxTablePaint.Shadow(0f,15f,0f,Color.BLACK,inner=true))) {
                PptxTablePaint.draw(canvas,bounds,fill)
            }
            for(x in listOf(22,30,50,90,118)) {
                assertEquals("alpha at "+x,Color.alpha(baseline.getPixel(x,40)).toFloat(),
                    Color.alpha(image.getPixel(x,40)).toFloat(),1f)
            }
            assertTrue(Color.red(image.getPixel(25,40))<Color.red(baseline.getPixel(25,40)))
            assertEquals(baseline.getPixel(80,40),image.getPixel(80,40))
            assertEquals(0,Color.alpha(image.getPixel(10,40)))
        } finally { image.recycle();baseline.recycle() }
    }

    @Test fun transformedPatternShadowKeepsAlphaHolesUnderNegativeScale() {
        val image=Bitmap.createBitmap(160,100,Bitmap.Config.ARGB_8888)
        try {
            val bounds=RectF(20f,20f,84f,84f)
            val face=Path().apply { addRect(bounds,Path.Direction.CW) }
            val fill=PptxTablePaint.Fill.Pattern("lgCheck",Color.BLACK,0,2f)
            PptxTablePaint.drawShadow(Canvas(image),face,
                PptxTablePaint.Shadow(0f,40f,0f,Color.RED,sx=-1f,alignment="ctr"),fill,bounds)
            val alpha=(28..75).flatMap { y -> (64..120).map { x -> Color.alpha(image.getPixel(x,y)) } }
            assertTrue(alpha.any { it==0 })
            assertTrue(alpha.any { it==255 })
            assertEquals(0,Color.alpha(image.getPixel(30,40)))
        } finally { image.recycle() }
    }

    @Test fun extrusionDoesNotBridgeDisjointContours() {
        val face=Path().apply {
            addRect(5f,5f,20f,20f,Path.Direction.CW)
            addRect(80f,5f,95f,20f,Path.Direction.CW)
        }
        val image=Bitmap.createBitmap(120,60,Bitmap.Config.ARGB_8888)
        try {
            PptxObliqueExtrusion.draw(Canvas(image),face,PptxObliqueExtrusion.Spec(10f,10f,Color.BLUE))
            assertEquals(0,Color.alpha(image.getPixel(50,15)))
            assertEquals(Color.BLUE,image.getPixel(24,24))
            assertEquals(Color.BLUE,image.getPixel(99,24))
        } finally { image.recycle() }
    }
    @Test fun shadowSamplingUsesLargestAffineStretchAndBoundedResolution() {
        val transform=android.graphics.Matrix().apply { setScale(2f,.5f) }
        assertEquals(2f,PptxTablePaint.shadowSamplingScale(transform),.001f)
        transform.setRotate(37f)
        assertEquals(1f,PptxTablePaint.shadowSamplingScale(transform),.001f)
        transform.setScale(10f,10f)
        assertEquals(4f,PptxTablePaint.shadowSamplingScale(transform),.001f)
    }

    @Test fun flat3dContourIsClippedToFrontFace() {
        val image=Bitmap.createBitmap(80,80,Bitmap.Config.ARGB_8888)
        try {
            val face=Path().apply { addRect(10f,10f,60f,60f,Path.Direction.CW) }
            PptxObliqueExtrusion.drawContour(Canvas(image),face,
                PptxObliqueExtrusion.Spec(0f,0f,Color.BLUE,5f,Color.RED))
            assertEquals(Color.RED,image.getPixel(12,30))
            assertEquals(0,Color.alpha(image.getPixel(30,30)))
            assertEquals(0,Color.alpha(image.getPixel(7,30)))
        } finally { image.recycle() }
    }
    @Test fun sequentialBlurUsesPriorMaskAndTerminalTint() {
        val image=Bitmap.createBitmap(180,100,Bitmap.Config.ARGB_8888)
        val baseline=Bitmap.createBitmap(180,100,Bitmap.Config.ARGB_8888)
        try {
            val bounds=RectF(30f,25f,90f,75f)
            val path=Path().apply { addRect(bounds,Path.Direction.CW) }
            val fill=PptxTablePaint.Fill.Solid(Color.BLACK)
            val chain=PptxTablePaint.Shadow(2f,30f,0f,Color.RED,priorBlurRadii=listOf(8f))
            PptxTablePaint.drawShadow(Canvas(image),path,chain,fill,bounds)
            PptxTablePaint.drawShadow(Canvas(baseline),path,chain.copy(priorBlurRadii=emptyList()),fill,bounds)
            assertTrue(Color.alpha(image.getPixel(54,50))>Color.alpha(baseline.getPixel(54,50)))
            assertTrue(Color.alpha(image.getPixel(90,50))>220)
            assertTrue(Color.red(image.getPixel(90,50))>240)
            assertEquals(0,Color.alpha(image.getPixel(10,50)))
        } finally { image.recycle();baseline.recycle() }
    }

    @Test fun projectedMeshUsesConvexOutlineAndDisjointContours() {
        val image=Bitmap.createBitmap(180,180,Bitmap.Config.ARGB_8888)
        try {
            val bounds=RectF(40f,40f,140f,140f)
            val ellipse=Path().apply { addOval(bounds,Path.Direction.CW) }
            val spec=PptxProjectedShape3d.Spec(
                PptxProjectedShape3d.Camera(-25.0,35.0,0.0,null),10.0,Color.BLUE,Color.BLUE,
                null,null,"matte",PptxProjectedShape3d.Light("flat",PptxProjectedShape3d.V(0.0,0.0,1.0)))
            assertTrue(PptxProjectedShape3d.draw(Canvas(image),bounds,spec,ellipse))
            assertEquals(Color.BLUE,image.getPixel(90,90))
            assertEquals(0,Color.alpha(image.getPixel(5,5)))
            val disjoint=Path().apply {
                addRect(40f,40f,60f,60f,Path.Direction.CW)
                addRect(80f,80f,120f,120f,Path.Direction.CW)
            }
            image.eraseColor(Color.TRANSPARENT)
            assertTrue(PptxProjectedShape3d.draw(Canvas(image),bounds,spec,disjoint))
            assertEquals(Color.BLUE,image.getPixel(90,90))
            assertEquals(0,Color.alpha(image.getPixel(5,5)))
        } finally { image.recycle() }
    }
    @Test fun compositeShadowUsesUnionAlphaNotIndependentTintedBranches() {
        val image=Bitmap.createBitmap(160,100,Bitmap.Config.ARGB_8888)
        try {
            val bounds=RectF(40f,20f,80f,50f)
            val path=Path().apply { addRect(bounds,Path.Direction.CW) }
            val a=PptxTablePaint.Shadow(0f,-10f,0f,0x800000ff.toInt())
            val b=PptxTablePaint.Shadow(0f,10f,0f,0x80ff0000.toInt())
            val terminal=PptxTablePaint.Shadow(0f,0f,20f,Color.GREEN,inputs=listOf(a,b))
            PptxTablePaint.drawShadow(Canvas(image),path,terminal,PptxTablePaint.Fill.Solid(Color.BLACK),bounds)
            assertEquals(128f,Color.alpha(image.getPixel(35,55)).toFloat(),2f)
            assertEquals(192f,Color.alpha(image.getPixel(60,55)).toFloat(),2f)
            assertEquals(128f,Color.alpha(image.getPixel(85,55)).toFloat(),2f)
            assertTrue(Color.green(image.getPixel(60,55))>245)
            assertEquals(0,Color.alpha(image.getPixel(60,25)))
        } finally { image.recycle() }
    }
    @Test fun projectedFrontMatrixMapsCornersAndInteriorWithPerspective() {
        val bounds=RectF(40f,30f,140f,110f)
        val camera=PptxProjectedShape3d.Camera(-20.0,35.0,12.0,500.0,1.2)
        val matrix=PptxProjectedShape3d.frontMatrix(bounds,camera)
        val points=floatArrayOf(40f,30f,140f,110f,75f,65f,90f,70f)
        val expected=points.copyOf()
        matrix.mapPoints(points)
        for(i in 0 until expected.size step 2) {
            val p=camera.project(camera.rotate(PptxProjectedShape3d.V(
                (expected[i]-bounds.centerX()).toDouble(),(expected[i+1]-bounds.centerY()).toDouble(),0.0)))
            assertEquals((p.x+bounds.centerX()).toFloat(),points[i],.02f)
            assertEquals((p.y+bounds.centerY()).toFloat(),points[i+1],.02f)
        }
    }

    @Test fun frontOverlayFollowsProjectionAndIsNotDrawnOnBackFace() {
        val image=Bitmap.createBitmap(200,200,Bitmap.Config.ARGB_8888)
        try {
            val bounds=RectF(50f,50f,150f,150f)
            val spec=PptxProjectedShape3d.Spec(PptxProjectedShape3d.Camera(0.0,30.0,0.0,null),12.0,
                Color.BLUE,Color.BLUE,null,null,"matte",
                PptxProjectedShape3d.Light("flat",PptxProjectedShape3d.V(0.0,0.0,1.0)))
            var calls=0
            assertTrue(PptxProjectedShape3d.draw(Canvas(image),bounds,spec,drawFront={ target ->
                calls++
                target.drawRect(90f,90f,110f,110f,android.graphics.Paint().apply { color=Color.RED })
            }))
            assertEquals(1,calls)
            assertEquals(Color.RED,image.getPixel(100,100))
            calls=0
            assertTrue(PptxProjectedShape3d.draw(Canvas(image),bounds,
                spec.copy(camera=spec.camera.copy(longitude=180.0)),drawFront={ calls++ }))
            assertEquals(0,calls)
        } finally { image.recycle() }
    }
    @Test fun concaveExtrusionPreservesNotchAndDisjointIsland() {
        val image=Bitmap.createBitmap(160,160,Bitmap.Config.ARGB_8888)
        try {
            val bounds=RectF(30f,30f,130f,130f)
            val path=Path().apply {
                moveTo(30f,30f);lineTo(130f,30f);lineTo(130f,60f)
                lineTo(60f,60f);lineTo(60f,130f);lineTo(30f,130f);close()
            }
            val spec=PptxProjectedShape3d.Spec(PptxProjectedShape3d.Camera(0.0,0.0,0.0,null),20.0,
                Color.BLUE,Color.BLUE,null,null,"matte",
                PptxProjectedShape3d.Light("flat",PptxProjectedShape3d.V(0.0,0.0,1.0)))
            assertTrue(PptxProjectedShape3d.draw(Canvas(image),bounds,spec,path))
            assertEquals(Color.BLUE,image.getPixel(40,100))
            assertEquals(Color.BLUE,image.getPixel(100,40))
            assertEquals(0,Color.alpha(image.getPixel(100,100)))
            image.eraseColor(Color.TRANSPARENT)
            assertTrue(PptxProjectedShape3d.draw(Canvas(image),bounds,
                spec.copy(camera=spec.camera.copy(longitude=30.0,distance=500.0)),path))
            assertTrue(Color.alpha(image.getPixel(46,98))>0)
            assertEquals(0,Color.alpha(image.getPixel(115,105)))
            image.eraseColor(Color.TRANSPARENT)
            path.addRect(95f,95f,110f,110f,Path.Direction.CW)
            assertTrue(PptxProjectedShape3d.draw(Canvas(image),bounds,spec,path))
            assertEquals(Color.BLUE,image.getPixel(40,100))
            assertEquals(Color.BLUE,image.getPixel(102,102))
            assertEquals(0,Color.alpha(image.getPixel(80,80)))
        } finally { image.recycle() }
    }
    @Test fun projectedExtrusionPreservesThroughHoleAndOpposingWinding() {
        val image=Bitmap.createBitmap(160,160,Bitmap.Config.ARGB_8888)
        try {
            val bounds=RectF(30f,30f,130f,130f)
            val path=Path().apply {
                addRect(bounds,Path.Direction.CW)
                addRect(60f,60f,100f,100f,Path.Direction.CCW)
            }
            val spec=PptxProjectedShape3d.Spec(PptxProjectedShape3d.Camera(0.0,0.0,0.0,null),12.0,
                Color.BLUE,Color.RED,null,null,"matte",
                PptxProjectedShape3d.Light("flat",PptxProjectedShape3d.V(0.0,0.0,1.0)))
            assertTrue(PptxProjectedShape3d.draw(Canvas(image),bounds,spec,path))
            assertEquals(Color.BLUE,image.getPixel(40,80))
            assertEquals(0,Color.alpha(image.getPixel(80,80)))
            image.eraseColor(Color.TRANSPARENT)
            val same=Path().apply {
                addRect(bounds,Path.Direction.CW)
                addRect(60f,60f,100f,100f,Path.Direction.CW)
            }
            assertTrue(PptxProjectedShape3d.draw(Canvas(image),bounds,spec,same))
            assertEquals(Color.BLUE,image.getPixel(80,80))
            image.eraseColor(Color.TRANSPARENT)
            same.fillType=Path.FillType.EVEN_ODD
            assertTrue(PptxProjectedShape3d.draw(Canvas(image),bounds,spec,same))
            assertEquals(0,Color.alpha(image.getPixel(80,80)))
        } finally { image.recycle() }
    }
    @Test fun overhangingBevelUsesDepthRendererAndDoesNotPaintOutsideMesh() {
        val bitmap=Bitmap.createBitmap(220,220,Bitmap.Config.ARGB_8888)
        try {
            val bounds=RectF(60f,60f,160f,160f)
            val spec=PptxProjectedShape3d.Spec(PptxProjectedShape3d.Camera(-15.0,25.0,0.0,null),
                8.0,Color.BLUE,Color.RED,PptxProjectedShape3d.Bevel(12.0,8.0,preset="relaxedInset"),
                null,"matte",PptxProjectedShape3d.Light("flat",PptxProjectedShape3d.V(0.0,0.0,1.0)))
            assertTrue(PptxProjectedShape3d.draw(Canvas(bitmap),bounds,spec))
            assertEquals(Color.BLUE,bitmap.getPixel(110,110))
            assertEquals(0,Color.alpha(bitmap.getPixel(10,10)))
        } finally { bitmap.recycle() }
    }
    @Test fun affineDependentShadowTransformsCompositeBeforeTerminalTint() {
        val image=Bitmap.createBitmap(160,120,Bitmap.Config.ARGB_8888)
        try {
            val bounds=RectF(40f,30f,80f,70f)
            val path=Path().apply { addRect(bounds,Path.Direction.CW) }
            val source=PptxTablePaint.Shadow(0f,10f,0f,Color.BLUE)
            val terminal=PptxTablePaint.Shadow(0f,0f,0f,Color.RED,sx=2f,sy=.5f,
                alignment="ctr",inputs=listOf(source))
            PptxTablePaint.drawShadow(Canvas(image),path,terminal,PptxTablePaint.Fill.Solid(Color.BLACK),bounds)
            assertEquals(Color.RED,image.getPixel(35,50))
            assertEquals(Color.RED,image.getPixel(100,50))
            assertEquals(0,Color.alpha(image.getPixel(70,25)))
        } finally { image.recycle() }
    }
    @Test fun translucentConvexExtrusionCompositesFrontAndRearOnce() {
        val bitmap=Bitmap.createBitmap(160,160,Bitmap.Config.ARGB_8888)
        try {
            val bounds=RectF(30f,30f,130f,130f)
            val spec=PptxProjectedShape3d.Spec(PptxProjectedShape3d.Camera(0.0,0.0,0.0,null),
                12.0,0x80ff0000.toInt(),0x800000ff.toInt(),null,null,"matte",
                PptxProjectedShape3d.Light("flat",PptxProjectedShape3d.V(0.0,0.0,1.0)))
            assertTrue(PptxProjectedShape3d.draw(Canvas(bitmap),bounds,spec))
            val pixel=bitmap.getPixel(80,80)
            assertEquals(192,Color.alpha(pixel))
            assertTrue(Color.red(pixel)>Color.blue(pixel))
            assertEquals(0,Color.alpha(bitmap.getPixel(10,10)))
        } finally { bitmap.recycle() }
    }
    @Test fun nestedIslandSurvivesProjectedThroughHole() {
        val image=Bitmap.createBitmap(160,160,Bitmap.Config.ARGB_8888)
        try {
            val bounds=RectF(20f,20f,140f,140f)
            val path=Path().apply {
                fillType=Path.FillType.EVEN_ODD
                addRect(bounds,Path.Direction.CW)
                addRect(40f,40f,120f,120f,Path.Direction.CW)
                addRect(65f,65f,95f,95f,Path.Direction.CW)
            }
            val spec=PptxProjectedShape3d.Spec(PptxProjectedShape3d.Camera(0.0,0.0,0.0,null),10.0,
                Color.BLUE,Color.RED,null,null,"matte",
                PptxProjectedShape3d.Light("flat",PptxProjectedShape3d.V(0.0,0.0,1.0)))
            assertTrue(PptxProjectedShape3d.draw(Canvas(image),bounds,spec,path))
            assertEquals(Color.BLUE,image.getPixel(30,80))
            assertEquals(0,Color.alpha(image.getPixel(50,80)))
            assertEquals(Color.BLUE,image.getPixel(80,80))
        } finally { image.recycle() }
    }
    @Test fun bevelsPreserveConcaveNotchAndEnclosedHole() {
        val image=Bitmap.createBitmap(200,200,Bitmap.Config.ARGB_8888)
        try {
            val bounds=RectF(30f,30f,170f,170f)
            val path=Path().apply {
                moveTo(30f,30f);lineTo(170f,30f);lineTo(170f,100f)
                lineTo(100f,100f);lineTo(100f,170f);lineTo(30f,170f);close()
                addRect(50f,50f,80f,80f,Path.Direction.CCW)
            }
            val spec=PptxProjectedShape3d.Spec(PptxProjectedShape3d.Camera(0.0,0.0,0.0,null),10.0,
                Color.BLUE,Color.RED,PptxProjectedShape3d.Bevel(4.0,4.0),null,"matte",
                PptxProjectedShape3d.Light("flat",PptxProjectedShape3d.V(0.0,0.0,1.0)))
            assertTrue(PptxProjectedShape3d.draw(Canvas(image),bounds,spec,path))
            assertEquals(Color.BLUE,image.getPixel(45,130))
            assertEquals(0,Color.alpha(image.getPixel(140,140)))
            assertEquals(0,Color.alpha(image.getPixel(65,65)))
            image.eraseColor(Color.TRANSPARENT)
            assertFalse(PptxProjectedShape3d.draw(Canvas(image),bounds,
                spec.copy(top=PptxProjectedShape3d.Bevel(30.0,4.0)),path))
            assertEquals(0,Color.alpha(image.getPixel(45,130)))
        } finally { image.recycle() }
    }
    @Test fun transparentBeveledHoleRetainsClearOpening() {
        val image=Bitmap.createBitmap(180,180,Bitmap.Config.ARGB_8888)
        try {
            val bounds=RectF(30f,30f,150f,150f)
            val outline=Path().apply {
                addRect(bounds,Path.Direction.CW)
                addRect(70f,70f,110f,110f,Path.Direction.CCW)
            }
            val spec=PptxProjectedShape3d.Spec(PptxProjectedShape3d.Camera(0.0,0.0,0.0,null),10.0,
                0x80ff0000.toInt(),0x800000ff.toInt(),PptxProjectedShape3d.Bevel(4.0,4.0),null,"matte",
                PptxProjectedShape3d.Light("flat",PptxProjectedShape3d.V(0.0,0.0,1.0)))
            assertTrue(PptxProjectedShape3d.draw(Canvas(image),bounds,spec,outline))
            assertEquals(192,Color.alpha(image.getPixel(45,90)))
            assertEquals(0,Color.alpha(image.getPixel(90,90)))
            assertEquals(0,Color.alpha(image.getPixel(10,10)))
        } finally { image.recycle() }
    }
    @Test fun multiplyBlendPreservesNonoverlapAndUsesOverlapColor() {
        val image=Bitmap.createBitmap(160,120,Bitmap.Config.ARGB_8888)
        try {
            val bounds=RectF(40f,30f,80f,70f)
            val path=Path().apply { addRect(bounds,Path.Direction.CW) }
            val a=PptxTablePaint.Shadow(0f,-10f,0f,Color.RED)
            val b=PptxTablePaint.Shadow(0f,10f,0f,Color.BLUE)
            val blend=PptxTablePaint.Shadow(0f,0f,0f,Color.BLACK,inputs=listOf(a,b),blendMode="mult")
            PptxTablePaint.drawShadow(Canvas(image),path,blend,PptxTablePaint.Fill.Solid(Color.BLACK),bounds)
            assertEquals(Color.RED,image.getPixel(35,50))
            assertEquals(Color.BLACK,image.getPixel(60,50))
            assertEquals(Color.BLUE,image.getPixel(85,50))
            assertEquals(0,Color.alpha(image.getPixel(10,10)))
        } finally { image.recycle() }
    }
    @Test fun pageFixedCompositeDisplacementStaysOnPageXAxis() {
        val image=Bitmap.createBitmap(220,220,Bitmap.Config.ARGB_8888)
        try {
            val bounds=RectF(30f,30f,50f,50f)
            val path=Path().apply { addRect(bounds,Path.Direction.CW) }
            val canvas=Canvas(image)
            canvas.translate(140f,20f);canvas.rotate(90f)
            val first=PptxTablePaint.Shadow(0f,20f,0f,Color.BLUE)
            val last=PptxTablePaint.Shadow(0f,30f,0f,Color.RED,rotates=false,inputs=listOf(first))
            PptxTablePaint.drawShadow(canvas,path,last,PptxTablePaint.Fill.Solid(Color.BLACK),bounds)
            assertEquals(Color.RED,image.getPixel(130,80))
            assertEquals(0,Color.alpha(image.getPixel(100,110)))
            val page=android.graphics.Matrix().apply { setScale(2f,2f) }
            assertEquals(3f,PptxTablePaint.compositeStageRadius(6f,false,page),.001f)
            page.setScale(2f,3f)
            org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
                PptxTablePaint.compositeStageRadius(6f,false,page)
            }
        } finally { image.recycle() }
    }
    @Test fun alphaThresholdUsesRenderedSourceBeforeTerminalShadow() {
        val image=Bitmap.createBitmap(180,120,Bitmap.Config.ARGB_8888)
        try {
            val bounds=RectF(20f,30f,60f,70f)
            val path=Path().apply { addRect(bounds,Path.Direction.CW) }
            val source=PptxTablePaint.Shadow(0f,0f,0f,Color.BLACK,sourceFill=true)
            val threshold=PptxTablePaint.Shadow(0f,0f,0f,Color.BLACK,inputs=listOf(source),
                pixelStage=PptxTablePaint.PixelStage("alphaBiLevel",50000))
            val terminal=PptxTablePaint.Shadow(0f,60f,0f,Color.RED,inputs=listOf(threshold))
            PptxTablePaint.drawShadow(Canvas(image),path,terminal,PptxTablePaint.Fill.Solid(0x80123456.toInt()),bounds)
            assertEquals(Color.RED,image.getPixel(100,50))
            assertEquals(0,Color.alpha(image.getPixel(40,50)))
            image.eraseColor(Color.TRANSPARENT)
            PptxTablePaint.drawShadow(Canvas(image),path,terminal,PptxTablePaint.Fill.Solid(0x40123456),bounds)
            assertEquals(0,Color.alpha(image.getPixel(100,50)))
        } finally { image.recycle() }
    }
    @Test fun wireframeProjectsBoundaryEdgesWithoutFillingCapOrTriangulationDiagonal() {
        val image=Bitmap.createBitmap(180,180,Bitmap.Config.ARGB_8888)
        try {
            val bounds=RectF(30f,30f,150f,150f)
            val spec=PptxProjectedShape3d.Spec(PptxProjectedShape3d.Camera(0.0,0.0,0.0,null),10.0,
                Color.BLUE,Color.RED,null,null,"legacyWireframe",
                PptxProjectedShape3d.Light("flat",PptxProjectedShape3d.V(0.0,0.0,1.0)))
            val path=Path().apply {
                addRect(bounds,Path.Direction.CW)
                addRect(65f,65f,115f,115f,Path.Direction.CCW)
            }
            assertTrue(PptxProjectedShape3d.draw(Canvas(image),bounds,spec,path))
            assertTrue(Color.alpha(image.getPixel(30,90))>0)
            assertTrue(Color.alpha(image.getPixel(65,90))>0)
            assertEquals(0,Color.alpha(image.getPixel(45,45)))
            assertEquals(0,Color.alpha(image.getPixel(90,90)))
        } finally { image.recycle() }
    }
    @Test fun terminalSourceReplacementDrawsOriginalPaintExactlyOnce() {
        val image=Bitmap.createBitmap(120,120,Bitmap.Config.ARGB_8888)
        try {
            val bounds=RectF(20f,20f,100f,100f)
            val source=PptxTablePaint.Shadow(0f,0f,0f,Color.BLACK,sourceFill=true)
            val effect=PptxTablePaint.Shadow(0f,0f,0f,Color.BLACK,inputs=listOf(source),
                pixelStage=PptxTablePaint.PixelStage("alphaModFix",50000))
            PptxTablePaint.draw(Canvas(image),bounds,PptxTablePaint.Fill.Solid(0x80ff0000.toInt()),effect)
            assertEquals(64,Color.alpha(image.getPixel(60,60)))
            assertEquals(255,Color.red(image.getPixel(60,60)))
            assertEquals(0,Color.alpha(image.getPixel(10,10)))
        } finally { image.recycle() }
    }
    @Test fun dependentInnerShadowClipsToPrecedingPaintAndPreservesCoverage() {
        val image=Bitmap.createBitmap(150,120,Bitmap.Config.ARGB_8888)
        try {
            val bounds=RectF(30f,30f,100f,90f)
            val source=PptxTablePaint.Shadow(0f,0f,0f,Color.BLACK,sourceFill=true)
            val inner=PptxTablePaint.Shadow(0f,12f,0f,Color.RED,inputs=listOf(source),innerStage=true)
            PptxTablePaint.draw(Canvas(image),bounds,PptxTablePaint.Fill.Solid(Color.BLUE),inner)
            assertEquals(Color.RED,image.getPixel(35,60))
            assertEquals(Color.BLUE,image.getPixel(70,60))
            assertEquals(0,Color.alpha(image.getPixel(20,60)))
            image.eraseColor(Color.TRANSPARENT)
            PptxTablePaint.draw(Canvas(image),bounds,PptxTablePaint.Fill.Solid(0x800000ff.toInt()),inner)
            assertEquals(128,Color.alpha(image.getPixel(35,60)))
            assertEquals(128,Color.alpha(image.getPixel(70,60)))
            assertEquals(0,Color.alpha(image.getPixel(110,60)))
        } finally { image.recycle() }
    }
    @Test fun pageFixedBlurUnderNonuniformScaleHasComparablePageAxisFalloff() {
        val image=Bitmap.createBitmap(260,220,Bitmap.Config.ARGB_8888)
        try {
            val bounds=RectF(20f,30f,40f,70f)
            val path=Path().apply { addRect(bounds,Path.Direction.CW) }
            val first=PptxTablePaint.Shadow(0f,0f,0f,Color.BLACK)
            val last=PptxTablePaint.Shadow(6f,30f,0f,Color.RED,rotates=false,inputs=listOf(first))
            val canvas=Canvas(image)
            canvas.translate(20f,20f);canvas.scale(2f,1f)
            PptxTablePaint.drawShadow(canvas,path,last,PptxTablePaint.Fill.Solid(Color.BLACK),bounds)
            assertTrue(Color.alpha(image.getPixel(110,70))>240)
            val horizontal=Color.alpha(image.getPixel(134,70))
            val vertical=Color.alpha(image.getPixel(110,94))
            assertTrue(horizontal in 1..127 && vertical in 1..127)
            assertTrue(kotlin.math.abs(horizontal-vertical)<=20)
            val matrix=android.graphics.Matrix().apply { setScale(2f,1f) }
            val pad=PptxTablePaint.pageBlurPadding(matrix,12f)
            assertEquals(6f,pad.first,.001f)
            assertEquals(12f,pad.second,.001f)
        } finally { image.recycle() }
    }

    @Test fun dependentGlowConsumesRenderedAlphaInsteadOfOriginalFace() {
        val xml="""<a:spPr xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
            <a:effectDag type="tree"><a:effect ref="fill"/>
            <a:alphaModFix amt="50000"/><a:glow rad="0"><a:srgbClr val="FF0000"/></a:glow>
            </a:effectDag></a:spPr>"""
        val root=javax.xml.parsers.DocumentBuilderFactory.newInstance().apply { isNamespaceAware=true }
            .newDocumentBuilder().parse(org.xml.sax.InputSource(java.io.StringReader(xml))).documentElement
        val glow=PptxTablePaint.shadows(root,{null},{null},1f).single()
        assertFalse(PptxTablePaint.replacesFace(glow))
        assertEquals("alphaModFix",glow.inputs.single().pixelStage?.kind)
        val bitmap=Bitmap.createBitmap(100,100,Bitmap.Config.ARGB_8888)
        try {
            val bounds=RectF(20f,20f,80f,80f)
            val path=Path().apply { addRect(bounds,Path.Direction.CW) }
            PptxTablePaint.drawShadow(Canvas(bitmap),path,glow,PptxTablePaint.Fill.Solid(Color.BLUE),bounds)
            assertEquals(128,Color.alpha(bitmap.getPixel(50,50)))
            assertEquals(255,Color.red(bitmap.getPixel(50,50)))
            assertEquals(0,Color.alpha(bitmap.getPixel(5,5)))
        } finally { bitmap.recycle() }
    }

    @Test fun expandedCompositeMasksAreBoundedBeforeFiltering() {
        assertEquals(10000L,PptxTablePaint.compositeMaskWork(100,100,emptyList(),1f))
        assertEquals(114L*114L+134L*134L,PptxTablePaint.compositeMaskWork(100,100,listOf(1f,2f),1f))
        assertThrows(IllegalArgumentException::class.java) {
            PptxTablePaint.compositeMaskWork(4000,4000,listOf(128f),1f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PptxTablePaint.compositeMaskWork(3000,3000,listOf(0f,0f,0f,0f),1f)
        }
    }

    @Test fun transparentDependentInnerShadowRetainsPrecedingPaint() {
        val image=Bitmap.createBitmap(100,100,Bitmap.Config.ARGB_8888)
        try {
            val bounds=RectF(20f,20f,80f,80f)
            val source=PptxTablePaint.Shadow(0f,0f,0f,Color.BLACK,sourceFill=true)
            val inner=PptxTablePaint.Shadow(128f,256f,0f,Color.TRANSPARENT,inputs=listOf(source),innerStage=true)
            PptxTablePaint.draw(Canvas(image),bounds,PptxTablePaint.Fill.Solid(Color.BLUE),inner)
            assertEquals(Color.BLUE,image.getPixel(50,50))
            assertEquals(0,Color.alpha(image.getPixel(10,10)))
        } finally { image.recycle() }
    }

    @Test fun dependentRgbaBlurPreservesSourceColorAndHonorsGrow() {
        fun read(grow: Boolean): PptxTablePaint.Shadow {
            val xml="""<a:spPr xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                <a:effectDag type="tree"><a:effect ref="fill"/>
                <a:blur rad="101600" grow="$grow"/></a:effectDag></a:spPr>"""
            val root=javax.xml.parsers.DocumentBuilderFactory.newInstance().apply { isNamespaceAware=true }
                .newDocumentBuilder().parse(org.xml.sax.InputSource(java.io.StringReader(xml))).documentElement
            return PptxTablePaint.shadows(root,{null},{null},1f,true).single()
        }
        val image=Bitmap.createBitmap(120,120,Bitmap.Config.ARGB_8888)
        try {
            val bounds=RectF(30f,30f,90f,90f)
            val grow=read(true)
            assertTrue(PptxTablePaint.replacesFace(grow))
            PptxTablePaint.draw(Canvas(image),bounds,PptxTablePaint.Fill.Solid(Color.BLUE),grow)
            assertEquals(Color.BLUE,image.getPixel(60,60))
            val edge=image.getPixel(27,60)
            assertTrue(Color.alpha(edge) in 1..254)
            assertEquals(255,Color.blue(edge))
            assertEquals(0,Color.red(edge))
            image.eraseColor(Color.TRANSPARENT)
            PptxTablePaint.draw(Canvas(image),bounds,PptxTablePaint.Fill.Solid(Color.BLUE),read(false))
            assertEquals(0,Color.alpha(image.getPixel(27,60)))
            assertTrue(Color.alpha(image.getPixel(31,60)) in 1..254)
        } finally { image.recycle() }
    }

    @Test fun rgbaBlurMixesColorsWithoutDarkTransparentFringes() {
        val image=Bitmap.createBitmap(41,21,Bitmap.Config.ARGB_8888)
        try {
            val canvas=Canvas(image)
            canvas.drawRect(5f,0f,20f,21f,android.graphics.Paint().apply { color=Color.RED })
            canvas.drawRect(20f,0f,36f,21f,android.graphics.Paint().apply { color=Color.BLUE })
            PptxTablePaint.blurRgba(image,2)
            val mixed=image.getPixel(20,10)
            assertEquals(255,Color.alpha(mixed))
            assertTrue(Color.red(mixed) in 1..254 && Color.blue(mixed) in 1..254)
            val edge=image.getPixel(3,10)
            assertTrue(Color.alpha(edge) in 1..254)
            assertEquals(255,Color.red(edge))
            assertEquals(0,Color.blue(edge))
        } finally { image.recycle() }
    }

    @Test fun grayscaleAndBilevelPreserveOpacityAndRespectThreshold() {
        val gray=PptxTablePaint.PixelStage("grayscl")
        val blackWhite=PptxTablePaint.PixelStage("biLevel",50000)
        assertEquals(0x80363636.toInt(),PptxTablePaint.applyPixelStage(0x80ff0000.toInt(),gray))
        assertEquals(0x80000000.toInt(),PptxTablePaint.applyPixelStage(0x80ff0000.toInt(),blackWhite))
        assertEquals(0x80ffffff.toInt(),PptxTablePaint.applyPixelStage(0x8000ff00.toInt(),blackWhite))
        assertEquals(0,PptxTablePaint.applyPixelStage(0,gray))
        assertEquals(0x7f808080,PptxTablePaint.applyPixelStage(0x7f808080,gray))
    }
    @Test fun dependentColorEffectsOperateOnExplicitRenderedFill() {
        val xml="""<a:spPr xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
            <a:effectDag type="tree"><a:effect ref="fill"/><a:grayscl/>
            <a:biLevel thresh="50000"/></a:effectDag></a:spPr>"""
        val root=javax.xml.parsers.DocumentBuilderFactory.newInstance().apply { isNamespaceAware=true }
            .newDocumentBuilder().parse(org.xml.sax.InputSource(java.io.StringReader(xml))).documentElement
        val effect=PptxTablePaint.shadows(root,{null},{null},1f,true).single()
        assertTrue(PptxTablePaint.replacesFace(effect))
        val image=Bitmap.createBitmap(80,80,Bitmap.Config.ARGB_8888)
        try {
            val bounds=RectF(10f,10f,70f,70f)
            PptxTablePaint.draw(Canvas(image),bounds,PptxTablePaint.Fill.Solid(0x8000ff00.toInt()),effect)
            assertEquals(0x80ffffff.toInt(),image.getPixel(40,40))
            assertEquals(0,Color.alpha(image.getPixel(2,2)))
        } finally { image.recycle() }
    }

    @Test fun standaloneFillEffectsRequireOptInAndPreserveSourceReplacement() {
        fun root(body: String): org.w3c.dom.Node {
            val xml="""<a:spPr xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                <a:effectLst>$body</a:effectLst></a:spPr>"""
            return javax.xml.parsers.DocumentBuilderFactory.newInstance().apply { isNamespaceAware=true }
                .newDocumentBuilder().parse(org.xml.sax.InputSource(java.io.StringReader(xml))).documentElement
        }
        for(body in listOf("<a:blur rad=\"101600\" grow=\"true\"/>","<a:softEdge rad=\"101600\"/>")) {
            assertThrows(java.io.IOException::class.java) { PptxTablePaint.shadows(root(body),{null},{null},1f) }
            val effect=PptxTablePaint.shadows(root(body),{null},{null},1f,true).single()
            assertTrue(PptxTablePaint.replacesFace(effect))
        }
        assertThrows(java.io.IOException::class.java) {
            PptxTablePaint.shadows(root("<a:softEdge/>"),{null},{null},1f,true)
        }
        val blur=PptxTablePaint.shadows(root("<a:blur rad=\"101600\"/>"),{null},{null},1f,true).single()
        val soft=PptxTablePaint.shadows(root("<a:softEdge rad=\"101600\"/>"),{null},{null},1f,true).single()
        val image=Bitmap.createBitmap(120,120,Bitmap.Config.ARGB_8888)
        try {
            val bounds=RectF(30f,30f,90f,90f)
            val fill=PptxTablePaint.Fill.Solid(0x80ff0000.toInt())
            PptxTablePaint.draw(Canvas(image),bounds,fill,blur)
            assertTrue(Color.alpha(image.getPixel(27,60)) in 1..127)
            image.eraseColor(Color.TRANSPARENT)
            PptxTablePaint.draw(Canvas(image),bounds,fill,soft)
            assertEquals(0x80ff0000.toInt(),image.getPixel(60,60))
            assertTrue(Color.alpha(image.getPixel(33,60)) in 1..127)
            assertEquals(0,Color.alpha(image.getPixel(27,60)))
        } finally { image.recycle() }
    }

    @Test fun softEdgeKeepsInteriorColorsAndFeathersTransparentHoles() {
        val image=Bitmap.createBitmap(80,80,Bitmap.Config.ARGB_8888)
        try {
            val c=Canvas(image)
            val paint=android.graphics.Paint().apply { color=0x8000ff00.toInt() }
            c.drawRect(5f,5f,75f,75f,paint)
            paint.xfermode=android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR)
            c.drawRect(30f,30f,50f,50f,paint)
            PptxTablePaint.softenCoverage(image,8f)
            assertEquals(0x8000ff00.toInt(),image.getPixel(18,18))
            val holeEdge=image.getPixel(27,40)
            assertTrue(Color.alpha(holeEdge) in 1..127)
            assertEquals(255,Color.green(holeEdge))
            assertEquals(0,Color.alpha(image.getPixel(40,40)))
            assertEquals(0,Color.alpha(image.getPixel(3,40)))
        } finally { image.recycle() }
    }

    @Test fun dependentSoftEdgePreservesSourceAlphaAndComposesWithPixelStages() {
        val xml="""<a:spPr xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
            <a:effectDag type="tree"><a:effect ref="fill"/><a:softEdge rad="101600"/>
            <a:alphaModFix amt="50000"/></a:effectDag></a:spPr>"""
        val root=javax.xml.parsers.DocumentBuilderFactory.newInstance().apply { isNamespaceAware=true }
            .newDocumentBuilder().parse(org.xml.sax.InputSource(java.io.StringReader(xml))).documentElement
        val effect=PptxTablePaint.shadows(root,{null},{null},1f,true).single()
        assertTrue(PptxTablePaint.replacesFace(effect))
        val image=Bitmap.createBitmap(100,100,Bitmap.Config.ARGB_8888)
        try {
            PptxTablePaint.draw(Canvas(image),RectF(20f,20f,80f,80f),PptxTablePaint.Fill.Solid(Color.BLUE),effect)
            assertEquals(128,Color.alpha(image.getPixel(50,50)))
            assertTrue(Color.alpha(image.getPixel(23,50)) in 1..127)
            assertEquals(0,Color.alpha(image.getPixel(18,50)))
        } finally { image.recycle() }
    }

    @Test fun duotoneInterpolatesEndpointsAndRetainsSourceAlpha() {
        val stage=PptxTablePaint.PixelStage("duotone",Color.RED,Color.BLUE)
        assertEquals(0x80ff0000.toInt(),PptxTablePaint.applyPixelStage(0x80000000.toInt(),stage))
        assertEquals(0x800000ff.toInt(),PptxTablePaint.applyPixelStage(0x80ffffff.toInt(),stage))
        assertEquals(0x807f0080.toInt(),PptxTablePaint.applyPixelStage(0x80808080.toInt(),stage))
        assertEquals(0,PptxTablePaint.applyPixelStage(0,stage))
    }

    @Test fun luminanceAdjustmentsHaveIdentityAndSignedEndpoints() {
        val color=0x80204080.toInt()
        fun adjust(bright: Int,contrast: Int)=PptxTablePaint.applyPixelStage(color,
            PptxTablePaint.PixelStage("lum",bright,contrast))
        assertEquals(color,adjust(0,0))
        assertEquals(0x80ffffff.toInt(),adjust(100000,0))
        assertEquals(0x80000000.toInt(),adjust(-100000,0))
        assertEquals(0x80808080.toInt(),adjust(0,-100000))
        assertTrue(Color.red(adjust(0,50000))<Color.red(color))
    }

    @Test fun parsedDuotoneAndLuminanceComposeWithoutPaintingOriginalTwice() {
        val xml="""<a:spPr xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
            <a:effectDag type="tree"><a:effect ref="fill"/>
            <a:duotone><a:srgbClr val="FF0000"/><a:srgbClr val="0000FF"/></a:duotone>
            <a:lum bright="50000" contrast="0"/></a:effectDag></a:spPr>"""
        val root=javax.xml.parsers.DocumentBuilderFactory.newInstance().apply { isNamespaceAware=true }
            .newDocumentBuilder().parse(org.xml.sax.InputSource(java.io.StringReader(xml))).documentElement
        val effect=PptxTablePaint.shadows(root,{null},{null},1f,true).single()
        assertTrue(PptxTablePaint.replacesFace(effect))
        val image=Bitmap.createBitmap(80,80,Bitmap.Config.ARGB_8888)
        try {
            PptxTablePaint.draw(Canvas(image),RectF(10f,10f,70f,70f),PptxTablePaint.Fill.Solid(0x80000000.toInt()),effect)
            val color=image.getPixel(40,40)
            assertEquals(128,Color.alpha(color))
            assertEquals(255,Color.red(color))
            assertTrue(Color.green(color) in 127..129 && Color.blue(color) in 127..129)
            assertEquals(0,Color.alpha(image.getPixel(2,2)))
        } finally { image.recycle() }
    }

    @Test fun reflectionKeepsColorAndFadesAwayFromAnchor() {
        val xml="""<a:spPr xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
            <a:effectLst><a:reflection sy="-100000" algn="b" dir="5400000" dist="12700"
            stA="80000" endA="0" endPos="100000"/></a:effectLst></a:spPr>"""
        val root=javax.xml.parsers.DocumentBuilderFactory.newInstance().apply { isNamespaceAware=true }
            .newDocumentBuilder().parse(org.xml.sax.InputSource(java.io.StringReader(xml))).documentElement
        val sh=PptxTablePaint.shadows(root,{null},{null},1f).single()
        assertFalse(PptxTablePaint.replacesFace(sh))
        val image=Bitmap.createBitmap(100,120,Bitmap.Config.ARGB_8888)
        try {
            PptxTablePaint.draw(Canvas(image),RectF(20f,10f,80f,50f),PptxTablePaint.Fill.Solid(Color.RED),sh)
            assertEquals(Color.RED,image.getPixel(50,30))
            val near=image.getPixel(50,54)
            val far=image.getPixel(50,85)
            assertTrue(Color.alpha(near)>Color.alpha(far) && Color.alpha(far)>0)
            assertEquals(255,Color.red(near))
            assertEquals(0,Color.alpha(image.getPixel(50,100)))
        } finally { image.recycle() }
    }

    @Test fun explicitStrokeSourceRetainsLineWithoutRepaintingFill() {
        val xml="""<a:spPr xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
            <a:effectDag type="tree"><a:effect ref="line"/><a:alphaModFix amt="50000"/></a:effectDag>
            </a:spPr>"""
        val root=javax.xml.parsers.DocumentBuilderFactory.newInstance().apply { isNamespaceAware=true }
            .newDocumentBuilder().parse(org.xml.sax.InputSource(java.io.StringReader(xml))).documentElement
        val sh=PptxTablePaint.shadows(root,{null},{null},1f,true,true).single()
        assertTrue(PptxTablePaint.replacesLine(sh))
        assertFalse(PptxTablePaint.replacesFill(sh))
        val image=Bitmap.createBitmap(100,100,Bitmap.Config.ARGB_8888)
        try {
            val bounds=RectF(20f,20f,80f,80f)
            val path=Path().apply { addRect(bounds,Path.Direction.CW) }
            PptxTablePaint.drawShadow(Canvas(image),path,sh,PptxTablePaint.Fill.Solid(Color.RED),bounds,
                RectF(15f,15f,85f,85f)) { c ->
                c.drawRect(bounds,android.graphics.Paint().apply {
                    color=Color.BLUE;style=android.graphics.Paint.Style.STROKE;strokeWidth=6f
                })
            }
            assertEquals(0,Color.alpha(image.getPixel(50,50)))
            assertEquals(128,Color.alpha(image.getPixel(20,50)))
            assertEquals(255,Color.blue(image.getPixel(20,50)))
        } finally { image.recycle() }
    }

    @Test fun mixedStandaloneEffectsProduceSingleFaceReplacement() {
        val xml="""<a:spPr xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
            <a:effectLst><a:blur rad="12700"/><a:outerShdw><a:srgbClr val="000000"/></a:outerShdw>
            <a:innerShdw><a:srgbClr val="FF0000"/></a:innerShdw><a:softEdge rad="25400"/></a:effectLst></a:spPr>"""
        val root=javax.xml.parsers.DocumentBuilderFactory.newInstance().apply { isNamespaceAware=true }
            .newDocumentBuilder().parse(org.xml.sax.InputSource(java.io.StringReader(xml))).documentElement
        val effects=PptxTablePaint.shadows(root,{null},{null},1f,true)
        assertEquals(2,effects.size)
        assertEquals(1,effects.count(PptxTablePaint::replacesFace))
        assertTrue(effects.last().rgbaBlur!!.softEdge)
        assertTrue(effects.last().inputs.single().inputs.single().innerStage)
    }

    @Test fun pixelEffectsHonorColorMatchAlphaAndTransparentDuotone() {
        val p=PptxTablePaint
        assertEquals(0x400000ff,p.applyPixelStage(0x80ff0000.toInt(),
            PptxTablePaint.PixelStage("clrChange",0x80ff0000.toInt(),0x400000ff,true)))
        assertEquals(0x800000ff.toInt(),p.applyPixelStage(0x80ff0000.toInt(),
            PptxTablePaint.PixelStage("clrChange",Color.RED,0x400000ff,false)))
        assertEquals(0x40ff0000,p.applyPixelStage(0x80000000.toInt(),
            PptxTablePaint.PixelStage("duotone",0x80ff0000.toInt(),Color.BLUE)))
        assertEquals(0xff000000.toInt(),p.applyPixelStage(0,PptxTablePaint.PixelStage("alphaInv"),true))
        assertEquals(0,p.applyPixelStage(0,PptxTablePaint.PixelStage("alphaCeiling"),true))
    }

    @Test fun embeddedPictureEffectsUseDecodedPixelsBeforeCrop() {
        val source=Bitmap.createBitmap(10,10,Bitmap.Config.ARGB_8888)
        val output=Bitmap.createBitmap(40,40,Bitmap.Config.ARGB_8888)
        try {
            source.eraseColor(Color.RED)
            val bytes=java.io.ByteArrayOutputStream().also {
                assertTrue(source.compress(Bitmap.CompressFormat.PNG,100,it))
            }.toByteArray()
            val xml="""<a:blip xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                <a:clrChange useA="0"><a:clrFrom><a:srgbClr val="FF0000"/></a:clrFrom>
                <a:clrTo><a:srgbClr val="0000FF"/></a:clrTo></a:clrChange><a:alphaRepl a="50000"/>
                </a:blip>"""
            val root=javax.xml.parsers.DocumentBuilderFactory.newInstance().apply { isNamespaceAware=true }
                .newDocumentBuilder().parse(org.xml.sax.InputSource(java.io.StringReader(xml))).documentElement
            val effects=PptxTableStyle.children(root)
            PptxPictureRenderer.draw(Canvas(output),bytes,PptxPictureRenderer.Crop(),RectF(0f,0f,40f,40f),effects)
            assertEquals(0x800000ff.toInt(),output.getPixel(20,20))
        } finally { source.recycle();output.recycle() }
    }
}
