package com.veilframe.app.pdf.operations

/** Last-saved chart cache, not recalculated worksheet data. */
data class XlsxCachedChart(val title: String, val kind: String, val categories: List<String?>,
    val series: List<Series>, val grouping: String = "clustered",
    val scatterStyle: String = "marker", val sourceAnchor: String? = null,
    val printAreaAnchorTrusted: Boolean = false,
    val printsWithSheet: Boolean = true,
    val drawingOffsets: DrawingOffsets? = null,
    val blankDisplay: BlankDisplay = BlankDisplay.GAP,
    val valueAxes: List<ValueAxis> = emptyList(),
    val firstSliceAngle: Int = 0,
    val scatterAxes: ScatterAxes? = null,
    val dateAxis: DateAxis? = null,val pieHolePercent: Int=0,
    val categoryBars: CategoryBars? = null,
    val chartFill: Ink? = null,
    val plotFill: Ink? = null,
    val legend: Legend? = null,
    val titleSizePt: Float? = null,
    val titleBold: Boolean? = null,
    val axisTextRgb: Int? = null) {
    /** Explicit legend placement from DrawingML Chart (<c:legend>). */
    data class Legend(val position: String = "b", val overlay: Boolean = false)
    /** Saved gap and overlap for ordinary categorical bars, in percent of bar width. */
    data class CategoryBars(val gapWidth: Int,val overlap: Int)
    /** Applies to drawing categorical lines only; cached worksheet values remain unchanged. */
    enum class BlankDisplay {
        GAP, ZERO, SPAN;
        fun lineValue(raw: Double?): Double? = raw ?: if (this == ZERO) 0.0 else null
        fun breakOnMissing(): Boolean = this != SPAN
    }

    /** Saved value-axis identity and linear scaling, shared by both renderers. */
    data class ValueAxis(val id: String,val position: String,val minimum: Double?=null,
        val maximum: Double?=null,val reversed: Boolean=false,val numberFormat: String?=null,val logBase: Double?=null,
        val majorUnit: Double?=null,val displayUnit: Double?=null,
        val minorUnit: Double?=null,val minorGridlines: Boolean=false,val minorTickMark: String="none",
        val displayUnitLabel: String?=null,val majorGridlines: Boolean=true,
        val majorGridStroke: Stroke?=null,val minorGridStroke: Stroke?=null,
        val majorTickMark: String="none",val axisStroke: Stroke?=null)

    /** Numeric XY axes are distinct from categorical value-axis assignments. */
    data class ScatterAxes(val x: ValueAxis,val y: ValueAxis)

    data class DateAxis(val serials: List<Long>,val date1904: Boolean,val minimum: Long?,
        val maximum: Long?,val reversed: Boolean,val majorDays: Long?,val format: String,
        val majorUnit: String="days",val columns: DateColumns?=null,val baseUnit: String="days")

    /** A one-day slot with explicit axis positioning and cluster spacing. */
    data class DateColumns(val between: Boolean,val gapWidth: Int,val overlap: Int)

    /** Source DrawingML coordinates, not worksheet or PDF point units. */
    data class DrawingOffsets(val fromColEmu: Long, val fromRowEmu: Long,
        val toColEmu: Long, val toRowEmu: Long) {
    }
    /** Null Ink means unspecified; Ink(null) means explicitly no paint. */
    data class GradientStop(val position: Float,val rgb: Int,val alpha: Int?=null) {
        init { require(alpha==null || alpha in 0..255) }
    }
    // Radial uses a normalized centered unit circle mapped to the paint
    // bounds; angle/scaled are ignored in that case.
    data class LinearGradient(val stops: List<GradientStop>,val angle: Int,val scaled: Boolean,
        val radial: Boolean=false)
    data class Ink(val rgb: Int?,val alpha: Int=255,val gradient: LinearGradient?=null) {
        init { require(alpha in 0..255 && (gradient==null || rgb!=null)) }
    }
    data class Stroke(val ink: Ink?=null,val widthPt: Float?=null,
        val dashRatios: List<Float> = emptyList(),val cap: String="flat",
        val join: String="round",val miterLimit: Float=8f)
    data class Series(val name: String, val values: List<Double?>,
        val xValues: List<Double?> = emptyList(), val chartKind: String? = null,
        val rgb: Int? = null, val strokeWidthPt: Float? = null,
        val markerSymbol: String? = null, val markerSizePt: Float? = null,
        val valueAxisId: String? = null,
        val fill: Ink? = null,val stroke: Stroke? = null,val markerFill: Ink? = null,
        val markerStroke: Stroke? = null,val pointFills: Map<Int,Ink> = emptyMap(),
        val pointStrokes: Map<Int,Stroke> = emptyMap(),val explosion: Int=0,
        val pointExplosions: Map<Int,Int> = emptyMap())
}
