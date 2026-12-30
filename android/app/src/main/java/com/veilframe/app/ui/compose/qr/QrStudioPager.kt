@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package com.veilframe.app.ui.compose.qr

import androidx.annotation.StringRes
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.abs
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.veilframe.app.R

internal enum class QrStudioTab(@StringRes val labelRes: Int) {
    CONTENT(R.string.vf_qr_tab_content),
    STYLE(R.string.vf_qr_tab_style),
    COLORS(R.string.vf_qr_tab_colors),
    GEOMETRY(R.string.vf_qr_tab_geometry),
    EXPORT(R.string.vf_qr_tab_export),
}

// Put this outside the control's own gesture handler. The child gets first choice
// on the Main pass. Claim only leftover horizontal drags, leaving taps and
// vertical scrolling alone even when the control is disabled or at its limit.
internal fun Modifier.keepQrHorizontalDrag(): Modifier = pointerInput(Unit) {
    // A cancellable drag detector stops observing once the slider consumes slop.
    // Keep observing through UP so the pager cannot pick up a later unconsumed MOVE.
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        var horizontal = false
        do {
            val event = awaitPointerEvent(PointerEventPass.Main)
            if (!horizontal) {
                val finger = event.changes.firstOrNull { it.id == down.id } ?: break
                val delta = finger.position - down.position
                if (abs(delta.y) > viewConfiguration.touchSlop && abs(delta.y) > abs(delta.x)) break
                horizontal = abs(delta.x) > viewConfiguration.touchSlop
            }
            if (horizontal) {
                event.changes.forEach { if (it.pressed && it.position != it.previousPosition) it.consume() }
            }
        } while (event.changes.any { it.pressed })
    }
}

// A scrolling chip strip or text field can also hand off unused distance or
// velocity via nested scroll when it hits an edge, independently of touch events.
private object QrPageNestedScroll : NestedScrollConnection {
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource) =
        Offset(available.x, 0f)

    override suspend fun onPostFling(consumed: Velocity, available: Velocity) =
        Velocity(available.x, 0f)
}

@Composable
internal fun QrStudioPager(
    pager: PagerState,
    selectTab: (QrStudioTab) -> Unit,
    tabScrolls: Map<QrStudioTab, ScrollState>,
    modifier: Modifier = Modifier,
    content: @Composable (QrStudioTab) -> Unit,
) {
    Column(modifier) {
        PrimaryScrollableTabRow(
            selectedTabIndex = pager.currentPage,
            containerColor = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.primary,
            edgePadding = 16.dp,
            divider = {},
        ) {
            QrStudioTab.entries.forEach { tab ->
                val selected = pager.currentPage == tab.ordinal
                Tab(
                    selected = selected,
                    onClick = { selectTab(tab) },
                    modifier = Modifier.testTag("qr_tab_${tab.name}"),
                    text = {
                        Text(
                            text = stringResource(tab.labelRes),
                            style = if (selected) MaterialTheme.typography.labelLargeEmphasized
                                else MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                        )
                    },
                )
            }
        }
        HorizontalPager(
            state = pager,
            modifier = Modifier.weight(1f).testTag("qr_studio_pager"),
            pageNestedScrollConnection = QrPageNestedScroll,
        ) { index ->
            val tab = QrStudioTab.entries[index]
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(tabScrolls.getValue(tab))
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                content(tab)
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}
