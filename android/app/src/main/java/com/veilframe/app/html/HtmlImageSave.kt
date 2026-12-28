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
    val key = remember(document) { "html-picture-" + UUID.randomUUID() }
    var picker by remember(key) { mutableStateOf<ActivityResultLauncher<String>?>(null) }
    fun message(id: Int) = Toast.makeText(context, id, Toast.LENGTH_SHORT).show()

    DisposableEffect(key, context) {
        val owner = generateSequence<Context>(context) { (it as? ContextWrapper)?.baseContext }
            .filterIsInstance<ActivityResultRegistryOwner>().firstOrNull()
        val launcher = owner?.activityResultRegistry?.register(key,
            ActivityResultContracts.CreateDocument("image/png")) { uri ->
            val data = pending
            pending = null
            if (uri != null && data != null) {
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(data) }
                                ?: throw IOException()
                        }
                        message(R.string.vf_html_saved_png)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        message(R.string.vf_html_png_error)
                    } finally { busy = false }
                }
            } else busy = false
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
                    try {
                        busy = true
                        checkNotNull(picker).launch(document.stem + ".png")
                    } catch (_: Exception) {
                        pending = null
                        busy = false
                        message(R.string.vf_html_png_error)
                    }
                }) { Text(stringResource(R.string.vf_html_save_png)) }
            },
            dismissButton = {
                TextButton(onClick = { pending = null }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
    return remember(key) {
        { url: String? ->
            if (!busy && pending == null) {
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
