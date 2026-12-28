package com.veilframe.app.html

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HtmlPolicyAndAssetAuditTest {

    @Test
    fun duplicateBasenamesRefuseAmbiguousFlatLookup() {
        val doc = HtmlDocument(
            markup = """<html><body><img src="a/logo.png"><img src="b/logo.png"></body></html>""",
            resources = mapOf("logo.png" to HtmlDocument.Resource("image/png", byteArrayOf(1, 2, 3), flat = true)),
        )
        val info = doc.ensureNetworkInfo()
        assertTrue("logo.png must be marked ambiguous", "logo.png" in info.ambiguousBasenames)
        assertTrue("a/logo.png must stay missing", "a/logo.png" in info.missingFiles)
        assertTrue("b/logo.png must stay missing", "b/logo.png" in info.missingFiles)
        assertNull(
            "Flat basename must not satisfy ambiguous nested path",
            OfflineHtml.resolveAsset(doc.resources, "/a/logo.png", "logo.png", info.ambiguousBasenames),
        )
        // Exact nested path still resolves cleanly
        val nested = mapOf(
            "a/logo.png" to HtmlDocument.Resource("image/png", byteArrayOf(1), flat = false),
            "b/logo.png" to HtmlDocument.Resource("image/png", byteArrayOf(2), flat = false),
        )
        assertNotNull(OfflineHtml.resolveAsset(nested, "/a/logo.png", "logo.png", info.ambiguousBasenames))
    }

    @Test
    fun missingAssetsOverflowSetsOverflowFlagAndSkipAllMissing() {
        val imgs = (1..66).joinToString("") { """<img src="img_$it.png">""" }
        val doc = HtmlDocument("<html><body>$imgs</body></html>")
        val info = doc.ensureNetworkInfo()
        assertEquals(HtmlLinkedFiles.MAX_FILES, info.missingFiles.size)
        assertTrue("66 distinct missing images must set missingFilesOverflow", info.missingFilesOverflow)

        val skipped = doc.withoutMissingFiles()
        assertTrue("Explicit Skip must set skipAllMissing for overflowed references", skipped.skipAllMissing)
    }

    @Test
    fun elevenExternalHostsSetOverflowAndReportRemainder() {
        val imgs = (1..11).joinToString("") { """<img src="https://cdn$it.example.com/a.png">""" }
        val doc = HtmlDocument("<html><body>$imgs</body></html>")
        val info = doc.ensureNetworkInfo()
        assertEquals(10, info.hosts.size)
        assertEquals(11, info.totalDetectedHosts)
        assertTrue("11 hosts must set hostsOverflow", info.hostsOverflow)
        assertTrue("Summary must mention remaining count", info.summary().contains("+1 more detected"))
        assertFalse("WebSockets must be excluded from online CSP", OfflineHtml.CONTENT_POLICY_ONLINE.contains("wss:"))
    }
}
