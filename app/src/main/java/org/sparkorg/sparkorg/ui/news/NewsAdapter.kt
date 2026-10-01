package org.sparkorg.sparkorg.ui.news

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import org.sparkorg.sparkorg.databinding.ItemNewsBinding

/**
 * Renders the news list entries.
 *
 * @param onItemClick called with the slug when a row is tapped; null = no-op.
 */
class NewsAdapter(
    private val onItemClick: ((slug: String) -> Unit)? = null
) : RecyclerView.Adapter<NewsAdapter.ViewHolder>() {

    private val items = ArrayList<NewsItem>()

    /** Replaces the current entries and refreshes the list. */
    fun submit(newItems: List<NewsItem>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemNewsBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return ViewHolder(binding) { slug -> onItemClick?.invoke(slug) }
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    class ViewHolder(
        private val binding: ItemNewsBinding,
        private val onItemClick: ((slug: String) -> Unit)? = null
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: NewsItem) {
            binding.textNewsTitle.text = item.title
            binding.textNewsDate.text = item.date
            binding.root.setOnClickListener { onItemClick?.invoke(item.slug) }
        }
    }
}