package com.veilframe.app.ui.settings

import android.app.Activity
import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.view.isVisible
import com.veilframe.app.R
import com.veilframe.app.settings.AppIconManager
import com.veilframe.app.settings.ThemeSettingsManager
import com.veilframe.app.storage.StorageGovernor
import com.veilframe.app.ui.compose.settings.SettingsScreen
import com.veilframe.app.ui.compose.settings.SettingsUiState
import com.veilframe.app.ui.compose.theme.VeilFrameExpressiveTheme
import com.veilframe.app.ui.dialogs.VfFeedback
import com.veilframe.app.ui.motion.NavigationMotionController
import com.veilframe.app.util.AppVersionProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Coordinates the Compose Material 3 Expressive Settings slide-over overlay while preserving
 * the existing `containerSettings` / `scrimSettings` predictive-back sheet contract.
 */
class SettingsOverlayCoordinator(
    private val activity: Activity,
    private val composeSettingsView: ComposeView,
    private val settingsContainer: View,
    private val scrimSettings: View,
    private val rootCoordinator: View,
    private val scope: CoroutineScope,
    private val onRecreateNeeded: (restoreScrollY: Int) -> Unit,
    private val onOpenDiagnostics: () -> Unit = {},
    private val onOpenOcrModels: () -> Unit = {},
    private val onCheckUpdates: () -> Unit = {},
    private val onRepairApp: () -> Unit = {},
    private val onOpenUrl: (url: String) -> Unit = {},
    private val onShowAbout: () -> Unit = {}
) {
    private var uiState by mutableStateOf(SettingsUiState())
    private var tapUpdateStatusAction by mutableStateOf<(() -> Unit)?>(null)
    private var compositionInitialized = false
    var currentScrollY: Int = 0
        private set

    fun setUpdateChecking(checking: Boolean) {
        uiState = uiState.copy(updateChecking = checking)
    }

    fun setUpdateStatus(text: String, onTap: (() -> Unit)? = null) {
        tapUpdateStatusAction = onTap
        uiState = uiState.copy(updateStatus = text)
    }

    fun setWhatsNew(header: String, body: String) {
        uiState = uiState.copy(whatsNewHeader = header, whatsNewBody = body)
    }

    private fun ensureComposition() {
        if (compositionInitialized) return
        compositionInitialized = true
        composeSettingsView.apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                VeilFrameExpressiveTheme(context = activity) {
                    SettingsScreen(
                        state = uiState,
                        onClose = { close() },
                        onSelectTheme = { mode ->
                            if (mode != ThemeSettingsManager.getThemeMode(activity)) {
                                ThemeSettingsManager.setThemeMode(activity, mode, applyImmediately = false)
                                uiState = uiState.copy(themeMode = mode)
                                onRecreateNeeded(currentScrollY)
                            }
                        },
                        onToggleDynamicColor = { enabled ->
                            if (enabled != ThemeSettingsManager.isDynamicColorEnabled(activity)) {
                                ThemeSettingsManager.setDynamicColorEnabled(activity, enabled)
                                uiState = uiState.copy(dynamicColor = enabled)
                                onRecreateNeeded(currentScrollY)
                            }
                        },
                        onSelectPalette = { palette ->
                            val curr = ThemeSettingsManager.getAccentPalette(activity)
                            val wasDynamic = ThemeSettingsManager.isDynamicColorEnabled(activity)
                            if (palette != curr || wasDynamic) {
                                if (wasDynamic) ThemeSettingsManager.setDynamicColorEnabled(activity, false)
                                ThemeSettingsManager.setAccentPalette(activity, palette)
                                uiState = uiState.copy(dynamicColor = false, accentPalette = palette)
                                onRecreateNeeded(currentScrollY)
                            }
                        },
                        onSelectTypography = { style ->
                            if (style != ThemeSettingsManager.getTypographyStyle(activity)) {
                                ThemeSettingsManager.setTypographyStyle(activity, style)
                                ThemeSettingsManager.applyTypography(activity)
                                com.veilframe.app.ui.compose.theme.VeilFrameTypographyBus.notifyChanged(style)
                                uiState = uiState.copy(typographyStyle = style)
                            }
                        },
                        onSelectAppIcon = { iconStyle ->
                            if (iconStyle != uiState.appIcon) {
                                val changed = AppIconManager.applyIcon(activity, iconStyle)
                                uiState = uiState.copy(appIcon = iconStyle)
                                if (changed) {
                                    val label = activity.getString(iconStyle.labelRes)
                                    VfFeedback.show(
                                        settingsContainer,
                                        activity.getString(R.string.vf_settings_app_icon_updated, label),
                                    )
                                }
                            }
                        },
                        onSelectStorageLimit = { limitGb ->
                            StorageGovernor.setMaxStorageGb(activity, limitGb)
                            uiState = uiState.copy(storageLimitGb = limitGb)
                            val label = if (limitGb == StorageGovernor.LIMIT_UNLIMITED) "Unlimited" else "$limitGb GB"
                            VfFeedback.show(settingsContainer, "Cache limit: $label")
                            scope.launch(Dispatchers.IO) {
                                StorageGovernor.enforceStorageLimit(activity)
                            }
                        },
                        onClearCache = { clearCache() },
                        onOpenDiagnostics = onOpenDiagnostics,
                        onOpenOcrModels = onOpenOcrModels,
                        onCheckUpdates = onCheckUpdates,
                        onRepairApp = onRepairApp,
                        onTapUpdateStatus = tapUpdateStatusAction,
                        onOpenUrl = onOpenUrl,
                        onShowAbout = onShowAbout,
                        onScrollPositionChanged = { currentScrollY = it },
                    )
                }
            }
        }
    }

    private fun refreshCacheSize() {
        scope.launch(Dispatchers.IO) {
            val cacheBytes = StorageGovernor.getAppCacheSizeBytes(activity)
            val formatted = StorageGovernor.formatBytes(cacheBytes)
            withContext(Dispatchers.Main) {
                if (!activity.isFinishing && !activity.isDestroyed) {
                    uiState = uiState.copy(cacheBytes = cacheBytes, cacheSizeLabel = formatted)
                }
            }
        }
    }

    private fun clearCache() {
        uiState = uiState.copy(clearingCache = true)
        scope.launch(Dispatchers.IO) {
            val freed = StorageGovernor.clearCache(activity)
            val remaining = StorageGovernor.getAppCacheSizeBytes(activity)
            val freedLabel = StorageGovernor.formatBytes(freed)
            val remainingLabel = StorageGovernor.formatBytes(remaining)
            withContext(Dispatchers.Main) {
                if (!activity.isFinishing && !activity.isDestroyed) {
                    uiState = uiState.copy(
                        clearingCache = false,
                        cacheBytes = remaining,
                        cacheSizeLabel = remainingLabel,
                    )
                    VfFeedback.show(settingsContainer, "Freed $freedLabel")
                }
            }
        }
    }

    fun open(animate: Boolean = true, restoreScrollY: Int? = null) {
        if (activity.isFinishing || activity.isDestroyed) return
        ThemeSettingsManager.consumePendingRecreate()
        ensureComposition()

        val prefs = activity.getSharedPreferences("veilframe_prefs", Activity.MODE_PRIVATE)
        val cachedTag = prefs.getString("cached_changelog_tag", null)
        val cachedChangelog = prefs.getString("cached_changelog", null)
        val version = AppVersionProvider.getDisplayVersion(activity)
        val whatsNewHeader = if (!cachedTag.isNullOrEmpty() && !cachedChangelog.isNullOrEmpty()) {
            "What's new in $cachedTag"
        } else {
            "What's new in $version"
        }
        val whatsNewBody = cachedChangelog?.takeIf { it.isNotBlank() }
            ?: uiState.whatsNewBody.ifBlank { "Offline privacy, media, QR, and document tools." }

        val activeTypo = ThemeSettingsManager.getTypographyStyle(activity)
        com.veilframe.app.ui.compose.theme.VeilFrameTypographyBus.notifyChanged(activeTypo)
        uiState = uiState.copy(
            themeMode = ThemeSettingsManager.getThemeMode(activity),
            dynamicColor = ThemeSettingsManager.isDynamicColorEnabled(activity),
            accentPalette = ThemeSettingsManager.getAccentPalette(activity),
            typographyStyle = activeTypo,
            appIcon = AppIconManager.getCurrentIcon(activity),
            storageLimitGb = StorageGovernor.getMaxStorageGb(activity),
            versionLabel = "VeilFrame $version",
            whatsNewHeader = whatsNewHeader,
            whatsNewBody = whatsNewBody,
            scrollRestoreY = restoreScrollY ?: 0,
        )
        if (restoreScrollY != null) currentScrollY = restoreScrollY
        refreshCacheSize()

        scrimSettings.setOnClickListener { close() }
        NavigationMotionController.attachSwipeToDismiss(
            settingsContainer = settingsContainer,
            scrimView = scrimSettings
        ) {
            close()
        }

        if (animate) {
            NavigationMotionController.openSettings(
                settingsContainer = settingsContainer,
                scrimView = scrimSettings
            )
        } else {
            settingsContainer.isVisible = true
            settingsContainer.translationX = 0f
            settingsContainer.alpha = 1f
            scrimSettings.isVisible = true
            scrimSettings.alpha = 1f
        }
    }

    fun close(animate: Boolean = true) {
        if (!settingsContainer.isVisible) {
            settingsContainer.translationX = 0f
            scrimSettings.isVisible = false
            scrimSettings.alpha = 1f
            scrimSettings.clipBounds = null
            (activity as? com.veilframe.app.MainActivity)?.navigationController?.updateBackCallbackState()
            if (ThemeSettingsManager.consumePendingRecreate()) {
                activity.recreate()
            }
            return
        }
        val alreadySlidOut = kotlin.math.abs(settingsContainer.translationX) >=
            (settingsContainer.width.takeIf { it > 0 }?.toFloat()?.times(0.9f) ?: Float.MAX_VALUE)
        if (animate && !alreadySlidOut) {
            NavigationMotionController.closeSettings(
                settingsContainer = settingsContainer,
                scrimView = scrimSettings
            ) {
                (activity as? com.veilframe.app.MainActivity)?.navigationController?.updateBackCallbackState()
                if (ThemeSettingsManager.consumePendingRecreate()) {
                    activity.recreate()
                }
            }
        } else {
            settingsContainer.isVisible = false
            settingsContainer.translationX = 0f
            scrimSettings.isVisible = false
            scrimSettings.alpha = 1f
            scrimSettings.clipBounds = null
            (activity as? com.veilframe.app.MainActivity)?.navigationController?.updateBackCallbackState()
            if (ThemeSettingsManager.consumePendingRecreate()) {
                activity.recreate()
            }
        }
    }
}
