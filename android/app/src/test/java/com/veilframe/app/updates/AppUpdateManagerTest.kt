package com.veilframe.app.updates

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateManagerTest {

    @Test
    fun testCanonicalizeJsonForSigning_RecursiveDeterministicOrdering() {
        // Document with keys in random order and nested objects in reverse order
        val json1 = JSONObject().apply {
            put("versionName", "2.2.8")
            put("versionCode", 228)
            put("signature", "SIGNATURE_TO_BE_STRIPPED")
            put("apk", JSONObject().apply {
                put("size", 12345678L)
                put("sha256", "abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789")
            })
            put("metadata", JSONObject().apply {
                put("z_key", "last")
                put("a_key", "first")
                put("nested_array", JSONArray().apply {
                    put(JSONObject().apply {
                        put("order", 2)
                        put("name", "beta")
                    })
                    put(JSONObject().apply {
                        put("name", "alpha")
                        put("order", 1)
                    })
                })
            })
        }

        // Document with identical data but inserted in completely different key order
        val json2 = JSONObject().apply {
            put("metadata", JSONObject().apply {
                put("a_key", "first")
                put("nested_array", JSONArray().apply {
                    put(JSONObject().apply {
                        put("name", "beta")
                        put("order", 2)
                    })
                    put(JSONObject().apply {
                        put("order", 1)
                        put("name", "alpha")
                    })
                })
                put("z_key", "last")
            })
            put("apk", JSONObject().apply {
                put("sha256", "abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789")
                put("size", 12345678L)
            })
            put("versionCode", 228)
            put("versionName", "2.2.8")
            put("signature", "DIFFERENT_SIGNATURE_STILL_STRIPPED")
        }

        val canonicalBytes1 = AppUpdateManager.canonicalizeJsonForSigning(json1)
        val canonicalBytes2 = AppUpdateManager.canonicalizeJsonForSigning(json2)

        val str1 = String(canonicalBytes1, Charsets.UTF_8)
        val str2 = String(canonicalBytes2, Charsets.UTF_8)

        // Must be byte-for-byte identical
        assertArrayEquals("Canonical JSON bytes must be strictly deterministic", canonicalBytes1, canonicalBytes2)
        assertEquals(str1, str2)

        // Must exclude top-level signature
        assertFalse("Must strip top-level signature", str1.contains("SIGNATURE_TO_BE_STRIPPED"))
        assertFalse("Must strip top-level signature", str1.contains("DIFFERENT_SIGNATURE_STILL_STRIPPED"))

        // Must preserve sorted nested structure
        val expected = "{\"apk\":{\"sha256\":\"abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789\",\"size\":12345678},\"metadata\":{\"a_key\":\"first\",\"nested_array\":[{\"name\":\"beta\",\"order\":2},{\"name\":\"alpha\",\"order\":1}],\"z_key\":\"last\"},\"versionCode\":228,\"versionName\":\"2.2.8\"}"
        assertEquals(expected, str1)
    }

    @Test
    fun testCanonicalizeJsonForSigning_PrimitivesAndNulls() {
        val json = JSONObject().apply {
            put("bool_val", true)
            put("null_val", JSONObject.NULL)
            put("double_val", 42.0)
            put("unicode_val", "VeilFrame [Secure] 视频")
        }

        val canonicalStr = String(AppUpdateManager.canonicalizeJsonForSigning(json), Charsets.UTF_8)
        val expected = "{\"bool_val\":true,\"double_val\":42,\"null_val\":null,\"unicode_val\":\"VeilFrame [Secure] 视频\"}"
        assertEquals(expected, canonicalStr)
    }

    @Test
    fun testCanonicalizeJsonForSigning_MatchesPythonEnsureAsciiFalseForSlashesControlAndUnicode() {
        val json = JSONObject().apply {
            put("path/key", "a/b \"q\" \\ \b\u000C\n\r\t\u0007\u001B 0.5×–2× ⅓ ½ ⅔ ≤ →")
        }
        val canonicalStr = String(AppUpdateManager.canonicalizeJsonForSigning(json), Charsets.UTF_8)
        val expected = "{\"path/key\":\"a/b \\\"q\\\" \\\\ \\b\\f\\n\\r\\t\\u0007\\u001b 0.5×–2× ⅓ ½ ⅔ ≤ →\"}"
        assertEquals("Forward slashes must NOT be escaped as \\/ (matches Python json.dumps)", expected, canonicalStr)
        assertFalse(canonicalStr.contains("\\/"))
    }

    @Test
    fun testIsAllowedUpdateUrl_RepositoryPinning() {
        // Valid official VeilFrame repository URLs
        assertTrue(AppUpdateManager.isAllowedUpdateUrl("https://raw.githubusercontent.com/sahir247/VeilFrame/main/android/update.json"))
        assertTrue(AppUpdateManager.isAllowedUpdateUrl("https://raw.githubusercontent.com/sahir247/VeilFrame/v2.2.6/android/update.json"))
        assertTrue(AppUpdateManager.isAllowedUpdateUrl("https://api.github.com/repos/sahir247/VeilFrame/releases/latest"))
        assertTrue(AppUpdateManager.isAllowedUpdateUrl("https://objects.githubusercontent.com/github-production-release-asset-2e65be/123456?token=xyz"))
        assertTrue(AppUpdateManager.isAllowedUpdateUrl("https://release-assets.githubusercontent.com/123456/VeilFrame-v2.2.7.apk?token=xyz"))
        assertTrue(AppUpdateManager.isAllowedUpdateUrl("https://github-releases.githubusercontent.com/123456/VeilFrame-v2.2.7.apk"))

        // Blocked: Third-party or attacker GitHub repositories
        assertFalse("Block attacker raw GitHub", AppUpdateManager.isAllowedUpdateUrl("https://raw.githubusercontent.com/attacker/malicious/main/update.json"))
        assertFalse("Block attacker api GitHub", AppUpdateManager.isAllowedUpdateUrl("https://api.github.com/repos/attacker/malicious/releases"))
        assertFalse("Block attacker release download", AppUpdateManager.isAllowedUpdateUrl("https://github.com/attacker/malicious/releases/download/v1.0/trojan.apk"))

        // Blocked: Insecure HTTP or spoofed domains
        assertFalse("Block HTTP", AppUpdateManager.isAllowedUpdateUrl("http://raw.githubusercontent.com/sahir247/VeilFrame/main/android/update.json"))
        assertFalse("Block spoofed domain", AppUpdateManager.isAllowedUpdateUrl("https://attacker-domain.com/sahir247/VeilFrame/main/android/update.json"))
        assertFalse("Block custom port", AppUpdateManager.isAllowedUpdateUrl("https://raw.githubusercontent.com:8443/sahir247/VeilFrame/main/android/update.json"))
    }

    @Test
    fun testVerifyManifestSignature_RejectsUnsignedOrMalformed() {
        val unsignedJson = JSONObject().apply {
            put("versionCode", 227)
            put("versionName", "2.2.7")
        }
        assertFalse("Unsigned manifest must fail verification", AppUpdateManager.verifyManifestSignature(unsignedJson))

        val malformedSigJson = JSONObject().apply {
            put("versionCode", 227)
            put("versionName", "2.2.7")
            put("signature", "invalid-base64-not-ed25519")
        }
        assertFalse("Malformed signature must fail verification", AppUpdateManager.verifyManifestSignature(malformedSigJson))
    }

    @Test
    fun testVerifyManifestSignature_PreApi33FailClosedOrInvalidSignature() {
        val logs = mutableListOf<String>()
        val jsonWithInvalidSig = JSONObject().apply {
            put("versionCode", 228)
            put("versionName", "2.2.8")
            put("signature", java.util.Base64.getEncoder().encodeToString(ByteArray(64) { 0x01 }))
        }
        val result = AppUpdateManager.verifyManifestSignature(jsonWithInvalidSig) { log ->
            logs.add(log)
        }
        assertFalse("Manifest with invalid signature or on pre-API 33 must fail closed", result)
        assertTrue(
            "Must log either INVALID signature, algorithm unavailable, or exception",
            logs.any { it.contains("INVALID") || it.contains("unavailable") || it.contains("fail-closed") || it.contains("exception") }
        )
    }

    @Test
    fun testCheckManifestSignature_DistinguishesAbsentFromInvalid() {
        val unsignedJson = JSONObject().apply {
            put("versionCode", 227)
        }
        assertEquals(AppUpdateManager.ManifestSignatureStatus.Absent, AppUpdateManager.checkManifestSignature(unsignedJson))

        val invalidSigJson = JSONObject().apply {
            put("versionCode", 227)
            put("signature", "invalid-base64-not-ed25519")
        }
        assertEquals(AppUpdateManager.ManifestSignatureStatus.Invalid, AppUpdateManager.checkManifestSignature(invalidSigJson))
    }

    @Test
    fun testShouldAcceptManifestSignatureStatus_RequiresValidSignature() {
        assertTrue(AppUpdateManager.shouldAcceptManifestSignatureStatus(AppUpdateManager.ManifestSignatureStatus.Valid))
        assertFalse(
            "Unsigned production manifest metadata must not be trusted",
            AppUpdateManager.shouldAcceptManifestSignatureStatus(AppUpdateManager.ManifestSignatureStatus.Absent)
        )
        assertFalse(AppUpdateManager.shouldAcceptManifestSignatureStatus(AppUpdateManager.ManifestSignatureStatus.Invalid))
    }

    @Test
    fun testAppUpdateDownloadService_BackgroundPromotionConstants() {
        assertEquals("com.veilframe.action.PROMOTE_UPDATE_TO_BACKGROUND", AppUpdateDownloadService.ACTION_PROMOTE_TO_BACKGROUND)
        assertEquals("extra_run_in_background", AppUpdateDownloadService.EXTRA_RUN_IN_BACKGROUND)
        assertFalse(AppUpdateDownloadService.isDownloading)
        assertFalse(AppUpdateDownloadService.shouldPromoteToBackground(downloading = false, cancelling = false))
        assertFalse(AppUpdateDownloadService.shouldPromoteToBackground(downloading = true, cancelling = true))
        assertFalse(AppUpdateDownloadService.shouldPromoteToBackground(downloading = false, cancelling = true))
        assertTrue(AppUpdateDownloadService.shouldPromoteToBackground(downloading = true, cancelling = false))
    }

    @Test
    fun testVerifyEd25519Bytes_NativeApi33VerifiesProvisionedKeyAndRejectsOffCurveOrTamper() {
        assertTrue(
            "Embedded Ed25519 public key must be provisioned and on Curve25519",
            AppUpdateManager.isEmbeddedSigningKeyProvisioned()
        )
        val embeddedPubBytes = java.util.Base64.getDecoder().decode(AppUpdateManager.EMBEDDED_MANIFEST_ED25519_PUBLIC_KEY)
        assertTrue(AppUpdateManager.isValidEd25519PublicKey(embeddedPubBytes))

        // Verify the real signed android/update.json shipped in the repo
        val updateJsonFile = listOf(
            java.io.File("update.json"),
            java.io.File("../update.json"),
            java.io.File("android/update.json")
        ).firstOrNull { it.isFile }
        assertNotNull("android/update.json must exist", updateJsonFile)
        val repoManifest = JSONObject(updateJsonFile!!.readText(Charsets.UTF_8))
        assertEquals(
            AppUpdateManager.ManifestSignatureStatus.Valid,
            AppUpdateManager.checkManifestSignature(repoManifest)
        )
        val tamperedRepoManifest = JSONObject(repoManifest.toString()).apply {
            put("sha256", "0".repeat(64))
        }
        assertEquals(
            AppUpdateManager.ManifestSignatureStatus.Invalid,
            AppUpdateManager.checkManifestSignature(tamperedRepoManifest)
        )

        // Fresh JCA Ed25519 keypair round-trip + tamper + off-curve placeholder rejection
        val kpg = java.security.KeyPairGenerator.getInstance("Ed25519")
        val kp = kpg.generateKeyPair()
        val spkiBytes = kp.public.encoded
        val manifest = JSONObject().apply {
            put("versionCode", 231)
            put("versionName", "2.3.1")
            put("sha256", "a".repeat(64))
        }
        val canonical = AppUpdateManager.canonicalizeJsonForSigning(manifest)
        val signer = java.security.Signature.getInstance("Ed25519").apply {
            initSign(kp.private)
            update(canonical)
        }
        val sig = signer.sign()

        assertTrue(AppUpdateManager.verifyEd25519Bytes(spkiBytes, canonical, sig))
        val tampered = canonical.copyOf().apply { this[2] = (this[2].toInt() xor 0x01).toByte() }
        assertFalse(AppUpdateManager.verifyEd25519Bytes(spkiBytes, tampered, sig))
        val badSig = sig.copyOf().apply { this[0] = (this[0].toInt() xor 0xFF).toByte() }
        assertFalse(AppUpdateManager.verifyEd25519Bytes(spkiBytes, canonical, badSig))

        val signedManifest = JSONObject(manifest.toString()).apply {
            put("signature", java.util.Base64.getEncoder().encodeToString(sig))
        }
        assertTrue(AppUpdateManager.verifyManifestSignatureWithKey(signedManifest, spkiBytes))

        val legacyOffCurveBytes = java.util.Base64.getDecoder().decode(
            "MCowBQYDK2VwAyEAm+y6kG/gWd7rU6B6z7VpW3rM5s+bL1/uP4V5mK3Q0G8="
        )
        assertFalse("Off-curve key must be rejected explicitly", AppUpdateManager.isValidEd25519PublicKey(legacyOffCurveBytes))
        assertFalse(AppUpdateManager.verifyEd25519Bytes(legacyOffCurveBytes, canonical, sig))
        assertFalse(AppUpdateManager.verifyEd25519Bytes(byteArrayOf(1, 2, 3), canonical, sig))

        val secLogs = mutableListOf<String>()
        assertFalse(
            AppUpdateManager.verifyManifestSignatureWithKey(
                manifestJson = signedManifest,
                publicKeyX509 = legacyOffCurveBytes,
                onLog = { secLogs.add(it) }
            )
        )
        assertTrue("Must log explicit curve validation failure", secLogs.any { it.contains("failed curve validation") })
    }

    @Test
    fun resolveSignedIdentityPreventsCrossManifestMixingRegardlessOfAssetOrder() {
        val main231 = AppUpdateManager.Companion.VerifiedUpdateIdentity(
            versionCode = 231L,
            versionName = "2.3.1",
            tagName = "v2.3.1",
            apkName = "VeilFrame-android-arm64.apk",
            expectedSha256 = "1".repeat(64),
            changelog = "old",
        )
        val release232 = AppUpdateManager.Companion.VerifiedUpdateIdentity(
            versionCode = 232L,
            versionName = "2.3.2",
            tagName = "v2.3.2",
            apkName = "VeilFrame-android-arm64-v8a.apk",
            expectedSha256 = "2".repeat(64),
            changelog = "new",
        )
        val chosen = AppUpdateManager.selectSignedIdentity(main231, release232)
        assertEquals(release232, chosen)

        val apkAsset = JSONObject()
            .put("name", "VeilFrame-android-arm64-v8a.apk")
            .put("browser_download_url", "https://github.com/sahir247/VeilFrame/releases/download/v2.3.2/VeilFrame-android-arm64-v8a.apk")
            .put("size", 12345L)
            .put("digest", "sha256:" + "2".repeat(64))
        val manifestAsset = JSONObject()
            .put("name", "update.json")
            .put("browser_download_url", "https://github.com/sahir247/VeilFrame/releases/download/v2.3.2/update.json")

        val orderA = org.json.JSONArray().put(apkAsset).put(manifestAsset)
        val orderB = org.json.JSONArray().put(manifestAsset).put(apkAsset)
        val resA = AppUpdateManager.resolveReleaseAssetSelection(chosen, "v2.3.2", "", orderA)
        val resB = AppUpdateManager.resolveReleaseAssetSelection(chosen, "v2.3.2", "", orderB)
        assertEquals(resA.downloadUrl, resB.downloadUrl)
        assertEquals("VeilFrame-android-arm64-v8a.apk", resA.apkName)
        assertEquals(232L, resA.versionCode)
        assertEquals("2".repeat(64), resA.expectedSha256)

        // Missing matching APK stays empty instead of picking another APK or faking up-to-date.
        val missing = AppUpdateManager.resolveReleaseAssetSelection(
            chosen,
            "v2.3.2",
            "",
            org.json.JSONArray().put(
                JSONObject()
                    .put("name", "VeilFrame-android-arm64.apk")
                    .put("browser_download_url", "https://example.invalid/old.apk")
            ),
        )
        assertEquals("", missing.downloadUrl)
        assertEquals(232L, missing.versionCode)
    }
}
