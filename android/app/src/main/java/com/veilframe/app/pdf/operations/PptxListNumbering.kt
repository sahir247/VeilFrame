package com.veilframe.app.pdf.operations

import java.util.Locale

/** One counter per paragraph level within one text body. Repeated start
 * attributes identifying the same sequence continue; a different explicit
 * start or scheme opens a new sequence. Parent advances retire sublists. */
internal class PptxListNumbering {
    private data class Counter(val scheme: String,val start: Int,var next: Int)
    private val counters=arrayOfNulls<Counter>(9)
    fun next(level: Int,scheme: String?,inheritedStart: Int=1,explicitStart: Int?=null,hasText: Boolean=true): String? {
        if(level !in counters.indices) throw OfficeTextEncodingException("Invalid slide list level")
        for(i in level+1 until counters.size) counters[i]=null
        if(scheme==null || !hasText) {
            counters[level]=null
            return null
        }
        val start=explicitStart ?: inheritedStart
        if(start !in 1..32767) throw OfficeTextEncodingException("Invalid slide list start")
        val old=counters[level]
        val counter=if(old==null || old.scheme!=scheme || explicitStart!=null && old.start!=start)
            Counter(scheme,start,start).also { counters[level]=it } else old
        if(counter.next !in 1..32767) throw OfficeTextEncodingException("Slide list numbering exceeds budget")
        return format(scheme,counter.next++)
    }

    companion object {
        private val admittedSchemes=buildSet {
            addAll(listOf("arabicPlain","arabicDbPlain","arabicDbPeriod"))
            for(prefix in listOf("arabic","alphaLc","alphaUc","romanLc","romanUc"))
                for(suffix in listOf("Period","ParenBoth","ParenRight")) add(prefix+suffix)
        }
        internal fun format(scheme: String,value: Int): String {
            if(scheme !in admittedSchemes) throw OfficeTextEncodingException("Unsupported slide numbering scheme: "+scheme)
            if(value !in 1..32767) throw OfficeTextEncodingException("Slide list numbering exceeds budget")
            val prefix=when {
                scheme.startsWith("arabicDb") -> value.toString().map { (it.code-'0'.code+0xff10).toChar() }.joinToString("")
                scheme in setOf("arabicPlain","arabicPeriod","arabicParenBoth","arabicParenRight") -> value.toString()
                scheme.startsWith("alphaLc") || scheme.startsWith("alphaUc") -> {
                    // ECMA-376 uses repeated letters: 27=aa, 53=aaa.
                    val repeats=(value-1)/26+1
                    if(repeats>64) throw OfficeTextEncodingException("Alphabetic list label exceeds budget")
                    val letter=('a'.code+(value-1)%26).toChar().toString().repeat(repeats)
                    if(scheme.startsWith("alphaUc")) letter.uppercase(Locale.ROOT) else letter
                }
                scheme.startsWith("romanLc") || scheme.startsWith("romanUc") -> {
                    if(value>3999) throw OfficeTextEncodingException("Roman list label exceeds supported range")
                    var n=value
                    val result=StringBuilder()
                    for((amount,symbol) in listOf(1000 to "M",900 to "CM",500 to "D",400 to "CD",
                        100 to "C",90 to "XC",50 to "L",40 to "XL",10 to "X",9 to "IX",5 to "V",4 to "IV",1 to "I")) {
                        while(n>=amount) { result.append(symbol);n-=amount }
                    }
                    if(scheme.startsWith("romanLc")) result.toString().lowercase(Locale.ROOT) else result.toString()
                }
                else -> throw OfficeTextEncodingException("Unsupported slide numbering scheme: "+scheme)
            }
            return when {
                scheme=="arabicDbPeriod" -> prefix+"．"
                scheme=="arabicDbPlain" || scheme=="arabicPlain" -> prefix
                scheme.endsWith("ParenBoth") -> "("+prefix+")"
                scheme.endsWith("ParenRight") -> prefix+")"
                scheme.endsWith("Period") -> prefix+"."
                else -> throw OfficeTextEncodingException("Unsupported slide numbering punctuation: "+scheme)
            }
        }
    }
}
