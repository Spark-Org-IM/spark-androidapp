package org.sparkorg.sparkorg.ui.notices

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import org.sparkorg.sparkorg.R
import org.sparkorg.sparkorg.data.NoticeApi
import org.sparkorg.sparkorg.databinding.ItemNoticeBinding

/** Renders one page of the notice centre. */
internal class NoticeAdapter(
    private val onItemClick: (NoticeApi.Notice) -> Unit
) : RecyclerView.Adapter<NoticeAdapter.ViewHolder>() {

    private val items = ArrayList<NoticeApi.Notice>()

    fun submit(newItems: List<NoticeApi.Notice>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    fun append(newItems: List<NoticeApi.Notice>) {
        if (newItems.isEmpty()) return
        val start = items.size
        items.addAll(newItems)
        notifyItemRangeInserted(start, newItems.size)
    }

    fun remove(id: Long) {
        val index = items.indexOfFirst { it.id == id }
        if (index < 0) return
        items.removeAt(index)
        notifyItemRemoved(index)
    }

    fun markAllRead() {
        if (items.isEmpty()) return
        for (i in items.indices) {
            items[i] = items[i].copy(read = true)
        }
        notifyItemRangeChanged(0, items.size)
    }

    fun hasItems(): Boolean = items.isNotEmpty()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemNoticeBinding.inflate(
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
        private val binding: ItemNoticeBinding,
        private val onItemClick: (NoticeApi.Notice) -> Unit
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: NoticeApi.Notice) {
            binding.textNoticeTitle.text = item.title.ifBlank {
                binding.root.context.getString(R.string.notice_center_untitled)
            }
            binding.textNoticeBody.text = item.body
            binding.textNoticeBody.visibility =
                if (item.body.isBlank()) View.GONE else View.VISIBLE

            val time = item.createdAt?.take(16).orEmpty()
            binding.textNoticeTime.text = time
            binding.textNoticeTime.visibility =
                if (time.isBlank()) View.GONE else View.VISIBLE

            binding.viewNoticeUnread.visibility =
                if (item.read) View.INVISIBLE else View.VISIBLE
            binding.textNoticeTitle.alpha = if (item.read) 0.75f else 1f

            val color = when (item.level) {
                "danger" -> R.color.notice_danger
                "warn" -> R.color.notice_warn
                "success" -> R.color.notice_success
                else -> R.color.notice_info
            }
            binding.viewNoticeLevel.setBackgroundColor(
                ContextCompat.getColor(binding.root.context, color)
            )

            binding.root.setOnClickListener { onItemClick(item) }
        }
    }
}
