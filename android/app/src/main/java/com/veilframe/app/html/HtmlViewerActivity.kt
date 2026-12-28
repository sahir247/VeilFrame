@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.veilframe.app.html

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.veilframe.app.R
import com.veilframe.app.ui.compose.theme.VeilFrameExpressiveTheme
import kotlinx.coroutines.CancellationException

// A rotation must not re-read the provider, drop linked files or ask for consent twice.
// Only the original URI goes in saved instance state, never the page bytes or an online grant.
internal class HtmlViewerSession : ViewModel() {
    var selection by mutableStateOf<Uri?>(null)
    var document by mutableStateOf<HtmlDocument?>(null)
    var internet by mutableStateOf<Boolean?>(null)
    var scripts by mutableStateOf(true)
    var setup by mutableStateOf(false)
    var manageFiles by mutableStateOf(false)
    var setupProvisionalDoc by mutableStateOf<HtmlDocument?>(null)
    var setupStep by mutableStateOf<HtmlSetupStep?>(null)

    fun select(uri: Uri) {
        document = null
        setup = false
        manageFiles = false
        internet = null
        scripts = true
        setupProvisionalDoc = null
        setupStep = null
        selection = uri
    }
}

/** File managers supply a temporary read grant, never a filesystem path. */
class HtmlViewerActivity : ComponentActivity() {
    private val session by lazy { ViewModelProvider(this)[HtmlViewerSession::class.java] }
    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) session.select(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent.data
        if (intent.action != Intent.ACTION_VIEW || uri?.scheme != "content" ||
            uri.authority.equals(packageName + ".provider", ignoreCase = true)
        ) {
            finish()
            return
        }
        if (session.selection == null) session.select(savedInstanceState?.getParcelable("html", Uri::class.java) ?: uri)
        setContentView(ComposeView(this).apply {
            setContent {
                VeilFrameExpressiveTheme {
                    val isLightSurface = MaterialTheme.colorScheme.surface.luminance() > 0.5f
                    val view = LocalView.current
                    SideEffect {
                        WindowCompat.getInsetsController(window, view).apply {
                            isAppearanceLightStatusBars = isLightSurface
                            isAppearanceLightNavigationBars = isLightSurface
                        }
                    }
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        val selected = session.selection ?: return@Surface
                        var document by session::document
                        var error by remember(selected) { mutableStateOf<String?>(null) }
                        var setup by session::setup
                        var manageFiles by session::manageFiles
                        var internet by session::internet
                        LaunchedEffect(selected, document == null) {
                            if (document != null) return@LaunchedEffect
                            try {
                                val loaded = HtmlDocument.read(applicationContext, listOf(selected))
                                setup = loaded.ensureNetworkInfo().setupStep() != HtmlSetupStep.DONE
                                document = loaded
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (failure: Exception) {
                                error = failure.message ?: getString(R.string.vf_html_read_error)
                            }
                        }
                        val open = { picker.launch(HtmlDocument.pickerTypes) }
                        val page = document
                        if (page != null && (setup || manageFiles)) {
                            // Keep the WebView out of composition until both decisions are complete.
                            HtmlFileSetup(
                                original = page,
                                forceFiles = manageFiles,
                                retainedDocument = session.setupProvisionalDoc,
                                retainedStep = session.setupStep,
                                onRetainState = { d, s ->
                                    session.setupProvisionalDoc = d
                                    session.setupStep = s
                                },
                                onCancel = {
                                    session.setupProvisionalDoc = null
                                    session.setupStep = null
                                    if (manageFiles) manageFiles = false else finish()
                                },
                            ) { resolved, allowed ->
                                session.setupProvisionalDoc = null
                                session.setupStep = null
                                document = resolved
                                internet = allowed
                                setup = false
                                manageFiles = false
                            }
                        } else if (page != null) {
                            HtmlViewerPane(page, onClose = ::finish, onOpen = open,
                                onAssets = { manageFiles = true },
                                initialAllowNetwork = internet == true,
                                initialAllowScripts = session.scripts,
                                initialNetworkDecided = internet != null,
                                onNetworkDecision = { internet = it },
                                onScriptsDecision = { session.scripts = it })
                        } else {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .safeDrawingPadding()
                                    .padding(24.dp),
                            ) {
                                if (error == null) {
                                    LoadingIndicator(modifier = Modifier.size(48.dp))
                                    Spacer(Modifier.height(14.dp))
                                    Text(
                                        text = stringResource(R.string.vf_html_loading),
                                        style = MaterialTheme.typography.titleSmallEmphasized,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                } else {
                                    Surface(
                                        color = MaterialTheme.colorScheme.errorContainer,
                                        shape = RoundedCornerShape(20.dp),
                                        modifier = Modifier.size(64.dp),
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                painter = painterResource(R.drawable.ic_info_outline),
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                                modifier = Modifier.size(30.dp),
                                            )
                                        }
                                    }
                                    Spacer(Modifier.height(16.dp))
                                    Text(
                                        text = stringResource(R.string.vf_html_read_error),
                                        style = MaterialTheme.typography.titleMediumEmphasized,
                                        textAlign = TextAlign.Center,
                                    )
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        text = error.orEmpty(),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center,
                                    )
                                }
                                Spacer(Modifier.height(22.dp))
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    if (error != null) {
                                        Button(
                                            onClick = open,
                                            shapes = ButtonDefaults.shapes(),
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        ) {
                                            Icon(painterResource(R.drawable.ic_folder_open), null, Modifier.size(18.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text(stringResource(R.string.vf_html_open))
                                        }
                                    }
                                    TextButton(
                                        onClick = ::finish,
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Text(stringResource(R.string.vf_html_close))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        })
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putParcelable("html", session.selection)
        super.onSaveInstanceState(outState)
    }
}
