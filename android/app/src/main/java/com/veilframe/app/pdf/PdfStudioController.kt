package com.veilframe.app.pdf

import android.text.Editable
import android.text.TextWatcher
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import com.veilframe.app.databinding.LayoutPdfStudioBinding
import com.veilframe.app.R
import androidx.annotation.StringRes
import com.veilframe.app.navigation.ToolWorkStateContract
import java.util.Locale
import androidx.core.view.isVisible

/**
 * Controller orchestrating the universal PDF Studio Hub, handling category filtering,
 * real-time tool search, and navigation to specialized PDF operations.
 */
class PdfStudioController(
    private val activity: AppCompatActivity,
    private val binding: LayoutPdfStudioBinding,
    private val onOpenMerge: () -> Unit,
    private val onOpenSplit: () -> Unit,
    private val onOpenReorder: () -> Unit,
    private val onOpenRotate: () -> Unit,
    private val onOpenDelete: () -> Unit,
    private val onOpenExtractPages: () -> Unit,
    private val onOpenCompress: () -> Unit,
    private val onOpenPdfToImage: () -> Unit,
    private val onOpenImageToPdf: () -> Unit,
    private val onOpenExtractText: () -> Unit,
    private val onOpenToExcel: () -> Unit = onOpenExtractText,
    private val onOpenToWord: () -> Unit = onOpenExtractText,
    private val onOpenImageSearchablePdf: () -> Unit = onOpenExtractText,
    private val onOpenHtmlToPdf: () -> Unit,
    private val onOpenDocToPdf: () -> Unit,
    private val onOpenLock: () -> Unit,
    private val onOpenUnlock: () -> Unit,
    private val onOpenWatermark: () -> Unit,
    private val onOpenSign: () -> Unit,
    private val onOpenFlatten: () -> Unit,
    private val onOpenMetadata: () -> Unit,
    private val onOpenImposition: () -> Unit,
    private val onOpenFillForms: () -> Unit,
    private val onOpenSignatureValidator: () -> Unit,
    private val onNavigateBack: () -> Unit
) : ToolWorkStateContract {

    override fun hasPickedMedia(): Boolean = false
    override fun hasUnsavedWork(): Boolean = false
    override val isProcessing: Boolean get() = false
    override fun discardAndReleaseAllResources() {}

    private data class ToolCardEntry(
        val id: String,
        val card: View,
        @StringRes val title: Int,
        @StringRes val description: Int,
        val category: String,
        val keywords: List<String>,
        val open: () -> Unit
    )

    private val toolCards by lazy {
        listOf(
            ToolCardEntry("merge", binding.cardStudioMerge, R.string.ui_merge_pdf, R.string.ui_combine_multiple_pdfs, "organize", listOf("combine", "join", "multi"), onOpenMerge),
            ToolCardEntry("split", binding.cardStudioSplit, R.string.ui_split_pdf, R.string.ui_separate_pages_or_ranges, "organize", listOf("separate", "pages", "extract", "cut"), onOpenSplit),
            ToolCardEntry("reorder", binding.cardStudioReorder, R.string.ui_reorder_pages, R.string.ui_rearrange_page_sequence, "organize", listOf("arrange", "sequence", "sort"), onOpenReorder),
            ToolCardEntry("rotate", binding.cardStudioRotate, R.string.ui_rotate_pages, R.string.ui_lbl_90_180_270_modulo, "organize", listOf("turn", "orientation", "landscape", "portrait"), onOpenRotate),
            ToolCardEntry("delete", binding.cardStudioDelete, R.string.ui_delete_pages, R.string.ui_remove_unwanted_sheets, "organize", listOf("remove", "cut", "trash"), onOpenDelete),
            ToolCardEntry("extract_pages", binding.cardStudioExtractPages, R.string.ui_extract_pages, R.string.ui_as_pdf_or_image_gallery, "organize", listOf("pages", "gallery", "images", "separate"), onOpenExtractPages),
            ToolCardEntry("compress", binding.cardStudioCompress, R.string.ui_compress_pdf, R.string.ui_reduce_size_retain_page_structure, "convert", listOf("shrink", "reduce", "size", "optimize"), onOpenCompress),
            ToolCardEntry("pdf_to_image", binding.cardStudioPdfToImage, R.string.ui_pdf_to_image, R.string.ui_webp_png_jpeg_with_dpi, "convert", listOf("webp", "png", "jpeg", "export"), onOpenPdfToImage),
            ToolCardEntry("image_to_pdf", binding.cardStudioImageToPdf, R.string.ui_image_to_pdf, R.string.ui_multi_photo_document_maker, "convert", listOf("photo", "camera", "picture", "maker"), onOpenImageToPdf),
            ToolCardEntry("extract_text", binding.cardStudioExtractText, R.string.ui_extract_text_ocr, R.string.ui_in_place_google_ml_kit_ocr, "convert", listOf("ocr", "mlkit", "text", "txt", "copy", "image", "word", "excel", "docx", "xlsx"), onOpenExtractText),
            ToolCardEntry("to_excel", binding.cardStudioToExcel, R.string.ui_pdf_image_to_excel, R.string.ui_pdf_image_to_excel_desc, "convert", listOf("excel", "xlsx", "spreadsheet", "table", "pdf", "image", "ocr"), onOpenToExcel),
            ToolCardEntry("to_word", binding.cardStudioToWord, R.string.ui_pdf_image_to_word, R.string.ui_pdf_image_to_word_desc, "convert", listOf("word", "docx", "doc", "table", "pdf", "image", "ocr"), onOpenToWord),
            ToolCardEntry("image_searchable_pdf", binding.cardStudioImageSearchablePdf, R.string.ui_image_searchable_pdf, R.string.ui_image_searchable_pdf_desc, "convert", listOf("image", "searchable", "pdf", "ocr", "table", "bookmarks"), onOpenImageSearchablePdf),
            ToolCardEntry("html_to_pdf", binding.cardStudioHtmlToPdf, R.string.ui_html_to_pdf, R.string.ui_convert_html_code_to_pdf_document, "convert", listOf("html", "code", "markup", "tags"), onOpenHtmlToPdf),
            ToolCardEntry("doc_to_pdf", binding.cardStudioDocToPdf, R.string.ui_doc_to_pdf, R.string.ui_docx_xlsx_converter, "convert", listOf("word", "docx", "excel", "xlsx", "office"), onOpenDocToPdf),
            ToolCardEntry("lock", binding.cardStudioLock, R.string.ui_lock_pdf, R.string.ui_lbl_256_bit_aes_encryption, "security", listOf("encrypt", "password", "protect", "aes"), onOpenLock),
            ToolCardEntry("unlock", binding.cardStudioUnlock, R.string.ui_unlock_pdf, R.string.ui_strip_password_security, "security", listOf("decrypt", "remove password", "security"), onOpenUnlock),
            ToolCardEntry("watermark", binding.cardStudioWatermark, R.string.ui_watermark_studio, R.string.ui_tamper_proof_mesh_live_preview, "security", listOf("stamp", "confidential", "mesh", "protect", "diagonal"), onOpenWatermark),
            ToolCardEntry("sign", binding.cardStudioSign, R.string.ui_visual_signature, R.string.ui_drawn_stamp_not_digital_signing, "security", listOf("signature", "touch", "draw", "bezier"), onOpenSign),
            ToolCardEntry("flatten", binding.cardStudioFlatten, R.string.ui_flatten_pdf, R.string.ui_before_vs_after_live_preview, "security", listOf("acroform", "raster", "lock", "bake"), onOpenFlatten),
            ToolCardEntry("metadata", binding.cardStudioMetadata, R.string.ui_pdf_metadata, R.string.ui_view_edit_remove_pdf_tags, "security", listOf("exif", "xmp", "strip", "clean", "sanitize"), onOpenMetadata),
            ToolCardEntry("imposition", binding.cardStudioImposition, R.string.ui_print_studio, R.string.ui_n_up_booklets_mini_zines, "print", listOf("n-up", "booklet", "zine", "cut", "stack", "duplex"), onOpenImposition),
            ToolCardEntry("fill_forms", binding.cardStudioFillForms, R.string.ui_fill_forms, R.string.ui_acroform_interactive_editing, "print", listOf("acroform", "input", "edit", "fields"), onOpenFillForms),
            ToolCardEntry("signature_validator", binding.cardStudioSignatureValidator, R.string.ui_verify_pdf, R.string.ui_inspect_digital_signatures_and_certificate, "security", listOf("pkix", "cca", "verify", "adobe", "checkmark"), onOpenSignatureValidator)
        )
    }

    private var currentSearchQuery: String = ""

    fun init() {
        setupToolbar()
        setupClickListeners()
        setupFilters()
        setupSearch()
        applyFilters()
    }

    private fun setupToolbar() {
        binding.toolbarPdfStudio.setNavigationOnClickListener {
            onNavigateBack()
        }
        binding.btnPdfStudioSearch.setOnClickListener {
            val til = binding.tilPdfStudioSearch
            if (til.isVisible) {
                til.visibility = View.GONE
                binding.etPdfStudioSearch.setText("")
            } else {
                til.visibility = View.VISIBLE
                binding.etPdfStudioSearch.requestFocus()
            }
        }
    }

    private fun setupClickListeners() {
        toolCards.forEach { entry ->
            entry.card.contentDescription = activity.getString(R.string.pdf_catalogue_description,
                activity.getString(entry.title), activity.getString(entry.description))
            entry.card.setOnClickListener { entry.open() }
        }
    }

    private fun setupFilters() {
        binding.chipGroupPdfCategories.setOnCheckedStateChangeListener { _, _ -> applyFilters() }
    }

    private fun setupSearch() {
        binding.etPdfStudioSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                currentSearchQuery = s?.toString()?.trim()?.lowercase(Locale.ROOT) ?: ""
                applyFilters()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
    }

    private fun applyFilters() {
        val q = currentSearchQuery
        val cat = when (binding.chipGroupPdfCategories.checkedChipId) {
            R.id.chipPdfCatOrganize -> "organize"
            R.id.chipPdfCatConvert -> "convert"
            R.id.chipPdfCatSecurity -> "security"
            R.id.chipPdfCatPrint -> "print"
            else -> "all"
        }

        toolCards.forEach { entry ->
            val matchesCategory = (cat == "all") || (entry.category == cat)
            val matchesQuery = q.isEmpty() ||
                    activity.getString(entry.title).lowercase(Locale.ROOT).contains(q) ||
                    activity.getString(entry.description).lowercase(Locale.ROOT).contains(q) ||
                    entry.keywords.any { it.contains(q) }

            entry.card.visibility = if (matchesCategory && matchesQuery) View.VISIBLE else View.GONE
        }

        // Collapse actual grid row parents, not duplicated card lists. Section containers stay intact.
        toolCards.mapNotNull { it.card.parent as? android.widget.LinearLayout }.distinct()
            .filter { row -> row.orientation == android.widget.LinearLayout.HORIZONTAL && toolCards.count { it.card.parent === row } > 1 }
            .forEach { row -> row.isVisible = toolCards.any { it.card.parent === row && it.card.isVisible } }

        // Section header visibility
        val hasOrganize = toolCards.any { it.category == "organize" && it.card.isVisible }
        binding.tvSectionOrganize.visibility = if (hasOrganize) View.VISIBLE else View.GONE

        val hasConvert = toolCards.any { it.category == "convert" && it.card.isVisible }
        binding.tvSectionConvert.visibility = if (hasConvert) View.VISIBLE else View.GONE

        val hasSecurity = toolCards.any { it.category == "security" && it.card.isVisible }
        binding.tvSectionSecurity.visibility = if (hasSecurity) View.VISIBLE else View.GONE

        val hasPrint = toolCards.any { it.category == "print" && it.card.isVisible }
        binding.tvSectionPublishing.visibility = if (hasPrint) View.VISIBLE else View.GONE
    }
}
