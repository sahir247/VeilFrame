package com.veilframe.app.media

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class MotionResultOwnerTest {
    private fun fixture(block: (File,File)->Unit) {
        val dir=kotlin.io.path.createTempDirectory("motion-owner").toFile()
        try {
            val a=File(dir,"a.mp4").apply { writeText("a") }
            val b=File(dir,"b.mp4").apply { writeText("b") }
            block(a,b)
        } finally { dir.deleteRecursively() }
    }

    @Test fun simultaneousSaveIsRejectedAcrossRecreationButPlaybackAndRetryWork() = fixture { a, b ->
        val first = MotionResultOwner {}
        val second = MotionResultOwner {}
        assertTrue(first.adopt(a))
        assertTrue(second.adopt(File(a.parentFile, "./a.mp4")))
        val saving = first.acquirePublication()!!
        assertNull(first.acquirePublication())
        assertNull(second.acquirePublication())
        second.acquireCurrent()!!.release()
        saving.release()
        val retry = second.acquirePublication()!!
        saving.release()
        assertNull(first.acquirePublication())
        first.adopt(b)
        first.acquirePublication()!!.release()
        retry.release()
    }

    @Test fun replacementKeepsLibraryOutputAndInvalidatesOldSelectionToken() = fixture { a,b ->
        val disposed=mutableListOf<File>()
        val owner=MotionResultOwner { disposed.add(it) }
        assertTrue(owner.adopt(a))
        val first=owner.acquireCurrent()!!
        assertTrue(owner.isCurrent(first))
        assertTrue(owner.adopt(b))
        assertFalse(owner.isCurrent(first))
        assertTrue(owner.adopt(a))
        assertFalse(owner.isCurrent(first))
        assertTrue(a.isFile)
        first.release()
        assertTrue(disposed.isEmpty())
        owner.clearSelection()
        assertNull(owner.acquireCurrent())
        assertTrue(a.isFile && b.isFile)
    }

    @Test fun discardIsTerminalAcrossPathAliasesAndWaitsForReaders() = fixture { a,b ->
        val disposed=mutableListOf<File>()
        val owner=MotionResultOwner { disposed.add(it) }
        assertTrue(owner.adopt(a))
        val save=owner.acquireCurrent()!!
        val share=owner.acquireCurrent()!!
        owner.discard()
        assertNull(owner.currentFile)
        assertFalse(owner.adopt(File(a.parentFile,"./a.mp4")))
        assertFalse(owner.isCurrent(save))
        assertTrue(owner.adopt(b))
        save.release()
        assertTrue(disposed.isEmpty())
        share.release()
        share.release()
        assertEquals(listOf(a.absoluteFile.normalize()),disposed)
        assertEquals(b.absoluteFile.normalize(),owner.currentFile)
    }

    @Test fun missingEmptyAndRetiredOutputsCannotBecomeSuccessfulSelections() = fixture { a,b ->
        val owner=MotionResultOwner {}
        assertFalse(owner.adopt(File(a.parentFile,"missing.mp4")))
        b.writeText("")
        assertFalse(owner.adopt(b))
        assertTrue(owner.adopt(a))
        owner.discard()
        assertFalse(owner.adopt(a))
        assertNull(owner.acquireCurrent())
    }

    @Test fun recreationSharesRetirementAndOutstandingReadersAcrossOwners() = fixture { a,b ->
        val disposed=mutableListOf<File>()
        val registry=ResourceLeases<File>(identity=false) { disposed.add(it) }
        val old=MotionResultOwner(registry)
        val recreated=MotionResultOwner(registry)
        assertTrue(old.adopt(a))
        val save=old.acquireCurrent()!!
        assertTrue(recreated.adopt(a))
        val second=recreated.acquireCurrent()!!
        recreated.discard()
        assertNull(old.currentFile)
        assertFalse(old.isCurrent(save))
        assertFalse(old.adopt(a))
        assertTrue(recreated.adopt(b))
        save.release()
        assertTrue(disposed.isEmpty())
        second.release()
        assertEquals(listOf(a.absoluteFile.normalize()),disposed)
        assertFalse(MotionResultOwner(registry).adopt(a))
    }
}
