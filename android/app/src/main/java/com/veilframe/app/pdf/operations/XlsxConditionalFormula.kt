package com.veilframe.app.pdf.operations

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.util.Locale

/** Small, deterministic saved-value formula interpreter. No POI workbook
 * recalc, external references, macros, dates/clock, or dynamic functions.
 * All missing/error/text operands are unavailable (not coerced to zero). */
internal object XlsxConditionalFormula {
    private val math=MathContext.DECIMAL128
    private val zero=BigDecimal.ZERO
    private val one=BigDecimal.ONE
    private fun bool(value: Boolean)=if(value) one else zero
    private fun bounded(n: BigDecimal): BigDecimal? =
        n.takeIf { it.precision()<=128 && it.scale() in -400..400 }
    /** Newton iteration on a base-10 normalized positive decimal.
     * Avoid Math.sqrt on the original magnitude (overflow/underflow on Android). */
    private fun squareRoot(n: BigDecimal): BigDecimal? {
        if(n.signum()<0) return null
        if(n.signum()==0) return zero
        val exponent=n.precision()-n.scale()-1
        val half=Math.floorDiv(exponent,2)
        val normalized=n.scaleByPowerOfTen(-2*half)
        val work=MathContext(42,RoundingMode.HALF_EVEN)
        val two=BigDecimal(2)
        var estimate=BigDecimal.valueOf(kotlin.math.sqrt(normalized.toDouble()))
        repeat(8) { estimate=estimate.add(normalized.divide(estimate,work),work).divide(two,work) }
        return bounded(estimate.scaleByPowerOfTen(half).round(math).stripTrailingZeros())
    }

    /** Exact centered numerator n*sum(d²)-sum(d)² avoids loss of small differences
     * at large offsets. Keep the existing square magnitude and input budgets. */
    private fun variance(values: List<BigDecimal>,sample: Boolean): BigDecimal? {
        if(values.isEmpty() || sample && values.size<2 || values.any { bounded(it)==null }) return null
        val origin=values.first()
        var sum=zero
        var squares=zero
        for(v in values) {
            val delta=bounded(v.subtract(origin)) ?: return null
            val square=bounded(delta.multiply(delta)) ?: return null
            sum=bounded(sum.add(delta)) ?: return null
            squares=bounded(squares.add(square)) ?: return null
        }
        val count=BigDecimal(values.size)
        val numerator=squares.multiply(count).subtract(sum.multiply(sum))
        if(numerator.signum()<0) return null
        val divisor=count.multiply(BigDecimal(values.size-if(sample) 1 else 0))
        return bounded(numerator.divide(divisor,math).stripTrailingZeros())
    }

    data class Context(val row: Int,val col: Int,val raw: BigDecimal?,
        val lookup: (Int,Int)->BigDecimal?) {
        fun at(r: Int,c: Int): BigDecimal? =
            if(r !in 0..1048575 || c !in 0..16383) null else if(r==row && c==col) raw else lookup(r,c)
    }
    sealed interface Expression {
        val needsLookup: Boolean
        val cost: Int
        fun evaluate(c: Context): BigDecimal?
    }
    private data class Literal(val value: BigDecimal): Expression {
        override val needsLookup=false
        override val cost=1
        override fun evaluate(c: Context)=value
    }
    private data class Cell(val row: Int,val col: Int,val fixedRow: Boolean,val fixedCol: Boolean,
        val anchorRow: Int,val anchorCol: Int): Expression {
        override val needsLookup get()=fixedRow || fixedCol || row!=anchorRow || col!=anchorCol
        override val cost=1
        fun position(c: Context)= (if(fixedRow) row else row+c.row-anchorRow) to
            (if(fixedCol) col else col+c.col-anchorCol)
        override fun evaluate(c: Context): BigDecimal? {
            val (r,k)=position(c)
            return c.at(r,k)
        }
    }
    private data class Range(val first: Cell,val last: Cell): Expression {
        override val needsLookup=true
        // Charge worst-case visits before each conditional evaluation.
        override val cost=256
        override fun evaluate(c: Context): BigDecimal?=null
        private fun bounds(c: Context): List<Int>? {
            val (r0,k0)=first.position(c);val (r1,k1)=last.position(c)
            val lo=minOf(r0,r1);val hi=maxOf(r0,r1)
            val left=minOf(k0,k1);val right=maxOf(k0,k1)
            if(lo<0 || hi>1048575 || left<0 || right>16383 ||
                (hi-lo+1).toLong()*(right-left+1)>256) return null
            return listOf(lo,hi,left,right)
        }
        fun shape(c: Context): Pair<Int,Int>? {
            val (lo,hi,left,right)=bounds(c) ?: return null
            return (hi-lo+1) to (right-left+1)
        }
        fun values(c: Context): List<BigDecimal>? {
            val (lo,hi,left,right)=bounds(c) ?: return null
            return buildList {
                for(r in lo..hi) for(k in left..right) add(c.at(r,k)?.let(::bounded) ?: return null)
            }
        }
    }
    private data class Coordinate(val rows: Boolean,val reference: Cell?=null): Expression {
        // ROW/COLUMN depend on reference position, not its saved cell value.
        override val needsLookup=false
        override val cost=1+(reference?.cost ?: 0)
        override fun evaluate(c: Context): BigDecimal? {
            val (r,k)=reference?.position(c) ?: (c.row to c.col)
            if(r !in 0..1048575 || k !in 0..16383) return null
            return BigDecimal((if(rows)r else k)+1)
        }
    }
    private data class Unary(val op: String,val value: Expression): Expression {
        override val needsLookup get()=value.needsLookup
        override val cost get()=value.cost+1
        override fun evaluate(c: Context): BigDecimal? {
            val v=value.evaluate(c) ?: return null
            return when(op) { "+"->v;"-"->v.negate(math);"%"->bounded(v.movePointLeft(2));else->null }
        }
    }
    private data class Binary(val left: Expression,val op: String,val right: Expression): Expression {
        override val needsLookup get()=left.needsLookup || right.needsLookup
        override val cost get()=left.cost+right.cost+1
        override fun evaluate(c: Context): BigDecimal? {
            val a=left.evaluate(c) ?: return null
            val b=right.evaluate(c) ?: return null
            return try {
                bounded(when(op) {
                    "+" -> a.add(b,math)
                    "-" -> a.subtract(b,math)
                    "*" -> a.multiply(b,math)
                    "/" -> a.divide(b,math)
                    "^" -> { val exp=b.intValueExact();if(exp !in -32..32) return null;a.pow(exp,math) }
                    "=" -> bool(a.compareTo(b)==0)
                    "<>" -> bool(a.compareTo(b)!=0)
                    "<" -> bool(a<b)
                    ">" -> bool(a>b)
                    "<=" -> bool(a<=b)
                    ">=" -> bool(a>=b)
                    else -> return null
                })
            } catch (_: ArithmeticException) { null }
        }
    }
    // Quoted criteria are admitted only in criterion argument slots, never
    // as general text values. No wildcard, concatenation or coercion.
    private data class NumericCriterion(val op: String,val value: BigDecimal): Expression {
        override val needsLookup=false
        override val cost=1
        override fun evaluate(c: Context): BigDecimal?=null
        fun matches(n: BigDecimal): Boolean {
            val cmp=n.compareTo(value)
            return when(op) {
                "=" -> cmp==0
                "<>" -> cmp!=0
                "<" -> cmp<0
                ">" -> cmp>0
                "<=" -> cmp<=0
                ">=" -> cmp>=0
                else -> false
            }
        }
    }
    private val conditionalAggregates=setOf("COUNTIF","SUMIF","AVERAGEIF","COUNTIFS","SUMIFS","AVERAGEIFS","MINIFS","MAXIFS")
    private fun criterionSlot(name: String,index: Int): Boolean = when(name) {
        "COUNTIF","SUMIF","AVERAGEIF" -> index==1
        "COUNTIFS" -> index%2==1
        "SUMIFS","AVERAGEIFS","MINIFS","MAXIFS" -> index>=2 && index%2==0
        else -> false
    }
    private data class ConditionalAggregate(val name: String,val args: List<Expression>): Expression {
        override val needsLookup=true
        override val cost=1+args.sumOf { it.cost }
        override fun evaluate(c: Context): BigDecimal? {
            val count=name.startsWith("COUNT")
            val multiple=name.endsWith("IFS")
            val firstRange=if(multiple && !count) 1 else 0
            val criteriaRange=args[firstRange] as Range
            val shape=criteriaRange.shape(c) ?: return null
            val selected=BooleanArray(shape.first*shape.second) { true }
            val last=if(multiple) args.size else 2
            for(i in firstRange until last step 2) {
                val range=args[i] as Range
                if(range.shape(c)!=shape) return null
                val values=range.values(c) ?: return null
                val criterion=args[i+1]
                val predicate=if(criterion is NumericCriterion) criterion
                    else NumericCriterion("=",criterion.evaluate(c)?.let(::bounded) ?: return null)
                for(j in selected.indices) selected[j]=selected[j] && predicate.matches(values[j])
            }
            if(count) return BigDecimal(selected.count { it })
            val data=if(multiple) args[0] as Range else (args.getOrNull(2) as? Range ?: criteriaRange)
            // The single-criterion Excel functions can expand a mismatched
            // result range from its top-left cell; this subset refuses it.
            if(data.shape(c)!=shape) return null
            val values=data.values(c) ?: return null
            if(name=="MINIFS" || name=="MAXIFS") {
                val matched=values.filterIndexed { i,_->selected[i] }
                return (if(name=="MINIFS") matched.minOrNull() else matched.maxOrNull()) ?: zero
            }
            var sum=zero
            var matches=0
            for(i in selected.indices) if(selected[i]) {
                sum=bounded(sum.add(values[i],math)) ?: return null
                matches++
            }
            return if(name.startsWith("AVERAGE")) {
                if(matches==0) null else bounded(sum.divide(BigDecimal(matches),math))
            } else sum
        }
    }
    private data class Call(val name: String,val args: List<Expression>): Expression {
        override val needsLookup get()=args.any { it.needsLookup }
        override val cost get()=1+args.sumOf { it.cost }
        override fun evaluate(c: Context): BigDecimal? {
            // IF evaluates only the chosen branch. Missing saved values in
            // the condition or chosen branch still fail closed.
            if(name=="IF") {
                val condition=args[0].evaluate(c) ?: return null
                return args[if(condition.signum()!=0) 1 else 2].evaluate(c)
            }
            // Keep data ranges separate from scalar rank/percentile arguments.
            // A missing saved numeric operand remains unavailable, never zero.
            if(name in setOf("LARGE","SMALL","PERCENTILE.INC","PERCENTILE.EXC","QUARTILE.INC","QUARTILE.EXC","RANK.EQ","RANK.AVG","RANK")) {
                val rank=name.startsWith("RANK")
                val data=args[if(rank) 1 else 0] as? Range ?: return null
                val values=data.values(c)?.sorted() ?: return null
                if(values.isEmpty() || values.any { bounded(it)==null }) return null
                val scalar=args[if(rank) 0 else 1].evaluate(c)?.let(::bounded) ?: return null
                return try {
                    if(rank) {
                        val order=if(args.size==3) args[2].evaluate(c) ?: return null else zero
                        val before=values.count { if(order.signum()==0) it>scalar else it<scalar }
                        val equal=values.count { it.compareTo(scalar)==0 }
                        if(equal==0) return null
                        val first=BigDecimal(before+1)
                        if(name=="RANK.AVG") first.add(BigDecimal(equal-1).divide(BigDecimal(2))) else first
                    } else if(name=="LARGE" || name=="SMALL") {
                        val k=scalar.intValueExact()
                        if(k !in 1..values.size) return null
                        values[if(name=="LARGE") values.size-k else k-1]
                    } else {
                        val exclusive=name.endsWith(".EXC")
                        val k=if(name.startsWith("QUARTILE")) {
                            val q=scalar.intValueExact()
                            if(q !in (if(exclusive) 1..3 else 0..4)) return null
                            BigDecimal(q).divide(BigDecimal(4))
                        } else scalar
                        if(k<zero || k>one || exclusive && (k==zero || k==one)) return null
                        val position=if(exclusive) k.multiply(BigDecimal(values.size+1)).subtract(one)
                            else k.multiply(BigDecimal(values.size-1))
                        if(position<zero || position>BigDecimal(values.lastIndex)) return null
                        val lower=position.setScale(0,RoundingMode.FLOOR).intValueExact()
                        val fraction=position.subtract(BigDecimal(lower))
                        if(fraction.signum()==0) values[lower]
                        else bounded(values[lower].add(values[lower+1].subtract(values[lower]).multiply(fraction)).round(math))
                    }
                } catch (_: ArithmeticException) { null }
            }
            if(name=="SUMPRODUCT") {
                val ranges=args.map { it as? Range ?: return null }
                val shape=ranges.first().shape(c) ?: return null
                if(ranges.any { it.shape(c)!=shape }) return null
                val arrays=ranges.map { it.values(c) ?: return null }
                var sum=zero
                for(i in arrays.first().indices) {
                    var product=one
                    for(array in arrays) product=bounded(product.multiply(array[i],math)) ?: return null
                    sum=bounded(sum.add(product,math)) ?: return null
                }
                return sum
            }
            val values=mutableListOf<BigDecimal>()
            for(arg in args) {
                if(arg is Range) values.addAll(arg.values(c) ?: return null)
                else values.add(arg.evaluate(c) ?: return null)
            }
            return try {
                bounded(when(name) {
                    "AND" -> bool(values.all { it.signum()!=0 })
                    "OR" -> bool(values.any { it.signum()!=0 })
                    "NOT" -> bool(values.single().signum()==0)
                    "ABS" -> values.single().abs(math)
                    "SIGN" -> BigDecimal.valueOf(values.single().signum().toLong())
                    "EVEN","ODD" -> {
                        val v=values.single()
                        var magnitude=v.abs().setScale(0,RoundingMode.CEILING)
                        val odd=magnitude.remainder(BigDecimal(2)).signum()!=0
                        if(odd!=(name=="ODD")) magnitude=magnitude.add(one)
                        if(v.signum()<0) magnitude.negate() else magnitude
                    }
                    "CEILING.MATH","FLOOR.MATH" -> {
                        val v=values[0]
                        val step=values.getOrNull(1)?.abs() ?: one
                        if(step.signum()==0) return zero
                        val mode=values.getOrNull(2)?.signum() ?: 0
                        val rounding=if(name=="CEILING.MATH") {
                            if(v.signum()<0 && mode!=0) RoundingMode.FLOOR else RoundingMode.CEILING
                        } else {
                            if(v.signum()<0 && mode!=0) RoundingMode.CEILING else RoundingMode.FLOOR
                        }
                        v.divide(step,0,rounding).multiply(step)
                    }
                    "INT" -> values.single().setScale(0,RoundingMode.FLOOR)
                    "ROUND","ROUNDUP","ROUNDDOWN","TRUNC" -> {
                        val digits=values.getOrNull(1)?.intValueExact() ?: 0
                        if(digits !in -64..64) return null
                        val mode=when(name) {
                            "ROUND" -> RoundingMode.HALF_UP
                            "ROUNDUP" -> RoundingMode.UP
                            else -> RoundingMode.DOWN
                        }
                        values[0].setScale(digits,mode)
                    }
                    "POWER" -> {
                        val exp=values[1].intValueExact()
                        if(exp !in -32..32) return null
                        values[0].pow(exp,math)
                    }
                    "PRODUCT" -> {
                        var result=one
                        for(v in values) result=bounded(result.multiply(v,math)) ?: return null
                        result
                    }
                    "MOD" -> {
                        val a=values[0];val b=values[1]
                        // Exact remainder avoids cancellation from rounding a large quotient product.
                        val remainder=a.remainder(b)
                        if(remainder.signum()!=0 && remainder.signum()!=b.signum())
                            remainder.add(b) else remainder
                    }
                    "QUOTIENT" -> values[0].divideToIntegralValue(values[1]).setScale(0)
                    "MROUND" -> {
                        val v=values[0];val multiple=values[1]
                        if(multiple.signum()==0 || v.signum()==0) zero
                        else {
                            if(v.signum()!=multiple.signum()) return null
                            v.divide(multiple,0,RoundingMode.HALF_UP).multiply(multiple)
                        }
                    }
                    "GCD","LCM" -> {
                        var result=if(name=="GCD") java.math.BigInteger.ZERO else java.math.BigInteger.ONE
                        for(v in values) {
                            if(v.signum()<0 || v>=BigDecimal("9007199254740992")) return null
                            val n=v.toBigInteger()
                            result=if(name=="GCD") result.gcd(n)
                                else if(result.signum()==0 || n.signum()==0) java.math.BigInteger.ZERO
                                else result.divide(result.gcd(n)).multiply(n)
                            if(result.bitLength()>53) return null
                        }
                        BigDecimal(result)
                    }
                    "SUMSQ" -> {
                        var sum=zero
                        for(v in values) {
                            val square=bounded(v.multiply(v,math)) ?: return null
                            sum=bounded(sum.add(square,math)) ?: return null
                        }
                        sum
                    }
                    "SQRT" -> squareRoot(values.single()) ?: return null
                    "VAR.P","VAR.S","STDEV.P","STDEV.S" -> {
                        val result=variance(values,name.endsWith(".S")) ?: return null
                        if(name.startsWith("STDEV")) squareRoot(result) ?: return null else result
                    }
                    "MEDIAN" -> {
                        val sorted=values.sorted()
                        val middle=sorted.size/2
                        if(sorted.size%2==1) sorted[middle]
                        else sorted[middle-1].add(sorted[middle],math).divide(BigDecimal(2),math)
                    }
                    "COUNT" -> BigDecimal(values.size)
                    "MIN" -> values.minOrNull() ?: return null
                    "MAX" -> values.maxOrNull() ?: return null
                    "SUM" -> values.fold(zero) { a,b->a.add(b,math) }
                    "AVERAGE" -> values.fold(zero) { a,b->a.add(b,math) }.divide(BigDecimal(values.size),math)
                    else -> return null
                })
            } catch (_: ArithmeticException) { null }
        }
    }
    private class Invalid: RuntimeException()
    private class Parser(private val text: String,private val anchorRow: Int,private val anchorCol: Int) {
        // A reference token must be complete. Do not remove whitespace,
        // which would incorrectly turn an invalid intersection into A1.
        private val token=Regex("""\s*(?:(\$?[A-Za-z]{1,3}\$?[1-9][0-9]{0,6})(?![A-Za-z0-9_.])|([A-Za-z_][A-Za-z_0-9.]*)|((?:[0-9]+(?:\.[0-9]*)?|\.[0-9]+)(?:[eE][+-]?[0-9]+)?)|("[^"]*")|(<=|>=|<>|[=<>+*/^%(),:-]))""")
        private val tokens=buildList {
            var pos=0
            while(pos<text.length) {
                if(text.substring(pos).isBlank()) break
                val m=token.matchAt(text,pos) ?: throw Invalid()
                add(m.groupValues.drop(1).first { it.isNotEmpty() })
                if(size>128) throw Invalid()
                pos=m.range.last+1
            }
        }
        private var i=0
        private var depth=0
        private var nodes=0
        private fun <T: Expression> admit(e:T): T {
            if(++nodes>64 || e.cost>2048 ||
                e is Binary && (e.left is Range || e.right is Range) ||
                e is Unary && e.value is Range) throw Invalid()
            return e
        }
        private fun peek()=tokens.getOrNull(i)
        private fun pop()=tokens.getOrNull(i++) ?: throw Invalid()
        private fun take(s: String): Boolean { if(peek()!=s) return false;i++;return true }
        private fun expect(s: String) { if(!take(s)) throw Invalid() }
        private fun <T> nested(f: ()->T): T {
            if(++depth>16) throw Invalid()
            try { return f() } finally { depth-- }
        }
        fun parse(): Expression {
            val result=comparison()
            if(i!=tokens.size || result is Range) throw Invalid()
            return result
        }
        private fun comparison(): Expression {
            val left=add()
            val op=peek()
            return if(op in setOf("=","<>","<",">","<=",">=")) {
                pop();admit(Binary(left,requireNotNull(op),add()))
            } else left
        }
        private fun add(): Expression {
            var e=product()
            while(peek() in setOf("+","-")) e=admit(Binary(e,pop(),product()))
            return e
        }
        private fun product(): Expression {
            var e=power()
            while(peek() in setOf("*","/")) e=admit(Binary(e,pop(),power()))
            return e
        }
        // Excel evaluates unary minus before exponentiation and repeated
        // exponentiation left-to-right.
        private fun power(): Expression {
            var e=unary()
            while(take("^")) e=admit(Binary(e,"^",unary()))
            return e
        }
        private fun unary(): Expression {
            if(peek() in setOf("+","-")) return admit(Unary(pop(),nested { unary() }))
            var e=atom()
            if(take("%")) e=admit(Unary("%",e))
            return e
        }
        private val address=Regex("""(\$?)([A-Za-z]{1,3})(\$?)([1-9][0-9]{0,6})""")
        private fun cell(s: String): Cell? {
            val m=address.matchEntire(s) ?: return null
            val r=m.groupValues[4].toIntOrNull()?.minus(1) ?: throw Invalid()
            val c=m.groupValues[2].uppercase(Locale.ROOT).fold(0) { n,ch->n*26+ch.code-'A'.code+1 }-1
            if(r !in 0..1048575 || c !in 0..16383) throw Invalid()
            return admit(Cell(r,c,m.groupValues[3].isNotEmpty(),m.groupValues[1].isNotEmpty(),anchorRow,anchorCol))
        }
        private fun atom(): Expression {
            if(take("(")) {
                val value=nested { comparison() }
                expect(")")
                return value
            }
            val s=pop()
            val n=XlsxConditionalFormatting.number(s)
            if(n!=null) return admit(Literal(n))
            val name=s.uppercase(Locale.ROOT)
            if(name in setOf("TRUE","FALSE") && peek()!="(") return admit(Literal(bool(name=="TRUE")))
            if(take("(")) {
                val args=mutableListOf<Expression>()
                if(!take(")")) {
                    do {
                        if(args.size>=8) throw Invalid()
                        val index=args.size
                        if(criterionSlot(name,index) && peek()?.startsWith('"')==true) {
                            val raw=pop().removeSurrounding("\"").trim()
                            val op=listOf("<=",">=","<>","=","<",">").firstOrNull { raw.startsWith(it) }
                            val operand=if(op==null) raw else raw.substring(op.length).trim()
                            val number=XlsxConditionalFormatting.number(operand)?.let(::bounded) ?: throw Invalid()
                            args.add(admit(NumericCriterion(op ?: "=",number)))
                        } else args.add(nested { comparison() })
                    } while(take(","))
                    expect(")")
                }
                if(name in setOf("ROW","COLUMN")) {
                    if(args.isEmpty()) return admit(Coordinate(name=="ROW"))
                    val reference=args.singleOrNull() as? Cell ?: throw Invalid()
                    return admit(Coordinate(name=="ROW",reference))
                }
                if(name in setOf("TRUE","FALSE") && args.isEmpty()) return admit(Literal(bool(name=="TRUE")))
                if(name in conditionalAggregates) {
                    val count=name.startsWith("COUNT")
                    val multiple=name.endsWith("IFS")
                    val validSize=if(!multiple) args.size in (if(count) 2..2 else 2..3)
                        else if(count) args.size in 2..8 && args.size%2==0
                        else args.size in 3..7 && args.size%2==1
                    if(!validSize || args.withIndex().any { (index,arg) ->
                            if(criterionSlot(name,index)) arg is Range else arg !is Range
                        }) throw Invalid()
                    return admit(ConditionalAggregate(name,args))
                }
                if(name=="SUMPRODUCT") {
                    if(args.isEmpty() || args.any { it !is Range }) throw Invalid()
                    return admit(Call(name,args))
                }
                val aggregate=name in setOf("COUNT","SUM","AVERAGE","MIN","MAX","PRODUCT","SUMSQ","MEDIAN","VAR.P","VAR.S","STDEV.P","STDEV.S","GCD","LCM")
                val rank=name in setOf("RANK","RANK.EQ","RANK.AVG")
                val percentile=name in setOf("LARGE","SMALL","PERCENTILE.INC","PERCENTILE.EXC","QUARTILE.INC","QUARTILE.EXC")
                if(rank || percentile) {
                    if(args.size !in (if(rank) 2..3 else 2..2) ||
                        args[if(rank) 1 else 0] !is Range ||
                        args.withIndex().any { (i,e) -> i!=(if(rank) 1 else 0) && e is Range }) throw Invalid()
                    return admit(Call(name,args))
                }
                if(args.any { it is Range } && !aggregate) throw Invalid()
                val valid=when(name) {
                    "COUNT","SUM","AVERAGE","MIN","MAX","PRODUCT","SUMSQ","MEDIAN","VAR.P","VAR.S","STDEV.P","STDEV.S","AND","OR","GCD","LCM" -> args.isNotEmpty()
                    "ABS","NOT","SIGN","INT","EVEN","ODD","SQRT" -> args.size==1
                    "CEILING.MATH","FLOOR.MATH" -> args.size in 1..3
                    "ROUND","ROUNDUP","ROUNDDOWN","MOD","POWER","QUOTIENT","MROUND" -> args.size==2
                    "TRUNC" -> args.size in 1..2
                    "IF" -> args.size==3
                    else -> false
                }
                if(!valid) throw Invalid()
                return admit(Call(name,args))
            }
            val first=cell(s) ?: throw Invalid()
            if(take(":")) {
                val last=cell(pop()) ?: throw Invalid()
                return admit(Range(first,last))
            }
            return first
        }
    }
    fun parse(source: String,anchorRow: Int,anchorCol: Int): Expression? {
        if(source.length !in 1..256) return null
        return try { Parser(source,anchorRow,anchorCol).parse() } catch (_: Invalid) { null }
    }
}
