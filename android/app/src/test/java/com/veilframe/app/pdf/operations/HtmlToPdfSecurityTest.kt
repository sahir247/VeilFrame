package com.veilframe.app.pdf.operations

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class HtmlToPdfSecurityTest {

    @Test
    fun `rejects non-http schemes, localhost, internal hosts, and loopback IP literals`() {
        val blocked = listOf(
            "file:///etc/passwd",
            "content://com.android.contacts/contacts",
            "javascript:alert(1)",
            "http://localhost/admin",
            "http://127.0.0.1:8080/",
            "http://10.0.0.1/router",
            "http://172.16.5.4/internal",
            "http://192.168.1.1/",
            "http://169.254.169.254/latest/meta-data/",
            "http://[::1]/",
            "http://printer.local/",
            "https://service.internal/secret",
            "https://user:pass@example.com/"
        )
        for (url in blocked) {
            assertThrows("Expected block for $url", IllegalArgumentException::class.java) {
                HtmlToPdfConverter.validatePublicWebUrl(url)
            }
            assertThrows("Expected syntax-only block for $url", IllegalArgumentException::class.java) {
                HtmlToPdfConverter.validatePublicWebUrlSyntax(url)
            }
        }
    }

    @Test
    fun `syntax check allows public hostnames without DNS and detects private IP literals`() {
        val ok = HtmlToPdfConverter.validatePublicWebUrlSyntax("https://example.com/docs/page?a=1")
        assertEquals("example.com", ok.host)
        assertTrue(HtmlToPdfConverter.isNumericIpLiteral("127.0.0.1"))
        assertTrue(HtmlToPdfConverter.isNumericIpLiteral("[::1]"))
        assertFalse(HtmlToPdfConverter.isNumericIpLiteral("example.com"))
        assertTrue(HtmlToPdfConverter.isAllowedInlineHtmlSubresource("data:image/png;base64,AAA"))
        assertTrue(HtmlToPdfConverter.isAllowedInlineHtmlSubresource("about:blank"))
        assertFalse(HtmlToPdfConverter.isAllowedInlineHtmlSubresource("http://127.0.0.1/x.png"))
        assertFalse(HtmlToPdfConverter.isAllowedInlineHtmlSubresource("file:///sdcard/secret.txt"))
    }

    @Test
    fun `page count rounds up partial trailing pages`() {
        assertEquals(1, HtmlToPdfConverter.calculatePageCount(0, 1263))
        assertEquals(1, HtmlToPdfConverter.calculatePageCount(1263, 1263))
        assertEquals(2, HtmlToPdfConverter.calculatePageCount(1264, 1263))
        assertEquals(3, HtmlToPdfConverter.calculatePageCount(2600, 1263))
    }

    @Test
    fun `address classifier distinguishes public vs RFC1918, CGNAT, ULA, link-local, and loopback`() {
        assertTrue(HtmlToPdfConverter.isPrivateOrLocalAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))))
        assertTrue(HtmlToPdfConverter.isPrivateOrLocalAddress(InetAddress.getByAddress(byteArrayOf(10, 1, 2, 3))))
        assertTrue(HtmlToPdfConverter.isPrivateOrLocalAddress(InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 0, 1))))
        assertTrue(HtmlToPdfConverter.isPrivateOrLocalAddress(InetAddress.getByAddress(byteArrayOf(169.toByte(), 254.toByte(), 169.toByte(), 254.toByte()))))
        assertTrue(HtmlToPdfConverter.isPrivateOrLocalAddress(InetAddress.getByAddress(byteArrayOf(100, 64, 0, 1))))
        assertFalse(HtmlToPdfConverter.isPrivateOrLocalAddress(InetAddress.getByAddress(byteArrayOf(93.toByte(), 184.toByte(), 216.toByte(), 34))))
    }
}
