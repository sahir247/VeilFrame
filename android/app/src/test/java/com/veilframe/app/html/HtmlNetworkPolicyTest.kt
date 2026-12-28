package com.veilframe.app.html

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class HtmlNetworkPolicyTest {
    @Test fun ignoresPlainLinksCommentsAndDataUris() {
        val doc = HtmlDocument(
            """
            <!doctype html>
            <html>
              <head>
                <link rel="canonical" href="https://example.com/page">
                <!-- <script src="https://ignored-comment.example/x.js"></script> -->
              </head>
              <body>
                <a href="https://github.com/sahir247/VeilFrame">Repo</a>
                <img src="data:image/svg+xml,<svg xmlns='http://www.w3.org/2000/svg'></svg>">
                <p>We did not use fetch("https://prose.example/api").</p>
                <script>const url = "https://literal-only.example/doc";</script>
              </body>
            </html>
            """.trimIndent(),
            "offline.html",
        )
        val info = HtmlNetworkPolicy.detect(doc)
        assertFalse(info.needed)
        assertTrue(info.hosts.isEmpty())
        assertFalse(info.hasDynamicRequests)
    }

    @Test fun detectsExternalSubresourcesCssAndDynamicScriptRequests() {
        val doc = HtmlDocument(
            """
            <!doctype html>
            <html>
              <head>
                <link rel="stylesheet" href="https://fonts.googleapis.com/css2?family=Inter">
                <script src="https://cdn.example.com/lib.js"></script>
                <style>
                  @import "https://styles.example.com/base.css";
                  body { background: url(//img.example.com/bg.webp); }
                </style>
              </head>
              <body>
                <img srcset="https://a.example.com/1.png 1x, http://b.example.com/2.png 2x">
                <script>fetch(dynamicEndpoint);</script>
              </body>
            </html>
            """.trimIndent(),
            "online.html",
            mapOf(
                "local.css" to HtmlDocument.Resource("text/css", ".x{background:url('https://cssres.example.com/a.png')}".toByteArray()),
            ),
        )
        val info = HtmlNetworkPolicy.detect(doc)
        assertTrue(info.needed)
        assertTrue(info.hasDynamicRequests)
        assertTrue(info.hasInsecureHttp)
        assertTrue(info.hosts.containsAll(listOf(
            "fonts.googleapis.com",
            "cdn.example.com",
            "styles.example.com",
            "img.example.com",
            "a.example.com",
            "b.example.com",
            "cssres.example.com",
        )))
    }

    @Test fun realVeilFrameAsciiQrHtmlStaysOfflineAndScansQuickly() {
        val candidate = listOf(
            File("../scratch/VeilFrame-ASCII-QR.html"),
            File("../../scratch/VeilFrame-ASCII-QR.html"),
            File("scratch/VeilFrame-ASCII-QR.html"),
        ).firstOrNull { it.isFile }
        assumeTrue("scratch/VeilFrame-ASCII-QR.html not present", candidate != null)
        val doc = HtmlDocument(HtmlDocument.decode(candidate!!.readBytes()), candidate.name)
        val startMs = System.nanoTime()
        val info = HtmlNetworkPolicy.detect(doc)
        val elapsedMs = (System.nanoTime() - startMs) / 1_000_000L
        assertFalse("Expected offline self-contained HTML, got $info", info.needed)
        assertTrue("Expected fast linear scan (<1000 ms), took ${elapsedMs}ms", elapsedMs < 1000L)
    }
}
