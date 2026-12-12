package com.veilframe.app.pdf

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.OutputStream

/** Owns temporary export until the save picker explicitly accepts ownership. */
internal object PdfQuickExportStage {
    private const val MAX_LEGACY_BYTES = 16L*1024*1024

    /** Claim synchronously at the actual picker handoff, not after a
     * suspending dispatcher round trip. Cancellation after a successful
     * handoff cannot return file ownership to the producing coroutine. */
    internal class Handoff(private val complete: Boolean) {
        private val transferred=java.util.concurrent.atomic.AtomicBoolean(false)
        val accepted: Boolean get()=transferred.get()
        fun claim() {
            check(complete) { "Incomplete export cannot transfer ownership" }
            transferred.set(true)
        }
    }

    suspend fun generate(directory: File, generate: suspend (OutputStream)->Boolean,
        publish: suspend (Boolean,File)->Boolean) {
        generateResult(directory,generate,{ it }) { _,complete,file -> publish(complete,file) }
    }

    /** Preserve operation-specific diagnostics without duplicating the
     * temporary-file ownership contract in each controller. */
    suspend fun <T> generateResult(directory: File,generate: suspend (OutputStream)->T,
        successful: (T)->Boolean,publish: suspend (T,Boolean,File)->Boolean) {
        generateOwnedResult(directory,generate,successful) { result,complete,file,handoff ->
            if(publish(result,complete,file) && complete) handoff.claim()
        }
    }

    suspend fun <T> generateOwnedResult(directory: File,generate: suspend (OutputStream)->T,
        successful: (T)->Boolean,publish: suspend (T,Boolean,File,Handoff)->Unit) {
        currentCoroutineContext().ensureActive()
        val file=File.createTempFile("veilframe_pdf_",".pdf",directory)
        var handoff: Handoff?=null
        try {
            val result=file.outputStream().buffered().use { generate(it) }
            currentCoroutineContext().ensureActive()
            val complete=successful(result) && file.isFile && file.length()>0
            val ownership=Handoff(complete)
            handoff=ownership
            publish(result,complete,file,ownership)
        } finally {
            if(handoff?.accepted!=true) file.delete()
        }
    }

    fun legacyBytes(file: File): ByteArray {
        val length = file.length()
        require(length in 1..MAX_LEGACY_BYTES) { "This export requires disk-backed saving (16 MiB legacy limit)" }
        return file.inputStream().use { input ->
            val expected = length.toInt()
            val bytes = ByteArray(expected)
            var offset = 0
            while (offset < expected) {
                val n = input.read(bytes,offset,expected-offset)
                check(n>0) { "Export changed before transfer" }
                offset += n
            }
            check(input.read() == -1) { "Export changed before transfer" }
            bytes
        }
    }
}
