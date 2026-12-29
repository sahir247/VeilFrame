package com.veilframe.app.pdf

import android.content.Context
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Durable app-owned save ticket store surviving Activity recreation (S04/S05).
 * Files live under `cacheDir/vf_pending_saves/` with bounded expiry and strict
 * canonical containment checks.
 */
internal object PdfPendingSaveStore {
    private const val DIR_NAME = "vf_pending_saves"
    private const val EXPIRY_MS = 24L * 60L * 60L * 1000L
    private val lock = Any()
    private val inFlightIds = HashSet<String>()

    fun markInFlight(id: String) = synchronized(lock) { inFlightIds.add(id) }
    fun releaseInFlight(id: String) = synchronized(lock) { inFlightIds.remove(id) }

    internal data class Ticket(
        val id: String,
        val tool: String,
        val filePath: String,
        val displayName: String,
        val mimeType: String,
        val successMessage: String,
        val expectedBytes: Long,
        val expectedSha256Hex: String,
        val revision: Long,
        val createdAtMs: Long,
    )

    private fun dir(context: Context): File =
        File(context.applicationContext.cacheDir, DIR_NAME).apply { mkdirs() }

    private fun indexFile(context: Context): File = File(dir(context), "tickets.json")

    private fun isOwned(baseDir: File, path: String): Boolean {
        if (path.isBlank()) return false
        return runCatching {
            val base = baseDir.canonicalFile
            val target = File(path).canonicalFile
            target.parentFile == base && target.isFile
        }.getOrDefault(false)
    }

    private fun loadMapLocked(context: Context): Pair<MutableMap<String, Ticket>, Boolean> {
        val base = dir(context)
        val file = indexFile(context)
        val out = LinkedHashMap<String, Ticket>()
        if (!file.exists()) return out to false
        var dirty = false
        val now = System.currentTimeMillis()
        val raw = runCatching {
            AtomicFile(file).openRead().bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrNull() ?: return out to false
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return out to false
        val keys = root.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val obj = root.optJSONObject(key) ?: run { dirty = true; continue }
            val created = obj.optLong("createdAtMs", 0L)
            val path = obj.optString("filePath", "")
            val id = obj.optString("id", key)
            if (id !in inFlightIds && (now - created > EXPIRY_MS || !isOwned(base, path))) {
                runCatching {
                    val candidate = File(path)
                    if (candidate.canonicalFile.parentFile == base.canonicalFile) candidate.delete()
                }
                dirty = true
                continue
            }
            out[key] = Ticket(
                id = id,
                tool = obj.optString("tool", ""),
                filePath = path,
                displayName = obj.optString("displayName", "output.pdf"),
                mimeType = obj.optString("mimeType", "application/pdf"),
                successMessage = obj.optString("successMessage", "Saved"),
                expectedBytes = obj.optLong("expectedBytes", 0L),
                expectedSha256Hex = obj.optString("expectedSha256Hex", ""),
                revision = obj.optLong("revision", 0L),
                createdAtMs = created,
            )
        }
        return out to dirty
    }

    private fun saveMapLocked(context: Context, map: Map<String, Ticket>) {
        val root = JSONObject()
        for ((k, t) in map) {
            root.put(
                k,
                JSONObject().apply {
                    put("id", t.id)
                    put("tool", t.tool)
                    put("filePath", t.filePath)
                    put("displayName", t.displayName)
                    put("mimeType", t.mimeType)
                    put("successMessage", t.successMessage)
                    put("expectedBytes", t.expectedBytes)
                    put("expectedSha256Hex", t.expectedSha256Hex)
                    put("revision", t.revision)
                    put("createdAtMs", t.createdAtMs)
                },
            )
        }
        val af = AtomicFile(indexFile(context))
        val out = af.startWrite()
        try {
            out.write(root.toString().toByteArray(Charsets.UTF_8))
            af.finishWrite(out)
        } catch (t: Throwable) {
            af.failWrite(out)
            throw t
        }
    }

    fun pruneExpired(context: Context) = synchronized(lock) {
        val (map, dirty) = loadMapLocked(context)
        if (dirty) saveMapLocked(context, map)
        val referenced = map.values.mapNotNull { runCatching { File(it.filePath).canonicalPath }.getOrNull() }.toSet()
        val base = dir(context)
        val now = System.currentTimeMillis()
        base.listFiles()?.forEach { f ->
            if (f.name == "tickets.json" || f.name == "tickets.json.bak" || f.name == "tickets.json.new") return@forEach
            val canon = runCatching { f.canonicalPath }.getOrNull() ?: return@forEach
            if (canon !in referenced && now - f.lastModified() > 60_000L) {
                runCatching { f.delete() }
            }
        }
    }

    fun stageFile(
        context: Context,
        tool: String,
        sourceFile: File,
        displayName: String,
        mimeType: String,
        successMessage: String,
        revision: Long = 0L,
    ): Ticket = synchronized(lock) {
        val base = dir(context)
        val id = UUID.randomUUID().toString()
        val staged = File(base, "${tool}_${id}.bin")
        sourceFile.copyTo(staged, overwrite = true)
        sourceFile.delete()
        val (len, digest) = PdfFileExport.digestFile(staged)
        val hex = digest.joinToString("") { "%02x".format(it) }
        val ticket = Ticket(
            id = id,
            tool = tool,
            filePath = staged.absolutePath,
            displayName = displayName,
            mimeType = mimeType,
            successMessage = successMessage,
            expectedBytes = len,
            expectedSha256Hex = hex,
            revision = revision,
            createdAtMs = System.currentTimeMillis(),
        )
        val (map, _) = loadMapLocked(context)
        // A-P1-8: Never delete an in-flight ticket's staged file while writeAndVerify is reading it.
        val previous = map.values.filter { it.tool == tool && it.id !in inFlightIds }.map { it.id }
        for (oldId in previous) {
            map.remove(oldId)?.let { old -> runCatching { File(old.filePath).delete() } }
        }
        map[id] = ticket
        saveMapLocked(context, map)
        ticket
    }

    fun stageBytes(
        context: Context,
        tool: String,
        bytes: ByteArray,
        displayName: String,
        mimeType: String,
        successMessage: String,
        revision: Long = 0L,
    ): Ticket {
        val temp = File.createTempFile("vf_stage_", ".bin", dir(context))
        try {
            temp.writeBytes(bytes)
            return stageFile(context, tool, temp, displayName, mimeType, successMessage, revision)
        } catch (t: Throwable) {
            temp.delete()
            throw t
        }
    }

    fun peek(context: Context, id: String): Ticket? = synchronized(lock) {
        val (map, dirty) = loadMapLocked(context)
        if (dirty) saveMapLocked(context, map)
        map[id]
    }

    fun latestForTool(context: Context, tool: String): Ticket? = synchronized(lock) {
        val (map, dirty) = loadMapLocked(context)
        if (dirty) saveMapLocked(context, map)
        map.values.lastOrNull { it.tool == tool }
    }

    fun verifyStagedFile(ticket: Ticket): Boolean {
        val file = File(ticket.filePath)
        if (!file.isFile || file.length() <= 0L) return false
        if (ticket.expectedBytes > 0L && file.length() != ticket.expectedBytes) return false
        if (ticket.expectedSha256Hex.isNotBlank()) {
            val (_, digest) = runCatching { PdfFileExport.digestFile(file) }.getOrNull() ?: return false
            val hex = digest.joinToString("") { "%02x".format(it) }
            if (!hex.equals(ticket.expectedSha256Hex, ignoreCase = true)) return false
        }
        return true
    }

    fun consume(context: Context, id: String, deleteFile: Boolean = false): Ticket? = synchronized(lock) {
        val (map, dirty) = loadMapLocked(context)
        val ticket = map.remove(id)
        if (ticket != null || dirty) saveMapLocked(context, map)
        if (deleteFile && ticket != null) {
            runCatching { File(ticket.filePath).delete() }
        }
        ticket
    }

    fun removeByTool(context: Context, tool: String, deleteFile: Boolean = true) = synchronized(lock) {
        val (map, dirty) = loadMapLocked(context)
        val ids = map.values.filter { it.tool == tool }.map { it.id }
        for (id in ids) {
            val ticket = map.remove(id)
            if (deleteFile && ticket != null) {
                runCatching { File(ticket.filePath).delete() }
            }
        }
        if (ids.isNotEmpty() || dirty) saveMapLocked(context, map)
    }
}
