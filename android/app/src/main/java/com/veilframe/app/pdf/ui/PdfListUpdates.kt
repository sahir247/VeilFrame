package com.veilframe.app.pdf.ui

import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView

/** Presets operate on bounded snapshots; expensive arbitrary diffs fall back to full binding. */
internal fun <T> dispatchPdfListUpdate(
    adapter: RecyclerView.Adapter<*>, before: List<T>, after: List<T>, sequencePayload: Any
) {
    if (before == after) return
    if (maxOf(before.size, after.size) > 512) {
        adapter.notifyDataSetChanged()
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
