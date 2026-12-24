package com.veilframe.app.tools

import android.net.Uri
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.util.zip.ZipFile

@RunWith(RobolectricTestRunner::class)
class FolderScanReportTest {
    @get:Rule val dir = TemporaryFolder()

    private fun scan(name: String, text: String, enabled: Boolean = true) = runBlocking {
        val file = dir.newFile(name).apply { writeText(text) }
        FolderScannerEngine.scanSingleFile(RuntimeEnvironment.getApplication(), Uri.fromFile(file), name,
            FolderScannerEngine.ScanConfig(calculateHashes = false, detectSecrets = enabled))
    }

    private fun report(result: FolderScannerEngine.ScanResult, format: String): String {
        val out = dir.newFile()
        FolderScannerEngine.exportReport(result, out, format)
        return out.readText()
    }

    @Test fun quickAuditAndUnsupportedFilesNeverClaimClean() {
        for (result in listOf(scan("quick.txt", "notes", false), scan("photo.jpg", "data"))) {
            for (format in listOf("html", "md", "txt")) {
                val output = report(result, format)
                assertFalse(output.contains("Clean"))
                assertTrue(output.contains("Not checked"))
            }
        }
        val checked = scan("notes.txt", "notes")
        assertTrue(report(checked, "html").contains("No matches"))
    }

    @Test fun textIncludesMaskedFindingCountAndZipAgreesWithStandaloneReports() {
        val result = scan("example.txt", "password=1234567890abcdef")
        assertEquals(1, result.totalSecretsFound)
        val text = report(result, "txt")
        assertTrue(text.contains("[ALERT] 1"))
        assertFalse(text.contains("1234567890abcdef"))
        val zip = dir.newFile()
        FolderScannerEngine.exportReport(result, zip, "zip")
        ZipFile(zip).use { archive ->
            for (ext in listOf("json", "md", "csv", "html")) {
                val body = archive.getInputStream(archive.getEntry("report.$ext")).bufferedReader().use { it.readText() }
                assertEquals(report(result, ext), body)
                assertFalse(body.contains("1234567890abcdef"))
            }
        }
    }

    @Test fun failedReadsAndEmptyPartialCsvPreserveCoverage() {
        val failed = runBlocking {
            val missing = dir.newFile("missing.txt").also { it.delete() }
            FolderScannerEngine.scanSingleFile(RuntimeEnvironment.getApplication(), Uri.fromFile(missing), missing.name)
        }
        assertEquals(FolderScannerEngine.ScanStatus.PARTIAL, failed.status)
        assertTrue(report(failed, "html").contains("Not checked"))
        val json = JSONObject(report(failed, "json"))
        assertEquals("UNAVAILABLE", json.getJSONArray("files").getJSONObject(0).getString("content_check"))
        for (res in listOf(failed, failed.copy(totalFiles = 0, files = emptyList()))) {
            val csv = report(res, "csv")
            assertTrue(csv.contains("PARTIAL"))
            assertTrue(csv.contains(requireNotNull(res.statusReason)))
        }
    }
}
