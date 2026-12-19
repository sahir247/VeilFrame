package com.veilframe.app.pdf.operations

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.RectF
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.util.Matrix
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.apache.poi.ss.usermodel.CellType

import org.apache.poi.xwpf.usermodel.XWPFDocument
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTOnOff
import org.apache.poi.xslf.usermodel.XMLSlideShow
import org.apache.poi.xslf.usermodel.XSLFSlide
import org.apache.poi.xslf.usermodel.XSLFShape
import org.apache.poi.xslf.usermodel.XSLFTextShape
import org.apache.poi.xslf.usermodel.XSLFSimpleShape
import org.apache.poi.xslf.usermodel.XSLFPictureShape
import org.apache.poi.xslf.usermodel.XSLFGroupShape
import org.apache.poi.sl.usermodel.Placeholder
import org.apache.poi.sl.usermodel.Shape
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream


internal object PptxShapeGeometryHelper {
    internal fun extractThemeColorScheme(slide: Any?): Map<String, String> {
        val colorMap = mutableMapOf<String, String>()
        if (slide !is XSLFSlide) return colorMap
        try {
            val theme = slide.theme
            if (theme != null) {
                val ctTheme = try { theme.javaClass.getMethod("getXmlObject").invoke(theme) } catch (_: Throwable) { null }
                val xmlStr = ctTheme?.toString() ?: ""
                val clrSchemeMatch = Regex("""<[^>]*clrScheme[^>]*name=["']([^"']*)["'][^>]*>(.*?)</[^>]*clrScheme>""", RegexOption.DOT_MATCHES_ALL).find(xmlStr)
                val schemeContent = clrSchemeMatch?.groupValues?.get(2) ?: xmlStr

                val schemeColorTags = listOf("dk1", "lt1", "dk2", "lt2", "accent1", "accent2", "accent3", "accent4", "accent5", "accent6", "hlink", "folHlink")
                for (tag in schemeColorTags) {
                    val tagMatch = Regex("""<a:$tag>\s*<a:srgbClr\s+val=["']([0-9A-Fa-f]{6})["']""", RegexOption.IGNORE_CASE).find(schemeContent)
                    if (tagMatch != null) {
                        colorMap[tag] = "#${tagMatch.groupValues[1]}"
                    } else {
                        val sysMatch = Regex("""<a:$tag>\s*<a:sysClr\s+[^>]*lastClr=["']([0-9A-Fa-f]{6})["']""", RegexOption.IGNORE_CASE).find(schemeContent)
                        if (sysMatch != null) {
                            colorMap[tag] = "#${sysMatch.groupValues[1]}"
                        }
                    }
                }
            }
        } catch (_: Throwable) { }
        return colorMap
    }

    /**
     * Renders supported PowerPoint slide content to bounded bitmaps; layout and font substitution are approximate.
     * Returns a list of Bitmaps, one per slide.
     */

    /**
     * Gets slide dimensions in EMUs without using java.awt.
     */
    internal fun getSlideDimensionsEmu(ppt: XMLSlideShow): Pair<Long, Long> {
        return try {
            val ctPresentation = try {
                ppt.javaClass.getMethod("getCTPresentation").invoke(ppt)
            } catch (t: Throwable) { null }
            if (ctPresentation != null) {
                val sldSz = ctPresentation.javaClass.getMethod("getSldSz").invoke(ctPresentation)
                if (sldSz != null) {
                    val cx = (sldSz.javaClass.getMethod("getCx").invoke(sldSz) as? Number)?.toLong() ?: 9144000L
                    val cy = (sldSz.javaClass.getMethod("getCy").invoke(sldSz) as? Number)?.toLong() ?: 5143500L
                    return Pair(cx, cy)
                }
            }
            Pair(9144000L, 5143500L)
        } catch (t: Throwable) {
            Pair(9144000L, 5143500L)
        }
    }

    /**
     * Extracts shape bounds in EMU units directly from XML, avoiding java.awt dependencies.
     */
    internal fun getShapeBoundsEmu(shape: Any): FloatArray? {
        return try {
            val xmlObj = try {
                shape.javaClass.getMethod("getXmlObject").invoke(shape)
            } catch (t: Throwable) {
                try {
                    val method = shape.javaClass.getDeclaredMethod("fetchXmlObject")
                    method.isAccessible = true
                    method.invoke(shape)
                } catch (t2: Throwable) { null }
            } ?: return null

            val spPr = try {
                xmlObj.javaClass.getMethod("getSpPr").invoke(xmlObj)
            } catch (t: Throwable) { null } ?: return null

            val xfrm = try {
                spPr.javaClass.getMethod("getXfrm").invoke(spPr)
            } catch (t: Throwable) { null } ?: return null

            val off = try { xfrm.javaClass.getMethod("getOff").invoke(xfrm) } catch (t: Throwable) { null }
            val ext = try { xfrm.javaClass.getMethod("getExt").invoke(xfrm) } catch (t: Throwable) { null }

            val x = (try { off?.javaClass?.getMethod("getX")?.invoke(off) as? Number } catch (t: Throwable) { null })?.toFloat()
            val y = (try { off?.javaClass?.getMethod("getY")?.invoke(off) as? Number } catch (t: Throwable) { null })?.toFloat()
            val cx = (try { ext?.javaClass?.getMethod("getCx")?.invoke(ext) as? Number } catch (t: Throwable) { null })?.toFloat()
            val cy = (try { ext?.javaClass?.getMethod("getCy")?.invoke(ext) as? Number } catch (t: Throwable) { null })?.toFloat()

            if (x != null && y != null && cx != null && cy != null) {
                floatArrayOf(x, y, cx, cy)
            } else null
        } catch (t: Throwable) {
            null
        }
    }

    /**
     * Extracts normalized shape bounds (left, top, width, height: 0.0f..1.0f)
     * using getAnchor() reflection with fallback to XMLBeans without java.awt compile dependencies.
     */
    private fun extractLongValueOC(obj: Any?): Long? {
        if (obj == null) return null
        if (obj is Number) return obj.toLong()
        try {
            val longValMethod = obj.javaClass.getMethod("getLongValue")
            val v = longValMethod.invoke(obj)
            if (v is Number) return v.toLong()
        } catch (_: Throwable) { }
        try {
            val str = obj.toString().trim()
            val num = str.toLongOrNull()
            if (num != null) return num
            val doubleNum = str.toDoubleOrNull()
            if (doubleNum != null) return doubleNum.toLong()
        } catch (_: Throwable) { }
        return null
    }

    internal fun admitSlideBounds(x: Double,y: Double,w: Double,h: Double): FloatArray? {
        if (!x.isFinite() || !y.isFinite() || !w.isFinite() || !h.isFinite() ||
            x !in -100.0..100.0 || y !in -100.0..100.0 || w<=0 || h<=0 || w>100 || h>100) return null
        return floatArrayOf(x.toFloat(),y.toFloat(),w.toFloat(),h.toFloat())
    }

    internal fun admitLineBounds(x: Double,y: Double,w: Double,h: Double): FloatArray? {
        if(!listOf(x,y,w,h).all { it.isFinite() } || x !in -100.0..100.0 || y !in -100.0..100.0 ||
            w !in 0.0..100.0 || h !in 0.0..100.0 || (w==0.0 && h==0.0)) return null
        return floatArrayOf(x.toFloat(),y.toFloat(),w.toFloat(),h.toFloat())
    }

    internal fun getShapeNormalizedBounds(
        shape: Any,
        slide: Any?,
        slideWidthEmu: Long,
        slideHeightEmu: Long
    ): FloatArray? {
        // Strategy 1: XMLBeans direct EMU extraction
        val directXml = getXmlShapeBoundsNormalized(shape, slideWidthEmu, slideHeightEmu)
        if (directXml != null) return directXml

        // Strategy 2: If placeholder, resolve from Slide Layout / Master
        if (slide is XSLFSlide && shape is XSLFShape) {
            try {
                val phDetails = try { shape.placeholderDetails } catch (_: Throwable) { null }
                val phType = phDetails?.placeholder
                if (phType != null) {
                    val layoutShapes = try { slide.slideLayout?.shapes } catch (_: Throwable) { emptyList() } ?: emptyList()
                    for (lShape in layoutShapes) {
                        if (lShape.placeholderDetails?.placeholder == phType) {
                            val lBounds = getXmlShapeBoundsNormalized(lShape, slideWidthEmu, slideHeightEmu)
                            if (lBounds != null) return lBounds
                        }
                    }
                    val masterShapes = try { slide.slideLayout?.slideMaster?.shapes } catch (_: Throwable) { emptyList() } ?: emptyList()
                    for (mShape in masterShapes) {
                        if (mShape.placeholderDetails?.placeholder == phType) {
                            val mBounds = getXmlShapeBoundsNormalized(mShape, slideWidthEmu, slideHeightEmu)
                            if (mBounds != null) return mBounds
                        }
                    }
                }
            } catch (_: Throwable) { }
        }

        // Strategy 3: Try getAnchor() via reflection
        try {
            val anchor = shape.javaClass.getMethod("getAnchor").invoke(shape)
            if (anchor != null) {
                val x = (anchor.javaClass.getMethod("getX").invoke(anchor) as? Number)?.toDouble()
                val y = (anchor.javaClass.getMethod("getY").invoke(anchor) as? Number)?.toDouble()
                val w = (anchor.javaClass.getMethod("getWidth").invoke(anchor) as? Number)?.toDouble()
                val h = (anchor.javaClass.getMethod("getHeight").invoke(anchor) as? Number)?.toDouble()

                val slideWPt = if (slideWidthEmu > 0) slideWidthEmu / 12700.0 else 720.0
                val slideHPt = if (slideHeightEmu > 0) slideHeightEmu / 12700.0 else 540.0

                if (x != null && y != null && w != null && h != null && w > 0 && h > 0) {
                    return admitSlideBounds(x/slideWPt,y/slideHPt,w/slideWPt,h/slideHPt)
                }
            }
        } catch (_: Throwable) { }

        return null
    }

    internal fun getXmlShapeBoundsNormalized(
        shape: Any,
        slideWidthEmu: Long,
        slideHeightEmu: Long
    ): FloatArray? {
        if (slideWidthEmu <= 0 || slideHeightEmu <= 0) return null
        try {
            val xmlObj = try {
                shape.javaClass.getMethod("getXmlObject").invoke(shape)
            } catch (t: Throwable) {
                try {
                    val method = shape.javaClass.getDeclaredMethod("fetchXmlObject")
                    method.isAccessible = true
                    method.invoke(shape)
                } catch (t2: Throwable) { null }
            } ?: return null

            var xfrm: Any? = null
            xfrm = tryGetXfrmOC(xmlObj, "getSpPr")
            if (xfrm == null) xfrm = tryGetXfrmOC(xmlObj, "getGrpSpPr")
            if (xfrm == null) {
                for (methodName in listOf("getCxnSpPr", "getNvSpPr", "getNvPicPr", "getNvCxnSpPr")) {
                    xfrm = tryGetXfrmOC(xmlObj, methodName)
                    if (xfrm != null) break
                }
            }
            if (xfrm == null) {
                xfrm = try { xmlObj.javaClass.getMethod("getXfrm").invoke(xmlObj) } catch (_: Throwable) { null }
            }

            if (xfrm == null) return null

            val off = try { xfrm.javaClass.getMethod("getOff").invoke(xfrm) } catch (_: Throwable) { null }
            val ext = try { xfrm.javaClass.getMethod("getExt").invoke(xfrm) } catch (_: Throwable) { null }

            val rawX = try { off?.javaClass?.getMethod("getX")?.invoke(off) } catch (_: Throwable) { null }
            val rawY = try { off?.javaClass?.getMethod("getY")?.invoke(off) } catch (_: Throwable) { null }
            val rawCx = try { ext?.javaClass?.getMethod("getCx")?.invoke(ext) } catch (_: Throwable) { null }
            val rawCy = try { ext?.javaClass?.getMethod("getCy")?.invoke(ext) } catch (_: Throwable) { null }

            val rawXVal = extractLongValueOC(rawX)
            val rawYVal = extractLongValueOC(rawY)
            val rawCxVal = extractLongValueOC(rawCx)
            val rawCyVal = extractLongValueOC(rawCy)

            if (rawXVal != null && rawYVal != null && rawCxVal != null && rawCyVal != null && rawCxVal > 0 && rawCyVal > 0) {
                var curX: Long = rawXVal
                var curY: Long = rawYVal
                var curCx: Long = rawCxVal
                var curCy: Long = rawCyVal

                // Apply parent group transforms recursively if shape is nested in a group shape
                var parentShape = (shape as? XSLFShape)?.parent
                while (parentShape is XSLFGroupShape) {
                    val groupXml = try { parentShape.javaClass.getMethod("getXmlObject").invoke(parentShape) } catch (_: Throwable) { null }
                    if (groupXml != null) {
                        val grpXfrm = tryGetXfrmOC(groupXml, "getGrpSpPr")
                            ?: try { groupXml.javaClass.getMethod("getXfrm").invoke(groupXml) } catch (_: Throwable) { null }
                        if (grpXfrm != null) {
                            val gOff = try { grpXfrm.javaClass.getMethod("getOff").invoke(grpXfrm) } catch (_: Throwable) { null }
                            val gExt = try { grpXfrm.javaClass.getMethod("getExt").invoke(grpXfrm) } catch (_: Throwable) { null }
                            val gChOff = try { grpXfrm.javaClass.getMethod("getChOff").invoke(grpXfrm) } catch (_: Throwable) { null }
                            val gChExt = try { grpXfrm.javaClass.getMethod("getChExt").invoke(grpXfrm) } catch (_: Throwable) { null }

                            val gX = extractLongValueOC(try { gOff?.javaClass?.getMethod("getX")?.invoke(gOff) } catch (_: Throwable) { null }) ?: 0L
                            val gY = extractLongValueOC(try { gOff?.javaClass?.getMethod("getY")?.invoke(gOff) } catch (_: Throwable) { null }) ?: 0L
                            val gCx = extractLongValueOC(try { gExt?.javaClass?.getMethod("getCx")?.invoke(gExt) } catch (_: Throwable) { null }) ?: slideWidthEmu
                            val gCy = extractLongValueOC(try { gExt?.javaClass?.getMethod("getCy")?.invoke(gExt) } catch (_: Throwable) { null }) ?: slideHeightEmu

                            val chX = extractLongValueOC(try { gChOff?.javaClass?.getMethod("getX")?.invoke(gChOff) } catch (_: Throwable) { null }) ?: gX
                            val chY = extractLongValueOC(try { gChOff?.javaClass?.getMethod("getY")?.invoke(gChOff) } catch (_: Throwable) { null }) ?: gY
                            val chCx = extractLongValueOC(try { gChExt?.javaClass?.getMethod("getCx")?.invoke(gChExt) } catch (_: Throwable) { null }) ?: gCx
                            val chCy = extractLongValueOC(try { gChExt?.javaClass?.getMethod("getCy")?.invoke(gChExt) } catch (_: Throwable) { null }) ?: gCy

                            val scaleX = if (chCx > 0) gCx.toDouble() / chCx.toDouble() else 1.0
                            val scaleY = if (chCy > 0) gCy.toDouble() / chCy.toDouble() else 1.0

                            curX = (gX + (curX - chX) * scaleX).toLong()
                            curY = (gY + (curY - chY) * scaleY).toLong()
                            curCx = (curCx * scaleX).toLong()
                            curCy = (curCy * scaleY).toLong()
                        }
                    }
                    parentShape = parentShape.parent
                }

                return admitSlideBounds(curX.toDouble()/slideWidthEmu,curY.toDouble()/slideHeightEmu,
                    curCx.toDouble()/slideWidthEmu,curCy.toDouble()/slideHeightEmu)
            }
        } catch (_: Throwable) { }
        return null
    }

    /** Helper: tries parentObj.getMethodName().getXfrm() via reflection */
    private fun tryGetXfrmOC(parentObj: Any, prMethodName: String): Any? {
        return try {
            val pr = parentObj.javaClass.getMethod(prMethodName).invoke(parentObj) ?: return null
            pr.javaClass.getMethod("getXfrm").invoke(pr)
        } catch (_: Throwable) { null }
    }

    internal enum class ShapeGeom { RECTANGLE, ROUNDED_RECTANGLE, ELLIPSE, HEXAGON, TRIANGLE, DIAMOND, FREEFORM }

    internal fun getShapeGeometryTypeFromNode(geomNode: org.w3c.dom.Node, shape: Any): ShapeGeom {
        try {
            val element = if (geomNode.nodeType == org.w3c.dom.Node.DOCUMENT_NODE) geomNode.firstChild else geomNode
            var c = element?.firstChild
            var spPr: org.w3c.dom.Node? = null
            while (c != null) {
                if (c.nodeType == org.w3c.dom.Node.ELEMENT_NODE && c.localName == "spPr") {
                    spPr = c
                    break
                }
                c = c.nextSibling
            }
            var pc = spPr?.firstChild
            while (pc != null) {
                if (pc.nodeType == org.w3c.dom.Node.ELEMENT_NODE) {
                    if (pc.localName == "custGeom") return ShapeGeom.FREEFORM
                    if (pc.localName == "prstGeom") {
                        val prst = pc.attributes?.getNamedItem("prst")?.nodeValue?.lowercase()
                        if (prst != null) {
                            when {
                                prst.contains("hexagon") -> return ShapeGeom.HEXAGON
                                prst.contains("ellipse") || prst.contains("oval") || prst.contains("circle") -> return ShapeGeom.ELLIPSE
                                prst.contains("roundrect") -> return ShapeGeom.ROUNDED_RECTANGLE
                                prst.contains("triangle") -> return ShapeGeom.TRIANGLE
                                prst.contains("diamond") -> return ShapeGeom.DIAMOND
                            }
                        }
                    }
                }
                pc = pc.nextSibling
            }
        } catch (_: Throwable) {}
        return getShapeGeometryType(shape)
    }

    internal fun getShapeGeometryType(shape: Any): ShapeGeom {
        try {
            if (shape is org.apache.poi.sl.usermodel.SimpleShape<*, *>) {
                val st = try { shape.shapeType } catch (_: Throwable) { null }
                if (st != null) {
                    val stName = st.name.lowercase()
                    when {
                        stName.contains("hexagon") -> return ShapeGeom.HEXAGON
                        stName.contains("ellipse") || stName.contains("oval") || stName.contains("circle") -> return ShapeGeom.ELLIPSE
                        stName.contains("round") && stName.contains("rect") -> return ShapeGeom.ROUNDED_RECTANGLE
                        stName.contains("triangle") -> return ShapeGeom.TRIANGLE
                        stName.contains("diamond") -> return ShapeGeom.DIAMOND
                    }
                }
            }
            val xmlObj = try { shape.javaClass.getMethod("getXmlObject").invoke(shape) } catch (_: Throwable) { null }
            if (xmlObj != null) {
                val spPr = try { xmlObj.javaClass.getMethod("getSpPr").invoke(xmlObj) } catch (_: Throwable) { null }
                if (spPr != null) {
                    val prstGeom = try { spPr.javaClass.getMethod("getPrstGeom").invoke(spPr) } catch (_: Throwable) { null }
                    if (prstGeom != null) {
                        val prst = try { prstGeom.javaClass.getMethod("getPrst").invoke(prstGeom)?.toString()?.lowercase() } catch (_: Throwable) { null }
                        if (prst != null) {
                            when {
                                prst.contains("hexagon") -> return ShapeGeom.HEXAGON
                                prst.contains("ellipse") || prst.contains("oval") || prst.contains("circle") -> return ShapeGeom.ELLIPSE
                                prst.contains("roundrect") -> return ShapeGeom.ROUNDED_RECTANGLE
                                prst.contains("triangle") -> return ShapeGeom.TRIANGLE
                                prst.contains("diamond") -> return ShapeGeom.DIAMOND
                            }
                        }
                    }
                    val custGeom = try { spPr.javaClass.getMethod("getCustGeom").invoke(spPr) } catch (_: Throwable) { null }
                    if (custGeom != null) return ShapeGeom.FREEFORM
                }
            }
        } catch (_: Throwable) {}
        return ShapeGeom.RECTANGLE
    }

    internal fun shapePath(geom: ShapeGeom,px: Float,py: Float,pw: Float,ph: Float): android.graphics.Path {
        return android.graphics.Path().apply {
            when(geom) {
                ShapeGeom.ELLIPSE -> addOval(px,py,px+pw,py+ph,android.graphics.Path.Direction.CW)
                ShapeGeom.ROUNDED_RECTANGLE -> addRoundRect(px,py,px+pw,py+ph,pw*0.15f,ph*0.15f,android.graphics.Path.Direction.CW)
                ShapeGeom.HEXAGON -> {
                    val inset=pw*0.25f
                    moveTo(px+inset,py);lineTo(px+pw-inset,py);lineTo(px+pw,py+ph*0.5f)
                    lineTo(px+pw-inset,py+ph);lineTo(px+inset,py+ph);lineTo(px,py+ph*0.5f);close()
                }
                ShapeGeom.TRIANGLE -> { moveTo(px+pw*0.5f,py);lineTo(px+pw,py+ph);lineTo(px,py+ph);close() }
                ShapeGeom.DIAMOND -> { moveTo(px+pw*0.5f,py);lineTo(px+pw,py+ph*0.5f);lineTo(px+pw*0.5f,py+ph);lineTo(px,py+ph*0.5f);close() }
                ShapeGeom.RECTANGLE -> addRect(px,py,px+pw,py+ph,android.graphics.Path.Direction.CW)
                ShapeGeom.FREEFORM -> throw java.io.IOException("Custom shape geometry could not be resolved")
            }
        }
    }

    internal fun drawShapeGeometry(
        canvas: android.graphics.Canvas, geom: ShapeGeom,
        px: Float, py: Float, pw: Float, ph: Float, paint: Paint,
        stroke: PptxStrokeStyle.Spec?=null,
        gradient: PptxTablePaint.Fill?=null
    ) {
        val path=shapePath(geom,px,py,pw,ph)
        val gradientBounds=RectF(px,py,px+pw,py+ph)
        // Nonlinear shades are evaluated over the visible outline envelope,
        // rather than clamping the outer half of a centered stroke.
        if(stroke!=null && stroke.width>0f && gradient is PptxTablePaint.Fill.PathGradient &&
            stroke.alignment=="ctr") {
            gradientBounds.inset(-stroke.width/2f,-stroke.width/2f)
        }
        PptxTablePaint.withShader(gradientBounds,gradient,contour=path,canvas=canvas) { gradShader ->
            val effectiveShader=gradShader ?: paint.shader
            if(stroke!=null) PptxClosedOutline.draw(canvas,path,stroke,paint.color,effectiveShader)
            else {
                val p=if(effectiveShader!==paint.shader) Paint(paint).apply { shader=effectiveShader } else paint
                canvas.drawPath(path,p)
            }
        }
    }

    internal fun resolveSchemeColorName(schemeName: String, themeColors: Map<String, String>): String? {
        val s = schemeName.lowercase()
        for ((key, hex) in themeColors) {
            if (s.contains(key)) return hex
        }
        return when {
            s.contains("accent1") -> "#1E40AF"
            s.contains("accent2") -> "#EA580C"
            s.contains("accent3") -> "#0D9488"
            s.contains("accent4") -> "#7C3AED"
            s.contains("accent5") -> "#16A34A"
            s.contains("accent6") -> "#E11D48"
            s.contains("tx1") || s.contains("dk1") -> "#0F172A"
            s.contains("tx2") || s.contains("dk2") -> "#334155"
            s.contains("bg1") || s.contains("lt1") -> "#FFFFFF"
            s.contains("bg2") || s.contains("lt2") -> "#F8FAFC"
            s.contains("hlink") -> "#2563EB"
            else -> null
        }
    }

}
