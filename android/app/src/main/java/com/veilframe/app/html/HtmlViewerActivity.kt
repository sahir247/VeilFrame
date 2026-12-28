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
import com.veilframe.app.R
import com.veilframe.app.ui.compose.theme.VeilFrameExpressiveTheme
import kotlinx.coroutines.CancellationException

/** File managers supply a temporary read grant, never a filesystem path. */
class HtmlViewerActivity : ComponentActivity() {
    private var selection by mutableStateOf(emptyList<Uri>())
    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) selection = listOf(uri)
    }
    private val assets = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { linked ->
        if (linked.isNotEmpty() && selection.isNotEmpty()) selection = selection.take(1) + linked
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
        selection = savedInstanceState?.getParcelableArrayList("files", Uri::class.java) ?: listOf(uri)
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
                        val files = selection
                        var document by remember(files) { mutableStateOf<HtmlDocument?>(null) }
                        var error by remember(files) { mutableStateOf<String?>(null) }
                        LaunchedEffect(files) {
                            try {
                                val page = HtmlDocument.read(applicationContext, files.take(1))
                                document = if (files.size == 1) page else {
                                    try {
                                        HtmlDocument.attachAssets(applicationContext, page, files.drop(1))
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (failure: Exception) {
                                        android.widget.Toast.makeText(applicationContext, failure.message
                                            ?: getString(R.string.vf_html_read_error), android.widget.Toast.LENGTH_LONG).show()
                                        selection = files.take(1)
                                        page
                                    }
                                }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (failure: Exception) {
                                error = failure.message ?: getString(R.string.vf_html_read_error)
                            }
                        }
                        val open = { picker.launch(HtmlDocument.pickerTypes) }
                        val page = document
                        if (page != null) {
                            HtmlViewerPane(page, onClose = ::finish, onOpen = open,
                                onAssets = { assets.launch(HtmlDocument.assetTypes) })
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
        if (selection.size <= 65) outState.putParcelableArrayList("files", ArrayList(selection))
        super.onSaveInstanceState(outState)
    }
}
