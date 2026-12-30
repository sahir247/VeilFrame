package com.veilframe.app.pdf.operations

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class PptxSmartArtConstraintsTest {
    private fun k(n: String,p: String)=PptxSmartArtConstraints.Key(n,p)
    private fun e(n: String,p: String,source: String,ref: String,factor: Double=1.0)=
        PptxSmartArtConstraints.Equation(k(n,p),k(source,ref),factor)
    private fun zero(n: String,p: String)=PptxSmartArtConstraints.Equation(k(n,p),null)
    @Test fun resolvesSiblingReferencesAndDerivesEdgesFromCenters() {
        val rules=listOf(e("detail","l","header","r"),e("detail","r","","r"),
            e("detail","ctrY","","ctrY"),e("detail","h","","h",.5),
            zero("header","l"),zero("header","t"),e("header","w","","w",.25),e("header","h","","h"))
        val r=PptxSmartArtConstraints.solve(800.0,400.0,listOf("header","detail"),rules)
        assertEquals(PptxSmartArtLayout.Box(0.0,0.0,200.0,400.0),r["header"])
        assertEquals(PptxSmartArtLayout.Box(200.0,100.0,600.0,200.0),r["detail"])
    }
    @Test fun absoluteMillimetresAndReverseEqualityResolveBoundedSlots() {
        assertEquals(360_000.0,PptxSmartArtLayout.absoluteLength("10"),0.001)
        assertEquals(18_000.0,PptxSmartArtLayout.absoluteLength(".5"),0.001)
        assertThrows(IOException::class.java) { PptxSmartArtLayout.absoluteLength("NaN") }
        val rules=listOf(zero("a","l"),zero("a","t"),e("a","h","","h"),
            PptxSmartArtConstraints.Equation(k("a","w"),null,constant=200.0),
            e("a","w","b","w",.5),e("b","l","a","r"),zero("b","t"),e("b","h","","h"))
        val result=PptxSmartArtConstraints.solve(800.0,400.0,listOf("a","b"),rules)
        assertEquals(PptxSmartArtLayout.Box(0.0,0.0,200.0,400.0),result["a"])
        assertEquals(PptxSmartArtLayout.Box(200.0,0.0,400.0,400.0),result["b"])
    }

    @Test fun extremeAspectRatioDoesNotMaskCrossAxisContradictionOrOverflow() {
        fun literal(p: String,v: Double)=PptxSmartArtConstraints.Equation(k("a",p),null,constant=v)
        val base=listOf(zero("a","l"),zero("a","t"),e("a","w","","w"),e("a","h","","h"))
        assertThrows(IOException::class.java) {
            PptxSmartArtConstraints.solve(1e9,100.0,listOf("a"),base+literal("h",105.0))
        }
        assertThrows(IOException::class.java) {
            PptxSmartArtConstraints.solve(1e9,100.0,listOf("a"),base.dropLast(1)+literal("h",105.0))
        }
        val valid=PptxSmartArtConstraints.solve(1e9,100.0,listOf("a"),base)
        assertEquals(100.0,valid.getValue("a").h,0.0)
        assertThrows(IOException::class.java) {
            PptxSmartArtConstraints.solve(100.0,1e9,listOf("a"),base+literal("w",105.0))
        }
    }

    @Test fun simultaneousSiblingWidthsResolveWithoutGuessing() {
        val rules=listOf(zero("a","l"),zero("a","t"),e("a","h","","h"),
            e("a","w","b","w",2.0),e("b","l","a","r"),e("b","r","","r"),
            zero("b","t"),e("b","h","","h"))
        val result=PptxSmartArtConstraints.solve(900.0,400.0,listOf("a","b"),rules)
        assertEquals(PptxSmartArtLayout.Box(0.0,0.0,600.0,400.0),result["a"])
        assertEquals(PptxSmartArtLayout.Box(600.0,0.0,300.0,400.0),result["b"])
        assertEquals(result,PptxSmartArtConstraints.solve(900.0,400.0,listOf("a","b"),rules.reversed()))
        assertThrows(IOException::class.java) {
            PptxSmartArtConstraints.solve(900.0,400.0,listOf("a","b"),rules.drop(1))
        }
        assertThrows(IOException::class.java) {
            PptxSmartArtConstraints.solve(900.0,400.0,listOf("a","b"),rules+e("a","w","b","w",3.0))
        }
    }

    @Test fun inequalityBoundsValidateUniqueGeometryButNeverInventSizes() {
        val base=listOf(zero("a","l"),zero("a","t"),e("a","w","","w",.5),e("a","h","","h"))
        val min=e("a","w","","w",.4).copy(relation="gte")
        val max=e("a","w","","w",.6).copy(relation="lte")
        val equal=e("a","w","","w",.5).copy(relation="gte")
        val result=PptxSmartArtConstraints.solve(800.0,400.0,listOf("a"),base+min+max+equal)
        assertEquals(400.0,result.getValue("a").w,0.001)
        assertThrows(IOException::class.java) {
            PptxSmartArtConstraints.solve(800.0,400.0,listOf("a"),base+min.copy(factor=.7))
        }
        assertThrows(IOException::class.java) {
            PptxSmartArtConstraints.solve(800.0,400.0,listOf("a"),base.filter { it.target.property!="w" }+min+max)
        }
    }

    @Test fun refusesCyclesContradictionsAndMissingDimensions() {
        val base=listOf(zero("a","l"),zero("a","t"),e("a","w","","w"),e("a","h","","h"))
        assertThrows(IOException::class.java) {
            PptxSmartArtConstraints.solve(800.0,400.0,listOf("a"),base+e("a","r","","w",.5))
        }
        assertThrows(IOException::class.java) {
            PptxSmartArtConstraints.solve(800.0,400.0,listOf("a"),base.dropLast(1))
        }
        assertThrows(IOException::class.java) {
            PptxSmartArtConstraints.solve(800.0,400.0,listOf("a","b"),listOf(e("a","w","b","w"),e("b","w","a","w")))
        }
    }

    @Test fun resolvedDistinctAffineBoundsCanDetermineUniqueSize() {
        val base=listOf(zero("a","l"),zero("a","t"),e("a","h","","h"),
            e("b","l","a","r"),zero("b","t"),e("b","h","","h"),e("b","w","","w",.25))
        val low=e("a","w","b","w",2.0).copy(relation="gte")
        val high=e("a","w","","w",.5).copy(relation="lte")
        val result=PptxSmartArtConstraints.solve(800.0,400.0,listOf("a","b"),base+low+high)
        assertEquals(400.0,result.getValue("a").w,0.0)
        assertEquals(400.0,result.getValue("b").x,0.0)
        assertThrows(IOException::class.java) {
            PptxSmartArtConstraints.solve(800.0,400.0,listOf("a","b"),base+low+high.copy(factor=.6))
        }
        assertThrows(IOException::class.java) {
            PptxSmartArtConstraints.solve(800.0,400.0,listOf("a","b"),base+low+high.copy(factor=.4))
        }
    }

    @Test fun identicalOpposingBoundsResolveUniqueSizeWithoutInventingPreference() {
        val base=listOf(zero("a","l"),zero("a","t"),e("a","h","","h"))
        val equal=e("a","w","","w",.5)
        val resolved=PptxSmartArtConstraints.solve(800.0,400.0,listOf("a"),
            base+equal.copy(relation="gte")+equal.copy(relation="lte"))
        assertEquals(400.0,resolved.getValue("a").w,0.0)
        assertThrows(IOException::class.java) {
            PptxSmartArtConstraints.solve(800.0,400.0,listOf("a"),
                base+equal.copy(relation="gte")+equal.copy(relation="lte",factor=.6))
        }
    }

    @Test fun solveAdaptiveRelaxesRulesInPriorityOrderAndPreservesOrthogonalAxes() {
        val base=listOf(
            zero("spacer","l"),zero("spacer","t"),e("spacer","h","","h"),
            PptxSmartArtConstraints.Equation(k("spacer","w"),null,constant=120.0),
            e("card","l","spacer","r"),zero("card","t"),e("card","h","","h"),
            PptxSmartArtConstraints.Equation(k("card","w"),null,constant=480.0)
        )
        val rules=listOf(
            PptxSmartArtConstraints.Rule(k("spacer","w"),floorVal=50.0),
            PptxSmartArtConstraints.Rule(k("card","w"),floorVal=200.0)
        )
        val adapted=PptxSmartArtConstraints.solveAdaptive(500.0,300.0,listOf("spacer","card"),base,rules)
        assertEquals(50.0,adapted.getValue("spacer").w,0.01)
        assertEquals(450.0,adapted.getValue("card").w,0.01)

        val orthoEq=listOf(
            zero("icon","l"),zero("icon","t"),
            PptxSmartArtConstraints.Equation(k("icon","w"),null,constant=350.0),
            PptxSmartArtConstraints.Equation(k("icon","h"),null,constant=600.0)
        )
        val orthoRules=listOf(
            PptxSmartArtConstraints.Rule(k("icon","w"),floorVal=20.0),
            PptxSmartArtConstraints.Rule(k("icon","h"),floorVal=20.0)
        )
        val orthoAdapted=PptxSmartArtConstraints.solveAdaptive(400.0,300.0,listOf("icon"),orthoEq,orthoRules)
        assertEquals(350.0,orthoAdapted.getValue("icon").w,0.01)
        assertEquals(300.0,orthoAdapted.getValue("icon").h,0.01)

        assertThrows(IOException::class.java) {
            PptxSmartArtConstraints.solveAdaptive(200.0,300.0,listOf("spacer","card"),base,rules)
        }
    }
    @Test fun maximumOnlyRuleCapsResolvedParentReferenceAndKeepsOtherAxis() {
        val equations=listOf(zero("a","l"),zero("a","t"),e("a","w","","w"),e("a","h","","h"))
        val rules=listOf(PptxSmartArtConstraints.Rule(k("a","w"),maxVal=300.0))
        val result=PptxSmartArtConstraints.solveAdaptive(800.0,400.0,listOf("a"),equations,rules)
        assertEquals(300.0,result.getValue("a").w,0.001)
        assertEquals(400.0,result.getValue("a").h,0.001)
    }
    @Test fun flatRuleSelectorsDoNotApplyDataNodeRulesToTransitions() {
        assertTrue(PptxSmartArtLayout.matchesRulePoint("all","sibTrans"))
        assertTrue(PptxSmartArtLayout.matchesRulePoint("node","node"))
        assertFalse(PptxSmartArtLayout.matchesRulePoint("node","sibTrans"))
        assertFalse(PptxSmartArtLayout.matchesRulePoint("asst","node"))
        assertTrue(PptxSmartArtLayout.matchesRulePoint("sibTrans","sibTrans"))
        assertFalse(PptxSmartArtLayout.matchesRulePoint("sibTrans","node"))
    }
    @Test fun compositeAdaptiveRulesOnlyCapSlotsOfMatchingPointRole() {
        val base=listOf(zero("node","l"),zero("node","t"),e("node","w","","w"),e("node","h","","h"),
            zero("assistant","l"),zero("assistant","t"),e("assistant","w","","w"),e("assistant","h","","h"))
        val rules=listOf(PptxSmartArtConstraints.Rule(k("","w"),ptType="asst",maxVal=200.0))
        val result=PptxSmartArtConstraints.solveAdaptive(800.0,400.0,listOf("node","assistant"),base,rules,
            mapOf("node" to "node","assistant" to "asst"))
        assertEquals(800.0,result.getValue("node").w,0.001)
        assertEquals(200.0,result.getValue("assistant").w,0.001)
    }
}
