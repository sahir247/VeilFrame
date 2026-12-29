package com.veilframe.app.ocr.packs

import android.content.Context
import android.util.Log
import com.veilframe.app.upscale.download.ModelDownloadManager
import com.veilframe.app.upscale.download.ModelDownloadVerifier
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive

data class OcrPackTransferStatus(
    val packId: OcrPackId,
    val state: OcrPackState,
    val bytesDownloaded: Long = 0L,
    val totalBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val errorMessage: String? = null,
)

/**
 * Resumable, origin-allowlisted, SHA-256-verified downloader for modular OCRia packs.
 *
 * Intentionally REUSES VeilFrame's existing [ModelDownloadManager.isAllowedModelUrl] origin policy
 * and [ModelDownloadVerifier.verify] cryptographic checker instead of introducing a duplicate
 * security/download implementation.
 */
class OcrPackDownloadManager(
    private val context: Context?,
    private val repository: OcrPackRepository,
    private val userAgent: String = "VeilFrame-Android",
) {
    private val _statuses = MutableStateFlow<Map<OcrPackId, OcrPackTransferStatus>>(emptyMap())
    val statuses: StateFlow<Map<OcrPackId, OcrPackTransferStatus>> = _statuses.asStateFlow()

    private val activeConnections = ConcurrentHashMap<OcrPackId, HttpURLConnection>()
    private val pausedFlags = ConcurrentHashMap<OcrPackId, Boolean>()
    private val cancelledFlags = ConcurrentHashMap<OcrPackId, Boolean>()
    private val inFlight = ConcurrentHashMap<OcrPackId, Boolean>()
    private val cancelExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "vf-ocr-dl-cancel").apply { isDaemon = true }
    }

    fun statusOf(packId: OcrPackId): OcrPackTransferStatus {
        val current = _statuses.value[packId]
        val diskState = repository.inspectPackState(packId, verifyHashes = false)
        if (current != null &&
            (current.state == OcrPackState.DOWNLOADING ||
                current.state == OcrPackState.VERIFYING ||
                current.state == OcrPackState.PAUSED ||
                (current.state == OcrPackState.FAILED && diskState != OcrPackState.INSTALLED))
        ) {
            return current
        }
        return OcrPackTransferStatus(
            packId = packId,
            state = diskState,
            totalBytes = OcrPackRegistry.manifestFor(packId).exactBytesTotal,
        )
    }

    /** Pauses an in-flight download off the main thread while preserving `.part` bytes for HTTP Range resume. */
    fun pause(packId: OcrPackId) {
        pausedFlags[packId] = true
        val conn = activeConnections.remove(packId)
        if (conn != null) cancelExecutor.execute { runCatching { conn.disconnect() } }
        val prev = _statuses.value[packId]
        updateStatus(
            OcrPackTransferStatus(
                packId = packId,
                state = OcrPackState.PAUSED,
                bytesDownloaded = prev?.bytesDownloaded ?: 0L,
                totalBytes = prev?.totalBytes ?: OcrPackRegistry.manifestFor(packId).exactBytesTotal,
            ),
        )
    }

    /** Cancels an in-flight download off the main thread and deletes temporary `.part` files. */
    fun cancel(packId: OcrPackId) {
        cancelledFlags[packId] = true
        pausedFlags[packId] = false
        val conn = activeConnections.remove(packId)
        cancelExecutor.execute {
            runCatching { conn?.disconnect() }
            // A-P1-17: Never delete staging or reset status if a new transfer already started for packId.
            if (inFlight.containsKey(packId) || cancelledFlags[packId] != true) return@execute
            runCatching { File(repository.stagingDir, packId.id).deleteRecursively() }
            updateStatus(
                OcrPackTransferStatus(
                    packId = packId,
                    state = repository.inspectPackState(packId, verifyHashes = false),
                    totalBytes = OcrPackRegistry.manifestFor(packId).exactBytesTotal,
                ),
            )
        }
    }

    /**
     * Downloads or resumes [packId] into staging, verifies every artifact's size + SHA-256,
     * and atomically activates the pack. Refuses concurrent duplicate transfers, unapproved
     * URLs, insufficient storage, and packs without legal distribution clearance unless
     * [allowUnverifiedEngineeringMirror] is explicitly set in local tests.
     */
    suspend fun downloadPack(
        packId: OcrPackId,
        allowUnverifiedEngineeringMirror: Boolean = false,
        onProgress: ((OcrPackTransferStatus) -> Unit)? = null,
    ): OcrPackOperationResult = withContext(Dispatchers.IO) {
        val manifest = OcrPackRegistry.manifestFor(packId)
        val eligibility = OcrPackRegistry.checkDownloadEligibility(packId, allowUnverifiedEngineeringMirror)
        if (eligibility is OcrPackDownloadEligibility.Unavailable) {
            return@withContext fail(packId, eligibility.reason, onProgress)
        }
        for (a in manifest.artifacts) {
            if (!ModelDownloadManager.isAllowedModelUrl(a.downloadUrl)) {
                return@withContext fail(packId, "Disallowed download origin for ${a.fileName}", onProgress)
            }
            if (a.fallbackUrl.isNotBlank() && !ModelDownloadManager.isAllowedModelUrl(a.fallbackUrl)) {
                return@withContext fail(packId, "Disallowed fallback origin for ${a.fileName}", onProgress)
            }
        }
        if (inFlight.putIfAbsent(packId, true) != null) {
            return@withContext OcrPackOperationResult.BusyInUse(packId, 1)
        }
        cancelledFlags[packId] = false
        pausedFlags[packId] = false

        val totalBytes = manifest.exactBytesTotal
        // Download staging (1x) + atomic generation copy (1x) + prior generation during switch (1x).
        val requiredStorage = (totalBytes * 3L) + 1024L * 1024L
        val available = repository.getAvailableStorageBytes()
        if (available < requiredStorage) {
            inFlight.remove(packId)
            return@withContext OcrPackOperationResult.InsufficientStorage(requiredStorage, available).also {
                val msg = "Insufficient storage: need ${requiredStorage / (1024 * 1024)} MB, have ${available / (1024 * 1024)} MB"
                emit(OcrPackTransferStatus(packId, OcrPackState.FAILED, 0L, totalBytes, 0L, msg), onProgress)
            }
        }

        val packStage = File(repository.stagingDir, packId.id).apply { mkdirs() }
        var completedBytes = 0L
        try {
            emit(OcrPackTransferStatus(packId, OcrPackState.DOWNLOADING, 0L, totalBytes, 0L), onProgress)
            for (artifact in manifest.artifacts) {
                coroutineContext.ensureActive()
                val stagedFile = File(packStage, artifact.fileName)
                if (stagedFile.isFile && stagedFile.length() == artifact.exactBytes &&
                    ModelDownloadVerifier.verify(stagedFile, artifact.sha256)
                ) {
                    completedBytes += artifact.exactBytes
                    continue
                }
                val part = repository.partFile(packId, artifact.fileName)
                downloadArtifactResumable(
                    packId = packId,
                    artifact = artifact,
                    partFile = part,
                    baseOffset = completedBytes,
                    totalPackBytes = totalBytes,
                    onProgress = onProgress,
                )
                if (pausedFlags[packId] == true) {
                    return@withContext OcrPackOperationResult.Failed("Download paused")
                }
                if (cancelledFlags[packId] == true) {
                    throw CancellationException("Download cancelled")
                }
                if (!part.renameTo(stagedFile)) {
                    part.copyTo(stagedFile, overwrite = true)
                    part.delete()
                }
                completedBytes += artifact.exactBytes
            }

            emit(OcrPackTransferStatus(packId, OcrPackState.VERIFYING, totalBytes, totalBytes, 0L), onProgress)
            coroutineContext.ensureActive()

            val result = repository.installFromVerifiedStagingDir(packId, packStage)
            when (result) {
                is OcrPackOperationResult.Success -> {
                    emit(OcrPackTransferStatus(packId, OcrPackState.INSTALLED, totalBytes, totalBytes, 0L), onProgress)
                }
                is OcrPackOperationResult.InvalidIntegrity -> {
                    emit(OcrPackTransferStatus(packId, result.state, 0L, totalBytes, 0L, result.reason), onProgress)
                }
                is OcrPackOperationResult.BusyInUse -> {
                    emit(OcrPackTransferStatus(packId, OcrPackState.FAILED, totalBytes, totalBytes, 0L, "Pack is actively in use; try again after OCR finishes."), onProgress)
                }
                is OcrPackOperationResult.InsufficientStorage -> {
                    emit(OcrPackTransferStatus(packId, OcrPackState.FAILED, 0L, totalBytes, 0L, "Insufficient storage."), onProgress)
                }
                is OcrPackOperationResult.Failed -> {
                    emit(OcrPackTransferStatus(packId, OcrPackState.FAILED, 0L, totalBytes, 0L, result.reason), onProgress)
                }
            }
            result
        } catch (cancelled: CancellationException) {
            if (pausedFlags[packId] == true) {
                emit(OcrPackTransferStatus(packId, OcrPackState.PAUSED, completedBytes, totalBytes, 0L), onProgress)
            } else {
                runCatching { packStage.deleteRecursively() }
                emit(
                    OcrPackTransferStatus(
                        packId,
                        repository.inspectPackState(packId, verifyHashes = false),
                        0L,
                        totalBytes,
                        0L,
                    ),
                    onProgress,
                )
            }
            throw cancelled
        } catch (e: Exception) {
            if (pausedFlags[packId] == true) {
                emit(OcrPackTransferStatus(packId, OcrPackState.PAUSED, completedBytes, totalBytes, 0L), onProgress)
                OcrPackOperationResult.Failed("Download paused")
            } else {
                Log.w(TAG, "Pack download failed for ${packId.id}: ${e.message}")
                emit(OcrPackTransferStatus(packId, OcrPackState.FAILED, completedBytes, totalBytes, 0L, e.message ?: "Download failed"), onProgress)
                OcrPackOperationResult.Failed(e.message ?: "Download failed")
            }
        } finally {
            activeConnections.remove(packId)?.disconnect()
            inFlight.remove(packId)
        }
    }

    private suspend fun downloadArtifactResumable(
        packId: OcrPackId,
        artifact: OcrPackArtifact,
        partFile: File,
        baseOffset: Long,
        totalPackBytes: Long,
        onProgress: ((OcrPackTransferStatus) -> Unit)?,
    ) {
        val urls = listOfNotNull(artifact.downloadUrl, artifact.fallbackUrl.takeIf { it.isNotBlank() })
        var lastError: Exception? = null
        for (urlStr in urls) {
            try {
                streamOneArtifact(packId, urlStr, artifact, partFile, baseOffset, totalPackBytes, onProgress)
                return
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                if (pausedFlags[packId] == true) return
                lastError = e
                Log.w(TAG, "Mirror failed for ${artifact.fileName}: ${e.message}")
            }
        }
        throw lastError ?: IllegalStateException("Failed to download ${artifact.fileName}")
    }

    private suspend fun streamOneArtifact(
        packId: OcrPackId,
        initialUrl: String,
        artifact: OcrPackArtifact,
        partFile: File,
        baseOffset: Long,
        totalPackBytes: Long,
        onProgress: ((OcrPackTransferStatus) -> Unit)?,
    ) {
        // Fast path: if a prior run already finished writing exact bytes, verify and reuse without Range 416.
        if (partFile.isFile && partFile.length() == artifact.exactBytes) {
            if (ModelDownloadVerifier.verify(partFile, artifact.sha256)) return
            partFile.delete()
        } else if (partFile.isFile && partFile.length() > artifact.exactBytes) {
            partFile.delete()
        }
        var existingBytes = if (partFile.exists()) partFile.length() else 0L
        var currentUrl = initialUrl
        var redirects = 0
        var conn: HttpURLConnection? = null
        try {
            while (true) {
                coroutineContext.ensureActive()
                if (pausedFlags[packId] == true || cancelledFlags[packId] == true) return
                if (!ModelDownloadManager.isAllowedModelUrl(currentUrl)) {
                    throw SecurityException("Blocked unapproved redirect URL: $currentUrl")
                }
                val c = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    instanceFollowRedirects = false
                    setRequestProperty("User-Agent", userAgent)
                    setRequestProperty("Accept-Encoding", "identity")
                    if (existingBytes > 0L) setRequestProperty("Range", "bytes=$existingBytes-")
                }
                if (pausedFlags[packId] == true || cancelledFlags[packId] == true) {
                    runCatching { c.disconnect() }
                    return
                }
                activeConnections[packId] = c
                conn = c
                val code = c.responseCode
                if (code in setOf(301, 302, 303, 307, 308)) {
                    val loc = c.getHeaderField("Location")
                    c.disconnect()
                    activeConnections.remove(packId, c)
                    conn = null
                    if (loc.isNullOrBlank()) throw IllegalStateException("Redirect missing Location")
                    val next = URL(URL(currentUrl), loc).toString()
                    if (!ModelDownloadManager.isAllowedModelUrl(next)) {
                        throw SecurityException("Blocked redirect to unapproved host")
                    }
                    currentUrl = next
                    if (++redirects > 6) throw IllegalStateException("Too many redirects")
                    continue
                }
                if (code != HttpURLConnection.HTTP_OK && code != HttpURLConnection.HTTP_PARTIAL) {
                    val msg = runCatching { c.responseMessage }.getOrNull().orEmpty()
                    c.disconnect()
                    activeConnections.remove(packId, c)
                    if (existingBytes > 0L && (code == 416 || code == 400)) {
                        partFile.delete()
                        existingBytes = 0L
                        currentUrl = initialUrl
                        redirects = 0
                        continue
                    }
                    throw IllegalStateException("HTTP $code: $msg")
                }
                conn = c
                break
            }

            val activeConn = conn
            val resumeAppend = activeConn.responseCode == HttpURLConnection.HTTP_PARTIAL
            if (resumeAppend) {
                val cr = activeConn.getHeaderField("Content-Range").orEmpty()
                val match = CONTENT_RANGE_REGEX.matchEntire(cr.trim())
                    ?: throw SecurityException("Missing or invalid Content-Range header on HTTP 206 resume")
                val rangeStart = match.groupValues[1].toLongOrNull() ?: -1L
                val rangeEnd = match.groupValues[2].toLongOrNull() ?: -1L
                val rangeTotal = match.groupValues[3].toLongOrNull() ?: -1L
                if (rangeStart != existingBytes || rangeTotal != artifact.exactBytes || rangeEnd != rangeTotal - 1L) {
                    throw SecurityException(
                        "Content-Range mismatch for ${artifact.fileName}: $cr (expected bytes $existingBytes-${artifact.exactBytes - 1}/${artifact.exactBytes})",
                    )
                }
            }
            val maxAllowed = artifact.exactBytes
            var totalForFile = if (resumeAppend) existingBytes else 0L
            var lastReportMs = System.currentTimeMillis()
            var sinceLast = 0L
            activeConn.inputStream.use { input ->
                FileOutputStream(partFile, resumeAppend).use { out ->
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        if (pausedFlags[packId] == true || cancelledFlags[packId] == true) {
                            out.flush()
                            out.fd.sync()
                            return
                        }
                        val n = input.read(buf)
                        if (n < 0) break
                        totalForFile += n
                        if (totalForFile > maxAllowed) {
                            partFile.delete()
                            throw SecurityException("${artifact.fileName} exceeded exact manifest size ($maxAllowed B)")
                        }
                        out.write(buf, 0, n)
                        sinceLast += n
                        val now = System.currentTimeMillis()
                        if (now - lastReportMs >= 250L) {
                            val speed = (sinceLast * 1000L) / (now - lastReportMs).coerceAtLeast(1L)
                            emit(
                                OcrPackTransferStatus(
                                    packId = packId,
                                    state = OcrPackState.DOWNLOADING,
                                    bytesDownloaded = baseOffset + totalForFile,
                                    totalBytes = totalPackBytes,
                                    speedBytesPerSec = speed,
                                ),
                                onProgress,
                            )
                            lastReportMs = now
                            sinceLast = 0L
                        }
                    }
                    out.flush()
                    out.fd.sync()
                }
            }
        } finally {
            if (conn != null) {
                activeConnections.remove(packId, conn)
                runCatching { conn.disconnect() }
            }
        }
        if (partFile.length() != artifact.exactBytes) {
            partFile.delete()
            throw IllegalStateException("Size mismatch for ${artifact.fileName}: actual=${partFile.length()} expected=${artifact.exactBytes}")
        }
        if (!ModelDownloadVerifier.verify(partFile, artifact.sha256)) {
            partFile.delete()
            throw SecurityException("SHA-256 verification failed for ${artifact.fileName}")
        }
    }

    private fun fail(
        packId: OcrPackId,
        reason: String,
        onProgress: ((OcrPackTransferStatus) -> Unit)?,
    ): OcrPackOperationResult.Failed {
        emit(
            OcrPackTransferStatus(
                packId = packId,
                state = OcrPackState.FAILED,
                totalBytes = OcrPackRegistry.manifestFor(packId).exactBytesTotal,
                errorMessage = reason,
            ),
            onProgress,
        )
        return OcrPackOperationResult.Failed(reason)
    }

    private fun emit(status: OcrPackTransferStatus, cb: ((OcrPackTransferStatus) -> Unit)?) {
        updateStatus(status)
        cb?.invoke(status)
    }

    private fun updateStatus(status: OcrPackTransferStatus) {
        while (true) {
            val cur = _statuses.value
            val next = LinkedHashMap(cur)
            next[status.packId] = status
            if (_statuses.compareAndSet(cur, next)) return
        }
    }

    companion object {
        private const val TAG = "VeilFrame.OcrPackDl"
        private const val CONNECT_TIMEOUT_MS = 20_000
        private const val READ_TIMEOUT_MS = 60_000
        private val CONTENT_RANGE_REGEX = Regex("^bytes\\s+(\\d+)-(\\d+)/(\\d+)$", RegexOption.IGNORE_CASE)
    }
}
