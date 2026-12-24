package com.veilframe.app.markdown

import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.os.Bundle
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter

/** WebView callbacks can arrive after a different document or revision was opened. */
internal class MarkdownRenderRequests {
    private var sequence = 0L
    private var current: String? = null
    private var pendingPrint: MarkdownTheme? = null

    fun start(print: MarkdownTheme?): String {
        pendingPrint = print
        return (++sequence).toString().also { current = it }
    }

    fun matches(id: String) = id == current

    fun takePrint(id: String): MarkdownTheme? {
        if (!matches(id)) return null
        return pendingPrint.also { pendingPrint = null }
    }

    fun invalidate() {
        current = null
        pendingPrint = null
    }
}

/** Print preview can ask for layout and writes long after the chooser opens. */
internal class MarkdownPrintAdapter(
    private val delegate: PrintDocumentAdapter,
    private val restore: () -> Unit,
) : PrintDocumentAdapter() {
    override fun onStart() = delegate.onStart()

    override fun onLayout(
        oldAttributes: PrintAttributes?, newAttributes: PrintAttributes,
        cancellationSignal: CancellationSignal, callback: LayoutResultCallback, extras: Bundle?,
    ) = delegate.onLayout(oldAttributes, newAttributes, cancellationSignal, callback, extras)

    override fun onWrite(
        pages: Array<out PageRange>, destination: ParcelFileDescriptor,
        cancellationSignal: CancellationSignal, callback: WriteResultCallback,
    ) = delegate.onWrite(pages, destination, cancellationSignal, callback)

    override fun onFinish() {
        try {
            delegate.onFinish()
        } finally {
            restore()
        }
    }
}
