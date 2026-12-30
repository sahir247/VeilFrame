package com.veilframe.app.media.refine

/** A brush segment in the untrimmed editor's own coordinate system. */
internal data class CutoutStroke(val width: Int, val height: Int,
    val x1: Float, val y1: Float, val x2: Float, val y2: Float,
    val radius: Float, val restore: Boolean) {
    init {
        require(width > 0 && height > 0 && radius.isFinite() && radius > 0f &&
            listOf(x1, y1, x2, y2).all { it.isFinite() })
    }
}

/**
 * Separate semantic undo history: eviction of bitmap snapshots must not erase
 * older committed strokes from the original-resolution export.
 */
internal class BrushReplayJournal(private val limit: Int = Int.MAX_VALUE) {
    init { require(limit>0) }
    private val groups = ArrayList<List<CutoutStroke>>()
    private val redo = ArrayList<List<CutoutStroke>>()
    private val pending = ArrayList<CutoutStroke>()
    private var segments = 0
    /** Admit before mutating pixels. A failed admission never destroys earlier edits. */
    fun append(stroke: CutoutStroke): Boolean {
        val retiring=redo.sumOf { it.size }
        if(segments-retiring>=limit) return false
        // Append first: if allocation fails, prior history is still intact.
        try { pending.add(stroke) } catch (_: OutOfMemoryError) { return false }
        if(redo.isNotEmpty()) {
            segments-=retiring
            redo.clear()
        }
        segments++
        return true
    }

    fun commit() {
        if (pending.isEmpty()) return
        groups.add(pending.toList())
        pending.clear()
    }

    fun undo() {
        if (groups.isEmpty()) return
        check(pending.isEmpty())
        redo.add(groups.removeAt(groups.lastIndex))
    }

    fun redo() {
        if (redo.isEmpty()) return
        groups.add(redo.removeAt(redo.lastIndex))
    }

    fun snapshot(): List<CutoutStroke> = groups.flatten() + pending

    fun clear() {
        groups.clear(); redo.clear(); pending.clear()
        segments = 0
    }
}
