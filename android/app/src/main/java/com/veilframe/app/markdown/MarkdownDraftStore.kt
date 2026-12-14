package com.veilframe.app.markdown

import android.net.Uri
import androidx.lifecycle.ViewModel
import java.io.File

/** Activity-retained memory only. Never write Markdown text or credentials to a Bundle. */
internal data class MarkdownDraft(
    val uri: Uri?, val file: File?, val title: String, val content: String,
    val editing: Boolean, val modified: Boolean, val selectionStart: Int, val selectionEnd: Int
)

internal class MarkdownDraftStore : ViewModel() {
    private var draft: MarkdownDraft? = null
    fun replace(value: MarkdownDraft?) { draft = value }
    fun consume(): MarkdownDraft? = draft.also { draft = null }
    override fun onCleared() { draft = null; super.onCleared() }
}
