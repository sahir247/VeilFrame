@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package com.veilframe.app.html

import android.print.PrintAttributes
import android.print.PrintManager
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.findViewTreeOnBackPressedDispatcherOwner
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.compose.runtime.IntState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.produceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.veilframe.app.R
import com.veilframe.app.ui.compose.components.VfExpressiveReveal
import com.veilframe.app.ui.compose.components.VfStatusBadge
import com.veilframe.app.ui.compose.components.VfStatusTone
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

@Composable
private fun HtmlLoadProgressBar(progressState: IntState) {
    val isDeterminate by remember(progressState) {
        derivedStateOf { progressState.intValue in 1..99 }
    }
    if (isDeterminate) {
        LinearWavyProgressIndicator(
            progress = { progressState.intValue / 100f },
            modifier = Modifier.fillMaxWidth(),
        )
    } else {
        LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
    }
}

private fun WebView.printDocument(document: HtmlDocument, letter: Boolean, landscape: Boolean) {
    val manager = checkNotNull(context.getSystemService(PrintManager::class.java))
    val baseSize = if (letter) PrintAttributes.MediaSize.NA_LETTER else PrintAttributes.MediaSize.ISO_A4
    val mediaSize = if (landscape) baseSize.asLandscape() else baseSize.asPortrait()
    manager.print(
        document.stem,
        createPrintDocumentAdapter(document.stem),
        PrintAttributes.Builder().setMediaSize(mediaSize).build(),
    )
}

@Composable
internal fun HtmlViewerPane(
    document: HtmlDocument,
    onClose: () -> Unit,
    onOpen: (() -> Unit)? = null,
    onAssets: (() -> Unit)? = null,
    letter: Boolean = false,
    landscape: Boolean = false,
    initialAllowNetwork: Boolean = false,
    initialAllowScripts: Boolean = true,
) {
    val context = LocalContext.current
    val savePng = rememberHtmlImageSave(document)
    val initialNetwork = document.cachedNetworkInfo
    val detectedNetwork by produceState(initialValue = initialNetwork ?: ExternalNetworkInfo(), document) {
        if (initialNetwork == null) {
            value = withContext(Dispatchers.Default) { document.ensureNetworkInfo() }
        }
    }
    var scripts by remember(document) { mutableStateOf(initialAllowScripts) }
    var allowNetwork by remember(document) { mutableStateOf(initialAllowNetwork) }
    var desktopView by remember(document) { mutableStateOf(true) }
    var textZoom by remember(document) { mutableIntStateOf(100) }
    var networkDecisionMade by remember(document) { mutableStateOf(initialAllowNetwork) }
    var showNetworkPrompt by remember(document) {
        mutableStateOf(!initialAllowNetwork && (initialNetwork?.needed == true))
    }
    LaunchedEffect(document, detectedNetwork) {
        if (!allowNetwork && !networkDecisionMade && detectedNetwork.needed) {
            showNetworkPrompt = true
        }
    }
    var runtimeBlockedHosts by remember(document) { mutableStateOf(emptySet<String>()) }
    var sequence by remember(document) { mutableIntStateOf(0) }
    var findOpen by remember { mutableStateOf(false) }
    var menuExpanded by remember { mutableStateOf(false) }
    var showControlsSheet by remember { mutableStateOf(false) }

    val allHosts = remember(detectedNetwork, runtimeBlockedHosts) {
        (detectedNetwork.hosts + runtimeBlockedHosts).distinct()
    }

    if (showNetworkPrompt && !allowNetwork) {
        val detail = when {
            allHosts.isNotEmpty() && detectedNetwork.hasDynamicRequests ->
                allHosts.joinToString("\n") + "\n" + stringResource(R.string.vf_html_net_dynamic)
            allHosts.isNotEmpty() -> allHosts.joinToString("\n")
            else -> stringResource(R.string.vf_html_net_dynamic)
        }
        AlertDialog(
            onDismissRequest = {
                networkDecisionMade = true
                showNetworkPrompt = false
            },
            icon = {
                Icon(
                    painter = painterResource(R.drawable.ic_lock_open),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
            },
            title = {
                Text(
                    text = stringResource(R.string.vf_html_net_title),
                    style = MaterialTheme.typography.headlineSmallEmphasized,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = stringResource(R.string.vf_html_net_message),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = detail,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        allowNetwork = true
                        networkDecisionMade = true
                        showNetworkPrompt = false
                        sequence++
                    },
                    shapes = ButtonDefaults.shapes(),
                ) {
                    Text(stringResource(R.string.vf_html_net_allow))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        networkDecisionMade = true
                        showNetworkPrompt = false
                    },
                ) {
                    Text(stringResource(R.string.vf_html_net_keep_offline))
                }
            },
        )
    }

    key(document, scripts, allowNetwork, desktopView, sequence) {
        var browser by remember { mutableStateOf<WebView?>(null) }
        var activeClient by remember { mutableStateOf<OfflineHtml?>(null) }
        var missingAssets by remember { mutableStateOf(false) }
        var blockedDuringLoad by remember { mutableStateOf(false) }
        var ready by remember { mutableStateOf(false) }
        val loadProgressState = remember { mutableIntStateOf(0) }
        var scrolledDown by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }
        var query by remember { mutableStateOf("") }
        var matches by remember { mutableStateOf("") }
        val hostView = LocalView.current
        val owner = hostView.findViewTreeLifecycleOwner()
        val timeout = stringResource(R.string.vf_html_timeout)
        val searchFocusRequester = remember { FocusRequester() }
        val keyboardController = LocalSoftwareKeyboardController.current

        DisposableEffect(hostView, owner, findOpen) {
            val dispatcher = hostView.findViewTreeOnBackPressedDispatcherOwner()?.onBackPressedDispatcher
            if (!findOpen || dispatcher == null) {
                onDispose {}
            } else {
                val callback = object : OnBackPressedCallback(true) {
                    override fun handleOnBackPressed() {
                        findOpen = false
                        browser?.clearMatches()
                        query = ""
                        matches = ""
                    }
                }
                if (owner != null) dispatcher.addCallback(owner, callback) else dispatcher.addCallback(callback)
                onDispose { callback.remove() }
            }
        }

        LaunchedEffect(browser, textZoom) {
            browser?.settings?.textZoom = textZoom
        }
        LaunchedEffect(findOpen) {
            if (findOpen) {
                delay(80)
                searchFocusRequester.requestFocus()
                keyboardController?.show()
            } else {
                keyboardController?.hide()
            }
        }
        LaunchedEffect(ready, error) {
            if (!ready && error == null) {
                delay(30_000)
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

        val isBlocked = !allowNetwork && (blockedDuringLoad || detectedNetwork.needed)
        val statusBadge = when {
            missingAssets && ready -> Triple(
                stringResource(R.string.vf_html_status_missing),
                VfStatusTone.WARNING,
                R.drawable.ic_info_outline,
            )
            allowNetwork -> Triple(
                stringResource(R.string.vf_html_status_online),
                VfStatusTone.INFO,
                R.drawable.ic_lock_open,
            )
            isBlocked -> Triple(
                stringResource(R.string.vf_html_status_blocked),
                VfStatusTone.WARNING,
                R.drawable.ic_info_outline,
            )
            else -> Triple(
                stringResource(R.string.vf_html_status_offline),
                VfStatusTone.SUCCESS,
                R.drawable.ic_check_circle,
            )
        }

        val motion = MaterialTheme.motionScheme

        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .imePadding(),
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal),
            topBar = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
                ) {
                    TopAppBar(
                        windowInsets = WindowInsets(0),
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.background,
                        ),
                        navigationIcon = {
                            IconButton(onClick = onClose, modifier = Modifier.size(48.dp)) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_arrow_back),
                                    contentDescription = stringResource(R.string.vf_html_close),
                                )
                            }
                        },
                        title = {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                                modifier = Modifier
                                    .clickable { showControlsSheet = true }
                                    .padding(vertical = 2.dp),
                            ) {
                                Text(
                                    text = document.name,
                                    style = MaterialTheme.typography.titleMediumEmphasized,
                                    maxLines = 1,
                                    overflow = TextOverflow.MiddleEllipsis,
                                )
                                VfStatusBadge(
                                    label = statusBadge.first,
                                    tone = statusBadge.second,
                                    iconRes = statusBadge.third,
                                    announceChanges = true,
                                )
                            }
                        },
                        actions = {
                            IconButton(
                                onClick = {
                                    findOpen = !findOpen
                                    if (!findOpen) {
                                        browser?.clearMatches()
                                        query = ""
                                        matches = ""
                                    }
                                },
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_search),
                                    contentDescription = stringResource(R.string.vf_html_find),
                                    tint = if (findOpen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            IconButton(
                                enabled = ready && error == null,
                                onClick = {
                                    try {
                                        browser?.printDocument(document, letter, landscape)
                                    } catch (_: Exception) {
                                        Toast.makeText(context, R.string.vf_html_print_error, Toast.LENGTH_LONG).show()
                                    }
                                },
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_print),
                                    contentDescription = stringResource(R.string.vf_html_print),
                                )
                            }
                            Box {
                                IconButton(
                                    onClick = { menuExpanded = true },
                                    modifier = Modifier.size(48.dp),
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_more_vert),
                                        contentDescription = stringResource(R.string.vf_html_more),
                                    )
                                }
                                DropdownMenu(
                                    expanded = menuExpanded,
                                    onDismissRequest = { menuExpanded = false },
                                ) {
                                    if (onOpen != null) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.vf_html_open)) },
                                            leadingIcon = { Icon(painterResource(R.drawable.ic_folder_open), null, Modifier.size(20.dp)) },
                                            onClick = { menuExpanded = false; onOpen() },
                                        )
                                    }
                                    if (onAssets != null) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.vf_html_choose_assets)) },
                                            leadingIcon = { Icon(painterResource(R.drawable.ic_folder_open), null, Modifier.size(20.dp)) },
                                            onClick = { menuExpanded = false; onAssets() },
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.vf_html_reload)) },
                                        leadingIcon = { Icon(painterResource(R.drawable.ic_reset), null, Modifier.size(20.dp)) },
                                        onClick = { menuExpanded = false; sequence++ },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.vf_html_controls_title)) },
                                        leadingIcon = { Icon(painterResource(R.drawable.ic_info_outline), null, Modifier.size(20.dp)) },
                                        onClick = { menuExpanded = false; showControlsSheet = true },
                                    )
                                    HorizontalDivider()
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.vf_html_scripts)) },
                                        trailingIcon = {
                                            if (scripts) Icon(painterResource(R.drawable.ic_done), null, Modifier.size(18.dp))
                                        },
                                        onClick = { menuExpanded = false; scripts = !scripts },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.vf_html_internet)) },
                                        trailingIcon = {
                                            if (allowNetwork) Icon(painterResource(R.drawable.ic_done), null, Modifier.size(18.dp))
                                        },
                                        onClick = {
                                            menuExpanded = false
                                            if (allowNetwork) {
                                                allowNetwork = false
                                                networkDecisionMade = true
                                            } else {
                                                showNetworkPrompt = true
                                            }
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.vf_html_desktop_view)) },
                                        trailingIcon = {
                                            if (desktopView) Icon(painterResource(R.drawable.ic_done), null, Modifier.size(18.dp))
                                        },
                                        onClick = { menuExpanded = false; desktopView = !desktopView },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.vf_html_scroll_top)) },
                                        leadingIcon = { Icon(painterResource(R.drawable.ic_expand_less), null, Modifier.size(20.dp)) },
                                        onClick = {
                                            menuExpanded = false
                                            browser?.evaluateJavascript("window.scrollTo({top:0,behavior:'smooth'})", null)
                                        },
                                    )
                                }
                            }
                        },
                    )

                    VfExpressiveReveal(visible = findOpen) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                            ) {
                                Box(modifier = Modifier.weight(1f)) {
                                    if (query.isEmpty()) {
                                        Text(
                                            text = stringResource(R.string.vf_html_find_hint),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    BasicTextField(
                                        value = query,
                                        onValueChange = {
                                            query = it
                                            matches = ""
                                            if (it.isBlank()) browser?.clearMatches() else browser?.findAllAsync(it)
                                        },
                                        singleLine = true,
                                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                                            color = MaterialTheme.colorScheme.onSurface,
                                        ),
                                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                        keyboardActions = KeyboardActions(onSearch = { browser?.findNext(true) }),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                            .padding(vertical = 12.dp)
                                            .focusRequester(searchFocusRequester),
                                    )
                                }
                                if (matches.isNotEmpty()) {
                                    Text(
                                        text = matches,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = FontFamily.Monospace,
                                            fontFeatureSettings = "tnum",
                                        ),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier
                                            .padding(end = 4.dp)
                                            .semantics { liveRegion = LiveRegionMode.Polite },
                                    )
                                }
                                IconButton(
                                    onClick = { browser?.findNext(false) },
                                    enabled = query.isNotBlank(),
                                    modifier = Modifier.size(48.dp),
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_expand_less),
                                        contentDescription = stringResource(R.string.vf_html_previous),
                                    )
                                }
                                IconButton(
                                    onClick = { browser?.findNext(true) },
                                    enabled = query.isNotBlank(),
                                    modifier = Modifier.size(48.dp),
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_expand_more),
                                        contentDescription = stringResource(R.string.vf_html_next),
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        findOpen = false
                                        browser?.clearMatches()
                                        query = ""
                                        matches = ""
                                    },
                                    modifier = Modifier.size(48.dp),
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_close),
                                        contentDescription = stringResource(R.string.vf_html_close),
                                    )
                                }
                            }
                        }
                    }

                    // Show contextual notice strip only when action is useful; keep clean offline pages full-bleed.
                    val showMissingStrip = ready && missingAssets
                    val showBlockedStrip = !showMissingStrip && isBlocked
                    VfExpressiveReveal(visible = showMissingStrip || showBlockedStrip) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_info_outline),
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = stringResource(
                                        if (showMissingStrip) R.string.vf_html_missing else R.string.vf_html_net_blocked_banner,
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                if (showBlockedStrip) {
                                    TextButton(
                                        onClick = { showNetworkPrompt = true },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Text(stringResource(R.string.vf_html_net_allow_short))
                                    }
                                } else if (onAssets != null) {
                                    TextButton(
                                        onClick = onAssets,
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Text(stringResource(R.string.vf_html_open_files_short))
                                    }
                                }
                            }
                        }
                    }

                    VfExpressiveReveal(visible = !ready && error == null) {
                        HtmlLoadProgressBar(loadProgressState)
                    }
                }
            },
            floatingActionButton = {
                AnimatedVisibility(
                    visible = scrolledDown && error == null && ready,
                    enter = fadeIn(motion.fastEffectsSpec()) + scaleIn(motion.fastSpatialSpec(), initialScale = 0.85f),
                    exit = fadeOut(motion.fastEffectsSpec()) + scaleOut(motion.fastSpatialSpec(), targetScale = 0.85f),
                ) {
                    SmallFloatingActionButton(
                        onClick = {
                            browser?.evaluateJavascript("window.scrollTo({top:0,behavior:'smooth'})", null)
                        },
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_expand_less),
                            contentDescription = stringResource(R.string.vf_html_scroll_top),
                        )
                    }
                }
            },
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                if (error != null) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                    ) {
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
                            text = stringResource(R.string.vf_html_error_title),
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
                        Spacer(Modifier.height(20.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = { sequence++ },
                                shapes = ButtonDefaults.shapes(),
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Icon(painterResource(R.drawable.ic_reset), null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.vf_html_retry))
                            }
                            if (scripts) {
                                FilledTonalButton(
                                    onClick = { scripts = false },
                                    shapes = ButtonDefaults.shapes(),
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(stringResource(R.string.vf_html_retry_no_js))
                                }
                            }
                        }
                    }
                } else {
                    AndroidView(
                        factory = { ctx ->
                            WebView(ctx).apply {
                                browser = this
                                isSaveEnabled = false
                                setFindListener { index, count, done ->
                                    if (done) matches = if (count == 0) "0" else "${index + 1}/$count"
                                }
                                setOnScrollChangeListener { _, _, scrollY, _, _ ->
                                    val show = scrollY > 900
                                    if (show != scrolledDown) scrolledDown = show
                                }
                                webChromeClient = object : WebChromeClient() {
                                    override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                        loadProgressState.intValue = newProgress.coerceIn(0, 100)
                                    }
                                }
                                val loader = OfflineHtml(
                                    document = document,
                                    onLoaded = {
                                        ready = true
                                        loadProgressState.intValue = 100
                                    },
                                    onFailure = { error = it },
                                    allowNetwork = allowNetwork,
                                    onMissingAsset = { missingAssets = true },
                                    onNetworkBlocked = { blockedHost ->
                                        blockedDuringLoad = true
                                        if (blockedHost !in runtimeBlockedHosts) {
                                            runtimeBlockedHosts = runtimeBlockedHosts + blockedHost
                                        }
                                        if (!allowNetwork && !networkDecisionMade) {
                                            showNetworkPrompt = true
                                        }
                                    },
                                )
                                activeClient = loader
                                loader.load(this, forPdf = !desktopView, scripts = scripts)
                                // Always keep pinch-zoom enabled even in mobile-fit mode.
                                settings.setSupportZoom(true)
                                settings.builtInZoomControls = true
                                settings.displayZoomControls = false
                                settings.textZoom = textZoom
                                isLongClickable = true
                                setDownloadListener { url, _, _, _, _ -> savePng(url) }
                                setOnLongClickListener {
                                    val url = hitTestResult?.extra
                                    if (!HtmlImageSave.accepts(url)) false else {
                                        savePng(url)
                                        true
                                    }
                                }
                            }
                        },
                        onRelease = { view ->
                            activeClient?.teardown(view)
                            activeClient = null
                            browser = null
                            (view.parent as? ViewGroup)?.removeView(view)
                            view.destroy()
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }

    if (showControlsSheet) {
        val paperName = stringResource(if (letter) R.string.vf_html_paper_letter else R.string.vf_html_paper_a4)
        val orientationName = stringResource(if (landscape) R.string.vf_html_landscape else R.string.vf_html_portrait)
        ModalBottomSheet(
            onDismissRequest = { showControlsSheet = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = stringResource(R.string.vf_html_controls_title),
                        style = MaterialTheme.typography.titleMediumEmphasized,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = { showControlsSheet = false }, modifier = Modifier.size(48.dp)) {
                        Icon(
                            painter = painterResource(R.drawable.ic_close),
                            contentDescription = stringResource(R.string.vf_html_close),
                        )
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                ViewerToggleRow(
                    title = stringResource(R.string.vf_html_scripts),
                    subtitle = stringResource(R.string.vf_html_scripts_desc),
                    checked = scripts,
                    onCheckedChange = { scripts = it },
                )
                ViewerToggleRow(
                    title = stringResource(R.string.vf_html_internet),
                    subtitle = stringResource(R.string.vf_html_internet_desc),
                    checked = allowNetwork,
                    onCheckedChange = { enable ->
                        if (enable) {
                            showControlsSheet = false
                            showNetworkPrompt = true
                        } else {
                            allowNetwork = false
                            networkDecisionMade = true
                        }
                    },
                )
                ViewerToggleRow(
                    title = stringResource(R.string.vf_html_desktop_view),
                    subtitle = stringResource(R.string.vf_html_desktop_view_desc),
                    checked = desktopView,
                    onCheckedChange = { desktopView = it },
                )

                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = stringResource(R.string.vf_html_text_size),
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = stringResource(R.string.vf_html_text_size_value, textZoom),
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontFeatureSettings = "tnum",
                                ),
                                color = MaterialTheme.colorScheme.primary,
                            )
                            if (textZoom != 100) {
                                TextButton(onClick = { textZoom = 100 }) {
                                    Text(stringResource(R.string.vf_html_reset))
                                }
                            }
                        }
                        val textZoomSlider = remember {
                            SliderState(value = textZoom.toFloat(), steps = 24, trackRange = 75f..200f)
                        }
                        LaunchedEffect(textZoom) {
                            val target = textZoom.toFloat()
                            if (textZoomSlider.value != target) textZoomSlider.value = target
                        }
                        Slider(
                            state = textZoomSlider,
                            onValueChange = { raw ->
                                textZoomSlider.value = raw
                                textZoom = ((raw / 5f).roundToInt() * 5).coerceIn(75, 200)
                            },
                        )
                    }
                }

                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.vf_html_details_title),
                            style = MaterialTheme.typography.titleSmallEmphasized,
                        )
                        Text(
                            text = document.name,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = pluralStringResource(R.plurals.vf_html_details_assets, document.resources.size, document.resources.size),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (document.resources.isNotEmpty()) {
                            Text(
                                text = document.resources.keys.take(12).joinToString(", "),
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            text = stringResource(R.string.vf_html_details_paper, "$paperName $orientationName"),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (allHosts.isNotEmpty()) {
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = stringResource(R.string.vf_html_details_hosts),
                                style = MaterialTheme.typography.labelMediumEmphasized,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = allHosts.joinToString(", "),
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = stringResource(R.string.vf_html_details_security),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ViewerToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 4.dp, vertical = 4.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
