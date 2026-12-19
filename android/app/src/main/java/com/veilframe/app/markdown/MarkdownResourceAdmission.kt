package com.veilframe.app.markdown

internal object MarkdownResourceAdmission {
    fun matchesBase(admitted: String?, requested: String?): Boolean =
        !admitted.isNullOrBlank() && admitted == requested

    fun isLocalOrigin(scheme: String?, host: String?, port: Int): Boolean =
        scheme == "https" && host == "appassets.androidplatform.net" && (port == -1 || port == 443)

    fun isUnsafePath(path: String): Boolean {
        val canonical = path.replace('\\', '/')
        return canonical.startsWith('/') || canonical.contains(':') ||
            canonical.any { it.isISOControl() } || canonical.split('/').any { it == ".." }
    }
}
