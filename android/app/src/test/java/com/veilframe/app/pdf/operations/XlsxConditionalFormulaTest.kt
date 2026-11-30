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
    @Test fun externalVolatileAndUnsupportedSyntaxNeverExecute() {
        for(s in listOf("NOW()","RAND()","Sheet1!A1","[Book]A1","A 1","INDIRECT(A1)","A1:B2>0","SUM(A1:Z99)+\"x\""))
            assertNull(s,XlsxConditionalFormula.parse(s,0,0))
        assertNull(eval("1/0"))
        assertNull(eval("2^100"))
        assertNull(eval("OR(1=1,A1>0)"))
    }
}
