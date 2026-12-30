package com.veilframe.app.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageEditHistoryTest {
    @Test
    fun undoRedoRestoresSequentialEditsAndReset() {
        val released = mutableListOf<String>()
        val history = ImageEditHistory<String>(
            maxDepth = 5,
            clone = { it },
            release = { released.add(it) },
        )

        var current = "original"
        assertFalse(history.canUndo)
        assertFalse(history.canRedo)

        history.pushBeforeEdit(current)
        current = "cropped"
        history.pushBeforeEdit(current)
        current = "filtered"
        // Simulate Reset Edits followed by Undo recovery
        history.pushBeforeEdit(current)
        current = "original"

        assertTrue(history.canUndo)
        assertEquals("filtered", history.undo(current).also { if (it != null) current = it })
        assertEquals("cropped", history.undo(current).also { if (it != null) current = it })
        assertEquals("original", history.undo(current).also { if (it != null) current = it })
        assertNull(history.undo(current))

        assertTrue(history.canRedo)
        assertEquals("cropped", history.redo(current).also { if (it != null) current = it })

        // New edit must clear redo stack and release discarded snapshots
        history.pushBeforeEdit(current)
        current = "rotated"
        assertFalse(history.canRedo)
        assertTrue(released.containsAll(listOf("filtered", "original")))
    }

    @Test
    fun maxDepthEvictsAndReleasesOldestSnapshot() {
        val released = mutableListOf<Int>()
        val history = ImageEditHistory<Int>(
            maxDepth = 2,
            clone = { it },
            release = { released.add(it) },
        )

        history.pushBeforeEdit(1)
        history.pushBeforeEdit(2)
        history.pushBeforeEdit(3)

        assertEquals(2, history.undoSize)
        assertEquals(listOf(1), released)

        history.clear()
        assertFalse(history.canUndo)
        assertFalse(history.canRedo)
        assertEquals(listOf(1, 3, 2), released)
    }
}
