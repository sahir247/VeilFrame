package com.veilframe.app.pdf.operations

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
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
import androidx.core.graphics.createBitmap
import androidx.core.graphics.toColorInt


internal object PptxToPdfRenderer {
    internal suspend fun renderPptxToBitmaps(pptxFile: File, targetWidth: Int = 1920): List<Bitmap> =
        renderPptxSlides(pptxFile, targetWidth, null)

    // The conversion path consumes each owned bitmap synchronously and never retains a slide-sized batch.
    private suspend fun renderPptxSlides(
        pptxFile: File,
        targetWidth: Int,
        consume: ((Bitmap) -> Unit)?
    ): List<Bitmap> = withContext(Dispatchers.IO) {
        var pptxStream: FileInputStream? = null
        var ppt: XMLSlideShow? = null
        val bitmaps = mutableListOf<Bitmap>()
        var pending: Bitmap? = null

        try {
            require(targetWidth in 1..4096) { "Invalid slide raster width" }
            pptxStream = FileInputStream(pptxFile)
            ppt = XMLSlideShow(pptxStream)

            val slideDimEmu = PptxShapeGeometryHelper.getSlideDimensionsEmu(ppt)
            val slideWidthEmu = slideDimEmu.first
            val slideHeightEmu = slideDimEmu.second

            // Calculate target height maintaining exact aspect ratio
            val targetHeightLong = if (slideWidthEmu > 0 && slideHeightEmu > 0)
                targetWidth.toDouble() * slideHeightEmu / slideWidthEmu else targetWidth * 9.0 / 16
            require(targetHeightLong.isFinite() && targetHeightLong in 1.0..8192.0) { "Slide dimensions exceed raster limits" }
            val targetHeight = targetHeightLong.toInt()
            val pixels = targetWidth.toLong() * targetHeight
            require(pixels <= 16_777_216L) { "Slide raster exceeds pixel budget" }
            require(ppt.slides.isNotEmpty()) { "Presentation contains no slides" }
            if (consume == null) {
                require(ppt.slides.size.toLong() * pixels <= 32_000_000L) {
                    "Slide batch exceeds bitmap memory budget; export PDF instead"
                }
            }
            val slideWidthPt = if (slideWidthEmu > 0) (slideWidthEmu / 12700f) else 720f
            val fontScale = targetWidth.toFloat() / slideWidthPt

            fun resolveColor(schemeOrHex: String?, fallback: Int,themeColors: Map<String,String>): Int {
                if (schemeOrHex == null) return fallback
                if (schemeOrHex.startsWith("#")) {
                    return try { schemeOrHex.toColorInt() } catch (_: Throwable) { fallback }
                }
                val mapped = themeColors[schemeOrHex]
                if (mapped != null) {
                    return try { mapped.toColorInt() } catch (_: Throwable) { fallback }
                }
                return when (schemeOrHex.lowercase()) {
                    "tx1", "dk1" -> android.graphics.Color.rgb(15, 23, 42)
                    "tx2", "dk2" -> android.graphics.Color.rgb(30, 41, 59)
                    "bg1", "lt1" -> android.graphics.Color.WHITE
                    "bg2", "lt2" -> android.graphics.Color.rgb(248, 250, 252)
                    "accent1" -> android.graphics.Color.rgb(37, 99, 235)
                    else -> fallback
                }
            }

            val presDefaultTextStyle = PptxInheritedStyle.safeDefaultTextStyleNode(ppt)
            val work = currentCoroutineContext()
            for (slide in ppt.slides) {
                work.ensureActive()
                val themeColors = PptxShapeGeometryHelper.extractThemeColorScheme(slide)
                val showMaster = try {
                    (slide.javaClass.getMethod("getDisplayMasterShapes").invoke(slide) as? Boolean) ?: true
                } catch (_: Throwable) { true }
                val tableColors by lazy {
                    val layout = slide.slideLayout
                    PptxTableStyle.themeColors(
                        slide.theme?.xmlObject?.domNode, slide.xmlObject.domNode,
                        layout?.xmlObject?.domNode, layout?.slideMaster?.xmlObject?.domNode
                    )
                }
                val themeLookup: (String) -> Int? = { key ->
                    tableColors[key] ?: PptxShapeGeometryHelper.resolveSchemeColorName(key, themeColors)?.let {
                        runCatching { it.toColorInt() }.getOrNull()
                    }
                }
                val bitmap = createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
                pending = bitmap
                val canvas = android.graphics.Canvas(bitmap) // isRecycled checked above
                canvas.drawColor(android.graphics.Color.WHITE)

                // 1. Slide Background (direct solid/gradient/image, bgRef, or layout/master cascade)
                PptxInheritedStyle.drawSlideBackground(
                    canvas, slide, themeLookup, targetWidth.toFloat(), targetHeight.toFloat(), showMaster
                ) { work.ensureActive() }

                // 2. Flatten all shapes (including nested group children and Slide Master / Layout background shapes)
                data class SlideLeaf(val shape: XSLFShape,val ancestor: PptxShapeTransform.Affine,
                    val grouped: Boolean,val diagramPart: org.apache.poi.openxml4j.opc.PackagePart?)
                val allSlideShapes = mutableListOf<SlideLeaf>()
                var shapeCount = 0
                fun collectBitmapShapes(shapes: List<org.apache.poi.xslf.usermodel.XSLFShape>,
                    isMasterOrLayout: Boolean = false,depth: Int = 0,
                    ancestor: PptxShapeTransform.Affine=PptxShapeTransform.Affine(),
                    diagramPart: org.apache.poi.openxml4j.opc.PackagePart?=null) {
                    require(depth<=64) { "Slide group nesting exceeds rendering budget" }
                    for (s in shapes) {
                        work.ensureActive()
                        require(++shapeCount<=10000) { "Slide shape count exceeds rendering budget" }
                        if (isMasterOrLayout && s is XSLFSimpleShape && s.isPlaceholder) {
                            // Skip master/layout text placeholders so placeholder prompt text doesn't render
                            continue
                        }
                        if (s is XSLFGroupShape) {
                            val children=s.shapes
                            if(children.isNotEmpty()) collectBitmapShapes(children,isMasterOrLayout,depth+1,
                                ancestor*PptxShapeTransform.group(s.xmlObject.domNode),diagramPart)
                        } else if(PptxSmartArtCache.isDiagram(s.xmlObject.domNode)) {
                            val frame=PptxShapeTransform.shape(s.xmlObject.domNode)
                                ?: throw java.io.IOException("Missing SmartArt frame transform")
                            val cached=PptxSmartArtCache.load(s.xmlObject.domNode,s.sheet,frame,themeLookup)
                            collectBitmapShapes(cached.group.shapes,false,depth+1,ancestor*cached.mapping,cached.cachePart)
                        } else {
                            allSlideShapes.add(SlideLeaf(s,ancestor,depth>0,diagramPart))
                        }
                    }
                }
                if (showMaster) {
                    val masterShapes = slide.slideLayout?.slideMaster?.shapes ?: emptyList()
                    collectBitmapShapes(masterShapes,isMasterOrLayout = true)
                    val layoutShapes = slide.slideLayout?.shapes ?: emptyList()
                    collectBitmapShapes(layoutShapes,isMasterOrLayout = true)
                }
                collectBitmapShapes(slide.shapes)

                // Shared attributed text path for both ordinary shapes and table cells.
                fun drawShapeText(shape: XSLFTextShape,px: Float,py: Float,pw: Float,ph: Float,
                    pixelMatrix: PptxShapeTransform.Affine,defaultSize: Float,
                    tableText: PptxTableStyle.TextStyle?=null) {
                        val paragraphs = shape.textParagraphs
                        val defaultColor = themeLookup("tx1") ?: resolveColor("tx1",android.graphics.Color.BLACK,themeColors)
                        val textCtx = PptxInheritedStyle.textContext(shape, slide, presDefaultTextStyle, themeLookup)
                        val rendered = mutableListOf<PptxTextLayout.Paragraph>()
                        val numbering=PptxListNumbering()
                        for (paragraph in paragraphs) {
                            work.ensureActive()
                            val level = paragraph.indentLevel
                            val paraProps = PptxInheritedStyle.resolveParagraph(textCtx, paragraph, level)
                            val runs = paragraph.textRuns.flatMap { run ->
                                val cellStyle=tableText?.let {
                                    PptxTableStyle.runStyle(it,paragraph.xmlObject.domNode,run.xmlObject.domNode,tableColors::get)
                                }
                                PptxInheritedStyle.scriptRuns(run.rawText.orEmpty()).map { segment ->
                                    val rStyle = PptxInheritedStyle.resolveRunStyle(
                                        textCtx, paragraph, run, level, defaultSize, defaultColor, themeLookup,
                                        cellStyle?.color, cellStyle?.bold, cellStyle?.italic, cellStyle?.fontRef,segment.slot
                                    )
                                    PptxTextLayout.Run(
                                        segment.text, rStyle.sizePt*fontScale,
                                        rStyle.color, rStyle.family,
                                        rStyle.bold, rStyle.italic,
                                        rStyle.underline, rStyle.strike, rStyle.superscript, rStyle.subscript,
                                        (run.characterSpacing*fontScale).toFloat()
                                    )
                                }
                            }.toMutableList()
                            if (runs.isEmpty()) runs.add(PptxTextLayout.Run("",defaultSize*fontScale,defaultColor))
                            val hasText=runs.any { it.text.isNotBlank() }
                            val scheme=if(paragraph.isBullet) paragraph.autoNumberingScheme else null
                            val directNumber=PptxTableStyle.one(
                                PptxTableStyle.one(paragraph.xmlObject.domNode,"pPr"),"buAutoNum")
                            val explicitStart=PptxTableStyle.attr(directNumber,"startAt")?.let {
                                it.toIntOrNull() ?: throw OfficeTextEncodingException("Invalid automatic list start")
                            }
                            val label=numbering.next(level,scheme?.name,
                                if(scheme!=null) paragraph.autoNumberingStartAt ?: 1 else 1,explicitStart,hasText)
                            if(paragraph.isBullet && hasText) {
                                val bullet=label ?: paragraph.bulletCharacter?.takeIf { it.isNotEmpty() } ?: "•"
                                val first=runs.first()
                                val bulletSize=paragraph.bulletFontSize?.let {
                                    if(it<0) (-it*fontScale).toFloat() else (first.size*it/100).toFloat()
                                } ?: first.size
                                runs.add(0,first.copy(text=bullet+" ",size=bulletSize,
                                    family=paragraph.bulletFont ?: first.family,trackingPx=0f,
                                    superscript=false,subscript=false))
                            }
                            val largest = runs.maxOf { it.size }
                            fun spacing(raw: Double?): Float = when {
                                raw == null -> 0f
                                raw >= 0 -> (raw/100*largest).toFloat()
                                else -> (-raw*fontScale).toFloat()
                            }
                            val lineSpace = paraProps.lineSpacing
                            val multiplier = if (lineSpace == null) 1f else if (lineSpace >= 0)
                                (lineSpace/100).toFloat() else (-lineSpace*fontScale/largest).toFloat()
                            rendered.add(PptxTextLayout.Paragraph(runs,
                                paraProps.alignment,
                                paraProps.leftMarginPt*fontScale,
                                paraProps.rightMarginPt*fontScale,
                                spacing(paraProps.spaceBefore),spacing(paraProps.spaceAfter),multiplier,
                                paraProps.indentPt*fontScale,
                                lineSpace?.takeIf { it<0 }?.let { (-it*fontScale).toFloat() },
                                PptxShapeTransform.paragraphDirection(shape,paragraph.xmlObject.domNode,level)))
                        }
                        if (rendered.any { it.runs.any { run -> run.text.isNotBlank() } }) {
                            val (insets, verticalAnchor, _) = PptxInheritedStyle.bodyInsetsAndAnchor(shape, slide)
                            val l = insets[0]*fontScale
                            val top = insets[1]*fontScale
                            val r = insets[2]*fontScale
                            val bottom = insets[3]*fontScale
                            val body = if(shape is org.apache.poi.xslf.usermodel.XSLFTableCell)
                                PptxShapeTransform.textBody(shape.xmlObject.domNode) else PptxShapeTransform.textBody(shape)
                            val frame = PptxShapeTransform.textFrame(pixelMatrix,
                                PptxShapeTransform.Rect(px.toDouble(),py.toDouble(),pw.toDouble(),ph.toDouble()),
                                body,body.rotation ?: 0.0,shape.textDirection?.name)
                            val box = frame.bounds
                            val textSave = canvas.save()
                            try {
                                canvas.concat(android.graphics.Matrix().apply { setValues(frame.correction.pixels(1.0,1.0)) })
                                val textLeft = box.x.toFloat()+l
                                val textTop = box.y.toFloat()+top
                                val textWidth = box.width.toFloat()-l-r
                                val textHeight = box.height.toFloat()-top-bottom
                                val vertical = verticalAnchor
                                if(frame.nativeVertical) PptxVerticalText.draw(canvas,rendered,textLeft,textTop,
                                    textWidth,textHeight,vertical,frame.columnsRtl)
                                else if(frame.stacked) PptxTextLayout.drawStacked(canvas,rendered,textLeft,textTop,
                                    textWidth,textHeight,vertical,frame.columnsRtl)
                                else PptxTextLayout.draw(canvas,rendered,textLeft,textTop,textWidth,textHeight,vertical,body.spAutoFit)
                            } finally { canvas.restoreToCount(textSave) }
                        }
                    }
                // 3. Draw all shapes in z-order
                for (leaf in allSlideShapes) {
                    work.ensureActive()
                    val shape=leaf.shape
                    val sx = targetWidth.toDouble()/slideWidthEmu
                    val sy = targetHeight.toDouble()/slideHeightEmu
                    val straightConnector = PptxConnectorRenderer.isStraight(shape.xmlObject.domNode)
                    val direct = PptxShapeTransform.shape(shape.xmlObject.domNode,straightConnector)
                    if(leaf.grouped) require(direct!=null) { "Grouped slide shape has no explicit transform" }
                    val matrix = leaf.ancestor*(direct?.matrix ?: PptxShapeTransform.Affine())
                    val normBounds = if (direct != null) {
                        val box = direct.bounds
                        (if(straightConnector) PptxShapeGeometryHelper.admitLineBounds(box.x/slideWidthEmu,box.y/slideHeightEmu,
                            box.width/slideWidthEmu,box.height/slideHeightEmu)
                        else PptxShapeGeometryHelper.admitSlideBounds(box.x/slideWidthEmu,box.y/slideHeightEmu,
                            box.width/slideWidthEmu,box.height/slideHeightEmu))
                            ?: throw java.io.IOException("Slide shape bounds exceed rendering limits")
                    } else PptxShapeGeometryHelper.getShapeNormalizedBounds(shape, slide, slideWidthEmu, slideHeightEmu)
                    val chartFrame = (shape as? org.apache.poi.xslf.usermodel.XSLFGraphicFrame)
                        ?.takeIf { it !is org.apache.poi.xslf.usermodel.XSLFTable && it.hasChart() }
                    if (shape is org.apache.poi.xslf.usermodel.XSLFGraphicFrame &&
                        shape !is org.apache.poi.xslf.usermodel.XSLFTable && chartFrame==null)
                        throw java.io.IOException("Unsupported PowerPoint graphic frame: "+shape.shapeName)
                    if((shape is org.apache.poi.xslf.usermodel.XSLFTable || chartFrame!=null) && normBounds==null)
                        throw java.io.IOException("Cannot locate slide table or chart")
                    val picture = if (shape is XSLFSimpleShape)
                        PptxPictureRenderer.reference(shape.xmlObject.domNode) else null
                    if (shape is XSLFPictureShape && picture == null)
                        throw java.io.IOException("Picture shape has no embedded image")
                    if (picture != null && normBounds == null)
                        throw java.io.IOException("Cannot locate slide picture shape")

                    if (normBounds == null) {
                        if(straightConnector) throw java.io.IOException("Cannot locate straight slide connector")
                        if (shape is XSLFTextShape && shape.text.isNotBlank())
                            throw OfficeTextEncodingException("Cannot locate slide text shape")
                        continue
                    }
                    val px = normBounds[0] * targetWidth.toFloat()
                    val py = normBounds[1] * targetHeight.toFloat()
                    val pw = normBounds[2] * targetWidth.toFloat()
                    val ph = normBounds[3] * targetHeight.toFloat()

                    val shapeSave = canvas.save()
                    try {
                    canvas.concat(android.graphics.Matrix().apply { setValues(matrix.pixels(sx,sy)) })
                    if(chartFrame!=null) {
                        val chart=chartFrame.chart ?: throw java.io.IOException("Missing slide chart relationship")
                        val colors=themeColors.mapNotNull { (key,value) ->
                            runCatching { key to value.toColorInt() }.getOrNull()
                        }.toMap()
                        val data=chart.packagePart.inputStream.use { OpenXmlDocumentParser.readPresentationChart(it,colors) }
                        PptxChartRenderer.draw(canvas,data,RectF(px,py,px+pw,py+ph),fontScale,transparentBackground=true) { work.ensureActive() }
                        continue
                    }
                    if(shape is org.apache.poi.xslf.usermodel.XSLFTable) {
                        PptxTableRenderer.draw(canvas,shape,RectF(px,py,px+pw,py+ph),fontScale,
                            tableColors::get,
                            { work.ensureActive() }) { cell,rect,style ->
                            drawShapeText(cell,rect.left,rect.top,rect.width(),rect.height(),
                                matrix.pixelAffine(sx,sy),14f,style)
                        }
                        continue
                    }
                    val curvedConnector=PptxConnectorRenderer.isCurved(shape.xmlObject.domNode)
                    if(straightConnector || curvedConnector) {
                        if(shape is XSLFTextShape && shape.text.isNotBlank())
                            throw OfficeTextEncodingException("Text on a connector is unsupported")
                        val line=PptxConnectorRenderer.resolve(shape.xmlObject.domNode,fontScale,
                            2f*(targetWidth/960f),{ index ->
                                val styles=shape.sheet.theme?.xmlObject?.themeElements?.fmtScheme?.lnStyleLst
                                if(styles!=null && index<=styles.sizeOfLnArray()) styles.getLnArray(index-1).domNode else null
                            },themeLookup)
                        if(line!=null) {
                            if(straightConnector) PptxConnectorRenderer.draw(canvas,px,py,px+pw,py+ph,line.spec,line.color,line.gradient)
                            else {
                                val paths=PptxCustomGeometry.parse(shape.xmlObject.domNode,pw/sx,ph/sy,includePresets=true)
                                val curve=paths?.filter { it.stroke }?.singleOrNull()
                                    ?: throw java.io.IOException("Unsupported curved connector path")
                                PptxConnectorRenderer.drawCurved(canvas,
                                    PptxCustomGeometry.materialize(curve,RectF(px,py,px+pw,py+ph)),line.spec,line.color,
                                    line.gradient,RectF(px,py,px+pw,py+ph))
                            }
                        }
                        continue
                    }
                    val diagramStyle=if(leaf.diagramPart!=null)
                        PptxSmartArtCache.paintStyle(shape.xmlObject.domNode,shape.sheet,fontScale,tableColors::get,picture!=null)
                        else null
                    val inheritedAppearance = if(diagramStyle == null && shape is XSLFSimpleShape) {
                        PptxInheritedStyle.resolveAppearance(
                            shape, slide, themeLookup, fontScale, 2f*(targetWidth/960f), picture != null
                        )
                    } else null
                    val geomNode = inheritedAppearance?.geomOwner ?: shape.xmlObject.domNode
                    val custom = PptxCustomGeometry.parse(geomNode,pw/sx,ph/sy,includePresets=true)
                    val geomType = if(custom!=null) PptxShapeGeometryHelper.ShapeGeom.FREEFORM else PptxShapeGeometryHelper.getShapeGeometryTypeFromNode(geomNode, shape)
                    if (picture != null) {
                        if (geomType != PptxShapeGeometryHelper.ShapeGeom.RECTANGLE)
                            throw java.io.IOException("Nonrectangular slide picture fill is unsupported")
                        val bytes = PptxPictureRenderer.read(leaf.diagramPart ?: shape.sheet.packagePart,picture) { work.ensureActive() }
                        PptxPictureRenderer.draw(canvas,bytes,picture.crop,RectF(px,py,px+pw,py+ph),picture.effects,themeLookup)
                        if (shape is XSLFPictureShape) continue
                    }

                    // A shape-local mesh is transformed by the already
                    // installed group/shape Canvas affine. Independent 3D
                    // text scenes or upright text retain the existing path.
                    val projected=inheritedAppearance?.projected3d
                    val textShape=(shape as? XSLFTextShape)?.takeIf { it.text.isNotBlank() }
                    val projectText=textShape!=null && projected?.top==null &&
                        !PptxShapeTransform.textBody(textShape).upright &&
                        !PptxInheritedStyle.hasIndependentText3d(shape.xmlObject.domNode)
                    if(projected!=null && (textShape==null || projectText)) {
                        val bounds=RectF(px,py,px+pw,py+ph)
                        val outline=if(custom!=null) {
                            custom.filter { it.fill }.singleOrNull()?.takeIf { it.fillMode=="norm" }
                                ?.let { PptxCustomGeometry.materialize(it,bounds) }
                        } else {
                            val preset=PptxInheritedStyle.projectedPreset(geomNode)
                            if(preset in setOf("rect","roundRect","ellipse","triangle","diamond","hexagon"))
                                PptxShapeGeometryHelper.shapePath(geomType,px,py,pw,ph)
                            else null
                        }
                        if(outline!=null) {
                            val appearance=requireNotNull(inheritedAppearance)
                            val stroke=appearance.stroke
                            // A multi-path custom outline may not equal its
                            // fill contour. Do not drop authored stroke paths.
                            val sameStroke=stroke==null || custom==null ||
                                (custom.filter { it.stroke }.singleOrNull()==custom.filter { it.fill }.singleOrNull())
                            val frontGradient=appearance.gradientFill
                            if(sameStroke) {
                                val overlay: ((Canvas)->Unit)?=if(frontGradient!=null || stroke!=null || projectText) { target ->
                                    if(frontGradient!=null) PptxTablePaint.withShader(bounds,frontGradient,contour=outline,canvas=target) { shader ->
                                        target.drawPath(outline,Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                            color=projected.front;this.shader=shader
                                        })
                                    }
                                    if(stroke!=null && appearance.lineColor!=null)
                                        PptxClosedOutline.draw(target,outline,stroke,appearance.lineColor)
                                    if(textShape!=null && projectText) {
                                        val title=textShape.isPlaceholder &&
                                            (textShape.textType==Placeholder.TITLE || textShape.textType==Placeholder.CENTERED_TITLE)
                                        val rect=PptxCustomGeometry.textBounds(geomNode,pw/sx,ph/sy)
                                            ?.mapped(px,py,pw,ph) ?: floatArrayOf(px,py,pw,ph)
                                        drawShapeText(textShape,rect[0],rect[1],rect[2],rect[3],matrix.pixelAffine(sx,sy),
                                            if(title) 26f else if(geomType==PptxShapeGeometryHelper.ShapeGeom.ELLIPSE) 12f else 14f,
                                            diagramStyle?.text)
                                    }
                                } else null
                                if(PptxProjectedShape3d.draw(canvas,bounds,projected,outline,overlay)) continue
                            }
                        }
                    }

                    // Draw geometry fill & stroke
                    if (shape is XSLFSimpleShape) {
                        val bounds=RectF(px,py,px+pw,py+ph)
                        val gradientFill=inheritedAppearance?.gradientFill
                        val fillColor = diagramStyle?.fill ?: inheritedAppearance?.fillColor
                        val gradientLine=inheritedAppearance?.gradientLine
                        val lineColor = diagramStyle?.line ?: inheritedAppearance?.lineColor
                        val line=if(lineColor!=null || gradientLine!=null)
                            diagramStyle?.stroke ?: inheritedAppearance?.stroke ?: PptxStrokeStyle.Spec(2f*(targetWidth/960f))
                            else null
                        val strokePainter: ((Canvas)->Unit)?=line?.let { spec ->
                            { target: Canvas ->
                                val strokePaint=spec.paint(lineColor ?: android.graphics.Color.BLACK)
                                if(custom!=null) PptxCustomGeometry.draw(target,custom,bounds,strokePaint,spec,gradient=gradientLine)
                                else PptxShapeGeometryHelper.drawShapeGeometry(target, geomType, px, py, pw, ph, strokePaint,spec,gradientLine)
                            }
                        }
                        val strokeBounds=line?.let { spec ->
                            // Conservative miter and compound-stroke extent; actual paint
                            // is produced by the existing geometry/outline renderer.
                            val pad=spec.width*maxOf(1f,if(spec.join=="miter") spec.miter else 1f)+2f
                            RectF(bounds).apply { inset(-pad,-pad) }
                        }
                        var lineReplaced=false
                        if (fillColor != null || gradientFill!=null) {
                            val allEffects=inheritedAppearance?.shadows.orEmpty()
                            val extrusion=inheritedAppearance?.extrusion
                            // Source paint is represented by the silhouette
                            // only for an unshaded single filled contour.
                            val replaceSupported=extrusion==null && diagramStyle?.fill==null &&
                                (custom==null || custom.filter { it.fill }.let { parts ->
                                    parts.size==1 && parts.single().fillMode=="norm"
                                })
                            val effects=if(!replaceSupported && allEffects.any(PptxTablePaint::replacesFace))
                                emptyList() else allEffects.filter { !PptxTablePaint.needsStroke(it) || strokePainter!=null }
                            val replacesFace=effects.any(PptxTablePaint::replacesFill)
                            lineReplaced=effects.any(PptxTablePaint::replacesLine)
                            val lineOnly=effects.filter { PptxTablePaint.replacesLine(it) && !PptxTablePaint.replacesFill(it) }
                            val silhouette=if(effects.isNotEmpty() || extrusion!=null) {
                                if(custom!=null) android.graphics.Path().apply {
                                    for(part in custom.filter { it.fill }) {
                                        val p=PptxCustomGeometry.materialize(part,bounds)
                                        if(isEmpty) set(p)
                                        else if(!op(p,android.graphics.Path.Op.UNION))
                                            throw java.io.IOException("Cannot construct shape shadow silhouette")
                                    }
                                } else PptxShapeGeometryHelper.shapePath(geomType,px,py,pw,ph)
                            } else null
                            if(silhouette!=null) {
                                val sourceFill=gradientFill ?: PptxTablePaint.Fill.Solid(requireNotNull(fillColor))
                                for(sh in effects.filterNot { it.inner || it in lineOnly })
                                    PptxTablePaint.drawShadow(canvas,silhouette,sh,sourceFill,bounds,strokeBounds,strokePainter)
                                if(extrusion!=null) PptxObliqueExtrusion.draw(canvas,silhouette,extrusion)
                            }
                            val fillPaint = Paint().apply {
                                color = fillColor ?: android.graphics.Color.BLACK; style = Paint.Style.FILL; isAntiAlias = true
                            }
                            val drawFace = {
                                if(custom!=null) PptxCustomGeometry.draw(canvas,custom,bounds,fillPaint,gradient=gradientFill)
                                else PptxShapeGeometryHelper.drawShapeGeometry(canvas, geomType, px, py, pw, ph, fillPaint, gradient=gradientFill)
                                if(silhouette!=null && extrusion!=null)
                                    PptxObliqueExtrusion.drawContour(canvas,silhouette,extrusion)
                            }
                            if(!replacesFace) {
                                if(silhouette!=null) PptxTablePaint.drawFaceWithInnerEffects(canvas,silhouette,effects,drawFace)
                                else drawFace()
                            }
                            if(silhouette!=null && lineOnly.isNotEmpty()) {
                                val sourceFill=gradientFill ?: PptxTablePaint.Fill.Solid(requireNotNull(fillColor))
                                for(sh in lineOnly)
                                    PptxTablePaint.drawShadow(canvas,silhouette,sh,sourceFill,bounds,strokeBounds,strokePainter)
                            }
                        }
                        if(!lineReplaced) strokePainter?.invoke(canvas)
                    }

                    if (shape is XSLFTextShape) {
                        val isTitle = shape.isPlaceholder &&
                            (shape.textType == Placeholder.TITLE || shape.textType == Placeholder.CENTERED_TITLE)
                        // Geometry may define an inscribed text rectangle separate
                        // from the outer path; body insets are applied after this.
                        if(shape.text.isNotBlank()) {
                            val textRect=PptxCustomGeometry.textBounds(geomNode,pw/sx,ph/sy)
                                ?.mapped(px,py,pw,ph) ?: floatArrayOf(px,py,pw,ph)
                            drawShapeText(shape,textRect[0],textRect[1],textRect[2],textRect[3],matrix.pixelAffine(sx,sy),
                                if(isTitle) 26f else if(geomType==PptxShapeGeometryHelper.ShapeGeom.ELLIPSE) 12f else 14f,
                                diagramStyle?.text)
                        }
                    }
                    } finally { canvas.restoreToCount(shapeSave) }
                }
                currentCoroutineContext().ensureActive()
                if (consume == null) {
                    bitmaps.add(bitmap)
                } else {
                    consume(bitmap)
                    bitmap.recycle()
                }
                pending = null
            }
        } catch (failure: Throwable) {
            pending?.takeUnless { it.isRecycled }?.recycle()
            bitmaps.forEach { if (!it.isRecycled) it.recycle() }
            throw failure
        } finally {
            try { ppt?.close() } catch (e: Exception) {}
            try { pptxStream?.close() } catch (e: Exception) {}
        }
        return@withContext bitmaps
    }

    /**
     * Converts a PPTX presentation file slide-by-slide to a raster PDF with approximate supported layout.
     */
    internal suspend fun convertPptxToPdf(pptxFile: File, pdfFile: File, renderMode: String, context: android.content.Context) = withContext(Dispatchers.IO) {
        PDFBoxResourceLoader.init(context)
        PptxTextLayout.initPlatformFonts(context)

        var pdf: PDDocument? = null
        try {
            pdf = PDDocument()
            val document = pdf
            val jpegQuality = 0.85f
            document.documentInformation.subject = "Raster PowerPoint rendering (JPEG 85% quality); supported shapes and attributed text use approximate layout and platform fonts. Text is not searchable."
            renderPptxSlides(pptxFile, targetWidth = 1920) { bitmap ->
                // Calculate page bounds matching the slide aspect ratio
                val aspect = if (bitmap.height > 0) bitmap.width.toFloat() / bitmap.height.toFloat() else (16f / 9f)
                val pageWidth = 842f // A4 landscape width points
                val pageHeight = (pageWidth / aspect)
                val pageBounds = PDRectangle(pageWidth, pageHeight)

                val page = PDPage(pageBounds)
                document.addPage(page)

                PDPageContentStream(document, page).use { contentStream ->
                    // Slides render onto an opaque white canvas before shapes paint.
                    bitmap.setHasAlpha(false)
                    val pdImage = JPEGFactory.createFromImage(document, bitmap, jpegQuality)
                    contentStream.drawImage(pdImage, 0f, 0f, pageWidth, pageHeight)
                }
            }

            OfficePdfSharedHelpers.publishOfficePdf(pdf, pdfFile)
        } finally {
            try { pdf?.close() } catch (e: Exception) { android.util.Log.w("OfficeConverter", "Failed closing PPTX PDF document", e) }
        }
    }

}
