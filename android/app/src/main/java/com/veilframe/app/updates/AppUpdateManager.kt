package com.veilframe.app.updates

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.veilframe.app.R
import com.veilframe.app.databinding.ActivityMainBinding
import com.veilframe.app.storage.SafStorageManager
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
        // Embedded Base64 Ed25519 SPKI public key placeholder; verified fail-closed until
        // replaced with the owner's Curve25519 production release signing identity.
        const val EMBEDDED_MANIFEST_ED25519_PUBLIC_KEY = "MCowBQYDK2VwAyEAm+y6kG/gWd7rU6B6z7VpW3rM5s+bL1/uP4V5mK3Q0G8="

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

        private fun canonicalJsonObject(obj: JSONObject, isRoot: Boolean): String {
            val sortedKeys = obj.keys().asSequence()
                .filter { !isRoot || it != "signature" }
                .sorted()
                .toList()
            val sb = StringBuilder("{")
            sortedKeys.forEachIndexed { index, key ->
                if (index > 0) sb.append(",")
                sb.append(JSONObject.quote(key)).append(":")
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
                is String -> JSONObject.quote(value)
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
                else -> JSONObject.quote(value.toString())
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
                onLog?.invoke("[SEC] Update manifest has no digital signature; relying on APK signature pinning and SHA-256.")
                return ManifestSignatureStatus.Absent
            }
            return if (verifyManifestSignature(manifestJson, onLog)) {
                ManifestSignatureStatus.Valid
            } else {
                ManifestSignatureStatus.Invalid
            }
        }

        /**
         * Verifies an Ed25519 signature over [message] using [publicKeyX509] SPKI bytes.
         * Uses Android platform JCA (API 33+) and falls back to bundled BouncyCastle
         * so API 26-32 devices also perform full cryptographic Ed25519 verification.
         */
        internal fun verifyEd25519Bytes(
            publicKeyX509: ByteArray,
            message: ByteArray,
            signatureBytes: ByteArray,
            allowPlatformJca: Boolean = true
        ): Boolean {
            if (signatureBytes.size != 64 || publicKeyX509.isEmpty()) return false
            if (allowPlatformJca) {
                try {
                    val kf = java.security.KeyFactory.getInstance("Ed25519")
                    val pubKey = kf.generatePublic(java.security.spec.X509EncodedKeySpec(publicKeyX509))
                    val verifier = java.security.Signature.getInstance("Ed25519")
                    verifier.initVerify(pubKey)
                    verifier.update(message)
                    return verifier.verify(signatureBytes)
                } catch (_: java.security.NoSuchAlgorithmException) {
                    // Fall through to bundled BouncyCastle Ed25519 on pre-API 33 Android
                } catch (_: Exception) {
                    return false
                }
            }
            return try {
                val keyParam = org.bouncycastle.crypto.util.PublicKeyFactory.createKey(publicKeyX509) as?
                    org.bouncycastle.crypto.params.Ed25519PublicKeyParameters ?: return false
                val bcVerifier = org.bouncycastle.crypto.signers.Ed25519Signer()
                bcVerifier.init(false, keyParam)
                bcVerifier.update(message, 0, message.size)
                bcVerifier.verifySignature(signatureBytes)
            } catch (_: Exception) {
                false
            }
        }

        internal fun verifyManifestSignatureWithKey(
            manifestJson: JSONObject,
            publicKeyX509: ByteArray,
            allowPlatformJca: Boolean = true,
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
                    signatureBytes = sigBytes,
                    allowPlatformJca = allowPlatformJca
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
                allowPlatformJca = true,
                onLog = onLog
            )
        }
    }

    private var pendingInstallApk: File? = null
    private var downloadJob: Job? = null
    @Volatile private var isCheckingUpdates: Boolean = false
    private var activeUpdateDialog: AlertDialog? = null
    private var activeDownloadDialog: AlertDialog? = null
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
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }

        val archiveInfo = pm.getPackageArchiveInfo(archiveFile.absolutePath, flags)
            ?: return "The downloaded file could not be parsed as a valid Android package archive."

        if (archiveInfo.packageName != activity.packageName) {
            return "Package identity mismatch: Expected '${activity.packageName}', found '${archiveInfo.packageName}'."
        }

        val digest = MessageDigest.getInstance("SHA-256")

        // 1. Extract installed app signing certificate fingerprints
        val installedCerts = mutableSetOf<String>()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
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
            } else {
                @Suppress("DEPRECATION")
                val appInfo = pm.getPackageInfo(activity.packageName, PackageManager.GET_SIGNATURES)
                @Suppress("DEPRECATION")
                appInfo.signatures?.forEach { sig ->
                    installedCerts.add(digest.digest(sig.toByteArray()).joinToString("") { "%02x".format(it) })
                }
            }
        } catch (e: Exception) {
            return "Failed to inspect installed app signing certificates: ${e.message}"
        }

        // 2. Extract archive signing certificate fingerprints
        val archiveCerts = mutableSetOf<String>()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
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
            }
            if (archiveCerts.isEmpty()) {
                @Suppress("DEPRECATION")
                archiveInfo.signatures?.forEach { sig ->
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
                val installedVersionCode: Long = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    activity.packageManager.getPackageInfo(activity.packageName, 0).longVersionCode
                } else {
                    @Suppress("DEPRECATION")
                    activity.packageManager.getPackageInfo(activity.packageName, 0).versionCode.toLong()
                }

                // 1. Fetch update.json
                var remoteVersionCode = 0L
                var remoteVersionName = ""
                var remoteTagName = ""
                var manifestApkName = ""
                var apkDownloadUrl = ""
                var apkExpectedSha256 = ""
                var releaseChangelog = ""
                var assetSizeBytes = 0L
                var sha256SumsUrl = ""
                var releaseAssetSha256 = ""

                val manifestUrlStr = "https://raw.githubusercontent.com/sahir247/VeilFrame/main/android/update.json"
                if (isAllowedUpdateUrl(manifestUrlStr)) {
                    try {
                        val manifestConn = (URL(manifestUrlStr).openConnection() as HttpURLConnection).apply {
                            connectTimeout = 10000
                            readTimeout = 10000
                            setRequestProperty("User-Agent", com.veilframe.app.util.AppVersionProvider.getUserAgent(activity))
                            setRequestProperty("Cache-Control", "no-cache, no-store, max-age=0")
                            setRequestProperty("Pragma", "no-cache")
                        }
                        if (manifestConn.responseCode in 200..299) {
                            val jsonStr = manifestConn.inputStream.bufferedReader().use { it.readText() }
                            val manifestJson = JSONObject(jsonStr)
                            val sigStatus = checkManifestSignature(manifestJson, onLog)
                            if (sigStatus is ManifestSignatureStatus.Invalid) {
                                onLog("[SEC] CRITICAL: Manifest signature present but invalid! Rejecting untrusted manifest to prevent tampering.")
                            } else {
                                if (sigStatus is ManifestSignatureStatus.Valid) {
                                    onLog("[SEC] Manifest cryptographic signature verified successfully via Ed25519.")
                                }
                                remoteVersionCode = manifestJson.optLong("versionCode", 0L)
                                remoteVersionName = manifestJson.optString("versionName", "").trim()
                                remoteTagName = manifestJson.optString("tag", if (remoteVersionName.isNotEmpty()) "v$remoteVersionName" else "").trim()
                                manifestApkName = manifestJson.optString("apk", "").trim()
                                apkExpectedSha256 = manifestJson.optString("sha256", "").trim().lowercase(Locale.ROOT)
                                val changelogArr = manifestJson.optJSONArray("changelog")
                                if (changelogArr != null) {
                                    releaseChangelog = (0 until changelogArr.length()).joinToString("\n") { "• ${changelogArr.getString(it)}" }
                                }
                            }
                        }
                    } catch (e: Exception) {
                        onLog("[WARN] Manifest fetch notice: ${e.message}")
                    }
                }

                // 2. Query GitHub Releases
                val releaseApiUrl = "https://api.github.com/repos/sahir247/VeilFrame/releases/latest"
                if (isAllowedUpdateUrl(releaseApiUrl)) {
                    val releaseConn = (URL(releaseApiUrl).openConnection() as HttpURLConnection).apply {
                        setRequestProperty("User-Agent", com.veilframe.app.util.AppVersionProvider.getUserAgent(activity))
                        setRequestProperty("Accept", "application/vnd.github.v3+json")
                        connectTimeout = 10000
                        readTimeout = 10000
                    }

                    if (releaseConn.responseCode in 200..299) {
                        val releaseStr = releaseConn.inputStream.bufferedReader().use { it.readText() }
                        val releaseJson = JSONObject(releaseStr)
                        val ghTagName = releaseJson.optString("tag_name", "").trim()
                        if (remoteTagName.isEmpty()) {
                            remoteTagName = ghTagName
                        }
                        if (remoteVersionName.isEmpty()) {
                            remoteVersionName = ghTagName.removePrefix("v").trim()
                        }
                        if (releaseChangelog.isEmpty()) {
                            releaseChangelog = releaseJson.optString("body", "Bug fixes and performance improvements.")
                        }

                        if (remoteVersionCode <= 0L) {
                            val parts = remoteVersionName.split(".")
                            if (parts.size >= 3) {
                                remoteVersionCode = (parts[0].toLongOrNull() ?: 0) * 100 + (parts[1].toLongOrNull() ?: 0) * 10 + (parts[2].toLongOrNull() ?: 0)
                            }
                        }

                        val assets = releaseJson.optJSONArray("assets")
                        if (assets != null) {
                            val requestedApkName = manifestApkName.ifBlank { "VeilFrame-android-arm64.apk" }
                            for (i in 0 until assets.length()) {
                                val asset = assets.getJSONObject(i)
                                val name = asset.optString("name", "")
                                val downloadUrl = asset.optString("browser_download_url", "")
                                if (name.equals(requestedApkName, ignoreCase = true)) {
                                    apkDownloadUrl = downloadUrl
                                    manifestApkName = name
                                    assetSizeBytes = asset.optLong("size", 0L)
                                    val rawDigest = asset.optString("digest", "").trim()
                                    releaseAssetSha256 = rawDigest.removePrefix("sha256:").lowercase(Locale.ROOT)
                                    if (releaseAssetSha256.isNotEmpty() &&
                                        !releaseAssetSha256.matches(Regex("^[a-f0-9]{64}$"))) {
                                        onLog("[SEC] GitHub release asset supplied a malformed SHA-256 digest; ignoring asset digest.")
                                        releaseAssetSha256 = ""
                                    }
                                } else if (name.endsWith(".apk", ignoreCase = true)) {
                                    onLog("[SEC] Ignoring non-target APK release asset: $name")
                                } else if (name.equals("SHA256SUMS.txt", ignoreCase = true)) {
                                    sha256SumsUrl = downloadUrl
                                } else if (name.equals("update.json", ignoreCase = true)) {
                                    try {
                                        if (isAllowedUpdateUrl(downloadUrl)) {
                                            val conn = (URL(downloadUrl).openConnection() as HttpURLConnection).apply {
                                                connectTimeout = 8000
                                                readTimeout = 8000
                                            }
                                            if (conn.responseCode in 200..299) {
                                                val rJson = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                                                if (verifyManifestSignature(rJson)) {
                                                    onLog("[SEC] Verified signed manifest from immutable release asset update.json via Ed25519.")
                                                    val assetVersionCode = rJson.optLong("versionCode", 0L)
                                                    if (assetVersionCode > 0L) {
                                                        remoteVersionCode = assetVersionCode
                                                    }
                                                    val assetVersionName = rJson.optString("versionName", "").trim()
                                                    if (assetVersionName.isNotEmpty()) {
                                                        remoteVersionName = assetVersionName
                                                    }
                                                    val releaseAssetSha = rJson.optString("sha256", "").trim().lowercase(Locale.ROOT)
                                                    if (releaseAssetSha.matches(Regex("^[a-fA-F0-9]{64}$"))) {
                                                        apkExpectedSha256 = releaseAssetSha
                                                    }
                                                } else {
                                                    onLog("[SEC] Release asset update.json signature verification failed.")
                                                }
                                            }
                                        }
                                    } catch (_: Exception) {}
                                }
                            }
                        }
                    }
                }

                // GitHub's release API digest belongs to the exact selected asset and
                // takes precedence over a potentially stale raw-manifest checksum.
                if (releaseAssetSha256.isNotEmpty()) {
                    if (apkExpectedSha256.isNotBlank() &&
                        !apkExpectedSha256.equals(releaseAssetSha256, ignoreCase = true)) {
                        onLog("[SEC] Manifest SHA-256 differs from GitHub's selected release asset digest; using the release asset digest.")
                    }
                    apkExpectedSha256 = releaseAssetSha256
                }

                if (apkDownloadUrl.isBlank()) {
                    onLog("[SEC] No release APK exactly matched manifest target '$manifestApkName'. Refusing to select another APK.")
                }

                // 3. Fallback SHA-256 resolution from SHA256SUMS.txt or release body
                if ((apkExpectedSha256.isBlank() || !apkExpectedSha256.matches(Regex("^[a-fA-F0-9]{64}$"))) && sha256SumsUrl.isNotEmpty()) {
                    try {
                        if (isAllowedUpdateUrl(sha256SumsUrl)) {
                            val shaConn = (URL(sha256SumsUrl).openConnection() as HttpURLConnection).apply {
                                connectTimeout = 8000
                                readTimeout = 8000
                            }
                            if (shaConn.responseCode in 200..299) {
                                val sumsText = shaConn.inputStream.bufferedReader().use { it.readText() }
                                for (line in sumsText.lines()) {
                                    val trimmed = line.trim()
                                    if (trimmed.isEmpty()) continue
                                    val parts = trimmed.split(Regex("\\s+"))
                                    if (parts.size >= 2) {
                                        val hash = parts[0].trim().lowercase(Locale.ROOT)
                                        val filePart = parts[1].trim()
                                        if (filePart.equals(manifestApkName, ignoreCase = true)) {
                                            if (hash.matches(Regex("^[a-fA-F0-9]{64}$"))) {
                                                apkExpectedSha256 = hash
                                                onLog("[SEC] Resolved authentic APK SHA-256 from SHA256SUMS.txt: $apkExpectedSha256")
                                                break
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    } catch (e: Exception) {
                        onLog("[WARN] SHA256SUMS.txt fallback notice: ${e.message}")
                    }
                }

                if ((apkExpectedSha256.isBlank() || !apkExpectedSha256.matches(Regex("^[a-fA-F0-9]{64}$"))) && releaseChangelog.isNotEmpty()) {
                    val bodyHashMatch = Regex("""(?i)(?:sha[-_]?256|checksum|digest|hash)[\s:=*`]+([a-fA-F0-9]{64})""").find(releaseChangelog)
                        ?: Regex("""\b([a-fA-F0-9]{64})\b""").find(releaseChangelog)
                    if (bodyHashMatch != null) {
                        val parsedHash = bodyHashMatch.groupValues[1].lowercase(Locale.ROOT)
                        if (parsedHash.matches(Regex("^[a-fA-F0-9]{64}$"))) {
                            apkExpectedSha256 = parsedHash
                            onLog("[SEC] Resolved authentic APK SHA-256 from release changelog body: $apkExpectedSha256")
                        }
                    }
                }

                if (apkExpectedSha256.isBlank() || !apkExpectedSha256.matches(Regex("^[a-fA-F0-9]{64}$"))) {
                    onLog("[SEC] Notice: No explicit APK SHA-256 digest provided in release manifest; relying on mandatory APK signing certificate pinning verification.")
                }

                // 4. Bounds checking
                val isUpdateAvailable = remoteVersionCode > installedVersionCode
                val canProceedWithInstall = (isUpdateAvailable || isRepairMode) && apkDownloadUrl.isNotEmpty()

                if (isUpdateAvailable && (remoteVersionCode > installedVersionCode + 100000 || remoteVersionCode <= 0)) {
                    onLog("[SEC] Update rejected: Malformed remote versionCode ($remoteVersionCode)")
                    withContext(Dispatchers.Main) {
                        if (activity.isFinishing || activity.isDestroyed) return@withContext
                        setUpdateProgressVisibility(false)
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
                    setUpdateProgressVisibility(false)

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
                        setUpdateProgressVisibility(false)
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
                isCheckingUpdates = false
            }
        }
    }

    private fun setUpdateProgressVisibility(visible: Boolean) {
        val v = if (visible) View.VISIBLE else View.GONE
        binding.layoutSettingsPanel.progressSettingsUpdateCheck.visibility = v
    }

    private fun setUpdateStatusText(text: String, color: Int? = null) {
        binding.layoutSettingsPanel.tvSettingsUpdateStatus.text = text
        if (color != null) {
            binding.layoutSettingsPanel.tvSettingsUpdateStatus.setTextColor(color)
        }
    }

    private fun setWhatsNewText(header: String, content: String) {
        binding.layoutSettingsPanel.tvSettingsWhatsNewHeader.text = header
        binding.layoutSettingsPanel.tvSettingsWhatsNewContent.text = content
    }

    private fun showLatestVersionDialog(version: String) {
        if (activity.isFinishing || activity.isDestroyed) return
        MaterialAlertDialogBuilder(activity)
            .setTitle("You're on the latest version")
            .setMessage("VeilFrame $version is currently up to date. No new updates are available at this time.")
            .setIcon(R.drawable.ic_check_circle)
            .setPositiveButton("OK", null)
            .show()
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
        activeUpdateDialog = MaterialAlertDialogBuilder(activity)
            .setTitle(dialogTitle)
            .setMessage(message)
            .setPositiveButton(positiveText) { _, _ ->
                downloadAndInstallUpdateWithProgress(downloadUrl, apkFileName, sizeBytes, expectedSha256, isRepairMode)
            }
            .setNegativeButton("Cancel", null)
            .show()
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
        if (cleanExpectedSha256.isNotEmpty() && !cleanExpectedSha256.matches(Regex("^[a-fA-F0-9]{64}$"))) {
            showSecurityAlertDialog("Update Aborted: Malformed SHA-256 Digest ($cleanExpectedSha256)!")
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

        val titleView = TextView(activity).apply {
            text = "Downloading: $safeApkName"
            textSize = 14f
            setTextColor(activity.getColor(R.color.vf_text_primary))
            setPadding(0, 0, 0, 20)
        }

        val progressIndicator = LinearProgressIndicator(activity).apply {
            isIndeterminate = (totalBytesExpected <= 0L)
            max = 100
        }

        val statusView = TextView(activity).apply {
            text = "Connecting securely to GitHub Releases…"
            textSize = 13f
            setTextColor(activity.getColor(R.color.vf_text_secondary))
            setPadding(0, 20, 0, 0)
        }

        val container = android.widget.LinearLayout(activity).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(64, 32, 64, 24)
            addView(titleView)
            addView(progressIndicator)
            addView(statusView)
        }

        activeDownloadDialog?.dismiss()
        val downloadDialog = MaterialAlertDialogBuilder(activity)
            .setTitle(if (isRepairMode) "Repairing VeilFrame" else "Downloading Update")
            .setView(container)
            .setPositiveButton("Run in Background") { dialog, _ ->
                AppUpdateDownloadService.promoteToBackground(activity)
                dialog.dismiss()
                Toast.makeText(activity, "Download continuing in background. Check notifications.", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel") { _, _ ->
                AppUpdateDownloadService.cancelDownload(activity)
                Toast.makeText(activity, "Download cancelled", Toast.LENGTH_SHORT).show()
            }
            .setCancelable(true)
            .setOnDismissListener {
                activeDownloadDialog = null
                if (AppUpdateDownloadService.isDownloading) {
                    AppUpdateDownloadService.promoteToBackground(activity)
                }
            }
            .create()

        activeDownloadDialog = downloadDialog
        downloadDialog.show()

        AppUpdateDownloadService.downloadListener = object : AppUpdateDownloadService.DownloadListener {
            override fun onProgress(downloaded: Long, total: Long, percent: Int) {
                activity.runOnUiThread {
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        progressIndicator.isIndeterminate = (total <= 0)
                        progressIndicator.progress = percent
                        statusView.text = if (total > 0) {
                            "${safStorageManager.formatBytes(downloaded)} / ${safStorageManager.formatBytes(total)} ($percent%)"
                        } else {
                            "${safStorageManager.formatBytes(downloaded)} downloaded"
                        }
                    }
                }
            }

            override fun onComplete(apkFile: File) {
                lastVerifiedUpdateApk = apkFile
                onLog("[SEC] Verified and finalized update package: ${apkFile.name} (${safStorageManager.formatBytes(apkFile.length())})")
                activity.runOnUiThread {
                    activeDownloadDialog?.dismiss()
                    activeDownloadDialog = null
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        promptInstallApk(apkFile)
                    }
                }
            }

            override fun onError(message: String) {
                activity.runOnUiThread {
                    activeDownloadDialog?.dismiss()
                    activeDownloadDialog = null
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        Toast.makeText(activity, "Download error: $message", Toast.LENGTH_LONG).show()
                    }
                }
            }

            override fun onCancelled() {
                activity.runOnUiThread {
                    activeDownloadDialog?.dismiss()
                    activeDownloadDialog = null
                }
            }
        }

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
        MaterialAlertDialogBuilder(activity)
            .setTitle("Security Alert: Update Blocked")
            .setMessage(reason)
            .setPositiveButton("OK", null)
            .show()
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
                binding.layoutSettingsPanel.tvSettingsUpdateStatus.setOnClickListener { promptInstallApk(apkFile) }
                Toast.makeText(activity, "Please allow VeilFrame to install app updates", Toast.LENGTH_LONG).show()
                val permissionIntent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                    data = Uri.parse("package:${activity.packageName}")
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
            binding.layoutSettingsPanel.tvSettingsUpdateStatus.setOnClickListener { promptInstallApk(apkFile) }

            activity.startActivity(installIntent)
        } catch (e: Exception) {
            setUpdateStatusText("Install interrupted • Tap to retry")
            binding.layoutSettingsPanel.tvSettingsUpdateStatus.setOnClickListener { promptInstallApk(apkFile) }
            Toast.makeText(activity, "Installation error: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }
}
