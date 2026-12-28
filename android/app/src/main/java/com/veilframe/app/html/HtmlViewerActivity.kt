package com.veilframe.app.html

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.print.PrintAttributes
import android.print.PrintManager
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import com.veilframe.app.R
import com.veilframe.app.ui.compose.theme.VeilFrameExpressiveTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** File managers supply a temporary read grant, never a filesystem path. */
class HtmlViewerActivity : ComponentActivity() {
    private var selection by mutableStateOf(emptyList<Uri>())
    private val picker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        if (it.isNotEmpty()) selection = it
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent.data
        if (intent.action != Intent.ACTION_VIEW || uri?.scheme != "content" ||
            uri.authority == packageName + ".provider"
        ) {
            finish()
            return
        }
        selection = savedInstanceState?.getParcelableArrayList("files", Uri::class.java) ?: listOf(uri)
        setContentView(ComposeView(this).apply {
            setContent {
                VeilFrameExpressiveTheme {
                    Surface(Modifier.fillMaxSize()) {
                        val files = selection
                        var document by remember(files) { mutableStateOf<HtmlDocument?>(null) }
                        var error by remember(files) { mutableStateOf<String?>(null) }
                        LaunchedEffect(files) {
                            try {
                                document = HtmlDocument.read(applicationContext, files)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (failure: Exception) {
                                error = failure.message ?: getString(R.string.vf_html_read_error)
                            }
                        }
                        val open = { picker.launch(HtmlDocument.pickerTypes) }
                        val page = document
                        if (page != null) {
                            HtmlViewerPane(page, onClose = ::finish, onOpen = open)
                        } else {
                            Column(Modifier.safeDrawingPadding().padding(18.dp)) {
                                if (error == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                                else Text(error.orEmpty(), color = MaterialTheme.colorScheme.error)
                                TextButton(onClick = open) { Text(stringResource(R.string.vf_html_open)) }
                                TextButton(onClick = ::finish) { Text(stringResource(R.string.vf_html_close)) }
                            }
                        }
                    }
                }
            }
        })
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (selection.size <= 65) outState.putParcelableArrayList("files", ArrayList(selection))
        super.onSaveInstanceState(outState)
    }
}

private fun WebView.printDocument(document: HtmlDocument) {
    val manager = checkNotNull(context.getSystemService(PrintManager::class.java))
    manager.print(document.stem, createPrintDocumentAdapter(document.stem),
        PrintAttributes.Builder().setMediaSize(PrintAttributes.MediaSize.ISO_A4).build())
}

@Composable
internal fun HtmlViewerPane(document: HtmlDocument, onClose: () -> Unit, onOpen: (() -> Unit)? = null) {
    val context = LocalContext.current
    var scripts by remember(document) { mutableStateOf(true) }
    var sequence by remember(document) { mutableIntStateOf(0) }
    var find by remember { mutableStateOf(false) }
    key(document, scripts, sequence) {
        var browser by remember { mutableStateOf<WebView?>(null) }
        var client by remember { mutableStateOf<OfflineHtml?>(null) }
        var ready by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }
        var query by remember { mutableStateOf("") }
        var matches by remember { mutableStateOf("") }
        val owner = LocalView.current.findViewTreeLifecycleOwner()
        val timeout = stringResource(R.string.vf_html_timeout)
        LaunchedEffect(ready, error) {
            if (!ready && error == null) {
                delay(30000)
                error = timeout
            }
        }
        DisposableEffect(owner) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_PAUSE) browser?.onPause()
                if (event == Lifecycle.Event.ON_RESUME) browser?.onResume()
            }
            owner?.lifecycle?.addObserver(observer)
            onDispose { owner?.lifecycle?.removeObserver(observer) }
        }
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onClose) { Text(stringResource(R.string.vf_html_close)) }
                Text(document.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.MiddleEllipsis,
                    style = MaterialTheme.typography.titleSmall)
                TextButton(
                    enabled = ready && error == null,
                    onClick = {
                        try { browser?.printDocument(document) }
                        catch (_: Exception) { Toast.makeText(context, R.string.vf_html_print_error, Toast.LENGTH_LONG).show() }
                    },
                ) { Text(stringResource(R.string.vf_html_print)) }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (onOpen != null) TextButton(onClick = onOpen) { Text(stringResource(R.string.vf_html_open)) }
                TextButton(onClick = { sequence++ }) { Text(stringResource(R.string.vf_html_reload)) }
                TextButton(onClick = {
                    find = !find
                    if (!find) { browser?.clearMatches(); query = ""; matches = "" }
                }) { Text(stringResource(R.string.vf_html_find)) }
                FilterChip(selected = scripts, onClick = { scripts = !scripts }, label = { Text(stringResource(R.string.vf_html_scripts)) })
            }
            if (find) Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(query, {
                    query = it
                    matches = ""
                    if (it.isBlank()) browser?.clearMatches() else browser?.findAllAsync(it)
                }, modifier = Modifier.weight(1f), singleLine = true, label = { Text(stringResource(R.string.vf_html_find)) })
                Text(matches, style = MaterialTheme.typography.labelSmall)
                TextButton(onClick = { browser?.findNext(false) }) { Text(stringResource(R.string.vf_html_previous)) }
                TextButton(onClick = { browser?.findNext(true) }) { Text(stringResource(R.string.vf_html_next)) }
            }
            Text(stringResource(if (client?.missingAssets == true && ready) R.string.vf_html_missing else R.string.vf_html_offline),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 5.dp), style = MaterialTheme.typography.bodySmall)
            if (error != null) {
                Text(error.orEmpty(), Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error)
            } else {
                if (!ready) LinearProgressIndicator(Modifier.fillMaxWidth())
                AndroidView(
                    factory = { ctx ->
                        WebView(ctx).apply {
                            browser = this
                            isSaveEnabled = false
                            setFindListener { index, count, done ->
                                if (done) matches = if (count == 0) "0" else "${index + 1}/$count"
                            }
                            val loader = OfflineHtml(document,
                                onLoaded = { ready = true },
                                onFailure = { error = it },
                            )
                            client = loader
                            loader.load(this, scripts = scripts)
                        }
                    },
                    onRelease = { view ->
                        browser = null
                        (view.parent as? ViewGroup)?.removeView(view)
                        view.destroy()
                    },
                    modifier = Modifier.fillMaxWidth().weight(1f),
                )
            }
        }
    }
}
