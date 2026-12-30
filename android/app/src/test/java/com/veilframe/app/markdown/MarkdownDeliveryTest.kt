package com.veilframe.app.markdown

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class MarkdownDeliveryTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun lateRenderCannotClaimANewerDocumentOrPrintTwice() {
        val requests = MarkdownRenderRequests()
        val previous = requests.start(MarkdownTheme.DARK)
        val selected = requests.start(MarkdownTheme.LIGHT)
        assertNull(requests.takePrint(previous))
        assertEquals(MarkdownTheme.LIGHT, requests.takePrint(selected))
        assertNull(requests.takePrint(selected))
        val abandoned = requests.start(MarkdownTheme.DARK)
        requests.invalidate()
        assertFalse(requests.matches(abandoned))
        assertNull(requests.takePrint(abandoned))
    }

    @Test fun sameNameSharesKeepIndependentContents() = runBlocking {
        val files = mutableListOf<File>()
        for (text in listOf("first", "second")) {
            deliverMarkdownAttachment(temp.root, "notes.md", { file, _ -> file.writeText(text) }) {
                files.add(it)
            }
        }
        assertNotEquals(files.first(), files.last())
        assertEquals(listOf("first", "second"), files.map { it.readText() })
    }

    @Test fun failedOrStaleSharesLeaveNoAttachment() = runBlocking {
        deliverMarkdownAttachment(temp.root, "notes.md", { file, _ -> file.writeText("old") }) { false }
        try {
            deliverMarkdownAttachment(temp.root, "notes.docx", { file, _ ->
                file.writeText("partial")
                throw IOException("storage full")
            }) { error("Partial output was shared") }
            fail("Expected IO failure")
        } catch (_: IOException) {}
        assertTrue(temp.root.listFiles().orEmpty().isEmpty())
    }
}
