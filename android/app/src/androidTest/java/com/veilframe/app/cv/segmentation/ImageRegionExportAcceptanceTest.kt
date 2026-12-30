package com.veilframe.app.cv.segmentation

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.veilframe.app.media.ImageEditState
import com.veilframe.app.media.ImagePiiRegionScanner
import com.veilframe.app.media.transform.ImageTransformEngine
import com.veilframe.app.privacy.PiiClass
import com.veilframe.app.privacy.PiiDetection
import com.veilframe.app.privacy.PiiRedactionStyle
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ImageRegionExportAcceptanceTest {
    @Test fun nativeSizeRegionGeometryAndRotatedLosslessExportCoverSyntheticEdgesAndOverlap() {
        val width=2600
        val height=1800
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val sourceFile=File.createTempFile("region_source_",".png",context.cacheDir)
        val outputFile=File.createTempFile("region_result_",".png",context.cacheDir)
        val fixture=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
        var source: Bitmap?=null
        var transformed: Bitmap?=null
        var reopened: Bitmap?=null
        try {
            fixture.eraseColor(Color.WHITE)
            val canvas=Canvas(fixture)
            val paint=Paint().apply { color=Color.RED }
            // Synthetic target A crosses a region overlap; B touches the source edge.
            canvas.drawRect(1170f,100f,1250f,150f,paint)
            canvas.drawRect(2570f,1760f,2600f,1800f,paint)
            sourceFile.outputStream().use { assertTrue(fixture.compress(Bitmap.CompressFormat.PNG,100,it)) }
            val tiles=ImagePiiRegionScanner.planTiles(width,height)
            val mapped=mutableListOf<PiiDetection>()
            val decoder=requireNotNull(BitmapRegionDecoder.newInstance(sourceFile.absolutePath,false))
            try {
                val targets=listOf(RectF(1170f,100f,1250f,150f),RectF(2570f,1760f,2600f,1800f))
                for(tile in tiles) {
                    val bitmap=requireNotNull(decoder.decodeRegion(tile.rect,BitmapFactory.Options().apply {
                        inSampleSize=1;inPreferredConfig=Bitmap.Config.ARGB_8888
                    }))
                    try {
                        assertEquals(tile.right-tile.left,bitmap.width)
                        assertEquals(tile.bottom-tile.top,bitmap.height)
                        for(target in targets) {
                            val intersection=RectF(target)
                            if(intersection.intersect(RectF(tile.rect))) {
                                intersection.offset(-tile.left.toFloat(),-tile.top.toFloat())
                                val x=((intersection.left+intersection.right)/2).toInt()
                                val y=((intersection.top+intersection.bottom)/2).toInt()
                                assertEquals(Color.RED,bitmap.getPixel(x,y))
                                mapped.add(ImagePiiRegionScanner.toSource(
                                    PiiDetection(intersection,PiiClass.FACE,0.9f),tile,width,height))
                            }
                        }
                    } finally { bitmap.recycle() }
                }
            } finally { decoder.recycle() }
            val boxes=ImagePiiRegionScanner.mergeRegionDetections(mapped)
            assertTrue(boxes.size>=2)
            source=requireNotNull(BitmapFactory.decodeFile(sourceFile.absolutePath))
            val state=ImageEditState(rotationAngle=90f,piiDetections=boxes).apply {
                piiRedactionStyle=PiiRedactionStyle.SOLID_BLACK
            }
            transformed=ImageTransformEngine.transform(source,state,width,height,true)
            assertEquals(height,transformed.width)
            assertEquals(width,transformed.height)
            outputFile.outputStream().use { assertTrue(transformed.compress(Bitmap.CompressFormat.PNG,100,it)) }
            reopened=requireNotNull(BitmapFactory.decodeFile(outputFile.absolutePath))
            fun pixelAtSource(x: Int,y: Int)=reopened.getPixel(height-1-y,x)
            for(y in 100 until 150) for(x in 1170 until 1250) assertEquals(Color.BLACK,pixelAtSource(x,y))
            for(y in 1760 until 1800) for(x in 2570 until 2600) assertEquals(Color.BLACK,pixelAtSource(x,y))
            assertEquals(Color.WHITE,pixelAtSource(500,500))
            assertEquals(Color.RED,source.getPixel(1200,120))
        } finally {
            reopened?.recycle()
            if(transformed!==source) transformed?.recycle()
            source?.recycle()
            fixture.recycle()
            sourceFile.delete();outputFile.delete()
        }
    }
}
