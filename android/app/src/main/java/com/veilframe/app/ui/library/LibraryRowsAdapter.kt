package com.veilframe.app.ui.library

import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.veilframe.app.R
import com.veilframe.app.databinding.ItemLibraryRowBinding
import com.veilframe.app.document.SavedSessionMeta
import com.veilframe.app.settings.ThemeSettingsManager
import java.text.DateFormat
import java.util.Date

internal sealed interface LibraryRow {
    val identity: String
    data object SessionHeading : LibraryRow { override val identity = "heading:sessions" }
    data class Session(val session: SavedSessionMeta) : LibraryRow {
        override val identity = "session:" + session.sessionId
    }
    data class Export(val item: LibraryItem) : LibraryRow {
        override val identity = "export:" + item.identity
    }
}

internal class LibraryHeaderAdapter(private val header: View) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    override fun getItemCount() = 1
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
        object : RecyclerView.ViewHolder(header) {}
    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = Unit
    override fun onViewAttachedToWindow(holder: RecyclerView.ViewHolder) {
        super.onViewAttachedToWindow(holder)
        ThemeSettingsManager.applyTypography(holder.itemView)
    }
}

internal class LibraryRowsAdapter(
    private val formatBytes: (Long) -> String,
    private val onOpen: (LibraryRow) -> Unit,
    private val onDelete: (LibraryRow) -> Unit
) : ListAdapter<LibraryRow, RecyclerView.ViewHolder>(Diff) {
    private object Diff : DiffUtil.ItemCallback<LibraryRow>() {
        override fun areItemsTheSame(oldItem: LibraryRow, newItem: LibraryRow) = oldItem.identity == newItem.identity
        override fun areContentsTheSame(oldItem: LibraryRow, newItem: LibraryRow) = oldItem == newItem
    }

    private class RowHolder(val binding: ItemLibraryRowBinding) : RecyclerView.ViewHolder(binding.root)
    override fun getItemViewType(position: Int): Int = if (getItem(position) == LibraryRow.SessionHeading) 1 else 0

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        if (viewType == 1) {
            val heading = LayoutInflater.from(parent.context).inflate(R.layout.item_library_heading, parent, false)
            return object : RecyclerView.ViewHolder(heading) {}
        }
        return RowHolder(ItemLibraryRowBinding.inflate(LayoutInflater.from(parent.context), parent, false))
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val row = getItem(position)
        if (holder !is RowHolder) {
            ThemeSettingsManager.applyTypography(holder.itemView)
            return
        }
        val b = holder.binding
        val context = b.root.context
        val title: String
        val metadata: String
        val icon: Int
        val action: Int
        val actionDescription: String
        val deleteDescription: String
        when (row) {
            is LibraryRow.Session -> {
                val session = row.session
                title = session.title
                metadata = context.getString(R.string.library_session_metadata,
                    context.resources.getQuantityString(R.plurals.library_page_count, session.pageCount, session.pageCount),
                    DateUtils.getRelativeTimeSpanString(session.lastModifiedAt))
                icon = R.drawable.ic_camera
                action = R.drawable.ic_camera
                actionDescription = context.getString(R.string.library_continue_session, title)
                deleteDescription = context.getString(R.string.library_delete_session, title)
            }
            is LibraryRow.Export -> {
                val item = row.item
                title = item.displayName
                metadata = context.getString(R.string.library_export_metadata, formatBytes(item.size),
                    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(item.modifiedAt)))
                icon = when {
                    item.mimeType.startsWith("image/") -> R.drawable.ic_tab_image
                    item.mimeType.startsWith("video/") -> R.drawable.ic_tab_video
                    item.mimeType == "application/pdf" || item.mimeType.startsWith("text/") -> R.drawable.ic_toc
                    else -> R.drawable.ic_check_circle
                }
                action = R.drawable.ic_action_share
                actionDescription = context.getString(R.string.library_share_export, title)
                deleteDescription = context.getString(R.string.library_delete_export, title)
            }
            LibraryRow.SessionHeading -> return
        }
        b.libraryRowTitle.text = title
        b.libraryRowMetadata.text = metadata
        ThemeSettingsManager.applyTypography(b.root)
        b.libraryRowIcon.setImageResource(icon)
        b.libraryRowAction.setImageResource(action)
        b.libraryRowAction.contentDescription = actionDescription
        b.libraryRowDelete.contentDescription = deleteDescription
        b.root.setOnClickListener { onOpen(row) }
        b.libraryRowAction.setOnClickListener { onOpen(row) }
        b.libraryRowDelete.setOnClickListener { onDelete(row) }
    }
}
