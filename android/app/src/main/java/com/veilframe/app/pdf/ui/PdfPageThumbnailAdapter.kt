package com.veilframe.app.pdf.ui

import android.content.Context
import android.net.Uri
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import com.google.android.material.color.MaterialColors
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.RecyclerView
import com.veilframe.app.R
import com.veilframe.app.databinding.ItemPdfPageThumbnailBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * High-performance RecyclerView adapter rendering visual page previews for PDF extraction,
 * split ranges, reordering, and page deletion.
 */
class PdfPageThumbnailAdapter(
    private val context: Context,
    private val scope: CoroutineScope,
    private val thumbnailLoader: PdfThumbnailLoader,
    private val onPageSelectionChanged: (selectedPages: Set<Int>) -> Unit
) : RecyclerView.Adapter<PdfPageThumbnailAdapter.ThumbnailViewHolder>() {

    private var pdfUri: Uri? = null
    private var totalPages: Int = 0
    private val pageOrder = mutableListOf<Int>()
    private var isOrderModified = false

    private companion object {
        const val ORDER_LABEL_PAYLOAD = "order_label_only"
        const val PAGE_STATE_PAYLOAD = "page_state_only"
    }
    private val selectedPages = mutableSetOf<Int>()
    private val deletedPages = mutableSetOf<Int>()
    private val pageRotations = mutableMapOf<Int, Int>()

    var onPageOrderChanged: ((List<Int>) -> Unit)? = null
    var onPagePreviewRequested: ((Int) -> Unit)? = null

    var isDeleteMode: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            notifyItemRangeChanged(0, itemCount, PAGE_STATE_PAYLOAD)
        }

    var isReorderMode: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            notifyItemRangeChanged(0, itemCount, PAGE_STATE_PAYLOAD)
            notifyItemRangeChanged(0, itemCount, ORDER_LABEL_PAYLOAD)
        }

    var onStartDragListener: ((RecyclerView.ViewHolder) -> Unit)? = null

    fun setDocument(uri: Uri, count: Int, initialSelectedPages: Set<Int> = emptySet()) {
        pdfUri = uri
        totalPages = count
        pageOrder.clear()
        for (i in 1..count) pageOrder.add(i)
        isOrderModified = false
        selectedPages.clear()
        selectedPages.addAll(initialSelectedPages.filter { it in 1..count })
        deletedPages.clear()
        pageRotations.clear()
        notifyDataSetChanged()
        onPageSelectionChanged(selectedPages.toSet())
        onPageOrderChanged?.invoke(pageOrder.toList())
    }

    fun clear() {
        pdfUri = null
        totalPages = 0
        pageOrder.clear()
        isOrderModified = false
        selectedPages.clear()
        deletedPages.clear()
        pageRotations.clear()
        notifyDataSetChanged()
        onPageSelectionChanged(emptySet())
        onPageOrderChanged?.invoke(emptyList())
    }

    fun moveItem(fromPosition: Int, toPosition: Int) {
        if (fromPosition < 0 || fromPosition >= pageOrder.size || toPosition < 0 || toPosition >= pageOrder.size) return
        if (fromPosition == toPosition) return
        val item = pageOrder.removeAt(fromPosition)
        pageOrder.add(toPosition, item)
        refreshReorderedState()
        notifyItemMoved(fromPosition, toPosition)
        val start = minOf(fromPosition, toPosition)
        notifyItemRangeChanged(start, kotlin.math.abs(fromPosition - toPosition) + 1, ORDER_LABEL_PAYLOAD)
        onPageOrderChanged?.invoke(pageOrder.toList())
    }

    fun getPageOrder(): List<Int> = pageOrder.toList()

    private fun refreshReorderedState() {
        // Run once per reorder operation, never once per recycled ViewHolder bind.
        isOrderModified = pageOrder.indices.any { pageOrder[it] != it + 1 }
    }

    fun setPageOrder(newOrder: List<Int>) {
        // Manual sequences can include duplicates or invalid page numbers.
        // Normalize to a permutation: each original page appears exactly once.
        val normalized = LinkedHashSet<Int>(totalPages)
        for (page in newOrder) {
            if (page in 1..totalPages) normalized.add(page)
        }
        for (page in 1..totalPages) normalized.add(page)
        val before = pageOrder.toList()
        pageOrder.clear()
        pageOrder.addAll(normalized)
        refreshReorderedState()
        dispatchPdfListUpdate(this, before, pageOrder.toList(), ORDER_LABEL_PAYLOAD)
        onPageOrderChanged?.invoke(pageOrder.toList())
    }

    fun resetOrder() {
        setPageOrder((1..totalPages).toList())
    }

    private fun replaceMarks(target: MutableSet<Int>, next: Set<Int>) {
        val changed = changedPdfPageRanges(pageOrder, target, next)
        target.clear()
        target.addAll(next)
        changed.forEach { range ->
            notifyItemRangeChanged(range.first, range.last - range.first + 1, PAGE_STATE_PAYLOAD)
        }
        onPageSelectionChanged(target.toSet())
    }

    fun selectAll() = replaceMarks(selectedPages, (1..totalPages).toSet())
    fun deselectAll() = replaceMarks(selectedPages, emptySet())
    fun invertSelection() = replaceMarks(selectedPages, (1..totalPages).filterNot { it in selectedPages }.toSet())
    fun selectPages(pages: Set<Int>) = replaceMarks(selectedPages, pages.filter { it in 1..totalPages }.toSet())
    fun selectOdd() = replaceMarks(selectedPages, (1..totalPages step 2).toSet())
    fun selectEven() = replaceMarks(selectedPages, (2..totalPages step 2).toSet())
    fun markOddForDeletion() = replaceMarks(deletedPages, (1..totalPages step 2).toSet())
    fun markEvenForDeletion() = replaceMarks(deletedPages, (2..totalPages step 2).toSet())
    internal fun restoreDeletionMarks(pages: Set<Int>) = replaceMarks(deletedPages, pages.filter { it in 1..totalPages }.toSet())
    fun clearDeletionMarks() = replaceMarks(deletedPages, emptySet())
    fun markAllForDeletion() = replaceMarks(deletedPages, (1..totalPages).toSet())

    private fun togglePageMark(page: Int, position: Int) {
        val target = if (isDeleteMode) deletedPages else selectedPages
        if (!target.add(page)) target.remove(page)
        notifyItemChanged(position, PAGE_STATE_PAYLOAD)
        onPageSelectionChanged(target.toSet())
    }

    fun getSelectedPages(): Set<Int> = selectedPages.toSet()
    fun getDeletedPages(): Set<Int> = deletedPages.toSet()

    override fun getItemCount(): Int = pageOrder.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ThumbnailViewHolder {
        val binding = ItemPdfPageThumbnailBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return ThumbnailViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ThumbnailViewHolder, position: Int) {
        holder.bind(pageOrder[position], position)
    }

    override fun onBindViewHolder(
        holder: ThumbnailViewHolder, position: Int, payloads: MutableList<Any>
    ) {
        if (payloads.isNotEmpty() && payloads.all { it == ORDER_LABEL_PAYLOAD || it == PAGE_STATE_PAYLOAD }) {
            if (ORDER_LABEL_PAYLOAD in payloads) holder.updateOrderLabel(pageOrder[position], position)
            if (PAGE_STATE_PAYLOAD in payloads) holder.updatePageState(pageOrder[position])
        } else super.onBindViewHolder(holder, position, payloads)
    }

    inner class ThumbnailViewHolder(
        private val binding: ItemPdfPageThumbnailBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        private var renderJob: Job? = null

        private var boundUri: Uri? = null
        private var boundPageNumber: Int = RecyclerView.NO_POSITION
        private var earlierAction = View.NO_ID
        private var laterAction = View.NO_ID

        fun updateOrderLabel(pageNumber: Int, position: Int) {
            val currentPos = position
            val isReordered = isOrderModified
            val isMoved = isReordered && currentPos >= 0 && (currentPos + 1 != pageNumber)

            binding.tvPageNumber.text = if (isReordered && currentPos >= 0) {
                if (isMoved) "#${currentPos + 1} (was p.$pageNumber)" else "Page $pageNumber"
            } else {
                "Page $pageNumber"
            }

            if (isMoved) {
                binding.tvSequenceBadge.visibility = View.VISIBLE
                binding.tvSequenceBadge.text = "#${currentPos + 1}"
            } else {
                binding.tvSequenceBadge.visibility = View.GONE
            }
            updateReorderActions(position)
        }

        private fun updateReorderActions(position: Int) {
            val card = binding.cardPageThumbnail
            if (earlierAction != View.NO_ID) ViewCompat.removeAccessibilityAction(card, earlierAction)
            if (laterAction != View.NO_ID) ViewCompat.removeAccessibilityAction(card, laterAction)
            earlierAction = View.NO_ID
            laterAction = View.NO_ID
            if (!isReorderMode || position !in pageOrder.indices) return
            if (position > 0) {
                earlierAction = ViewCompat.addAccessibilityAction(card, context.getString(R.string.pdf_page_move_earlier)) { _, _ ->
                    moveAccessible(-1)
                }
            }
            if (position < pageOrder.lastIndex) {
                laterAction = ViewCompat.addAccessibilityAction(card, context.getString(R.string.pdf_page_move_later)) { _, _ ->
                    moveAccessible(1)
                }
            }
        }

        private fun moveAccessible(delta: Int): Boolean {
            val current = bindingAdapterPosition
            if (!isReorderMode || current !in pageOrder.indices ||
                pageOrder[current] != boundPageNumber || current + delta !in pageOrder.indices) return false
            moveItem(current, current + delta)
            return true
        }

        fun bind(pageNumber: Int, position: Int) {
            renderJob?.cancel()
            val uri = pdfUri
            boundUri = uri
            boundPageNumber = pageNumber
            binding.pbThumbLoading.visibility = View.GONE
            binding.ivPageThumbnail.setImageDrawable(null)
            if (uri == null) {
                binding.ivPageThumbnail.setImageResource(R.drawable.ic_pdf_file)
                return
            }

            updateOrderLabel(pageNumber, position)

            updatePageState(pageNumber)

            // Fullscreen preview button
            binding.btnPageFullscreen.setOnClickListener {
                if (pdfUri == uri && pageOrder.getOrNull(bindingAdapterPosition) == pageNumber) {
                    onPagePreviewRequested?.invoke(pageNumber)
                }
            }

            binding.cardPageThumbnail.setOnClickListener {
                val current = bindingAdapterPosition
                if (current !in pageOrder.indices || pageOrder[current] != pageNumber) return@setOnClickListener
                if (isReorderMode) onPagePreviewRequested?.invoke(pageNumber)
                else togglePageMark(pageNumber, current)
            }

            binding.cbPageSelected.setOnClickListener {
                val current = bindingAdapterPosition
                if (!isReorderMode && current in pageOrder.indices && pageOrder[current] == pageNumber) {
                    togglePageMark(pageNumber, current)
                }
            }

            // Asynchronously load thumbnail bitmap
            binding.pbThumbLoading.visibility = View.VISIBLE
            binding.ivPageThumbnail.setImageDrawable(null)

            renderJob = scope.launch(Dispatchers.IO) {
                val bmp = thumbnailLoader.loadPageThumbnail(uri, pageNumber - 1)
                withContext(Dispatchers.Main) {
                    if (boundUri != uri || boundPageNumber != pageNumber || pdfUri != uri ||
                        pageOrder.getOrNull(bindingAdapterPosition) != pageNumber) return@withContext
                    binding.pbThumbLoading.visibility = View.GONE
                    if (bmp != null) {
                        binding.ivPageThumbnail.setImageBitmap(bmp)
                    } else {
                        binding.ivPageThumbnail.setImageResource(R.drawable.ic_pdf_file)
                    }
                }
            }
        }

        fun updatePageState(pageNumber: Int) {
            val isSelected = pageNumber in selectedPages && !isDeleteMode && !isReorderMode
            val isDeleted = pageNumber in deletedPages
            val rotation = pageRotations[pageNumber] ?: 0

            binding.cbPageSelected.isChecked = if (isDeleteMode) isDeleted else isSelected

            if (isReorderMode) {
                binding.cbPageSelected.visibility = View.GONE
                binding.ivDragHandle.visibility = View.VISIBLE
                @Suppress("ClickableViewAccessibility")
                binding.ivDragHandle.setOnTouchListener { v, event ->
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> onStartDragListener?.invoke(this)
                        MotionEvent.ACTION_UP -> v.performClick()
                    }
                    true
                }
                // Drag is intentionally initiated only from the explicit handle.
            } else {
                binding.cbPageSelected.visibility = View.VISIBLE
                binding.ivDragHandle.visibility = View.GONE
                @Suppress("ClickableViewAccessibility")
                binding.ivDragHandle.setOnTouchListener(null)
                binding.cardPageThumbnail.setOnLongClickListener(null)
            }

            val strokeDp = context.resources.displayMetrics.density
            if (isSelected) {
                binding.cardPageThumbnail.strokeWidth = (2f * strokeDp).toInt()
                binding.cardPageThumbnail.strokeColor = MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorPrimary)
                binding.cardPageThumbnail.setCardBackgroundColor(MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorSurfaceContainerHigh))
            } else {
                binding.cardPageThumbnail.strokeWidth = 0
                binding.cardPageThumbnail.setCardBackgroundColor(MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorSurfaceContainerLow))
            }

            // Deleted overlay
            binding.overlayDeleted.visibility = if (isDeleted) View.VISIBLE else View.GONE

            // Rotation badge
            if (rotation > 0) {
                binding.tvRotationBadge.visibility = View.VISIBLE
                binding.tvRotationBadge.text = "$rotation°"
            } else {
                binding.tvRotationBadge.visibility = View.GONE
            }
        }

        fun cancelRender() {
            updateReorderActions(RecyclerView.NO_POSITION)

            renderJob?.cancel()
            renderJob = null
            boundUri = null
            boundPageNumber = RecyclerView.NO_POSITION
        }
    }

    override fun onViewRecycled(holder: ThumbnailViewHolder) {
        holder.cancelRender()
        super.onViewRecycled(holder)
    }
}

/** Contiguous adapter positions whose page membership changed; follows current reorder. */
internal fun changedPdfPageRanges(order: List<Int>, before: Set<Int>, after: Set<Int>): List<IntRange> {
    val ranges = mutableListOf<IntRange>()
    var start = -1
    order.forEachIndexed { index, page ->
        val changed = (page in before) != (page in after)
        if (changed && start < 0) start = index
        if (!changed && start >= 0) {
            ranges.add(start until index)
            start = -1
        }
    }
    if (start >= 0) ranges.add(start until order.size)
    return ranges
}
