package com.veilframe.app.pdf.operations

import android.content.Context
import android.os.Build
import com.tom_roush.fontbox.ttf.TTFParser
import com.tom_roush.fontbox.ttf.TrueTypeFont
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import java.io.File
import java.io.IOException

/**
 * Invisible OCR text must round-trip exact logical Unicode; no missing-glyph
 * substitution. Bundled static OFL TrueType fonts are the deterministic path.
 * Additional compatible system TrueType fonts may extend device coverage.
 */
internal class SearchableOcrFonts(private val context: Context, private val document: PDDocument,
    private val discoverFonts: ()->List<File> = ::discoverOcrSystemFonts) : AutoCloseable {
    // Assets live in res/font for XML and ResourcesCompat lookup, while PDFBox embeds their raw TTF stream directly.
    @android.annotation.SuppressLint("ResourceType")
    private val candidates = listOf<() -> PDType0Font>(
        { context.assets.open("fonts/Helvetica-Regular.ttf").use { PDType0Font.load(document,it) } },
        { context.assets.open("fonts/ocr/NotoSans-Regular.ttf").use { PDType0Font.load(document,it) } },
        { context.assets.open("fonts/ocr/NotoSansDevanagari-Regular.ttf").use { PDType0Font.load(document,it) } },
        { context.assets.open("fonts/ocr/NotoSansBengali-Regular.ttf").use { PDType0Font.load(document,it) } },
        { context.assets.open("fonts/ocr/NotoSansArabic-Regular.ttf").use { PDType0Font.load(document,it) } },
        { context.assets.open("fonts/ocr/NotoSansHebrew-Regular.ttf").use { PDType0Font.load(document,it) } },
        { context.resources.openRawResource(com.veilframe.app.R.font.font_sans).use { PDType0Font.load(document,it) } },
        { context.resources.openRawResource(com.veilframe.app.R.font.font_serif).use { PDType0Font.load(document,it) } },
        { context.resources.openRawResource(com.veilframe.app.R.font.font_mono).use { PDType0Font.load(document,it) } }
    ).map { loader -> lazy { attempt(loader) } }

    // Only static glyf-based system fonts with explicit unrestricted embedding
    // permissions. CFF and variable fonts remain unsupported.
    private val installedFontFiles by lazy {
        val files = discoverFonts()
        files.filter { it.isFile &&
            (it.name.startsWith("NotoSans") || it.name.startsWith("DroidSansFallback")) &&
            !it.name.contains("Bold",true) && !it.name.contains("Italic",true) }
            .distinctBy { it.absolutePath }.sortedBy { it.absolutePath }
    }
    private val systemFiles by lazy {
        installedFontFiles.filter { it.extension.equals("ttf",true) && it.length() in 1..16_777_216L }.take(128)
    }
    private var collectionFallback: SearchableOcrCollectionFonts? = null
    private val loaded = linkedMapOf<File,PDType0Font>()
    private val rejected = hashSetOf<File>()
    private val owned = ArrayList<TrueTypeFont>()
    private var closed = false

    data class Run(val text: String,val font: PDType0Font,val width: Float)
    private fun width(font: PDType0Font,text: String): Pair<PDType0Font,Float>? {
        val value=attempt { font.getStringWidth(text)/1000f } ?: return null
        return if(value.isFinite() && value>0f) font to value else null
    }
    private fun available(text: String): Pair<PDType0Font,Float>? {
        for(candidate in candidates) candidate.value?.let { width(it,text)?.let { match -> return match } }
        for(font in loaded.values) width(font,text)?.let { return it }
        return collectionFallback?.findLoaded(text)
    }

    /** Preserve each extended grapheme cluster. If no single font admits
     * the entire word, use bundled/already loaded faces; never split a
     * combining cluster or repeatedly parse the entire system font set. */
    fun selectRuns(text: String): List<Run> {
        check(!closed)
        require(text.isNotBlank() && text.length<=16384)
        val known=available(text)
        if(known!=null) return listOf(Run(text,known.first,known.second))
        // Bundled mixed-script words should not need native system-font
        // enumeration. Only probe installed fonts if known faces cannot
        // cover the word by complete grapheme clusters.
        splitAvailable(text)?.let { return it }
        try {
            val single=select(text)
            return listOf(Run(text,single.first,single.second))
        } catch (_: NoCompatibleFont) {
            // A word can need two different installed static faces. Use
            // the existing full-face admission for each missing grapheme,
            // with a bounded number of discovery attempts per word.
            return splitAvailable(text,discoverMissing=true) ?: throw NoCompatibleFont()
        }
    }

    private fun splitAvailable(text: String,discoverMissing: Boolean=false): List<Run>? {
        val iterator=android.icu.text.BreakIterator.getCharacterInstance(java.util.Locale.ROOT)
        iterator.setText(text)
        val runs=mutableListOf<Run>()
        var start=iterator.first()
        var clusters=0
        var discoveries=0
        while(true) {
            val end=iterator.next()
            if(end==android.icu.text.BreakIterator.DONE) break
            if(++clusters>256) return null
            if(end<=start || end>text.length || end<text.length && Character.isLowSurrogate(text[end]))
                throw IOException("Invalid OCR grapheme boundary")
            val part=text.substring(start,end)
            val last=runs.lastOrNull()
            val same=last?.let { width(it.font,part) }
            val match=same ?: available(part) ?: if(discoverMissing && ++discoveries<=16) {
                try { select(part) } catch (_: NoCompatibleFont) { return null }
            } else return null
            val (font,w)=match
            if(last!=null && font===last.font) {
                val combined=last.text+part
                val total=width(font,combined)?.second ?: throw IOException("Mixed OCR font width changed")
                runs[runs.lastIndex]=Run(combined,font,total)
            } else runs.add(Run(part,font,w))
            start=end
        }
        if(start!=text.length || runs.isEmpty() || runs.joinToString("") { it.text }!=text)
            throw IOException("Incomplete mixed OCR font selection")
        return runs
    }
    private class NoCompatibleFont: IOException(
        "Searchable PDF has no compatible embeddable font for all recognized characters; export refused")

    fun select(text: String): Pair<PDType0Font,Float> {
        check(!closed)
        require(text.isNotBlank() && text.length <= 16384) { "Invalid OCR word length" }
        available(text)?.let { return it }
        // Inspect cmap before embedding. Keep only fonts actually used, with
        // a bounded count. Do not register every installed font in the PDF.
        for (file in systemFiles) {
            if (loaded.size >= 12) break
            if (file in loaded || file in rejected) continue
            val parsed = attempt { TTFParser(false,true).parse(file) }
            if (parsed == null) { rejected.add(file); continue }
            var retained = false
            try {
                val tables = parsed.tableMap
                if ("glyf" !in tables || "fvar" in tables || "CFF " in tables ||
                    "CFF2" in tables || parsed.getOS2Windows()?.getFsType()?.toInt() != 0) {
                    rejected.add(file)
                    continue
                }
                val cmap = attempt { parsed.unicodeCmapLookup } ?: continue
                if (!text.codePoints().allMatch { cmap.getGlyphId(it) > 0 }) continue
                val font = attempt { PDType0Font.load(document,parsed,true) }
                if (font == null) { rejected.add(file); continue }
                owned.add(parsed)
                retained = true
                loaded[file] = font
                width(font,text)?.let { return it }
            } finally {
                if (!retained) attempt { parsed.close() }
            }
        }
        val collections = collectionFallback ?: SearchableOcrCollectionFonts(document,
            installedFontFiles.filter { it.extension.equals("ttc",true) }.take(32)).also { collectionFallback = it }
        collections.select(text)?.let { return it }
        throw NoCompatibleFont()
    }

    override fun close() {
        if (closed) return
        closed = true
        try {
            collectionFallback?.close()
            collectionFallback = null
        } finally {
            owned.asReversed().forEach { attempt { it.close() } }
            owned.clear()
        }
    }

    private inline fun <T> attempt(block: () -> T): T? = try { block() }
        catch (failure: IOException) { null }
        catch (failure: IllegalArgumentException) { null }
        catch (failure: SecurityException) { null }
}

/** Vendor/native font discovery is optional. A broken enumeration must not
 * prevent an otherwise supported bundled or static system font export. */
private fun discoverOcrSystemFonts(): List<File> {
    if(Build.VERSION.SDK_INT>=29) {
        try {
            val files=android.graphics.fonts.SystemFonts.getAvailableFonts().mapNotNull { it.file }
            if(files.isNotEmpty()) return files
        } catch (_: RuntimeException) {
            // Some Android implementations cannot enumerate native fonts.
        }
    }
    return try { File("/system/fonts").listFiles()?.toList().orEmpty() }
    catch (_: SecurityException) { emptyList() }
}
