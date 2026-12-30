package com.veilframe.app.updates

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import com.veilframe.app.MainActivity
import com.veilframe.app.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Foreground Service for background APK update and repair downloads.
 * Features:
 * - Survives activity destruction / backgrounding
 * - Native system notification with linear progress bar and Cancel action
 * - Zero-bypass cryptographic SHA-256 integrity check and publisher certificate verification
 * - Dynamic completion notification with direct Install action
 */
class AppUpdateDownloadService : Service() {

    interface DownloadListener {
        fun onProgress(downloaded: Long, total: Long, percent: Int)
        fun onComplete(apkFile: File)
        fun onError(message: String)
        fun onCancelled()
    }

    companion object {
        private const val TAG = "VeilFrame.UpdateFgs"
        const val CHANNEL_ID = "veilframe_app_updates"
        const val NOTIFICATION_ID = 1201

        const val ACTION_START_DOWNLOAD = "com.veilframe.action.START_UPDATE_DOWNLOAD"
        const val ACTION_CANCEL_DOWNLOAD = "com.veilframe.action.CANCEL_UPDATE_DOWNLOAD"
        const val ACTION_INSTALL_UPDATE = "com.veilframe.action.INSTALL_UPDATE"
        const val ACTION_PROMOTE_TO_BACKGROUND = "com.veilframe.action.PROMOTE_UPDATE_TO_BACKGROUND"

        const val EXTRA_DOWNLOAD_URL = "extra_download_url"
        const val EXTRA_APK_NAME = "extra_apk_name"
        const val EXTRA_EXPECTED_SHA256 = "extra_expected_sha256"
        const val EXTRA_TOTAL_BYTES = "extra_total_bytes"
        const val EXTRA_IS_REPAIR = "extra_is_repair"
        const val EXTRA_APK_PATH = "extra_apk_path"
        const val EXTRA_RUN_IN_BACKGROUND = "extra_run_in_background"

        @Volatile
        var downloadListener: DownloadListener? = null

        @Volatile
        var isDownloading: Boolean = false
            private set

        @Volatile
        private var cancelPending: Boolean = false

        private val pendingForegroundStarts = AtomicInteger(0)

        private val cancelExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "vf-update-dl-cancel").apply { isDaemon = true }
        }

        internal fun shouldPromoteToBackground(
            downloading: Boolean,
            cancelling: Boolean,
        ): Boolean = downloading && !cancelling

        @Volatile
        var currentStagingFile: File? = null
            private set

        @Volatile
        var lastCompletedApk: File? = null
            private set

        fun startDownload(
            context: Context,
            downloadUrl: String,
            apkName: String,
            expectedSha256: String,
            totalBytes: Long,
            isRepair: Boolean = false,
            runInBackground: Boolean = false
        ) {
            cancelPending = false
            val intent = Intent(context, AppUpdateDownloadService::class.java).apply {
                action = ACTION_START_DOWNLOAD
                putExtra(EXTRA_DOWNLOAD_URL, downloadUrl)
                putExtra(EXTRA_APK_NAME, apkName)
                putExtra(EXTRA_EXPECTED_SHA256, expectedSha256)
                putExtra(EXTRA_TOTAL_BYTES, totalBytes)
                putExtra(EXTRA_IS_REPAIR, isRepair)
                putExtra(EXTRA_RUN_IN_BACKGROUND, runInBackground)
            }
            try {
                if (runInBackground) {
                    pendingForegroundStarts.incrementAndGet()
                    try {
                        androidx.core.content.ContextCompat.startForegroundService(context, intent)
                    } catch (e: Exception) {
                        pendingForegroundStarts.updateAndGet { (it - 1).coerceAtLeast(0) }
                        throw e
                    }
                } else {
                    context.startService(intent)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to start update download service: ${e.message}")
            }
        }

        fun promoteToBackground(context: Context) {
            if (!shouldPromoteToBackground(isDownloading, cancelPending)) return
            val intent = Intent(context, AppUpdateDownloadService::class.java).apply {
                action = ACTION_PROMOTE_TO_BACKGROUND
            }
            pendingForegroundStarts.incrementAndGet()
            try {
                androidx.core.content.ContextCompat.startForegroundService(context, intent)
            } catch (e: Exception) {
                pendingForegroundStarts.updateAndGet { (it - 1).coerceAtLeast(0) }
                Log.w(TAG, "Failed to promote update download service: ${e.message}")
            }
        }

        fun cancelDownload(context: Context) {
            cancelPending = true
            isDownloading = false
            val intent = Intent(context, AppUpdateDownloadService::class.java).apply {
                action = ACTION_CANCEL_DOWNLOAD
            }
            try {
                context.startService(intent)
            } catch (_: Exception) {
                if (pendingForegroundStarts.get() == 0) {
                    context.stopService(intent)
                }
            }
        }

        /**
         * Validates APK package archive and verified signer certificate identity.
         */
        fun verifyApkSignatureAndIdentity(context: Context, archiveFile: File): String? {
            val pm = context.packageManager
            val flags = PackageManager.GET_SIGNING_CERTIFICATES

            val archiveInfo = pm.getPackageArchiveInfo(archiveFile.absolutePath, flags)
                ?: return "The downloaded file could not be parsed as a valid Android package archive."

            if (archiveInfo.packageName != context.packageName) {
                return "Package identity mismatch: Expected '${context.packageName}', found '${archiveInfo.packageName}'."
            }

            val digest = MessageDigest.getInstance("SHA-256")
            val installedCerts = mutableSetOf<String>()
            try {
                val appInfo = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                val signingInfo = appInfo.signingInfo
                if (signingInfo != null) {
                    val sigs = if (signingInfo.hasMultipleSigners()) {
                        signingInfo.apkContentsSigners
                    } else {
                        signingInfo.signingCertificateHistory
                    }
                    sigs?.forEach { sig ->
                        installedCerts.add(digest.digest(sig.toByteArray()).joinToString("") { "%02x".format(it) })
                    }
                }
            } catch (e: Exception) {
                return "Failed to inspect installed app signing certificates: ${e.message}"
            }

            val archiveCerts = mutableSetOf<String>()
            try {
                val signingInfo = archiveInfo.signingInfo
                if (signingInfo != null) {
                    val sigs = if (signingInfo.hasMultipleSigners()) {
                        signingInfo.apkContentsSigners
                    } else {
                        signingInfo.signingCertificateHistory
                    }
                    sigs?.forEach { sig ->
                        archiveCerts.add(digest.digest(sig.toByteArray()).joinToString("") { "%02x".format(it) })
                    }
                }
            } catch (e: Exception) {
                return "Failed to inspect update archive signing certificates: ${e.message}"
            }

            if (archiveCerts.isEmpty()) {
                return "Security rejection: The downloaded update archive contains no valid signing certificates."
            }

            val matchesInstalled = archiveCerts.any { it in installedCerts }
            val matchesPinnedProduction = archiveCerts.contains(AppUpdateManager.PINNED_PRODUCTION_CERT_SHA256)

            if (!matchesInstalled && !matchesPinnedProduction) {
                return "Publisher certificate mismatch! The update is signed by an untrusted key."
            }

            return null
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var downloadJob: Job? = null
    private var latestStartId: Int = 0
    private var lastNotificationUpdateMs: Long = 0L

    @Volatile
    private var activeConnection: HttpURLConnection? = null

    @Volatile
    private var isBackgroundMode: Boolean = false

    @Volatile
    private var lastDownloaded: Long = 0L

    @Volatile
    private var lastTotalBytes: Long = 0L

    @Volatile
    private var lastPercent: Int = 0

    @Volatile
    private var currentIsRepair: Boolean = false

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        when (intent?.action) {
            ACTION_START_DOWNLOAD -> {
                val url = intent.getStringExtra(EXTRA_DOWNLOAD_URL) ?: ""
                val apkName = intent.getStringExtra(EXTRA_APK_NAME) ?: "VeilFrame-update.apk"
                val expectedSha256 = intent.getStringExtra(EXTRA_EXPECTED_SHA256) ?: ""
                val totalBytes = intent.getLongExtra(EXTRA_TOTAL_BYTES, 0L)
                val isRepair = intent.getBooleanExtra(EXTRA_IS_REPAIR, false)
                val runInBackground = intent.getBooleanExtra(EXTRA_RUN_IN_BACKGROUND, false)
                currentIsRepair = isRepair
                lastTotalBytes = totalBytes
                if (runInBackground) {
                    isBackgroundMode = true
                    startAsForeground(
                        if (isRepair) "Downloading repair package…" else "Downloading update…",
                        percent = 0,
                        isIndeterminate = (totalBytes <= 0L),
                        isRepair = isRepair
                    )
                }
                if (cancelPending) {
                    handleCancellation()
                } else {
                    executeDownload(url, apkName, expectedSha256, totalBytes, isRepair)
                }
            }
            ACTION_PROMOTE_TO_BACKGROUND -> {
                isBackgroundMode = true
                if (isDownloading && !cancelPending) {
                    val label = if (lastTotalBytes > 0) {
                        "${formatBytes(lastDownloaded)} / ${formatBytes(lastTotalBytes)} ($lastPercent%)"
                    } else if (lastDownloaded > 0) {
                        "${formatBytes(lastDownloaded)} downloaded"
                    } else {
                        if (currentIsRepair) "Downloading repair package…" else "Downloading update…"
                    }
                    startAsForeground(
                        label,
                        lastPercent,
                        isIndeterminate = (lastTotalBytes <= 0L),
                        isRepair = currentIsRepair
                    )
                } else {
                    // Always fulfill the queued startForegroundService() contract before stopping.
                    startAsForeground(
                        "Finalizing update…",
                        lastPercent.coerceIn(0, 100),
                        isIndeterminate = false,
                        isRepair = currentIsRepair
                    )
                    stopSelfSafely(removeNotification = true)
                }
            }
            ACTION_CANCEL_DOWNLOAD -> {
                handleCancellation()
            }
            else -> {
                if (!isDownloading) stopSelfSafely()
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "Update download foreground service timeout reached (startId=$startId, type=$fgsType); cancelling")
        handleCancellation()
        stopSelfSafely(removeNotification = true)
    }

    override fun onDestroy() {
        isDownloading = false
        val conn = activeConnection
        activeConnection = null
        val stale = currentStagingFile
        currentStagingFile = null
        downloadJob?.cancel()
        serviceScope.cancel()
        if (conn != null || stale != null) {
            cancelExecutor.execute {
                runCatching { conn?.disconnect() }
                runCatching { stale?.delete() }
            }
        }
        pendingForegroundStarts.set(0)
        super.onDestroy()
    }

    private fun handleCancellation() {
        cancelPending = true
        isDownloading = false
        val conn = activeConnection
        activeConnection = null
        val stale = currentStagingFile
        currentStagingFile = null
        downloadJob?.cancel()
        if (conn != null || stale != null) {
            cancelExecutor.execute {
                runCatching { conn?.disconnect() }
                runCatching { stale?.delete() }
            }
        }
        downloadListener?.onCancelled()
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        manager?.cancel(NOTIFICATION_ID)
        stopSelfSafely(removeNotification = true)
    }

    private fun executeDownload(
        downloadUrl: String,
        apkName: String,
        expectedSha256: String,
        totalBytesExpected: Long,
        isRepair: Boolean
    ) {
        if (isDownloading) return
        isDownloading = true

        val safeApkName = AppUpdateManager.sanitizeApkFilename(apkName)
        val targetApkFile = File(cacheDir, safeApkName)
        val stagingFile = File(cacheDir, "update_staging_${System.currentTimeMillis()}.apk")
        currentStagingFile = stagingFile

        if (isBackgroundMode) {
            startAsForeground(
                if (isRepair) "Downloading repair package…" else "Downloading update…",
                percent = 0,
                isIndeterminate = (totalBytesExpected <= 0L),
                isRepair = isRepair
            )
        }

        downloadJob = serviceScope.launch {
            var localConnection: HttpURLConnection? = null
            val cancelHandler = currentCoroutineContext().job.invokeOnCompletion {
                val conn = localConnection ?: activeConnection
                if (conn != null) {
                    cancelExecutor.execute { runCatching { conn.disconnect() } }
                }
            }
            try {
                var currentUrl = downloadUrl
                var connection: HttpURLConnection? = null
                var redirectCount = 0

                while (redirectCount < 5) {
                    ensureActive()
                    if (!AppUpdateManager.isAllowedUpdateUrl(currentUrl)) {
                        throw SecurityException("Untrusted download redirect destination: $currentUrl")
                    }

                    val u = URL(currentUrl)
                    val conn = (u.openConnection() as HttpURLConnection).apply {
                        connectTimeout = 15000
                        readTimeout = 30000
                        instanceFollowRedirects = false
                        setRequestProperty("User-Agent", "${com.veilframe.app.util.AppVersionProvider.getUserAgent(this@AppUpdateDownloadService)}-Updater")
                    }
                    localConnection = conn
                    activeConnection = conn
                    val status = conn.responseCode
                    if (status in 300..399) {
                        val redirectLoc = conn.getHeaderField("Location")
                        conn.disconnect()
                        localConnection = null
                        activeConnection = null
                        if (!redirectLoc.isNullOrEmpty()) {
                            currentUrl = URL(URL(currentUrl), redirectLoc).toString()
                            redirectCount++
                            continue
                        }
                    }
                    connection = conn
                    break
                }

                val conn = connection ?: throw IOException("Failed to establish secure download connection")
                if (conn.responseCode !in 200..299) {
                    throw IOException("Server returned HTTP ${conn.responseCode}: ${conn.responseMessage}")
                }

                val totalLength = if (conn.contentLengthLong > 0) conn.contentLengthLong else totalBytesExpected
                val digest = MessageDigest.getInstance("SHA-256")

                conn.inputStream.use { input ->
                    stagingFile.outputStream().use { output ->
                        val buffer = ByteArray(8192)
                        var bytesRead: Int
                        var downloaded = 0L
                        var lastUiProgressMs = 0L
                        var lastUiPercent = -1
                        while (input.read(buffer).also { bytesRead = it } != -1) {
                            ensureActive()
                            if (!isDownloading) {
                                stagingFile.delete()
                                return@use
                            }
                            output.write(buffer, 0, bytesRead)
                            digest.update(buffer, 0, bytesRead)
                            downloaded += bytesRead

                            val percent = if (totalLength > 0) ((downloaded * 100) / totalLength).toInt().coerceIn(0, 100) else 0
                            lastDownloaded = downloaded
                            lastTotalBytes = totalLength
                            lastPercent = percent
                            val now = android.os.SystemClock.elapsedRealtime()
                            if (percent != lastUiPercent || now - lastUiProgressMs >= 150L || (totalLength > 0 && downloaded >= totalLength)) {
                                lastUiProgressMs = now
                                lastUiPercent = percent
                                downloadListener?.onProgress(downloaded, totalLength, percent)
                            }

                            if (isBackgroundMode) {
                                if (now - lastNotificationUpdateMs >= 350L || percent == 100) {
                                    lastNotificationUpdateMs = now
                                    updateProgressNotification(downloaded, totalLength, percent, isRepair)
                                }
                            }
                        }
                    }
                }

                if (!isDownloading) {
                    stagingFile.delete()
                    return@launch
                }

                if (totalLength > 0 && stagingFile.length() != totalLength) {
                    val actualLen = stagingFile.length()
                    stagingFile.delete()
                    throw IOException("Truncated download: received $actualLen bytes, expected $totalLength bytes")
                }

                // Cryptographic SHA-256 verification (fail closed when missing or malformed)
                val cleanExpectedSha256 = expectedSha256.trim().lowercase(Locale.ROOT)
                if (!cleanExpectedSha256.matches(Regex("^[a-f0-9]{64}$"))) {
                    stagingFile.delete()
                    throw SecurityException("Missing or malformed expected SHA-256 checksum for APK update")
                }
                val computedSha256 = digest.digest().joinToString("") { "%02x".format(it) }
                if (!computedSha256.equals(cleanExpectedSha256, ignoreCase = true)) {
                    stagingFile.delete()
                    throw SecurityException("SHA-256 verification failed (expected $cleanExpectedSha256, got $computedSha256)")
                }

                // Publisher certificate & package identity verification
                val sigError = verifyApkSignatureAndIdentity(this@AppUpdateDownloadService, stagingFile)
                if (sigError != null) {
                    stagingFile.delete()
                    throw SecurityException(sigError)
                }

                // Atomic rename
                if (targetApkFile.exists()) targetApkFile.delete()
                val renamed = stagingFile.renameTo(targetApkFile)
                val finalApk = if (renamed) {
                    targetApkFile
                } else {
                    stagingFile.copyTo(targetApkFile, overwrite = true)
                    stagingFile.delete()
                    targetApkFile
                }

                lastCompletedApk = finalApk
                isDownloading = false
                currentStagingFile = null

                downloadListener?.onComplete(finalApk)
                showDownloadCompleteNotification(finalApk, isRepair)
                stopSelfSafely(removeNotification = false)

            } catch (c: CancellationException) {
                isDownloading = false
                stagingFile.delete()
                if (currentStagingFile === stagingFile) currentStagingFile = null
                throw c
            } catch (e: Exception) {
                stagingFile.delete()
                if (currentStagingFile === stagingFile) currentStagingFile = null
                if (cancelPending || !isDownloading) {
                    // Socket close triggered by handleCancellation() surfaces as IOException/SocketException.
                    return@launch
                }
                isDownloading = false
                Log.e(TAG, "Download failed: ${e.message}", e)
                downloadListener?.onError(e.localizedMessage ?: "Download failed")
                showDownloadFailedNotification(e.localizedMessage ?: "Download failed", isRepair)
                stopSelfSafely(removeNotification = false)
            } finally {
                cancelHandler.dispose()
                if (activeConnection === localConnection) activeConnection = null
                runCatching { localConnection?.disconnect() }
            }
        }
    }

    private fun startAsForeground(label: String, percent: Int, isIndeterminate: Boolean, isRepair: Boolean) {
        val notification = buildProgressNotification(label, percent, isIndeterminate, isRepair)
        try {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            pendingForegroundStarts.set(0)
        } catch (e: Exception) {
            Log.w(TAG, "startForeground failed: ${e.message}")
            try {
                startForeground(NOTIFICATION_ID, notification)
                pendingForegroundStarts.set(0)
            } catch (_: Exception) {}
        }
    }

    private fun updateProgressNotification(downloaded: Long, total: Long, percent: Int, isRepair: Boolean) {
        if (!isBackgroundMode) return
        val label = if (total > 0) {
            "${formatBytes(downloaded)} / ${formatBytes(total)} ($percent%)"
        } else {
            "${formatBytes(downloaded)} downloaded"
        }
        val notification = buildProgressNotification(label, percent, isIndeterminate = (total <= 0), isRepair = isRepair)
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        manager?.notify(NOTIFICATION_ID, notification)
    }

    private fun buildProgressNotification(
        contentText: String,
        percent: Int,
        isIndeterminate: Boolean,
        isRepair: Boolean
    ): Notification {
        val cancelIntent = PendingIntent.getService(
            this,
            0,
            Intent(this, AppUpdateDownloadService::class.java).setAction(ACTION_CANCEL_DOWNLOAD),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val title = if (isRepair) "VeilFrame Repair — Downloading" else "VeilFrame Update — Downloading"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(contentText)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, percent.coerceIn(0, 100), isIndeterminate)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel", cancelIntent)
            .build()
    }

    private fun showDownloadCompleteNotification(apkFile: File, isRepair: Boolean) {
        if (!isBackgroundMode) return
        val installPendingIntent = createInstallPendingIntent(apkFile)

        val title = if (isRepair) "VeilFrame Repair Ready" else "VeilFrame Update Ready"
        val content = "Ready to install."

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(content)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setOngoing(false)
            .setAutoCancel(true)
            .setContentIntent(installPendingIntent)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .addAction(android.R.drawable.stat_sys_download_done, "Install", installPendingIntent)
            .build()

        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        manager?.notify(NOTIFICATION_ID, notification)
    }

    private fun showDownloadFailedNotification(errorMsg: String, isRepair: Boolean) {
        if (!isBackgroundMode) return
        val title = if (isRepair) "Repair Download Failed" else "Update Download Failed"
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(errorMsg)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setOngoing(false)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()

        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        manager?.notify(NOTIFICATION_ID, notification)
    }

    private fun createInstallPendingIntent(apkFile: File): PendingIntent {
        val apkUri = FileProvider.getUriForFile(
            this,
            "${packageName}.provider",
            apkFile
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return PendingIntent.getActivity(
            this,
            0,
            installIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun createChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "App Updates & Repairs",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Download progress and installation status for VeilFrame updates"
                enableVibration(false)
                setSound(null, null)
            }
            manager.createNotificationChannel(channel)
        }
    }

    private fun stopSelfSafely(removeNotification: Boolean = true) {
        // If startForegroundService() was called and has not yet been satisfied by
        // startForeground(), satisfy it immediately before tearing down to avoid
        // ForegroundServiceDidNotStartInTimeException on Android 12–17.
        if (pendingForegroundStarts.get() > 0) {
            startAsForeground(
                if (cancelPending) "Cancelling…" else "Finalizing…",
                lastPercent.coerceIn(0, 100),
                isIndeterminate = true,
                isRepair = currentIsRepair,
            )
        }
        try {
            stopForeground(if (removeNotification) STOP_FOREGROUND_REMOVE else STOP_FOREGROUND_DETACH)
        } catch (_: Exception) {}
        stopSelfResult(latestStartId)
    }

    private fun formatBytes(bytes: Long): String {
        if (bytes <= 0) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB")
        val digitGroups = (Math.log10(bytes.toDouble()) / Math.log10(1024.0)).toInt().coerceIn(0, units.size - 1)
        return String.format(Locale.US, "%.1f %s", bytes / Math.pow(1024.0, digitGroups.toDouble()), units[digitGroups])
    }
}
