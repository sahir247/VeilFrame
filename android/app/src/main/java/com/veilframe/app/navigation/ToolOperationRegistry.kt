package com.veilframe.app.navigation

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.veilframe.app.R
import java.util.Locale

/**
 * Single authoritative registry indexing both top-level workspaces ([WorkspaceRoute]) and nested
 * operations (PDF Studio operations, Image Studio PII redaction, etc.) so Tools search,
 * PDF Studio search, spoken descriptions, and direct routing never drift out of sync.
 */
data class ToolOperation(
    val id: String,
    val title: String,
    val description: String,
    val category: WorkspaceCategory,
    val parentRoute: WorkspaceRoute? = null,
    val parentLabel: String? = null,
    val destinationRoute: WorkspaceRoute,
    val pdfOperationId: String? = null,
    val synonyms: List<String> = emptyList(),
    val acceptedMimePrefixes: List<String> = emptyList(),
    val status: WorkspaceStatus = WorkspaceStatus.STABLE,
    @DrawableRes val iconRes: Int,
    @StringRes val titleRes: Int = 0,
    @StringRes val descriptionRes: Int = 0,
    @StringRes val parentLabelRes: Int = 0,
) {
    val isNested: Boolean get() = parentRoute != null
}

object ToolOperationRegistry {

    val pdfOperations: List<ToolOperation> = listOf(
        pdfOp("merge", "Merge PDF", "Combine multiple PDFs", listOf("combine", "join", "multi"), R.drawable.ic_pdf_file, titleRes = R.string.vf_op_pdf_merge_title, descriptionRes = R.string.vf_op_pdf_merge_desc),
        pdfOp("split", "Split PDF", "Separate pages or ranges", listOf("separate", "pages", "cut", "divide"), R.drawable.ic_pdf_file, titleRes = R.string.vf_op_pdf_split_title, descriptionRes = R.string.vf_op_pdf_split_desc),
        pdfOp("reorder", "Reorder Pages", "Rearrange page sequence", listOf("arrange", "sequence", "sort", "move"), R.drawable.ic_pdf_file, titleRes = R.string.vf_op_pdf_reorder_title, descriptionRes = R.string.vf_op_pdf_reorder_desc),
        pdfOp("rotate", "Rotate Pages", "Rotate 90°, 180°, or 270°", listOf("turn", "orientation", "landscape", "portrait"), R.drawable.ic_rotate, titleRes = R.string.vf_op_pdf_rotate_title, descriptionRes = R.string.vf_op_pdf_rotate_desc),
        pdfOp("delete", "Delete Pages", "Remove unwanted sheets", listOf("remove", "cut", "trash", "drop"), R.drawable.ic_action_clear, titleRes = R.string.vf_op_pdf_delete_title, descriptionRes = R.string.vf_op_pdf_delete_desc),
        pdfOp("extract_pages", "Extract Pages", "Save pages as PDF or images", listOf("pages", "gallery", "images", "export"), R.drawable.ic_pdf_file, titleRes = R.string.vf_op_pdf_extract_pages_title, descriptionRes = R.string.vf_op_pdf_extract_pages_desc),
        pdfOp("compress", "Compress PDF", "Reduce file size locally", listOf("shrink", "reduce", "reduce file size", "size", "optimize", "target size"), R.drawable.ic_resize, titleRes = R.string.vf_op_pdf_compress_title, descriptionRes = R.string.vf_op_pdf_compress_desc),
        pdfOp("pdf_to_image", "PDF to Image", "Export WebP, PNG, or JPEG", listOf("webp", "png", "jpeg", "jpg", "export", "dpi"), R.drawable.ic_tab_image, titleRes = R.string.vf_op_pdf_to_image_title, descriptionRes = R.string.vf_op_pdf_to_image_desc),
        pdfOp("image_to_pdf", "Image to PDF", "Build PDF from photos", listOf("photo", "camera", "picture", "maker", "jpg", "png"), R.drawable.ic_tab_image, titleRes = R.string.vf_op_image_to_pdf_title, descriptionRes = R.string.vf_op_image_to_pdf_desc),
        pdfOp("extract_text", "Extract Text (OCR)", "Copy text from scans or PDFs", listOf("ocr", "text", "txt", "copy", "recognize", "scan"), R.drawable.ic_toc, titleRes = R.string.vf_op_extract_text_title, descriptionRes = R.string.vf_op_extract_text_desc),
        pdfOp("to_excel", "PDF / Image to Excel", "Reconstruct tables into XLSX", listOf("excel", "xlsx", "spreadsheet", "table", "csv", "ocr", "pdf to excel", "image to excel"), R.drawable.ic_pdf_file, titleRes = R.string.vf_op_to_excel_title, descriptionRes = R.string.vf_op_to_excel_desc),
        pdfOp("to_word", "PDF / Image to Word", "Export text & tables to DOCX", listOf("word", "docx", "doc", "table", "ocr", "pdf to word", "image to word"), R.drawable.ic_pdf_file, titleRes = R.string.vf_op_to_word_title, descriptionRes = R.string.vf_op_to_word_desc),
        pdfOp("image_searchable_pdf", "Image to Searchable PDF", "Embed OCR text layer in PDF", listOf("searchable", "searchable pdf", "image to searchable pdf", "ocr", "bookmarks", "layer"), R.drawable.ic_pdf_file, titleRes = R.string.vf_op_image_searchable_pdf_title, descriptionRes = R.string.vf_op_image_searchable_pdf_desc),
        pdfOp("html_to_pdf", "HTML to PDF", "Render HTML markup to PDF", listOf("html", "code", "markup", "web"), R.drawable.ic_tab_bundle, titleRes = R.string.vf_op_html_to_pdf_title, descriptionRes = R.string.vf_op_html_to_pdf_desc),
        pdfOp("doc_to_pdf", "Office to PDF", "Convert DOCX, XLSX, PPTX & TXT to PDF", listOf("word to pdf", "excel to pdf", "powerpoint to pdf", "powerpoint", "pptx", "slides", "presentation", "docx", "xlsx", "txt", "text", "office", "doc", "spreadsheet"), R.drawable.ic_pdf_file, titleRes = R.string.vf_op_doc_to_pdf_title, descriptionRes = R.string.vf_op_doc_to_pdf_desc),
        pdfOp("lock", "Lock PDF", "Encrypt PDF with password", listOf("encrypt", "password", "protect", "aes", "secure"), R.drawable.ic_lock_open, titleRes = R.string.vf_op_lock_title, descriptionRes = R.string.vf_op_lock_desc),
        pdfOp("unlock", "Unlock PDF", "Remove PDF password protection", listOf("decrypt", "remove password", "unprotect"), R.drawable.ic_lock_open, destination = WorkspaceRoute.PDF_UNLOCK, titleRes = R.string.vf_op_unlock_title, descriptionRes = R.string.vf_op_unlock_desc),
        pdfOp("watermark", "Watermark Studio", "Overlay text or mesh stamp", listOf("stamp", "confidential", "mesh", "diagonal"), R.drawable.ic_pdf_file, titleRes = R.string.vf_op_watermark_title, descriptionRes = R.string.vf_op_watermark_desc),
        pdfOp("sign", "Visual Signature", "Draw a visual ink stamp (not cryptographic)", listOf("draw", "stamp", "ink", "signature", "bezier"), R.drawable.ic_signature_valid, titleRes = R.string.vf_op_sign_title, descriptionRes = R.string.vf_op_sign_desc),
        pdfOp("flatten", "Flatten PDF", "Bake forms and annotations", listOf("acroform", "raster", "bake"), R.drawable.ic_pdf_file, titleRes = R.string.vf_op_flatten_title, descriptionRes = R.string.vf_op_flatten_desc),
        pdfOp("metadata", "PDF Metadata", "Inspect, edit, or strip PDF tags", listOf("exif", "xmp", "strip", "clean", "sanitize", "hidden info", "remove hidden", "properties", "author", "subject", "tags"), R.drawable.ic_shield_image, titleRes = R.string.vf_op_metadata_title, descriptionRes = R.string.vf_op_metadata_desc),
        pdfOp("imposition", "Print Studio", "N-up grids, booklets & zines", listOf("n-up", "booklet", "zine", "duplex", "print", "cut"), R.drawable.ic_pdf_file, titleRes = R.string.vf_op_imposition_title, descriptionRes = R.string.vf_op_imposition_desc),
        pdfOp("fill_forms", "Fill Forms", "Edit interactive AcroForm fields", listOf("fill forms", "acroform", "input", "form", "fields"), R.drawable.ic_pdf_file, titleRes = R.string.vf_op_fill_forms_title, descriptionRes = R.string.vf_op_fill_forms_desc),
        pdfOp("signature_validator", "Verify PDF", "Validate digital signatures & certs", listOf("verify", "pkix", "cca", "certificate", "adobe", "eaadhaar", "digital signature"), R.drawable.ic_signature_valid, destination = WorkspaceRoute.PDF_SIGNATURE, titleRes = R.string.vf_op_signature_validator_title, descriptionRes = R.string.vf_op_signature_validator_desc),
    )

    fun pdfActionsFor(mimeType: String): List<ToolOperation> =
        pdfOperations.filter { op -> op.acceptedMimePrefixes.any { mimeType.startsWith(it) } }

    val nestedUtilityOperations: List<ToolOperation> = listOf(
        ToolOperation(
            id = "image_redact_pii",
            title = "Redact Personal Info",
            description = "Detect and blur emails, phones, IDs & sensitive text",
            category = WorkspaceCategory.PRIVACY,
            parentRoute = WorkspaceRoute.IMAGE_STUDIO,
            parentLabel = "Image Studio",
            destinationRoute = WorkspaceRoute.IMAGE_STUDIO,
            synonyms = listOf("redact", "redaction", "pii", "blur", "censor", "privacy", "hide", "phone", "email", "aadhaar", "pan"),
            acceptedMimePrefixes = listOf("image/"),
            iconRes = R.drawable.ic_eraser,
            titleRes = R.string.vf_op_image_redact_pii_title,
            descriptionRes = R.string.vf_op_image_redact_pii_desc,
            parentLabelRes = R.string.vf_op_parent_image_studio,
        ),
        ToolOperation(
            id = "image_strip_gps",
            title = "Remove Location Data",
            description = "Strip GPS, camera model, and EXIF metadata",
            category = WorkspaceCategory.PRIVACY,
            parentRoute = WorkspaceRoute.IMAGE_CLEANER,
            parentLabel = "Image Cleaner",
            destinationRoute = WorkspaceRoute.IMAGE_CLEANER,
            synonyms = listOf("location", "gps", "exif", "remove location", "strip metadata", "metadata"),
            acceptedMimePrefixes = listOf("image/"),
            iconRes = R.drawable.ic_shield_image,
            titleRes = R.string.vf_op_image_strip_gps_title,
            descriptionRes = R.string.vf_op_image_strip_gps_desc,
            parentLabelRes = R.string.vf_op_parent_image_cleaner,
        ),
    )

    val topLevelOperations: List<ToolOperation> = WorkspaceRoute.entries.map { route ->
        ToolOperation(
            id = route.id,
            title = route.title,
            description = if (route == WorkspaceRoute.PDF_STUDIO) {
                "Offline document suite (${pdfOperations.size} tools)"
            } else {
                route.description
            },
            category = route.category,
            destinationRoute = route,
            synonyms = route.aliases,
            status = route.status,
            iconRes = route.iconRes,
            titleRes = route.titleRes,
            descriptionRes = route.descriptionRes,
        )
    }

    val allOperations: List<ToolOperation> = topLevelOperations + pdfOperations + nestedUtilityOperations

    /**
     * Ranks operations using whole-word and prefix matching before synonym/phrase matching,
     * eliminating false substring hits such as `"word"` matching `"password"` in Unlock PDF.
     */
    fun search(
        query: String,
        categoryFilter: WorkspaceCategory? = null,
        includeNested: Boolean = true,
    ): List<ToolOperation> {
        val pool = allOperations.filter { op ->
            (includeNested || !op.isNested) && (categoryFilter == null || op.category == categoryFilter)
        }
        val normalized = normalize(query)
        if (normalized.isEmpty()) {
            return pool.filter { !it.isNested }
        }
        val tokens = normalized.split(' ').filter { it.isNotEmpty() }
        return pool.mapNotNull { op ->
            val score = scoreOperation(op, normalized, tokens)
            if (score > 0) op to score else null
        }
            .sortedWith(
                compareByDescending<Pair<ToolOperation, Int>> { it.second }
                    .thenBy { if (it.first.isNested) 0 else 1 }
                    .thenBy { it.first.title },
            )
            .map { it.first }
            .distinctBy { operation ->
                // These workspaces also have a nested alias with the same action.
                when (operation.destinationRoute) {
                    WorkspaceRoute.PDF_UNLOCK, WorkspaceRoute.PDF_SIGNATURE -> operation.destinationRoute.id
                    else -> operation.id
                }
            }
    }

    private fun scoreOperation(op: ToolOperation, fullQuery: String, tokens: List<String>): Int {
        val titleNorm = normalize(op.title)
        val titleWords = titleNorm.split(' ').filter { it.isNotEmpty() }
        val synNorms = op.synonyms.map(::normalize)
        val synWords = synNorms.flatMap { it.split(' ') }.filter { it.isNotEmpty() }
        val descWords = normalize(op.description).split(' ').filter { it.isNotEmpty() }

        var score = 0

        // Exact title or exact synonym phrase match (preserves direction like "PDF to Word" vs "Word to PDF").
        if (titleNorm == fullQuery) score += 1000
        else if (synNorms.any { it == fullQuery }) score += 850
        else if (titleNorm.contains(fullQuery)) score += 600
        else if (synNorms.any { it.contains(fullQuery) }) score += 450

        // Every query token must match a WHOLE word or WORD PREFIX (never arbitrary mid-word substring!).
        for (token in tokens) {
            when {
                titleWords.any { it == token } -> score += 140
                titleWords.any { it.startsWith(token) && token.length >= 2 } -> score += 100
                synWords.any { it == token } -> score += 90
                synWords.any { it.startsWith(token) && token.length >= 2 } -> score += 65
                descWords.any { it == token } -> score += 35
                descWords.any { it.startsWith(token) && token.length >= 3 } -> score += 20
                else -> return 0
            }
        }

        // Prefer direct specific nested operations over the broad PDF Studio hub wrapper.
        if (op.destinationRoute == WorkspaceRoute.PDF_STUDIO && op.pdfOperationId == null && fullQuery != "pdf studio" && fullQuery != "pdf") {
            score -= 350
        }
        return maxOf(1, score)
    }

    private fun normalize(text: String): String =
        text.lowercase(Locale.ROOT)
            .replace(Regex("""[^\p{L}\p{M}\p{N}]+"""), " ")
            .trim()

    private fun pdfOp(
        pdfOpId: String,
        title: String,
        description: String,
        synonyms: List<String>,
        @DrawableRes iconRes: Int,
        destination: WorkspaceRoute = WorkspaceRoute.PDF_STUDIO,
        @StringRes titleRes: Int = 0,
        @StringRes descriptionRes: Int = 0,
    ): ToolOperation = ToolOperation(
        id = "pdf_$pdfOpId",
        title = title,
        description = description,
        category = WorkspaceCategory.PDF_OPERATIONS,
        parentRoute = WorkspaceRoute.PDF_STUDIO,
        parentLabel = "PDF Studio",
        destinationRoute = destination,
        pdfOperationId = pdfOpId,
        synonyms = synonyms,
        acceptedMimePrefixes = when (pdfOpId) {
            "image_to_pdf", "image_searchable_pdf" -> listOf("image/")
            "to_word", "to_excel", "extract_text" -> listOf("application/pdf", "image/")
            "html_to_pdf" -> emptyList() // Takes typed markup, not a document URI.
            "doc_to_pdf" -> listOf("application/vnd.openxmlformats-officedocument.", "text/plain")
            else -> listOf("application/pdf")
        },
        iconRes = iconRes,
        titleRes = titleRes,
        descriptionRes = descriptionRes,
        parentLabelRes = R.string.vf_op_parent_pdf_studio,
    )
}
