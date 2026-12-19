package com.veilframe.app.media.refine

import org.junit.Assert.*
import org.junit.Test

class BrushReplayJournalTest {
    private fun stroke(x: Float) = CutoutStroke(100, 100, x, 4f, x, 8f, 4f, false)

    @Test fun replaySurvivesUndoRedoAndBranching() {
        val journal = BrushReplayJournal(4)
        val first = stroke(1f)
        val second = stroke(2f)
        val third = stroke(3f)
        journal.append(first); journal.commit()
        journal.append(second); journal.commit()
        journal.undo()
        assertEquals(listOf(first), journal.snapshot())
        journal.redo()
        assertEquals(listOf(first, second), journal.snapshot())
        journal.undo()
        journal.append(third); journal.commit()
        journal.redo()
        assertEquals(listOf(first, third), journal.snapshot())
    }

    @Test fun rejectedAdmissionPreservesHistoryAndUndo() {
        val journal = BrushReplayJournal(2)
        assertTrue(journal.append(stroke(1f))); journal.commit()
        assertTrue(journal.append(stroke(2f))); journal.commit()
        assertFalse(journal.append(stroke(3f)))
        assertEquals(listOf(stroke(1f),stroke(2f)),journal.snapshot())
        journal.undo()
        assertTrue(journal.append(stroke(3f)));journal.commit()
        assertEquals(listOf(stroke(1f),stroke(3f)),journal.snapshot())
        journal.clear()
        assertEquals(emptyList<CutoutStroke>(), journal.snapshot())
    }

    @Test fun longRefinementDoesNotLoseOriginalResolutionReplay() {
        val journal=BrushReplayJournal()
        repeat(6000) { assertTrue(journal.append(stroke(it.toFloat())));journal.commit() }
        assertEquals(6000,journal.snapshot().size)
        journal.undo()
        assertEquals(5999,journal.snapshot().size)
        journal.redo()
        assertEquals(stroke(5999f),journal.snapshot().last())
    }
}
