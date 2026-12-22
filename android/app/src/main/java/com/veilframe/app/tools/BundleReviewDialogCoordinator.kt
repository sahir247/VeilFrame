package com.veilframe.app.tools

import android.annotation.SuppressLint
import android.content.DialogInterface
import android.graphics.Typeface
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.coroutines.coroutineContext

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
    private val onShareReviewed: (File) -> Unit
) {
    private var activeBundleReview: AlertDialog? = null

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

    @SuppressLint("SetTextI18n")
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
        var verifyingTransfer = false
        val originalLength = file.length()
        val originalModified = file.lastModified()

        fun stillCurrent(): Boolean =
            !activity.isFinishing && !activity.isDestroyed &&
                toolSessionManager.currentToolMode == ToolMode.AI_BUNDLE &&
                toolSessionManager.currentState.lastGeneratedFile == file && file.isFile &&
                file.length() == originalLength && file.lastModified() == originalModified

        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 8, 24, 8)
        }
        val warning = TextView(activity).apply {
            text = "Masking is heuristic and may be disabled. Credentials, personal data and confidential code can remain. Review the exact local artifact before transferring."
        }
        val status = TextView(activity)
        val allowUnread = CheckBox(activity).apply {
            text = "Transfer without opening every page. Unread content may contain sensitive data."
            isEnabled = false
        }
        val nav = LinearLayout(activity)
        val previous = Button(activity).apply { text = "Previous"; isEnabled = false }
        val next = Button(activity).apply { text = "Next"; isEnabled = false }
        nav.addView(previous)
        nav.addView(next)
        val pageText = TextView(activity).apply {
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
        }
        val scroll = ScrollView(activity).apply {
            addView(pageText)
        }
        content.addView(warning)
        content.addView(nav)
        content.addView(status)
        content.addView(
            scroll,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (240 * activity.resources.displayMetrics.density).toInt()
            )
        )
        content.addView(allowUnread)

        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle("Review AI bundle")
            .setView(content)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("$action after review", null)
            .create()

        val offsets = mutableListOf(0L)
        var position = 0
        var following: Long? = null
        var pageJob: Job? = null
        val reviewGate = BundleReviewGate()

        fun refreshTransferGate() {
            if (!dialog.isShowing) return
            allowUnread.isEnabled = !verifyingTransfer && reviewGate.pageReady && !reviewGate.reachedEnd
            val button = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
            button.text = if (reviewGate.reachedEnd) "$action after review" else "$action with unread pages"
            button.isEnabled = !verifyingTransfer && reviewGate.canTransfer(allowUnread.isChecked)
        }
        allowUnread.setOnCheckedChangeListener { _, _ -> refreshTransferGate() }

        fun loadPage() {
            pageJob?.cancel()
            val index = position
            val offset = offsets[index]
            previous.isEnabled = false
            next.isEnabled = false
            reviewGate.loading()
            refreshTransferGate()
            status.text = "Loading bundle page ${index + 1}…"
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
                if (!dialog.isShowing || position != index) return@launch
                if (page == null || !stillCurrent()) {
                    status.text = "Bundle changed or could not be read. Transfer blocked."
                    pageText.text = ""
                    return@launch
                }
                snapshot = page.first
                following = page.second.nextOffset
                pageText.text = page.second.text
                reviewGate.loaded(following == null)
                status.text = "Page ${index + 1}" + if (following == null) " — end of bundle" else " — more content follows"
                scroll.scrollTo(0, 0)
                previous.isEnabled = index > 0
                next.isEnabled = following != null
                refreshTransferGate()
            }
        }

        previous.setOnClickListener {
            if (position > 0) {
                position--
                loadPage()
            }
        }
        next.setOnClickListener {
            following?.let { offset ->
                if (position + 1 == offsets.size) offsets.add(offset)
                position++
                loadPage()
            }
        }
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
        dialog.show()
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            val admitted = snapshot
            if (verifyingTransfer) return@setOnClickListener
            if (!reviewGate.canTransfer(allowUnread.isChecked) || admitted == null || !stillCurrent()) {
                Toast.makeText(activity, "Bundle changed; review it again", Toast.LENGTH_LONG).show()
                dialog.dismiss()
                return@setOnClickListener
            }
            verifyingTransfer = true
            previous.isEnabled = false
            next.isEnabled = false
            allowUnread.isEnabled = false
            refreshTransferGate()
            status.text = "Verifying reviewed bundle…"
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
                if (!dialog.isShowing) return@launch
                if (valid && stillCurrent()) handedOff = proceed(reviewedFile, true)
                else Toast.makeText(activity, "Bundle changed; review it again", Toast.LENGTH_LONG).show()
                dialog.dismiss()
            }
        }
        loadPage()
    }
}
