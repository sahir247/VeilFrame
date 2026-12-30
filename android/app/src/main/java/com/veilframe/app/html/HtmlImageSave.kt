package com.veilframe.app.html

import android.content.Context
import android.content.ContextWrapper
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.veilframe.app.R
import java.io.IOException
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.*

/** Only inline PNGs. Never follow a URL or let a page supply a destination or filename. */
internal object HtmlImageSave {
    private const val PREFIX = "data:image/png;base64,"
    private const val MAX_ENCODED = 8 * 1024 * 1024
    private val signature = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)

    fun accepts(url: String?) = url != null && url.length <= MAX_ENCODED + PREFIX.length &&
        url.startsWith(PREFIX, ignoreCase = true)

    fun decode(url: String): ByteArray {
        require(accepts(url))
        val bytes = Base64.getDecoder().decode(url.substring(PREFIX.length))
        require(bytes.size >= 45 && signature.indices.all { bytes[it] == signature[it] } &&
            bytes.copyOfRange(12, 16).contentEquals("IHDR".toByteArray()) &&
            bytes.copyOfRange(bytes.size - 8, bytes.size - 4).contentEquals("IEND".toByteArray()))
        return bytes
    }
}

@Composable
internal fun rememberHtmlImageSave(document: HtmlDocument): (String?) -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pending by remember(document) { mutableStateOf<ByteArray?>(null) }
    var busy by remember(document) { mutableStateOf(false) }
    // S04 + A-P1-13: Key on document content identity (not just stem) so two "report.html" docs never collide.
    val docKey = remember(document) {
        "${document.stem}_${document.markupBytes.size}_${document.markupBytes.contentHashCode()}"
    }
    val requestId = rememberSaveable(docKey) { UUID.randomUUID().toString() }
    val ticketTool = remember(requestId) { "html_img_$requestId" }
    val key = remember(requestId) { "html-picture-$requestId" }
    var activeTicketId by rememberSaveable(requestId) { mutableStateOf<String?>(null) }
    var unverifiedTicketId by rememberSaveable(requestId) { mutableStateOf<String?>(null) }
    var unverifiedReason by rememberSaveable(requestId) { mutableStateOf<String?>(null) }
    var picker by remember(key) { mutableStateOf<ActivityResultLauncher<String>?>(null) }
    fun message(id: Int) = Toast.makeText(context, id, Toast.LENGTH_SHORT).show()

    DisposableEffect(key, context) {
        val owner = generateSequence<Context>(context) { (it as? ContextWrapper)?.baseContext }
            .filterIsInstance<ActivityResultRegistryOwner>().firstOrNull()
        val launcher = owner?.activityResultRegistry?.register(key,
            ActivityResultContracts.CreateDocument("image/png")) { uri ->
            val ticket = activeTicketId?.let { com.veilframe.app.pdf.PdfPendingSaveStore.peek(context, it) }
                ?: com.veilframe.app.pdf.PdfPendingSaveStore.latestForTool(context, ticketTool)
            val data = pending
            pending = null
            if (uri != null && ticket != null) {
                scope.launch {
                    try {
                        val validStage = withContext(Dispatchers.IO) {
                            com.veilframe.app.pdf.PdfPendingSaveStore.verifyStagedFile(ticket)
                        }
                        if (!validStage) {
                            com.veilframe.app.pdf.PdfPendingSaveStore.consume(context, ticket.id, deleteFile = true)
                            activeTicketId = null
                            message(R.string.vf_html_png_error)
                            return@launch
                        }
                        val file = java.io.File(ticket.filePath)
                        com.veilframe.app.pdf.PdfPendingSaveStore.markInFlight(ticket.id)
                        val result = try {
                            withContext(Dispatchers.IO) {
                                com.veilframe.app.pdf.PdfFileExport.writeAndVerify(
                                    file = file,
                                    contentResolver = context.contentResolver,
                                    destination = uri,
                                    deleteOnVerified = true,
                                )
                            }
                        } finally {
                            com.veilframe.app.pdf.PdfPendingSaveStore.releaseInFlight(ticket.id)
                        }
                        if (result is com.veilframe.app.pdf.PdfFileExport.VerifiedWriteResult.Verified) {
                            com.veilframe.app.pdf.PdfPendingSaveStore.consume(context, ticket.id, deleteFile = false)
                            activeTicketId = null
                            unverifiedTicketId = null
                            unverifiedReason = null
                            message(R.string.vf_html_saved_png)
                        } else {
                            // S03: Keep ticket indexed and expose an explicit Retry/Discard dialog.
                            val reason = (result as? com.veilframe.app.pdf.PdfFileExport.VerifiedWriteResult.Unverified)?.reason
                                ?: "readback unavailable"
                            activeTicketId = ticket.id
                            unverifiedTicketId = ticket.id
                            unverifiedReason = reason
                        }
                    } catch (cancelled: CancellationException) {
                        activeTicketId = null
                        busy = false
                        throw cancelled
                    } catch (_: Exception) {
                        message(R.string.vf_html_png_error)
                    } finally { busy = false }
                }
            } else if (uri != null && data != null) {
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            com.veilframe.app.pdf.PdfFileExport.writeBytesAndVerify(
                                bytes = data,
                                openOutput = { com.veilframe.app.pdf.PdfFileExport.openTruncatingOutputStream(context.contentResolver, uri) },
                                openReadback = { context.contentResolver.openInputStream(uri) },
                            )
                        }
                        message(R.string.vf_html_saved_png)
                    } catch (cancelled: CancellationException) {
                        activeTicketId = null
                        busy = false
                        throw cancelled
                    } catch (_: Exception) {
                        message(R.string.vf_html_png_error)
                    } finally { busy = false }
                }
            } else {
                if (uri != null) {
                    Toast.makeText(context, "Pending image expired; please save again.", Toast.LENGTH_LONG).show()
                }
                activeTicketId?.let { com.veilframe.app.pdf.PdfPendingSaveStore.consume(context, it, deleteFile = true) }
                activeTicketId = null
                unverifiedTicketId = null
                unverifiedReason = null
                com.veilframe.app.pdf.PdfPendingSaveStore.removeByTool(context, ticketTool, deleteFile = true)
                busy = false
            }
        }
        picker = launcher
        onDispose { launcher?.unregister() }
    }
    if (pending != null && !busy) {
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text(stringResource(R.string.vf_html_save_png)) },
            text = { Text(document.stem + ".png") },
            confirmButton = {
                TextButton(onClick = {
                    val data = pending ?: return@TextButton
                    busy = true
                    scope.launch {
                        try {
                            val ticket = withContext(Dispatchers.IO) {
                                com.veilframe.app.pdf.PdfPendingSaveStore.stageBytes(
                                    context = context,
                                    tool = ticketTool,
                                    bytes = data,
                                    displayName = document.stem + ".png",
                                    mimeType = "image/png",
                                    successMessage = "Saved",
                                )
                            }
                            activeTicketId = ticket.id
                            val currentPicker = picker ?: throw IllegalStateException("Save picker unavailable")
                            currentPicker.launch(document.stem + ".png")
                        } catch (cancelled: CancellationException) {
                            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                                com.veilframe.app.pdf.PdfPendingSaveStore.removeByTool(context, ticketTool, deleteFile = true)
                            }
                            activeTicketId = null
                            busy = false
                            throw cancelled
                        } catch (_: Exception) {
                            com.veilframe.app.pdf.PdfPendingSaveStore.removeByTool(context, ticketTool, deleteFile = true)
                            activeTicketId = null
                            pending = null
                            busy = false
                            message(R.string.vf_html_png_error)
                        }
                    }
                }) { Text(stringResource(R.string.vf_html_save_png)) }
            },
            dismissButton = {
                TextButton(onClick = { pending = null }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
    if (unverifiedTicketId != null && pending == null && !busy) {
        val retryTicketId = unverifiedTicketId
        val reason = unverifiedReason ?: "readback unavailable"
        val discardRetry = {
            if (retryTicketId != null) {
                com.veilframe.app.pdf.PdfPendingSaveStore.consume(context, retryTicketId, deleteFile = true)
            }
            activeTicketId = null
            unverifiedTicketId = null
            unverifiedReason = null
            Toast.makeText(context, "Retry copy discarded.", Toast.LENGTH_SHORT).show()
        }
        AlertDialog(
            onDismissRequest = discardRetry,
            title = { Text("Save could not be verified") },
            text = {
                Text("${document.stem}.png was written, but readback verification failed ($reason). A temporary retry copy is retained.")
            },
            confirmButton = {
                TextButton(onClick = {
                    val ticket = retryTicketId?.let { com.veilframe.app.pdf.PdfPendingSaveStore.peek(context, it) }
                    val currentPicker = picker
                    if (ticket == null || currentPicker == null) {
                        activeTicketId = null
                        unverifiedTicketId = null
                        unverifiedReason = null
                        Toast.makeText(context, "Pending image expired; please save again.", Toast.LENGTH_LONG).show()
                        return@TextButton
                    }
                    busy = true
                    activeTicketId = ticket.id
                    unverifiedTicketId = null
                    unverifiedReason = null
                    currentPicker.launch(document.stem + ".png")
                }) { Text("Retry save") }
            },
            dismissButton = {
                TextButton(onClick = discardRetry) { Text("Discard") }
            },
        )
    }
    return remember(key) {
        { url: String? ->
            if (!busy && pending == null && unverifiedTicketId == null) {
                if (!HtmlImageSave.accepts(url)) message(R.string.vf_html_png_only)
                else {
                    busy = true
                    scope.launch {
                        try {
                            pending = withContext(Dispatchers.Default) { HtmlImageSave.decode(requireNotNull(url)) }
                        } catch (_: IllegalArgumentException) {
                            message(R.string.vf_html_png_error)
                        } finally { busy = false }
                    }
                }
            }
        }
    }
}
