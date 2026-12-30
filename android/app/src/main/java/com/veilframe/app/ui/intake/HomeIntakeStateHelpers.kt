package com.veilframe.app.ui.intake

import com.veilframe.app.ui.compose.home.HomeIntakeKind
import java.util.Locale

enum class HomeIntakeSource {
    PHOTO,
    VIDEO,
    DOC,
    ANY,
}

/**
 * Pure monotonic token guard preventing delayed IO metadata queries from overwriting a newer
 * pick or resurrecting a cleared intake state (Audit #17).
 */
internal class HomeIntakeTokenGate {
    private var currentToken: Long = 0L

    fun begin(): Long = ++currentToken

    fun invalidate(): Long = ++currentToken

    fun isCurrent(token: Long): Boolean = token == currentToken && token > 0L
}

internal fun resolveHomeIntakeKind(mimeType: String, candidateName: String): HomeIntakeKind {
    val mime = mimeType.lowercase(Locale.ROOT)
    val name = candidateName.lowercase(Locale.ROOT)
    val isImage = mime.startsWith("image/") ||
        name.contains(".jpg") || name.contains(".jpeg") || name.contains(".png") ||
        name.contains(".webp") || name.contains(".heic") || name.contains(".heif") ||
        name.contains(".avif") || name.contains(".bmp") || name.contains(".gif")
    val isVideo = mime.startsWith("video/") ||
        name.contains(".mp4") || name.contains(".mkv") || name.contains(".mov") ||
        name.contains(".avi") || name.contains(".webm") || name.contains(".3gp")
    val isMarkdown = mime == "text/markdown" || mime == "text/x-markdown" ||
        name.endsWith(".md") || name.endsWith(".markdown") || name.contains(".md ")
    val isPdf = mime == "application/pdf" || name.contains(".pdf")
    val isDoc = mime.contains("word") || mime.contains("officedocument") ||
        mime.contains("excel") || mime.contains("spreadsheet") ||
        mime.contains("powerpoint") || mime.contains("presentation") ||
        mime.contains("opendocument") || mime == "text/plain" ||
        name.endsWith(".docx") || name.endsWith(".doc") ||
        name.endsWith(".xlsx") || name.endsWith(".xls") ||
        name.endsWith(".pptx") || name.endsWith(".ppt") ||
        name.endsWith(".odt") || name.endsWith(".rtf") ||
        name.endsWith(".txt")
    return when {
        isImage -> HomeIntakeKind.PHOTO
        isVideo -> HomeIntakeKind.VIDEO
        isMarkdown -> HomeIntakeKind.MARKDOWN
        isPdf -> HomeIntakeKind.PDF
        isDoc -> HomeIntakeKind.DOCUMENT
        else -> HomeIntakeKind.OTHER
    }
}
