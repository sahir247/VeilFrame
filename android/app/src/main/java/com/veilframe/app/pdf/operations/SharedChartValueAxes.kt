package com.veilframe.app.pdf.operations

import java.io.IOException
import java.util.Locale
import kotlin.math.abs

/** Dual linear categorical axes shared by PPTX canvas and XLSX PDF rendering.
 * Normalize before subtraction to avoid overflow on large signed values.
 */
internal object SharedChartValueAxes {
    private val fixedFormat=Regex("(?:0|#,##0)(?:\\.0{1,6})?%?")
    private val scientificFormat=Regex("0(?:\\.0{1,6})?E\\+00")
    fun supportedFormat(code: String?): Boolean =
        code==null || code=="General" || fixedFormat.matches(code) || scientificFormat.matches(code)
    data class Scale(val axis: XlsxCachedChart.ValueAxis,val unit: Double,val low: Double,val high: Double) {
        init {
            require(unit.isFinite() && unit>0 && low.isFinite() && high.isFinite() &&
                high>low && (high-low).isFinite() && supportedFormat(axis.numberFormat))
            axis.logBase?.let { require(it.isFinite() && it in 2.0..1000.0) }
            axis.displayUnit?.let { require(it.isFinite() && it>0.0 && axis.logBase==null) }
            // Validate the exact saved tick grid even if a caller only uses
            // this scale to position marks.
            require(axis.majorTickMark in setOf("none","in","out","cross"))
            if(axis.majorUnit!=null) savedTicks()
            if(axis.logBase!=null) LogChartTicks.major(axis.logBase, low, high, axis.reversed)
            if(axis.minorUnit!=null || axis.minorGridlines || axis.minorTickMark!="none") minorTicks()
        }
        private val logarithmicTicks by lazy { axis.logBase?.let { LogChartTicks.major(it, low, high, axis.reversed) } }
        fun ticks(): List<Float> = savedTicks()?.map { it.first } ?: logarithmicTicks?.map { it.first } ?: (0..4).map { it/4f }

        // Geometry is a Float, but the saved major-unit label is not. Do not
        // reconstruct large or high-precision tick values from rounded positions.
        private fun savedTicks(): List<Pair<Float,java.math.BigDecimal>>? {
            val step=axis.majorUnit ?: return null
            require(axis.logBase==null && step.isFinite() && step>0 &&
                axis.minimum!=null && axis.maximum!=null) { "Major unit requires explicit linear bounds" }
            val min=java.math.BigDecimal.valueOf(axis.minimum)
            val max=java.math.BigDecimal.valueOf(axis.maximum)
            val increment=java.math.BigDecimal.valueOf(step)
            val range=max.subtract(min)
            require(range.signum()>0)
            val count=range.divideToIntegralValue(increment)
            require(count>=java.math.BigDecimal.ONE && count<=java.math.BigDecimal(9)) {
                "Major-unit chart tick count exceeds visible budget"
            }
            return (0..count.intValueExact()).map { i ->
                val ratio=increment.multiply(java.math.BigDecimal(i)).divide(range,java.math.MathContext.DECIMAL128).toFloat()
                val position=if(axis.reversed) 1f-ratio else ratio
                position to min.add(increment.multiply(java.math.BigDecimal(i)))
            }.sortedBy { it.first }.also { ticks ->
                require(ticks.map { it.first }.distinct().size==ticks.size) { "Collapsed saved chart tick positions" }
            }
        }
        /** Exact linear minor grid; exclude major marks before Float projection. */
        fun minorTicks(): List<Float> {
            require(axis.minorTickMark in setOf("none","in","out","cross"))
            axis.logBase?.let { base ->
                require(axis.minorUnit == null && axis.majorUnit == null) { "Explicit logarithmic tick units unsupported" }
                return if (axis.minorGridlines || axis.minorTickMark != "none")
                    LogChartTicks.minor(base, low, high, axis.reversed) else emptyList()
            }
            val minor=axis.minorUnit ?: run {
                if(!axis.minorGridlines && axis.minorTickMark=="none") return emptyList()
                // Subdivide the resolved major interval into five equal parts.
                // This is a bounded automatic presentation policy; Office's
                // automatic tick density also depends on available plot space.
                val major=axis.majorUnit
                if(major==null) return (1 until 20).filter { it%5!=0 }.map { it/20f }
                val min=java.math.BigDecimal.valueOf(requireNotNull(axis.minimum))
                val max=java.math.BigDecimal.valueOf(requireNotNull(axis.maximum))
                val range=max.subtract(min)
                val step=java.math.BigDecimal.valueOf(major).divide(java.math.BigDecimal(5))
                val count=range.divideToIntegralValue(step)
                require(count<=java.math.BigDecimal(80)) { "Automatic minor chart tick count exceeds budget" }
                val majors=ticks().toSet()
                return (1..count.intValueExact()).filter { it%5!=0 }.mapNotNull { i ->
                    val delta=step.multiply(java.math.BigDecimal(i))
                    if(delta>=range) null else {
                        val ratio=delta.divide(range,java.math.MathContext.DECIMAL128).toFloat()
                        (if(axis.reversed) 1f-ratio else ratio).also {
                            require(it>0f && it<1f && it !in majors) { "Collapsed automatic minor chart tick position" }
                        }
                    }
                }.sorted().also { require(it.distinct().size==it.size) }
            }
            val major=requireNotNull(axis.majorUnit)
            require(axis.logBase==null && minor.isFinite() && minor>0.0 && minor<major)
            val min=java.math.BigDecimal.valueOf(requireNotNull(axis.minimum))
            val max=java.math.BigDecimal.valueOf(requireNotNull(axis.maximum))
            val range=max.subtract(min)
            val step=java.math.BigDecimal.valueOf(minor)
            val majorStep=java.math.BigDecimal.valueOf(major)
            val count=range.divideToIntegralValue(step)
            require(count<=java.math.BigDecimal(80)) { "Minor chart tick count exceeds budget" }
            val majors=ticks().toSet()
            return (1..count.intValueExact()).mapNotNull { i ->
                val delta=step.multiply(java.math.BigDecimal(i))
                if(delta>=range || delta.remainder(majorStep).signum()==0) null
                else {
                    val ratio=delta.divide(range,java.math.MathContext.DECIMAL128).toFloat()
                    (if(axis.reversed) 1f-ratio else ratio).also {
                        require(it>0f && it<1f && it !in majors) { "Collapsed minor chart tick position" }
                    }
                }
            }.sorted().also { require(it.distinct().size==it.size) }
        }
        fun fraction(value: Double): Float {
            val coordinate=if(axis.logBase!=null) {
                require(value>0.0 && value.isFinite()) { "Nonpositive logarithmic chart value" }
                kotlin.math.ln(value)/kotlin.math.ln(axis.logBase)
            } else value/unit
            val raw=(coordinate-low)/(high-low)
            require(raw.isFinite() && abs(raw)<=100000) { "Chart axis coordinate exceeds budget" }
            return (if(axis.reversed) 1-raw else raw).toFloat()
        }
        fun zero(): Float {
            val raw=when { axis.logBase!=null -> 0.0; low>=0.0 -> 0.0; high<=0.0 -> 1.0; else -> -low/(high-low) }
            return (if(axis.reversed) 1-raw else raw).toFloat()
        }
        fun tick(ratio: Float): String {
            require(ratio.isFinite() && ratio in 0f..1f)
            val normalized=low+(high-low)*(if(axis.reversed) 1-ratio else ratio)
            val exact=savedTicks()?.firstOrNull { it.first==ratio }?.second
            val raw=exact?.toDouble() ?: logarithmicTicks?.firstOrNull { it.first == ratio }?.second
                ?: axis.logBase?.let { Math.pow(it,normalized) } ?: (normalized*unit)
            val display=axis.displayUnit
            if(!raw.isFinite()) {
                require(display==null) { "Display-unit tick value exceeds budget" }
                return String.format(Locale.US,"%.4g x %.4g",normalized,unit)
            }
            val decimal=if(display!=null) (exact ?: java.math.BigDecimal.valueOf(raw)).divide(
                java.math.BigDecimal.valueOf(display),java.math.MathContext.DECIMAL128) else exact
            val v=decimal?.toDouble() ?: raw
            require(v.isFinite()) { "Display-unit tick value exceeds budget" }
            val code=axis.numberFormat
            if(code==null || code=="General") return String.format(Locale.US,"%.4g",v)
            if(scientificFormat.matches(code)) {
                val decimals=code.substringBefore('E').substringAfter('.', "").length
                return String.format(Locale.US,"%."+decimals+"E",if(v==0.0) 0.0 else v)
            }
            val percent=code.endsWith("%")
            val decimals=code.substringBefore('%').substringAfter('.', "").length
            val scaled=if(percent) v*100 else v
            if(decimal!=null) {
                val formatted=if(percent) decimal.movePointRight(2) else decimal
                val grouping=if(code.contains(',')) "," else ""
                return String.format(Locale.US,"%"+grouping+"."+decimals+"f",formatted)+(if(percent) "%" else "")
            }
            if(!scaled.isFinite()) {
                // Preserve the requested percent unit without overflowing
                // the intermediate binary double multiplication.
                val decimal=java.math.BigDecimal.valueOf(v).movePointRight(2)
                val grouping=if(code.contains(',')) "," else ""
                return String.format(Locale.US,"%"+grouping+"."+decimals+"f",decimal)+"%"
            }
            val grouping=if(code.contains(',')) "," else ""
            return String.format(Locale.US,"%"+grouping+"."+decimals+"f",scaled)+(if(percent) "%" else "")
        }
    }
    fun build(chart: XlsxCachedChart): Map<String,Scale> {
        if(chart.valueAxes.isEmpty()) return emptyMap()
        require((chart.kind=="combo" && chart.valueAxes.size==2 &&
            chart.valueAxes.map { it.id }.distinct().size==2 &&
            chart.valueAxes.map { it.position }.toSet()==setOf("l","r")) ||
            (chart.kind in setOf("line","column","combo") && chart.valueAxes.size==1 &&
                chart.valueAxes.single().position=="l" && chart.grouping !in setOf("stacked","percentStacked")))
        require(chart.series.all { s -> chart.valueAxes.any { it.id==s.valueAxisId } })
        return chart.valueAxes.associate { a ->
            require(supportedFormat(a.numberFormat))
            val values=chart.series.filter { it.valueAxisId==a.id }.flatMap { it.values }.filterNotNull()
            if(values.isEmpty()) throw IOException("Empty value-axis cache")
            val unit: Double
            val low: Double
            val high: Double
            if(a.logBase!=null) {
                require(a.logBase.isFinite() && a.logBase in 2.0..1000.0 &&
                    (values+listOfNotNull(a.minimum,a.maximum)).all { it.isFinite() && it>0.0 })
                require(chart.blankDisplay!=XlsxCachedChart.BlankDisplay.ZERO ||
                    chart.series.filter { it.valueAxisId==a.id }.none { it.values.any { v -> v==null } })
                val divisor=kotlin.math.ln(a.logBase)
                fun log(v: Double)=kotlin.math.ln(v)/divisor
                unit=1.0
                low=a.minimum?.let(::log) ?: kotlin.math.floor(log(values.minOrNull()!!))
                high=a.maximum?.let(::log) ?: kotlin.math.ceil(log(values.maxOrNull()!!))
            } else {
                unit=(values+listOfNotNull(a.minimum,a.maximum)).maxOf { abs(it) }.takeIf { it>0 } ?: 1.0
                low=a.minimum?.div(unit) ?: minOf(0.0,values.minOrNull()!!/unit)
                high=a.maximum?.div(unit) ?: maxOf(0.0,values.maxOrNull()!!/unit)
            }
            val bottom=if(a.logBase!=null && high==low && a.minimum==null && a.maximum!=null) high-1.0 else low
            val top=if(high==bottom && a.maximum==null) bottom+1.0 else high
            if(a.logBase!=null) {
                val first=Math.pow(a.logBase,bottom)
                val last=Math.pow(a.logBase,top)
                require(first.isFinite() && first>0 && last.isFinite() && last>first)
            }
            require(bottom.isFinite() && top.isFinite() && top>bottom) { "Invalid value-axis scale" }
            val scale=Scale(a,unit,bottom,top)
            values.forEach { scale.fraction(it) }
            scale.zero()
            a.id to scale
        }
    }
}
