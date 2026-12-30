package com.veilframe.app.media

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.veilframe.app.MainActivity
import com.veilframe.app.cv.core.CvRuntime
import com.veilframe.app.cv.segmentation.rembg.RembgModel
import com.veilframe.app.cv.segmentation.rembg.RembgModelDownloadManager
import com.veilframe.app.cv.segmentation.rembg.RembgModelRepository
import com.veilframe.app.upscale.download.ModelDownloadManager
import com.veilframe.app.upscale.model.UpscaleModel
import com.veilframe.app.upscale.model.UpscaleModelRegistry
import com.veilframe.app.upscale.model.UpscaleModelRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicInteger

/**
 * Foreground Service for background AI neural model downloads (Upscaler & Rembg).
 * Features:
 * - Survives activity destruction / backgrounding
 * - Silent in foreground: notification only appears when "Run in Background" is selected or dialog is closed
 * - Linear progress bar with model name and Cancel action
 * - Concise, clean notification text (no clutter or unnecessary filler text)
 */
class ModelDownloadBackgroundService : Service() {

    interface DownloadListener {
        fun onProgress(modelId: String, downloaded: Long, total: Long, percent: Int, speedBytesPerSec: Long)
        fun onVerifying(modelId: String)
        fun onSuccess(modelId: String, modelType: String)
        fun onError(modelId: String, error: String)
        fun onCancelled(modelId: String)
    }

    companion object {
        private const val TAG = "VeilFrame.ModelFgs"
        const val CHANNEL_ID = "veilframe_model_downloads"
        const val NOTIFICATION_ID = 1202

        const val ACTION_START_DOWNLOAD = "com.veilframe.action.START_MODEL_DOWNLOAD"
        const val ACTION_CANCEL_DOWNLOAD = "com.veilframe.action.CANCEL_MODEL_DOWNLOAD"
        const val ACTION_PROMOTE_TO_BACKGROUND = "com.veilframe.action.PROMOTE_MODEL_DOWNLOAD_TO_BACKGROUND"

        const val EXTRA_MODEL_TYPE = "extra_model_type" // "UPSCALE" or "REMBG"
        const val EXTRA_MODEL_ID = "extra_model_id"
        const val EXTRA_FORCE_REDOWNLOAD = "extra_force_redownload"
        const val EXTRA_MODEL_NAME = "extra_model_name"
        const val EXTRA_RUN_IN_BACKGROUND = "extra_run_in_background"

        val listeners = CopyOnWriteArraySet<DownloadListener>()

        private val activeDownloads = ConcurrentHashMap<String, String>() // modelId -> modelName

        private val cancellingIds = ConcurrentHashMap.newKeySet<String>()

        private val pendingForegroundStarts = AtomicInteger(0)

        fun addListener(listener: DownloadListener) {
            listeners.add(listener)
        }

        fun removeListener(listener: DownloadListener) {
            listeners.remove(listener)
        }

        fun isDownloading(modelId: String): Boolean =
            activeDownloads.containsKey(modelId) && !cancellingIds.contains(modelId)

        fun isAnyDownloading(): Boolean =
            activeDownloads.keys.any { !cancellingIds.contains(it) }

        fun getActiveModelNames(): List<String> = activeDownloads.values.toList()

        fun startDownload(
            context: Context,
            modelType: String,
            modelId: String,
            modelName: String,
            runInBackground: Boolean = false,
            forceRedownload: Boolean = false,
        ) {
            cancellingIds.remove(modelId)
            val intent = Intent(context, ModelDownloadBackgroundService::class.java).apply {
                action = ACTION_START_DOWNLOAD
                putExtra(EXTRA_MODEL_TYPE, modelType)
                putExtra(EXTRA_MODEL_ID, modelId)
                putExtra(EXTRA_MODEL_NAME, modelName)
                putExtra(EXTRA_RUN_IN_BACKGROUND, runInBackground)
                putExtra(EXTRA_FORCE_REDOWNLOAD, forceRedownload)
            }
            try {
                if (runInBackground) pendingForegroundStarts.incrementAndGet()
                val started = if (runInBackground) {
                    try {
                        androidx.core.content.ContextCompat.startForegroundService(context, intent)
                    } catch (e: Exception) {
                        pendingForegroundStarts.updateAndGet { (it - 1).coerceAtLeast(0) }
                        throw e
                    }
                } else {
                    context.startService(intent)
                }
                checkNotNull(started) { "Download service unavailable" }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to start model download service: ${e.message}")
                listeners.forEach { it.onError(modelId, "Could not start the download. Please try again.") }
            }
        }

        fun promoteToBackground(context: Context) {
            if (!isAnyDownloading()) return
            val intent = Intent(context, ModelDownloadBackgroundService::class.java).apply {
                action = ACTION_PROMOTE_TO_BACKGROUND
            }
            pendingForegroundStarts.incrementAndGet()
            try {
                androidx.core.content.ContextCompat.startForegroundService(context, intent)
            } catch (e: Exception) {
                pendingForegroundStarts.updateAndGet { (it - 1).coerceAtLeast(0) }
                Log.w(TAG, "Failed to promote model download service: ${e.message}")
            }
        }

        fun cancelDownload(context: Context, modelId: String? = null) {
            if (modelId != null) {
                cancellingIds.add(modelId)
            } else {
                cancellingIds.addAll(activeDownloads.keys)
            }
            val intent = Intent(context, ModelDownloadBackgroundService::class.java).apply {
                action = ACTION_CANCEL_DOWNLOAD
                if (modelId != null) {
                    putExtra(EXTRA_MODEL_ID, modelId)
                }
            }
            try {
                checkNotNull(context.startService(intent)) { "Download service unavailable" }
            } catch (e: Exception) {
                // Stopping the service here would also terminate unrelated transfers.
                Log.w(TAG, "Failed to deliver cancellation: ${e.message}")
                android.widget.Toast.makeText(
                    context, "Could not cancel the download. Please try again.", android.widget.Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val downloadJobs = ModelDownloadJobs(serviceScope)
    private var latestStartId = 0
    private var lastNotificationUpdateMs: Long = 0L

    @Volatile
    private var isBackgroundMode: Boolean = false

    @Volatile
    private var currentModelName: String = "Model"

    @Volatile
    private var lastDownloaded: Long = 0L

    @Volatile
    private var lastTotalBytes: Long = 0L

    @Volatile
    private var lastPercent: Int = 0

    override fun onCreate() {
        super.onCreate()
        createChannel()
        // CV Governance: Verify CvRuntime native gate availability for downstream model consumers
        if (!CvRuntime.isNativeAvailable) {
            Log.d(TAG, "CvRuntime native library not yet initialized; continuing background model transfer")
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        when (intent?.action) {
            ACTION_START_DOWNLOAD -> {
                val modelType = intent.getStringExtra(EXTRA_MODEL_TYPE) ?: "UPSCALE"
                val modelId = intent.getStringExtra(EXTRA_MODEL_ID) ?: ""
                val modelName = intent.getStringExtra(EXTRA_MODEL_NAME) ?: modelId
                val runInBackground = intent.getBooleanExtra(EXTRA_RUN_IN_BACKGROUND, false)
                val forceRedownload = intent.getBooleanExtra(EXTRA_FORCE_REDOWNLOAD, false)

                if (runInBackground) {
                    isBackgroundMode = true
                    startAsForeground("Preparing $modelName…", 0, isIndeterminate = true)
                }

                if (modelId.isNotEmpty()) {
                    executeDownload(modelType, modelId, modelName, forceRedownload)
                } else if (!isAnyDownloading()) stopSelfSafely()
            }

            ACTION_PROMOTE_TO_BACKGROUND -> {
                isBackgroundMode = true
                if (isAnyDownloading()) {
                    val label = if (lastTotalBytes > 0) {
                        "$currentModelName: ${formatBytes(lastDownloaded)} / ${formatBytes(lastTotalBytes)} ($lastPercent%)"
                    } else if (lastDownloaded > 0) {
                        "$currentModelName: ${formatBytes(lastDownloaded)} downloaded"
                    } else {
                        "Downloading $currentModelName…"
                    }
                    startAsForeground(
                        label,
                        lastPercent,
                        isIndeterminate = (lastTotalBytes <= 0L)
                    )
                } else {
                    // Started via ContextCompat.startForegroundService; must enter foreground before stopping.
                    startAsForeground("Finalizing download…", 100, isIndeterminate = false)
                    stopSelfSafely(removeNotification = true)
                }
            }

            ACTION_CANCEL_DOWNLOAD -> {
                val modelId = intent.getStringExtra(EXTRA_MODEL_ID)
                handleCancellation(modelId)
            }

            else -> {
                if (!isAnyDownloading()) stopSelfSafely()
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "Model download foreground service timeout reached (startId=$startId, type=$fgsType); cancelling")
        handleCancellation(null)
        stopSelfSafely(removeNotification = true)
    }

    override fun onDestroy() {
        downloadJobs.cancelAll()
        activeDownloads.clear()
        cancellingIds.clear()
        pendingForegroundStarts.set(0)
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun handleCancellation(modelId: String?) {
        val ids = if (modelId == null) activeDownloads.keys.toList() else listOf(modelId)
        for (id in ids) {
            cancellingIds.remove(id)
            if (activeDownloads.remove(id) == null) continue
            downloadJobs.cancel(id)
            listeners.forEach { it.onCancelled(id) }
        }
        if (activeDownloads.isEmpty()) {
            stopSelfSafely()
        } else if (isBackgroundMode) {
            showRemainingDownloads()
        }
    }

    private fun executeDownload(modelType: String, modelId: String, modelName: String, forceRedownload: Boolean) {
        if (activeDownloads.putIfAbsent(modelId, modelName) != null) return
        currentModelName = modelName
        lastDownloaded = 0L
        lastTotalBytes = 0L
        lastPercent = 0
        listeners.forEach { it.onProgress(modelId, 0, 0, 0, 0) }

        val type = modelType.uppercase(Locale.ROOT)
        downloadJobs.start(modelId, transfer = { post ->
            val progress = TransferProgress(modelId, modelName, post)
            when (type) {
                "REMBG" -> downloadRembgModel(modelId, progress, forceRedownload)
                "OCR_PACK" -> downloadOcrPack(modelId, progress)
                "UPSCALE" -> downloadUpscaleModel(modelId, progress)
                else -> throw IllegalArgumentException("Unknown model type")
            }
        }, finished = { failure ->
            activeDownloads.remove(modelId)
            if (failure == null) {
                listeners.forEach { it.onSuccess(modelId, type) }
            } else {
                Log.e(TAG, "Download failed for $modelName", failure)
                listeners.forEach { it.onError(modelId, failure.localizedMessage ?: "Download failed") }
            }
            if (!isAnyDownloading()) {
                if (isBackgroundMode) {
                    if (failure == null) showDownloadCompleteNotification(modelName)
                    else showDownloadFailedNotification(modelName, failure.localizedMessage ?: "Download failed")
                }
                stopSelfSafely(removeNotification = false)
            } else if (isBackgroundMode) {
                showRemainingDownloads()
            }
        })
    }

    private fun showRemainingDownloads() {
        currentModelName = getActiveModelNames().joinToString()
        lastDownloaded = 0L
        lastTotalBytes = 0L
        lastPercent = 0
        updateProgressNotification(currentModelName, 0, 0, 0)
    }

    private inner class TransferProgress(
        private val id: String,
        private val name: String,
        private val post: (() -> Unit) -> Unit,
    ) {
        fun update(downloaded: Long, total: Long, speed: Long) = post {
            currentModelName = name
            lastDownloaded = downloaded
            lastTotalBytes = total
            val percent = if (total > 0) ((downloaded * 100) / total).toInt().coerceIn(0, 100) else 0
            lastPercent = percent
            listeners.forEach { it.onProgress(id, downloaded, total, percent, speed) }
            val now = android.os.SystemClock.elapsedRealtime()
            if (isBackgroundMode && (now - lastNotificationUpdateMs >= 350L || percent == 100)) {
                lastNotificationUpdateMs = now
                updateProgressNotification(name, downloaded, total, percent)
            }
        }

        fun verifying() = post {
            listeners.forEach { it.onVerifying(id) }
            if (isBackgroundMode) {
                val notification = buildProgressNotification("Verifying $name…", 100, isIndeterminate = true)
                val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                manager?.notify(NOTIFICATION_ID, notification)
            }
        }
    }

    // The returned Result is the single terminal event. Individual managers can
    // invoke callbacks before their locks and temporary files have been released.
    private suspend fun downloadUpscaleModel(modelId: String, progress: TransferProgress) {
        val repo = UpscaleModelRepository(applicationContext)
        val model = UpscaleModelRegistry.getModelById(modelId)
            ?: throw IllegalArgumentException("Unknown upscale model: $modelId")
        ModelDownloadManager(applicationContext, repo).downloadModel(model, object : ModelDownloadManager.DownloadListener {
            override fun onProgress(downloadedBytes: Long, totalBytes: Long, speedBytesPerSec: Long) =
                progress.update(downloadedBytes, totalBytes, speedBytesPerSec)
            override fun onVerifying() = progress.verifying()
            override fun onSuccess(model: UpscaleModel, destinationFile: File) = Unit
            override fun onError(error: String) = Unit
        }).getOrThrow()
    }

    private suspend fun downloadRembgModel(modelId: String, progress: TransferProgress, forceRedownload: Boolean) {
        val repo = RembgModelRepository(applicationContext)
        val model = RembgModel.entries.firstOrNull { it.id == modelId }
            ?: throw IllegalArgumentException("Unknown background removal model: $modelId")
        RembgModelDownloadManager(applicationContext, repo).downloadModel(model, object : RembgModelDownloadManager.DownloadListener {
            override fun onProgress(downloadedBytes: Long, totalBytes: Long, speedBytesPerSec: Long) =
                progress.update(downloadedBytes, totalBytes, speedBytesPerSec)
            override fun onSuccess(model: RembgModel, destinationFile: File) = Unit
            override fun onError(error: String) = Unit
        }, forceRedownload = forceRedownload).getOrThrow()
    }

    private suspend fun downloadOcrPack(packIdRaw: String, progress: TransferProgress) {
        val packId = com.veilframe.app.ocr.packs.OcrPackId.fromId(packIdRaw)
            ?: throw IllegalArgumentException("Unknown OCR pack: $packIdRaw")
        val mgr = com.veilframe.app.ocr.OcrBackendCoordinator.packDownloadManager(applicationContext)
        val res = mgr.downloadPack(packId) { st ->
            when (st.state) {
                com.veilframe.app.ocr.packs.OcrPackState.DOWNLOADING ->
                    progress.update(st.bytesDownloaded, st.totalBytes, st.speedBytesPerSec)
                com.veilframe.app.ocr.packs.OcrPackState.VERIFYING -> progress.verifying()
                else -> Unit
            }
        }
        when (res) {
            is com.veilframe.app.ocr.packs.OcrPackOperationResult.Success -> Unit
            is com.veilframe.app.ocr.packs.OcrPackOperationResult.BusyInUse -> error("Pack is actively in use by OCR.")
            is com.veilframe.app.ocr.packs.OcrPackOperationResult.InsufficientStorage ->
                error("Insufficient storage (${res.availableBytes / (1024 * 1024)} MB free).")
            is com.veilframe.app.ocr.packs.OcrPackOperationResult.InvalidIntegrity -> error(res.reason)
            is com.veilframe.app.ocr.packs.OcrPackOperationResult.Failed -> error(res.reason)
        }
    }

    private fun startAsForeground(label: String, percent: Int, isIndeterminate: Boolean) {
        val notification = buildProgressNotification(label, percent, isIndeterminate)
        try {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            pendingForegroundStarts.set(0)
        } catch (e: Exception) {
            Log.w(TAG, "startForeground failed: ${e.message}")
            try {
                startForeground(NOTIFICATION_ID, notification)
                pendingForegroundStarts.set(0)
            } catch (_: Exception) {
            }
        }
    }

    private fun updateProgressNotification(modelName: String, downloaded: Long, total: Long, percent: Int) {
        if (!isBackgroundMode) return
        val label = if (total > 0) {
            "$modelName: ${formatBytes(downloaded)} / ${formatBytes(total)} ($percent%)"
        } else {
            "$modelName: ${formatBytes(downloaded)} downloaded"
        }
        val notification = buildProgressNotification(label, percent, isIndeterminate = (total <= 0))
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        manager?.notify(NOTIFICATION_ID, notification)
    }

    private fun buildProgressNotification(
        contentText: String,
        percent: Int,
        isIndeterminate: Boolean
    ): Notification {
        val cancelIntent = PendingIntent.getService(
            this,
            0,
            Intent(this, ModelDownloadBackgroundService::class.java).setAction(ACTION_CANCEL_DOWNLOAD),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("VeilFrame Models — Downloading")
            .setContentText(contentText)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openAppIntent)
            .setOnlyAlertOnce(true)
            .setProgress(100, percent.coerceIn(0, 100), isIndeterminate)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel all downloads", cancelIntent)
            .build()
    }

    private fun showDownloadCompleteNotification(modelName: String) {
        if (!isBackgroundMode) return
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("VeilFrame Model Ready")
            .setContentText("$modelName ready to use.")
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setOngoing(false)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()

        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        manager?.notify(NOTIFICATION_ID, notification)
    }

    private fun showDownloadFailedNotification(modelName: String, errorMsg: String) {
        if (!isBackgroundMode) return
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("$modelName Download Failed")
            .setContentText(errorMsg)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setOngoing(false)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()

        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        manager?.notify(NOTIFICATION_ID, notification)
    }

    private fun createChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Model Downloads",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Download progress and status for AI neural models"
                enableVibration(false)
                setSound(null, null)
            }
            manager.createNotificationChannel(channel)
        }
    }

    private fun stopSelfSafely(removeNotification: Boolean = true) {
        // Satisfy any queued startForegroundService() before stopping to prevent
        // ForegroundServiceDidNotStartInTimeException on Android 12–17.
        if (pendingForegroundStarts.get() > 0) {
            startAsForeground("Finalizing download…", lastPercent.coerceIn(0, 100), isIndeterminate = true)
        }
        try {
            stopForeground(if (removeNotification) STOP_FOREGROUND_REMOVE else STOP_FOREGROUND_DETACH)
        } catch (_: Exception) {
        }
        stopSelfResult(latestStartId)
    }

    private fun formatBytes(bytes: Long): String {
        if (bytes <= 0) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB")
        val digitGroups = (Math.log10(bytes.toDouble()) / Math.log10(1024.0)).toInt().coerceIn(0, units.size - 1)
        return String.format(Locale.US, "%.1f %s", bytes / Math.pow(1024.0, digitGroups.toDouble()), units[digitGroups])
    }
}
