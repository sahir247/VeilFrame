package com.veilframe.app.pdf.operations

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.ceil

/** Date axes use elapsed days, not category index. Whole-day line and
 * explicitly day-based column charts share the same calendar scale. */
internal object SharedChartDates {
    private val patterns=mapOf("yyyy-mm-dd" to "uuuu-MM-dd","m/d/yy" to "M/d/uu",
        "mm/dd/yyyy" to "MM/dd/uuuu","m/d/yyyy" to "M/d/uuuu","dd-mmm-yy" to "dd-MMM-uu",
        "d-mmm" to "d-MMM","mmm-yy" to "MMM-uu","yyyy" to "uuuu",
        "dd/mm/yyyy" to "dd/MM/uuuu","dd-mm-yyyy" to "dd-MM-uuuu",
        "d/m/yy" to "d/M/uu","mmmm yyyy" to "MMMM uuuu","mmm yyyy" to "MMM uuuu")
    fun supportedFormat(format: String)=format.lowercase(Locale.ROOT) in patterns
    fun serial(raw: String?): Long? {
        if(raw==null || raw.length !in 1..128) return null
        val number=raw.toBigDecimalOrNull() ?: return null
        // Binary double rounding can erase a fractional saved date near a
        // whole day. Admit only exact whole-day decimal values.
        if(number.scale() !in -128..128 || number.signum()<0 ||
            number>java.math.BigDecimal.valueOf(2958465L)) return null
        return try { number.longValueExact() } catch(_: ArithmeticException) { null }
    }
    private fun date(day: Long,date1904: Boolean): LocalDate {
        require(day in 0..2958465 && (date1904 || day!=60L))
        val date=if(date1904) LocalDate.of(1904,1,1).plusDays(day)
            else LocalDate.of(1899,12,31).plusDays(if(day>60) day-1 else day)
        require(date.year in 1..9999)
        return date
    }
    private fun serial(date: LocalDate,date1904: Boolean): Long {
        val epoch=if(date1904) LocalDate.of(1904,1,1) else LocalDate.of(1899,12,31)
        val days=java.time.temporal.ChronoUnit.DAYS.between(epoch,date)
        return days+if(!date1904 && date>=LocalDate.of(1900,3,1)) 1 else 0
    }
    fun label(day: Long,date1904: Boolean,format: String): String {
        return date(day,date1904).format(DateTimeFormatter.ofPattern(requireNotNull(patterns[format.lowercase(Locale.ROOT)]),Locale.US))
    }
    private fun unit(day: Long,axis: XlsxCachedChart.DateAxis): Long {
        if(axis.baseUnit=="days") return day
        val d=date(day,axis.date1904)
        return when(axis.baseUnit) {
            "months" -> d.year.toLong()*12+d.monthValue-1
            "years" -> d.year.toLong()
            else -> throw IllegalArgumentException("Unsupported date base unit")
        }
    }
    private fun aligned(day: Long,axis: XlsxCachedChart.DateAxis): Boolean {
        val d=date(day,axis.date1904)
        return when(axis.baseUnit) {
            "days" -> true
            "months" -> d.dayOfMonth==1
            "years" -> d.dayOfYear==1
            else -> false
        }
    }
    class Scale(val axis: XlsxCachedChart.DateAxis,val low: Long,val high: Long,val ticks: List<Long>) {
        private val padding=if(axis.columns?.between==true) 0.5 else 0.0
        private val origin=unit(low,axis)
        private val span=unit(high,axis)-origin+2*padding
        init { require(span.isFinite() && span>0.0) { "Invalid date-axis extent" } }
        fun fraction(day: Long): Float {
            date(day,axis.date1904)
            val raw=((unit(day,axis)-origin).toDouble()+padding)/span
            require(raw.isFinite() && kotlin.math.abs(raw)<=100000) { "Date-axis coordinate exceeds budget" }
            return (if(axis.reversed) 1-raw else raw).toFloat()
        }
        /** Physical, normalized left/right edges of one column. The gap is
         * measured relative to a bar, not to the observed date spacing. */
        fun columnBand(index: Int,ordinal: Int,count: Int,stacked: Boolean): Pair<Float,Float> {
            val style=requireNotNull(axis.columns)
            require(count>0 && ordinal in 0 until count)
            val step=if(stacked) 0.0 else 1-style.overlap/100.0
            val group=1+(count-1)*step
            val bar=1.0/span/(group+style.gapWidth/100.0)
            val left=fractionAt(index)-bar*group/2+ordinal*step*bar
            return left.toFloat() to (left+bar).toFloat()
        }
        fun fractionAt(index: Int)=fraction(axis.serials[index])
        fun label(day: Long)=SharedChartDates.label(day,axis.date1904,axis.format)
    }
    fun build(chart: XlsxCachedChart): Scale? {
        val a=chart.dateAxis ?: return null
        require(chart.kind in setOf("line","column") && a.serials.size==chart.categories.size && a.serials.isNotEmpty())
        require((chart.kind=="column")== (a.columns!=null))
        require(a.serials.zipWithNext().all { (x,y)->if(a.columns!=null) x<y else x<=y })
        a.columns?.let {
            require(it.gapWidth in 0..500 && it.overlap in -100..100)
            if(chart.grouping in setOf("stacked","percentStacked")) require(it.overlap==100)
        }
        fun periodStart(day: Long): Long {
            if(a.baseUnit=="days") return day
            val d=date(day,a.date1904)
            return serial(if(a.baseUnit=="months") d.withDayOfMonth(1) else d.withDayOfYear(1),a.date1904)
        }
        var low=a.minimum ?: periodStart(a.serials.first())
        var high=a.maximum ?: periodStart(a.serials.last())
        // A single observed date on an automatic line axis still needs
        // nonzero extent. Expand exactly one base period, never alter
        // an explicitly saved bound or invent additional observations.
        if(chart.kind=="line" && low==high && (a.minimum==null || a.maximum==null)) {
            val d=date(low,a.date1904)
            fun adjacent(direction: Long)=when(a.baseUnit) {
                "days" -> d.plusDays(direction)
                "months" -> d.plusMonths(direction)
                "years" -> d.plusYears(direction)
                else -> throw IllegalArgumentException("Unsupported date base unit")
            }
            val next=adjacent(1)
            val previous=adjacent(-1)
            val nextSerial=serial(next,a.date1904)
            val previousSerial=serial(previous,a.date1904)
            fun admissible(value: Long)=value in 0..2958465L && (a.date1904 || value!=60L)
            if(a.maximum==null && next.year<=9999 && admissible(nextSerial)) high=nextSerial
            else if(a.minimum==null && admissible(previousSerial)) low=previousSerial
            else throw IllegalArgumentException("Cannot extend automatic date-axis bound")
        }
        require((high>low || high==low && a.columns?.between==true) && (a.date1904 || !(low<=60 && high>=60)))
        (a.serials+listOf(low,high)).forEach { label(it,a.date1904,a.format) }
        require(a.baseUnit in setOf("days","months","years"))
        require(a.majorUnit in setOf("days","months","years"))
        if(a.baseUnit!="days") {
            // Observations within a period map to its calendar slot. Keep
            // actual saved labels, but never merge duplicate-period values.
            // Bounds must align to avoid guessing partial-period padding.
            require(listOf(low,high).all { aligned(it,a) })
            require(a.serials.zipWithNext().all { (x,y)->unit(x,a)<unit(y,a) })
            require(a.majorUnit!="days" && (a.baseUnit!="years" || a.majorUnit=="years"))
        }
        val start=date(low,a.date1904)
        val end=date(high,a.date1904)
        val range=when(a.majorUnit) {
            "months" -> java.time.temporal.ChronoUnit.MONTHS.between(start,end)
            "years" -> java.time.temporal.ChronoUnit.YEARS.between(start,end)
            else -> high-low
        }
        val step=a.majorDays ?: ceil(range/4.0).toLong().coerceAtLeast(1)
        require(step in 1..2958465)
        val ticks=buildList {
            // Compute each calendar tick from the anchor, not the previous
            // tick: Jan 31 -> Feb 28 -> Mar 31 rather than permanent drift.
            for(i in 0..10) {
                val offset=i*step
                val day=when(a.majorUnit) {
                    "months" -> serial(start.plusMonths(offset),a.date1904)
                    "years" -> serial(start.plusYears(offset),a.date1904)
                    else -> low+offset
                }
                if(day>high) break
                require(i<10) { "Date-axis tick count exceeds visible budget" }
                add(day)
            }
        }
        return Scale(a,low,high,ticks)
    }
}
