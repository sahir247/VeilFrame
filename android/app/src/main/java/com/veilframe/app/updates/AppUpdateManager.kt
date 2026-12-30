package com.veilframe.app.updates

import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import com.veilframe.app.R
import com.veilframe.app.databinding.ActivityMainBinding
import com.veilframe.app.storage.SafStorageManager
import com.veilframe.app.ui.compose.components.showVfConfirmDialog
import com.veilframe.app.ui.compose.components.showVfDownloadProgressDialog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import androidx.core.net.toUri

/**
 * Built-in GitHub Releases In-App Update Engine.
 * Features:
 * - Monotonic integer versionCode bounds checking
 * - Pinned HTTPS origins only
 * - Zero-bypass mandatory SHA-256 validation (via update.json or SHA256SUMS.txt)
 * - Atomic staging download
 * - Preflight storage space check
 * - Publisher certificate identity verification
 * - Lifecycle & concurrency safety
 */
class AppUpdateManager(
    private val activity: AppCompatActivity,
    private val binding: ActivityMainBinding,
    private val safStorageManager: SafStorageManager,
    private val scope: CoroutineScope,
    private val onLog: (String) -> Unit
) {
    sealed class ManifestSignatureStatus {
        object Absent : ManifestSignatureStatus()
        object Valid : ManifestSignatureStatus()
        object Invalid : ManifestSignatureStatus()
    }

    companion object {
        private const val PREFS_NAME = "veilframe_prefs"
        // VeilFrame official production APK release signing certificate fingerprint (SHA-256)
        const val PINNED_PRODUCTION_CERT_SHA256 = "76b85fb2b3341846bcaba14183ef8490785be4401f1243319f04f0d11530cea3"
        // VeilFrame Curve25519 Ed25519 SPKI public key for offline update.json & provenance manifest verification
        const val EMBEDDED_MANIFEST_ED25519_PUBLIC_KEY = "MCowBQYDK2VwAyEATiDeFdm/Hp36/RYZbg48Dp16PPBoIpXohXdK0SCw1U0="

        /**
         * Validates that [publicKeyX509] is a mathematically valid on-curve Ed25519 SPKI public key.
         */
        fun isValidEd25519PublicKey(publicKeyX509: ByteArray): Boolean {
            if (publicKeyX509.size < 44) return false
            return try {
                val parsed = org.bouncycastle.crypto.util.PublicKeyFactory.createKey(publicKeyX509)
                parsed is org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
            } catch (_: Exception) {
                false
            }
        }

        fun isEmbeddedSigningKeyProvisioned(): Boolean = try {
            isValidEd25519PublicKey(decodeBase64(EMBEDDED_MANIFEST_ED25519_PUBLIC_KEY))
        } catch (_: Exception) {
            false
        }

        fun sanitizeApkFilename(rawName: String): String {
            val clean = File(rawName).name.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            return if (clean.endsWith(".apk", ignoreCase = true) && !clean.contains("..")) clean else "VeilFrame-update.apk"
        }

        /**
         * Validates that update URLs belong strictly to HTTPS GitHub domains and are pinned
         * to the sahir247/VeilFrame repository (or GitHub's authenticated release asset CDN).
         */
        fun isAllowedUpdateUrl(urlString: String): Boolean {
            val url = try { URL(urlString) } catch (_: Exception) { return false }
            if (!url.protocol.equals("https", ignoreCase = true)) {
                return false
            }
            if (url.port != -1 && url.port != 443) return false
            if (url.userInfo != null) return false
            val host = url.host.lowercase(Locale.ROOT)
            // Allow GitHub release asset CDN domains
            if (host == "objects.githubusercontent.com" ||
                host == "release-assets.githubusercontent.com" ||
                host == "github-releases.githubusercontent.com" ||
                (host.endsWith(".githubusercontent.com") && host != "raw.githubusercontent.com" && host != "gist.githubusercontent.com")) {
                return true
            }
            val path = url.path
            val isVeilFrameRepo = path.startsWith("/sahir247/VeilFrame/", ignoreCase = true) ||
                                  path.startsWith("/repos/sahir247/VeilFrame/", ignoreCase = true)
            if (!isVeilFrameRepo) return false

            return host == "raw.githubusercontent.com" ||
                   host == "api.github.com" ||
                   host == "github.com"
        }

        /**
         * Produces canonical UTF-8 JSON bytes excluding the top-level "signature" property for deterministic signature verification.
         * Recursively processes nested objects (lexicographically sorted keys), arrays, strings with standard escaping,
         * numbers, booleans, and nulls with normalized whitespace.
         */
        fun canonicalizeJsonForSigning(json: JSONObject): ByteArray {
            return canonicalJsonObject(json, isRoot = true).toByteArray(Charsets.UTF_8)
        }

        /**
         * Quotes a JSON string matching Python `json.dumps(s, ensure_ascii=False)` byte-for-byte.
         * Never delegates to `org.json.JSONObject.quote(...)` because Android libcore's
         * `JSONStringer` escapes '/' as '\/', which breaks Ed25519 signature verification on device
         * while passing JVM tests backed by `org.json:json`.
         */
        internal fun quoteCanonicalJsonString(value: String): String {
            val sb = StringBuilder(value.length + 2)
            sb.append('"')
            for (ch in value) {
                when (ch) {
                    '"' -> sb.append("\\\"")
                    '\\' -> sb.append("\\\\")
                    '\b' -> sb.append("\\b")
                    '\u000C' -> sb.append("\\f")
                    '\n' -> sb.append("\\n")
                    '\r' -> sb.append("\\r")
                    '\t' -> sb.append("\\t")
                    else -> if (ch.code < 0x20) {
                        sb.append("\\u")
                        sb.append(String.format(Locale.ROOT, "%04x", ch.code))
                    } else {
                        sb.append(ch)
                    }
                }
            }
            sb.append('"')
            return sb.toString()
        }

        private fun canonicalJsonObject(obj: JSONObject, isRoot: Boolean): String {
            val sortedKeys = obj.keys().asSequence()
                .filter { !isRoot || it != "signature" }
                .sorted()
                .toList()
            val sb = StringBuilder("{")
            sortedKeys.forEachIndexed { index, key ->
                if (index > 0) sb.append(",")
                sb.append(quoteCanonicalJsonString(key)).append(":")
                val value = if (obj.isNull(key)) null else obj.opt(key)
                sb.append(canonicalJsonValue(value))
            }
            sb.append("}")
            return sb.toString()
        }

        private fun canonicalJsonValue(value: Any?): String {
            return when (value) {
                null, JSONObject.NULL -> "null"
                is JSONObject -> canonicalJsonObject(value, isRoot = false)
                is org.json.JSONArray -> {
                    val sb = StringBuilder("[")
                    for (i in 0 until value.length()) {
                        if (i > 0) sb.append(",")
                        val item = if (value.isNull(i)) null else value.opt(i)
                        sb.append(canonicalJsonValue(item))
                    }
                    sb.append("]").toString()
                }
                is String -> quoteCanonicalJsonString(value)
                is Boolean -> if (value) "true" else "false"
                is Long, is Int, is Short, is Byte -> value.toString()
                is Double -> {
                    if (value.isNaN() || value.isInfinite()) "null"
                    else if (value == Math.floor(value) && !value.toString().contains('E') && !value.toString().contains('e')) {
                        value.toLong().toString()
                    } else {
                        value.toString()
                    }
                }
                is Float -> {
                    val d = value.toDouble()
                    if (value.isNaN() || value.isInfinite()) "null"
                    else if (d == Math.floor(d) && !value.toString().contains('E') && !value.toString().contains('e')) {
                        value.toLong().toString()
                    } else {
                        value.toString()
                    }
                }
                is Number -> value.toString()
                else -> quoteCanonicalJsonString(value.toString())
            }
        }

        private fun decodeBase64(str: String): ByteArray {
            return try {
                java.util.Base64.getDecoder().decode(str.trim())
            } catch (_: Throwable) {
                android.util.Base64.decode(str.trim(), android.util.Base64.DEFAULT)
            }
        }

        fun checkManifestSignature(manifestJson: JSONObject, onLog: ((String) -> Unit)? = null): ManifestSignatureStatus {
            val signatureBase64 = manifestJson.optString("signature", "").trim()
            if (signatureBase64.isBlank()) {
                onLog?.invoke("[SEC] Update manifest is missing an Ed25519 digital signature.")
                return ManifestSignatureStatus.Absent
            }
            return if (verifyManifestSignature(manifestJson, onLog)) {
                ManifestSignatureStatus.Valid
            } else {
                ManifestSignatureStatus.Invalid
            }
        }

        internal fun shouldAcceptManifestSignatureStatus(status: ManifestSignatureStatus): Boolean =
            status is ManifestSignatureStatus.Valid

        /**
         * Verifies an Ed25519 signature over [message] using [publicKeyX509] SPKI bytes
         * via bundled BouncyCastle `Ed25519Signer`, avoiding Android JCA provider variance
         * across API 33–37 / OEM builds.
         */
        internal fun verifyEd25519Bytes(
            publicKeyX509: ByteArray,
            message: ByteArray,
            signatureBytes: ByteArray
        ): Boolean {
            if (signatureBytes.size != 64 || publicKeyX509.size < 44) return false
            val pubParams = try {
                org.bouncycastle.crypto.util.PublicKeyFactory.createKey(publicKeyX509)
                    as? org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
            } catch (_: Exception) {
                null
            } ?: return false
            return try {
                val verifier = org.bouncycastle.crypto.signers.Ed25519Signer().apply {
                    init(false, pubParams)
                    update(message, 0, message.size)
                }
                verifier.verifySignature(signatureBytes)
            } catch (_: Exception) {
                false
            }
        }

        internal fun verifyManifestSignatureWithKey(
            manifestJson: JSONObject,
            publicKeyX509: ByteArray,
            onLog: ((String) -> Unit)? = null
        ): Boolean {
            val signatureBase64 = manifestJson.optString("signature", "").trim()
            if (signatureBase64.isBlank()) {
                onLog?.invoke("[SEC] Update manifest has no digital signature.")
                return false
            }
            return try {
                val canonicalBytes = canonicalizeJsonForSigning(manifestJson)
                val sigBytes = decodeBase64(signatureBase64)
                if (sigBytes.isEmpty()) {
                    onLog?.invoke("[SEC] Update manifest signature is empty or unparsable.")
                    return false
                }
                if (!isValidEd25519PublicKey(publicKeyX509)) {
                    onLog?.invoke("[SEC] Embedded manifest Ed25519 public key failed curve validation; rejecting signed manifest fail-closed.")
                    return false
                }
                val valid = verifyEd25519Bytes(
                    publicKeyX509 = publicKeyX509,
                    message = canonicalBytes,
                    signatureBytes = sigBytes
                )
                if (!valid) {
                    onLog?.invoke("[SEC] Update manifest Ed25519 signature is INVALID.")
                }
                valid
            } catch (e: Exception) {
                onLog?.invoke("[SEC] Manifest signature verification exception: ${e.message}")
                false
            }
        }

        /**
         * Verifies the cryptographic Ed25519 signature of the update manifest against the embedded public key.
         */
        fun verifyManifestSignature(manifestJson: JSONObject, onLog: ((String) -> Unit)? = null): Boolean {
            return verifyManifestSignatureWithKey(
                manifestJson = manifestJson,
                publicKeyX509 = decodeBase64(EMBEDDED_MANIFEST_ED25519_PUBLIC_KEY),
                onLog = onLog
            )
        }

        internal data class VerifiedUpdateIdentity(
            val versionCode: Long,
            val versionName: String,
            val tagName: String,
            val apkName: String,
            val expectedSha256: String,
            val changelog: String,
        )

        internal data class ResolvedUpdateSelection(
            val versionCode: Long,
            val versionName: String,
            val tagName: String,
            val apkName: String,
            val downloadUrl: String,
            val expectedSha256: String,
            val changelog: String,
            val assetSizeBytes: Long,
            val sha256SumsUrl: String,
        )

        internal fun parseVerifiedIdentity(manifestJson: JSONObject): VerifiedUpdateIdentity? {
            val code = manifestJson.optLong("versionCode", 0L)
            val versionName = manifestJson.optString("versionName", "").trim()
            if (code <= 0L || versionName.isEmpty()) return null
            val tagName = manifestJson.optString("tag", "v$versionName").trim()
            val apkName = manifestJson.optString("apk", "").trim()
            val sha = manifestJson.optString("sha256", "").trim().lowercase(Locale.ROOT)
                .takeIf { it.matches(Regex("^[a-f0-9]{64}$")) }.orEmpty()
            val changelogArr = manifestJson.optJSONArray("changelog")
            val changelog = if (changelogArr != null) {
                (0 until changelogArr.length())
                    .mapNotNull { idx -> changelogArr.optString(idx, "").trim().takeIf { it.isNotEmpty() } }
                    .joinToString("\n") { "• $it" }
            } else {
                ""
            }
            return VerifiedUpdateIdentity(
                versionCode = code,
                versionName = versionName,
                tagName = tagName,
                apkName = apkName,
                expectedSha256 = sha,
                changelog = changelog,
            )
        }

        /** Pick one atomic verified identity, preferring the higher signed Android versionCode. */
        internal fun selectSignedIdentity(
            mainManifest: VerifiedUpdateIdentity?,
            releaseManifest: VerifiedUpdateIdentity?,
        ): VerifiedUpdateIdentity? = when {
            mainManifest != null && releaseManifest != null ->
                if (releaseManifest.versionCode >= mainManifest.versionCode) releaseManifest else mainManifest
            releaseManifest != null -> releaseManifest
            else -> mainManifest
        }

        private fun normalizeReleaseTag(raw: String): String =
            raw.trim().removePrefix("v").removePrefix("V").trim().lowercase(Locale.ROOT)

        internal fun fetchPinnedHttpsText(
            initialUrl: String,
            userAgent: String,
            headers: Map<String, String> = emptyMap(),
            connectTimeoutMs: Int = 10_000,
            readTimeoutMs: Int = 10_000,
            maxBytes: Int = 2 * 1024 * 1024,
        ): String? {
            var currentUrl = initialUrl
            repeat(6) {
                if (!isAllowedUpdateUrl(currentUrl)) return null
                val conn = (URL(currentUrl).openConnection() as? HttpURLConnection) ?: return null
                try {
                    conn.instanceFollowRedirects = false
                    conn.connectTimeout = connectTimeoutMs
                    conn.readTimeout = readTimeoutMs
                    conn.setRequestProperty("User-Agent", userAgent)
                    headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
                    val code = conn.responseCode
                    if (code in 300..399) {
                        val loc = conn.getHeaderField("Location")?.takeIf { it.isNotBlank() } ?: return null
                        currentUrl = URL(URL(currentUrl), loc).toString()
                        return@repeat
                    }
                    if (code !in 200..299) return null
                    conn.inputStream.use { input ->
                        val out = java.io.ByteArrayOutputStream()
                        val buf = ByteArray(8192)
                        var total = 0
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > maxBytes) return null
                            out.write(buf, 0, n)
                        }
                        return out.toString(Charsets.UTF_8.name())
                    }
                } finally {
                    conn.disconnect()
                }
            }
            return null
        }

        internal fun resolveReleaseAssetSelection(
            identity: VerifiedUpdateIdentity?,
            releaseTagName: String,
            releaseBodyChangelog: String,
            assets: org.json.JSONArray?,
            onLog: ((String) -> Unit)? = null,
        ): ResolvedUpdateSelection {
            val apkName = identity?.apkName.orEmpty().ifBlank { "VeilFrame-android-arm64-v8a.apk" }
            var downloadUrl = ""
            var assetSizeBytes = 0L
            var releaseAssetSha256 = ""
            var sha256SumsUrl = ""

            val normalizedIdentityTag = normalizeReleaseTag(identity?.tagName.orEmpty())
            val normalizedReleaseTag = normalizeReleaseTag(releaseTagName)
            val tagMatches = identity == null ||
                (normalizedIdentityTag.isNotEmpty() &&
                    normalizedReleaseTag.isNotEmpty() &&
                    normalizedIdentityTag == normalizedReleaseTag)
            if (!tagMatches) {
                onLog?.invoke("[SEC] Refusing release assets from '$releaseTagName': signed manifest targets '${identity?.tagName}'.")
            }

            if (assets != null && tagMatches) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val name = asset.optString("name", "")
                    val url = asset.optString("browser_download_url", "")
                    if (name.equals(apkName, ignoreCase = true)) {
                        downloadUrl = url
                        assetSizeBytes = asset.optLong("size", 0L)
                        val rawDigest = asset.optString("digest", "").trim().lowercase(Locale.ROOT)
                        releaseAssetSha256 = rawDigest.removePrefix("sha256:")
                        if (releaseAssetSha256.isNotEmpty() &&
                            !releaseAssetSha256.matches(Regex("^[a-f0-9]{64}$"))) {
                            onLog?.invoke("[SEC] GitHub release asset supplied a malformed SHA-256 digest; ignoring asset digest.")
                            releaseAssetSha256 = ""
                        }
                    } else if (name.endsWith(".apk", ignoreCase = true)) {
                        onLog?.invoke("[SEC] Ignoring non-target APK release asset: $name")
                    } else if (name.equals("SHA256SUMS.txt", ignoreCase = true)) {
                        sha256SumsUrl = url
                    }
                }
            }

            val expectedSha = identity?.expectedSha256?.takeIf { it.isNotEmpty() } ?: releaseAssetSha256
            return ResolvedUpdateSelection(
                versionCode = identity?.versionCode ?: 0L,
                versionName = identity?.versionName.orEmpty().ifBlank { releaseTagName.removePrefix("v").trim() },
                tagName = identity?.tagName.orEmpty().ifBlank { releaseTagName },
                apkName = apkName,
                downloadUrl = downloadUrl,
                expectedSha256 = expectedSha,
                changelog = identity?.changelog.orEmpty().ifBlank { releaseBodyChangelog },
                assetSizeBytes = assetSizeBytes,
                sha256SumsUrl = sha256SumsUrl,
            )
        }
    }

    private var pendingInstallApk: File? = null
    private var downloadJob: Job? = null
    @Volatile private var isCheckingUpdates: Boolean = false
    private var activeUpdateDialog: Dialog? = null
    private var activeDownloadDialog: Dialog? = null
    var lastVerifiedUpdateApk: File? = null
        private set

    fun onResume() {
        val apk = pendingInstallApk
        if (apk != null && apk.exists()) {
            if (activity.packageManager.canRequestPackageInstalls()) {
                pendingInstallApk = null
                promptInstallApk(apk)
            }
        }
    }

    fun onDestroy() {
        AppUpdateDownloadService.downloadListener = null
        activeUpdateDialog?.dismiss()
        activeDownloadDialog?.dismiss()
        downloadJob?.cancel()
    }

    fun isAllowedUpdateUrl(urlString: String): Boolean = Companion.isAllowedUpdateUrl(urlString)

    fun sanitizeApkFilename(rawName: String): String = Companion.sanitizeApkFilename(rawName)

    fun canonicalizeJsonForSigning(json: JSONObject): ByteArray = Companion.canonicalizeJsonForSigning(json)

    fun verifyManifestSignature(manifestJson: JSONObject): Boolean = Companion.verifyManifestSignature(manifestJson, onLog)

    fun verifyApkSignatureAndIdentity(archiveFile: File): String? {
        val pm = activity.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES

        val archiveInfo = pm.getPackageArchiveInfo(archiveFile.absolutePath, flags)
            ?: return "The downloaded file could not be parsed as a valid Android package archive."

        if (archiveInfo.packageName != activity.packageName) {
            return "Package identity mismatch: Expected '${activity.packageName}', found '${archiveInfo.packageName}'."
        }

        val digest = MessageDigest.getInstance("SHA-256")

        // 1. Extract installed app signing certificate fingerprints
        val installedCerts = mutableSetOf<String>()
        try {
            val appInfo = pm.getPackageInfo(activity.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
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

        // 2. Extract archive signing certificate fingerprints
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
            return "Failed to inspect APK archive signing certificates: ${e.message}"
        }

        // 3. Cryptographic comparison against pinned production certificate & installed certificates
        if (archiveCerts.isEmpty()) {
            return "APK archive does not contain verifiable signing certificates."
        }

        val isDebugBuild = (activity.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0

        if (!isDebugBuild) {
            // Trust Anchor: APK must be signed by EITHER the pinned production certificate OR the installed app certificate
            val normalizedPinned = PINNED_PRODUCTION_CERT_SHA256.lowercase(Locale.ROOT).trim()
            val matchesPinned = normalizedPinned.isNotEmpty() && archiveCerts.any { it.equals(normalizedPinned, ignoreCase = true) }
            val matchesInstalled = installedCerts.isNotEmpty() && installedCerts.intersect(archiveCerts).isNotEmpty()

            if (!matchesPinned && !matchesInstalled) {
                return "Publisher certificate mismatch! Downloaded APK is not signed by the pinned VeilFrame production certificate or installed application key."
            }

            // Secondary: ensure archive cert matches installed cert to prevent INSTALL_FAILED_UPDATE_INCOMPATIBLE
            if (installedCerts.isNotEmpty() && !matchesInstalled) {
                return "Package signature mismatch: The update signature does not match the currently installed app certificate."
            }
        }

        // Debug build compatibility check
        if (isDebugBuild && installedCerts.isNotEmpty()) {
            val match = installedCerts.intersect(archiveCerts)
            if (match.isEmpty()) {
                onLog("[SEC] Debug build: Installed debug cert ($installedCerts) differs from archive cert ($archiveCerts). Allowing OS installer to mediate.")
            }
        }

        return null
    }

    fun repairApp() {
        checkForUpdates(isUserInitiated = true, isRepairMode = true)
    }

    fun checkForUpdates(isUserInitiated: Boolean, isRepairMode: Boolean = false) {
        if (isCheckingUpdates) {
            if (isUserInitiated) {
                val action = if (isRepairMode) "Repair check" else "Update check"
                Toast.makeText(activity, "$action already in progress...", Toast.LENGTH_SHORT).show()
            }
            return
        }
        isCheckingUpdates = true
        setUpdateProgressVisibility(true)

        scope.launch(Dispatchers.IO) {
            try {
                val installedVersionCode: Long =
                    activity.packageManager.getPackageInfo(activity.packageName, 0).longVersionCode

                var mainManifest: VerifiedUpdateIdentity? = null
                var manifestSignatureRejected = false
                var releaseManifest: VerifiedUpdateIdentity? = null
                var releaseTagName = ""
                var releaseBodyChangelog = ""
                var releaseAssetsJson: org.json.JSONArray? = null

                // 1. Fetch main/android/update.json (accepted only when Ed25519 signature is valid)
                val manifestUrlStr = "https://raw.githubusercontent.com/sahir247/VeilFrame/main/android/update.json"
                val updateUserAgent = com.veilframe.app.util.AppVersionProvider.getUserAgent(activity)
                if (isAllowedUpdateUrl(manifestUrlStr)) {
                    try {
                        val jsonStr = fetchPinnedHttpsText(
                            initialUrl = manifestUrlStr,
                            userAgent = updateUserAgent,
                            headers = mapOf(
                                "Cache-Control" to "no-cache, no-store, max-age=0",
                                "Pragma" to "no-cache",
                            ),
                            maxBytes = 512 * 1024,
                        )
                        if (jsonStr != null) {
                            val manifestJson = JSONObject(jsonStr)
                            val sigStatus = checkManifestSignature(manifestJson, onLog)
                            if (!shouldAcceptManifestSignatureStatus(sigStatus)) {
                                val reason = if (sigStatus is ManifestSignatureStatus.Invalid) {
                                    "Manifest signature present but invalid! Rejecting untrusted manifest to prevent tampering."
                                } else {
                                    "Update manifest missing required Ed25519 signature! Refusing unsigned manifest metadata."
                                }
                                onLog("[SEC] CRITICAL: $reason")
                                if (sigStatus is ManifestSignatureStatus.Invalid) {
                                    manifestSignatureRejected = true
                                }
                            } else {
                                onLog("[SEC] Manifest cryptographic signature verified successfully via Ed25519.")
                                mainManifest = parseVerifiedIdentity(manifestJson)
                            }
                        }
                    } catch (e: Exception) {
                        onLog("[WARN] Manifest fetch notice: ${e.message}")
                    }
                }

                // R04: Explicit outcome on invalid main manifest signature (spinner always cleared in finally).
                if (manifestSignatureRejected) {
                    withContext(Dispatchers.Main) {
                        if (activity.isFinishing || activity.isDestroyed) return@withContext
                        setUpdateProgressVisibility(false)
                        setUpdateStatusText(
                            "Update check blocked: Invalid manifest signature",
                            activity.getColor(R.color.vf_accent_amber),
                        )
                        if (isUserInitiated) {
                            showSecurityAlertDialog(
                                "Update Blocked: The remote update manifest failed Ed25519 signature verification."
                            )
                        }
                    }
                    return@launch
                }

                // 2. Query GitHub Releases — R03: resolve ONE signed release identity BEFORE selecting APK assets.
                val releaseApiUrl = "https://api.github.com/repos/sahir247/VeilFrame/releases/latest"
                if (isAllowedUpdateUrl(releaseApiUrl)) {
                    val releaseStr = fetchPinnedHttpsText(
                        initialUrl = releaseApiUrl,
                        userAgent = updateUserAgent,
                        headers = mapOf("Accept" to "application/vnd.github.v3+json"),
                        maxBytes = 2 * 1024 * 1024,
                    )
                    if (releaseStr != null) {
                        val releaseJson = JSONObject(releaseStr)
                        releaseTagName = releaseJson.optString("tag_name", "").trim()
                        releaseBodyChangelog = releaseJson.optString("body", "Bug fixes and performance improvements.")
                        releaseAssetsJson = releaseJson.optJSONArray("assets")

                        // Pass 1: find and verify release-asset update.json before inspecting APK names.
                        releaseAssetsJson?.let { assets ->
                            for (i in 0 until assets.length()) {
                                val asset = assets.optJSONObject(i) ?: continue
                                val name = asset.optString("name", "")
                                val downloadUrl = asset.optString("browser_download_url", "")
                                if (name.equals("update.json", ignoreCase = true) && isAllowedUpdateUrl(downloadUrl)) {
                                    try {
                                        val rStr = fetchPinnedHttpsText(
                                            initialUrl = downloadUrl,
                                            userAgent = updateUserAgent,
                                            connectTimeoutMs = 8000,
                                            readTimeoutMs = 8000,
                                            maxBytes = 512 * 1024,
                                        )
                                        if (rStr != null) {
                                            val rJson = JSONObject(rStr)
                                            if (verifyManifestSignature(rJson, onLog)) {
                                                onLog("[SEC] Verified signed manifest from immutable release asset update.json via Ed25519.")
                                                releaseManifest = parseVerifiedIdentity(rJson)
                                            } else {
                                                onLog("[SEC] Release asset update.json signature verification failed.")
                                            }
                                        }
                                    } catch (_: Exception) {}
                                    break
                                }
                            }
                        }
                    }
                }

                // R03: Select a single atomic signed identity (preferring newer verified manifest).
                val chosenIdentity = selectSignedIdentity(mainManifest, releaseManifest)
                // R04: Do NOT synthesize fake versionCodes (e.g. 2,003,002) from semver tags.
                val resolved = resolveReleaseAssetSelection(
                    identity = chosenIdentity,
                    releaseTagName = releaseTagName,
                    releaseBodyChangelog = releaseBodyChangelog,
                    assets = releaseAssetsJson,
                    onLog = onLog,
                )

                val remoteVersionCode = resolved.versionCode
                val remoteVersionName = resolved.versionName
                val remoteTagName = resolved.tagName
                val manifestApkName = resolved.apkName
                val apkDownloadUrl = resolved.downloadUrl
                var apkExpectedSha256 = resolved.expectedSha256
                val releaseChangelog = resolved.changelog
                val assetSizeBytes = resolved.assetSizeBytes
                val sha256SumsUrl = resolved.sha256SumsUrl

                if (apkDownloadUrl.isBlank() && releaseAssetsJson != null) {
                    onLog("[SEC] No release APK exactly matched manifest target '$manifestApkName'. Refusing to select another APK.")
                }

                // 3. Fallback SHA-256 resolution strictly from filename-matched SHA256SUMS.txt (no blind changelog regex)
                if ((apkExpectedSha256.isBlank() || !apkExpectedSha256.matches(Regex("^[a-fA-F0-9]{64}$"))) && sha256SumsUrl.isNotEmpty()) {
                    try {
                        val sumsText = fetchPinnedHttpsText(
                            initialUrl = sha256SumsUrl,
                            userAgent = updateUserAgent,
                            connectTimeoutMs = 8000,
                            readTimeoutMs = 8000,
                            maxBytes = 512 * 1024,
                        )
                        if (sumsText != null) {
                            for (line in sumsText.lines()) {
                                val trimmed = line.trim()
                                if (trimmed.isEmpty()) continue
                                val parts = trimmed.split(Regex("\\s+"))
                                if (parts.size >= 2) {
                                    val hash = parts[0].trim().lowercase(Locale.ROOT)
                                    val filePart = parts[1].trim().removePrefix("*")
                                    if (filePart.equals(manifestApkName, ignoreCase = true) &&
                                        hash.matches(Regex("^[a-fA-F0-9]{64}$"))) {
                                        apkExpectedSha256 = hash
                                        onLog("[SEC] Resolved authentic APK SHA-256 from SHA256SUMS.txt: $apkExpectedSha256")
                                        break
                                    }
                                }
                            }
                        }
                    } catch (e: Exception) {
                        onLog("[WARN] SHA256SUMS.txt fallback notice: ${e.message}")
                    }
                }

                if (apkExpectedSha256.isBlank() || !apkExpectedSha256.matches(Regex("^[a-fA-F0-9]{64}$"))) {
                    onLog("[SEC] Missing valid APK SHA-256 digest; download service will fail closed.")
                }

                // 4. Explicit update outcome checks (R03/R04)
                if (chosenIdentity == null) {
                    withContext(Dispatchers.Main) {
                        if (activity.isFinishing || activity.isDestroyed) return@withContext
                        setUpdateStatusText(
                            "Update check unavailable: No signed update manifest found",
                            activity.getColor(R.color.vf_text_secondary),
                        )
                        if (isUserInitiated) {
                            Toast.makeText(
                                activity,
                                "Could not verify a signed update manifest from GitHub.",
                                Toast.LENGTH_LONG,
                            ).show()
                        }
                    }
                    return@launch
                }

                val isUpdateAvailable = remoteVersionCode > installedVersionCode
                val canProceedWithInstall = (isUpdateAvailable || isRepairMode) && apkDownloadUrl.isNotEmpty()

                if (isUpdateAvailable && (remoteVersionCode > installedVersionCode + 100000 || remoteVersionCode <= 0)) {
                    onLog("[SEC] Update rejected: Malformed remote versionCode ($remoteVersionCode)")
                    withContext(Dispatchers.Main) {
                        if (activity.isFinishing || activity.isDestroyed) return@withContext
                        setUpdateStatusText("Update check blocked: Invalid remote build version", activity.getColor(R.color.vf_accent_amber))
                        if (isUserInitiated) {
                            showSecurityAlertDialog("Update Blocked: The remote release contains an invalid or nonsensical version code ($remoteVersionCode).")
                        }
                    }
                    return@launch
                }

                // 5. Update cached changelog
                if (releaseChangelog.isNotEmpty()) {
                    withContext(Dispatchers.Main) {
                        if (!activity.isFinishing && !activity.isDestroyed) {
                            val headerTag = if (remoteTagName.isNotEmpty()) remoteTagName else "v$remoteVersionName"
                            setWhatsNewText("WHAT'S NEW IN $headerTag", releaseChangelog)
                        }
                    }
                    val prefs = activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    prefs.edit()
                        .putString("cached_changelog_tag", remoteTagName)
                        .putString("cached_changelog", releaseChangelog)
                        .apply()
                }

                withContext(Dispatchers.Main) {
                    if (activity.isFinishing || activity.isDestroyed) return@withContext

                    if (canProceedWithInstall) {
                        if (!isAllowedUpdateUrl(apkDownloadUrl)) {
                            setUpdateStatusText(
                                if (isRepairMode) "Repair blocked: Untrusted origin" else "Update blocked: Untrusted origin",
                                activity.getColor(R.color.vf_accent_amber)
                            )
                            showSecurityAlertDialog("Operation Blocked: The APK download URL points to an unverified origin:\n$apkDownloadUrl")
                            return@withContext
                        }

                        val targetName = if (manifestApkName.isNotEmpty()) sanitizeApkFilename(manifestApkName) else "VeilFrame-v$remoteVersionName.apk"
                        val statusLabel = if (isRepairMode) "Repair Package Ready: v$remoteVersionName" else "Update Available: v$remoteVersionName (Build $remoteVersionCode)"
                        setUpdateStatusText(statusLabel, activity.getColor(R.color.vf_accent_amber))
                        showUpdateAvailableDialog(
                            versionName = remoteVersionName,
                            versionCode = remoteVersionCode,
                            changelog = releaseChangelog,
                            downloadUrl = apkDownloadUrl,
                            apkFileName = targetName,
                            sizeBytes = assetSizeBytes,
                            expectedSha256 = apkExpectedSha256,
                            isRepairMode = isRepairMode
                        )
                    } else if (isUpdateAvailable && apkDownloadUrl.isEmpty()) {
                        // R03: Never tell the user they are up to date when a signed newer manifest lacks a matching APK.
                        setUpdateStatusText(
                            "Update v$remoteVersionName found, but matching APK asset is unavailable",
                            activity.getColor(R.color.vf_accent_amber),
                        )
                        if (isUserInitiated) {
                            Toast.makeText(
                                activity,
                                "Update v$remoteVersionName is published, but '$manifestApkName' was not found in the release assets.",
                                Toast.LENGTH_LONG,
                            ).show()
                        }
                    } else if (isRepairMode) {
                        Toast.makeText(activity, "Repair package not available on GitHub release.", Toast.LENGTH_LONG).show()
                    } else {
                        val currentDisplayVersion = com.veilframe.app.util.AppVersionProvider.getDisplayVersion(activity)
                        setUpdateStatusText("Installed: $currentDisplayVersion • Up to date", activity.getColor(R.color.vf_accent_green))
                        if (isUserInitiated) {
                            showLatestVersionDialog(currentDisplayVersion)
                        }
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        val action = if (isRepairMode) "Repair check" else "Update check"
                        if (isUserInitiated) {
                            Toast.makeText(activity, "$action failed: ${e.localizedMessage}", Toast.LENGTH_SHORT).show()
                        } else {
                            val currentDisplayVersion = com.veilframe.app.util.AppVersionProvider.getDisplayVersion(activity)
                            setUpdateStatusText("Installed: $currentDisplayVersion • Local Engine", activity.getColor(R.color.vf_text_secondary))
                        }
                    }
                }
            } finally {
                // R04: Always hide spinner on Main thread for every exit path.
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) {
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        setUpdateProgressVisibility(false)
                    }
                }
                isCheckingUpdates = false
            }
        }
    }

    private fun setUpdateProgressVisibility(visible: Boolean) {
        (activity as? com.veilframe.app.MainActivity)?.settingsOverlayCoordinator?.setUpdateChecking(visible)
    }

    private fun setUpdateStatusText(text: String, @Suppress("UNUSED_PARAMETER") color: Int? = null) {
        (activity as? com.veilframe.app.MainActivity)?.settingsOverlayCoordinator?.setUpdateStatus(text)
    }

    private fun setWhatsNewText(header: String, content: String) {
        (activity as? com.veilframe.app.MainActivity)?.settingsOverlayCoordinator?.setWhatsNew(header, content)
    }

    private fun showLatestVersionDialog(version: String) {
        if (activity.isFinishing || activity.isDestroyed) return
        showVfConfirmDialog(
            activity = activity,
            title = "You're on the latest version",
            message = "VeilFrame $version is currently up to date. No new updates are available at this time.",
            confirmLabel = "OK",
            cancelLabel = null,
            onConfirm = {},
        )
    }

    private fun showUpdateAvailableDialog(
        versionName: String,
        versionCode: Long,
        changelog: String,
        downloadUrl: String,
        apkFileName: String,
        sizeBytes: Long,
        expectedSha256: String,
        isRepairMode: Boolean = false
    ) {
        if (activity.isFinishing || activity.isDestroyed) return

        val sizeFormatted = if (sizeBytes > 0) " (${safStorageManager.formatBytes(sizeBytes)})" else ""

        val dialogTitle = if (isRepairMode) "Repair VeilFrame Installation" else "Update Available"
        val headerText = if (isRepairMode) {
            "Re-download and reinstall official VeilFrame release package (v$versionName) directly from GitHub to repair any corrupted binaries, models, or local files.$sizeFormatted\n\n"
        } else {
            "Version: $versionName (Build $versionCode)$sizeFormatted\n\n"
        }

        val message = StringBuilder().apply {
            append(headerText)
            if (!isRepairMode && changelog.isNotEmpty()) {
                append("What's new:\n")
                append(if (changelog.length > 350) changelog.take(350) + "..." else changelog)
                append("\n\n")
            }
            val shaVerificationLine = if (expectedSha256.isNotBlank()) {
                "• SHA-256 Digest: ${expectedSha256.take(16)}...${expectedSha256.takeLast(8)}\n"
            } else {
                "• Authenticity: Mandatory publisher certificate pinning & version verification\n"
            }
            append("Security & Cryptographic Verification:\n")
            append("• Origin: Pinned HTTPS GitHub Releases\n")
            append("• Package Identity: ${activity.packageName}\n")
            append(shaVerificationLine)
            append("• Authenticity: Publisher signing certificate pinning")
        }.toString()

        val positiveText = if (isRepairMode) "Download & Reinstall" else "Download & Install"

        activeUpdateDialog?.dismiss()
        activeUpdateDialog = showVfConfirmDialog(
            activity = activity,
            title = dialogTitle,
            message = message,
            confirmLabel = positiveText,
            cancelLabel = "Cancel",
            onConfirm = {
                downloadAndInstallUpdateWithProgress(downloadUrl, apkFileName, sizeBytes, expectedSha256, isRepairMode)
            },
        )
    }

    private fun downloadAndInstallUpdateWithProgress(
        downloadUrl: String,
        apkName: String,
        totalBytesExpected: Long,
        expectedSha256: String,
        isRepairMode: Boolean = false
    ) {
        if (activity.isFinishing || activity.isDestroyed) return

        val cleanExpectedSha256 = expectedSha256.trim().lowercase(Locale.ROOT)
        if (!cleanExpectedSha256.matches(Regex("^[a-f0-9]{64}$"))) {
            showSecurityAlertDialog("Update Aborted: Missing or malformed expected SHA-256 digest for APK update.")
            return
        }

        if (AppUpdateDownloadService.isDownloading) {
            Toast.makeText(activity, "An update download is already in progress.", Toast.LENGTH_SHORT).show()
            return
        }

        if (!isAllowedUpdateUrl(downloadUrl)) {
            showSecurityAlertDialog("Update Aborted: Download URL does not match pinned HTTPS repository origins.")
            return
        }

        val requiredBytes = if (totalBytesExpected > 0) totalBytesExpected + (50 * 1024 * 1024) else (120 * 1024 * 1024)
        if (activity.cacheDir.usableSpace < requiredBytes) {
            Toast.makeText(
                activity,
                "Insufficient storage: Need ${safStorageManager.formatBytes(requiredBytes)}, available ${safStorageManager.formatBytes(activity.cacheDir.usableSpace)}",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        val safeApkName = sanitizeApkFilename(apkName)

        activeDownloadDialog?.dismiss()
        var userCancelled = false
        var promotedToBackground = false
        val progressHandle = showVfDownloadProgressDialog(
            activity = activity,
            title = if (isRepairMode) "Repairing VeilFrame" else "Downloading Update",
            subtitle = "Downloading: $safeApkName",
            initialStatus = "Connecting securely to GitHub Releases…",
            initialIndeterminate = totalBytesExpected <= 0L,
            positiveLabel = "Run in Background",
            cancelLabel = "Cancel",
            onPositive = { dlg ->
                promotedToBackground = true
                AppUpdateDownloadService.promoteToBackground(activity)
                dlg.dismiss()
                Toast.makeText(activity, "Download continuing in background. Check notifications.", Toast.LENGTH_SHORT).show()
            },
            onCancel = {
                userCancelled = true
                AppUpdateDownloadService.cancelDownload(activity)
                Toast.makeText(activity, "Download cancelled", Toast.LENGTH_SHORT).show()
            },
        ) ?: return
        progressHandle.dialog.setOnDismissListener {
            activeDownloadDialog = null
            if (!userCancelled && !promotedToBackground && AppUpdateDownloadService.isDownloading) {
                promotedToBackground = true
                AppUpdateDownloadService.promoteToBackground(activity)
            }
        }
        activeDownloadDialog = progressHandle.dialog

        fun dismissDownloadDialogSafely() {
            val dlg = activeDownloadDialog
            activeDownloadDialog = null
            if (dlg != null && dlg.isShowing && !activity.isFinishing && !activity.isDestroyed) {
                runCatching { dlg.dismiss() }
            }
        }

        val listener = object : AppUpdateDownloadService.DownloadListener {
            override fun onProgress(downloaded: Long, total: Long, percent: Int) {
                activity.runOnUiThread {
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        val statusText = if (total > 0) {
                            "${safStorageManager.formatBytes(downloaded)} / ${safStorageManager.formatBytes(total)} ($percent%)"
                        } else {
                            "${safStorageManager.formatBytes(downloaded)} downloaded"
                        }
                        val frac = if (total > 0) percent / 100f else 0f
                        progressHandle.update(total <= 0, frac, statusText)
                    }
                }
            }

            override fun onComplete(apkFile: File) {
                lastVerifiedUpdateApk = apkFile
                onLog("[SEC] Verified and finalized update package: ${apkFile.name} (${safStorageManager.formatBytes(apkFile.length())})")
                activity.runOnUiThread {
                    if (AppUpdateDownloadService.downloadListener === this) {
                        AppUpdateDownloadService.downloadListener = null
                    }
                    dismissDownloadDialogSafely()
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        promptInstallApk(apkFile)
                    }
                }
            }

            override fun onError(message: String) {
                activity.runOnUiThread {
                    if (AppUpdateDownloadService.downloadListener === this) {
                        AppUpdateDownloadService.downloadListener = null
                    }
                    dismissDownloadDialogSafely()
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        Toast.makeText(activity, "Download error: $message", Toast.LENGTH_LONG).show()
                    }
                }
            }

            override fun onCancelled() {
                activity.runOnUiThread {
                    if (AppUpdateDownloadService.downloadListener === this) {
                        AppUpdateDownloadService.downloadListener = null
                    }
                    dismissDownloadDialogSafely()
                }
            }
        }
        AppUpdateDownloadService.downloadListener = listener

        AppUpdateDownloadService.startDownload(
            context = activity,
            downloadUrl = downloadUrl,
            apkName = apkName,
            expectedSha256 = cleanExpectedSha256,
            totalBytes = totalBytesExpected,
            isRepair = isRepairMode
        )
    }

    private fun showSecurityAlertDialog(reason: String) {
        if (activity.isFinishing || activity.isDestroyed) return
        showVfConfirmDialog(
            activity = activity,
            title = "Security Alert: Update Blocked",
            message = reason,
            confirmLabel = "OK",
            cancelLabel = null,
            isDestructive = true,
            onConfirm = {},
        )
    }

    fun promptInstallApk(apkFile: File) {
        try {
            if (!apkFile.exists()) {
                Toast.makeText(activity, "Update package not found. Please check for updates again.", Toast.LENGTH_SHORT).show()
                return
            }

            if (!activity.packageManager.canRequestPackageInstalls()) {
                pendingInstallApk = apkFile
                setUpdateStatusText("Update downloaded • Tap to Install", activity.getColor(R.color.vf_accent_amber))
                (activity as? com.veilframe.app.MainActivity)?.settingsOverlayCoordinator
                    ?.setUpdateStatus("Update downloaded • Tap to Install") { promptInstallApk(apkFile) }
                Toast.makeText(activity, "Please allow VeilFrame to install app updates", Toast.LENGTH_LONG).show()
                val permissionIntent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                    data = "package:${activity.packageName}".toUri()
                }
                activity.startActivity(permissionIntent)
                return
            }

            val apkUri = FileProvider.getUriForFile(
                activity,
                "${activity.packageName}.provider",
                apkFile
            )

            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }

            try {
                val resolveInfoList = activity.packageManager.queryIntentActivities(installIntent, PackageManager.MATCH_DEFAULT_ONLY)
                for (resolveInfo in resolveInfoList) {
                    val pkg = resolveInfo.activityInfo.packageName
                    activity.grantUriPermission(pkg, apkUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            } catch (e: Exception) {
                onLog("[WARN] Intent activity query notice: ${e.message}")
            }

            setUpdateStatusText("Installing update... (Tap to retry if interrupted)", activity.getColor(R.color.vf_accent_blue))
            (activity as? com.veilframe.app.MainActivity)?.settingsOverlayCoordinator
                ?.setUpdateStatus("Installing update… Tap to retry") { promptInstallApk(apkFile) }

            activity.startActivity(installIntent)
        } catch (e: Exception) {
            setUpdateStatusText("Install interrupted • Tap to retry")
            (activity as? com.veilframe.app.MainActivity)?.settingsOverlayCoordinator
                ?.setUpdateStatus("Install interrupted • Tap to retry") { promptInstallApk(apkFile) }
            Toast.makeText(activity, "Installation error: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }
}
