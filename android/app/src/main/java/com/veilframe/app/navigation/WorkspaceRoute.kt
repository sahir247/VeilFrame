package com.veilframe.app.navigation

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.veilframe.app.R

/**
 * Functional category organizing VeilFrame workspaces.
 */
enum class WorkspaceCategory(val title: String, @StringRes val titleRes: Int) {
    CREATE_EDIT("Create & Edit", R.string.vf_cat_create_edit),
    PRIVACY("Privacy", R.string.vf_cat_privacy),
    ANALYZE("Analyze", R.string.vf_cat_analyze),
    DEVELOPER("Developer", R.string.vf_cat_developer),
    PDF_OPERATIONS("PDF Operations", R.string.vf_cat_pdf_operations)
}

/**
 * Maturity and stability classification for user-facing workspaces.
 */
enum class WorkspaceStatus(val label: String) {
    STABLE("Stable"),
    BETA("Beta"),
    ALPHA("Alpha")
}

/**
 * Authoritative catalogue of user-facing workspaces across VeilFrame Mobile.
 * Decoupled from legacy batch-execution [com.veilframe.app.tools.ToolMode].
 */
enum class WorkspaceRoute(
    val id: String,
    val title: String,
    val description: String,
    val category: WorkspaceCategory,
    val status: WorkspaceStatus,
    val aliases: List<String>,
    @DrawableRes val iconRes: Int,
    @StringRes val titleRes: Int = 0,
    @StringRes val descriptionRes: Int = 0,
) {
    IMAGE_STUDIO(
        id = "image_studio",
        title = "Image Studio",
        description = "Advanced editing, cropping, color adjustment, and compression",
        category = WorkspaceCategory.CREATE_EDIT,
        status = WorkspaceStatus.STABLE,
        aliases = listOf("photo", "picture", "edit", "crop", "color", "denoise", "filter", "passport"),
        iconRes = R.drawable.ic_tab_image,
        titleRes = R.string.vf_route_image_studio_title,
        descriptionRes = R.string.vf_route_image_studio_desc,
    ),
    VIDEO_STUDIO(
        id = "video_studio",
        title = "Video Studio",
        description = "Trimming, speed adjustment, rotation, audio stripping, and WhatsApp compression",
        category = WorkspaceCategory.CREATE_EDIT,
        status = WorkspaceStatus.STABLE,
        aliases = listOf("video", "clip", "trim", "compress", "whatsapp", "movie", "audio"),
        iconRes = R.drawable.ic_tab_video,
        titleRes = R.string.vf_route_video_studio_title,
        descriptionRes = R.string.vf_route_video_studio_desc,
    ),
    QR_STUDIO(
        id = "qr_studio",
        title = "QR Code Studio",
        description = "Artistic QR generator with 11 styles, CameraX scanner, and payload parser",
        category = WorkspaceCategory.CREATE_EDIT,
        status = WorkspaceStatus.STABLE,
        aliases = listOf("qr", "barcode", "scan", "generator", "scanner", "wifi", "upi"),
        iconRes = R.drawable.ic_tool_qr,
        titleRes = R.string.vf_route_qr_studio_title,
        descriptionRes = R.string.vf_route_qr_studio_desc,
    ),
    DOCUMENT_SCANNER(
        id = "document_scanner",
        title = "Document Scanner",
        description = "Multi-page scan, automatic corner detection, perspective fix, and PDF export",
        category = WorkspaceCategory.CREATE_EDIT,
        status = WorkspaceStatus.STABLE,
        aliases = listOf("pdf", "document", "scan", "page", "book", "receipt", "contract", "paper"),
        iconRes = R.drawable.ic_camera,
        titleRes = R.string.vf_route_document_scanner_title,
        descriptionRes = R.string.vf_route_document_scanner_desc,
    ),
    BACKGROUND_REMOVER(
        id = "background_remover",
        title = "BG Remover",
        description = "Offline subject segmentation, transparent cutout, and interactive compare",
        category = WorkspaceCategory.CREATE_EDIT,
        status = WorkspaceStatus.STABLE,
        aliases = listOf("remove bg", "background", "cutout", "transparent", "segmentation", "matting", "isolate"),
        iconRes = R.drawable.ic_eraser,
        titleRes = R.string.vf_route_background_remover_title,
        descriptionRes = R.string.vf_route_background_remover_desc,
    ),
    IMAGE_UPSCALER(
        id = "image_upscaler",
        title = "AI Image Upscaler",
        description = "Offline AI super-resolution and restoration",
        category = WorkspaceCategory.CREATE_EDIT,
        status = WorkspaceStatus.STABLE,
        aliases = listOf("upscale", "super-res", "enhance", "ai", "hd", "resolution", "clarity", "restore"),
        iconRes = R.drawable.ic_resize,
        titleRes = R.string.vf_route_image_upscaler_title,
        descriptionRes = R.string.vf_route_image_upscaler_desc,
    ),
    IMAGE_CLEANER(
        id = "image_cleaner",
        title = "Image Cleaner",
        description = "Strip EXIF, GPS coordinates, camera serials, and thumbnail traces",
        category = WorkspaceCategory.PRIVACY,
        status = WorkspaceStatus.STABLE,
        aliases = listOf("metadata", "exif", "gps", "privacy", "sanitize", "clean", "scrub"),
        iconRes = R.drawable.ic_shield_image,
        titleRes = R.string.vf_route_image_cleaner_title,
        descriptionRes = R.string.vf_route_image_cleaner_desc,
    ),
    VIDEO_CLEANER(
        id = "video_cleaner",
        title = "Video Cleaner",
        description = "Purge container metadata, chapters, encoder tags, and PRNU noise traces",
        category = WorkspaceCategory.PRIVACY,
        status = WorkspaceStatus.STABLE,
        aliases = listOf("video privacy", "metadata", "prnu", "sanitize", "clean", "scrub"),
        iconRes = R.drawable.ic_shield_video,
        titleRes = R.string.vf_route_video_cleaner_title,
        descriptionRes = R.string.vf_route_video_cleaner_desc,
    ),
    IMAGE_QUALITY(
        id = "image_quality",
        title = "Image Quality",
        description = "Evaluate sharpness, blur, sensor noise, dynamic range, and compression",
        category = WorkspaceCategory.ANALYZE,
        status = WorkspaceStatus.BETA,
        aliases = listOf("sharpness", "blur", "quality", "noise", "exposure", "contrast", "analyze"),
        iconRes = R.drawable.ic_visibility,
        titleRes = R.string.vf_route_image_quality_title,
        descriptionRes = R.string.vf_route_image_quality_desc,
    ),
    FOLDER_SCANNER(
        id = "folder_scanner",
        title = "Folder Scanner",
        description = "Recursive directory inspection, duplicate detection, and file type auditing",
        category = WorkspaceCategory.ANALYZE,
        status = WorkspaceStatus.STABLE,
        aliases = listOf("folder", "directory", "storage", "duplicates", "audit", "disk"),
        iconRes = R.drawable.ic_tab_folder,
        titleRes = R.string.vf_route_folder_scanner_title,
        descriptionRes = R.string.vf_route_folder_scanner_desc,
    ),
    AI_BUNDLE(
        id = "ai_bundle",
        title = "Code Bundler",
        description = "Compile codebases and docs into secure, token-budgeted .aibundle archives",
        category = WorkspaceCategory.DEVELOPER,
        status = WorkspaceStatus.STABLE,
        aliases = listOf("bundle", "ai", "code", "ai bundle", "llm", "context", "prompt", "token", "source"),
        iconRes = R.drawable.ic_tab_bundle,
        titleRes = R.string.vf_route_ai_bundle_title,
        descriptionRes = R.string.vf_route_ai_bundle_desc,
    ),
    MARKDOWN_STUDIO(
        id = "markdown_studio",
        title = "Markdown Studio",
        description = "Offline markdown previewer, report viewer, and forensic manifest reader",
        category = WorkspaceCategory.DEVELOPER,
        status = WorkspaceStatus.STABLE,
        aliases = listOf("markdown", "md", "preview", "viewer", "report", "docs"),
        iconRes = R.drawable.ic_toc,
        titleRes = R.string.vf_route_markdown_studio_title,
        descriptionRes = R.string.vf_route_markdown_studio_desc,
    ),
    PROVENANCE(
        id = "provenance",
        title = "Provenance & Verify",
        description = "Ed25519 digital signature validation, SHA-256 integrity, and audit manifests",
        category = WorkspaceCategory.DEVELOPER,
        status = WorkspaceStatus.STABLE,
        aliases = listOf("provenance", "verify", "signature", "ed25519", "sha256", "hash", "cert"),
        iconRes = R.drawable.ic_check_circle,
        titleRes = R.string.vf_route_provenance_title,
        descriptionRes = R.string.vf_route_provenance_desc,
    ),
    MOTION_LAB(
        id = "motion_lab",
        title = "Motion Lab",
        description = "Optical-flow frame interpolation — render 2×/4× smoother motion from any video",
        category = WorkspaceCategory.CREATE_EDIT,
        status = WorkspaceStatus.STABLE,
        aliases = listOf("optical flow", "motion", "interpolation", "slow motion", "frame rate", "fps", "frames", "smooth"),
        iconRes = R.drawable.ic_speed,
        titleRes = R.string.vf_route_motion_lab_title,
        descriptionRes = R.string.vf_route_motion_lab_desc,
    ),
    PDF_STUDIO(
        id = "pdf_studio",
        title = "PDF Studio Hub",
        description = "Offline document suite for merging, splitting, conversion, OCR, watermarking & signatures",
        category = WorkspaceCategory.PDF_OPERATIONS,
        status = WorkspaceStatus.STABLE,
        aliases = listOf("pdf", "studio", "hub", "suite", "document", "tools", "all in one", "merge", "split", "extract", "watermark", "flatten", "print", "booklet", "ocr"),
        iconRes = R.drawable.ic_pdf_file,
        titleRes = R.string.vf_route_pdf_studio_title,
        descriptionRes = R.string.vf_route_pdf_studio_desc,
    ),
    PDF_SIGNATURE(
        id = "pdf_signature",
        title = "Verify PDF",
        description = "Cryptographic signature validation, PKIX certificate checking, and authentic checkmark stamping",
        category = WorkspaceCategory.PDF_OPERATIONS,
        status = WorkspaceStatus.STABLE,
        aliases = listOf("pdf", "signature", "verify", "validate", "sign", "certificate", "pkix", "cca", "stamp", "checkmark", "eaadhaar", "ration"),
        iconRes = R.drawable.ic_signature_valid,
        titleRes = R.string.vf_route_pdf_signature_title,
        descriptionRes = R.string.vf_route_pdf_signature_desc,
    ),
    PDF_UNLOCK(
        id = "pdf_unlock",
        title = "Unlock PDF",
        description = "Remove password protection from encrypted PDFs, decrypt offline, and export unlocked documents",
        category = WorkspaceCategory.PDF_OPERATIONS,
        status = WorkspaceStatus.STABLE,
        aliases = listOf("pdf", "unlock", "decrypt", "password", "security", "remove password"),
        iconRes = R.drawable.ic_lock_open,
        titleRes = R.string.vf_route_pdf_unlock_title,
        descriptionRes = R.string.vf_route_pdf_unlock_desc,
    );

    companion object {
        /**
         * Search workspaces by title, description, or keyword synonyms.
         */
        fun search(query: String): List<WorkspaceRoute> {
            val trimmed = query.trim().lowercase()
            if (trimmed.isEmpty()) return values().toList()
            val tokens = trimmed.split("\\s+".toRegex()).filter { it.isNotEmpty() }
            return values().filter { route ->
                val titleWords = route.title.lowercase().split("\\s+".toRegex())
                val descLower = route.description.lowercase()
                val aliasesLower = route.aliases.map { it.lowercase() }

                tokens.all { token ->
                    titleWords.any { it.startsWith(token) || it.contains(token) } ||
                    aliasesLower.any { it.startsWith(token) || it.contains(token) } ||
                    descLower.contains(token)
                }
            }
        }

        fun forCategory(category: WorkspaceCategory): List<WorkspaceRoute> {
            return values().filter { it.category == category }
        }
    }
}
