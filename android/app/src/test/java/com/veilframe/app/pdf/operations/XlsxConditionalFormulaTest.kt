package com.veilframe.app.pdf.operations

import java.math.BigDecimal
import org.junit.Assert.*
import org.junit.Test

class XlsxConditionalFormulaTest {
    private fun n(s: String)=BigDecimal(s)
    private fun eval(s: String,values: Map<Pair<Int,Int>,BigDecimal> = emptyMap(),row: Int=0,col: Int=0): BigDecimal? =
        XlsxConditionalFormula.parse(s,0,0)?.evaluate(
            XlsxConditionalFormula.Context(row,col,values[row to col]) { r,c->values[r to c] })
    @Test fun arithmeticAndDeterministicFunctionsHaveExcelPrecedence() {
        assertEquals(0,n("14").compareTo(eval("2+3*4")!!))
        assertEquals(0,n("9").compareTo(eval("-3^2")!!))
        assertEquals(0,n("64").compareTo(eval("2^3^2")!!))
        assertEquals(0,n("-2").compareTo(eval("ROUND(-1.5,0)")!!))
        assertEquals(0,n("2").compareTo(eval("MOD(-3,5)")!!))
        assertEquals(0,n(".75").compareTo(eval("75%")!!))
        assertEquals(BigDecimal.ONE,eval("AND(2+3=5,NOT(OR(1=2,3<2)))"))
    }
    @Test fun mixedReferencesAndRangesUseSavedValuesAndAbsoluteAnchors() {
        val values=mapOf((0 to 0) to n("1"),(1 to 0) to n("3"),(2 to 0) to n("5"))
        assertEquals(BigDecimal.ONE,eval("A1>AVERAGE(\$A\$1:\$A\$3)",values,2,0))
        assertEquals(0,n("9").compareTo(eval("SUM(\$A\$1:\$A\$3)",values)!!))
        assertNull(eval("SUM(\$A\$1:\$A\$4)",values))
        assertNull(eval("SUM(\$A\$1:\$A\$300)",values))
    }
    @Test fun numericConditionalAndRoundingFunctionsPreserveSavedValueSemantics() {
        assertEquals(n("7"),eval("IF(TRUE,7,1/0)"))
        assertEquals(n("8"),eval("IF(FALSE,A1,8)"))
        assertNull(eval("IF(A1,1,2)"))
        assertNull(eval("IF(TRUE,A1,2)"))
        assertEquals(n("-2"),eval("INT(-1.2)"))
        assertEquals(n("-1"),eval("TRUNC(-1.2)"))
        assertEquals(n("-1.3"),eval("ROUNDUP(-1.21,1)"))
        assertEquals(n("-1.2"),eval("ROUNDDOWN(-1.29,1)"))
        assertEquals(n("-1"),eval("SIGN(-20)"))
        assertEquals(n("8"),eval("POWER(2,3)"))
        assertNull(eval("POWER(2,100)"))
        val values=mapOf((0 to 0) to n("2"),(1 to 0) to n("3"))
        assertEquals(n("24"),eval("PRODUCT(A1:A2,4)",values))
        assertNull(eval("PRODUCT(A1:A3,4)",values))
        assertNull(XlsxConditionalFormula.parse("IF(TRUE,A1:A2,1)",0,0))
        assertNull(XlsxConditionalFormula.parse("IF(TRUE,1,NOW())",0,0))
    }
    @Test fun exactRemainderAndBoundedNumericAggregates() {
        assertEquals(n("2"),eval("MOD(100000000000000000000000000000000001,3)"))
        assertEquals(n("-2"),eval("MOD(3,-5)"))
        assertEquals(n("2"),eval("MOD(-3,5)"))
        assertNull(eval("MOD(1,0)"))
        assertEquals(n("-2"),eval("QUOTIENT(-7,3)"))
        assertEquals(n("0"),eval("QUOTIENT(1,2)"))
        assertNull(eval("QUOTIENT(1,0)"))
        val values=mapOf((0 to 0) to n("2"),(1 to 0) to n("3"))
        assertEquals(n("29"),eval("SUMSQ(A1:A2,4)",values))
        assertEquals(n("3"),eval("MEDIAN(A1:A2,9)",values))
        assertEquals(n("2.5"),eval("MEDIAN(A1:A2)",values))
        assertNull(eval("SUMSQ(A1:A3)",values))
        assertNull(eval("MEDIAN(A1:A3)",values))
        assertNull(eval("SUMSQ(1E300)"))
        assertNull(eval("MEDIAN(A1:A300)",values))
    }
    @Test fun boundedRoundingAndVarianceRespectSignAndUnavailableCells() {
        fun expected(value: String,formula: String) {
            assertEquals(formula,0,n(value).compareTo(requireNotNull(eval(formula))))
        }
        expected("-4","EVEN(-2.1)")
        expected("3","ODD(2.1)")
        expected("1","ODD(0)")
        expected("0","EVEN(0)")
        expected("-2","CEILING.MATH(-2.5,2)")
        expected("-4","CEILING.MATH(-2.5,2,1)")
        expected("-4","FLOOR.MATH(-2.5,2)")
        expected("-2","FLOOR.MATH(-2.5,2,1)")
        expected("6","CEILING.MATH(5,-2)")
        expected("4","FLOOR.MATH(5,2)")
        expected("0","CEILING.MATH(5,0)")
        expected("4","VAR.S(1,3,5)")
        expected("1","VAR.P(1,3)")
        val values=mapOf((0 to 0) to n("1"),(1 to 0) to n("3"))
        assertEquals(0,n("1").compareTo(eval("VAR.P(A1:A2)",values)!!))
        assertNull(eval("VAR.S(1)"))
        assertNull(eval("VAR.P(A1:A3)",values))
        assertNull(eval("VAR.P(1E300,0)"))
    }

    @Test fun coordinateReferencesDoNotReadMissingCells() {
        assertEquals(n("5"),eval("ROW()",row=4,col=3))
        assertEquals(n("6"),eval("ROW(A2)",row=4,col=3))
        assertEquals(n("2"),eval("ROW(A\$2)",row=4,col=3))
        assertEquals(n("5"),eval("COLUMN(B1)",row=4,col=3))
        assertEquals(n("2"),eval("COLUMN(\$B1)",row=4,col=3))
        assertFalse(XlsxConditionalFormula.parse("ROW(A2)",0,0)!!.needsLookup)
        assertNull(eval("ROW(XFD1048576)",row=1,col=0))
        assertNull(eval("COLUMN(XFD1)",row=0,col=1))
        assertNull(XlsxConditionalFormula.parse("ROW(A1:A2)",0,0))
        assertNull(XlsxConditionalFormula.parse("COLUMN(2)",0,0))
    }
    @Test fun externalVolatileAndUnsupportedSyntaxNeverExecute() {
        for(s in listOf("NOW()","RAND()","Sheet1!A1","[Book]A1","A 1","INDIRECT(A1)","A1:B2>0","SUM(A1:Z99)+\"x\""))
            assertNull(s,XlsxConditionalFormula.parse(s,0,0))
        assertNull(eval("1/0"))
        assertNull(eval("2^100"))
        assertNull(eval("OR(1=1,A1>0)"))
    }

    @Test fun centeredVarianceAndDecimalSquareRootPreserveTinyDifferences() {
        val base=n("100000000000000000000000000000000000000")
        val values=mapOf((0 to 0) to base,(1 to 0) to base.add(n("2")),(2 to 0) to base.add(n("4")))
        fun same(expected: String,formula: String) {
            assertEquals(formula,0,n(expected).compareTo(requireNotNull(eval(formula,values))))
        }
        same("4","VAR.S(A1:A3)")
        same("2","STDEV.S(A1:A3)")
        same("1","STDEV.P(A1:A2)")
        same("0","STDEV.P(7)")
        same("1E150","SQRT(1E300)")
        same("1E-150","SQRT(1E-300)")
        same("0","SQRT(0)")
        same("1.414213562373095048801688724209698","SQRT(2)")
        assertNull(eval("STDEV.S(1)"))
        assertNull(eval("STDEV.P(A1:A4)",values))
        assertNull(eval("SQRT(-1)"))
        assertNull(XlsxConditionalFormula.parse("SQRT(A1:A2)",0,0))
    }

    @Test fun rankPercentileAndOrderStatisticsKeepRangeAndScalarSeparate() {
        val values=listOf("10","20","20","40","50").mapIndexed { i,v -> (i to 0) to n(v) }.toMap()
        fun check(expected: String,formula: String) =
            assertEquals(formula,0,n(expected).compareTo(requireNotNull(eval(formula,values))))
        check("40","LARGE(A1:A5,2)")
        check("20","SMALL(A1:A5,3)")
        check("3","RANK.EQ(20,A1:A5)")
        check("2","RANK.EQ(20,A1:A5,1)")
        check("3.5","RANK.AVG(20,A1:A5)")
        check("30","PERCENTILE.INC(A1:A5,0.625)")
        check("10","PERCENTILE.INC(A1:A5,0)")
        check("50","QUARTILE.INC(A1:A5,4)")
        check("15","QUARTILE.EXC(A1:A5,1)")
        check("45","PERCENTILE.EXC(A1:A5,0.75)")
        assertNull(eval("LARGE(A1:A5,6)",values))
        assertNull(eval("RANK.EQ(30,A1:A5)",values))
        assertNull(eval("PERCENTILE.EXC(A1:A5,0.1)",values))
        assertNull(eval("PERCENTILE.INC(A1:A6,.5)",values))
        assertNull(XlsxConditionalFormula.parse("LARGE(A1:A5,A1:A2)",0,0))
        assertNull(XlsxConditionalFormula.parse("RANK.EQ(A1:A5,2)",0,0))
    }

    @Test fun numericCriteriaAggregatesPreserveShapeAndFailClosed() {
        val values=mapOf(
            (0 to 0) to n("1"),(1 to 0) to n("2"),(2 to 0) to n("3"),
            (0 to 1) to n("10"),(1 to 1) to n("20"),(2 to 1) to n("30"),
            (0 to 2) to n("0"),(1 to 2) to n("1"),(2 to 2) to n("1"))
        fun check(expected: String,formula: String) {
            assertEquals(formula,0,n(expected).compareTo(requireNotNull(eval(formula,values))))
        }
        check("2","COUNTIF(A1:A3,\">=2\")")
        check("1","COUNTIF(A1:A3,A2)")
        check("1","COUNTIF(A1:A3,\"2\")")
        check("5","SUMIF(A1:A3,\">1\")")
        check("50","SUMIF(A1:A3,\">1\",B1:B3)")
        check("25","AVERAGEIF(A1:A3,\">1\",B1:B3)")
        check("1","COUNTIFS(A1:A3,\">2\",C1:C3,1)")
        check("50","SUMIFS(B1:B3,A1:A3,\">=2\",C1:C3,1)")
        check("30","AVERAGEIFS(B1:B3,A1:A3,\"<>2\",C1:C3,1)")
        check("0","SUMIF(A1:A3,99,B1:B3)")
        assertNull(eval("AVERAGEIF(A1:A3,99)",values))
        assertNull(eval("SUMIF(A1:A3,1,B1:B2)",values))
        assertNull(eval("COUNTIFS(A1:A3,1,A1:C1,1)",values))
        assertNull(eval("COUNTIF(A1:A4,1)",values))
        assertNull(eval("COUNTIF(A1:A300,1)",values))
        for(formula in listOf("COUNTIF(A1:A3,\"x*\")","COUNTIF(A1:A3,A1:A2)",
            "SUMIF(A1:A3,1,2)","SUMIFS(B1:B3,A1:A3)","IF(TRUE,\">2\",1)"))
            assertNull(formula,XlsxConditionalFormula.parse(formula,0,0))
    }

    @Test fun minimumAndMaximumIfsKeepNumericRangeShapeAndNoMatchZero() {
        val values=mapOf((0 to 0) to n("1"),(1 to 0) to n("2"),(2 to 0) to n("3"),
            (0 to 1) to n("-7"),(1 to 1) to n("-4"),(2 to 1) to n("-9"))
        assertEquals(n("-9"),eval("MINIFS(B1:B3,A1:A3,\">=2\")",values))
        assertEquals(n("-4"),eval("MAXIFS(B1:B3,A1:A3,\">=2\")",values))
        assertEquals(n("0"),eval("MINIFS(B1:B3,A1:A3,99)",values))
        assertEquals(n("0"),eval("MAXIFS(B1:B3,A1:A3,99)",values))
        assertNull(eval("MINIFS(B1:B2,A1:A3,1)",values))
        assertNull(eval("MAXIFS(B1:B4,A1:A4,1)",values))
        assertNull(XlsxConditionalFormula.parse("MINIFS(B1:B3,A1:A3)",0,0))
    }

    @Test fun countAndSumproductOnlyUseAdmittedNumericCellsAndMatchingShapes() {
        val values=mapOf((0 to 0) to n("2"),(1 to 0) to n("3"),
            (0 to 1) to n("5"),(1 to 1) to n("-2"))
        assertEquals(n("3"),eval("COUNT(A1:A2,9)",values))
        assertNull(eval("COUNT(A1:A3)",values))
        assertEquals(n("4"),eval("SUMPRODUCT(A1:A2,B1:B2)",values))
        assertEquals(n("5"),eval("SUMPRODUCT(A1:A2)",values))
        assertNull(eval("SUMPRODUCT(A1:A2,A1:B1)",values))
        assertNull(eval("SUMPRODUCT(A1:A3,B1:B3)",values))
        assertNull(XlsxConditionalFormula.parse("SUMPRODUCT(A1:A2,2)",0,0))
    }

    @Test fun numericRoundingAndIntegerAggregatesRespectExcelSignsAndBounds() {
        assertEquals(n("6"),eval("MROUND(5,2)"))
        assertEquals(n("-6"),eval("MROUND(-5,-2)"))
        assertEquals(n("0"),eval("MROUND(5,0)"))
        assertNull(eval("MROUND(-5,2)"))
        assertEquals(n("3"),eval("GCD(12.9,9,15)"))
        assertEquals(n("36"),eval("LCM(12,9)"))
        assertEquals(n("0"),eval("LCM(12,0)"))
        assertNull(eval("GCD(-1,2)"))
        assertNull(eval("LCM(9007199254740991,2)"))
        assertNull(eval("GCD(A1:A2)",mapOf((0 to 0) to n("4"))))
    }
}
