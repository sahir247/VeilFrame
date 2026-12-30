package com.veilframe.app.media

/**
 * Bounded Undo/Redo history stack for non-destructive studio edits.
 * Snapshots are cloned on capture and evicted snapshots are explicitly released
 * so owned bitmaps (brush masks, subject cutouts) never leak or alias.
 */
internal class ImageEditHistory<T>(
    private val maxDepth: Int = 15,
    private val clone: (T) -> T,
    private val release: (T) -> Unit = {},
) {
    init {
        require(maxDepth >= 1) { "maxDepth must be >= 1" }
    }

    private val undoStack = ArrayDeque<T>()
    private val redoStack = ArrayDeque<T>()

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()
    val undoSize: Int get() = undoStack.size
    val redoSize: Int get() = redoStack.size

    fun pushBeforeEdit(current: T) {
        undoStack.addLast(clone(current))
        while (undoStack.size > maxDepth) {
            release(undoStack.removeFirst())
        }
        clearStack(redoStack)
    }

    fun undo(current: T): T? {
        val previous = undoStack.removeLastOrNull() ?: return null
        redoStack.addLast(clone(current))
        while (redoStack.size > maxDepth) {
            release(redoStack.removeFirst())
        }
        return previous
    }

    fun redo(current: T): T? {
        val next = redoStack.removeLastOrNull() ?: return null
        undoStack.addLast(clone(current))
        while (undoStack.size > maxDepth) {
            release(undoStack.removeFirst())
        }
        return next
    }

    fun clear() {
        clearStack(undoStack)
        clearStack(redoStack)
    }

    private fun clearStack(stack: ArrayDeque<T>) {
        while (stack.isNotEmpty()) {
            release(stack.removeLast())
        }
    }
}
