package com.veilframe.app.html

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class HtmlLinkedFilesTest {
    @Test fun onlyOneDecisionAtATimeAndResolvedPagesGetCheckedAgain() = runBlocking {
        val offline = HtmlDocument("<h1>Hello</h1>")
        assertEquals(HtmlSetupStep.DONE, offline.ensureNetworkInfo().setupStep())
        val both = HtmlDocument("""<img src="logo.png"><script src="https://example.com/app.js"></script>""")
        val info = both.ensureNetworkInfo()
        assertEquals(HtmlSetupStep.FILES, info.setupStep())
        assertEquals(HtmlSetupStep.INTERNET, info.setupStep(filesDecided = true))
        val local = HtmlDocument("""<link rel="stylesheet" href="app.css">""")
        assertEquals(HtmlSetupStep.FILES, local.ensureNetworkInfo().setupStep())
        assertEquals(HtmlSetupStep.DONE, local.ensureNetworkInfo().setupStep(filesDecided = true))
        val updated = HtmlLinkedFiles.collect(local) { _, _ ->
            "@import 'https://example.com/font.css';".toByteArray()
        }
        assertEquals(HtmlSetupStep.INTERNET, updated.ensureNetworkInfo().setupStep())
    }

    @Test fun standaloneDocumentsAndOrdinaryLinksNeedNoSetup() {
        val page = HtmlDocument("""
            <a href="cover.png">link</a><!-- <img src="hidden.jpg"> -->
            <img src="data:image/png;base64,ABC">
            <link rel="canonical" href="style.css"><svg><use href="#symbol"/></svg>
            <style>/* url(unused.jpg) */ .item { background:url(#pattern) }</style>
            <script>const caption = "photo.webp";</script>
        """)
        assertTrue(page.ensureNetworkInfo().missingFiles.isEmpty())
        assertFalse(page.ensureNetworkInfo().needed)
    }

    @Test fun localAndInternetRequestsAreIndependent() {
        val page = HtmlDocument("""
            <link rel="stylesheet" href="css/layout.css?v=1">
            <img srcset="images/one.png 1x, images/two.png 2x">
            <img src="./images/one.png"><script src="app.js"></script>
            <div style="background:url('a%20b.jpg#theme')"></div>
            <img src="https://cdn.example.com/remote.webp">
        """)
        val info = page.ensureNetworkInfo()
        assertEquals(listOf("css/layout.css","images/one.png","images/two.png","app.js","a b.jpg"), info.missingFiles)
        assertEquals(listOf("cdn.example.com"), info.hosts)
    }

    @Test fun autoFollowsOnlyReferencesAndPreservesFoldersAndNewNetworkRequests() = runBlocking {
        val source = HtmlDocument("""<link href="css/site.css" rel="stylesheet"><script src="app.js"></script>""")
        val folder = mapOf(
            "css/site.css" to """@import "theme/dark.css"; p {background:url(../a/pic.jpg)}""",
            "css/theme/dark.css" to """@import "../site.css"; div { background:url(../../b/pic.jpg) }
                @font-face {src:url(https://fonts.example.org/font.woff2)}""",
            "app.js" to """import "./lib/run.js"; fetch("items.json")""",
            "lib/run.js" to """import "../app.js";""",
            "a/pic.jpg" to "a", "b/pic.jpg" to "b", "items.json" to "[]",
            "private.json" to "not referenced",
        )
        val reads = mutableSetOf<String>()
        val page = HtmlLinkedFiles.collect(source) { name, _ ->
            assertTrue(reads.add(name))
            folder[name]?.toByteArray()
        }
        assertEquals(folder.keys - "private.json", reads)
        assertEquals(reads, page.resources.keys)
        assertTrue(page.ensureNetworkInfo().missingFiles.isEmpty())
        assertEquals(listOf("fonts.example.org"), page.ensureNetworkInfo().hosts)
        assertFalse(page.ensureNetworkInfo().hasDynamicRequests)
    }

    @Test fun neverEscapeSelectedFolderOrReadAnUnrelatedScheme() {
        for (raw in listOf("../private.json", "%2e%2e/key.png", ".%2e/key.png", "//host/file.png",
            "a%2fb.png", "C:/test.png", "file:///secret.jpg", "content://private/a.png", "a%5Cb.png",
            "javascript:foo.jpg", "secret.xml", "foo%00.png", "bad%.jpg", "data:image/png,abc.jpg")) {
            assertNull(raw, HtmlLinkedFiles.path(raw))
        }
        assertEquals("images/x+y.jpg", HtmlLinkedFiles.path("../images/x+y.jpg", "css/site.css"))
        assertNull(HtmlLinkedFiles.path("../../images/x.jpg", "css/site.css"))
    }

    @Test fun partialResultsOnlyReportMissingPathsAndNeverGuessAcrossFolders() = runBlocking {
        val page = HtmlLinkedFiles.collect(HtmlDocument("""<img src="pic.jpg"><img src="other/pic.jpg">""")) { path, _ ->
            if (path == "pic.jpg") byteArrayOf(1) else null
        }
        assertNull(OfflineHtml.resolveAsset(page.resources, "/other/pic.jpg", "pic.jpg"))
        assertEquals(listOf("other/pic.jpg"), page.ensureNetworkInfo().missingFiles)
    }

    @Test fun boundedEvenForALargeManifest() = runBlocking {
        val page = HtmlDocument((1..1000).joinToString("") { "<img src='$it.png'>" })
        var count = 0
        val loaded = HtmlLinkedFiles.collect(page) { _, _ -> count++; byteArrayOf(0) }
        assertEquals(64, count)
        assertEquals(64, loaded.resources.size)
        assertTrue(loaded.ensureNetworkInfo().missingFiles.isNotEmpty())
    }
}
