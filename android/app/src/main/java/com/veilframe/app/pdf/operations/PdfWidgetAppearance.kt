package com.veilframe.app.pdf.operations

import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.pdmodel.PDAppearanceContentStream
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceEntry
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDButton
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDCheckBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDComboBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDField
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDListBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDPushButton
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDRadioButton
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import com.tom_roush.pdfbox.util.Matrix
import java.io.IOException
import java.util.Locale

/**
 * Bounded complex AcroForm widget appearance generator.
 * Covers single-line/multiline/comb/password/rich/contextual text fields,
 * rotated widgets, beveled/inset/dashed/underlined borders, choice fields
 * (ComboBox, ListBox), and button widgets (PushButton, CheckBox, RadioButton).
 */
internal object PdfWidgetAppearance {
    private fun key(s: String) = COSName.getPDFName(s)
    private fun fail(field: PDField, message: String): Nothing =
        throw IOException("Unsupported widget ${field.fullyQualifiedName ?: "(unnamed)"}: $message")

    private fun number(v: COSBase?, field: PDField, desc: String): Float {
        val n = (v as? COSNumber)?.floatValue() ?: fail(field, "invalid $desc")
        if (!n.isFinite()) fail(field, "non-finite $desc")
        return n
    }

    private fun parseColorArray(raw: COSBase?, field: PDField, desc: String): List<Float> {
        if (raw == null) return emptyList()
        val a = raw as? COSArray ?: fail(field, "invalid $desc color array")
        if (a.size() !in setOf(0, 1, 3, 4)) fail(field, "invalid $desc color components")
        return (0 until a.size()).map { i ->
            number(a.getObject(i), field, desc).also { c ->
                if (c !in 0f..1f) fail(field, "$desc color out of range")
            }
        }
    }

    private data class BorderSpec(
        val width: Float,
        val style: String,
        val dash: FloatArray?,
        val radiusX: Float = 0f,
        val radiusY: Float = 0f
    )

    private data class WidgetChrome(
        val rotation: Int,
        val bg: List<Float>,
        val bc: List<Float>,
        val border: BorderSpec,
        val caption: String?,
        val boxW: Float,
        val boxH: Float
    )

    internal fun handles(field: PDField, widget: PDAnnotationWidget): Boolean {
        if (field is PDCheckBox || field is PDRadioButton || field is PDPushButton ||
            field is PDComboBox || field is PDListBox) return true
        if (field !is PDTextField) return false
        if (field.isPassword || field.isComb) return true
        if (field.cosObject.containsKey(key("RV")) || widget.cosObject.containsKey(key("RV")) ||
            field.cosObject.containsKey(key("DS"))) return true
        if (PdfPlainFreeTextAppearance.requiresContextual(field.valueAsString.orEmpty())) return true
        val da = widget.cosObject.getString(key("DA"))?.takeIf { it.isNotBlank() }
            ?: field.defaultAppearance.orEmpty()
        if (hasAutomaticFontSize(da) || field.isMultiline) return true
        val mk = widget.cosObject.getDictionaryObject(key("MK")) as? COSDictionary
        if (mk != null && mk.getInt(key("R"), 0) != 0) return true
        val bs = widget.cosObject.getDictionaryObject(key("BS")) as? COSDictionary
        if (bs != null && bs.getNameAsString(key("S"), "S") in setOf("B", "I", "U", "D")) return true
        if (bs == null && widget.cosObject.containsKey(key("Border"))) return true
        return false
    }

    /** Parse operands instead of matching a particular PDF whitespace or
     * numeric spelling. Malformed DA is left to the strict generator. */
    internal fun hasAutomaticFontSize(da: String): Boolean {
        if(da.length !in 1..2048 || da.any { it.code>127 }) return false
        return runCatching {
            val parser=com.tom_roush.pdfbox.pdfparser.PDFStreamParser(da.toByteArray(Charsets.US_ASCII))
            parser.parse()
            val args=mutableListOf<Any>()
            var auto=false
            for(token in parser.tokens) {
                if(token is com.tom_roush.pdfbox.contentstream.operator.Operator) {
                    if(token.name=="Tf" && args.size==2 && args[0] is COSName &&
                        (args[1] as? COSNumber)?.floatValue()==0f) auto=true
                    args.clear()
                } else args.add(token)
            }
            auto
        }.getOrDefault(false)
    }

    private fun inspectChrome(field: PDField, widget: PDAnnotationWidget): WidgetChrome {
        val rect = widget.rectangle
        if (rect == null || !rect.width.isFinite() || !rect.height.isFinite() ||
            rect.width <= 0f || rect.height <= 0f || rect.width > 14400f || rect.height > 14400f) {
            fail(field, "invalid widget geometry")
        }
        val beRaw = widget.cosObject.getDictionaryObject(key("BE"))
        if (beRaw != null) {
            val be = beRaw as? COSDictionary ?: fail(field, "invalid border effect")
            if (be.getNameAsString(key("S"), "S") != "S") fail(field, "cloudy widget border effect unsupported")
        }
        val mkRaw = widget.cosObject.getDictionaryObject(key("MK"))
        val mk = mkRaw as? COSDictionary
        if (mkRaw != null && mk == null) fail(field, "invalid MK dictionary")
        if (mk != null) {
            val allowedMk = setOf("R", "BC", "BG", "CA", "RC", "AC", "TP")
            if (mk.keySet().any { it.name !in allowedMk }) fail(field, "unsupported MK icon or entry")
            val tp = mk.getInt(key("TP"), 0)
            if (tp !in setOf(0, 1)) fail(field, "unsupported MK button layout")
        }
        val rotation = mk?.getInt(key("R"), 0) ?: 0
        if (rotation !in setOf(0, 90, 180, 270)) fail(field, "unsupported widget rotation")
        val bg = parseColorArray(mk?.getDictionaryObject(key("BG")), field, "BG")
        val bc = parseColorArray(mk?.getDictionaryObject(key("BC")), field, "BC")

        val bsRaw = widget.cosObject.getDictionaryObject(key("BS"))
        val borderRaw = widget.cosObject.getDictionaryObject(key("Border"))
        val bs = bsRaw as? COSDictionary
        if (bsRaw != null && bs == null) fail(field, "invalid BS dictionary")
        val borderArr = borderRaw as? COSArray
        if (bs == null && borderRaw != null && borderArr == null) fail(field, "invalid Border array")

        val style: String
        val rawWidth: Float
        var dash: FloatArray? = null
        var radiusX = 0f
        var radiusY = 0f
        if (bs != null) {
            if (bs.keySet().any { it.name !in setOf("Type", "W", "S", "D") }) {
                fail(field, "unsupported BS key")
            }
            style = bs.getNameAsString(key("S"), "S")
            if (style !in setOf("S", "D", "B", "I", "U")) fail(field, "unsupported border style")
            rawWidth = if (bs.containsKey(key("W"))) number(bs.getDictionaryObject(key("W")), field, "BS/W") else 1f
            if (style == "D") {
                val rawDash = bs.getDictionaryObject(key("D"))
                val dArr = rawDash as? COSArray
                if (rawDash != null && dArr == null) fail(field, "invalid BS dash array")
                dash = if (dArr != null) {
                    if (dArr.size() !in 1..16) fail(field, "invalid BS dash pattern")
                    FloatArray(dArr.size()) { i ->
                        number(dArr.getObject(i), field, "dash").also { v ->
                            if (v < 0f || v > 144f) fail(field, "dash value out of range")
                        }
                    }.also { arr -> if (arr.all { it == 0f }) fail(field, "zero dash pattern") }
                } else floatArrayOf(3f)
            }
        } else if (borderArr != null) {
            if (borderArr.size() !in setOf(3, 4)) fail(field, "invalid Border length")
            val rx = number(borderArr.getObject(0), field, "Border rx")
            val ry = number(borderArr.getObject(1), field, "Border ry")
            if (rx < 0f || ry < 0f || rx > 14400f || ry > 14400f) fail(field, "invalid Border corner radius")
            radiusX = rx
            radiusY = ry
            rawWidth = number(borderArr.getObject(2), field, "Border width")
            if (borderArr.size() == 4) {
                val dArr = borderArr.getObject(3) as? COSArray ?: fail(field, "invalid Border dash")
                if (dArr.size() !in 1..16) fail(field, "invalid Border dash pattern")
                dash = FloatArray(dArr.size()) { i ->
                    number(dArr.getObject(i), field, "dash").also { v ->
                        if (v < 0f || v > 144f) fail(field, "dash value out of range")
                    }
                }.also { arr -> if (arr.all { it == 0f }) fail(field, "zero dash pattern") }
                style = "D"
            } else style = "S"
        } else {
            style = if (field is PDPushButton && (bg.isNotEmpty() || bc.isNotEmpty())) "B" else "S"
            rawWidth = 1f
        }
        if (rawWidth < 0f || rawWidth > 72f) fail(field, "border width out of range")
        val effectiveW = if (bc.isEmpty() && style !in setOf("B", "I")) 0f else rawWidth
        val caption = mk?.getString(key("CA"))
        val boxW = if (rotation == 90 || rotation == 270) rect.height else rect.width
        val boxH = if (rotation == 90 || rotation == 270) rect.width else rect.height
        // Border radii live in the annotation coordinate system; swap axes for
        // the quarter-turn local appearance coordinate system.
        val rotated = rotation == 90 || rotation == 270
        return WidgetChrome(rotation, bg, bc, BorderSpec(effectiveW, style, dash,
            if (rotated) radiusY else radiusX, if (rotated) radiusX else radiusY), caption, boxW, boxH)
    }

    private fun applyRotation(cs: PDAppearanceContentStream, rect: PDRectangle, rotation: Int) {
        when (rotation) {
            90 -> cs.transform(Matrix(0f, 1f, -1f, 0f, rect.width, 0f))
            180 -> cs.transform(Matrix(-1f, 0f, 0f, -1f, rect.width, rect.height))
            270 -> cs.transform(Matrix(0f, -1f, 1f, 0f, 0f, rect.height))
        }
    }

    private fun paintChromeBox(cs: PDAppearanceContentStream, chrome: WidgetChrome) {
        val w = chrome.boxW
        val h = chrome.boxH
        if (chrome.bg.isNotEmpty()) {
            PdfPlainFreeTextAppearance.paintInk(cs, chrome.bg, stroke = false)
            paintRoundedPath(cs, 0f, 0f, w, h, chrome.border.radiusX, chrome.border.radiusY)
            cs.fill()
        }
        val bw = chrome.border.width
        if (bw <= 0f) return
        val style = chrome.border.style
        if (chrome.bc.isNotEmpty()) {
            PdfPlainFreeTextAppearance.paintInk(cs, chrome.bc, stroke = true)
            cs.setLineWidth(bw)
            if (style == "D" && chrome.border.dash != null) {
                cs.setLineDashPattern(chrome.border.dash, 0f)
            } else {
                cs.setLineDashPattern(floatArrayOf(), 0f)
            }
            if (style == "U") {
                if (h > bw) {
                    cs.moveTo(0f, bw / 2f)
                    cs.lineTo(w, bw / 2f)
                    cs.stroke()
                }
            } else if (w > bw && h > bw) {
                paintRoundedPath(cs, bw / 2f, bw / 2f, w - bw, h - bw,
                    (chrome.border.radiusX - bw / 2f).coerceAtLeast(0f),
                    (chrome.border.radiusY - bw / 2f).coerceAtLeast(0f))
                cs.stroke()
            }
            cs.setLineDashPattern(floatArrayOf(), 0f)
        }
        if ((style == "B" || style == "I") && w > 4f * bw && h > 4f * bw) {
            val light = if (style == "B") 1f else 0.35f
            val dark = if (style == "B") 0.45f else 1f
            // Top & left bevel
            cs.setNonStrokingColor(light)
            cs.moveTo(bw, bw); cs.lineTo(bw, h - bw); cs.lineTo(w - bw, h - bw)
            cs.lineTo(w - 2f * bw, h - 2f * bw); cs.lineTo(2f * bw, h - 2f * bw); cs.lineTo(2f * bw, 2f * bw)
            cs.closePath(); cs.fill()
            // Bottom & right bevel
            cs.setNonStrokingColor(dark)
            cs.moveTo(bw, bw); cs.lineTo(w - bw, bw); cs.lineTo(w - bw, h - bw)
            cs.lineTo(w - 2f * bw, h - 2f * bw); cs.lineTo(w - 2f * bw, 2f * bw); cs.lineTo(2f * bw, 2f * bw)
            cs.closePath(); cs.fill()
        }
    }

    private fun paintRoundedPath(cs: PDAppearanceContentStream, x: Float, y: Float,
                                 w: Float, h: Float, requestedX: Float, requestedY: Float) {
        val (rx, ry) = PdfWidgetBorderGeometry.radii(w, h, requestedX, requestedY)
        if (rx == 0f || ry == 0f) { cs.addRect(x, y, w, h); return }
        val right = x + w
        val top = y + h
        val kx = rx * 0.55228475f
        val ky = ry * 0.55228475f
        cs.moveTo(x + rx, y)
        cs.lineTo(right - rx, y)
        cs.curveTo(right - rx + kx, y, right, y + ry - ky, right, y + ry)
        cs.lineTo(right, top - ry)
        cs.curveTo(right, top - ry + ky, right - rx + kx, top, right - rx, top)
        cs.lineTo(x + rx, top)
        cs.curveTo(x + rx - kx, top, x, top - ry + ky, x, top - ry)
        cs.lineTo(x, y + ry)
        cs.curveTo(x, y + ry - ky, x + rx - kx, y, x + rx, y)
        cs.closePath()
    }

    private fun resolveDa(
        document: PDDocument,
        field: PDField,
        widget: PDAnnotationWidget,
        defaultBoxH: Float,
        padding: Float,
        isMultiline: Boolean,
        fallbackDa: String? = null
    ): PdfPlainFreeTextAppearance.ParsedDA {
        val rawDa = listOf(
            widget.cosObject.getString(key("DA")),
            (field as? com.tom_roush.pdfbox.pdmodel.interactive.form.PDVariableText)?.defaultAppearance,
            field.cosObject.getString(key("DA")),
            document.documentCatalog.getAcroForm(null)?.defaultAppearance,
            fallbackDa
        ).firstOrNull { !it.isNullOrBlank() } ?: fail(field, "missing default appearance")
        val parsed = PdfPlainFreeTextAppearance.parseDefaultAppearance(document, rawDa, allowAutoSize = true)
        val size = if (parsed.size > 0f) parsed.size else {
            val avail = (defaultBoxH - 2f * padding).coerceAtLeast(4f)
            if (isMultiline) minOf(12f, avail * 0.7f).coerceAtLeast(4f)
            else (avail * 0.65f).coerceIn(4f, 144f)
        }
        return parsed.copy(size = size, autoSize = parsed.size == 0f)
    }

    private fun prepareWidgetText(
        document: PDDocument, text: String, richXml: String?, css: String?,
        style: PdfRichFreeText.Style, width: Float, height: Float,
        autoSize: Boolean, singleLine: Boolean
    ): PdfPlainFreeTextAppearance.TextPlan {
        // Explicit rich-text sizes remain authoritative. Retry only a typed
        // layout-fit failure, never malformed fonts, styles or native budgets.
        return fitAtCommonSize(style.size, autoSize && richXml == null) { size ->
            val plan = PdfPlainFreeTextAppearance.prepareTextLayout(
                document, text, richXml, css, style.copy(size = size), width, height)
            if (singleLine && (plan.measured.size + plan.shaped.size > 1 || plan.logicalLines.size > 1))
                throw PdfTextFitException("Single-line widget exceeds visible width")
            plan
        }
    }

    private fun <T> fitAtCommonSize(initial: Float, autoSize: Boolean, build: (Float)->T): T {
        if(!autoSize) return build(initial)
        require(initial.isFinite() && initial>=4f)
        // Find a fitting bracket first. A bounded refinement then avoids
        // dropping directly to a 25% smaller font for a tiny overflow.
        val sizes=(0..7).map { i ->
            (initial*Math.pow(0.75,i.toDouble()).toFloat()).coerceAtLeast(4f)
        }.plus(4f).distinct()
        var upper: Float?=null
        var last: PdfTextFitException?=null
        for(size in sizes) {
            val fitted=try { build(size) } catch(fit: PdfTextFitException) {
                last=fit;upper=size;continue
            }
            var hi=upper ?: return fitted
            var lo=size
            var best=fitted
            repeat(6) {
                if(hi-lo>0.1f) {
                    val mid=(lo+hi)/2f
                    try { best=build(mid);lo=mid }
                    catch(fit: PdfTextFitException) { hi=mid }
                }
            }
            return best
        }
        throw last ?: PdfTextFitException("Widget text cannot fit")
    }

    /** Clip fitted glyph ink to the chrome's content box. This is not a
     * license to truncate overflowing values during irreversible flattening. */
    private fun paintClippedText(document: PDDocument,cs: PDAppearanceContentStream,
        plan: PdfPlainFreeTextAppearance.TextPlan,boxX: Float,boxW: Float,
        padding: Float,startTop: Float,clipBottom: Float,clipTop: Float) {
        require(boxW>2f*padding && clipTop>clipBottom)
        cs.saveGraphicsState()
        try {
            cs.addRect(boxX+padding,clipBottom,boxW-2f*padding,clipTop-clipBottom)
            cs.clip()
            PdfPlainFreeTextAppearance.paintTextLayout(document,cs,plan,boxX,boxW,padding,startTop)
        } finally { cs.restoreGraphicsState() }
    }

    private fun textPadding(chrome: WidgetChrome): Float {
        val factor = if (chrome.border.style in setOf("B", "I")) 2.5f else 1.5f
        return maxOf(2f, chrome.border.width * factor, contentInset(chrome))
    }

    private fun contentInset(chrome: WidgetChrome): Float =
        PdfWidgetBorderGeometry.contentInset(chrome.boxW, chrome.boxH,
            chrome.border.radiusX, chrome.border.radiusY, chrome.border.width)

    internal fun hasShapedAnnotationImage(stream: PDFormXObject, depth: Int = 0): Boolean {
        if (depth > 8) return false
        val resources = stream.resources ?: return false
        for (name in resources.xObjectNames) {
            when (val xobj = resources.getXObject(name)) {
                is PDImageXObject ->
                    if (xobj.cosObject.getBoolean(key("VFShapedAnnotation"), false)) return true
                is PDFormXObject ->
                    if (hasShapedAnnotationImage(xobj, depth + 1)) return true
            }
        }
        return false
    }

    private fun newStream(document: PDDocument, widget: PDAnnotationWidget): PDAppearanceStream =
        PDAppearanceStream(document).apply {
            resources = PDResources()
            val rect = widget.rectangle
            bBox = PDRectangle(rect.width, rect.height)
        }

    fun generate(document: PDDocument, field: PDField, widget: PDAnnotationWidget) {
        if (field.cosObject.getInt(key("Ff"), 0) and (1 shl 20) != 0 && field is PDTextField) {
            fail(field, "file-select widget unsupported")
        }
        val chrome = inspectChrome(field, widget)
        when (field) {
            is PDCheckBox -> generateButton(document, field, widget, chrome, isRadio = false)
            is PDRadioButton -> generateButton(document, field, widget, chrome, isRadio = true)
            is PDPushButton -> generatePushButton(document, field, widget, chrome)
            is PDTextField -> generateTextField(document, field, widget, chrome)
            is PDComboBox -> generateComboBox(document, field, widget, chrome)
            is PDListBox -> generateListBox(document, field, widget, chrome)
            else -> fail(field, "unsupported field type ${field.javaClass.simpleName}")
        }
    }

    private fun generateTextField(
        document: PDDocument,
        field: PDTextField,
        widget: PDAnnotationWidget,
        chrome: WidgetChrome
    ) {
        val padding = textPadding(chrome)
        val da = resolveDa(document, field, widget, chrome.boxH, padding, field.isMultiline)
        val align = field.q.also { if (it !in 0..2) fail(field, "unsupported text alignment") }
        val style = PdfRichFreeText.Style(da.font, da.size, da.color, align)
        val rvObj = widget.cosObject.getDictionaryObject(key("RV")) ?: field.cosObject.getDictionaryObject(key("RV"))
        val richXml = if (rvObj != null) PdfPlainFreeTextAppearance.parseRichContent(rvObj) else null
        val ds = if (richXml != null) {
            field.cosObject.getString(key("DS")) ?: widget.cosObject.getString(key("DS"))
        } else null
        val raw = field.valueAsString.orEmpty()
        val rect = widget.rectangle
        val stream = newStream(document, widget)

        if (field.isPassword) {
            if (field.isMultiline || field.isComb || richXml != null) fail(field, "invalid password field combination")
            if (raw.any { it.isISOControl() }) fail(field, "invalid control char in password field")
            val masked = "*".repeat(raw.codePointCount(0, raw.length))
            val plan = if (masked.isNotEmpty()) prepareWidgetText(
                document, masked, null, null, style, chrome.boxW - 2f * padding, chrome.boxH - 2f * padding,
                da.autoSize, singleLine = true
            ) else null
            PDAppearanceContentStream(stream, true).use { cs ->
                applyRotation(cs, rect, chrome.rotation)
                paintChromeBox(cs, chrome)
                if (plan != null) {
                    val spareH = (chrome.boxH - 2f * padding - plan.totalHeight).coerceAtLeast(0f)
                    paintClippedText(
                        document, cs, plan, 0f, chrome.boxW, padding, chrome.boxH - padding - spareH / 2f,
                        padding, chrome.boxH-padding
                    )
                }
            }
            widget.appearance = PDAppearanceDictionary().apply { setNormalAppearance(stream) }
            widget.cosObject.removeItem(key("AS"))
            return
        }

        if (field.isComb) {
            val maxLen = field.maxLen
            if (field.isMultiline || richXml != null || maxLen !in 1..256) {
                fail(field, "invalid comb field configuration")
            }
            if (raw.any { it.isISOControl() }) fail(field, "control char in comb field")
            val bw = chrome.border.width
            val inset = contentInset(chrome)
            val innerW = chrome.boxW - 2f * inset
            val innerH = chrome.boxH - 2f * inset
            if (innerW <= 0f || innerH <= 4f) fail(field, "comb widget box too small")
            val cellW = innerW / maxLen
            if (cellW < 3f) fail(field, "comb cell width too narrow")
            val graphemes = android.icu.text.BreakIterator.getCharacterInstance(Locale.ROOT)
            graphemes.setText(raw)
            val clusters = mutableListOf<String>()
            var pos = graphemes.first()
            var next = graphemes.next()
            while (next != android.icu.text.BreakIterator.DONE) {
                clusters.add(raw.substring(pos, next))
                pos = next
                next = graphemes.next()
            }
            if (clusters.size > maxLen) fail(field, "comb value exceeds maxLen")
            val cellPad = minOf(1f, (cellW - 2f).coerceAtLeast(0.25f) / 2f)
            val cellPlans = fitAtCommonSize(style.size, da.autoSize) { size ->
                clusters.map { ch ->
                    prepareWidgetText(document, ch, null, null, style.copy(align = 1, size = size),
                        cellW - 2f * cellPad, innerH - 2f * cellPad, false, true)
                }
            }
            PDAppearanceContentStream(stream, true).use { cs ->
                applyRotation(cs, rect, chrome.rotation)
                paintChromeBox(cs, chrome)
                if (bw > 0f && chrome.bc.isNotEmpty() && maxLen > 1) {
                    PdfPlainFreeTextAppearance.paintInk(cs, chrome.bc, stroke = true)
                    cs.setLineWidth(minOf(bw, 1f))
                    for (k in 1 until maxLen) {
                        val x = inset + k * cellW
                        cs.moveTo(x, inset); cs.lineTo(x, chrome.boxH - inset); cs.stroke()
                    }
                }
                val firstCell = PdfWidgetSelection.combStart(maxLen, cellPlans.size, align)
                for ((i, plan) in cellPlans.withIndex()) {
                    val cellX = inset + (firstCell + i) * cellW
                    val cellPad = minOf(1f, (cellW - 2f).coerceAtLeast(0.25f) / 2f)
                    val spareH = (innerH - 2f * cellPad - plan.totalHeight).coerceAtLeast(0f)
                    paintClippedText(
                        document, cs, plan, cellX, cellW, cellPad, chrome.boxH - inset - cellPad - spareH / 2f,
                        inset+cellPad,chrome.boxH-inset-cellPad
                    )
                }
            }
            if (PdfPlainFreeTextAppearance.requiresContextual(raw) && da.font is PDType0Font &&
                !hasShapedAnnotationImage(stream)
            ) fail(field, "missing shaped contextual comb glyph image")
            widget.appearance = PDAppearanceDictionary().apply { setNormalAppearance(stream) }
            widget.cosObject.removeItem(key("AS"))
            return
        }

        val normalized = raw.replace("\r\n", "\n").replace('\r', '\n')
        if (!field.isMultiline && '\n' in normalized) fail(field, "line break in single-line widget")
        val plan = if (normalized.isNotBlank() || richXml != null) {
            if (normalized.any { it.isISOControl() && it != '\n' }) fail(field, "invalid control char in widget")
            prepareWidgetText(
                document, normalized, richXml, ds, style, chrome.boxW - 2f * padding, chrome.boxH - 2f * padding,
                da.autoSize, singleLine = !field.isMultiline
            )
        } else null

        PDAppearanceContentStream(stream, true).use { cs ->
            applyRotation(cs, rect, chrome.rotation)
            paintChromeBox(cs, chrome)
            if (plan != null) {
                val startTop = if (field.isMultiline) {
                    chrome.boxH - padding
                } else {
                    val spareH = (chrome.boxH - 2f * padding - plan.totalHeight).coerceAtLeast(0f)
                    chrome.boxH - padding - spareH / 2f
                }
                paintClippedText(document, cs, plan, 0f, chrome.boxW, padding, startTop,
                    padding,chrome.boxH-padding)
            }
        }
        val contextualExpected = plan?.logicalLines?.any { line ->
            line.runs.any { it.style.font is PDType0Font } &&
                PdfPlainFreeTextAppearance.requiresContextual(line.runs.joinToString("") { it.text })
        } == true
        if (contextualExpected && !hasShapedAnnotationImage(stream)) {
            fail(field, "missing shaped contextual glyph image")
        }
        widget.appearance = PDAppearanceDictionary().apply { setNormalAppearance(stream) }
        widget.cosObject.removeItem(key("AS"))
    }

    private fun generateComboBox(
        document: PDDocument,
        field: PDComboBox,
        widget: PDAnnotationWidget,
        chrome: WidgetChrome
    ) {
        val padding = textPadding(chrome)
        val da = resolveDa(document, field, widget, chrome.boxH, padding, isMultiline = false)
        val align = field.q.also { if (it !in 0..2) fail(field, "unsupported combo alignment") }
        val style = PdfRichFreeText.Style(da.font, da.size, da.color, align)
        val values = field.value.orEmpty()
        if (values.size > 1) fail(field, "multiple combo values")
        val displays = field.optionsDisplayValues
        val exports = field.optionsExportValues.ifEmpty { displays }
        val display = try {
            PdfWidgetSelection.comboDisplay(exports, displays, values.firstOrNull(),
                field.selectedOptionsIndex.orEmpty(), field.isEdit)
        } catch (e: IllegalArgumentException) {
            fail(field, e.message ?: "invalid combo selection")
        }
        val stream = newStream(document, widget)
        val plan = if (display.isNotBlank()) {
            if (display.any { it.isISOControl() }) fail(field, "invalid control char in combo value")
            prepareWidgetText(
                document, display, null, null, style, chrome.boxW - 2f * padding, chrome.boxH - 2f * padding,
                da.autoSize, singleLine = true
            )
        } else null
        PDAppearanceContentStream(stream, true).use { cs ->
            applyRotation(cs, widget.rectangle, chrome.rotation)
            paintChromeBox(cs, chrome)
            if (plan != null) {
                val spareH = (chrome.boxH - 2f * padding - plan.totalHeight).coerceAtLeast(0f)
                paintClippedText(
                    document, cs, plan, 0f, chrome.boxW, padding, chrome.boxH - padding - spareH / 2f,
                    padding, chrome.boxH-padding
                )
            }
        }
        widget.appearance = PDAppearanceDictionary().apply { setNormalAppearance(stream) }
        widget.cosObject.removeItem(key("AS"))
    }

    private fun generateListBox(
        document: PDDocument,
        field: PDListBox,
        widget: PDAnnotationWidget,
        chrome: WidgetChrome
    ) {
        val padding = textPadding(chrome)
        val da = resolveDa(document, field, widget, chrome.boxH, padding, isMultiline = true)
        val align = field.q.also { if (it !in 0..2) fail(field, "unsupported listbox alignment") }
        val style = PdfRichFreeText.Style(da.font, da.size, da.color, align)
        val displays = field.optionsDisplayValues.ifEmpty { field.options.orEmpty() }
        val exports = field.optionsExportValues.ifEmpty { displays }
        if (displays.size > 512 || displays.size != exports.size) fail(field, "invalid listbox options")

        val selectedIndices = try {
            PdfWidgetSelection.selectedIndices(exports, displays, field.value.orEmpty(),
                field.selectedOptionsIndex.orEmpty())
        } catch (e: IllegalArgumentException) {
            fail(field, e.message ?: "invalid listbox selection")
        }
        if (!field.isMultiSelect && selectedIndices.size > 1) fail(field, "multiple selections on single-select listbox")

        val innerW = chrome.boxW - 2f * padding
        val innerH = chrome.boxH - 2f * padding
        if (innerW <= 2f || innerH <= 2f) fail(field, "listbox inner box too small")
        val topIdx = field.topIndex
        if (topIdx !in 0..maxOf(0, displays.size - 1)) fail(field, "invalid listbox top index")
        val (rowHeight, visiblePlans) = fitAtCommonSize(style.size, da.autoSize) { size ->
            val rowH = maxOf(size * 1.25f, size + 2f)
            if (displays.isNotEmpty() && rowH > innerH) throw PdfTextFitException("Listbox row exceeds visible height")
            fun planItem(i: Int): PdfPlainFreeTextAppearance.TextPlan? {
                val itemText=displays[i]
                if(itemText.any { it.isISOControl() }) fail(field,"invalid control char in listbox option")
                return if(itemText.isNotBlank()) prepareWidgetText(document,itemText,null,null,
                    style.copy(size=size),innerW,rowH,false,true) else null
            }
            val visibleCount=kotlin.math.ceil(innerH.toDouble()/rowH).toInt()
                .coerceAtMost(displays.size-topIdx)
            // Autosizing is a property of the field, not the scroll position.
            // Check hidden options too, without retaining their layout plans.
            // Keep the aggregate input bounded before invoking native shaping.
            if(da.autoSize) {
                if(displays.sumOf { it.length.toLong() }>32768L)
                    fail(field,"listbox autosize option text budget exceeded")
                for(i in displays.indices) {
                    if(i<topIdx || i>=topIdx+visibleCount) planItem(i)
                }
            }
            val plans=mutableListOf<Triple<Int,Float,PdfPlainFreeTextAppearance.TextPlan?>>()
            for(i in topIdx until topIdx+visibleCount) {
                val yTop=chrome.boxH-padding-(i-topIdx)*rowH
                plans.add(Triple(i,yTop,planItem(i)))
            }
            rowH to plans
        }

        val stream = newStream(document, widget)
        PDAppearanceContentStream(stream, true).use { cs ->
            applyRotation(cs, widget.rectangle, chrome.rotation)
            paintChromeBox(cs, chrome)
            val inset = contentInset(chrome)
            cs.saveGraphicsState()
            cs.addRect(inset, padding, chrome.boxW - 2f * inset, innerH)
            cs.clip()
            for ((idx, rowTop, plan) in visiblePlans) {
                if (idx in selectedIndices) {
                    cs.setNonStrokingColor(0.60f, 0.76f, 0.86f)
                    cs.addRect(inset, rowTop - rowHeight, chrome.boxW - 2f * inset, rowHeight)
                    cs.fill()
                }
                if (plan != null) {
                    val spareH = (rowHeight - plan.totalHeight).coerceAtLeast(0f)
                    PdfPlainFreeTextAppearance.paintTextLayout(
                        document, cs, plan, 0f, chrome.boxW, padding, rowTop - spareH / 2f
                    )
                }
            }
            cs.restoreGraphicsState()
        }
        widget.appearance = PDAppearanceDictionary().apply { setNormalAppearance(stream) }
        widget.cosObject.removeItem(key("AS"))
    }

    private fun generatePushButton(
        document: PDDocument,
        field: PDPushButton,
        widget: PDAnnotationWidget,
        chrome: WidgetChrome
    ) {
        val padding = textPadding(chrome)
        val caption = chrome.caption.orEmpty()
        val plan = if (caption.isNotBlank()) {
            if (caption.any { it.isISOControl() && it != '\n' }) fail(field, "invalid control char in button caption")
            val da = resolveDa(document, field, widget, chrome.boxH, padding, false, "/Helv 0 Tf 0 g")
            val style = PdfRichFreeText.Style(da.font, da.size, da.color, 1)
            prepareWidgetText(
                document, caption, null, null, style, chrome.boxW - 2f * padding, chrome.boxH - 2f * padding,
                da.autoSize, singleLine = false
            )
        } else null
        val stream = newStream(document, widget)
        PDAppearanceContentStream(stream, true).use { cs ->
            applyRotation(cs, widget.rectangle, chrome.rotation)
            paintChromeBox(cs, chrome)
            if (plan != null) {
                val spareH = (chrome.boxH - 2f * padding - plan.totalHeight).coerceAtLeast(0f)
                paintClippedText(
                    document, cs, plan, 0f, chrome.boxW, padding, chrome.boxH - padding - spareH / 2f,
                    padding, chrome.boxH-padding
                )
            }
        }
        widget.appearance = PDAppearanceDictionary().apply { setNormalAppearance(stream) }
        widget.cosObject.removeItem(key("AS"))
    }

    private fun generateButton(
        document: PDDocument,
        field: PDButton,
        widget: PDAnnotationWidget,
        chrome: WidgetChrome,
        isRadio: Boolean
    ) {
        val existingStates = widget.appearance?.normalAppearance?.takeIf { it.isSubDictionary }?.subDictionary
        val widgetIndex = field.widgets.indexOfFirst { it.cosObject === widget.cosObject }
        val onName = existingStates?.keys?.firstOrNull { it.name != "Off" }?.name
            ?: if (field is PDCheckBox) {
                field.onValues.firstOrNull { it != "Off" } ?: "Yes"
            } else {
                field.exportValues.getOrNull(widgetIndex)?.takeIf { it.isNotBlank() && it != "Off" }
                    ?: widgetIndex.coerceAtLeast(0).toString()
            }

        val rect = widget.rectangle
        val symbol = chrome.caption ?: if (isRadio) "l" else "4"
        val circleMode = isRadio && symbol != "n"
        val ink = chrome.bc.ifEmpty { listOf(0f) }

        fun buildState(checked: Boolean): PDAppearanceStream {
            val stream = newStream(document, widget)
            PDAppearanceContentStream(stream, true).use { cs ->
                applyRotation(cs, rect, chrome.rotation)
                val w = chrome.boxW; val h = chrome.boxH
                val bw = if (chrome.bc.isNotEmpty()) chrome.border.width else if (circleMode) 1f else 0f
                if (circleMode) {
                    val cx = w / 2f; val cy = h / 2f
                    val r = (minOf(w, h) / 2f - bw / 2f).coerceAtLeast(1f)
                    fun addCircle(rx: Float) {
                        val k = rx * 0.55228475f
                        cs.moveTo(cx + rx, cy)
                        cs.curveTo(cx + rx, cy + k, cx + k, cy + rx, cx, cy + rx)
                        cs.curveTo(cx - k, cy + rx, cx - rx, cy + k, cx - rx, cy)
                        cs.curveTo(cx - rx, cy - k, cx - k, cy - rx, cx, cy - rx)
                        cs.curveTo(cx + k, cy - rx, cx + rx, cy - k, cx + rx, cy)
                        cs.closePath()
                    }
                    if (chrome.bg.isNotEmpty()) {
                        PdfPlainFreeTextAppearance.paintInk(cs, chrome.bg, stroke = false)
                        addCircle(r); cs.fill()
                    }
                    if (bw > 0f) {
                        PdfPlainFreeTextAppearance.paintInk(cs, ink, stroke = true)
                        cs.setLineWidth(bw)
                        addCircle(r); cs.stroke()
                    }
                    if (checked) {
                        PdfPlainFreeTextAppearance.paintInk(cs, ink, stroke = false)
                        addCircle((r * 0.48f).coerceAtLeast(0.8f)); cs.fill()
                    }
                } else {
                    paintChromeBox(cs, chrome)
                    if (checked) {
                        val pad = maxOf(1.5f, chrome.border.width * 1.4f)
                        val side = (minOf(w, h) - 2f * pad).coerceAtLeast(2f)
                        val x0 = (w - side) / 2f
                        val y0 = (h - side) / 2f
                        when (symbol) {
                            "n" -> {
                                PdfPlainFreeTextAppearance.paintInk(cs, ink, stroke = false)
                                cs.addRect(x0 + side * 0.18f, y0 + side * 0.18f, side * 0.64f, side * 0.64f)
                                cs.fill()
                            }
                            "u" -> {
                                PdfPlainFreeTextAppearance.paintInk(cs, ink, stroke = false)
                                cs.moveTo(x0 + side / 2f, y0 + side * 0.9f)
                                cs.lineTo(x0 + side * 0.9f, y0 + side / 2f)
                                cs.lineTo(x0 + side / 2f, y0 + side * 0.1f)
                                cs.lineTo(x0 + side * 0.1f, y0 + side / 2f)
                                cs.closePath(); cs.fill()
                            }
                            "8", "5" -> {
                                PdfPlainFreeTextAppearance.paintInk(cs, ink, stroke = true)
                                cs.setLineWidth(maxOf(1f, side * 0.14f))
                                cs.setLineCapStyle(1)
                                cs.moveTo(x0 + side * 0.15f, y0 + side * 0.15f)
                                cs.lineTo(x0 + side * 0.85f, y0 + side * 0.85f)
                                cs.moveTo(x0 + side * 0.85f, y0 + side * 0.15f)
                                cs.lineTo(x0 + side * 0.15f, y0 + side * 0.85f)
                                cs.stroke()
                            }
                            "l" -> {
                                PdfPlainFreeTextAppearance.paintInk(cs, ink, stroke = false)
                                val cx = w / 2f; val cy = h / 2f; val rr = side * 0.28f; val k = rr * 0.55228475f
                                cs.moveTo(cx + rr, cy)
                                cs.curveTo(cx + rr, cy + k, cx + k, cy + rr, cx, cy + rr)
                                cs.curveTo(cx - k, cy + rr, cx - rr, cy + k, cx - rr, cy)
                                cs.curveTo(cx - rr, cy - k, cx - k, cy - rr, cx, cy - rr)
                                cs.curveTo(cx + k, cy - rr, cx + rr, cy - k, cx + rr, cy)
                                cs.closePath(); cs.fill()
                            }
                            else -> {
                                // Checkmark ("4" or default)
                                PdfPlainFreeTextAppearance.paintInk(cs, ink, stroke = true)
                                cs.setLineWidth(maxOf(1f, side * 0.15f))
                                cs.setLineCapStyle(1)
                                cs.setLineJoinStyle(1)
                                cs.moveTo(x0 + side * 0.15f, y0 + side * 0.50f)
                                cs.lineTo(x0 + side * 0.40f, y0 + side * 0.20f)
                                cs.lineTo(x0 + side * 0.86f, y0 + side * 0.80f)
                                cs.stroke()
                            }
                        }
                    }
                }
            }
            return stream
        }

        val subDict = COSDictionary().apply {
            setItem(key(onName), buildState(true))
            setItem(key("Off"), buildState(false))
        }
        widget.appearance = PDAppearanceDictionary().apply {
            normalAppearance = PDAppearanceEntry(subDict)
        }
        val active = when (field) {
            is PDCheckBox -> field.isChecked || field.valueAsString == onName
            is PDRadioButton -> field.value == onName || (field.selectedIndex >= 0 && field.selectedIndex == widgetIndex)
            else -> false
        }
        widget.cosObject.setName(key("AS"), if (active) onName else "Off")
    }
}
