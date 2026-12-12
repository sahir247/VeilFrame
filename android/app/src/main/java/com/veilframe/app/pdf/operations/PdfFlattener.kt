package com.veilframe.app.pdf.operations

import android.content.Context
import com.tom_roush.pdfbox.cos.COSName
import android.net.Uri
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm
import com.tom_roush.pdfbox.rendering.PDFRenderer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Flattening options for PDF.
 */
data class FlattenConfig(
    val flattenAnnotations: Boolean = true,
    val flattenForms: Boolean = true,
    val removeJavaScript: Boolean = true,
    val removeEmbeddedFiles: Boolean = false,
    val rasterizeContent: Boolean = false
)

/**
 * Result of flatten operation.
 */
data class FlattenResult(
    val success: Boolean,
    val annotationsFlattened: Int = 0,
    val formsFlattened: Int = 0,
    val errorMessage: String? = null
)

/**
 * PDF Flattener - Flattens annotations, forms, and interactive elements.
 * This makes the PDF suitable for printing and sharing where interactive
 * elements are not needed.
 * Uses Apache PDFBox-Android (Apache 2.0 License).
 */
class PdfFlattener {
    
    /**
     * Flatten a PDF document.
     * 
     * Flattening merges annotations and form fields into the page content,
     * making them non-editable and ensuring consistent appearance across viewers.
     *
     * @param context Android context for file operations
     * @param inputUri Source PDF file URI
     * @param outputUri Destination PDF file URI
     * @param config Flatten configuration options
     * @param progressCallback Progress callback (0-100)
     * @return FlattenResult with operation status
     */
    suspend fun flattenPdf(
        context: Context,
        inputUri: Uri,
        outputUri: Uri,
        config: FlattenConfig = FlattenConfig(),
        progressCallback: (Int) -> Unit = {}
    ): FlattenResult = withContext(Dispatchers.IO) {
        var document: PDDocument? = null
        var annotationsCount = 0
        var formsCount = 0
        
        try {
            progressCallback(0)
            
            // Load the PDF document
            val inputStream = context.contentResolver.openInputStream(inputUri)
                ?: return@withContext FlattenResult(
                    success = false,
                    errorMessage = "Cannot open source PDF"
                )
            
            document = inputStream.use { PDDocument.load(it, com.tom_roush.pdfbox.io.MemoryUsageSetting.setupTempFileOnly()) }
            
            val totalPages = document.numberOfPages
            if (totalPages == 0) {
                return@withContext FlattenResult(
                    success = false,
                    errorMessage = "PDF has no pages"
                )
            }
            
            requirePdfRewriteAllowed(document)
            if (config.flattenAnnotations && !config.flattenForms &&
                document.documentCatalog.acroForm?.fields?.isNotEmpty() == true) {
                throw IOException("Flattening annotations while retaining form widgets is unsupported")
            }
            if (config.rasterizeContent && (!config.flattenAnnotations || !config.flattenForms)) {
                throw IOException("Rasterization requires explicit flattening of forms and annotations")
            }
            progressCallback(10)
            
            // Flatten forms if requested
            if (config.flattenForms) {
                formsCount = flattenForms(document)
                progressCallback(30)
            }
            
            // Flatten annotations on each page
            if (config.flattenAnnotations) {
                val annotationWork = kotlin.coroutines.coroutineContext
                for (pageIndex in 0 until totalPages) {
                    ensureActive()
                    val page = document.getPage(pageIndex)
                    annotationsCount += flattenPageAnnotations(document, page) { annotationWork.ensureActive() }
                    
                    val progress = 30 + ((pageIndex + 1) * 50 / totalPages)
                    progressCallback(progress)
                }
            }
            
            // Rasterize pages if requested — replaces content with images for max compatibility
            if (config.rasterizeContent) {
                val renderer = PDFRenderer(document)
                for (pageIndex in 0 until totalPages) {
                    ensureActive()
                    val page = document.getPage(pageIndex)
                    val crop = page.cropBox
                    val dpi = OcrDpiUtil.getSafeOcrDpi(crop.width, crop.height)
                    val bitmap = renderer.renderImageWithDPI(pageIndex, dpi)

                    try {
                        val imageXObject = LosslessFactory.createFromImage(document, bitmap)
                        PDPageContentStream(
                            document, page,
                            PDPageContentStream.AppendMode.OVERWRITE,
                            true, true
                        ).use { cs ->
                            cs.drawImage(imageXObject, rasterPlacement(crop, page.rotation))
                        }
                        page.setAnnotations(emptyList())
                    } finally {
                        bitmap.recycle()
                    }
                }
            }

            progressCallback(80)
            
            // Traverse once when both removal options are enabled.
            val work = kotlin.coroutines.coroutineContext
            PdfActiveContentSanitizer.remove(document,config.removeJavaScript,config.removeEmbeddedFiles) { work.ensureActive() }
            
            progressCallback(90)
            
            // Verify requested interactivity removal before exposing a result.
            if (config.flattenForms && document.documentCatalog.acroForm?.fields?.isNotEmpty() == true) {
                throw IOException("Some form fields could not be flattened")
            }
            if (config.flattenAnnotations && document.pages.any { it.annotations.isNotEmpty() }) {
                throw IOException("Some annotations could not be flattened")
            }
            ensureActive()
            exportVerifiedPdf(context, document, totalPages, verify = { saved ->
                if (config.flattenForms && saved.documentCatalog.acroForm?.fields?.isNotEmpty() == true) {
                    throw IOException("Form fields remain after saving")
                }
                if (config.flattenAnnotations && saved.pages.any { it.annotations.isNotEmpty() }) {
                    throw IOException("Annotations remain after saving")
                }
                PdfActiveContentSanitizer.verify(saved, config.removeJavaScript, config.removeEmbeddedFiles) { work.ensureActive() }
            }) {
                context.contentResolver.openOutputStream(outputUri)
                    ?: throw IOException("Cannot open destination URI for writing: $outputUri")
            }

            progressCallback(100)

            FlattenResult(
                success = true,
                annotationsFlattened = annotationsCount,
                formsFlattened = formsCount,
                errorMessage = null
            )
            
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            FlattenResult(
                success = false,
                errorMessage = "IO Error: ${e.message}"
            )
        } catch (e: Exception) {
            FlattenResult(
                success = false,
                errorMessage = "Error: ${e.message}"
            )
        } finally {
            document?.close()
        }
    }
    
    /**
     * Flatten all form fields in the document.
     * This renders the field values as regular text and removes the form interactivity.
     */
    internal fun flattenForms(document: PDDocument): Int {
        val form = document.documentCatalog.acroForm
        if (form?.hasXFA()==true) throw IOException("XFA form flattening is not supported")
        val attachedPages=java.util.IdentityHashMap<com.tom_roush.pdfbox.cos.COSDictionary,PDPage>()
        for(page in document.pages) for(annotation in page.annotations) {
            if(annotation.subtype!="Widget") continue
            if(attachedPages.put(annotation.cosObject,page)!=null)
                throw IOException("Form widget attached more than once")
            if(attachedPages.size>10_000) throw IOException("Form widget count exceeds budget")
        }
        if(form==null || form.fields.isEmpty()) {
            if(attachedPages.isNotEmpty()) throw IOException("Page contains widgets without an AcroForm owner")
            return 0
        }
        val fields = form.fieldTree.take(10_001)
        if(fields.size>10_000) throw IOException("Form field count exceeds budget")
        val attached=attachedPages.keys
        val owned=java.util.Collections.newSetFromMap(
            java.util.IdentityHashMap<com.tom_roush.pdfbox.cos.COSDictionary,Boolean>())
        for(field in fields) for(widget in field.widgets) {
            if(!owned.add(widget.cosObject)) throw IOException("Form widget has multiple field owners")
            if(owned.size>10_000) throw IOException("Form widget ownership exceeds budget")
            val actual=attachedPages[widget.cosObject] ?: continue
            val declared=widget.page
            if(declared!=null && declared.cosObject!==actual.cosObject)
                throw IOException("Form widget page reference disagrees with page annotations")
        }
        if(attached.any { it !in owned }) throw IOException("Page contains an unowned form widget")
        // PDFBox flatten checks hidden/invisible, but a NoView widget may still
        // be painted. A print-only/NoView or conditional-visibility widget cannot
        // be represented faithfully as unconditional page content.
        for (field in fields) {
            for (widget in field.widgets) {
                if (widget.cosObject !in attached || widget.isHidden || widget.isInvisible) continue
                if (widget.isNoView || widget.isNoRotate || widget.isNoZoom ||
                    widget.cosObject.getInt(COSName.getPDFName("F"), 0) and 256 != 0 ||
                    widget.cosObject.containsKey(COSName.getPDFName("OC"))) {
                    throw IOException("Cannot flatten conditional-visibility or non-rotating widget: ${field.fullyQualifiedName}")
                }
                val rect = widget.rectangle
                if (rect == null || !rect.width.isFinite() || !rect.height.isFinite() ||
                    rect.width <= 0f || rect.height <= 0f) {
                    throw IOException("Cannot flatten widget with invalid geometry: ${field.fullyQualifiedName}")
                }
            }
        }
        // Do not regenerate unplaced fields, such as document-level hidden values.
        // Preserve valid original appearance streams unless the source requests refresh.
        val visibleFields = fields.filter { field ->
            field.widgets.any { widget ->
                widget.cosObject in attached && !widget.isHidden && !widget.isInvisible
            }
        }
        val refresh = visibleFields.filter { field ->
            form.needAppearances || field.widgets.any { widget ->
                widget.cosObject in attached && !widget.isHidden && !widget.isInvisible &&
                    widget.normalAppearanceStream == null
            }
        }
        // PDFBox's ordinary refresh does not guarantee contextual-script
        // glyph placement. Build bounded multiline widget appearances via
        // the same author-font pipeline as FreeText instead of substituting.
        val ordinary=mutableListOf<com.tom_roush.pdfbox.pdmodel.interactive.form.PDField>()
        val generated=mutableListOf<Pair<com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget,
            com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream>>()
        for(field in refresh) {
            if(field !is com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField ||
                !PdfPlainFreeTextAppearance.requiresContextual(field.valueAsString)) {
                ordinary.add(field)
                continue
            }
            for(widget in field.widgets) {
                if(widget.cosObject !in attached || widget.isHidden || widget.isInvisible ||
                    !form.needAppearances && widget.normalAppearanceStream!=null) continue
                generated.add(widget to contextualWidget(document,field,widget))
            }
        }
        if (ordinary.isNotEmpty()) form.refreshAppearances(ordinary)
        for((widget,appearance) in generated) {
            widget.appearance=com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary().apply {
                setNormalAppearance(appearance)
            }
        }
        for (field in visibleFields) {
            for (widget in field.widgets) {
                if (widget.cosObject !in attached || widget.isHidden || widget.isInvisible) continue
                val appearance=widget.normalAppearanceStream
                    ?: throw IOException("Cannot preserve visible form field appearance: ${field.fullyQualifiedName}")
                PdfAnnotationAppearance.placement(widget.rectangle,appearance)
            }
        }
        // Populate omitted /P from the verified annotation inventory so the
        // pinned flatten implementation does not have to infer page ownership.
        for(field in visibleFields) for(widget in field.widgets) {
            if(widget.page==null) attachedPages[widget.cosObject]?.let { widget.page=it }
        }
        form.setNeedAppearances(false)
        form.flatten()
        if(document.pages.any { page -> page.annotations.any { it.subtype=="Widget" } })
            throw IOException("Form flattening left page widgets")
        if (form.fields.isNotEmpty()) throw IOException("Some form fields could not be flattened")
        return fields.size
    }

    /** Bounded contextual multiline widgets with no border or alternate
     * appearance state. Preserve saved appearances outside refresh scope. */
    private fun contextualWidget(document: PDDocument,
        field: com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField,
        widget: com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget):
        com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream {
        fun key(s: String)=COSName.getPDFName(s)
        fun refuse(): Nothing=throw IOException("Unsupported contextual widget: ${field.fullyQualifiedName}")
        // Multiline, ordinary text; field interaction flags alone do not
        // affect visible ink. Never regenerate passwords, comb or rich text.
        val admittedFlags=7 or (1 shl 12) or (1 shl 22) or (1 shl 23)
        if(!field.isMultiline || field.fieldFlags and admittedFlags.inv()!=0 ||
            field.cosObject.containsKey(key("RV")) || field.cosObject.containsKey(key("DS"))) refuse()
        if(widget.cosObject.containsKey(key("AS")) || widget.cosObject.containsKey(key("BE"))) refuse()
        val mkRaw=widget.cosObject.getDictionaryObject(key("MK"))
        val mk=mkRaw as? com.tom_roush.pdfbox.cos.COSDictionary
        if(mkRaw!=null && mk==null) refuse()
        if(mk!=null && (mk.keySet().any { it.name !in setOf("BG","BC","R") } || mk.getInt(key("R"),0)!=0)) refuse()
        val bc=mk?.getDictionaryObject(key("BC"))
        if(bc!=null && (bc !is com.tom_roush.pdfbox.cos.COSArray || bc.size()!=0)) refuse()
        val bg=mk?.getDictionaryObject(key("BG"))
        if(bg!=null && bg !is com.tom_roush.pdfbox.cos.COSArray) refuse()
        val bsRaw=widget.cosObject.getDictionaryObject(key("BS"))
        if(bsRaw!=null) {
            val bs=bsRaw as? com.tom_roush.pdfbox.cos.COSDictionary ?: refuse()
            val w=bs.getDictionaryObject(key("W")) as? com.tom_roush.pdfbox.cos.COSNumber ?: refuse()
            if(w.floatValue()!=0f || bs.getNameAsString(key("S"),"S")!="S" ||
                bs.keySet().any { it.name !in setOf("W","S","Type") }) refuse()
        }
        val border=widget.cosObject.getDictionaryObject(key("Border"))
        if(border!=null) {
            val a=border as? com.tom_roush.pdfbox.cos.COSArray ?: refuse()
            if(a.size()!=3 || (0..2).any {
                (a.getObject(it) as? com.tom_roush.pdfbox.cos.COSNumber)?.floatValue()!=0f
            }) refuse()
        }
        val da=field.defaultAppearance ?: refuse()
        val d=com.tom_roush.pdfbox.cos.COSDictionary().apply {
            setName(key("Type"),"Annot");setName(key("Subtype"),"FreeText")
            setString(key("DA"),da);setInt(key("Q"),field.q)
            setItem(key("BS"),com.tom_roush.pdfbox.cos.COSDictionary().apply { setInt(key("W"),0) })
            if(bg!=null) setItem(key("C"),bg)
        }
        val synthetic=PDAnnotation.createAnnotation(d).apply {
            rectangle=widget.rectangle;contents=field.valueAsString
        }
        val result=PdfAnnotationAppearance.resolve(document,synthetic)
        // An embedded font is mandatory for this generated path; verify
        // that the contextual glyph image was actually created.
        if(result.resources?.xObjectNames?.none { name ->
            (result.resources.getXObject(name) as? com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject)
                ?.cosObject?.getBoolean(key("VFShapedAnnotation"),false)==true
        }!=false) refuse()
        return result
    }

    /**
     * Flatten annotations on a page.
     * This renders annotations into the page content stream.
     */
    internal fun flattenPageAnnotations(document: PDDocument, page: PDPage, checkpoint: ()->Unit = {}): Int {
        val annotations = page.annotations.toList()
        if(annotations.size>10_000) throw IOException("Page annotation count exceeds flattening budget")
        data class Placement(val appearance: com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream,
            val matrix: com.tom_roush.pdfbox.util.Matrix)
        val placements=mutableListOf<Placement>()
        // Preflight the entire page (including transformed BBox placement)
        // before appending any operators or removing any annotation.
        for(annotation in annotations) {
            checkpoint()
            // PDF Invisible is conditional on the viewer not recognizing the
            // annotation type; it is not equivalent to Hidden. In particular
            // a standard markup annotation can still have visible ink.
            if(annotation.isHidden) continue
            if(annotation.isInvisible && annotation is com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationUnknown) continue
            if(annotation.isNoView && annotation.isPrinted ||
                annotation.cosObject.getInt(COSName.getPDFName("F"),0) and 256 != 0)
                throw IOException("Cannot flatten a print-only or interactive-visibility annotation")
            if(annotation.isNoView) continue
            if(annotation.isNoRotate || annotation.isNoZoom || annotation.cosObject.containsKey(COSName.getPDFName("OC")))
                throw IOException("Cannot flatten an annotation with conditional visibility or view-dependent geometry")
            val appearance=PdfAnnotationAppearance.resolve(document,annotation)
            placements.add(Placement(appearance,PdfAnnotationAppearance.placement(annotation.rectangle,appearance)))
        }
        if(placements.isNotEmpty()) {
            PDPageContentStream(document,page,PDPageContentStream.AppendMode.APPEND,true,true).use { stream ->
                for(placement in placements) {
                    checkpoint()
                    stream.saveGraphicsState()
                    stream.transform(placement.matrix)
                    stream.drawForm(placement.appearance)
                    stream.restoreGraphicsState()
                }
            }
        }
        page.setAnnotations(emptyList())
        return annotations.size
    }

}

/** Maps a PDFRenderer image of the rotated crop box back into unrotated page space. */
internal fun rasterPlacement(crop: PDRectangle, rotation: Int): com.tom_roush.pdfbox.util.Matrix {
    val x = crop.lowerLeftX
    val y = crop.lowerLeftY
    val w = crop.width
    val h = crop.height
    require(x.isFinite() && y.isFinite() && w.isFinite() && h.isFinite() && w > 0 && h > 0)
    return when (((rotation % 360) + 360) % 360) {
        0 -> com.tom_roush.pdfbox.util.Matrix(w, 0f, 0f, h, x, y)
        90 -> com.tom_roush.pdfbox.util.Matrix(0f, h, -w, 0f, x + w, y)
        180 -> com.tom_roush.pdfbox.util.Matrix(-w, 0f, 0f, -h, x + w, y + h)
        270 -> com.tom_roush.pdfbox.util.Matrix(0f, -h, w, 0f, x, y + h)
        else -> throw IOException("Unsupported PDF rotation")
    }
}
