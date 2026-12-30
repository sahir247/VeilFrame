package com.veilframe.app.cv.segmentation.rembg

import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RembgModelInstallTest {
    @get:Rule val directory = TemporaryFolder()

    private fun artifact(name: String, existing: Boolean = true): Pair<File, File> {
        val live = File(directory.root, name)
        if (existing) live.writeText("old $name")
        return directory.newFile("$name.part").apply { writeText("new $name") } to live
    }

    @Test fun failedGraphMoveRestoresInstalledWeights() {
        val weights = artifact("weights")
        val graph = artifact("graph")
        check(graph.first.delete())
        assertThrows(IOException::class.java) {
            installRembgArtifacts(listOf(weights, graph), {}) { error("must not verify") }
        }
        assertEquals("old weights", weights.second.readText())
        assertEquals("old graph", graph.second.readText())
        assertEquals(2, directory.root.listFiles().orEmpty().size)
    }

    @Test fun cancellationDuringVerificationRestoresPair() {
        val weights = artifact("weights")
        val graph = artifact("graph")
        assertThrows(CancellationException::class.java) {
            installRembgArtifacts(listOf(weights, graph), {}) {
                assertEquals("new weights", weights.second.readText())
                assertEquals("new graph", graph.second.readText())
                throw CancellationException("cancel")
            }
        }
        assertEquals("old weights", weights.second.readText())
        assertEquals("old graph", graph.second.readText())
        assertEquals(2, directory.root.listFiles().orEmpty().size)
    }

    @Test fun failedFreshInstallLeavesNoPartialModel() {
        val weights = artifact("weights", existing = false)
        assertThrows(IllegalStateException::class.java) {
            installRembgArtifacts(listOf(weights), {}) { error("verification failed") }
        }
        assertFalse(weights.second.exists())
    }

    @Test fun successfulReplacementKeepsOnlyNewBytes() {
        val weights = artifact("weights")
        installRembgArtifacts(listOf(weights), {}) { assertEquals("new weights", weights.second.readText()) }
        assertEquals(listOf(weights.second), directory.root.listFiles().orEmpty().toList())
    }
}
