package com.veilframe.app.pdf.ui

import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView

/** Small lists retain move animations. Large lists use linear positional updates without expensive move detection. */
internal fun <T> dispatchPdfListUpdate(
    adapter: RecyclerView.Adapter<*>, before: List<T>, after: List<T>, sequencePayload: Any
) {
    if (before == after) return
    if (maxOf(before.size, after.size) > 512) {
        val shared = minOf(before.size, after.size)
        if (before.size > shared) adapter.notifyItemRangeRemoved(shared, before.size - shared)
        if (after.size > shared) adapter.notifyItemRangeInserted(shared, after.size - shared)
        changedPdfPositions(before, after).forEach { range ->
            // Positional replacement requires a full bind, never an order-only payload.
            adapter.notifyItemRangeChanged(range.first, range.last - range.first + 1)
        }
        if (shared > 0) adapter.notifyItemRangeChanged(0, shared, sequencePayload)
        return
    }
    val result = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
        override fun getOldListSize() = before.size
        override fun getNewListSize() = after.size
        override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int) =
            before[oldItemPosition] == after[newItemPosition]
        override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int) = true
    }, true)
    result.dispatchUpdatesTo(adapter)
    if (after.isNotEmpty()) adapter.notifyItemRangeChanged(0, after.size, sequencePayload)
}

/** Changed positions in the common prefix, coalesced in O(n); tails are structural updates. */
internal fun <T> changedPdfPositions(before: List<T>, after: List<T>): List<IntRange> {
    val ranges = mutableListOf<IntRange>()
    val shared = minOf(before.size, after.size)
    var start = -1
    for (index in 0 until shared) {
        if (before[index] != after[index]) {
            if (start == -1) start = index
        } else if (start != -1) {
            ranges.add(start until index)
            start = -1
        }
    }
    if (start != -1) ranges.add(start until shared)
    return ranges
}
