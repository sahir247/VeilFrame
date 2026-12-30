package com.veilframe.app.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownSecurityPolicyTest {

    @Test
    fun `strips script tags and contents`() {
        val input = "Hello <script>alert('xss')</script>World"
        val output = MarkdownSecurityPolicy.sanitizeMarkdown(input)
        assertFalse(output.contains("<script", ignoreCase = true))
        assertFalse(output.contains("alert('xss')", ignoreCase = true))
        assertTrue(output.contains("Hello"))
        assertTrue(output.contains("World"))
    }

    @Test
    fun `strips iframe tags and contents`() {
        val input = "Intro <iframe src=\"https://malicious.com\">hidden</iframe> Outro"
        val output = MarkdownSecurityPolicy.sanitizeMarkdown(input)
        assertFalse(output.contains("<iframe", ignoreCase = true))
        assertFalse(output.contains("hidden", ignoreCase = true))
        assertTrue(output.contains("Intro"))
        assertTrue(output.contains("Outro"))
    }

    @Test
    fun `strips dangerous event handlers from tags`() {
        val input = "<img src=\"foo.jpg\" onerror=\"alert(1)\" onload=\"malicious()\" />"
        val output = MarkdownSecurityPolicy.sanitizeMarkdown(input)
        assertFalse(output.contains("onerror", ignoreCase = true))
        assertFalse(output.contains("onload", ignoreCase = true))
        assertFalse(output.contains("alert(1)", ignoreCase = true))
    }

    @Test
    fun `strips javascript pseudo-protocol in links and src`() {
        val input = "<a href=\"javascript:alert(1)\">Click me</a>"
        val output = MarkdownSecurityPolicy.sanitizeMarkdown(input)
        assertFalse(output.contains("javascript:", ignoreCase = true))
    }

    @Test
    fun `preserves safe formatting HTML elements`() {
        val input = "<div><span class=\"bold\">Text</span> <details><summary>More</summary><table><tr><td>Cell</td></tr></table></details></div>"
        val output = MarkdownSecurityPolicy.sanitizeMarkdown(input)
        assertTrue(output.contains("<div"))
        assertTrue(output.contains("<span"))
        assertTrue(output.contains("<details"))
        assertTrue(output.contains("<summary"))
        assertTrue(output.contains("<table>"))
        assertTrue(output.contains("<td>Cell</td>"))
    }

    @Test
    fun `detects remote image resources in HTML and markdown`() {
        val badgeHtml = """<p align="center"><a href="https://github.com"><img src="https://img.shields.io/badge/version-2.2.9-blue.svg" alt="Version 2.2.9" /></a></p>"""
        assertTrue(MarkdownSecurityPolicy.hasRemoteImageResources(badgeHtml))

        val mdImage = "![Diagram](https://example.com/images/arch.png)"
        assertTrue(MarkdownSecurityPolicy.hasRemoteImageResources(mdImage))

        val localImage = "![Local](images/test.png)"
        assertFalse(MarkdownSecurityPolicy.hasRemoteImageResources(localImage))

        val noImages = "# Pure text document\nNo images here."
        assertFalse(MarkdownSecurityPolicy.hasRemoteImageResources(noImages))
    }

    @Test
    fun `strips entity-encoded javascript URIs, SVG, MathML, style, and obfuscated event handlers`() {
        val payloads = listOf(
            """[click](jav&#97;script:alert(1))""",
            """[click](&#x6a;av&#x09;ascript:alert(1))""",
            """<a href="jav&#97;script:alert(1)">x</a>""",
            """<img src="x" &#x6f;nerror="alert(1)" />""",
            """<svg onload="alert(1)"><animate onbegin="alert(1)"/></svg>""",
            """<math><mi href="javascript:alert(1)">x</mi></math>""",
            """<style>body{background:url(javascript:alert(1))}</style>"""
        )
        for (payload in payloads) {
            val out = MarkdownSecurityPolicy.sanitizeMarkdown(payload)
            assertFalse("Must strip javascript protocol from: $out", out.contains("javascript:", ignoreCase = true))
            assertFalse("Must strip onerror handler from: $out", out.contains("onerror", ignoreCase = true))
            assertFalse("Must strip <svg from: $out", out.contains("<svg", ignoreCase = true))
            assertFalse("Must strip <math from: $out", out.contains("<math", ignoreCase = true))
            assertFalse("Must strip <style from: $out", out.contains("<style", ignoreCase = true))
        }
    }

    @Test
    fun `preserves benign prose parentheses and validates markdown URL safety`() {
        val prose = "Read the docs (JavaScript: optional engine notes) for details."
        assertEquals(prose, MarkdownSecurityPolicy.sanitizeMarkdown(prose))
        assertTrue(MarkdownSecurityPolicy.isSafeMarkdownUrl("https://example.com/a(b).png"))
        assertTrue(MarkdownSecurityPolicy.isSafeMarkdownUrl("#heading-1"))
        assertTrue(MarkdownSecurityPolicy.isSafeMarkdownUrl("data:image/png;base64,iVBORw0KGgo="))
        assertFalse(MarkdownSecurityPolicy.isSafeMarkdownUrl("data:image/svg+xml;base64,PHN2Zz4="))
        assertFalse(MarkdownSecurityPolicy.isSafeMarkdownUrl("assets/diagram.svg"))
        assertFalse(MarkdownSecurityPolicy.isSafeMarkdownUrl("jav&#97;script:alert(1)"))
    }

    @Test
    fun `viewer assets enforce strict CSP, pre-KaTeX DOM sanitization, and SVG nav lock`() {
        fun readAsset(rel: String): String {
            val f1 = java.io.File("src/main/$rel")
            val f2 = java.io.File("android/app/src/main/$rel")
            return (if (f1.exists()) f1 else f2).readText()
        }
        val html = readAsset("assets/markdown/viewer.html")
        assertTrue(html.contains("Content-Security-Policy"))
        assertTrue(html.contains("script-src https://appassets.androidplatform.net"))
        assertFalse(html.contains("script-src[^;]*'unsafe-inline'".toRegex()))

        val js = readAsset("assets/markdown/viewer.js")
        assertTrue(js.contains("trust: false"))
        assertFalse(js.contains("trust: true"))
        assertTrue(js.contains("let html = sanitizeHtml(rawHtml);"))
        assertTrue(js.contains("sanitizeSvgFragment(res.svg)"))
    }

    @Test
    fun `unclosed dangerous containers sanitize in linear time without backtracking`() {
        val unclosed = "<script>" + "a".repeat(25_000) + "<style>" + "b".repeat(25_000)
        val startMs = System.nanoTime()
        val output = MarkdownSecurityPolicy.sanitizeMarkdown(unclosed)
        val elapsedMs = (System.nanoTime() - startMs) / 1_000_000L
        assertFalse(output.contains("<script", ignoreCase = true))
        assertFalse(output.contains("<style", ignoreCase = true))
        assertTrue("Expected linear-time sanitize (<500 ms), took ${elapsedMs}ms", elapsedMs < 500L)
    }

    @Test
    fun `decodeHtmlEntities handles double-encoded and numeric entities in single pass`() {
        assertEquals("javascript:", MarkdownSecurityPolicy.decodeHtmlEntities("jav&#97;script&#x3a;"))
        assertEquals("javascript:", MarkdownSecurityPolicy.decodeHtmlEntities("jav&amp;#97;script:"))
        assertEquals("plain text", MarkdownSecurityPolicy.decodeHtmlEntities("plain text"))
    }
}
