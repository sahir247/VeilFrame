package com.veilframe.app.ui.dock

internal enum class FloatingActionState {
    EMPTY,
    READY,
    PROCESSING,
    COMPLETED,
}

internal data class ImageDockOwnership(
    val floating: Boolean,
    val inlineExecute: Boolean,
    val inlineResult: Boolean
)

/** A single owner per action; completed inline Execute is a distinct reprocess action. */
internal fun imageDockOwnership(state: FloatingActionState, atBottom: Boolean): ImageDockOwnership =
    when (state) {
        FloatingActionState.EMPTY -> ImageDockOwnership(true, false, false)
        FloatingActionState.READY, FloatingActionState.PROCESSING ->
            ImageDockOwnership(!atBottom, atBottom, false)
        FloatingActionState.COMPLETED -> ImageDockOwnership(!atBottom, true, atBottom)
    }
