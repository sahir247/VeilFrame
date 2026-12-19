package com.veilframe.app.pdf.operations

import org.w3c.dom.Node
import java.io.IOException
import kotlin.math.roundToInt

/** DrawingML table styles are a property cascade, not a single winning region.
 * MS-OI29500 2.1.1265 specifies the region application order.
 */
internal object PptxTableStyle {
    private val ns=setOf("http://schemas.openxmlformats.org/drawingml/2006/main",
        "http://purl.oclc.org/ooxml/drawingml/main")
    internal fun children(node: Node): List<Node> {
        val out=mutableListOf<Node>()
        var c=node.firstChild
        while(c!=null) {
            if(c.nodeType==Node.ELEMENT_NODE && c.namespaceURI in ns) {
                require(out.size<4096) { "Table style node budget exceeded" }
                out.add(c)
            }
            c=c.nextSibling
        }
        return out
    }
    internal fun one(n: Node?,name: String): Node? {
        val matches=n?.let { children(it).filter { child -> child.localName==name } }.orEmpty()
        require(matches.size<=1) { "Ambiguous table style property: "+name }
        return matches.singleOrNull()
    }
    internal fun attr(n: Node?,name: String)=n?.attributes?.getNamedItem(name)?.nodeValue
    private fun value(n: Node): String {
        val s=StringBuilder()
        var c=n.firstChild
        while(c!=null) {
            if(c.nodeType==Node.TEXT_NODE || c.nodeType==Node.CDATA_SECTION_NODE) s.append(c.nodeValue)
            else if(c.nodeType==Node.ELEMENT_NODE) throw IOException("Invalid table style identifier")
            require(s.length<=128)
            c=c.nextSibling
        }
        return s.toString().trim()
    }
    data class Flags(val firstRow: Boolean=false,val lastRow: Boolean=false,
        val firstCol: Boolean=false,val lastCol: Boolean=false,
        val bandRow: Boolean=false,val bandCol: Boolean=false,val rtl: Boolean=false)
    fun flags(props: Node?): Flags {
        fun flag(name: String)=when(attr(props,name)) {
            null,"0","false","off" -> false
            "1","true","on" -> true
            else -> throw IOException("Invalid table style toggle: "+name)
        }
        return Flags(flag("firstRow"),flag("lastRow"),flag("firstCol"),flag("lastCol"),flag("bandRow"),flag("bandCol"),flag("rtl"))
    }
    internal fun regions(row: Int,col: Int,rows: Int,cols: Int,f: Flags): List<String> {
        require(row in 0 until rows && col in 0 until cols)
        val top=f.firstRow && row==0; val bottom=f.lastRow && row==rows-1
        val left=f.firstCol && col==0; val right=f.lastCol && col==cols-1
        return buildList {
            add("wholeTbl")
            if(f.bandRow && !top && !bottom) add(if((row-(if(f.firstRow) 1 else 0))%2==0) "band1H" else "band2H")
            if(f.bandCol && !left && !right) add(if((col-(if(f.firstCol) 1 else 0))%2==0) "band1V" else "band2V")
            if(right) add("lastCol")
            if(left) add("firstCol")
            if(bottom) add("lastRow")
            if(bottom && right) add(if(f.rtl) "swCell" else "seCell")
            if(bottom && left) add(if(f.rtl) "seCell" else "swCell")
            if(top) add("firstRow")
            if(top && right) add(if(f.rtl) "nwCell" else "neCell")
            if(top && left) add(if(f.rtl) "neCell" else "nwCell")
        }
    }

    fun select(props: Node?,styleList: Node?): Node? {
        val inline=one(props,"tableStyle")
        val ref=one(props,"tableStyleId")
        require(inline==null || ref==null) { "Ambiguous table style identity" }
        if(inline!=null) return inline
        val id=ref?.let(::value) ?: attr(styleList,"def") ?: return null
        require(id.matches(Regex("\\{[0-9A-Fa-f]{8}(-[0-9A-Fa-f]{4}){3}-[0-9A-Fa-f]{12}\\}"))) { "Invalid table style ID" }
        val styles=styleList?.let { children(it).filter { child -> child.localName=="tblStyle" &&
            attr(child,"styleId").equals(id,ignoreCase=true) } }.orEmpty()
        if(styles.size>1) throw IOException("Ambiguous PowerPoint table style: "+id)
        return styles.singleOrNull() ?: PptxBuiltInTableStyles.find(id)
            ?: throw IOException("Missing PowerPoint table style: "+id)
    }

    internal fun priority(name: String): Int = listOf("wholeTbl","band1H","band2H","band1V","band2V",
        "lastCol","firstCol","lastRow","seCell","swCell","firstRow","neCell","nwCell").indexOf(name)+1

    data class Region(val name: String,val cell: Node?,val text: Node?)
    fun layers(style: Node?,row: Int,col: Int,rows: Int,cols: Int,f: Flags): List<Region> =
        regions(row,col,rows,cols,f).mapNotNull { name ->
            one(style,name)?.let { Region(name,one(it,"tcStyle"),one(it,"tcTxStyle")) }
        }

    private val fillNames=setOf("solidFill","noFill","gradFill","pattFill","blipFill","grpFill")
    fun directFill(n: Node?): Node? {
        val fills=n?.let { children(it).filter { child -> child.localName in fillNames } }.orEmpty()
        require(fills.size<=1) { "Ambiguous table style fill" }
        return fills.singleOrNull()
    }
    internal fun colorNode(n: Node,theme: (String)->Int?,placeholder: Int?=null): Int {
        if(n.namespaceURI !in ns) throw IOException("Invalid DrawingML color namespace")
        var child=n.firstChild
        while(child!=null) {
            if(child.nodeType==Node.ELEMENT_NODE && child.namespaceURI !in ns)
                throw IOException("Invalid DrawingML color transform namespace")
            child=child.nextSibling
        }
        val raw=attr(n,"val").orEmpty()
        fun fraction(rawValue: String): Double {
            val v=if(rawValue.endsWith("%")) rawValue.dropLast(1).toDoubleOrNull()?.div(100)
                else rawValue.toLongOrNull()?.toDouble()?.div(100000)
            if(v==null || !v.isFinite()) throw IOException("Invalid DrawingML percentage")
            return v
        }
        fun angle(rawValue: String): Double =
            rawValue.toLongOrNull()?.toDouble()?.div(60000)
                ?: throw IOException("Invalid DrawingML angle")
        val base=when(n.localName) {
            "srgbClr" -> if(raw.matches(Regex("[0-9A-Fa-f]{6}"))) raw.toInt(16) or 0xff000000.toInt()
                else throw IOException("Invalid table style RGB")
            "sysClr" -> attr(n,"lastClr")?.takeIf { it.matches(Regex("[0-9A-Fa-f]{6}")) }?.let {
                it.toInt(16) or 0xff000000.toInt()
            } ?: throw IOException("Missing saved system color")
            "scrgbClr" -> {
                fun channel(name: String): Int {
                    val rawValue=attr(n,name) ?: throw IOException("Missing scRGB component")
                    val v=if(rawValue.endsWith("%")) rawValue.dropLast(1).toDoubleOrNull()?.div(100)
                        else rawValue.toLongOrNull()?.toDouble()?.div(100000)
                    require(v!=null && v.isFinite() && v in 0.0..1.0)
                    val srgb=if(v<=0.0031308) v*12.92 else 1.055*Math.pow(v,1.0/2.4)-0.055
                    return (srgb*255).roundToInt()
                }
                0xff000000.toInt() or (channel("r") shl 16) or (channel("g") shl 8) or channel("b")
            }
            "hslClr" -> {
                val h=angle(attr(n,"hue") ?: throw IOException("Missing HSL hue"))
                val saturation=fraction(attr(n,"sat") ?: throw IOException("Missing HSL saturation"))
                val lightness=fraction(attr(n,"lum") ?: throw IOException("Missing HSL luminance"))
                require(h in 0.0..360.0 && saturation in 0.0..1.0 && lightness in 0.0..1.0)
                val rgb=DrawingMlColorMath.fromHsl(h,saturation,lightness)
                0xff000000.toInt() or ((rgb[0]*255).roundToInt() shl 16) or
                    ((rgb[1]*255).roundToInt() shl 8) or (rgb[2]*255).roundToInt()
            }
            "prstClr" -> DrawingMlPresetColors.resolve(raw)
            "schemeClr" -> (if(raw=="phClr") placeholder else theme(raw))
                ?: throw IOException("Unresolved table theme color: "+raw)
            else -> throw IOException("Unsupported table style color: "+n.localName)
        }
        var alpha=(base ushr 24)/255.0
        var rgb=doubleArrayOf(((base ushr 16) and 255)/255.0,((base ushr 8) and 255)/255.0,(base and 255)/255.0)
        for(effect in children(n)) {
            val v=attr(effect,"val") ?: throw IOException("Missing table color transform value")
            if(effect.localName in setOf("hue","hueOff")) {
                val degrees=angle(v)
                require(degrees in -360.0..360.0 && (effect.localName!="hue" || degrees>=0))
                rgb=DrawingMlColorMath.hue(rgb) { if(effect.localName=="hue") degrees else it+degrees }
                continue
            }
            val fraction=fraction(v)
            require(fraction in -1.0..10.0) { "Invalid table color transform" }
            when(effect.localName) {
                "alpha" -> { require(fraction in 0.0..1.0); alpha=fraction }
                "alphaMod" -> { require(fraction>=0.0); alpha*=fraction }
                "alphaOff" -> alpha+=fraction
                "tint" -> { require(fraction in 0.0..1.0); rgb=rgb.map { 1-(1-it)*fraction }.toDoubleArray() }
                "shade" -> { require(fraction in 0.0..1.0); rgb=rgb.map { it*fraction }.toDoubleArray() }
                "lumMod" -> { require(fraction>=0.0); rgb=DrawingMlColorMath.lightness(rgb) { it*fraction } }
                "lumOff" -> { require(fraction in 0.0..1.0); rgb=DrawingMlColorMath.lightness(rgb) { it+fraction } }
                "satMod" -> { require(fraction>=0.0);rgb=DrawingMlColorMath.saturation(rgb) { it*fraction } }
                "satOff" -> { require(fraction in -1.0..1.0);rgb=DrawingMlColorMath.saturation(rgb) { it+fraction } }
                "sat" -> { require(fraction in 0.0..1.0);rgb=DrawingMlColorMath.saturation(rgb) { fraction } }
                "lum" -> { require(fraction in 0.0..1.0);rgb=DrawingMlColorMath.lightness(rgb) { fraction } }
                "hueMod" -> { require(fraction>=0.0);rgb=DrawingMlColorMath.hue(rgb) { it*fraction } }
                "red","green","blue","redMod","greenMod","blueMod","redOff","greenOff","blueOff" -> {
                    val channel=when {
                        effect.localName.startsWith("red") -> 0
                        effect.localName.startsWith("green") -> 1
                        else -> 2
                    }
                    rgb[channel]=when {
                        effect.localName.endsWith("Mod") -> { require(fraction>=0);rgb[channel]*fraction }
                        effect.localName.endsWith("Off") -> { require(fraction in -1.0..1.0);rgb[channel]+fraction }
                        else -> { require(fraction in 0.0..1.0);fraction }
                    }.coerceIn(0.0,1.0)
                }
                else -> throw IOException("Unsupported table color transform: "+effect.localName)
            }
            alpha=alpha.coerceIn(0.0,1.0)
        }
        fun byte(x: Double)=(x.coerceIn(0.0,1.0)*255).roundToInt()
        return (byte(alpha) shl 24) or (byte(rgb[0]) shl 16) or (byte(rgb[1]) shl 8) or byte(rgb[2])
    }
    /** Resolve the actual slide/layout/master color map, not an invented fallback palette. */
    fun themeColors(theme: Node?,slide: Node?,layout: Node?,master: Node?): Map<String,Int> {
        val pres=setOf("http://schemas.openxmlformats.org/presentationml/2006/main",
            "http://purl.oclc.org/ooxml/presentationml/main")
        fun pChild(n: Node?,name: String): Node? {
            var result: Node?=null
            var c=n?.firstChild
            while(c!=null) {
                if(c.localName==name && c.namespaceURI in pres) {
                    require(result==null) { "Ambiguous color mapping" }
                    result=c
                }
                c=c.nextSibling
            }
            return result
        }
        fun override(n: Node?)=one(pChild(n,"clrMapOvr"),"overrideClrMapping")
        val mapping=override(slide) ?: override(layout) ?: pChild(master,"clrMap")
        val scheme=one(one(theme,"themeElements"),"clrScheme") ?: return emptyMap()
        val base=children(scheme).associate { entry ->
            entry.localName to colorNode(children(entry).singleOrNull()
                ?: throw IOException("Invalid theme scheme color"),{ null })
        }
        val defaults=mapOf("bg1" to "lt1","bg2" to "lt2","tx1" to "dk1","tx2" to "dk2")
        val keys=defaults.keys+listOf("accent1","accent2","accent3","accent4","accent5","accent6","hlink","folHlink")
        val result=base.toMutableMap()
        for(key in keys) {
            val name=attr(mapping,key) ?: defaults[key] ?: key
            base[name]?.let { result[key]=it }
        }
        return result
    }

    fun solid(fill: Node,theme: (String)->Int?,placeholder: Int?=null): Int? {
        if(fill.localName=="noFill") return null
        if(fill.localName!="solidFill") throw IOException("Unsupported non-solid table style fill")
        val color=children(fill).singleOrNull() ?: throw IOException("Missing table solid color")
        return colorNode(color,theme,placeholder)
    }
    data class Fill(val node: Node,val placeholder: Int?=null)
    private fun reference(ref: Node,lookup: (Int)->Node?,theme: (String)->Int?): Fill {
        val index=attr(ref,"idx")?.toIntOrNull() ?: throw IOException("Invalid table theme style index")
        require(index in 0..9999)
        if(index==0 || (ref.localName=="fillRef" && index==1000)) {
            // Explicit no style, not absence. Use an isolated DOM element so
            // the inherited cascade cannot mistake it for an unspecified fill.
            val doc=javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument()
            val noFill=doc.createElementNS(ns.first(),"a:noFill")
            if(ref.localName=="lnRef") {
                val line=doc.createElementNS(ns.first(),"a:ln")
                line.appendChild(noFill)
                return Fill(line)
            }
            return Fill(noFill)
        }
        val node=lookup(index) ?: throw IOException("Unresolved table theme style index: "+index)
        val ph=children(ref).singleOrNull()?.let { colorNode(it,theme) }
        return Fill(node,ph)
    }
    fun inheritedFill(n: Node?,lookup: (Int)->Node?,theme: (String)->Int?): Fill? {
        val local=one(n,"fill")
        val ref=one(n,"fillRef")
        require(local==null || ref==null) { "Ambiguous inherited table fill" }
        if(local!=null) return directFill(local)?.let { Fill(it) }
            ?: throw IOException("Empty inherited table fill")
        return ref?.let { reference(it,lookup,theme) }
    }
    data class Border(val node: Node,val placeholder: Int?=null)
    fun inheritedBorder(wrapper: Node,lookup: (Int)->Node?,theme: (String)->Int?): Border? {
        val line=one(wrapper,"ln")
        val ref=one(wrapper,"lnRef")
        require(line==null || ref==null) { "Ambiguous inherited table border" }
        if(line!=null) return Border(line)
        return ref?.let { reference(it,lookup,theme) }?.let { Border(it.node,it.placeholder) }
    }

    data class TextStyle(val color: Int?=null,val bold: Boolean?=null,val italic: Boolean?=null,
        val fontRef: String?=null)
    private fun toggle(raw: String?): Boolean? = when(raw) {
        null,"def" -> null
        "on","1","true" -> true
        "off","0","false" -> false
        else -> throw IOException("Invalid table text toggle")
    }
    fun textStyle(layers: List<Region>,theme: (String)->Int?): TextStyle {
        var result=TextStyle()
        for(layer in layers) {
            val n=layer.text ?: continue
            val fontRef=one(n,"fontRef")
            val ph=fontRef?.let { children(it).singleOrNull() }?.let { colorNode(it,theme) }
            val color=children(n).filter { it.localName in setOf("srgbClr","schemeClr","scrgbClr","prstClr","sysClr","hslClr") }
            require(color.size<=1) { "Ambiguous table text color" }
            val font=attr(fontRef,"idx")
            require(font in setOf(null,"major","minor","none")) { "Invalid table font reference" }
            result=TextStyle(color.singleOrNull()?.let { colorNode(it,theme,ph) } ?: ph ?: result.color,
                toggle(attr(n,"b")) ?: result.bold,toggle(attr(n,"i")) ?: result.italic,font ?: result.fontRef)
        }
        return result
    }
    fun runStyle(style: TextStyle,paragraph: Node?,run: Node?,theme: (String)->Int?): TextStyle {
        var result=style
        for(n in listOfNotNull(one(one(paragraph,"pPr"),"defRPr"),one(run,"rPr"))) {
            val fill=directFill(n)
            result=result.copy(color=if(fill!=null) solid(fill,theme) ?: 0 else result.color,
                bold=toggle(attr(n,"b")) ?: result.bold,italic=toggle(attr(n,"i")) ?: result.italic)
        }
        return result
    }

    /** Side roles depend on the region's perimeter, not the individual cell.
     * For banding, each stripe is one row/column thick.
     */
    fun borderRole(region: String,edge: String,row: Int,col: Int,rows: Int,cols: Int,
        f: Flags): String {
        val r0=when(region) { "firstRow","neCell","nwCell" -> 0
            "lastRow","seCell","swCell" -> rows-1
            "band1H","band2H" -> row
            else -> 0 }
        val r1=when(region) { "firstRow","neCell","nwCell" -> 0
            "lastRow","seCell","swCell" -> rows-1
            "band1H","band2H" -> row
            else -> rows-1 }
        val c0=when(region) { "firstCol" -> if(f.rtl) cols-1 else 0
            "lastCol" -> if(f.rtl) 0 else cols-1
            "nwCell","swCell" -> 0
            "neCell","seCell" -> cols-1
            "band1V","band2V" -> col
            else -> 0 }
        val c1=when(region) { "firstCol" -> if(f.rtl) cols-1 else 0
            "lastCol" -> if(f.rtl) 0 else cols-1
            "nwCell","swCell" -> 0
            "neCell","seCell" -> cols-1
            "band1V","band2V" -> col
            else -> cols-1 }
        return when(edge) {
            "lnL" -> if(col==c0) "left" else "insideV"
            "lnR" -> if(col==c1) "right" else "insideV"
            "lnT" -> if(row==r0) "top" else "insideH"
            "lnB" -> if(row==r1) "bottom" else "insideH"
            "lnTlToBr" -> "tl2br"
            "lnBlToTr" -> "tr2bl"
            else -> throw IOException("Unknown table border side")
        }
    }
}
