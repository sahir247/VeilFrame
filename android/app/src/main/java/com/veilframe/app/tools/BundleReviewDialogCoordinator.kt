@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.veilframe.app.tools

import android.app.Dialog
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.veilframe.app.ui.compose.components.showVfExpressiveDialogWindow
import java.io.File
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Coordinates the interactive AI-bundle review gate before exporting or sharing,
 * ensuring the user inspects an immutable frozen snapshot of the local artifact.
 */
class BundleReviewDialogCoordinator(
    private val activity: AppCompatActivity,
    private val toolSessionManager: ToolSessionManager,
    private val scope: CoroutineScope,
    private val getLastGeneratedFile: () -> File?,
    private val onExportReviewed: (File, Boolean) -> Boolean,
    private val onShareReviewed: (File) -> Unit,
) {
    private var activeBundleReview: Dialog? = null

    fun dismiss() {
        activeBundleReview?.dismiss()
        activeBundleReview = null
    }

    fun launchExportCurrentArtifact() {
        val state = toolSessionManager.currentState
        if (state.isOutputStale(toolSessionManager.currentToolMode)) {
            Toast.makeText(activity, "Settings changed. Apply them before saving.", Toast.LENGTH_LONG).show()
            return
        }
        val file = getLastGeneratedFile()
        if (file != null && file.exists()) {
            reviewBundleBeforeTransfer(file, "Save") { reviewed, owned ->
                onExportReviewed(reviewed, owned)
            }
        } else {
            Toast.makeText(activity, "No output artifact to export", Toast.LENGTH_SHORT).show()
        }
    }

    fun launchShareCurrentArtifact() {
        val state = toolSessionManager.currentState
        if (state.isOutputStale(toolSessionManager.currentToolMode)) {
            Toast.makeText(activity, "Settings changed. Apply them before sharing.", Toast.LENGTH_LONG).show()
            return
        }
        val file = getLastGeneratedFile()
        if (file == null || !file.isFile) {
            Toast.makeText(activity, "No output artifact to share", Toast.LENGTH_SHORT).show()
            return
        }
        reviewBundleBeforeTransfer(file, "Share") { reviewed, _ ->
            onShareReviewed(reviewed)
            true
        }
    }

    private fun reviewBundleBeforeTransfer(file: File, action: String, proceed: (File, Boolean) -> Boolean) {
        dismiss()
        if (toolSessionManager.currentToolMode != ToolMode.AI_BUNDLE) {
            proceed(file, false)
            return
        }

        val reviewDirectory = File(activity.cacheDir, "bundle_review_${UUID.randomUUID()}")
        val reviewedFile = File(reviewDirectory, file.name)
        var snapshot: BundleReviewReader.Snapshot? = null
        var handedOff = false
        val originalLength = file.length()
        val originalModified = file.lastModified()

        fun stillCurrent(): Boolean =
            !activity.isFinishing && !activity.isDestroyed &&
                toolSessionManager.currentToolMode == ToolMode.AI_BUNDLE &&
                toolSessionManager.currentState.lastGeneratedFile == file && file.isFile &&
                file.length() == originalLength && file.lastModified() == originalModified

        val offsets = mutableListOf(0L)
        var position = 0
        var following: Long? = null
        var pageJob: Job? = null
        val reviewGate = BundleReviewGate()

        var statusText by mutableStateOf("Loading bundle page 1…")
        var pageText by mutableStateOf("")
        var isLoading by mutableStateOf(true)
        var verifyingTransfer by mutableStateOf(false)
        var allowUnreadChecked by mutableStateOf(false)
        var canGoPrevious by mutableStateOf(false)
        var canGoNext by mutableStateOf(false)
        var allowUnreadEnabled by mutableStateOf(false)
        var primaryLabel by mutableStateOf("$action with unread pages")
        var primaryEnabled by mutableStateOf(false)
        var scrollResetTick by mutableIntStateOf(0)

        fun refreshTransferGate() {
            allowUnreadEnabled = !verifyingTransfer && reviewGate.pageReady && !reviewGate.reachedEnd
            primaryLabel = if (reviewGate.reachedEnd) "$action after review" else "$action with unread pages"
            primaryEnabled = !verifyingTransfer && reviewGate.canTransfer(allowUnreadChecked)
        }

        var dialogRef: Dialog? = null
        fun loadPage() {
            pageJob?.cancel()
            val index = position
            val offset = offsets[index]
            canGoPrevious = false
            canGoNext = false
            isLoading = true
            reviewGate.loading()
            refreshTransferGate()
            statusText = "Loading bundle page ${index + 1}…"
            pageJob = scope.launch {
                val page = try {
                    withContext(Dispatchers.IO) {
                        val cc = coroutineContext
                        val admitted = snapshot ?: BundleReviewReader.freeze(file, reviewedFile) { cc.ensureActive() }
                        val read = BundleReviewReader.read(reviewedFile, offset)
                        admitted to read
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                if (dialogRef?.isShowing != true || position != index) return@launch
                isLoading = false
                if (page == null || !stillCurrent()) {
                    statusText = "Bundle changed or could not be read. Transfer blocked."
                    pageText = ""
                    return@launch
                }
                snapshot = page.first
                following = page.second.nextOffset
                pageText = page.second.text
                scrollResetTick++
                reviewGate.loaded(following == null)
                statusText = "Page ${index + 1}" + if (following == null) " — end of bundle" else " — more content follows"
                canGoPrevious = index > 0
                canGoNext = following != null
                refreshTransferGate()
            }
        }

        val dialog = showVfExpressiveDialogWindow(
            activity = activity,
            horizontalPadding = 16.dp,
        ) { dlg ->
            dialogRef = dlg
            BundleReviewContent(
                statusText = statusText,
                pageText = pageText,
                isBusy = isLoading || verifyingTransfer,
                scrollResetTick = scrollResetTick,
                canGoPrevious = canGoPrevious,
                canGoNext = canGoNext,
                allowUnreadEnabled = allowUnreadEnabled,
                allowUnreadChecked = allowUnreadChecked,
                primaryLabel = primaryLabel,
                primaryEnabled = primaryEnabled,
                onPrevious = {
                    if (position > 0) {
                        position--
                        loadPage()
                    }
                },
                onNext = {
                    following?.let { offset ->
                        if (position + 1 == offsets.size) offsets.add(offset)
                        position++
                        loadPage()
                    }
                },
                onToggleAllowUnread = { checked ->
                    allowUnreadChecked = checked
                    refreshTransferGate()
                },
                onCancel = { dlg.dismiss() },
                onConfirm = {
                    val admitted = snapshot
                    if (verifyingTransfer) return@BundleReviewContent
                    if (!reviewGate.canTransfer(allowUnreadChecked) || admitted == null || !stillCurrent()) {
                        Toast.makeText(activity, "Bundle changed; review it again", Toast.LENGTH_LONG).show()
                        dlg.dismiss()
                        return@BundleReviewContent
                    }
                    verifyingTransfer = true
                    canGoPrevious = false
                    canGoNext = false
                    refreshTransferGate()
                    statusText = "Verifying reviewed bundle…"
                    pageJob = scope.launch {
                        val valid = try {
                            withContext(Dispatchers.IO) {
                                val cc = coroutineContext
                                BundleReviewReader.verify(reviewedFile, admitted) { cc.ensureActive() }
                            }
                            true
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            false
                        }
                        if (dlg.isShowing) {
                            if (valid && stillCurrent()) handedOff = proceed(reviewedFile, true)
                            else Toast.makeText(activity, "Bundle changed; review it again", Toast.LENGTH_LONG).show()
                            dlg.dismiss()
                        }
                    }
                },
            )
        } ?: return

        dialogRef = dialog
        dialog.setOnDismissListener {
            if (activeBundleReview === dialog) activeBundleReview = null
            val job = pageJob
            job?.cancel()
            if (!handedOff) {
                if (job != null) job.invokeOnCompletion { reviewDirectory.deleteRecursively() }
                else reviewDirectory.deleteRecursively()
            }
        }
        activeBundleReview = dialog
        loadPage()
    }
}

@Composable
private fun BundleReviewContent(
    statusText: String,
    pageText: String,
    isBusy: Boolean,
    scrollResetTick: Int,
    canGoPrevious: Boolean,
    canGoNext: Boolean,
    allowUnreadEnabled: Boolean,
    allowUnreadChecked: Boolean,
    primaryLabel: String,
    primaryEnabled: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onToggleAllowUnread: (Boolean) -> Unit,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val pageScroll = rememberScrollState()
    LaunchedEffect(scrollResetTick) {
        pageScroll.scrollTo(0)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 640.dp)
            .padding(horizontal = 20.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = "Review AI bundle",
            style = MaterialTheme.typography.headlineSmallEmphasized,
            color = colors.onSurface,
        )
        Surface(
            color = colors.tertiaryContainer,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = "Masking is heuristic and may be disabled. Credentials, personal data, and confidential code can remain. Review the exact local artifact before transferring.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onTertiaryContainer,
                modifier = Modifier.padding(12.dp),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilledTonalButton(
                onClick = onPrevious,
                enabled = canGoPrevious,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Previous")
            }
            Text(
                text = statusText,
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = colors.onSurfaceVariant,
                modifier = Modifier
                    .weight(1f)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
            FilledTonalButton(
                onClick = onNext,
                enabled = canGoNext,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Next")
            }
        }
        Surface(
            color = colors.surfaceContainerLow,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 160.dp, max = 260.dp),
        ) {
            if (isBusy) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LoadingIndicator(modifier = Modifier.size(28.dp))
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
            } else {
                SelectionContainer {
                    Text(
                        text = pageText,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = colors.onSurface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(pageScroll)
                            .padding(12.dp),
                    )
                }
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(enabled = allowUnreadEnabled) {
                    onToggleAllowUnread(!allowUnreadChecked)
                }
                .padding(vertical = 2.dp),
        ) {
            Checkbox(
                checked = allowUnreadChecked,
                onCheckedChange = null,
                enabled = allowUnreadEnabled,
            )
            Text(
                text = "Transfer without opening every page. Unread content may contain sensitive data.",
                style = MaterialTheme.typography.bodySmall,
                color = if (allowUnreadEnabled) colors.onSurface else colors.onSurfaceVariant,
            )
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                onClick = onCancel,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Cancel")
            }
            Button(
                onClick = onConfirm,
                enabled = primaryEnabled,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(primaryLabel, maxLines = 1)
            }
        }
    }
}
