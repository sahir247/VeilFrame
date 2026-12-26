package com.veilframe.app.markdown

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory

class MarkdownWordIntegrityTest {
    @get:Rule val dir = TemporaryFolder()

    private fun text(source: String): String {
        val file = dir.newFile()
        MarkdownDocxExporter.exportToDocx(source, file)
        return ZipFile(file).use { zip ->
            zip.getInputStream(zip.getEntry("word/document.xml")).use {
                DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(it).documentElement.textContent
            }
        }
    }

    @Test fun manySiblingRunsDoNotExhaustStack() {
        val runs = MarkdownDocxExporter.parseInline("`item` ".repeat(3000))
        assertEquals(3000, runs.count { it.isCode && it.text == "item" })
    }

    @Test fun comparisonsGenericCodeAndHeadingSurviveExport() {
        val result = text("# C#\nUse `List<String>` when 1 < x and y > 2.")
        assertTrue(result.contains("C#"))
        assertTrue(result.contains("List<String>"))
        assertTrue(result.contains("1 < x and y > 2"))
    }

    @Test fun mixedLineMathDelimitersDoNotSwallowFollowingParagraphs() {
        val result = text("\$\$a +\nb$$\n**Following**")
        assertTrue(result.contains("a +"))
        assertTrue(result.contains("Following"))
        assertFalse(result.contains("**Following**"))
    }

    @Test fun xmlControlsFromPastedLogsCannotCorruptWordPackage() {
        val result = text("Log\u000cpage two 📝\u0001")
        assertTrue(result.contains("page two 📝"))
    }
}
