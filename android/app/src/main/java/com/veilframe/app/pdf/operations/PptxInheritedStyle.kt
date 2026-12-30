package com.veilframe.app.pdf.operations

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import org.apache.poi.sl.usermodel.Placeholder
import org.apache.poi.xslf.usermodel.XSLFPictureShape
import org.apache.poi.xslf.usermodel.XSLFShape
import org.apache.poi.xslf.usermodel.XSLFSheet
import org.apache.poi.xslf.usermodel.XSLFSimpleShape
import org.apache.poi.xslf.usermodel.XSLFSlide
import org.apache.poi.xslf.usermodel.XSLFTextParagraph
import org.apache.poi.xslf.usermodel.XSLFTextRun
import org.apache.poi.xslf.usermodel.XSLFTextShape
import org.w3c.dom.Node

/**
 * Resolves full OOXML PresentationML + DrawingML style inheritance across
 * shape -> layout placeholder -> slide master placeholder -> master txStyles ->
 * presentation defaultTextStyle and theme fmtScheme/fontScheme/clrScheme.
 */
internal object PptxInheritedStyle {
    private val drawingNs = setOf(
        "http://schemas.openxmlformats.org/drawingml/2006/main",
        "http://purl.oclc.org/ooxml/drawingml/main"
    )
    private val presNs = setOf(
        "http://schemas.openxmlformats.org/presentationml/2006/main",
        "http://purl.oclc.org/ooxml/presentationml/main"
    )

    private fun children(node: Node?, namespaces: Set<String>? = null): List<Node> {
        if (node == null) return emptyList()
        val out = mutableListOf<Node>()
        var c = node.firstChild
        while (c != null) {
            if (c.nodeType == Node.ELEMENT_NODE && (namespaces == null || c.namespaceURI in namespaces)) {
                out.add(c)
            }
            c = c.nextSibling
        }
        return out
    }

    private fun elementRoot(node: Node?): Node? =
        if (node?.nodeType == Node.DOCUMENT_NODE) children(node).firstOrNull() else node

    private fun one(node: Node?, name: String, namespaces: Set<String>): Node? {
        val root = elementRoot(node) ?: return null
        return children(root, namespaces).firstOrNull { it.localName == name }
    }

    private fun attr(node: Node?, name: String): String? =
        node?.attributes?.getNamedItem(name)?.nodeValue?.takeIf { it.isNotEmpty() }

    private fun placeholderNode(shapeNode: Node?): Node? {
        val root = elementRoot(shapeNode) ?: return null
        val nv = one(root, "nvSpPr", presNs)
            ?: one(root, "nvPicPr", presNs)
            ?: one(root, "nvCxnSpPr", presNs)
            ?: one(root, "nvGraphicFramePr", presNs)
            ?: one(root, "nvGrpSpPr", presNs)
            ?: return null
        val nvPr = one(nv, "nvPr", presNs) ?: return null
        return one(nvPr, "ph", presNs)
    }

    private fun matchPlaceholder(sheet: XSLFSheet?, type: String?, idx: String?): Node? {
        if (sheet == null || (type == null && idx == null)) return null
        val candidates = mutableListOf<Pair<Node, Pair<String?, String?>>>()
        for (s in sheet.shapes) {
            val dom = s.xmlObject.domNode ?: continue
            val ph = placeholderNode(dom) ?: continue
            candidates.add(dom to (attr(ph, "type") to attr(ph, "idx")))
        }
        if (idx != null) {
            candidates.firstOrNull { (_, p) -> p.second == idx && (type == null || p.first == null || p.first == type) }
                ?.let { return it.first }
            candidates.firstOrNull { (_, p) -> p.second == idx }?.let { return it.first }
        }
        if (type != null) {
            candidates.firstOrNull { (_, p) -> p.first == type }?.let { return it.first }
            val fallbackType = when (type) {
                "ctrTitle" -> "title"
                "subTitle" -> "body"
                else -> null
            }
            if (fallbackType != null) {
                candidates.firstOrNull { (_, p) -> p.first == fallbackType }?.let { return it.first }
            }
        }
        return null
    }

    internal data class InheritanceChain(
        val nodes: List<Node>,
        val placeholderType: String?
    )

    internal fun chainFor(shape: XSLFShape, slide: XSLFSlide): InheritanceChain {
        val shapeDom = shape.xmlObject.domNode
        val ph = placeholderNode(shapeDom)
        if (ph == null || shape.sheet !== slide) {
            val phType = ph?.let { attr(it, "type") ?: (shape as? XSLFTextShape)?.textType?.let(::placeholderEnumToXml) }
            return InheritanceChain(listOfNotNull(shapeDom), phType)
        }
        val phType = attr(ph, "type")
        val phIdx = attr(ph, "idx")
        val layout = slide.slideLayout
        val layoutMatch = matchPlaceholder(layout, phType, phIdx)
        val layoutPh = placeholderNode(layoutMatch)
        val effType = phType ?: attr(layoutPh, "type")
            ?: (shape as? XSLFTextShape)?.textType?.let(::placeholderEnumToXml)
        val effIdx = phIdx ?: attr(layoutPh, "idx")
        val master = layout?.slideMaster
        val masterMatch = matchPlaceholder(master, effType, effIdx)
        val masterPh = placeholderNode(masterMatch)
        val finalType = effType ?: attr(masterPh, "type")
        return InheritanceChain(listOfNotNull(shapeDom, layoutMatch, masterMatch), finalType)
    }

    private fun placeholderEnumToXml(p: Placeholder): String = when (p) {
        Placeholder.TITLE -> "title"
        Placeholder.CENTERED_TITLE -> "ctrTitle"
        Placeholder.SUBTITLE -> "subTitle"
        Placeholder.BODY -> "body"
        Placeholder.DATETIME -> "dt"
        Placeholder.SLIDE_NUMBER -> "sldNum"
        Placeholder.FOOTER -> "ftr"
        Placeholder.HEADER -> "hdr"
        Placeholder.CONTENT -> "obj"
        Placeholder.CHART -> "chart"
        Placeholder.TABLE -> "tbl"
        Placeholder.CLIP_ART -> "clipArt"
        Placeholder.DGM -> "dgm"
        Placeholder.MEDIA -> "media"
        Placeholder.SLIDE_IMAGE -> "sldImg"
        Placeholder.PICTURE -> "pic"
        else -> "body"
    }

    internal data class ShapeAppearance(
        val geomOwner: Node,
        val fillColor: Int?,
        val gradientFill: PptxTablePaint.Fill?,
        val lineColor: Int?,
        val gradientLine: PptxTablePaint.Fill?,
        val stroke: PptxStrokeStyle.Spec?,
        val shadows: List<PptxTablePaint.Shadow> = emptyList(),
        val extrusion: PptxObliqueExtrusion.Spec?=null,
        val projected3d: PptxProjectedShape3d.Spec?=null
    )

    private fun fillLookup(slide: XSLFSlide): (Int) -> Node? {
        val fmt = slide.theme?.xmlObject?.themeElements?.fmtScheme
        return { index ->
            val list = if (index > 1000) fmt?.bgFillStyleLst?.domNode else fmt?.fillStyleLst?.domNode
            val i = if (index > 1000) index - 1001 else index - 1
            list?.let { children(it).getOrNull(i) }
        }
    }

    private fun lineLookup(slide: XSLFSlide): (Int) -> Node? {
        val list = slide.theme?.xmlObject?.themeElements?.fmtScheme?.lnStyleLst
        return { index ->
            if (list != null && index in 1..list.sizeOfLnArray()) list.getLnArray(index - 1).domNode else null
        }
    }

    internal fun resolveAppearance(
        shape: XSLFSimpleShape,
        slide: XSLFSlide,
        theme: (String) -> Int?,
        fontScale: Float,
        defaultStrokeWidth: Float,
        isPicture: Boolean
    ): ShapeAppearance {
        val chain = chainFor(shape, slide)
        val geomOwner = chain.nodes.firstOrNull { node ->
            val spPr = one(node, "spPr", presNs)
            spPr != null && (one(spPr, "custGeom", drawingNs) != null || one(spPr, "prstGeom", drawingNs) != null)
        } ?: chain.nodes.first()

        val fLookup = fillLookup(slide)
        val lLookup = lineLookup(slide)

        // Fill families are atomic choices. Merge omitted properties only
        // through consecutive sources of the same family; noFill terminates.
        fun paint(layers: List<PptxTableStyle.Fill>): Pair<Int?,PptxTablePaint.Fill?> {
            val first=layers.firstOrNull() ?: return null to null
            val same=layers.takeWhile { it.node.localName==first.node.localName }
            return when(first.node.localName) {
                "noFill" -> null to null
                "solidFill" -> {
                    val source=same.firstOrNull { children(it.node,drawingNs).isNotEmpty() }
                        ?: throw java.io.IOException("Missing inherited solid color")
                    PptxTableStyle.solid(source.node,theme,source.placeholder) to null
                }
                "gradFill" -> null to PptxTablePaint.parseGradientChain(same,theme)
                "pattFill" -> null to PptxTablePaint.patternChain(same,theme,fontScale)
                else -> throw java.io.IOException("Unsupported inherited shape fill: "+first.node.localName)
            }
        }

        val styleNodes=chain.nodes.mapNotNull { one(it,"style",presNs) }
        val fillLayers=if(isPicture) emptyList() else buildList {
            chain.nodes.forEach { node ->
                one(node,"spPr",presNs)?.let(PptxTableStyle::directFill)?.let {
                    add(PptxTableStyle.Fill(it))
                }
            }
            // Resolve a style reference only when it can supply missing
            // same-family data or is the first actual fill.
            val first=firstOrNull()?.node?.localName
            if(first==null || first=="gradFill" || first=="solidFill" || first=="pattFill") {
                styleNodes.firstOrNull { one(it,"fillRef",drawingNs)!=null }?.let { style ->
                    PptxTableStyle.inheritedFill(style,fLookup,theme)?.let { add(it) }
                }
            }
        }
        val (fillColor,gradientFill)=paint(fillLayers)
        val lnNodes=chain.nodes.mapNotNull { one(one(it,"spPr",presNs),"ln",drawingNs) }
        val themeBorder=styleNodes.firstOrNull { one(it,"lnRef",drawingNs)!=null }?.let {
            PptxTableStyle.inheritedBorder(it,lLookup,theme)
        }
        val lineLayers=buildList {
            lnNodes.forEach { ln -> PptxTableStyle.directFill(ln)?.let { add(PptxTableStyle.Fill(it)) } }
            themeBorder?.let { border ->
                PptxTableStyle.directFill(border.node)?.let { add(PptxTableStyle.Fill(it,border.placeholder)) }
            }
        }
        val (lineColor,gradientLine)=paint(lineLayers)
        val stroke = if (lineColor != null || gradientLine != null) {
            val orderedLn = (lnNodes + listOfNotNull(themeBorder?.node)).distinct()
            val primaryLn = orderedLn.firstOrNull()
            val baseLn = orderedLn.getOrNull(1)
            if (primaryLn != null) {
                val customPath = one(one(geomOwner, "spPr", presNs), "custGeom", drawingNs) != null
                PptxStrokeStyle.parse(
                        primaryLn, fontScale, defaultStrokeWidth,
                        straightConnector = customPath, inherited = baseLn, closedOutline = true,
                        additionalInherited = orderedLn.drop(2)
                    )
            } else PptxStrokeStyle.Spec(defaultStrokeWidth)
        } else null

        val effectList=slide.theme?.xmlObject?.themeElements?.fmtScheme?.effectStyleLst?.domNode
        val effectLookup: (Int)->Node?={ index -> children(effectList,drawingNs).getOrNull(index-1) }
        val directEffects=chain.nodes.mapNotNull { one(it,"spPr",presNs) }.firstOrNull {
            one(it,"effectLst",drawingNs)!=null || one(it,"effectDag",drawingNs)!=null
        }
        val effectSource=directEffects ?: styleNodes.firstOrNull { one(it,"effectRef",drawingNs)!=null }
        val shadows=if(!isPicture && (fillColor!=null || gradientFill!=null) && effectSource!=null)
            runCatching { PptxTablePaint.shadows(effectSource,effectLookup,theme,fontScale,allowFaceReplacement=true,
                allowStrokeSource=stroke!=null) }.getOrDefault(emptyList())
        else emptyList()
        val styleEffectRef=styleNodes.firstOrNull { one(it,"effectRef",drawingNs)!=null }
            ?.let { one(it,"effectRef",drawingNs) }
        val styleEffect=styleEffectRef?.let { attr(it,"idx")?.toIntOrNull() }
            ?.takeIf { it>0 }?.let(effectLookup)
        val properties=chain.nodes.mapNotNull { one(it,"spPr",presNs) }
        val scene=properties.firstNotNullOfOrNull { one(it,"scene3d",drawingNs) }
            ?: one(styleEffect,"scene3d",drawingNs)
        val direct3d=properties.firstNotNullOfOrNull { one(it,"sp3d",drawingNs) }
        val shape3d=direct3d ?: one(styleEffect,"sp3d",drawingNs)
        val extrusion=if(!isPicture && (fillColor!=null || gradientFill!=null))
            runCatching {
                val placeholder=if(direct3d==null) styleEffectRef?.let { children(it,drawingNs).singleOrNull() }
                    ?.let { PptxTableStyle.colorNode(it,theme) } else null
                PptxObliqueExtrusion.parse(scene,shape3d,theme,fontScale,fillColor,placeholder)
            }.getOrNull()
        else null
        val planarGradient=(gradientFill as? PptxTablePaint.Fill.Linear)?.takeIf {
            it.opaque && it.rotates && it.tile.isDefault
        }
        val projectedBase=fillColor ?: planarGradient?.stops?.firstOrNull()?.color
        val projected3d=if(!isPicture && projectedBase!=null && (gradientFill==null || planarGradient!=null) &&
            gradientLine==null && shadows.isEmpty() && (effectSource==null ||
                runCatching { PptxTablePaint.shadows(effectSource,effectLookup,theme,fontScale).isEmpty() }.getOrDefault(false))) runCatching {
                val placeholder=if(direct3d==null) styleEffectRef?.let { children(it,drawingNs).singleOrNull() }
                    ?.let { PptxTableStyle.colorNode(it,theme) } else null
                PptxProjectedShape3d.parse(scene,shape3d,theme,fontScale,projectedBase,placeholder)?.takeIf {
                    (stroke==null || it.top==null) &&
                    (planarGradient==null || (it.top==null && it.light.rig=="flat" &&
                        (it.depth==0.0 || one(shape3d,"extrusionClr",drawingNs)!=null)))
                }
            }.getOrNull()
        else null
        return ShapeAppearance(geomOwner, fillColor, gradientFill, lineColor, gradientLine, stroke,shadows,extrusion,projected3d)
    }

    internal fun projectedPreset(root: Node): String? =
        attr(one(one(root,"spPr",presNs),"prstGeom",drawingNs),"prst")

    internal fun hasIndependentText3d(root: Node): Boolean {
        val body=one(one(root,"txBody",presNs),"bodyPr",drawingNs)
        return listOf("flatTx","scene3d","sp3d","prstTxWarp").any { key -> one(body,key,drawingNs)!=null }
    }

    internal fun drawSlideBackground(
        canvas: Canvas,
        slide: XSLFSlide,
        theme: (String) -> Int?,
        width: Float,
        height: Float,
        showMaster: Boolean,
        checkpoint: () -> Unit
    ) {
        val layout = slide.slideLayout
        val master = if (showMaster) layout?.slideMaster else null
        val sheets = listOfNotNull<XSLFSheet>(slide, layout, master)
        val fLookup = fillLookup(slide)
        val rect=RectF(0f,0f,width,height)
        fun renderBackground(node: Node,placeholder: Int?=null) {
            when(node.localName) {
                "noFill" -> Unit
                "solidFill" -> {
                    val color=PptxTableStyle.solid(node,theme,placeholder)
                        ?: throw java.io.IOException("Missing slide background color")
                    canvas.drawColor(color)
                }
                "gradFill","pattFill" -> {
                    val fill=if(node.localName=="gradFill") {
                        PptxTablePaint.parseGradientChain(listOf(PptxTableStyle.Fill(node,placeholder)),theme)
                    } else {
                        // Match the slide's physical coordinate scale, rather
                        // than keeping a fixed device-pixel pattern period.
                        val points=slide.slideShow.pageSize.width.toFloat()
                        PptxTablePaint.patternChain(listOf(PptxTableStyle.Fill(node,placeholder)),theme,width/points)
                    }
                    PptxTablePaint.withShader(rect,fill,canvas=canvas) { shader ->
                        val p=Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            style=Paint.Style.FILL
                            this.shader=shader ?: throw java.io.IOException("Missing background shader")
                        }
                        canvas.drawRect(rect,p)
                    }
                }
                else -> throw java.io.IOException("Unsupported slide background fill: "+node.localName)
            }
        }
        for(sheet in sheets) {
            val cSld=one(sheet.xmlObject.domNode,"cSld",presNs) ?: continue
            val bg=one(cSld,"bg",presNs) ?: continue
            val bgPr=one(bg,"bgPr",presNs)
            val bgRef=one(bg,"bgRef",drawingNs) ?: one(bg,"bgRef",presNs)
            if(bgPr!=null && bgRef!=null) throw java.io.IOException("Ambiguous slide background")
            if(bgPr!=null) {
                PptxPictureRenderer.reference(bg)?.let { reference ->
                    val bytes=PptxPictureRenderer.read(sheet,reference,checkpoint)
                    PptxPictureRenderer.draw(canvas,bytes,reference.crop,rect)
                    return
                }
                val direct=PptxTableStyle.directFill(bgPr)
                    ?: throw java.io.IOException("Missing explicit slide background fill")
                renderBackground(direct)
                return
            }
            if(bgRef!=null) {
                val idx=attr(bgRef,"idx")?.toIntOrNull()
                    ?: throw java.io.IOException("Invalid slide background style index")
                if(idx==0 || idx==1000) return
                val phColor=children(bgRef,drawingNs).singleOrNull()?.let { PptxTableStyle.colorNode(it,theme) }
                val entry=fLookup(idx) ?: throw java.io.IOException("Unresolved slide background style")
                renderBackground(entry,phColor)
                return
            }
        }
    }

    private fun masterTextStyleNode(slide: XSLFSlide, phType: String?): Node? {
        val masterDom = slide.slideLayout?.slideMaster?.xmlObject?.domNode ?: return null
        val txStyles = one(masterDom, "txStyles", presNs) ?: return null
        val tag = when (phType) {
            null -> "otherStyle"
            "title", "ctrTitle" -> "titleStyle"
            else -> "bodyStyle"
        }
        return one(txStyles, tag, presNs)
    }

    private fun listStyleLevelNodes(listStyle: Node?, level: Int): List<Node> {
        if (listStyle == null) return emptyList()
        val lvlTag = "lvl${level.coerceIn(0, 8) + 1}pPr"
        return listOfNotNull(one(listStyle, lvlTag, drawingNs), one(listStyle, "defPPr", drawingNs))
    }

    internal data class TextInheritanceContext(
        val chain: InheritanceChain,
        val pPrChainsByLevel: Array<List<Node>>,
        val masterStylePPrs: (Int) -> List<Node>,
        val fontScheme: org.openxmlformats.schemas.drawingml.x2006.main.CTFontScheme?,
        val styleFontRefIdx: String?,
        val styleFontRefColor: Int?
    )

    internal fun textContext(
        shape: XSLFTextShape,
        slide: XSLFSlide,
        presDefaultTextStyle: Node?,
        theme: (String) -> Int?
    ): TextInheritanceContext {
        val isTableCell = shape is org.apache.poi.xslf.usermodel.XSLFTableCell
        val chain = chainFor(shape, slide)
        val masterStyle = if (isTableCell) null else masterTextStyleNode(slide, chain.placeholderType)
        val listStyles = chain.nodes.mapNotNull { node ->
            val txBody = one(node, "txBody", presNs) ?: one(node, "txBody", drawingNs)
            one(txBody, "lstStyle", drawingNs)
        }
        var fontRefIdx: String? = null
        var fontRefColor: Int? = null
        for (node in chain.nodes) {
            val style = one(node, "style", presNs) ?: continue
            val fontRef = one(style, "fontRef", drawingNs) ?: continue
            fontRefIdx = attr(fontRef, "idx")?.takeIf { it in setOf("major", "minor", "none") }
            fontRefColor = children(fontRef, drawingNs).firstOrNull()
                ?.let { runCatching { PptxTableStyle.colorNode(it, theme) }.getOrNull() }
            break
        }
        val byLevel = Array(9) { lvl ->
            buildList {
                for (ls in listStyles) addAll(listStyleLevelNodes(ls, lvl))
                addAll(listStyleLevelNodes(masterStyle, lvl))
                if (!isTableCell) addAll(listStyleLevelNodes(presDefaultTextStyle, lvl))
            }
        }
        return TextInheritanceContext(
            chain, byLevel,
            { lvl -> byLevel[lvl.coerceIn(0, 8)] },
            slide.theme?.xmlObject?.themeElements?.fontScheme,
            fontRefIdx, fontRefColor
        )
    }

    private fun toggle(raw: String?): Boolean? = when (raw) {
        null -> null
        "1", "true", "on" -> true
        "0", "false", "off" -> false
        else -> null
    }

    private fun resolveFontToken(
        raw: String?,
        fontScheme: org.openxmlformats.schemas.drawingml.x2006.main.CTFontScheme?
    ): String? {
        if (raw.isNullOrBlank()) return null
        return when (raw) {
            "+mj-lt" -> fontScheme?.majorFont?.latin?.typeface?.takeIf { it.isNotBlank() }
            "+mn-lt" -> fontScheme?.minorFont?.latin?.typeface?.takeIf { it.isNotBlank() }
            "+mj-ea" -> fontScheme?.majorFont?.ea?.typeface?.takeIf { it.isNotBlank() }
            "+mn-ea" -> fontScheme?.minorFont?.ea?.typeface?.takeIf { it.isNotBlank() }
            "+mj-cs" -> fontScheme?.majorFont?.cs?.typeface?.takeIf { it.isNotBlank() }
            "+mn-cs" -> fontScheme?.minorFont?.cs?.typeface?.takeIf { it.isNotBlank() }
            else -> if (raw.startsWith("+")) null else raw
        }
    }

    internal data class ScriptRun(val text: String,val slot: String)
    /** DrawingML keeps separate Latin, East Asian and complex-script fonts.
     * Keep combining marks and join controls attached to the preceding run. */
    internal fun scriptRuns(text: String): List<ScriptRun> {
        if(text.isEmpty()) return listOf(ScriptRun("","latin"))
        fun slot(cp: Int): String?=when(Character.UnicodeScript.of(cp)) {
            Character.UnicodeScript.COMMON,Character.UnicodeScript.INHERITED,Character.UnicodeScript.UNKNOWN -> null
            Character.UnicodeScript.HAN,Character.UnicodeScript.HIRAGANA,Character.UnicodeScript.KATAKANA,
            Character.UnicodeScript.HANGUL,Character.UnicodeScript.BOPOMOFO,Character.UnicodeScript.YI -> "ea"
            Character.UnicodeScript.ARABIC,Character.UnicodeScript.HEBREW,Character.UnicodeScript.MONGOLIAN,
            Character.UnicodeScript.DEVANAGARI,Character.UnicodeScript.BENGALI,Character.UnicodeScript.GUJARATI,
            Character.UnicodeScript.GURMUKHI,Character.UnicodeScript.TAMIL,Character.UnicodeScript.TELUGU,
            Character.UnicodeScript.KANNADA,Character.UnicodeScript.MALAYALAM,Character.UnicodeScript.THAI,
            Character.UnicodeScript.LAO,Character.UnicodeScript.KHMER,Character.UnicodeScript.MYANMAR,
            Character.UnicodeScript.TIBETAN,Character.UnicodeScript.SINHALA -> "cs"
            else -> "latin"
        }
        val result=mutableListOf<ScriptRun>()
        var start=0;var index=0;var current: String?=null
        while(index<text.length) {
            val cp=text.codePointAt(index)
            val next=slot(cp)
            if(next!=null && current!=null && next!=current) {
                result.add(ScriptRun(text.substring(start,index),current))
                start=index
            }
            if(next!=null) current=next
            index+=Character.charCount(cp)
        }
        result.add(ScriptRun(text.substring(start),current ?: "latin"))
        return result
    }

    internal data class ResolvedRun(
        val color: Int,
        val sizePt: Float,
        val family: String?,
        val bold: Boolean,
        val italic: Boolean,
        val underline: Boolean,
        val strike: Boolean,
        val superscript: Boolean,
        val subscript: Boolean
    )

    internal fun resolveRunStyle(
        ctx: TextInheritanceContext,
        paragraph: XSLFTextParagraph,
        run: XSLFTextRun,
        level: Int,
        defaultSize: Float,
        defaultColor: Int,
        theme: (String) -> Int?,
        tableColorOverride: Int? = null,
        tableBoldOverride: Boolean? = null,
        tableItalicOverride: Boolean? = null,
        tableFontRefOverride: String? = null,
        fontSlot: String = "latin"
    ): ResolvedRun {
        val pNode = paragraph.xmlObject.domNode
        val rNode = run.xmlObject.domNode
        val directRPr = one(rNode, "rPr", drawingNs)
        val paraDefRPr = one(one(pNode, "pPr", drawingNs), "defRPr", drawingNs)
        val inheritedDefRPrs = ctx.masterStylePPrs(level).mapNotNull { one(it, "defRPr", drawingNs) }
        val rPrChain = listOfNotNull(directRPr, paraDefRPr) + inheritedDefRPrs

        val color = tableColorOverride ?: run {
            var resolved: Int? = null
            for (rPr in rPrChain) {
                val directFill = runCatching { PptxTableStyle.directFill(rPr) }.getOrNull()
                if (directFill != null) {
                    resolved = if (directFill.localName == "noFill") 0
                    else runCatching { PptxTableStyle.solid(directFill, theme) }.getOrNull()
                    if (resolved != null) break
                }
            }
            resolved ?: ctx.styleFontRefColor ?: defaultColor
        }

        val sizePt = rPrChain.firstNotNullOfOrNull { rPr ->
            attr(rPr, "sz")?.toFloatOrNull()?.takeIf { it.isFinite() && it > 0f }?.div(100f)
        } ?: run.fontSize?.toFloat() ?: defaultSize

        val bold = tableBoldOverride ?: rPrChain.firstNotNullOfOrNull { toggle(attr(it, "b")) } ?: run.isBold
        val italic = tableItalicOverride ?: rPrChain.firstNotNullOfOrNull { toggle(attr(it, "i")) } ?: run.isItalic
        val underline = rPrChain.firstNotNullOfOrNull { attr(it, "u") }?.let { it != "none" } ?: run.isUnderlined
        val strike = rPrChain.firstNotNullOfOrNull { attr(it, "strike") }?.let { it != "noStrike" } ?: run.isStrikethrough
        val baselineVal = rPrChain.firstNotNullOfOrNull { attr(it, "baseline")?.toIntOrNull() }
        val superscript = baselineVal?.let { it > 0 } ?: run.isSuperscript
        val subscript = baselineVal?.let { it < 0 } ?: run.isSubscript

        require(fontSlot in setOf("latin","ea","cs"))
        val directFamily = rPrChain.firstNotNullOfOrNull { rPr ->
            val raw=attr(one(rPr,fontSlot,drawingNs),"typeface")
            resolveFontToken(raw,ctx.fontScheme)
        }
        fun themeFamily(major: Boolean): String? {
            val fonts=if(major) ctx.fontScheme?.majorFont else ctx.fontScheme?.minorFont
            return when(fontSlot) {
                "ea" -> fonts?.ea?.typeface
                "cs" -> fonts?.cs?.typeface
                else -> fonts?.latin?.typeface
            }?.takeIf { it.isNotBlank() }
        }
        val refKind=tableFontRefOverride ?: ctx.styleFontRefIdx
        val refFamily=when(refKind) {
            "major" -> themeFamily(true)
            "minor" -> themeFamily(false)
            else -> null
        }
        val fallbackThemeFamily=themeFamily(ctx.chain.placeholderType in setOf("title","ctrTitle"))
        val family=directFamily ?: refFamily ?:
            (if(fontSlot=="latin") run.fontFamily?.takeUnless { it.startsWith("+") } else null) ?:
            fallbackThemeFamily

        return ResolvedRun(color, sizePt, family, bold, italic, underline, strike, superscript, subscript)
    }

    internal data class ResolvedParagraph(
        val alignment: String,
        val leftMarginPt: Float,
        val rightMarginPt: Float,
        val indentPt: Float,
        val spaceBefore: Double?,
        val spaceAfter: Double?,
        val lineSpacing: Double?
    )

    private fun parseSpacing(spcNode: Node?): Double? {
        if (spcNode == null) return null
        one(spcNode, "spcPct", drawingNs)?.let { pct ->
            attr(pct, "val")?.toDoubleOrNull()?.let { return it / 1000.0 }
        }
        one(spcNode, "spcPts", drawingNs)?.let { pts ->
            attr(pts, "val")?.toDoubleOrNull()?.let { return -it / 100.0 }
        }
        return null
    }

    internal fun resolveParagraph(
        ctx: TextInheritanceContext,
        paragraph: XSLFTextParagraph,
        level: Int
    ): ResolvedParagraph {
        val pPr = one(paragraph.xmlObject.domNode, "pPr", drawingNs)
        val chain = listOfNotNull(pPr) + ctx.masterStylePPrs(level)
        val algnRaw = chain.firstNotNullOfOrNull { attr(it, "algn") }
        val alignment = when (algnRaw) {
            "l" -> "LEFT"
            "ctr" -> "CENTER"
            "r" -> "RIGHT"
            "just", "justLow", "dist", "thaiDist" -> "JUSTIFY"
            else -> paragraph.textAlign?.name ?: "LEFT"
        }
        val marL = chain.firstNotNullOfOrNull { attr(it, "marL")?.toDoubleOrNull() }?.div(12700.0)?.toFloat()
            ?: paragraph.leftMargin?.toFloat() ?: 0f
        val marR = chain.firstNotNullOfOrNull { attr(it, "marR")?.toDoubleOrNull() }?.div(12700.0)?.toFloat()
            ?: paragraph.rightMargin?.toFloat() ?: 0f
        val indent = chain.firstNotNullOfOrNull { attr(it, "indent")?.toDoubleOrNull() }?.div(12700.0)?.toFloat()
            ?: paragraph.indent?.toFloat() ?: 0f
        val spcBef = chain.firstNotNullOfOrNull { parseSpacing(one(it, "spcBef", drawingNs)) }
            ?: paragraph.spaceBefore
        val spcAft = chain.firstNotNullOfOrNull { parseSpacing(one(it, "spcAft", drawingNs)) }
            ?: paragraph.spaceAfter
        val lnSpc = chain.firstNotNullOfOrNull { parseSpacing(one(it, "lnSpc", drawingNs)) }
            ?: paragraph.lineSpacing
        return ResolvedParagraph(alignment, marL, marR, indent, spcBef, spcAft, lnSpc)
    }

    internal fun bodyInsetsAndAnchor(
        shape: XSLFTextShape,
        slide: XSLFSlide
    ): Triple<FloatArray, String, Boolean> {
        if (shape is org.apache.poi.xslf.usermodel.XSLFTableCell) {
            val insets = floatArrayOf(
                shape.leftInset.toFloat(),
                shape.topInset.toFloat(),
                shape.rightInset.toFloat(),
                shape.bottomInset.toFloat()
            )
            return Triple(insets, shape.verticalAlignment?.name ?: "TOP", false)
        }
        val chain = chainFor(shape, slide)
        val bodies = chain.nodes.mapNotNull {
            one(one(it, "txBody", presNs) ?: one(it, "txBody", drawingNs), "bodyPr", drawingNs)
        }
        fun inset(attrName: String, fallback: Float): Float =
            bodies.firstNotNullOfOrNull { attr(it, attrName)?.toDoubleOrNull() }?.div(12700.0)?.toFloat()
                ?: fallback
        val insets = floatArrayOf(
            inset("lIns", shape.leftInset.toFloat()),
            inset("tIns", shape.topInset.toFloat()),
            inset("rIns", shape.rightInset.toFloat()),
            inset("bIns", shape.bottomInset.toFloat())
        )
        val anchor = when (bodies.firstNotNullOfOrNull { attr(it, "anchor") }) {
            "t" -> "TOP"
            "ctr" -> "MIDDLE"
            "b" -> "BOTTOM"
            "just" -> "JUSTIFIED"
            "dist" -> "DISTRIBUTED"
            else -> shape.verticalAlignment?.name ?: "TOP"
        }
        val anchorCtr = bodies.firstNotNullOfOrNull { toggle(attr(it, "anchorCtr")) } ?: false
        return Triple(insets, anchor, anchorCtr)
    }

    internal fun safeDefaultTextStyleNode(ppt: org.apache.poi.xslf.usermodel.XMLSlideShow): Node? {
        val ctPres = runCatching { ppt.ctPresentation.domNode }.getOrNull() ?: return null
        return one(ctPres, "defaultTextStyle", presNs)
    }
}
