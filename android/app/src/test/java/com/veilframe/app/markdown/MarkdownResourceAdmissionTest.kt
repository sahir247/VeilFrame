package com.veilframe.app.markdown
import org.junit.Assert.*
import org.junit.Test

class MarkdownResourceAdmissionTest {
    @Test fun resourceMustBelongToCurrentDocument() {
        assertTrue(MarkdownResourceAdmission.matchesBase("content://test/one", "content://test/one"))
        assertFalse(MarkdownResourceAdmission.matchesBase("content://test/one", "content://test/two"))
        assertFalse(MarkdownResourceAdmission.matchesBase(null, null))
    }
    @Test fun onlyBundledHttpsOriginMayResolvePrivateResources() {
        assertTrue(MarkdownResourceAdmission.isLocalOrigin("https", "appassets.androidplatform.net", -1))
        assertFalse(MarkdownResourceAdmission.isLocalOrigin("http", "appassets.androidplatform.net", -1))
        assertFalse(MarkdownResourceAdmission.isLocalOrigin("https", "example.com", 443))
        assertFalse(MarkdownResourceAdmission.isLocalOrigin("https", "appassets.androidplatform.net", 8443))
    }
    @Test fun pathsRejectAbsoluteTraversalAndBackslashVariants() {
        for (p in listOf("../a.png", "a/../b.png", "..\\a.png", "/a.png", "C:\\a.png", "a\u0000.png"))
            assertTrue(p, MarkdownResourceAdmission.isUnsafePath(p))
        assertFalse(MarkdownResourceAdmission.isUnsafePath("images/my photo.png"))
    }
}
