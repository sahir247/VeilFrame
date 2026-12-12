package com.veilframe.app.pdf.operations

import java.math.BigDecimal
import org.junit.Assert.*
import org.junit.Test

class XlsxConditionalRankTest {
    private fun n(s: String)=BigDecimal(s)
    @Test fun numericRankingIncludesTiesAndRoundsPercentCountUp() {
        val extent=XlsxConditionalFormatting.NumericExtent(n("1"),n("9"))
            .withPercentiles(listOf(n("9"),n("1"),n("5"),n("5"),n("2")))
        val top=XlsxConditionalFormatting.Rank(2,false,false)
        assertTrue(top.matches(n("5"),extent))
        assertFalse(top.matches(n("2"),extent))
        val bottom=XlsxConditionalFormatting.Rank(21,true,true)
        assertTrue(bottom.matches(n("2"),extent))
        assertFalse(bottom.matches(n("5"),extent))
        assertTrue(XlsxConditionalFormatting.Rank(99,false,false).matches(n("1"),extent))
    }
    @Test fun populationDeviationRulesHaveStrictSignedBoundaries() {
        val extent=XlsxConditionalFormatting.NumericExtent(n("0"),n("4"))
            .withPercentiles(listOf(n("0"),n("0"),n("4"),n("4")))
        val above=XlsxConditionalFormatting.Average(true,false,1)
        val below=XlsxConditionalFormatting.Average(false,false,1)
        assertFalse(above.matches(n("4"),extent)) // exactly mean + sigma
        assertTrue(above.matches(n("4.0000000000000000000001"),extent))
        assertFalse(below.matches(n("0"),extent))
        assertTrue(below.matches(n("-0.0001"),extent))
        assertFalse(above.matches(n("-100"),extent))
        assertFalse(below.matches(n("100"),extent))
        val population=XlsxConditionalFormatting.NumericExtent(n("0"),n("3"))
            .withPercentiles(listOf(n("0"),n("0"),n("3")))
        assertTrue(above.matches(n("3"),population))
        assertFalse(XlsxConditionalFormatting.Average(true,false,2).matches(n("3"),population))
        val constant=XlsxConditionalFormatting.NumericExtent(n("5"),n("5")).withPercentiles(listOf(n("5")))
        assertFalse(above.matches(n("5"),constant))
        val large=n("100000000000000000000000000000000000000")
        val high=large.add(n("2"))
        val offset=XlsxConditionalFormatting.NumericExtent(large,high).withPercentiles(listOf(large,high))
        assertFalse(above.matches(high,offset))
        assertTrue(above.matches(high.add(n("0.0001")),offset))
    }

    @Test fun averageComparisonUsesExactMeanAndEqualityPolicy() {
        val extent=XlsxConditionalFormatting.NumericExtent(n("0"),n("2"))
            .withPercentiles(listOf(n("0"),n("1"),n("2")))
        assertFalse(XlsxConditionalFormatting.Average(true,false).matches(n("1"),extent))
        assertTrue(XlsxConditionalFormatting.Average(true,true).matches(n("1"),extent))
        assertTrue(XlsxConditionalFormatting.Average(false,false).matches(n("0"),extent))
        assertFalse(XlsxConditionalFormatting.Average(false,true).matches(n("2"),extent))
        val fraction=XlsxConditionalFormatting.NumericExtent(n("0"),n("1"))
            .withPercentiles(listOf(n("0"),n("0"),n("1")))
        assertTrue(XlsxConditionalFormatting.Average(true,false).matches(n("0.333333333333333333333333334"),fraction))
    }
}
