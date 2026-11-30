package com.veilframe.app.pdf.operations

import java.math.BigDecimal

internal object XlsxConditionalFormatting {
    data class Delta(val bold: Boolean? = null, val italic: Boolean? = null,
        val textRgb: Int? = null, val fillRgb: Int? = null)
    data class Rule(val priority: Int, val stop: Boolean,
        val ranges: List<OpenXmlDocumentParser.CellRangeAddress>, val operator: String,
        val operands: List<BigDecimal>, val delta: Delta?, val literalText: String? = null,
        val scale: ColorScale? = null,
        val bar: DataBar? = null, val icons: IconSet? = null,
        val expression: Expression? = null, val rank: Rank? = null, val average: Average? = null)
    data class ScaleStop(val type: String, val value: BigDecimal?, val rgb: Int,
        val inclusive: Boolean = true)
    data class NumericExtent(val minimum: BigDecimal, val maximum: BigDecimal,
        val percentileSamples: List<BigDecimal> = emptyList()) {
        fun include(value: BigDecimal) = NumericExtent(minOf(minimum, value), maxOf(maximum, value))
        fun withPercentiles(values: List<BigDecimal>): NumericExtent =
            copy(percentileSamples = values.sorted())

        // The sorted range is finalized once, before evaluating any numeric
        // cell. Sum is lazy and shared for all above/below-average tests.
        val sum: BigDecimal by lazy { percentileSamples.fold(BigDecimal.ZERO,BigDecimal::add) }

        /** Inclusive rank interpolation, with duplicate saved numbers retained. */
        fun percentile(percent: BigDecimal): BigDecimal? {
            if (percentileSamples.isEmpty() || percent < BigDecimal.ZERO ||
                percent > BigDecimal("100")) return null
            if (percentileSamples.size == 1) return percentileSamples.first()
            val position = BigDecimal(percentileSamples.lastIndex).multiply(percent)
                .divide(BigDecimal("100"))
            val low = position.toInt()
            val high = (low + 1).coerceAtMost(percentileSamples.lastIndex)
            val portion = position.subtract(BigDecimal(low))
            val first = percentileSamples[low]
            return first.add(percentileSamples[high].subtract(first).multiply(portion))
        }
    }
    data class Rank(val count: Int,val percent: Boolean,val bottom: Boolean) {
        fun matches(raw: BigDecimal,extent: NumericExtent): Boolean {
            val values=extent.percentileSamples
            if(values.isEmpty()) return false
            val n=if(percent) ((values.size.toLong()*count+99)/100).toInt() else count
            val k=n.coerceIn(1,values.size)
            // Ties at the cutoff are included, not assigned arbitrarily.
            return if(bottom) raw<=values[k-1] else raw>=values[values.size-k]
        }
    }
    data class Average(val above: Boolean,val equal: Boolean) {
        fun matches(raw: BigDecimal,extent: NumericExtent): Boolean {
            val count=extent.percentileSamples.size
            if(count==0) return false
            // Compare against the exact arithmetic mean without rounding it.
            val sign=raw.multiply(BigDecimal(count)).compareTo(extent.sum)
            return if(above) sign>0 || equal && sign==0 else sign<0 || equal && sign==0
        }
    }
    data class ColorScale(val stops: List<ScaleStop>) {
        fun color(raw: BigDecimal, extent: NumericExtent): Int? {
            val span = extent.maximum.subtract(extent.minimum)
            val thresholds = stops.map { stop ->
                when (stop.type) {
                    "min" -> extent.minimum
                    "max" -> extent.maximum
                    "num" -> stop.value ?: return null
                    "percent" -> extent.minimum.add(span.multiply(stop.value ?: return null).movePointLeft(2))
                    "percentile" -> extent.percentile(stop.value ?: return null) ?: return null
                    else -> return null
                }
            }
            if (thresholds.zipWithNext().any { (a,b) -> a > b }) return null
            if (thresholds.first().compareTo(thresholds.last()) == 0) return stops.last().rgb
            if (raw <= thresholds.first()) return stops.first().rgb
            if (raw >= thresholds.last()) return stops.last().rgb
            val i = (0 until thresholds.lastIndex).first { raw <= thresholds[it+1] }
            val width = thresholds[i+1].subtract(thresholds[i])
            val ratio = if (width.signum() == 0) 1.0 else raw.subtract(thresholds[i])
                .divide(width, java.math.MathContext.DECIMAL64).toDouble().coerceIn(0.0,1.0)
            val from = stops[i].rgb; val to = stops[i+1].rgb
            fun channel(shift: Int): Int {
                val a = (from shr shift) and 255
                val b = (to shr shift) and 255
                return kotlin.math.round(a + (b-a)*ratio).toInt().coerceIn(0,255)
            }
            return (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
        }
    }

    private fun threshold(type: String, value: BigDecimal?, extent: NumericExtent): BigDecimal? {
        return when (type) {
            "min" -> extent.minimum
            "max" -> extent.maximum
            "num" -> value
            "percent" -> extent.minimum.add(extent.maximum.subtract(extent.minimum)
                .multiply(value ?: return null).movePointLeft(2))
            "percentile" -> extent.percentile(value ?: return null)
            else -> null
        }
    }

    data class DataBar(val low: ScaleStop, val high: ScaleStop, val showValue: Boolean,
        val minimumLength: Int, val maximumLength: Int, val rgb: Int,
        val appearance: SolidBarAppearance? = null) {
        fun visual(raw: BigDecimal, extent: NumericExtent): XlsxDataBarVisual? {
            val lower = threshold(low.type, low.value, extent) ?: return null
            val upper = threshold(high.type, high.value, extent) ?: return null
            if (lower > upper) return null
            appearance?.let { return it.visual(raw,lower,upper,rgb,showValue,minimumLength,maximumLength) }
            if (lower == upper) return XlsxDataBarVisual(0f, maximumLength / 100f, rgb, showValue)
            val span = upper.subtract(lower)
            val bounded = raw.max(lower).min(upper)
            fun ratio(value: BigDecimal): Float = value.divide(span,java.math.MathContext.DECIMAL64)
                .toFloat().coerceIn(0f,1f)
            val start: Float
            val end: Float
            if (lower >= BigDecimal.ZERO || upper <= BigDecimal.ZERO) {
                val fraction = if (upper <= BigDecimal.ZERO) ratio(upper.subtract(bounded))
                    else ratio(bounded.subtract(lower))
                val length = (minimumLength + (maximumLength - minimumLength)*fraction) / 100f
                start = if (upper <= BigDecimal.ZERO) 1f else 0f
                end = if (upper <= BigDecimal.ZERO) 1f-length else length
            } else {
                // Signed bars use a real zero baseline. This differs from some
                // proprietary x14 appearance extensions, which are not inferred.
                start = ratio(lower.negate())
                end = ratio(bounded.subtract(lower))
            }
            return XlsxDataBarVisual(start,end,rgb,showValue)
        }
    }

    /** x14 data bars with automatic, midpoint or no-axis geometry and length limits. */
    data class SolidBarAppearance(val negativeRgb: Int, val borderRgb: Int?, val negativeBorderRgb: Int?,
        val axisRgb: Int, val rtl: Boolean, val gradient: Boolean = false,
        val midpoint: Boolean = false, val noAxis: Boolean = false) {
        fun visual(raw: BigDecimal, lower: BigDecimal, upper: BigDecimal, rgb: Int, show: Boolean,
            minimumLength: Int = 0, maximumLength: Int = 100): XlsxDataBarVisual {
            if (noAxis) {
                // Without a zero axis, numeric order (not absolute magnitude) sets length.
                val fraction = if (lower == upper) 1f else raw.max(lower).min(upper).subtract(lower)
                    .divide(upper.subtract(lower),java.math.MathContext.DECIMAL64).toFloat().coerceIn(0f,1f)
                val length = (minimumLength + (maximumLength-minimumLength)*fraction)/100f
                val negative = raw.signum() < 0
                return XlsxDataBarVisual(if (rtl) 1f else 0f,if (rtl) 1f-length else length,
                    if (negative) negativeRgb else rgb,show,
                    if (negative) negativeBorderRgb else borderRgb,null,axisRgb,gradient)
            }
            val negativeExtent = minOf(lower,BigDecimal.ZERO).negate()
            val positiveExtent = maxOf(upper,BigDecimal.ZERO)
            val span = negativeExtent.add(positiveExtent)
            val negative = raw.signum() < 0
            val hasNegative = negativeExtent.signum() > 0
            val hasPositive = positiveExtent.signum() > 0
            fun ratio(n: BigDecimal,d: BigDecimal): Float = if (d.signum() == 0) 0f else
                n.divide(d,java.math.MathContext.DECIMAL64).toFloat().coerceIn(0f,1f)
            // Automatic: divide the available length by the relative extrema.
            // Midpoint: each side has half the available cell width.
            val baseline = if (midpoint) 0.5f else ratio(negativeExtent,span)
            val side = if (negative) baseline else 1f-baseline
            val extent = if (negative) negativeExtent else positiveExtent
            val fraction = ratio(raw.abs().min(extent),extent)
            val cap = side * maximumLength / 100f
            val floor = minOf(cap,minimumLength / 100f)
            val length = if (raw.signum() == 0 || extent.signum() == 0) 0f
                else floor+(cap-floor)*fraction
            val end = if (negative) baseline-length else baseline+length
            fun orient(x: Float) = if (rtl) 1f-x else x
            val axis = orient(baseline)
            return XlsxDataBarVisual(axis,orient(end.coerceIn(0f,1f)),
                if (negative) negativeRgb else rgb,show,
                if (negative) negativeBorderRgb else borderRgb,
                if (hasNegative && (hasPositive || midpoint)) axis else null,axisRgb,gradient)
        }
    }

    data class IconSet(val stops: List<ScaleStop>, val reverse: Boolean, val showValue: Boolean,
        val kind: String = "3TrafficLights1") {
        fun visual(raw: BigDecimal, extent: NumericExtent): XlsxIconVisual? {
            val count = if (kind.startsWith("4")) 4 else if (kind.startsWith("5")) 5 else 3
            if (stops.size != count) return null
            val values = stops.map { threshold(it.type,it.value,extent) ?: return null }
            if (values.zipWithNext().any { (left,right) -> left > right }) return null
            fun passed(index: Int): Boolean = if (stops[index].inclusive) raw >= values[index]
                else raw > values[index]
            var tier = 0
            for (index in 1 until count) if (passed(index)) tier = index
            val selected = if (reverse) count - 1 - tier else tier
            val palette = when (count) {
                4 -> intArrayOf(0xD94A3A,0xE0B63C,0xE0B63C,0x48A65E)
                5 -> intArrayOf(0xD94A3A,0xE28A44,0xE0B63C,0x98C45C,0x48A65E)
                else -> intArrayOf(0xD94A3A,0xE0B63C,0x48A65E)
            }
            val arrows = "Arrows" in kind
            val shape = when (count) {
                4 -> listOf("down","right","up-right","up")[selected]
                5 -> listOf("down","down-right","right","up-right","up")[selected]
                else -> listOf("down","right","up")[selected]
            }
            return XlsxIconVisual(if (kind.endsWith("Gray")) 0x858585 else palette[selected],
                showValue, if (arrows) shape else "circle")
        }
    }

    sealed class Expression {
        open val needsLookup: Boolean get()=false
        abstract fun evaluate(row: Int,column: Int,raw: BigDecimal?,
            lookup: (Int,Int)->BigDecimal?): Boolean?
        fun matches(row: Int,column: Int,raw: BigDecimal?,lookup: (Int,Int)->BigDecimal? = { _,_->null }): Boolean =
            evaluate(row,column,raw,lookup)==true
        data class Modulo(val rows: Boolean, val divisor: Int, val remainder: Int,
            val inverted: Boolean) : Expression() {
            override fun evaluate(row: Int,column: Int,raw: BigDecimal?,lookup: (Int,Int)->BigDecimal?): Boolean? {
                val value = if (rows) row + 1 else column + 1
                val matches = value % divisor == remainder
                return if (inverted) !matches else matches
            }
        }
        data class BooleanChain(val all: Boolean, val terms: List<Expression>) : Expression() {
            override val needsLookup get()=terms.any { it.needsLookup }
            override fun evaluate(row: Int,column: Int,raw: BigDecimal?,lookup: (Int,Int)->BigDecimal?): Boolean? {
                val values=terms.map { it.evaluate(row,column,raw,lookup) ?: return null }
                return if(all) values.all { it } else values.any { it }
            }
        }
        data class CurrentCell(val operator: String, val operand: BigDecimal) : Expression() {
            override fun evaluate(row: Int,column: Int,raw: BigDecimal?,lookup: (Int,Int)->BigDecimal?): Boolean? {
                val compare = raw?.compareTo(operand) ?: return null
                return when (operator) {
                    "=" -> compare == 0
                    "<>" -> compare != 0
                    ">" -> compare > 0
                    ">=" -> compare >= 0
                    "<" -> compare < 0
                    "<=" -> compare <= 0
                    else -> false
                }
            }
        }
        data class Ref(val row: Int,val col: Int,val fixedRow: Boolean,val fixedCol: Boolean,
            val anchorRow: Int,val anchorCol: Int) {
            fun value(r: Int,c: Int,raw: BigDecimal?,lookup: (Int,Int)->BigDecimal?): BigDecimal? {
                val targetRow=if(fixedRow) row else row+r-anchorRow
                val targetCol=if(fixedCol) col else col+c-anchorCol
                if(targetRow !in 0..1048575 || targetCol !in 0..16383) return null
                return if(targetRow==r && targetCol==c) raw else lookup(targetRow,targetCol)
            }
        }
        data class ReferenceComparison(val left: Ref,val operator: String,val constant: BigDecimal?,
            val right: Ref?): Expression() {
            override val needsLookup get()=true
            override fun evaluate(row: Int,column: Int,raw: BigDecimal?,lookup: (Int,Int)->BigDecimal?): Boolean? {
                val a=left.value(row,column,raw,lookup) ?: return null
                val b=constant ?: right?.value(row,column,raw,lookup) ?: return null
                val cmp=a.compareTo(b)
                return when(operator) {
                    "=" -> cmp==0;"<>" -> cmp!=0;">" -> cmp>0;">=" -> cmp>=0;"<" -> cmp<0;"<=" -> cmp<=0
                    else -> null
                }
            }
        }
    }

    /**
     * Bounded numeric same-sheet references only; no recalc, external links,
     * volatile functions, ranges or implicit coercion of missing/error values.
     */
    fun expression(source: String, ranges: List<OpenXmlDocumentParser.CellRangeAddress>): Expression? {
        if (source.length > 128 || ranges.size != 1) return null
        val text = source.trim().removePrefix("=").replace(Regex("\\s+"),"")
        // Only bounded AND/OR over already supported, independently validated
        // same-cell comparisons and deterministic ROW/COLUMN bands. No cross-
        // cell lookup, general Excel evaluator or short-circuit side effects.
        val conjunction = when {
            text.startsWith("AND(", ignoreCase = true) && text.endsWith(")") -> true
            text.startsWith("OR(", ignoreCase = true) && text.endsWith(")") -> false
            else -> null
        }
        if (conjunction != null) {
            val body = text.substring(if (conjunction) 4 else 3, text.length - 1)
            val terms = mutableListOf<String>()
            var depth = 0
            var start = 0
            for ((index, char) in body.withIndex()) {
                when (char) {
                    '(' -> depth++
                    ')' -> if (--depth < 0) return null
                    ',' -> if (depth == 0) {
                        terms.add(body.substring(start,index))
                        start = index + 1
                        if (terms.size > 3) return null
                    }
                }
            }
            if (depth != 0) return null
            terms.add(body.substring(start))
            if (terms.size !in 2..4 || terms.any { it.isBlank() }) return null
            val atoms = terms.map { term ->
                val atom = expression(term, ranges) ?: return null
                if (atom is Expression.BooleanChain) return null // no nested Boolean grammar
                atom
            }
            return Expression.BooleanChain(conjunction, atoms)
        }
        val modulo = Regex("""(?i)MOD\((ROW|COLUMN)\(\),([1-9][0-9]{0,2})\)(=|<>)([0-9]{1,3})""")
            .matchEntire(text)
        if (modulo != null) {
            val divisor = modulo.groupValues[2].toInt()
            val remainder = modulo.groupValues[4].toInt()
            if (remainder >= divisor) return null
            return Expression.Modulo(modulo.groupValues[1].equals("ROW",true),divisor,remainder,
                modulo.groupValues[3] == "<>")
        }
        val address="""(\$?)([A-Z]{1,3})(\$?)([1-9][0-9]{0,6})"""
        val comparison=Regex("(?i)"+address+"(>=|<=|<>|>|<|=)(.+)").matchEntire(text) ?: return null
        fun ref(m: MatchResult,offset: Int): Expression.Ref? {
            val r=m.groupValues[offset+3].toIntOrNull()?.minus(1) ?: return null
            val c=runCatching { OpenXmlDocumentParser.colRefToIndex(m.groupValues[offset+1]+"1") }.getOrNull() ?: return null
            if(r !in 0..1048575 || c !in 0..16383) return null
            return Expression.Ref(r,c,m.groupValues[offset+2].isNotEmpty(),m.groupValues[offset].isNotEmpty(),
                ranges[0].firstRow,ranges[0].firstCol)
        }
        val left=ref(comparison,1) ?: return null
        val operand=number(comparison.groupValues[6])
        val right=if(operand==null) Regex("(?i)"+address).matchEntire(comparison.groupValues[6])
            ?.let { ref(it,1) } ?: return null else null
        if(operand!=null && !left.fixedRow && !left.fixedCol && left.row==left.anchorRow && left.col==left.anchorCol)
            return Expression.CurrentCell(comparison.groupValues[5],operand)
        return Expression.ReferenceComparison(left,comparison.groupValues[5],operand,right)
    }

    val operators = setOf("equal", "notEqual", "greaterThan", "greaterThanOrEqual",
        "lessThan", "lessThanOrEqual", "between", "notBetween")
    val textOperators = setOf("containsText", "notContainsText", "beginsWith", "endsWith")
    fun number(value: String): BigDecimal? = if (value.length <= 128)
        value.toBigDecimalOrNull()?.takeIf { it.scale() in -400..400 && it.precision() <= 128 } else null

    fun apply(base: XlsxCellStyle, row: Int, col: Int, raw: BigDecimal?, rules: List<Rule>,
        textValue: String? = null, scaleExtents: Map<Int, NumericExtent> = emptyMap(),
        lookup: (Int,Int)->BigDecimal? = { _,_->null }): XlsxCellStyle {
        var bold: Boolean? = null
        var italic: Boolean? = null
        var text: Int? = null
        var fill: Int? = null
        var barVisual: XlsxDataBarVisual? = null
        var iconVisual: XlsxIconVisual? = null
        for (rule in rules) {
            if (rule.ranges.none { it.contains(row, col) }) continue
            val delta = rule.delta ?: break // unknown higher-priority condition may suppress lower rules
            val scale = rule.scale
            if (scale != null) {
                if (raw == null) continue
                val extent = scaleExtents[rule.priority] ?: continue
                val color = scale.color(raw, extent) ?: break
                if (fill == null) fill = color
                if (rule.stop) break
                continue
            }
            if (rule.bar != null || rule.icons != null) {
                if (raw == null) continue
                val extent = scaleExtents[rule.priority] ?: continue
                if (rule.bar != null && barVisual == null) {
                    barVisual = rule.bar.visual(raw,extent) ?: break
                }
                if (rule.icons != null && iconVisual == null) {
                    iconVisual = rule.icons.visual(raw,extent) ?: break
                }
                if (rule.stop) break
                continue
            }
            if(rule.rank!=null || rule.average!=null) {
                if(raw==null) continue
                val extent=scaleExtents[rule.priority] ?: break
                val matches=rule.rank?.matches(raw,extent) ?: requireNotNull(rule.average).matches(raw,extent)
                if(!matches) continue
                if(bold==null) bold=delta.bold
                if(italic==null) italic=delta.italic
                if(text==null) text=delta.textRgb
                if(fill==null) fill=delta.fillRgb
                if(rule.stop) break
                continue
            }
            val expression = rule.expression
            if (expression != null) {
                if (!expression.matches(row,col,raw,lookup)) continue
                if (bold == null) bold = delta.bold
                if (italic == null) italic = delta.italic
                if (text == null) text = delta.textRgb
                if (fill == null) fill = delta.fillRgb
                if (rule.stop) break
                continue
            }
            val literal = rule.literalText
            val matches = if (literal != null) {
                if (textValue == null) continue
                when (rule.operator) {
                    "containsText" -> textValue.contains(literal, ignoreCase = true)
                    "notContainsText" -> !textValue.contains(literal, ignoreCase = true)
                    "beginsWith" -> textValue.startsWith(literal, ignoreCase = true)
                    "endsWith" -> textValue.endsWith(literal, ignoreCase = true)
                    else -> false
                }
            } else {
                if (raw == null) continue
                val cmp = raw.compareTo(rule.operands[0])
                when (rule.operator) {
                "equal" -> cmp == 0
                "notEqual" -> cmp != 0
                "greaterThan" -> cmp > 0
                "greaterThanOrEqual" -> cmp >= 0
                "lessThan" -> cmp < 0
                "lessThanOrEqual" -> cmp <= 0
                "between" -> cmp >= 0 && raw <= rule.operands[1]
                "notBetween" -> cmp < 0 || raw > rule.operands[1]
                    else -> false
                }
            }
            if (!matches) continue
            if (bold == null) bold = delta.bold
            if (italic == null) italic = delta.italic
            if (text == null) text = delta.textRgb
            if (fill == null) fill = delta.fillRgb
            if (rule.stop) break
        }
        return base.copy(bold = bold ?: base.bold, italic = italic ?: base.italic,
            textRgb = text ?: base.textRgb, fillRgb = fill ?: base.fillRgb,
            dataBar = barVisual ?: base.dataBar, icon = iconVisual ?: base.icon)
    }
}
