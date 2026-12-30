package com.veilframe.app.ocr.packs

import android.content.Context
import android.os.StatFs
import com.veilframe.app.ocr.OcrModelSlot
import com.veilframe.app.upscale.download.ModelDownloadVerifier
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.zip.ZipInputStream
import org.json.JSONObject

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

/** Immutable pointer snapshot binding metadata, charset, and weights to one active generation. */
data class OcrPackGenerationSnapshot(
    val packId: OcrPackId,
    val generationId: String,
    val generationDir: File,
    val version: String,
)

/**
 * Persistent storage, integrity verification, safe archive extraction, atomic versioned
 * generation switching, bundled APK asset materialization, and active-lease protection
 * for modular OCRia-nano-v1.5.2 model packs.
 *
 * Layout per pack (new installs):
 * ```
 * ocria_packs/<packId>/
 *   active_manifest.json          <- atomically replaced pointer
 *   versions/<ver>_<genId>/       <- immutable verified files + pack_manifest.json
 * ```
 * Legacy flat `ocria_packs/<packId>/<file>` layouts remain readable for migration safety.
 */
class OcrPackRepository(
    private val context: Context? = null,
    val rootDir: File = File(requireNotNull(context).applicationContext.filesDir, "ocria_packs"),
    private val availableBytesProvider: () -> Long = { defaultAvailableBytes(rootDir) },
    private val bundledAssetExists: (String) -> Boolean = { rel -> checkAssetExists(context, rel) },
    private val bundledAssetOpener: (String) -> InputStream? = { rel -> openAssetStream(context, rel) },
) {
    private val lock = Any()
    private val activeLeasesByPack = HashMap<OcrPackId, MutableSet<String>>()

    init {
        runCatching { recoverInterruptedUpdates() }
    }

    val packsDir: File get() = rootDir
    val stagingDir: File get() = File(rootDir, "_staging")

    fun packDir(packId: OcrPackId): File = File(rootDir, packId.id)
    fun versionsDir(packId: OcrPackId): File = File(packDir(packId), "versions")
    fun activePointerFile(packId: OcrPackId): File = File(packDir(packId), ACTIVE_POINTER_NAME)

    /** Resolves the immutable active generation directory if present, else legacy flat [packDir]. */
    fun activeDir(packId: OcrPackId): File = synchronized(lock) {
        readActivePointerLocked(packId)?.generationDir ?: packDir(packId)
    }

    fun resolveGenerationSnapshot(packId: OcrPackId): OcrPackGenerationSnapshot? {
        if (packId == OcrPackId.CORE_LATIN && isCoreBundledInAssets()) {
            val active = synchronized(lock) { readActivePointerLocked(packId) }
            if (active == null) {
                materializeBundledCoreAssetsIfNeeded()
            }
        }
        return synchronized(lock) {
            readActivePointerLocked(packId) ?: run {
                val legacy = packDir(packId)
                val mf = File(legacy, "pack_manifest.json")
                if (legacy.isDirectory && OcrPackRegistry.manifestFor(packId).artifacts.all { File(legacy, it.fileName).let { f -> f.isFile && f.length() > 0L } }) {
                    val ver = if (mf.isFile) runCatching { JSONObject(mf.readText(Charsets.UTF_8)).optString("version", "legacy") }.getOrDefault("legacy") else "legacy"
                    OcrPackGenerationSnapshot(packId, "legacy_${legacy.lastModified()}", legacy, ver)
                } else {
                    null
                }
            }
        }
    }

    fun artifactFile(packId: OcrPackId, fileName: String): File {
        require(OcrPackManifestValidator.isSafeRelativeFileName(fileName)) { "Unsafe filename: $fileName" }
        val active = activeDir(packId)
        val inActive = File(active, fileName)
        if (inActive.isFile && inActive.length() > 0L) return inActive
        if (packId == OcrPackId.CORE_LATIN && isCoreBundledInAssets()) {
            if (materializeBundledCoreAssetsIfNeeded() is OcrPackOperationResult.Success) {
                return File(activeDir(packId), fileName)
            }
        }
        return inActive
    }

    fun manifestFile(packId: OcrPackId): File = File(activeDir(packId), "pack_manifest.json")
    fun partFile(packId: OcrPackId, fileName: String): File {
        require(OcrPackManifestValidator.isSafeRelativeFileName(fileName)) { "Unsafe filename: $fileName" }
        return File(File(stagingDir, packId.id), "$fileName.part")
    }

    fun getAvailableStorageBytes(): Long = availableBytesProvider().coerceAtLeast(0L)

    /** Resolves which pack owns a specific [OcrModelSlot]. */
    fun packIdForSlot(slot: OcrModelSlot): OcrPackId = when (slot) {
        OcrModelSlot.DETECTOR, OcrModelSlot.ROUTER, OcrModelSlot.REC_LATIN -> OcrPackId.CORE_LATIN
        OcrModelSlot.REC_WORLD -> OcrPackId.LANG_WORLD
        OcrModelSlot.REC_CJK -> OcrPackId.LANG_CJK
        OcrModelSlot.REC_RTL -> OcrPackId.LANG_RTL
        OcrModelSlot.TABLENET, OcrModelSlot.AXIAL_TNMX -> OcrPackId.DOC_INTELLIGENCE
    }

    /**
     * Resolves the exact verified file path for [slot] across immutable pack generations or
     * atomically materialized APK assets (`CORE_LATIN`). Returns null when unavailable.
     */
    fun resolveSlotFile(slot: OcrModelSlot): File? {
        val packId = packIdForSlot(slot)
        val targetName = when (slot) {
            OcrModelSlot.DETECTOR -> "det.onnx"
            OcrModelSlot.ROUTER -> "router.onnx"
            OcrModelSlot.REC_LATIN -> "rec_latin.onnx"
            OcrModelSlot.REC_WORLD -> "rec_world.onnx"
            OcrModelSlot.REC_CJK -> "rec_cjk.onnx"
            OcrModelSlot.REC_RTL -> "rec_rtl.onnx"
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

    /**
     * Atomically materializes bundled `core_latin` APK assets (if not yet active) BEFORE any
     * read lease is taken, preventing self-deadlock (`BusyInUse`) on fresh installs.
     * Serializes concurrent first calls with [materializationLock].
     */
    private val materializationLock = Any()

    fun materializeBundledCoreAssetsIfNeeded(): OcrPackOperationResult = synchronized(materializationLock) {
        if (!isCoreBundledInAssets()) {
            return OcrPackOperationResult.Failed("Bundled core_latin APK assets are absent")
        }
        synchronized(lock) {
            val active = readActivePointerLocked(OcrPackId.CORE_LATIN)
            if (active != null && active.version == OcrPackRegistry.CORE_LATIN.version) {
                val allOk = OcrPackRegistry.CORE_LATIN.artifacts.all {
                    val f = File(active.generationDir, it.fileName)
                    f.isFile && f.length() == it.exactBytes
                }
                if (allOk) return OcrPackOperationResult.Success(active.generationDir, OcrPackState.INSTALLED)
            }
        }
        val core = OcrPackRegistry.CORE_LATIN
        val requiredHeadroom = (core.exactBytesTotal * 1.2).toLong() + 512L * 1024L
        val avail = getAvailableStorageBytes()
        if (avail < requiredHeadroom) {
            return OcrPackOperationResult.InsufficientStorage(requiredHeadroom, avail)
        }
        val tempRoot = File(stagingDir, "core_latin_assets_${System.nanoTime()}")
        try {
            if (!tempRoot.mkdirs()) return OcrPackOperationResult.Failed("Cannot create core asset staging dir")
            for (artifact in core.artifacts) {
                val rel = "${OcrPackRegistry.ASSET_CORE_DIR}/${artifact.fileName}"
                val stream = bundledAssetOpener(rel)
                    ?: return OcrPackOperationResult.InvalidIntegrity("Missing bundled asset: $rel")
                val dest = File(tempRoot, artifact.fileName)
                stream.use { input ->
                    FileOutputStream(dest).use { out ->
                        input.copyTo(out)
                        out.flush()
                        out.fd.sync()
                    }
                }
                if (dest.length() != artifact.exactBytes) {
                    return OcrPackOperationResult.InvalidIntegrity("Bundled asset size mismatch: ${artifact.fileName}")
                }
                if (!ModelDownloadVerifier.verify(dest, artifact.sha256)) {
                    return OcrPackOperationResult.InvalidIntegrity("Bundled asset SHA-256 mismatch: ${artifact.fileName}")
                }
            }
            File(tempRoot, "pack_manifest.json").writeText(core.toJson().toString(2), Charsets.UTF_8)
            swapStagingDirAtomically(OcrPackId.CORE_LATIN, tempRoot)
        } catch (e: Exception) {
            OcrPackOperationResult.Failed("Failed materializing core_latin assets: ${e.message}")
        } finally {
            runCatching { tempRoot.deleteRecursively() }
        }
    }

    /**
     * Atomically resolves + leases active immutable generations AFTER materializing any bundled
     * assets so callers never hold a read lease while first-launch asset extraction runs.
     * Every file read for the inference pass should come from [snapshot.generationDir].
     */
    fun acquireGenerationSnapshots(packIds: Set<OcrPackId>): Pair<Map<OcrPackId, OcrPackGenerationSnapshot>, OcrPackLease> {
        if (OcrPackId.CORE_LATIN in packIds && isCoreBundledInAssets()) {
            val mat = materializeBundledCoreAssetsIfNeeded()
            if (mat !is OcrPackOperationResult.Success) {
                throw IllegalStateException("Bundled core_latin materialization failed: $mat")
            }
        }
        val leaseId = UUID.randomUUID().toString()
        val snapshots = LinkedHashMap<OcrPackId, OcrPackGenerationSnapshot>()
        val leasedIds = LinkedHashSet<OcrPackId>()
        synchronized(lock) {
            for (pid in packIds) {
                val snap = readActivePointerLocked(pid) ?: run {
                    val legacy = packDir(pid)
                    val expected = OcrPackRegistry.manifestFor(pid)
                    val ok = legacy.isDirectory && expected.artifacts.all {
                        File(legacy, it.fileName).let { f -> f.isFile && f.length() == it.exactBytes }
                    }
                    if (ok) {
                        val mf = File(legacy, "pack_manifest.json")
                        val ver = if (mf.isFile) runCatching { JSONObject(mf.readText(Charsets.UTF_8)).optString("version", "legacy") }.getOrDefault("legacy") else "legacy"
                        OcrPackGenerationSnapshot(pid, "legacy_${legacy.lastModified()}", legacy, ver)
                    } else null
                }
                if (snap != null) {
                    snapshots[pid] = snap
                    leasedIds += pid
                    activeLeasesByPack.getOrPut(pid) { HashSet() }.add(leaseId)
                }
            }
        }
        val lease = OcrPackLease(leaseId, leasedIds) { released ->
            synchronized(lock) {
                for (pid in released.packIds) {
                    activeLeasesByPack[pid]?.let { set ->
                        set.remove(released.leaseId)
                        if (set.isEmpty()) activeLeasesByPack.remove(pid)
                    }
                }
            }
        }
        return snapshots to lease
    }

    /** Reads [fileName] strictly from a leased immutable [snapshot] without touching global state. */
    fun artifactFileInSnapshot(snapshot: OcrPackGenerationSnapshot, fileName: String): File? {
        require(OcrPackManifestValidator.isSafeRelativeFileName(fileName)) { "Unsafe filename: $fileName" }
        val f = File(snapshot.generationDir, fileName)
        return if (f.isFile && f.length() > 0L) f else null
    }

    /**
     * Recovers interrupted installs/updates safely on startup:
     * - removes orphaned `active_manifest.json.tmp`
     * - removes leftover `_install_`, `_zip_`, `_assets_`, `.bak_` temp dirs
     * - deletes unreferenced `versions/<id>` dirs ONLY when `active_manifest.json` parses cleanly
     *   and points to a valid existing generation directory (never wipes generations on corrupt/missing pointer!)
     * - preserves `staging/<packId>/<file>.part` resumable downloads untouched
     */
    fun recoverInterruptedUpdates() {
        synchronized(lock) {
            if (!rootDir.isDirectory) return
            rootDir.listFiles()?.forEach { child ->
                if (child.name.contains(".bak_")) runCatching { child.deleteRecursively() }
            }
            if (stagingDir.isDirectory) {
                stagingDir.listFiles()?.forEach { child ->
                    val n = child.name
                    if (n.contains("_install_") || n.contains("_zip_") || n.contains("_assets_")) {
                        runCatching { child.deleteRecursively() }
                    }
                }
            }
            for (packId in OcrPackId.entries) {
                val pDir = packDir(packId)
                if (!pDir.isDirectory) continue
                File(pDir, "$ACTIVE_POINTER_NAME.tmp").takeIf { it.exists() }?.delete()
                val activeSnap = readActivePointerLocked(packId) ?: continue
                // Only prune old generations when we hold a verified valid active pointer.
                val vDir = versionsDir(packId)
                if (vDir.isDirectory && activeLeasesByPack[packId].isNullOrEmpty()) {
                    vDir.listFiles()?.forEach { gen ->
                        if (gen.isDirectory && gen.name != activeSnap.generationId) {
                            runCatching { gen.deleteRecursively() }
                        }
                    }
                }
            }
        }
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
        val dir = activeDir(packId)
        val hasFiles = dir.isDirectory && expected.artifacts.any { File(dir, it.fileName).exists() }
        val mf = File(dir, "pack_manifest.json")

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
        var isUpdateAvailable = false
        if (mf.isFile) {
            val mfText = runCatching { mf.readText(Charsets.UTF_8) }.getOrNull()
                ?: return OcrPackState.CORRUPTED
            when (val res = OcrPackManifestValidator.parseAndValidate(mfText)) {
                is OcrManifestValidationResult.Invalid -> {
                    return if (res.incompatible) OcrPackState.INCOMPATIBLE else OcrPackState.CORRUPTED
                }
                is OcrManifestValidationResult.Valid -> {
                    if (res.manifest.packId != packId) return OcrPackState.INCOMPATIBLE
                    if (res.manifest.dictionaryCompatId != expected.dictionaryCompatId) return OcrPackState.INCOMPATIBLE
                    if (res.manifest.version != expected.version && expected.validatedForProduction) {
                        isUpdateAvailable = true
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
        return if (isUpdateAvailable) OcrPackState.UPDATE_AVAILABLE else OcrPackState.INSTALLED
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
                    val expectedByName = expected.artifacts.associateBy { it.fileName }
                    val actualByName = parsed.manifest.artifacts.associateBy { it.fileName }
                    if (actualByName.keys != expectedByName.keys ||
                        expectedByName.any { (k, exp) ->
                            val got = actualByName[k]
                            got == null || got.exactBytes != exp.exactBytes || !got.sha256.equals(exp.sha256, ignoreCase = true)
                        }
                    ) {
                        return OcrPackOperationResult.InvalidIntegrity("Manifest artifact hashes or sizes do not match pinned pack", OcrPackState.INCOMPATIBLE)
                    }
                    parsed.manifest
                }
            }
        } else {
            expected
        }

        // Fail fast if pack is actively leased before copying staged payloads.
        synchronized(lock) {
            val leases = activeLeasesByPack[packId]?.size ?: 0
            if (leases > 0) return OcrPackOperationResult.BusyInUse(packId, leases)
        }

        // Check storage headroom before staging copies (1.2x pack bytes + 512 KiB safety margin)
        val requiredHeadroom = (expected.exactBytesTotal * 1.2).toLong() + 512L * 1024L
        val avail = getAvailableStorageBytes()
        if (avail < requiredHeadroom) {
            return OcrPackOperationResult.InsufficientStorage(requiredHeadroom, avail)
        }

        // Verify ALL source artifacts BEFORE touching destination or backup
        val tempRoot = File(stagingDir, "${packId.id}_install_${UUID.randomUUID()}")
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
                src.inputStream().use { input ->
                    FileOutputStream(staged).use { out ->
                        input.copyTo(out)
                        out.flush()
                        out.fd.sync()
                    }
                }
                if (!ModelDownloadVerifier.verify(staged, artifact.sha256)) {
                    return OcrPackOperationResult.InvalidIntegrity("SHA-256 mismatch for ${artifact.fileName}")
                }
            }
            val manifestFile = File(tempRoot, "pack_manifest.json")
            FileOutputStream(manifestFile).use { out ->
                out.write(manifestToWrite.toJson().toString(2).toByteArray(Charsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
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
        val tempRoot = File(stagingDir, "${packId.id}_zip_${UUID.randomUUID()}")
        val maxEntries = 32
        val maxUncompressed = expected.exactBytesTotal + 2L * 1024L * 1024L
        // Extraction (1x) + verified generation copy (1x) + prior generation during switch (1x).
        val requiredHeadroom = (expected.exactBytesTotal * 3L) + 1024L * 1024L
        val avail = getAvailableStorageBytes()
        if (avail < requiredHeadroom) {
            return OcrPackOperationResult.InsufficientStorage(requiredHeadroom, avail)
        }
        try {
            if (!tempRoot.mkdirs()) return OcrPackOperationResult.Failed("Cannot create extraction directory")
            val rootCanonical = tempRoot.canonicalPath + File.separator
            var entryCount = 0
            var totalBytes = 0L
            val seenNames = HashSet<String>()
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
                    if (!seenNames.add(rawName)) {
                        return OcrPackOperationResult.InvalidIntegrity("Duplicate archive entry rejected: $rawName")
                    }
                    val dest = File(tempRoot, rawName)
                    if (Files.isSymbolicLink(dest.toPath()) || !dest.canonicalPath.startsWith(rootCanonical)) {
                        return OcrPackOperationResult.InvalidIntegrity("Path traversal or symlink rejected: $rawName")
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
                        out.fd.sync()
                    }
                    zis.closeEntry()
                }
            }
            val manifestOverride = File(tempRoot, "pack_manifest.json")
                .takeIf { it.isFile }
                ?.readText(Charsets.UTF_8)
            val result = installFromVerifiedStagingDir(packId, tempRoot, manifestOverrideJson = manifestOverride)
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

    /**
     * Atomically promotes [stagedDir] into an immutable `versions/<ver>_<genId>/` generation
     * and atomically swaps `active_manifest.json` via `fsync` + `ATOMIC_MOVE` (`renameTo` fallback).
     * Never falls back to non-atomic `copyRecursively(overwrite = true)`.
     */
    internal fun swapStagingDirAtomically(packId: OcrPackId, stagedDir: File): OcrPackOperationResult {
        synchronized(lock) {
            val leases = activeLeasesByPack[packId]?.size ?: 0
            if (leases > 0) {
                return OcrPackOperationResult.BusyInUse(packId, leases)
            }
            if (!rootDir.exists() && !rootDir.mkdirs()) {
                return OcrPackOperationResult.Failed("Cannot create pack root directory")
            }
            val pDir = packDir(packId).apply { mkdirs() }
            val vDir = versionsDir(packId).apply { mkdirs() }
            val manifestObj = File(stagedDir, "pack_manifest.json")
                .takeIf { it.isFile }
                ?.let { runCatching { JSONObject(it.readText(Charsets.UTF_8)) }.getOrNull() }
                ?: OcrPackRegistry.manifestFor(packId).toJson()
            val ver = manifestObj.optString("version", OcrPackRegistry.manifestFor(packId).version)
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
            val genId = "${ver}_${UUID.randomUUID().toString().take(8)}"
            val targetGenDir = File(vDir, genId)
            val prevActive = readActivePointerLocked(packId)
            val pointerFile = activePointerFile(packId)
            val tmpPointer = File(pDir, "$ACTIVE_POINTER_NAME.tmp")

            return try {
                // Strict atomic directory rename into immutable generation slot (same filesystem).
                if (!stagedDir.renameTo(targetGenDir)) {
                    return OcrPackOperationResult.Failed("Atomic generation move failed (non-atomic copy disabled)")
                }
                val ptrJson = JSONObject().apply {
                    put("packId", packId.id)
                    put("version", ver)
                    put("generationDir", genId)
                    put("activatedAtMs", System.currentTimeMillis())
                }.toString(2)
                FileOutputStream(tmpPointer).use { out ->
                    out.write(ptrJson.toByteArray(Charsets.UTF_8))
                    out.flush()
                    out.fd.sync()
                }
                try {
                    Files.move(
                        tmpPointer.toPath(),
                        pointerFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE,
                    )
                } catch (_: Exception) {
                    if (!tmpPointer.renameTo(pointerFile)) {
                        runCatching { tmpPointer.delete() }
                        runCatching { targetGenDir.deleteRecursively() }
                        return OcrPackOperationResult.Failed("Atomic active_manifest.json switch failed")
                    }
                }
                // Retire superseded immutable generation only after pointer switch succeeded.
                if (prevActive != null && prevActive.generationId != genId && prevActive.generationDir.parentFile == vDir) {
                    runCatching { prevActive.generationDir.deleteRecursively() }
                }
                runCatching { File(stagingDir, packId.id).deleteRecursively() }
                OcrPackOperationResult.Success(targetGenDir, OcrPackState.INSTALLED)
            } catch (e: Exception) {
                runCatching { tmpPointer.delete() }
                if (targetGenDir.exists() && readActivePointerLocked(packId)?.generationId != genId) {
                    runCatching { targetGenDir.deleteRecursively() }
                }
                OcrPackOperationResult.Failed("Atomic versioned pack activation failed: ${e.message}")
            }
        }
    }

    private fun readActivePointerLocked(packId: OcrPackId): OcrPackGenerationSnapshot? {
        val ptr = activePointerFile(packId)
        if (!ptr.isFile) return null
        return runCatching {
            val obj = JSONObject(ptr.readText(Charsets.UTF_8))
            val genName = obj.getString("generationDir")
            if (!OcrPackManifestValidator.isSafeRelativeFileName(genName)) return null
            val genDir = File(versionsDir(packId), genName)
            if (!genDir.isDirectory) return null
            OcrPackGenerationSnapshot(
                packId = packId,
                generationId = genName,
                generationDir = genDir,
                version = obj.optString("version", ""),
            )
        }.getOrNull()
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
        private const val ACTIVE_POINTER_NAME = "active_manifest.json"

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

        private fun openAssetStream(context: Context?, assetPath: String): InputStream? {
            val ctx = context?.applicationContext ?: return null
            return runCatching { ctx.assets.open(assetPath) }.getOrNull()
        }
    }
}
