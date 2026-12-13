package com.veilframe.app.pdf.ui

import android.content.Context
import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import androidx.core.view.ViewCompat
import com.veilframe.app.R
import com.veilframe.app.databinding.ItemPdfMergePageBinding
import com.veilframe.app.pdf.operations.MergePageItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Adapter for granular page-level interleaving and reordering across multiple PDF documents.
 */
class PdfMergePageAdapter(
    private val context: Context,
    private val scope: CoroutineScope,
    private val thumbnailLoader: PdfThumbnailLoader
) : RecyclerView.Adapter<PdfMergePageAdapter.MergePageViewHolder>() {

    private val items = mutableListOf<MergePageItem>()

    private companion object {
        const val SEQUENCE_PAYLOAD = "sequence_only"
    }

    var onPageOrderChanged: ((List<MergePageItem>) -> Unit)? = null
    var onPagePreviewRequested: ((Uri, Int) -> Unit)? = null

    fun setItems(newItems: List<MergePageItem>) {
        val before = items.toList()
        items.clear()
        items.addAll(newItems)
        dispatchPdfListUpdate(this, before, items.toList(), SEQUENCE_PAYLOAD)
        onPageOrderChanged?.invoke(items.toList())
    }

    fun getItems(): List<MergePageItem> = items.toList()

    fun moveItem(fromPosition: Int, toPosition: Int) {
        if (fromPosition < 0 || fromPosition >= items.size || toPosition < 0 || toPosition >= items.size || fromPosition == toPosition) return
        val item = items.removeAt(fromPosition)
        items.add(toPosition, item)
        notifyItemMoved(fromPosition, toPosition)
        val start = minOf(fromPosition, toPosition)
        val count = kotlin.math.abs(fromPosition - toPosition) + 1
        notifyItemRangeChanged(start, count, SEQUENCE_PAYLOAD)
        onPageOrderChanged?.invoke(items.toList())
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MergePageViewHolder {
        val binding = ItemPdfMergePageBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return MergePageViewHolder(binding)
    }

    override fun onBindViewHolder(holder: MergePageViewHolder, position: Int) {
        holder.bind(items[position], position)
    }

    override fun onBindViewHolder(
        holder: MergePageViewHolder, position: Int, payloads: MutableList<Any>
    ) {
        if (payloads.isNotEmpty() && payloads.all { it == SEQUENCE_PAYLOAD }) {
            holder.updateSequence(position)
        } else super.onBindViewHolder(holder, position, payloads)
    }

    inner class MergePageViewHolder(
        private val binding: ItemPdfMergePageBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        private var renderJob: Job? = null
        private var boundKey: Pair<Uri, Int>? = null
        private var earlier = View.NO_ID
        private var later = View.NO_ID

        fun updateSequence(position: Int) {
            binding.tvMergePageSequence.text = context.getString(R.string.pdf_page_sequence, position + 1)
            val card = binding.root
            if (earlier != View.NO_ID) ViewCompat.removeAccessibilityAction(card, earlier)
            if (later != View.NO_ID) ViewCompat.removeAccessibilityAction(card, later)
            earlier = View.NO_ID
            later = View.NO_ID
            if (position !in items.indices) return
            if (position > 0) earlier = ViewCompat.addAccessibilityAction(card, context.getString(R.string.pdf_page_move_earlier)) { _, _ -> moveAccessible(-1) }
            if (position < items.lastIndex) later = ViewCompat.addAccessibilityAction(card, context.getString(R.string.pdf_page_move_later)) { _, _ -> moveAccessible(1) }
        }

        private fun moveAccessible(delta: Int): Boolean {
            val position = bindingAdapterPosition
            val item = items.getOrNull(position) ?: return false
            if (boundKey != (item.sourceItem.uri to item.sourcePageIndex) || position + delta !in items.indices) return false
            moveItem(position, position + delta)
            return true
        }

        fun bind(item: MergePageItem, position: Int) {
            renderJob?.cancel()
            val key = item.sourceItem.uri to item.sourcePageIndex
            boundKey = key
            updateSequence(position)
            val docName = item.sourceItem.name
            val pageNum = item.sourcePageIndex + 1
            binding.tvMergePageDocLabel.text = context.getString(R.string.pdf_merge_page_label, docName, pageNum)

            binding.btnMergePageFullscreen.setOnClickListener {
                if (items.getOrNull(bindingAdapterPosition) == item) {
                    onPagePreviewRequested?.invoke(item.sourceItem.uri, item.sourcePageIndex)
                }
            }

            binding.pbMergePageLoading.visibility = View.VISIBLE
            binding.ivMergePageThumb.setImageDrawable(null)

            renderJob = scope.launch(Dispatchers.IO) {
                val bmp = thumbnailLoader.loadPageThumbnail(item.sourceItem.uri, item.sourcePageIndex, 220)
                withContext(Dispatchers.Main) {
                    val current = bindingAdapterPosition
                    val currentItem = items.getOrNull(current)
                    if (boundKey != key || current == RecyclerView.NO_POSITION ||
                        currentItem?.sourceItem?.uri != key.first ||
                        currentItem?.sourcePageIndex != key.second
                    ) return@withContext
                    binding.pbMergePageLoading.visibility = View.GONE
                    if (bmp != null) {
                        binding.ivMergePageThumb.setImageBitmap(bmp)
                    } else {
                        binding.ivMergePageThumb.setImageResource(R.drawable.ic_pdf_file)
                    }
                }
            }
        }

        fun cancelRender() {
            renderJob?.cancel()
            renderJob = null
            boundKey = null
            if (earlier != View.NO_ID) ViewCompat.removeAccessibilityAction(binding.root, earlier)
            if (later != View.NO_ID) ViewCompat.removeAccessibilityAction(binding.root, later)
            earlier = View.NO_ID
            later = View.NO_ID
        }
    }

    override fun onViewRecycled(holder: MergePageViewHolder) {
        holder.cancelRender()
        super.onViewRecycled(holder)
    }
}
