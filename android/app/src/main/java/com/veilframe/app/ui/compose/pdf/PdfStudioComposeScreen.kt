@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package com.veilframe.app.ui.compose.pdf

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SearchBar
import androidx.compose.material3.SearchBarDefaults
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberSearchBarState
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.annotation.StringRes
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.veilframe.app.R
import com.veilframe.app.navigation.ToolOperation
import com.veilframe.app.navigation.ToolOperationRegistry
import com.veilframe.app.ui.compose.components.VfEmptyState

enum class PdfStudioSection(val id: String, val label: String, @StringRes val labelRes: Int, val opIds: Set<String>) {
    ORGANIZE(
        "organize",
        "Organize",
        R.string.vf_pdf_section_organize,
        setOf("merge", "split", "reorder", "rotate", "delete", "extract_pages"),
    ),
    CONVERT(
        "convert",
        "Convert & OCR",
        R.string.vf_pdf_section_convert,
        setOf(
            "compress",
            "pdf_to_image",
            "image_to_pdf",
            "extract_text",
            "to_excel",
            "to_word",
            "image_searchable_pdf",
            "html_to_pdf",
            "doc_to_pdf",
        ),
    ),
    SECURITY(
        "security",
        "Security & Verify",
        R.string.vf_pdf_section_security,
        setOf("signature_validator", "lock", "unlock", "watermark", "sign", "flatten", "metadata"),
    ),
    PRINT(
        "print",
        "Print & Forms",
        R.string.vf_pdf_section_print,
        setOf("imposition", "fill_forms"),
    ),
}

/**
 * Pure M3 Expressive (`1.5.0-beta02`) PDF Studio Hub consuming [ToolOperationRegistry.pdfOperations]
 * as its single source of truth — zero duplicate catalogue definitions or card overload.
 */
@Composable
fun PdfStudioComposeScreen(
    onBack: () -> Unit,
    onOpenOperation: (String) -> Unit,
) {
    val searchBarState = rememberSearchBarState()
    val textFieldState = rememberTextFieldState()
    var selectedSection by remember { mutableStateOf<PdfStudioSection?>(null) }
    val query = textFieldState.text.toString().trim()

    val matchingOps = remember(query, selectedSection) {
        val base = if (query.isBlank()) {
            ToolOperationRegistry.pdfOperations
        } else {
            ToolOperationRegistry.search(query = query, categoryFilter = null, includeNested = true)
                .filter { it.pdfOperationId != null }
        }
        if (selectedSection == null) {
            base
        } else {
            base.filter { it.pdfOperationId in selectedSection!!.opIds }
        }
    }

    val sections = remember(matchingOps, selectedSection) {
        val byId = matchingOps.associateBy { it.pdfOperationId }
        PdfStudioSection.entries
            .filter { selectedSection == null || it == selectedSection }
            .mapNotNull { section ->
                val ops = section.opIds.mapNotNull { byId[it] }
                if (ops.isEmpty()) null else section to ops
            }
    }

    Scaffold(
        // WorkspaceHost already pads the ComposeView for system bars and the IME.
        modifier = Modifier.consumeWindowInsets(WindowInsets.safeDrawing),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0),
                title = {
                    Column {
                        Text(
                            text = stringResource(R.string.vf_pdf_hub_title),
                            style = MaterialTheme.typography.titleLargeEmphasized,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = pluralStringResource(
                                R.plurals.vf_pdf_offline_tools_count,
                                ToolOperationRegistry.pdfOperations.size,
                                ToolOperationRegistry.pdfOperations.size,
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = stringResource(R.string.vf_pdf_back))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
    ) { padding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentAlignment = Alignment.TopCenter,
        ) {
            val isWide = maxWidth >= 840.dp
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = if (isWide) 1040.dp else 720.dp),
            ) {
                SearchBar(
                    state = searchBarState,
                    inputField = {
                        SearchBarDefaults.InputField(
                            textFieldState = textFieldState,
                            searchBarState = searchBarState,
                            onSearch = {},
                            placeholder = {
                                Text(
                                    text = stringResource(R.string.vf_pdf_search_placeholder),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            leadingIcon = {
                                Icon(painterResource(R.drawable.ic_search), contentDescription = null)
                            },
                            trailingIcon = if (query.isNotEmpty()) {
                                {
                                    IconButton(onClick = { textFieldState.clearText() }) {
                                        Icon(painterResource(R.drawable.ic_close), contentDescription = stringResource(R.string.vf_pdf_clear_search))
                                    }
                                }
                            } else null,
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                )

                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item(key = "pdf_all") {
                        FilterChip(
                            selected = selectedSection == null,
                            onClick = { selectedSection = null },
                            label = { Text(stringResource(R.string.vf_pdf_filter_all), maxLines = 1) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                    items(PdfStudioSection.entries) { section ->
                        FilterChip(
                            selected = selectedSection == section,
                            onClick = {
                                selectedSection = if (selectedSection == section) null else section
                            },
                            label = { Text(stringResource(section.labelRes), maxLines = 1) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                }

                val motion = MaterialTheme.motionScheme
                AnimatedContent(
                    targetState = sections.isEmpty() to selectedSection,
                    transitionSpec = {
                        fadeIn(motion.defaultEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec())
                    },
                    modifier = Modifier.weight(1f),
                    label = "pdf_hub_sections_transition",
                ) { (isEmpty, _) ->
                if (isEmpty) {
                    VfEmptyState(
                        title = stringResource(R.string.vf_pdf_no_matches_title),
                        body = stringResource(R.string.vf_pdf_no_matches_body),
                        iconRes = R.drawable.ic_pdf_file,
                        actionLabel = stringResource(R.string.vf_pdf_clear_filters),
                        onAction = {
                            textFieldState.clearText()
                            selectedSection = null
                        },
                    )
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        if (isWide) {
                            val pairs = sections.chunked(2)
                            items(pairs.size) { rowIdx ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .animateItem(placementSpec = motion.defaultSpatialSpec()),
                                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                                    verticalAlignment = Alignment.Top,
                                ) {
                                    pairs[rowIdx].forEach { (section, ops) ->
                                        PdfSectionGroup(
                                            title = stringResource(section.labelRes),
                                            ops = ops,
                                            onOpenOperation = onOpenOperation,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                    if (pairs[rowIdx].size == 1) {
                                        Spacer(Modifier.weight(1f))
                                    }
                                }
                            }
                        } else {
                            items(sections, key = { it.first.id }) { (section, ops) ->
                                PdfSectionGroup(
                                    title = stringResource(section.labelRes),
                                    ops = ops,
                                    onOpenOperation = onOpenOperation,
                                    modifier = Modifier.animateItem(placementSpec = motion.defaultSpatialSpec()),
                                )
                            }
                        }
                        item(key = "pdf_studio_bottom") { Spacer(Modifier.height(16.dp)) }
                    }
                }
                }
            }
        }
    }
}

@Composable
private fun PdfSectionGroup(
    title: String,
    ops: List<ToolOperation>,
    onOpenOperation: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmallEmphasized,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
            ops.forEachIndexed { index, op ->
                val isFeaturedVerify = op.pdfOperationId == "signature_validator"
                SegmentedListItem(
                    onClick = { op.pdfOperationId?.let(onOpenOperation) },
                    shapes = ListItemDefaults.segmentedShapes(index = index, count = ops.size),
                    colors = ListItemDefaults.colors(
                        containerColor = if (isFeaturedVerify) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerLow
                        },
                    ),
                    leadingContent = {
                        Surface(
                            color = if (isFeaturedVerify) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.primaryContainer
                            },
                            contentColor = if (isFeaturedVerify) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            },
                            shape = if (isFeaturedVerify) {
                                MaterialShapes.Cookie9Sided.toShape()
                            } else {
                                MaterialTheme.shapes.medium
                            },
                            modifier = Modifier.size(40.dp),
                        ) {
                            Icon(
                                painter = painterResource(op.iconRes),
                                contentDescription = null,
                                tint = if (isFeaturedVerify) {
                                    MaterialTheme.colorScheme.onPrimary
                                } else {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                },
                                modifier = Modifier.padding(9.dp),
                            )
                        }
                    },
                    supportingContent = {
                        Text(
                            text = if (op.descriptionRes != 0) stringResource(op.descriptionRes) else op.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    trailingContent = {
                        Icon(
                            painter = painterResource(R.drawable.ic_arrow_forward),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                ) {
                    Text(
                        text = if (op.titleRes != 0) stringResource(op.titleRes) else op.title,
                        style = MaterialTheme.typography.bodyLargeEmphasized,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}
