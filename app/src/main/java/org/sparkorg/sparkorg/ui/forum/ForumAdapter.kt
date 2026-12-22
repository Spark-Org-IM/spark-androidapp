package org.sparkorg.sparkorg.ui.forum

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import org.sparkorg.sparkorg.R
import org.sparkorg.sparkorg.data.ForumDiscussion
import org.sparkorg.sparkorg.databinding.ItemForumDiscussionBinding
import org.sparkorg.sparkorg.util.RelativeTime

/**
 * Renders the paginated discussion list.
 *
 * @param onItemClick called with the tapped discussion; the fragment owns
 *   navigation so the adapter stays free of navigation dependencies.
 */
internal class ForumAdapter(
    private val onItemClick: (ForumDiscussion) -> Unit
) : RecyclerView.Adapter<ForumAdapter.ViewHolder>() {

    private val items = ArrayList<ForumDiscussion>()

    fun submit(newItems: List<ForumDiscussion>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    fun append(newItems: List<ForumDiscussion>) {
        if (newItems.isEmpty()) return
        val start = items.size
        items.addAll(newItems)
        notifyItemRangeInserted(start, newItems.size)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemForumDiscussionBinding.inflate(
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
        private val binding: ItemForumDiscussionBinding,
        private val onItemClick: (ForumDiscussion) -> Unit
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: ForumDiscussion) {
            val context = binding.root.context
            val author = item.authorName.ifBlank {
                context.getString(R.string.forum_account_unnamed)
            }
            val replies = context.getString(R.string.forum_replies, item.replyCount)

            binding.textForumDiscussionTitle.text = item.title
            binding.textForumDiscussionMeta.text = context.getString(
                R.string.forum_discussion_meta,
                author,
                RelativeTime.format(context, item.lastPostedAt),
                replies
            )

            binding.textForumDiscussionExcerpt.text = item.excerpt
            binding.textForumDiscussionExcerpt.visibility =
                if (item.excerpt.isBlank()) View.GONE else View.VISIBLE

            val badges = ArrayList<String>()
            if (item.isSticky) badges.add(context.getString(R.string.forum_sticky))
            if (item.isLocked) badges.add(context.getString(R.string.forum_locked))
            if (item.tags.isNotEmpty()) {
                badges.add(item.tags.joinToString(" · ") { it.name })
            }
            binding.textForumDiscussionTags.text = badges.joinToString(" · ")
            binding.textForumDiscussionTags.visibility =
                if (badges.isEmpty()) View.GONE else View.VISIBLE

            binding.root.setOnClickListener { onItemClick(item) }
        }
    }
}
