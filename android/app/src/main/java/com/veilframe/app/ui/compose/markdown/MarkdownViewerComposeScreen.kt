@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package com.veilframe.app.ui.compose.markdown

import android.widget.FrameLayout
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.veilframe.app.R
import com.veilframe.app.markdown.TocItem

data class MarkdownViewerUiState(
    val title: String = "Document.md",
    val isEditMode: Boolean = false,
    val isLoading: Boolean = false,
    val isSearchActive: Boolean = false,
    val searchQuery: String = "",
    val searchCountLabel: String = "",
    val errorDetails: String? = null,
    val editorValue: TextFieldValue = TextFieldValue(""),
    val tocItems: List<TocItem> = emptyList(),
    val showTocSheet: Boolean = false,
    val readingWidthIsFull: Boolean = false,
    val themeIsDark: Boolean = true,
    val internetEnabled: Boolean = false,
)

class MarkdownViewerCallbacks(
    val onBack: () -> Unit,
    val onOpenToc: () -> Unit,
    val onDismissToc: () -> Unit,
    val onSelectTocItem: (TocItem) -> Unit,
    val onOpenSearch: () -> Unit,
    val onCloseSearch: () -> Unit,
    val onSearchQueryChange: (String) -> Unit,
    val onSearchPrev: () -> Unit,
    val onSearchNext: () -> Unit,
    val onSwitchToPreview: () -> Unit,
    val onSwitchToWrite: () -> Unit,
    val onEditorValueChange: (TextFieldValue) -> Unit,
    val onSaveAs: () -> Unit,
    val onRetry: () -> Unit,
    val onNewDocument: () -> Unit,
    val onOpenFile: () -> Unit,
    val onSaveDocument: () -> Unit,
    val onToggleWidth: () -> Unit,
    val onFontSize: () -> Unit,
    val onToggleTheme: () -> Unit,
    val onCopyRaw: () -> Unit,
    val onShare: () -> Unit,
    val onOpenWith: () -> Unit,
    val onToggleInternet: () -> Unit,
    val onReload: () -> Unit,
    val onWebSurfaceReady: (FrameLayout) -> Unit,
)

/**
 * M3 Expressive (`1.5.0-beta02`) Markdown Viewer & live editor.
 * Keeps the hardened offline `WebView` mounted inside an [AndroidView] `FrameLayout`
 * (hidden via `GONE` in Write mode so scroll position and crash-recovery stay intact).
 */
@Composable
fun MarkdownViewerComposeScreen(
    state: MarkdownViewerUiState,
    cb: MarkdownViewerCallbacks,
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Scaffold(
        modifier = Modifier.consumeWindowInsets(WindowInsets.safeDrawing),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0),
        topBar = {
            Column(modifier = Modifier.fillMaxWidth()) {
                TopAppBar(
                    windowInsets = WindowInsets(0),
                    title = {
                        Text(
                            text = state.title,
                            style = MaterialTheme.typography.titleLargeEmphasized,
                            maxLines = 1,
                            overflow = TextOverflow.MiddleEllipsis,
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = cb.onBack) {
                            Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = stringResource(R.string.vf_common_back))
                        }
                    },
                    actions = {
                        IconButton(onClick = cb.onOpenToc) {
                            Icon(painterResource(R.drawable.ic_toc), contentDescription = stringResource(R.string.vf_md_toc_cd))
                        }
                        IconButton(onClick = cb.onOpenSearch) {
                            Icon(painterResource(R.drawable.ic_search), contentDescription = stringResource(R.string.vf_md_search_cd))
                        }
                        Box {
                            IconButton(onClick = { menuExpanded = true }, modifier = Modifier.size(48.dp)) {
                                Icon(painterResource(R.drawable.ic_more_vert), contentDescription = stringResource(R.string.vf_md_more_cd))
                            }
                            DropdownMenu(
                                expanded = menuExpanded,
                                onDismissRequest = { menuExpanded = false },
                            ) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.vf_md_new_doc)) },
                                    onClick = { menuExpanded = false; cb.onNewDocument() },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.vf_md_open_file)) },
                                    onClick = { menuExpanded = false; cb.onOpenFile() },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.vf_common_save)) },
                                    onClick = { menuExpanded = false; cb.onSaveDocument() },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.vf_md_save_as)) },
                                    onClick = { menuExpanded = false; cb.onSaveAs() },
                                )
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = { Text(stringResource(if (state.readingWidthIsFull) R.string.vf_md_width_comfortable else R.string.vf_md_width_full)) },
                                    onClick = { menuExpanded = false; cb.onToggleWidth() },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.vf_md_text_size)) },
                                    onClick = { menuExpanded = false; cb.onFontSize() },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(if (state.themeIsDark) R.string.vf_md_theme_light else R.string.vf_md_theme_dark)) },
                                    onClick = { menuExpanded = false; cb.onToggleTheme() },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(if (state.internetEnabled) R.string.vf_md_remote_on else R.string.vf_md_remote_off)) },
                                    onClick = { menuExpanded = false; cb.onToggleInternet() },
                                )
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.vf_md_copy_raw)) },
                                    onClick = { menuExpanded = false; cb.onCopyRaw() },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.vf_common_share_ellipsis)) },
                                    onClick = { menuExpanded = false; cb.onShare() },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.vf_md_open_with)) },
                                    onClick = { menuExpanded = false; cb.onOpenWith() },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.vf_md_reload)) },
                                    onClick = { menuExpanded = false; cb.onReload() },
                                )
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                    ),
                )

                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            ToggleButton(
                                checked = !state.isEditMode,
                                onCheckedChange = { checked -> if (checked) cb.onSwitchToPreview() },
                                shapes = ButtonGroupDefaults.connectedLeadingButtonShapes(),
                                contentPadding = PaddingValues(horizontal = 10.dp),
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Icon(painterResource(R.drawable.ic_visibility), null, Modifier.size(16.dp))
                                Spacer(Modifier.width(5.dp))
                                Text(stringResource(R.string.vf_md_preview), maxLines = 1)
                            }
                            ToggleButton(
                                checked = state.isEditMode,
                                onCheckedChange = { checked -> if (checked) cb.onSwitchToWrite() },
                                shapes = ButtonGroupDefaults.connectedTrailingButtonShapes(),
                                contentPadding = PaddingValues(horizontal = 10.dp),
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Icon(painterResource(R.drawable.ic_edit), null, Modifier.size(16.dp))
                                Spacer(Modifier.width(5.dp))
                                Text(stringResource(R.string.vf_md_write), maxLines = 1)
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        IconButton(
                            onClick = cb.onToggleWidth,
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                painter = painterResource(
                                    if (state.readingWidthIsFull) R.drawable.ic_width_narrow else R.drawable.ic_width_wide,
                                ),
                                contentDescription = stringResource(
                                    if (state.readingWidthIsFull) R.string.vf_md_cd_width_comfortable else R.string.vf_md_cd_width_full,
                                ),
                                tint = if (state.readingWidthIsFull) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                        IconButton(
                            onClick = cb.onToggleTheme,
                            modifier = Modifier.size(48.dp),
                        ) {
                            val iconMotion = MaterialTheme.motionScheme
                            AnimatedContent(
                                targetState = state.themeIsDark,
                                transitionSpec = {
                                    (fadeIn(iconMotion.fastEffectsSpec()) + scaleIn(iconMotion.fastSpatialSpec(), 0.8f)) togetherWith
                                        (fadeOut(iconMotion.fastEffectsSpec()) + scaleOut(iconMotion.fastSpatialSpec(), 0.8f))
                                },
                                label = "md_theme_icon",
                            ) { isDark ->
                                Icon(
                                    painter = painterResource(if (isDark) R.drawable.ic_light_mode else R.drawable.ic_dark_mode),
                                    contentDescription = stringResource(if (isDark) R.string.vf_md_cd_theme_light else R.string.vf_md_cd_theme_dark),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        FilledTonalIconButton(
                            onClick = cb.onSaveAs,
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(painterResource(R.drawable.ic_action_save), contentDescription = stringResource(R.string.vf_md_cd_save_as))
                        }
                    }
                }

                AnimatedVisibility(
                    visible = state.isSearchActive,
                    enter = expandVertically(MaterialTheme.motionScheme.fastSpatialSpec()),
                    exit = shrinkVertically(MaterialTheme.motionScheme.fastSpatialSpec()),
                ) {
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
                            val searchFocusRequester = remember { FocusRequester() }
                            val keyboardController = LocalSoftwareKeyboardController.current
                            LaunchedEffect(state.isSearchActive) {
                                if (state.isSearchActive) {
                                    kotlinx.coroutines.delay(80)
                                    searchFocusRequester.requestFocus()
                                    keyboardController?.show()
                                }
                            }
                            Box(modifier = Modifier.weight(1f)) {
                                if (state.searchQuery.isEmpty()) {
                                    Text(
                                        text = stringResource(R.string.vf_md_find_hint),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                BasicTextField(
                                    value = state.searchQuery,
                                    onValueChange = cb.onSearchQueryChange,
                                    singleLine = true,
                                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                                        color = MaterialTheme.colorScheme.onSurface,
                                    ),
                                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                    keyboardActions = KeyboardActions(onSearch = { cb.onSearchNext() }),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .focusRequester(searchFocusRequester)
                                        .padding(vertical = 12.dp),
                                )
                            }
                            if (state.searchCountLabel.isNotEmpty()) {
                                Text(
                                    text = state.searchCountLabel,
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
                            IconButton(onClick = cb.onSearchPrev) {
                                Icon(painterResource(R.drawable.ic_expand_less), contentDescription = stringResource(R.string.vf_md_prev_match_cd))
                            }
                            IconButton(onClick = cb.onSearchNext) {
                                Icon(painterResource(R.drawable.ic_expand_more), contentDescription = stringResource(R.string.vf_md_next_match_cd))
                            }
                            IconButton(onClick = cb.onCloseSearch) {
                                Icon(painterResource(R.drawable.ic_close), contentDescription = stringResource(R.string.vf_md_close_search_cd))
                            }
                        }
                    }
                }

                AnimatedVisibility(
                    visible = state.isLoading,
                    enter = expandVertically(MaterialTheme.motionScheme.fastSpatialSpec()) + fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()),
                    exit = shrinkVertically(MaterialTheme.motionScheme.fastSpatialSpec()) + fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()),
                ) {
                    LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        },
    ) { padding ->
        val motion = MaterialTheme.motionScheme
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            // Keep the offline WebView surface attached so switching Write <-> Preview never resets it.
            AndroidView(
                factory = { ctx ->
                    FrameLayout(ctx).also(cb.onWebSurfaceReady)
                },
                update = { container ->
                    container.visibility = if (state.isEditMode || state.errorDetails != null) {
                        android.view.View.GONE
                    } else {
                        android.view.View.VISIBLE
                    }
                },
                modifier = Modifier
                    .fillMaxSize()
                    .alpha(if (state.isEditMode || state.errorDetails != null) 0f else 1f),
            )

            AnimatedContent(
                targetState = when {
                    state.isEditMode -> "write"
                    state.errorDetails != null -> "error"
                    else -> "preview"
                },
                transitionSpec = {
                    (fadeIn(motion.defaultEffectsSpec()) + scaleIn(motion.defaultSpatialSpec(), initialScale = 0.98f)) togetherWith
                        (fadeOut(motion.fastEffectsSpec()) + scaleOut(motion.fastSpatialSpec(), targetScale = 0.99f))
                },
                label = "markdown_mode_overlay",
            ) { mode ->
                when (mode) {
                    "write" -> {
                        val wordCount = remember(state.editorValue.text) {
                            var count = 0
                            var inWord = false
                            val text = state.editorValue.text
                            for (i in text.indices) {
                                val ws = text[i].isWhitespace()
                                if (!ws && !inWord) count++
                                inWord = !ws
                            }
                            count
                        }
                        val charCount = state.editorValue.text.length
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                                shape = RoundedCornerShape(18.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .verticalScroll(rememberScrollState())
                                        .padding(16.dp),
                                ) {
                                    if (state.editorValue.text.isEmpty()) {
                                        Text(
                                            text = stringResource(R.string.vf_md_editor_hint),
                                            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    BasicTextField(
                                        value = state.editorValue,
                                        onValueChange = cb.onEditorValueChange,
                                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                                            fontFamily = FontFamily.Monospace,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        ),
                                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 320.dp),
                                    )
                                }
                            }
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                ) {
                                    Text(
                                        text = stringResource(R.string.vf_md_stats, wordCount, charCount),
                                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = stringResource(R.string.vf_md_format_label),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                        }
                    }
                    "error" -> {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(24.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_close),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(44.dp),
                            )
                            Spacer(Modifier.height(12.dp))
                            Text(
                                text = stringResource(R.string.vf_md_error_title),
                                style = MaterialTheme.typography.titleMediumEmphasized,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = state.errorDetails.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(20.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(
                                    onClick = cb.onRetry,
                                    shapes = ButtonDefaults.shapes(),
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Icon(painterResource(R.drawable.ic_reset), null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(stringResource(R.string.vf_md_retry))
                                }
                                FilledTonalButton(
                                    onClick = cb.onSwitchToWrite,
                                    shapes = ButtonDefaults.shapes(),
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Icon(painterResource(R.drawable.ic_edit), null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(stringResource(R.string.vf_md_open_editor))
                                }
                            }
                        }
                    }
                    else -> {
                        Spacer(Modifier.size(0.dp))
                    }
                }
            }
        }
    }

    if (state.showTocSheet) {
        ModalBottomSheet(
            onDismissRequest = cb.onDismissToc,
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = 16.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.vf_md_toc_title),
                        style = MaterialTheme.typography.titleMediumEmphasized,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = cb.onDismissToc) {
                        Icon(painterResource(R.drawable.ic_close), contentDescription = stringResource(R.string.vf_common_close))
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                if (state.tocItems.isEmpty()) {
                    Text(
                        text = stringResource(R.string.vf_md_toc_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 28.dp),
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 420.dp),
                        contentPadding = PaddingValues(vertical = 8.dp),
                    ) {
                        itemsIndexed(state.tocItems) { _, item ->
                            val indentDp = ((item.level - 1) * 14).coerceIn(0, 56).dp
                            ListItem(
                                onClick = { cb.onSelectTocItem(item) },
                                leadingContent = {
                                    Surface(
                                        color = if (item.level <= 1) {
                                            MaterialTheme.colorScheme.primaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.surfaceContainerHighest
                                        },
                                        shape = RoundedCornerShape(8.dp),
                                    ) {
                                        Text(
                                            text = "H${item.level.coerceIn(1, 6)}",
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontFamily = FontFamily.Monospace,
                                            ),
                                            color = if (item.level <= 1) {
                                                MaterialTheme.colorScheme.onPrimaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                        )
                                    }
                                },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(
                                    text = item.title,
                                    style = if (item.level <= 1) {
                                        MaterialTheme.typography.bodyLargeEmphasized
                                    } else {
                                        MaterialTheme.typography.bodyMedium
                                    },
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(start = indentDp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
