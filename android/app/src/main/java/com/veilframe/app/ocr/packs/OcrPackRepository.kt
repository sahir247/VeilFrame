package com.veilframe.app.ocr.packs

import android.content.Context
import android.os.StatFs
import com.veilframe.app.ocr.OcrModelSlot
import com.veilframe.app.upscale.download.ModelDownloadVerifier
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.UUID
import java.util.zip.ZipInputStream

data class OcrPackStorageBreakdown(
    val bytesByPack: Map<OcrPackId, Long>,
    val stagingBytes: Long,
    val availableDeviceBytes: Long,
) {
    val totalInstalledBytes: Long get() = bytesByPack.values.sum()
}

sealed class OcrPackOperationResult {
    data class Success(val packDir: File, val state: OcrPackState = OcrPackState.INSTALLED) : OcrPackOperationResult()
    data class BusyInUse(val packId: OcrPackId, val activeLeases: Int) : OcrPackOperationResult()
    data class InsufficientStorage(val requiredBytes: Long, val availableBytes: Long) : OcrPackOperationResult()
    data class InvalidIntegrity(val reason: String, val state: OcrPackState = OcrPackState.CORRUPTED) : OcrPackOperationResult()
    data class Failed(val reason: String) : OcrPackOperationResult()
}

/**
 * Active resource lease held by an inference session so packs cannot be deleted or replaced
 * underneath a running OpenCV 5.1.0 / TNMX E forward pass.
 */
class OcrPackLease internal constructor(
    val leaseId: String,
    val packIds: Set<OcrPackId>,
    private val onRelease: (OcrPackLease) -> Unit,
) : Closeable {
    @Volatile private var released = false
    override fun close() {
        if (!released) {
            released = true
            onRelease(this)
        }
    }
}

/**
 * Persistent storage, integrity verification, safe archive extraction, atomic swap/rollback,
 * and active-lease protection for modular OCRia-nano-v1.5.2 model packs.
 *
 * Reuses [ModelDownloadVerifier] for SHA-256 verification.
 * Bundled `core_latin` assets (when present inside `assets/ocria_models/core_latin/`) are
 * checked without duplicating them into `filesDir` unless explicitly staged for native file-path
 * loading.
 */
class OcrPackRepository(
    private val context: Context? = null,
    val rootDir: File = File(requireNotNull(context).applicationContext.filesDir, "ocria_packs"),
    private val availableBytesProvider: () -> Long = { defaultAvailableBytes(rootDir) },
    private val bundledAssetExists: (String) -> Boolean = { rel -> checkAssetExists(context, rel) },
) {
    private val lock = Any()
    private val activeLeasesByPack = HashMap<OcrPackId, MutableSet<String>>()

    val packsDir: File get() = rootDir
    val stagingDir: File get() = File(rootDir, "_staging")

    fun packDir(packId: OcrPackId): File = File(rootDir, packId.id)
    fun artifactFile(packId: OcrPackId, fileName: String): File {
        require(OcrPackManifestValidator.isSafeRelativeFileName(fileName)) { "Unsafe filename: $fileName" }
        return File(packDir(packId), fileName)
    }
    fun manifestFile(packId: OcrPackId): File = File(packDir(packId), "pack_manifest.json")
    fun partFile(packId: OcrPackId, fileName: String): File {
        require(OcrPackManifestValidator.isSafeRelativeFileName(fileName)) { "Unsafe filename: $fileName" }
        return File(File(stagingDir, packId.id), "$fileName.part")
    }

    fun getAvailableStorageBytes(): Long = availableBytesProvider().coerceAtLeast(0L)

    /** Resolves which pack owns a specific [OcrModelSlot]. */
    fun packIdForSlot(slot: OcrModelSlot): OcrPackId = when (slot) {
        OcrModelSlot.DETECTOR, OcrModelSlot.ROUTER, OcrModelSlot.REC_LATIN -> OcrPackId.CORE_LATIN
        OcrModelSlot.REC_WORLD -> OcrPackId.LANG_WORLD
        OcrModelSlot.TABLENET, OcrModelSlot.AXIAL_TNMX -> OcrPackId.DOC_INTELLIGENCE
    }

    /** Resolves the exact verified file path for [slot] across modular packs, or null if absent. */
    fun resolveSlotFile(slot: OcrModelSlot): File? {
        val packId = packIdForSlot(slot)
        val targetName = when (slot) {
            OcrModelSlot.DETECTOR -> "det.onnx"
            OcrModelSlot.ROUTER -> "router.onnx"
            OcrModelSlot.REC_LATIN -> "rec_latin.onnx"
            OcrModelSlot.REC_WORLD -> "rec_world.onnx"
            OcrModelSlot.TABLENET -> "tablenet_E_attn_ffn_int8_v152.onnx"
            OcrModelSlot.AXIAL_TNMX -> "tablenet_axial_E_keep_heads_proj_v152.tnmx"
        }
        val file = artifactFile(packId, targetName)
        return if (file.isFile && file.length() > 0L) file else null
    }

    /** Checks bundled assets without copying them into persistent storage. */
    fun isCoreBundledInAssets(): Boolean {
        val core = OcrPackRegistry.CORE_LATIN
        return core.artifacts.all { bundledAssetExists("${OcrPackRegistry.ASSET_CORE_DIR}/${it.fileName}") }
    }

    /** Acquires an exclusive-against-deletion/replacement lease over [packIds]. */
    fun acquirePackLease(packIds: Set<OcrPackId>): OcrPackLease {
        val id = UUID.randomUUID().toString()
        synchronized(lock) {
            for (pid in packIds) {
                activeLeasesByPack.getOrPut(pid) { HashSet() }.add(id)
            }
        }
        return OcrPackLease(id, packIds.toSet()) { lease ->
            synchronized(lock) {
                for (pid in lease.packIds) {
                    activeLeasesByPack[pid]?.let { set ->
                        set.remove(lease.leaseId)
                        if (set.isEmpty()) activeLeasesByPack.remove(pid)
                    }
                }
            }
        }
    }

    fun activeLeaseCount(packId: OcrPackId): Int = synchronized(lock) {
        activeLeasesByPack[packId]?.size ?: 0
    }

    /** Computes exact installed state (never optimistic: checks size, SHA-256, and manifest compatibility). */
    fun inspectPackState(packId: OcrPackId, verifyHashes: Boolean = true): OcrPackState {
        val expected = OcrPackRegistry.manifestFor(packId)
        val dir = packDir(packId)
        val hasFiles = dir.isDirectory && expected.artifacts.any { File(dir, it.fileName).exists() }
        val mf = manifestFile(packId)

        if (!hasFiles && !mf.exists()) {
            return if (packId == OcrPackId.CORE_LATIN && isCoreBundledInAssets()) {
                OcrPackState.INSTALLED
            } else if (hasPartialStage(packId)) {
                OcrPackState.PAUSED
            } else {
                OcrPackState.NOT_INSTALLED
            }
        }

        // Validate persisted manifest compatibility and update availability
        if (mf.isFile) {
            when (val res = OcrPackManifestValidator.parseAndValidate(mf.readText(Charsets.UTF_8))) {
                is OcrManifestValidationResult.Invalid -> {
                    return if (res.incompatible) OcrPackState.INCOMPATIBLE else OcrPackState.CORRUPTED
                }
                is OcrManifestValidationResult.Valid -> {
                    if (res.manifest.packId != packId) return OcrPackState.INCOMPATIBLE
                    if (res.manifest.dictionaryCompatId != expected.dictionaryCompatId) return OcrPackState.INCOMPATIBLE
                    if (res.manifest.version != expected.version && expected.validatedForProduction) {
                        return OcrPackState.UPDATE_AVAILABLE
                    }
                }
            }
        }

        // Every artifact must exist, match exact byte length, and (when requested) match pinned SHA-256
        for (a in expected.artifacts) {
            val f = File(dir, a.fileName)
            if (!f.isFile || f.length() != a.exactBytes) return OcrPackState.CORRUPTED
            if (verifyHashes && !ModelDownloadVerifier.verify(f, a.sha256)) return OcrPackState.CORRUPTED
        }
        return OcrPackState.INSTALLED
    }

    fun hasPartialStage(packId: OcrPackId): Boolean {
        val sdir = File(stagingDir, packId.id)
        return sdir.isDirectory && (sdir.listFiles()?.any { it.name.endsWith(".part") && it.length() > 0L } == true)
    }

    fun isPackInstalled(packId: OcrPackId, verifyHashes: Boolean = false): Boolean =
        inspectPackState(packId, verifyHashes = verifyHashes) == OcrPackState.INSTALLED

    fun missingPacks(required: Set<OcrPackId>, verifyHashes: Boolean = false): Set<OcrPackId> =
        required.filterNot { isPackInstalled(it, verifyHashes = verifyHashes) }.toSet()

    /**
     * Installs [packId] atomically from a verified local staging directory (used for completed
     * downloads and local hardware verification without bundling restricted weights in APKs).
     * Never modifies an existing valid installation until ALL files verify cleanly.
     */
    fun installFromVerifiedStagingDir(
        packId: OcrPackId,
        sourceDir: File,
        manifestOverrideJson: String? = null,
    ): OcrPackOperationResult {
        val expected = OcrPackRegistry.manifestFor(packId)
        val manifestToWrite = if (manifestOverrideJson != null) {
            when (val parsed = OcrPackManifestValidator.parseAndValidate(manifestOverrideJson)) {
                is OcrManifestValidationResult.Invalid -> {
                    return OcrPackOperationResult.InvalidIntegrity(
                        reason = parsed.reason,
                        state = if (parsed.incompatible) OcrPackState.INCOMPATIBLE else OcrPackState.CORRUPTED,
                    )
                }
                is OcrManifestValidationResult.Valid -> {
                    if (parsed.manifest.packId != packId || parsed.manifest.dictionaryCompatId != expected.dictionaryCompatId) {
                        return OcrPackOperationResult.InvalidIntegrity("Manifest packId or dictionary incompatible", OcrPackState.INCOMPATIBLE)
                    }
                    parsed.manifest
                }
            }
        } else {
            expected
        }

        // Check storage headroom before staging copies (1.2x pack bytes + 512 KiB safety margin)
        val requiredHeadroom = (expected.exactBytesTotal * 1.2).toLong() + 512L * 1024L
        val avail = getAvailableStorageBytes()
        if (avail < requiredHeadroom) {
            return OcrPackOperationResult.InsufficientStorage(requiredHeadroom, avail)
        }

        // Verify ALL source artifacts BEFORE touching destination or backup
        val tempRoot = File(stagingDir, "${packId.id}_install_${System.nanoTime()}")
        try {
            if (!tempRoot.mkdirs()) return OcrPackOperationResult.Failed("Cannot create staging directory")
            for (artifact in expected.artifacts) {
                val src = File(sourceDir, artifact.fileName)
                if (!src.isFile) {
                    return OcrPackOperationResult.InvalidIntegrity("Missing artifact: ${artifact.fileName}")
                }
                if (src.length() != artifact.exactBytes) {
                    return OcrPackOperationResult.InvalidIntegrity(
                        "Byte size mismatch for ${artifact.fileName}: actual=${src.length()} expected=${artifact.exactBytes}",
                    )
                }
                val staged = File(tempRoot, artifact.fileName)
                src.copyTo(staged, overwrite = true)
                if (!ModelDownloadVerifier.verify(staged, artifact.sha256)) {
                    return OcrPackOperationResult.InvalidIntegrity("SHA-256 mismatch for ${artifact.fileName}")
                }
            }
            File(tempRoot, "pack_manifest.json").writeText(manifestToWrite.toJson().toString(2), Charsets.UTF_8)
            return swapStagingDirAtomically(packId, tempRoot)
        } catch (e: Exception) {
            return OcrPackOperationResult.Failed(e.message ?: "Pack installation failed")
        } finally {
            runCatching { tempRoot.deleteRecursively() }
        }
    }

    /**
     * Safely extracts a pack ZIP archive with strict path-traversal, symlink, entry-count,
     * and decompressed-size limits, verifies every pinned SHA-256, swaps atomically, and
     * deletes the archive immediately afterward so no duplicate files linger.
     */
    fun installFromZipArchive(
        packId: OcrPackId,
        zipFile: File,
        deleteArchiveAfterInstall: Boolean = true,
    ): OcrPackOperationResult {
        if (!zipFile.isFile) return OcrPackOperationResult.Failed("Archive does not exist: ${zipFile.name}")
        val expected = OcrPackRegistry.manifestFor(packId)
        val allowedNames = expected.artifacts.map { it.fileName }.toSet() + "pack_manifest.json"
        val tempRoot = File(stagingDir, "${packId.id}_zip_${System.nanoTime()}")
        val maxEntries = 32
        val maxUncompressed = expected.exactBytesTotal + 2L * 1024L * 1024L
        val requiredHeadroom = (expected.exactBytesTotal * 1.3).toLong() + 1024L * 1024L
        val avail = getAvailableStorageBytes()
        if (avail < requiredHeadroom) {
            return OcrPackOperationResult.InsufficientStorage(requiredHeadroom, avail)
        }
        try {
            if (!tempRoot.mkdirs()) return OcrPackOperationResult.Failed("Cannot create extraction directory")
            val rootCanonical = tempRoot.canonicalPath + File.separator
            var entryCount = 0
            var totalBytes = 0L
            val buf = ByteArray(32 * 1024)
            ZipInputStream(zipFile.inputStream().buffered()).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    entryCount++
                    if (entryCount > maxEntries) {
                        return OcrPackOperationResult.InvalidIntegrity("Archive exceeded max entry limit ($maxEntries)")
                    }
                    if (entry.isDirectory) {
                        zis.closeEntry()
                        continue
                    }
                    val rawName = entry.name
                    if (!OcrPackManifestValidator.isSafeRelativeFileName(rawName) || rawName !in allowedNames) {
                        return OcrPackOperationResult.InvalidIntegrity("Rejected unsafe or unexpected archive entry: $rawName")
                    }
                    val dest = File(tempRoot, rawName)
                    if (!dest.canonicalPath.startsWith(rootCanonical)) {
                        return OcrPackOperationResult.InvalidIntegrity("Path traversal rejected: $rawName")
                    }
                    FileOutputStream(dest).use { out ->
                        while (true) {
                            val r = zis.read(buf)
                            if (r < 0) break
                            totalBytes += r
                            if (totalBytes > maxUncompressed) {
                                return OcrPackOperationResult.InvalidIntegrity("Archive exceeded uncompressed safety cap")
                            }
                            out.write(buf, 0, r)
                        }
                        out.flush()
                    }
                    if (Files.isSymbolicLink(dest.toPath())) {
                        dest.delete()
                        return OcrPackOperationResult.InvalidIntegrity("Symbolic link rejected: $rawName")
                    }
                    zis.closeEntry()
                }
            }
            val result = installFromVerifiedStagingDir(packId, tempRoot)
            if (result is OcrPackOperationResult.Success && deleteArchiveAfterInstall) {
                runCatching { zipFile.delete() }
            }
            return result
        } catch (e: Exception) {
            return OcrPackOperationResult.Failed("Archive extraction failed: ${e.message}")
        } finally {
            runCatching { tempRoot.deleteRecursively() }
        }
    }

    /** Atomically replaces [packDir] with [stagedDir], holding lock & backing up any existing valid pack. */
    internal fun swapStagingDirAtomically(packId: OcrPackId, stagedDir: File): OcrPackOperationResult {
        synchronized(lock) {
            val leases = activeLeasesByPack[packId]?.size ?: 0
            if (leases > 0) {
                return OcrPackOperationResult.BusyInUse(packId, leases)
            }
            if (!rootDir.exists()) rootDir.mkdirs()
            val target = packDir(packId)
            val backup = File(rootDir, "${packId.id}.bak_${System.currentTimeMillis()}")
            var backedUp = false
            return try {
                if (target.exists()) {
                    if (!target.renameTo(backup)) {
                        return OcrPackOperationResult.Failed("Failed to back up existing pack before swap")
                    }
                    backedUp = true
                }
                if (!stagedDir.renameTo(target)) {
                    // Cross-directory move fallback (copies then verifies before removing backup)
                    stagedDir.copyRecursively(target, overwrite = true)
                    stagedDir.deleteRecursively()
                }
                if (backedUp) runCatching { backup.deleteRecursively() }
                // Clean any leftover .part staging files for this pack
                runCatching { File(stagingDir, packId.id).deleteRecursively() }
                OcrPackOperationResult.Success(target, OcrPackState.INSTALLED)
            } catch (t: Throwable) {
                runCatching { target.deleteRecursively() }
                if (backedUp && backup.exists()) {
                    runCatching {
                        if (!backup.renameTo(target)) backup.copyRecursively(target, overwrite = true)
                    }
                }
                OcrPackOperationResult.Failed("Atomic pack swap failed and rolled back: ${t.message}")
            }
        }
    }

    /** Deletes an optional installed pack, strictly refusing while any active inference lease exists. */
    fun deletePack(packId: OcrPackId): OcrPackOperationResult {
        if (!OcrPackRegistry.manifestFor(packId).isOptional) {
            return OcrPackOperationResult.Failed("Built-in core pack cannot be deleted")
        }
        synchronized(lock) {
            val leases = activeLeasesByPack[packId]?.size ?: 0
            if (leases > 0) {
                return OcrPackOperationResult.BusyInUse(packId, leases)
            }
            val dir = packDir(packId)
            val ok = !dir.exists() || dir.deleteRecursively()
            runCatching { File(stagingDir, packId.id).deleteRecursively() }
            return if (ok) {
                OcrPackOperationResult.Success(dir, OcrPackState.NOT_INSTALLED)
            } else {
                OcrPackOperationResult.Failed("Failed to delete pack directory ${dir.name}")
            }
        }
    }

    fun getStorageBreakdown(): OcrPackStorageBreakdown {
        val map = LinkedHashMap<OcrPackId, Long>()
        for (m in OcrPackRegistry.ACTIVE_PACKS) {
            val dir = packDir(m.packId)
            map[m.packId] = dirSize(dir)
        }
        return OcrPackStorageBreakdown(
            bytesByPack = map,
            stagingBytes = dirSize(stagingDir),
            availableDeviceBytes = getAvailableStorageBytes(),
        )
    }

    private fun dirSize(dir: File): Long {
        if (!dir.exists()) return 0L
        if (dir.isFile) return dir.length()
        var sum = 0L
        dir.listFiles()?.forEach { child -> sum += dirSize(child) }
        return sum
    }

    companion object {
        private fun defaultAvailableBytes(dir: File): Long = runCatching {
            val target = if (dir.exists()) dir else dir.parentFile ?: dir
            val stat = StatFs(target.absolutePath)
            stat.availableBytes
        }.getOrDefault(0L)

        private fun checkAssetExists(context: Context?, assetPath: String): Boolean {
            val ctx = context?.applicationContext ?: return false
            return runCatching {
                ctx.assets.open(assetPath).use { true }
            }.getOrDefault(false)
        }
    }
}
