package com.veilframe.app.ui

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView
import com.veilframe.app.databinding.*
import com.veilframe.app.navigation.MainNavigationController
import com.veilframe.app.navigation.ScreenState
import com.veilframe.app.ui.insets.WorkspaceInsets
import com.veilframe.app.ui.motion.ExpressiveMotion
import com.veilframe.app.ui.motion.MotionSpec
import com.veilframe.app.util.AppVersionProvider
import com.veilframe.app.workspace.WorkspaceHost
import java.io.File
import kotlin.math.abs
import androidx.core.view.isVisible

/**
 * Encapsulates shell-level ViewTree setup and external sharing intents for [com.veilframe.app.MainActivity]:
 * - Single-source WindowInsets distribution across shell & workspaces
 * - Floating dock scroll collapse behavior
 * - Expressive touch-bounce registration
 * - Cached changelog / update status labels
 * - FileProvider share sheet & browser URL launching
 */
object MainShellUiBinder {

    @SuppressLint("SetTextI18n")
    fun bindSettingsMetadataLabels(context: Context, binding: ActivityMainBinding) {
        val prefs = context.getSharedPreferences("veilframe_prefs", Context.MODE_PRIVATE)
        val cachedTag = prefs.getString("cached_changelog_tag", null)
        val cachedChangelog = prefs.getString("cached_changelog", null)
        if (!cachedTag.isNullOrEmpty() && !cachedChangelog.isNullOrEmpty()) {
            binding.layoutSettingsPanel.tvSettingsWhatsNewHeader.text = "WHAT'S NEW IN $cachedTag"
            binding.layoutSettingsPanel.tvSettingsWhatsNewContent.text = cachedChangelog
        } else {
            binding.layoutSettingsPanel.tvSettingsWhatsNewHeader.text =
                "WHAT'S NEW IN ${AppVersionProvider.getDisplayVersion(context)}"
        }
    }

    @SuppressLint("SetTextI18n")
    fun bindInstalledVersionStatus(context: Context, binding: ActivityMainBinding) {
        binding.layoutSettingsPanel.tvSettingsUpdateStatus.text =
            "Installed: ${AppVersionProvider.getDisplayVersion(context)} • Local Engine"
    }

    fun bindWindowInsets(
        binding: ActivityMainBinding,
        resources: Resources,
        workspaceHost: WorkspaceHost
    ) {
        val tabInsets = com.veilframe.app.ui.insets.RootTabInsetsBinder(binding)
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootCoordinator) { _, insets ->
            val safeBars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val statusBarTop = safeBars.top
            val navBarBottom = safeBars.bottom
            val navBarLeft = safeBars.left
            val imeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            val navBarRight = safeBars.right

            binding.appBarLayout.setPadding(navBarLeft, statusBarTop, navBarRight, 0)
            binding.containerSettings.setPadding(navBarLeft, statusBarTop, navBarRight, maxOf(navBarBottom, imeBottom))
            binding.cardCleanerActionDock.setPadding(
                navBarLeft,
                binding.cardCleanerActionDock.paddingTop,
                navBarRight,
                maxOf(navBarBottom, imeBottom),
            )
            // Material navigation views consume their own padding insets. Do not
            // overwrite their original padding or apply the same insets again.

            tabInsets.update(statusBarTop, navBarBottom, navBarLeft, navBarRight, imeBottom)
            WorkspaceInsets.apply(
                root = binding.scrollTool,
                statusBarTop = statusBarTop,
                navBarBottom = navBarBottom,
                imeBottom = imeBottom,
                navBarLeft = navBarLeft,
                navBarRight = navBarRight,
                contract = WorkspaceInsets.SCROLLED_APPBAR.copy(padLeft = true, padRight = true)
            )

            listOf(
                binding.layoutMediaCleanerCompose,
                binding.layoutImageStudio.root,
                binding.layoutVideoStudio.root,
                binding.layoutMarkdownViewer.root,
                binding.layoutImageQuality.root
            ).forEach { root ->
                WorkspaceInsets.apply(
                    root = root,
                    statusBarTop = statusBarTop,
                    navBarBottom = navBarBottom,
                    imeBottom = imeBottom,
                    navBarLeft = navBarLeft,
                    navBarRight = navBarRight,
                    contract = WorkspaceInsets.DEFAULT.copy(padLeft = true, padRight = true)
                )
            }

            workspaceHost.updateInsets(
                statusBarTop = statusBarTop,
                navBarBottom = navBarBottom,
                imeBottom = imeBottom,
                navBarLeft = navBarLeft,
                navBarRight = navBarRight
            )
            insets
        }
    }

    fun bindInteractiveBounceViews(binding: ActivityMainBinding) {
        val interactiveBounceViews = listOf(
            binding.btnSettings,
            binding.btnToolSettings,
            binding.cardHomeFileIntake,
            binding.btnHomeIntakePhoto,
            binding.btnHomeIntakeVideo,
            binding.btnHomeIntakeDoc,
            binding.btnHomeIntakeBrowse,
            binding.btnSuggestEngine1,
            binding.btnSuggestEngine2,
            binding.btnSuggestEngine3,
            binding.cardRecent1,
            binding.cardRecent2,
            binding.cardRecent3,
            binding.cardRecent4,
            binding.btnSeeAllTools,
            binding.cardPrivacyPulse,
            binding.btnPickFolder,
            binding.btnPickFile,
            binding.btnClearTarget,
            binding.btnChangeTarget,
            binding.btnToggleConsole,
            binding.btnExecute,
            binding.btnExportResult,
            binding.btnShareResult,
            binding.btnResultSave,
            binding.btnResultShare,
            binding.btnResultPreview
        )
        interactiveBounceViews.forEach { ExpressiveMotion.applyTouchBounce(it) }
    }

    fun setupToolScrollDockBehavior(
        binding: ActivityMainBinding,
        resources: Resources,
        navigationController: MainNavigationController
    ) {
        val thresholdPx = MotionSpec.DOCK_THRESHOLD_DP * resources.displayMetrics.density
        var lastScrollY = 0

        binding.scrollTool.setOnScrollChangeListener(
            NestedScrollView.OnScrollChangeListener { sv, _, scrollY, _, _ ->
                if (navigationController.currentScreen != ScreenState.TOOL) return@OnScrollChangeListener
                if (abs(scrollY - lastScrollY) < MotionSpec.SCROLL_DEADZONE_PX) return@OnScrollChangeListener
                lastScrollY = scrollY

                val child = sv.getChildAt(0) ?: return@OnScrollChangeListener
                val scrollBottom = scrollY + sv.height
                val distanceToBottom = child.height - scrollBottom
                val progress = (1.0f - (distanceToBottom / thresholdPx)).coerceIn(0.0f, 1.0f)
                if (binding.cardResultSummary.isVisible) {
                    ExpressiveMotion.updateDockProgress(
                        floatingDock = binding.cardCleanerActionDock,
                        dockedActions = binding.btnResultSave,
                        progress = progress
                    )
                } else {
                    binding.cardPrivacySummary.alpha = 1f
                    // Keep the native M3 DockedToolbarLayout anchored and opaque during config scroll.
                    binding.cardCleanerActionDock.alpha = 1f
                    binding.cardCleanerActionDock.scaleX = 1f
                    binding.cardCleanerActionDock.scaleY = 1f
                    binding.cardCleanerActionDock.translationY = 0f
                    if (!binding.cardCleanerActionDock.isVisible) {
                        binding.cardCleanerActionDock.visibility = View.VISIBLE
                    }
                }
            }
        )
    }

    fun shareStudioFile(
        context: Context,
        file: File?,
        mimeType: String,
        explicitContentUri: Uri? = null
    ) {
        try {
            val uri = explicitContentUri ?: FileProvider.getUriForFile(context, "${context.packageName}.provider", requireNotNull(file))
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mimeType
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newUri(context.contentResolver, "Share Media Artifact", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(
                Intent.createChooser(intent, "Share Media Artifact").apply {
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            )
        } catch (e: Exception) {
            Toast.makeText(context, "Could not share file: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    fun openWebUrl(context: Context, url: String) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
        } catch (_: Exception) {
            Toast.makeText(context, "Could not open browser", Toast.LENGTH_SHORT).show()
        }
    }
}
