package com.veilframe.app.pdf.operations

import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.pdfparser.PDFStreamParser
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream
import com.tom_roush.pdfbox.util.Matrix
import java.io.IOException
import kotlin.math.abs

/** Generate only bounded, self-contained standard markup appearances.
 * Never replace an existing (even malformed) appearance or execute actions.
 */
internal object PdfAnnotationAppearance {
    private fun key(s: String)=COSName.getPDFName(s)
    private const val MAX_COORD=1_000_000f
    private const val MAX_NUMBERS=16_384
    private val quads=setOf("Highlight","Underline","StrikeOut","Squiggly")
    private val supported=quads+setOf("Ink","Square","Circle","Line","Polygon","PolyLine","FreeText","Text","Stamp")
    private fun reject(message: String): Nothing=throw IOException(message)
    private fun number(value: Any?,description: String): Float {
        val n=(value as? COSNumber)?.floatValue() ?: reject("Invalid annotation "+description)
        if(!n.isFinite() || abs(n)>MAX_COORD) reject("Out-of-range annotation "+description)
        return n
    }
    private fun array(dict: COSDictionary,name: String): COSArray? {
        if(!dict.containsKey(key(name))) return null
        return dict.getDictionaryObject(key(name)) as? COSArray ?: reject("Invalid annotation "+name)
    }
    private fun numbers(a: COSArray,min: Int,max: Int,step: Int=1): List<Float> {
        if(a.size() !in min..max || a.size()%step!=0) reject("Invalid annotation coordinate array length")
        return (0 until a.size()).map { number(a.getObject(it),"array coordinate") }
    }
    private fun color(dict: COSDictionary,name: String): Boolean {
        val a=array(dict,name) ?: return false
        if(a.size() !in setOf(0,1,3,4)) reject("Invalid annotation color component count")
        return numbers(a,0,4).also {
            if(it.any { v -> v !in 0f..1f }) reject("Invalid annotation color component")
        }.isNotEmpty()
    }
    private fun scalar(dict: COSDictionary,name: String,default: Float,min: Float,max: Float): Float {
        if(!dict.containsKey(key(name))) return default
        return number(dict.getDictionaryObject(key(name)),name).also {
            if(it !in min..max) reject("Invalid annotation "+name)
        }
    }
    private fun bounds(rect: PDRectangle?): PDRectangle {
        if(rect==null || listOf(rect.lowerLeftX,rect.lowerLeftY,rect.upperRightX,rect.upperRightY)
                .any { !it.isFinite() || abs(it)>MAX_COORD } || rect.width<=0 || rect.height<=0)
            reject("Invalid annotation rectangle")
        return rect
    }
    private fun validate(annotation: PDAnnotation) {
        val d=annotation.cosObject
        val subtype=annotation.subtype
        if(subtype !in supported) reject("Unsupported annotation without appearance: "+subtype)
        val rect=bounds(annotation.rectangle)
        if(d.containsKey(key("Path")) || d.containsKey(key("Measure")))
            reject("Unsupported annotation curved path or measurement")
        val effect=if(d.containsKey(key("BE"))) d.getDictionaryObject(key("BE")) as? COSDictionary
            ?: reject("Invalid annotation border effect") else null
        if(effect!=null) {
            if(subtype !in setOf("Square","Circle") || effect.getNameAsString(key("S"),"S")!="C")
                reject("Unsupported annotation border effect")
            val intensity=scalar(effect,"I",0f,0f,2f)
            if(intensity<=0f || rect.width>2000f || rect.height>2000f)
                reject("Cloudy annotation exceeds synthesis budget")
        }
        scalar(d,"CA",1f,0f,1f).also { if(it==0f) reject("Zero-opacity annotation synthesis unsupported") }
        val stroke=color(d,"C")
        val fill=color(d,"IC")
        val bs=if(d.containsKey(key("BS"))) d.getDictionaryObject(key("BS")) as? COSDictionary
            ?: reject("Invalid annotation border style") else null
        val border=array(d,"Border")
        if(border!=null) {
            if(border.size() !in 3..4) reject("Invalid annotation border")
            for(i in 0..2) if(number(border.getObject(i),"border") !in 0f..1000f) reject("Invalid annotation border width")
            if(border.size()==4) {
                val dash=border.getObject(3) as? COSArray ?: reject("Invalid annotation dash")
                if(numbers(dash,1,64).any { it<=0 || it>1000 }) reject("Invalid annotation dash")
            }
        }
        val width=if(bs!=null) scalar(bs,"W",1f,0f,1000f) else if(border!=null) number(border.getObject(2),"border width") else 1f
        if(effect!=null && (width<0.1f || width>32f || !stroke || border?.size()==4 ||
                bs?.getNameAsString(key("S"),"S")=="D"))
            reject("Unsupported cloudy annotation stroke")
        if(bs!=null) {
            if(bs.getNameAsString(key("S"),"S") !in setOf("S","D")) reject("Unsupported annotation border style")
            array(bs,"D")?.let { if(numbers(it,1,64).any { n -> n<=0 || n>1000 }) reject("Invalid annotation dash") }
        }
        if(subtype=="FreeText") {
            val intent=d.getNameAsString(key("IT"))
            val rotation=scalar(d,"Rotate",0f,0f,270f)
            if(rotation !in setOf(0f,90f,180f,270f) ||
                d.containsKey(key("DR")) ||
                d.containsKey(key("DS")) && !d.containsKey(key("RC")) ||
                intent !in setOf(null,"FreeText","FreeTextCallout"))
                reject("Unsupported rich or rotated FreeText annotation")
            val dashed=bs?.getNameAsString(key("S"),"S")=="D" || (bs==null && border?.size()==4)
            if(dashed && width<=0f)
                reject("Unsupported zero-width dashed FreeText border")
            if(bs!=null && border?.size()==4)
                reject("Ambiguous FreeText border dash definitions")
            val rd=array(d,"RD")?.let { numbers(it,4,4) }
            if(rd!=null && (rd.any { it<0 } || rd[0]+rd[2]+4*width>=rect.width || rd[1]+rd[3]+4*width>=rect.height))
                reject("Invalid FreeText rectangle differences")
            if(intent=="FreeTextCallout") {
                val points=numbers(array(d,"CL") ?: reject("Missing FreeText callout"),4,6,2)
                if(rd==null || width<=0 || points.chunked(2).zipWithNext().any { (a,b)->a==b } ||
                    d.getNameAsString(key("LE"),"None") !in PdfCalloutEnding.supported)
                    reject("Unsupported FreeText callout geometry")
            } else if(d.containsKey(key("CL")) || d.containsKey(key("LE"))) reject("Unexpected FreeText callout")
            if(width*4>=rect.width || width*4>=rect.height) reject("FreeText border exceeds rectangle")
        } else if(subtype=="Stamp") {
            PdfStandardStampAppearance.validate(annotation)
        } else if(subtype=="Text") {
            if(!d.containsKey(key("F")) || d.getBoolean(key("Open"),false))
                reject("Open or view-dependent note icon cannot be flattened")
            if(d.getNameAsString(key("Name"),"Note") !in setOf("Note","Comment","Key","Help","NewParagraph",
                    "Paragraph","Insert","Circle","Cross","Star","Check","RightArrow","RightPointer","UpArrow","UpLeftArrow","CrossHairs"))
                reject("Unsupported note icon")
        } else if(subtype in quads) {
            if(!stroke) reject("Missing text markup color")
            val points=numbers(array(d,"QuadPoints") ?: reject("Missing annotation QuadPoints"),8,MAX_NUMBERS,8)
            for(q in points.chunked(8)) {
                // PDFBox expects the Acrobat Z-order: top-left/top-right,
                // bottom-left/bottom-right. Reject non-parallel or collapsed edges.
                val dx=q[2]-q[0]; val dy=q[3]-q[1]
                val ex=q[6]-q[4]; val ey=q[7]-q[5]
                val cross=dx*(q[5]-q[1])-dy*(q[4]-q[0])
                if(abs(cross)<0.001f || abs(dx-ex)>0.1f || abs(dy-ey)>0.1f)
                    reject("Unsupported or degenerate annotation quadrilateral")
            }
        } else if(subtype=="Square" || subtype=="Circle") {
            if(!fill && (!stroke || width<=0)) reject("Annotation has no visible paint")
            val rd=array(d,"RD")?.let { numbers(it,4,4) }
            if(rd!=null && (rd.any { it<0 } || rd[0]+rd[2]>=rect.width || rd[1]+rd[3]>=rect.height))
                reject("Invalid annotation rectangle differences")
            if(stroke && (width>=rect.width || width>=rect.height)) reject("Annotation border exceeds rectangle")
            if(subtype=="Square" && border!=null) {
                val rx=number(border.getObject(0),"horizontal corner radius")
                val ry=number(border.getObject(1),"vertical corner radius")
                if(rx>0f || ry>0f) {
                    // Only the unambiguous legacy rounded rectangle contract is admitted.
                    val inset=if(stroke) width/2f else 0f
                    if(rx<=0f || ry<=0f || bs!=null || effect!=null || rd!=null ||
                        rx>(rect.width-2*inset)/2f || ry>(rect.height-2*inset)/2f ||
                        border.size()==4 && (!stroke || width<=0f))
                        reject("Unsupported rounded square border geometry")
                }
            }
        } else {
            if(!stroke || width<=0) reject("Missing annotation stroke")
            when(subtype) {
                "Ink" -> {
                    val paths=array(d,"InkList") ?: reject("Missing InkList")
                    if(paths.size() !in 1..512) reject("Invalid annotation ink path count")
                    var count=0
                    for(i in 0 until paths.size()) {
                        val points=numbers(paths.getObject(i) as? COSArray ?: reject("Invalid ink path"),4,MAX_NUMBERS,2)
                        count+=points.size
                        if(count>MAX_NUMBERS || points.chunked(2).distinct().size<2) reject("Invalid annotation ink geometry")
                    }
                }
                "Line" -> {
                    val points=numbers(array(d,"L") ?: reject("Missing line endpoints"),4,4)
                    if(points.take(2)==points.drop(2)) reject("Degenerate annotation line")
                    val leader=scalar(d,"LL",0f,-1000f,1000f)
                    val extension=scalar(d,"LLE",0f,0f,1000f)
                    val offset=scalar(d,"LLO",0f,0f,1000f)
                    if(leader==0f && (extension!=0f || offset!=0f))
                        reject("Leader extension or offset requires a nonzero leader")
                    val length=kotlin.math.hypot(points[2]-points[0],points[3]-points[1])
                    if(length<maxOf(0.01f,width*20) && (leader!=0f || d.getBoolean(key("Cap"),false)))
                        reject("Line too short for caption or leader geometry")
                    if(d.getBoolean(key("Cap"),false)) {
                        val rich=d.containsKey(key("RC"))
                        val text=annotation.contents ?: reject("Missing line caption")
                        if(text.isBlank() || text.length>1024 || text.any { it.isISOControl() && (!rich || it!='\n' && it!='\r') })
                            reject("Unsupported line caption text")
                        val font=com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA
                        val captionWidth=if(rich) 0f else try { font.encode(text);font.getStringWidth(text)*9f/1000f }
                            catch(e: IllegalArgumentException) { throw IOException("Unsupported line caption glyph",e) }
                        val position=d.getNameAsString(key("CP"),"Inline")
                        val co=array(d,"CO")?.let { numbers(it,2,2) } ?: listOf(0f,0f)
                         if(position !in setOf("Inline","Top") || co.any { abs(it)>1000f } ||
                            !rich && position=="Inline" && co[0]!=0f ||
                            captionWidth+2*abs(co[0])+maxOf(2f,width*20)>=length)
                            reject("Unsupported or overflowing line caption placement")
                    }
                }
                else -> {
                    val points=numbers(array(d,"Vertices") ?: reject("Missing annotation vertices"),if(subtype=="Polygon") 6 else 4,MAX_NUMBERS,2)
                    if(points.chunked(2).distinct().size<(if(subtype=="Polygon") 3 else 2)) reject("Degenerate annotation vertices")
                }
            }
            val endings=array(d,"LE")
            if(endings!=null && (endings.size()!=2 || (0..1).any {
                    (endings.getObject(it) as? COSName)?.name !in setOf("None","Square","Circle","Diamond","OpenArrow","ClosedArrow","Butt","ROpenArrow","RClosedArrow","Slash")
                })) reject("Unsupported annotation line ending")
        }
    }
    fun resolve(document: PDDocument,annotation: PDAnnotation): PDAppearanceStream {
        annotation.normalAppearanceStream?.let { return it }
        val d=annotation.cosObject
        if(d.containsKey(key("AP"))) reject("Invalid existing annotation appearance; cannot regenerate")
        validate(annotation)
        // The pinned PDFBox handlers generate native vector appearances and
        // may expand /Rect to enclose ink. They log some I/O errors internally.
        when(annotation.subtype) {
            "FreeText" -> PdfPlainFreeTextAppearance.generate(document,annotation)
            "Highlight" -> generateHighlight(document,annotation)
            "Stamp" -> PdfStandardStampAppearance.generate(document,annotation)
            "Square" -> {
                val border=array(d,"Border")
                if(border!=null && number(border.getObject(0),"horizontal corner radius")>0f)
                    generateRoundedSquare(document,annotation,border)
                else annotation.constructAppearances(document)
            }
            "Line" -> {
                if(d.getBoolean(key("Cap"),false) && d.containsKey(key("RC"))) {
                    generateRichLineCaption(document,annotation)
                } else {
                // The upstream handler accounts for arrows and leaders but
                // does not pad for displaced caption text. Expand the source
                // rectangle conservatively before generating its appearance.
                if(d.getBoolean(key("Cap"),false)) {
                    val points=numbers(array(d,"L") ?: reject("Missing line"),4,4)
                    val co=array(d,"CO")?.let { numbers(it,2,2) } ?: listOf(0f,0f)
                    val pad=abs(scalar(d,"LL",0f,-1000f,1000f))+scalar(d,"LLO",0f,0f,1000f)+
                        scalar(d,"LLE",0f,0f,1000f)+abs(co[0])+abs(co[1])+20f
                    val old=bounds(annotation.rectangle)
                    val left=minOf(old.lowerLeftX, minOf(points[0],points[2])-pad)
                    val bottom=minOf(old.lowerLeftY,minOf(points[1],points[3])-pad)
                    val right=maxOf(old.upperRightX,maxOf(points[0],points[2])+pad)
                    val top=maxOf(old.upperRightY,maxOf(points[1],points[3])+pad)
                    annotation.rectangle=bounds(PDRectangle(left,bottom,right-left,top-bottom))
                }
                annotation.constructAppearances(document)
                }
            }
            else -> annotation.constructAppearances(document)
        }
        if(annotation.isNoZoom || annotation.isNoRotate) reject("Generated appearance has view-dependent geometry")
        val appearance=annotation.normalAppearanceStream ?: reject("Annotation appearance generation failed")
        bounds(annotation.rectangle)
        bounds(appearance.bBox)
        verifyGeneratedInk(appearance)
        if(annotation.subtype=="Line" && d.getBoolean(key("Cap"),false)) {
            val parser=PDFStreamParser(appearance)
            parser.parse()
            if(parser.tokens.none { it is Operator && (it.name=="Tj" ||
                    d.containsKey(key("RC")) && it.name=="TJ") } &&
                !(d.containsKey(key("RC")) && PdfWidgetAppearance.hasShapedAnnotationImage(appearance)))
                reject("Line caption missing from generated appearance")
        }
        return appearance
    }

    /** Overlay the admitted rich-text layout above a captionless native line.
     * The underlying vector line and endings keep their existing PDFBox appearance. */
    private fun generateRichLineCaption(document: PDDocument,annotation: PDAnnotation) {
        val d=annotation.cosObject
        val points=numbers(array(d,"L") ?: reject("Missing line"),4,4)
        val co=array(d,"CO")?.let { numbers(it,2,2) } ?: listOf(0f,0f)
        val dx=points[2]-points[0];val dy=points[3]-points[1]
        val length=kotlin.math.hypot(dx,dy)
        val ux=dx/length;val uy=dy/length
        val nx=-uy;val ny=ux
        val bs=d.getDictionaryObject(key("BS")) as? COSDictionary
        val border=array(d,"Border")
        val width=if(bs!=null) scalar(bs,"W",1f,0f,1000f) else
            border?.let { number(it.getObject(2),"border width") } ?: 1f
        val usable=length-2f*abs(co[0])-maxOf(4f,width*20f)
        if(usable<=4f) reject("Rich line caption has no available width")
        val text=annotation.contents ?: reject("Missing line caption")
        val rich=PdfPlainFreeTextAppearance.parseRichContent(d.getDictionaryObject(key("RC")))
        val da=PdfPlainFreeTextAppearance.parseDefaultAppearance(document,d.getString(key("DA")) ?: "/Helv 9 Tf 0 g")
        val style=PdfRichFreeText.Style(da.font,da.size,da.color,1)
        val inline=d.getNameAsString(key("CP"),"Inline")=="Inline"
        val initialPlan=PdfPlainFreeTextAppearance.prepareTextLayout(document,text,rich,d.getString(key("DS")),
            style,usable,144f)
        val textWidth=if(inline) {
            if(initialPlan.measured.size+initialPlan.shaped.size!=1 || initialPlan.logicalLines.size!=1)
                reject("Inline rich caption must fit one line")
            val measured=initialPlan.measured.singleOrNull()?.widths?.sum()
                ?: initialPlan.shaped.single().width
            if(!measured.isFinite() || measured<=0f || measured+1f>usable)
                reject("Inline rich caption exceeds available width")
            measured+1f
        } else usable
        val plan=if(inline) PdfPlainFreeTextAppearance.prepareTextLayout(document,text,rich,d.getString(key("DS")),
            style,textWidth,144f) else initialPlan
        if(inline && plan.measured.size+plan.shaped.size!=1)
            reject("Inline rich caption reflow exceeds one line")
        if(plan.totalHeight<=0f || plan.logicalLines.none { line -> line.runs.any { it.text.isNotBlank() } })
            reject("Empty rich line caption")
        val sourceRect=bounds(annotation.rectangle)
        // The pinned handler mutates its rectangle in place. Snapshot the
        // numeric bounds, not the mutable wrapper, for failure rollback.
        val old=PDRectangle(sourceRect.lowerLeftX,sourceRect.lowerLeftY,sourceRect.width,sourceRect.height)
        val originalCap=d.getDictionaryObject(key("Cap"))
        var success=false
        try {
            d.setBoolean(key("Cap"),false)
            annotation.constructAppearances(document)
            val base=annotation.normalAppearanceStream ?: reject("Missing underlying line appearance")
            val baseRect=bounds(annotation.rectangle)
            val basePlacement=placement(baseRect,base)
            // PDFBox 2.0.27.0 places the shaft at signed LLO + LL,
            // not at the original endpoint axis when leaders are present.
            val leader=scalar(d,"LL",0f,-1000f,1000f)
            val leaderOffset=scalar(d,"LLO",0f,0f,1000f)*(if(leader<0f) -1f else 1f)
            val shaftOffset=leader+leaderOffset
            val normalOffset=shaftOffset+co[1]+if(inline) -plan.totalHeight/2f else maxOf(2f,width)
            val cx=(points[0]+points[2])/2f+ux*co[0]+nx*normalOffset
            val cy=(points[1]+points[3])/2f+uy*co[0]+ny*normalOffset
            val x=cx-ux*textWidth/2f;val y=cy-uy*textWidth/2f
            val corners=listOf(0f,textWidth).flatMap { u -> listOf(0f,plan.totalHeight).map { v ->
                (x+ux*u+nx*v) to (y+uy*u+ny*v)
            } }
            val left=minOf(baseRect.lowerLeftX,corners.minOf { it.first }-1f)
            val bottom=minOf(baseRect.lowerLeftY,corners.minOf { it.second }-1f)
            val right=maxOf(baseRect.upperRightX,corners.maxOf { it.first }+1f)
            val top=maxOf(baseRect.upperRightY,corners.maxOf { it.second }+1f)
            val rect=bounds(PDRectangle(left,bottom,right-left,top-bottom))
            val appearance=PDAppearanceStream(document).apply {
                resources=com.tom_roush.pdfbox.pdmodel.PDResources()
                bBox=PDRectangle(rect.width,rect.height)
            }
            com.tom_roush.pdfbox.pdmodel.PDAppearanceContentStream(appearance,true).use { cs ->
                cs.saveGraphicsState()
                if(inline) {
                    // Clip the existing line to two disjoint half strips.
                    // No white erasure: page artwork remains visible in the gap.
                    val projections=listOf(baseRect.lowerLeftX,baseRect.upperRightX).flatMap { px ->
                        listOf(baseRect.lowerLeftY,baseRect.upperRightY).map { py ->
                            val vx=px-points[0];val vy=py-points[1]
                            (ux*vx+uy*vy) to (nx*vx+ny*vy)
                        }
                    }
                    val uMin=projections.minOf { it.first }-2f
                    val uMax=projections.maxOf { it.first }+2f
                    val vMin=projections.minOf { it.second }-2f
                    val vMax=projections.maxOf { it.second }+2f
                    val halfGap=textWidth/2f+maxOf(1f,width)
                    val gapCenter=length/2f+co[0]
                    val gapStart=gapCenter-halfGap;val gapEnd=gapCenter+halfGap
                    if(gapStart<=0f || gapEnd>=length) reject("Inline caption obscures line endings")
                    fun strip(from: Float,to: Float) {
                        fun px(u: Float,v: Float)=points[0]+ux*u+nx*v-left
                        fun py(u: Float,v: Float)=points[1]+uy*u+ny*v-bottom
                        cs.moveTo(px(from,vMin),py(from,vMin))
                        cs.lineTo(px(to,vMin),py(to,vMin))
                        cs.lineTo(px(to,vMax),py(to,vMax))
                        cs.lineTo(px(from,vMax),py(from,vMax))
                        cs.closePath()
                    }
                    strip(uMin,gapStart);strip(gapEnd,uMax)
                    cs.clip()
                }
                cs.transform(Matrix(1f,0f,0f,1f,-left,-bottom))
                cs.transform(basePlacement)
                cs.drawForm(base)
                cs.restoreGraphicsState()
                cs.saveGraphicsState()
                cs.transform(Matrix(ux,uy,nx,ny,x-left,y-bottom))
                val opacity=scalar(d,"CA",1f,0f,1f)
                cs.setGraphicsStateParameters(com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState().apply {
                    setAlphaSourceFlag(false)
                    setStrokingAlphaConstant(opacity)
                    setNonStrokingAlphaConstant(opacity)
                })
                if(co[1]!=0f) {
                    // Draw the connector only outside the caption ink box.
                    // The shaft midpoint is invariant under horizontal caption offset.
                    val shaftY=shaftOffset-normalOffset
                    val endY=if(inline) {
                        if(shaftY<0f) 0f else if(shaftY>plan.totalHeight) plan.totalHeight else shaftY
                    } else -maxOf(2f,width)
                    if(kotlin.math.abs(shaftY-endY)>0.001f) {
                        cs.setStrokingColor(annotation.color ?: reject("Missing rich caption line color"))
                        cs.setLineWidth(width)
                        cs.moveTo(textWidth/2f-co[0],shaftY)
                        cs.lineTo(textWidth/2f-co[0],endY)
                        cs.stroke()
                    }
                }
                PdfPlainFreeTextAppearance.paintTextLayout(document,cs,plan,0f,textWidth,0f,plan.totalHeight)
                cs.restoreGraphicsState()
            }
            verifyGeneratedInk(appearance)
            annotation.rectangle=rect
            annotation.appearance=com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary().apply {
                setNormalAppearance(appearance)
            }
            success=true
        } finally {
            d.setItem(key("Cap"),originalCap)
            if(!success) {
                annotation.rectangle=old
                d.removeItem(key("AP"))
            }
        }
    }

    /** Explicit native vector appearance for the validated legacy rounded square.
     * Radii describe the path inside the stroke inset; no cloudy or /RD mixing. */
    private fun generateRoundedSquare(document: PDDocument,annotation: PDAnnotation,border: COSArray) {
        val d=annotation.cosObject
        val rect=bounds(annotation.rectangle)
        val width=number(border.getObject(2),"border width")
        val stroke=color(d,"C") && width>0f
        val fill=color(d,"IC")
        val inset=if(stroke) width/2f else 0f
        val x=inset;val y=inset;val r=rect.width-inset;val t=rect.height-inset
        val rx=number(border.getObject(0),"horizontal corner radius")
        val ry=number(border.getObject(1),"vertical corner radius")
        val k=0.55228475f
        val appearance=PDAppearanceStream(document).apply {
            resources=com.tom_roush.pdfbox.pdmodel.PDResources()
            bBox=PDRectangle(rect.width,rect.height)
        }
        com.tom_roush.pdfbox.pdmodel.PDAppearanceContentStream(appearance,true).use { cs ->
            val opacity=scalar(d,"CA",1f,0f,1f)
            cs.setGraphicsStateParameters(com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState().apply {
                setAlphaSourceFlag(false)
                setStrokingAlphaConstant(opacity)
                setNonStrokingAlphaConstant(opacity)
            })
            if(stroke) {
                cs.setStrokingColor(annotation.color ?: reject("Missing rounded square stroke"))
                cs.setLineWidth(width)
                if(border.size()==4) {
                    val dash=border.getObject(3) as? COSArray ?: reject("Invalid rounded square dash")
                    cs.setLineDashPattern(numbers(dash,1,64).toFloatArray(),0f)
                }
            }
            if(fill) {
                val values=numbers(array(d,"IC") ?: reject("Missing rounded square fill"),1,4)
                when(values.size) {
                    1 -> cs.setNonStrokingColor(values[0])
                    3 -> cs.setNonStrokingColor(values[0],values[1],values[2])
                    4 -> cs.setNonStrokingColor(values[0],values[1],values[2],values[3])
                    else -> reject("Invalid rounded square fill")
                }
            }
            cs.moveTo(x+rx,y)
            cs.lineTo(r-rx,y)
            cs.curveTo(r-rx+k*rx,y,r,y+ry-k*ry,r,y+ry)
            cs.lineTo(r,t-ry)
            cs.curveTo(r,t-ry+k*ry,r-rx+k*rx,t,r-rx,t)
            cs.lineTo(x+rx,t)
            cs.curveTo(x+rx-k*rx,t,x,t-ry+k*ry,x,t-ry)
            cs.lineTo(x,y+ry)
            cs.curveTo(x,y+ry-k*ry,x+rx-k*rx,y,x+rx,y)
            cs.closePath()
            when {
                stroke && fill -> cs.fillAndStroke()
                fill -> cs.fill()
                stroke -> cs.stroke()
                else -> reject("Rounded square contains no visible paint")
            }
        }
        annotation.appearance=com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary().apply {
            setNormalAppearance(appearance)
        }
    }

    /** Paint the union of the validated quads once, with a single alpha and
     * Multiply blend. PDFBox-Android 2.0.27.0 cannot paint the nested
     * transparency group generated by its default Highlight handler.
     * Existing author-supplied appearances are never rewritten. */
    private fun generateHighlight(document: PDDocument,annotation: PDAnnotation) {
        data class Pt(val x: Float,val y: Float) {
            operator fun plus(p: Pt)=Pt(x+p.x,y+p.y)
            operator fun minus(p: Pt)=Pt(x-p.x,y-p.y)
            operator fun times(s: Float)=Pt(x*s,y*s)
        }
        data class Quad(val a: Pt,val b: Pt,val c: Pt,val d: Pt,
            val left1: Pt,val left2: Pt,val right1: Pt,val right2: Pt)
        val values=numbers(array(annotation.cosObject,"QuadPoints") ?: reject("Missing QuadPoints"),8,MAX_NUMBERS,8)
        val shapes=values.chunked(8).map { q ->
            var a=Pt(q[0],q[1]);var b=Pt(q[2],q[3])
            var d=Pt(q[4],q[5]);var c=Pt(q[6],q[7])
            val edge=b-a
            val cross=edge.x*(d.y-a.y)-edge.y*(d.x-a.x)
            // Every subpath needs the same winding for nonzero union filling.
            if(cross>0) { val oldA=a;val oldB=b;a=d;b=c;d=oldA;c=oldB }
            val direction=b-a
            val length=kotlin.math.hypot(direction.x,direction.y)
            if(length<=0f) reject("Degenerate highlight edge")
            val side=d-a
            val height=abs(direction.x*side.y-direction.y*side.x)/length
            val cap=direction*(height/(4f*length))
            Quad(a,b,c,d,d-cap+(a-d)*0.25f,a-cap+(d-a)*0.25f,
                b+cap+(c-b)*0.25f,c+cap+(b-c)*0.25f)
        }
        val original=bounds(annotation.rectangle)
        val points=shapes.flatMap { listOf(it.a,it.b,it.c,it.d,it.left1,it.left2,it.right1,it.right2) }
        val x=minOf(original.lowerLeftX,points.minOf { it.x })
        val y=minOf(original.lowerLeftY,points.minOf { it.y })
        val right=maxOf(original.upperRightX,points.maxOf { it.x })
        val top=maxOf(original.upperRightY,points.maxOf { it.y })
        val rect=bounds(PDRectangle(x,y,right-x,top-y))
        val appearance=PDAppearanceStream(document).apply {
            resources=com.tom_roush.pdfbox.pdmodel.PDResources()
            bBox=PDRectangle(rect.width,rect.height)
        }
        com.tom_roush.pdfbox.pdmodel.PDAppearanceContentStream(appearance,true).use { cs ->
            val opacity=scalar(annotation.cosObject,"CA",1f,0f,1f)
            cs.setGraphicsStateParameters(com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState().apply {
                setAlphaSourceFlag(false)
                setStrokingAlphaConstant(opacity)
                setNonStrokingAlphaConstant(opacity)
                setBlendMode(com.tom_roush.pdfbox.pdmodel.graphics.blend.BlendMode.MULTIPLY)
            })
            cs.setNonStrokingColor(annotation.color ?: reject("Missing highlight color"))
            for(q in shapes) {
                cs.moveTo(q.d.x-x,q.d.y-y)
                cs.curveTo(q.left1.x-x,q.left1.y-y,q.left2.x-x,q.left2.y-y,q.a.x-x,q.a.y-y)
                cs.lineTo(q.b.x-x,q.b.y-y)
                cs.curveTo(q.right1.x-x,q.right1.y-y,q.right2.x-x,q.right2.y-y,q.c.x-x,q.c.y-y)
                cs.closePath()
            }
            cs.fill()
        }
        annotation.rectangle=rect
        annotation.appearance=com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary().apply {
            setNormalAppearance(appearance)
        }
    }

    /** A Do alone is not evidence of visible ink: PDFBox highlights use
     * nested transparency forms, and their handlers can log I/O failures.
     * Only inspect the fresh, internally generated resource graph. */
    private fun verifyGeneratedInk(appearance: PDAppearanceStream) {
        val visited=java.util.Collections.newSetFromMap(
            java.util.IdentityHashMap<com.tom_roush.pdfbox.cos.COSStream,Boolean>())
        var totalTokens=0
        fun verify(form: com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject,depth: Int): Boolean {
            if(depth>8 || visited.size>=32 || !visited.add(form.cosObject))
                reject("Invalid generated annotation form graph")
            val parser=PDFStreamParser(form)
            parser.parse()
            val tokens=parser.tokens
            totalTokens+=tokens.size
            if(totalTokens>200_000) reject("Generated annotation appearance exceeds token budget")
            var paints=false
            for((index,token) in tokens.withIndex()) {
                if(token !is Operator) continue
                when(token.name) {
                    "S","s","f","F","f*","B","B*","b","b*" -> paints=true
                    "Tj" -> if((tokens.getOrNull(index-1) as? com.tom_roush.pdfbox.cos.COSString)?.bytes?.isNotEmpty()==true) paints=true
                    "TJ" -> {
                        val positioned=tokens.getOrNull(index-1) as? COSArray ?: reject("Invalid positioned annotation text")
                        if((0 until positioned.size()).any {
                            (positioned.getObject(it) as? com.tom_roush.pdfbox.cos.COSString)?.bytes?.isNotEmpty()==true
                        }) paints=true
                    }
                    "Do" -> {
                        val name=tokens.getOrNull(index-1) as? COSName ?: reject("Invalid generated form operand")
                        when(val child=form.resources?.getXObject(name)) {
                            is com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject ->
                                if(!verify(child,depth+1)) reject("Empty generated annotation subform")
                            is com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject -> {
                                if(!child.cosObject.getBoolean(key("VFShapedAnnotation"),false) ||
                                    child.width !in 1..8192 || child.height !in 1..8192 ||
                                    child.width.toLong()*child.height>2_000_000L)
                                    reject("Invalid generated shaped annotation image")
                            }
                            else -> reject("Missing generated annotation subform")
                        }
                        paints=true
                    }
                }
            }
            return paints
        }
        if(!verify(appearance,0)) reject("Generated annotation appearance contains no painting operation")
    }

    /** Compute placement before writing any page operators. */
    fun placement(rect: PDRectangle?,appearance: PDAppearanceStream): Matrix {
        val r=bounds(rect); val box=bounds(appearance.bBox)
        // A rank-one matrix can have a positive axis-aligned bounding box
        // (e.g. x'=x+y, y'=x+y) while collapsing all actual ink to a line.
        // Validate the saved six operands instead of accepting PDFBox's
        // fallback for a malformed /Matrix.
        val raw=array(appearance.cosObject,"Matrix")
        if(raw!=null) {
            val v=numbers(raw,6,6).map { it.toDouble() }
            val det=v[0]*v[3]-v[1]*v[2]
            if(!det.isFinite() || det==0.0) reject("Singular annotation appearance matrix")
        }
        val m=appearance.matrix
        val points=listOf(m.transformPoint(box.lowerLeftX,box.lowerLeftY),
            m.transformPoint(box.lowerLeftX,box.upperRightY),m.transformPoint(box.upperRightX,box.lowerLeftY),
            m.transformPoint(box.upperRightX,box.upperRightY))
        if(points.any { !it.x.isFinite() || !it.y.isFinite() }) reject("Invalid annotation appearance matrix")
        val minX=points.minOf { it.x }; val minY=points.minOf { it.y }
        val w=points.maxOf { it.x }-minX; val h=points.maxOf { it.y }-minY
        if(w<=0 || h<=0 || !w.isFinite() || !h.isFinite()) reject("Invalid annotation appearance transform")
        val sx=r.width/w; val sy=r.height/h
        val tx=r.lowerLeftX-minX*sx; val ty=r.lowerLeftY-minY*sy
        if(listOf(sx,sy,tx,ty).any { !it.isFinite() } || sx<=0 || sy<=0) reject("Invalid annotation placement")
        return Matrix(sx,0f,0f,sy,tx,ty)
    }
}
