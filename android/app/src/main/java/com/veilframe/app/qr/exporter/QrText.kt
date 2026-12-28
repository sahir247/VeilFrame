package com.veilframe.app.qr.exporter

import com.veilframe.app.qr.model.QrMatrix

internal enum class QrTextFormat { UNICODE, ASCII_PAIRS }

/** The matrix, never the styled bitmap or the user's source text, is the clipboard payload. */
internal class QrText private constructor(
    val plain: String,
    val columns: Int,
    val rows: Int,
    private val format: QrTextFormat,
) {
    // Some paste targets trim the whole message or each line. Keep the four-module margin
    // inside zero-width left-to-right marks. ASCII pairs must remain seven-bit text.
    val clipboardText = if (format == QrTextFormat.UNICODE) {
        plain.lineSequence().joinToString("\n") { "\u200E$it\u200E" }
    } else plain

    companion object {
        private const val MARGIN = 4
        // Leave space in the clipboard transaction for the mandatory plain fallback and metadata.
        private const val MAX_HTML_CHARS = 128_000

        fun from(matrix: QrMatrix, format: QrTextFormat): QrText {
            val compact = format == QrTextFormat.UNICODE
            val side = matrix.size + 2 * MARGIN
            val columns = if (compact) side else side * 2
            val rows = if (compact) (side + 1) / 2 else side
            fun dark(x: Int, y: Int) = x in 0 until matrix.size && y in 0 until matrix.size &&
                matrix.isDark(x, y)
            val text = buildString(rows * (columns + 1)) {
                repeat(rows) { row ->
                    if (row > 0) append('\n')
                    val y = (if (compact) row * 2 else row) - MARGIN
                    for (x in -MARGIN until matrix.size + MARGIN) {
                        val top = dark(x, y)
                        if (compact) {
                            val bottom = dark(x, y + 1)
                            append(" ▀▄█"[(if (top) 1 else 0) + (if (bottom) 2 else 0)])
                        } else {
                            append(if (top) "@@" else "  ")
                        }
                    }
                }
            }
            return QrText(text, columns, rows, format)
        }
    }

    // Fixed alphabet only. Use contiguous dark runs so rich paste targets can close the holes
    // in printable characters. Plain targets still get the exact same characters and margins.
    fun html(): String? {
        val fontSize = if (format == QrTextFormat.ASCII_PAIRS) 16 else 20
        val out = StringBuilder("<pre dir=\"ltr\" style=\"white-space:pre;overflow-wrap:normal;word-break:normal;" +
            "margin:0;letter-spacing:0;background:white;color:black;font:bold ${fontSize}px/2ch monospace;font-variant-ligatures:none\">")
        var inRun = false
        for (c in clipboardText) {
            if (inRun && c != '@') {
                out.append("</span>")
                inRun = false
            } else if (!inRun && c == '@') {
                out.append("<span style=\"display:inline-block;vertical-align:top;background:#111;color:#555\">")
                inRun = true
            }
            out.append(c)
            if (out.length > MAX_HTML_CHARS) return null
        }
        return out.append("</pre>").toString()
    }
}
