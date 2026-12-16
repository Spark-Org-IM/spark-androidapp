package org.sparkorg.sparkorg.ui.forum

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import org.sparkorg.sparkorg.R
import org.sparkorg.sparkorg.data.ForumNotification
import org.sparkorg.sparkorg.databinding.ItemForumNotificationBinding
import org.sparkorg.sparkorg.util.RelativeTime

/** Renders one page of the signed-in user's forum notifications. */
internal class ForumNotificationAdapter(
    private val onItemClick: (ForumNotification) -> Unit
) : RecyclerView.Adapter<ForumNotificationAdapter.ViewHolder>() {

    private val items = ArrayList<ForumNotification>()

    fun submit(newItems: List<ForumNotification>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    fun append(newItems: List<ForumNotification>) {
        if (newItems.isEmpty()) return
        val start = items.size
        items.addAll(newItems)
        notifyItemRangeInserted(start, newItems.size)
    }

    fun markAllRead() {
        if (items.isEmpty()) return
        for (i in items.indices) {
            items[i] = items[i].copy(isRead = true)
        }
        notifyItemRangeChanged(0, items.size)
    }

    fun hasItems(): Boolean = items.isNotEmpty()

    /** Unread rows currently loaded; drives the tab title. */
    fun unreadCount(): Int = items.count { !it.isRead }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemForumNotificationBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ViewHolder(binding, onItemClick)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    class ViewHolder(
        private val binding: ItemForumNotificationBinding,
        private val onItemClick: (ForumNotification) -> Unit
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: ForumNotification) {
            val context = binding.root.context
            val text = item.content.ifBlank {
                item.fromName.ifBlank {
                    context.getString(R.string.forum_notification_generic)
                }
            }
            binding.textForumNotificationContent.text = text
            // Read/unread is also encoded in the word pill, not color alone.
            binding.textForumNotificationContent.setTextColor(
                com.google.android.material.color.MaterialColors.getColor(
                    binding.root,
                    if (item.isRead) com.google.android.material.R.attr.colorOnSurfaceVariant
                    else com.google.android.material.R.attr.colorOnSurface
                )
            )
            binding.textForumNotificationMeta.text =
                RelativeTime.format(context, item.createdAt)
            binding.textForumNotificationUnread.visibility =
                if (item.isRead) View.GONE else View.VISIBLE
            binding.root.setOnClickListener { onItemClick(item) }
        }
    }
}
