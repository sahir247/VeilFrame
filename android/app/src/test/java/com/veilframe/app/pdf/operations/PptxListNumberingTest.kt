package com.veilframe.app.pdf.operations

import org.junit.Assert.*
import org.junit.Test

class PptxListNumberingTest {
    @Test fun independentNestedCountersRestartWhenParentAdvances() {
        val n=PptxListNumbering()
        assertEquals("1.",n.next(0,"arabicPeriod"))
        assertEquals("a)",n.next(1,"alphaLcParenRight"))
        assertEquals("b)",n.next(1,"alphaLcParenRight"))
        assertEquals("2.",n.next(0,"arabicPeriod"))
        assertEquals("a)",n.next(1,"alphaLcParenRight"))
        assertNull(n.next(0,null))
        assertEquals("1.",n.next(0,"arabicPeriod"))
    }
    @Test fun explicitStartAndSchemeChangesHaveBoundedLabels() {
        val n=PptxListNumbering()
        assertEquals("(IV)",n.next(0,"romanUcParenBoth",4,4))
        assertEquals("(V)",n.next(0,"romanUcParenBoth",4,4))
        assertEquals("(IX)",n.next(0,"romanUcParenBoth",9,9))
        assertEquals("aa.",PptxListNumbering.format("alphaLcPeriod",27))
        assertEquals("bb.",PptxListNumbering.format("alphaLcPeriod",28))
        assertEquals("AAA.",PptxListNumbering.format("alphaUcPeriod",53))
        assertEquals("１２．",PptxListNumbering.format("arabicDbPeriod",12))
        assertThrows(OfficeTextEncodingException::class.java) { n.next(9,"arabicPeriod") }
        assertThrows(OfficeTextEncodingException::class.java) { n.next(0,"circleNumWdBlackPlain") }
    }

    @Test fun unknownSchemeCannotBeMistakenForAdmittedPrefixOrPunctuation() {
        for(scheme in listOf("alphaLcFakePeriod","romanUcFakeParenBoth","arabicDbParenRight")) {
            assertThrows(OfficeTextEncodingException::class.java) { PptxListNumbering.format(scheme,2) }
        }
        assertEquals("(II)",PptxListNumbering.format("romanUcParenBoth",2))
    }
}
