package org.sparkorg.sparkorg.ui.news

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import org.sparkorg.sparkorg.R
import org.sparkorg.sparkorg.databinding.ItemNewsBinding
import org.sparkorg.sparkorg.databinding.ItemNewsGroupHeaderBinding

/**
 * Renders the news list.
 *
 * Items with `active = false` are hidden behind a single collapsible group
 * header so the list stays focused on current news while the archive remains
 * one tap away.
 *
 * @param onItemClick called with the slug when a news row is tapped; null = no-op.
 */
class NewsAdapter(
    private val onItemClick: ((slug: String) -> Unit)? = null
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    /** A flattened list row: either a group header or a real news entry. */
    private sealed class Row {
        data class Header(val count: Int, val expanded: Boolean) : Row()
        data class Item(val item: NewsItem) : Row()
    }

    private val activeItems = ArrayList<NewsItem>()
    private val inactiveItems = ArrayList<NewsItem>()
    private val rows = ArrayList<Row>()

    /** Whether the inactive group is currently expanded. */
    var inactiveExpanded: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            rebuildRows()
            notifyDataSetChanged()
        }

    /** Replaces the current entries and refreshes the list. */
    fun submit(newItems: List<NewsItem>) {
        activeItems.clear()
        inactiveItems.clear()
        for (item in newItems) {
            if (item.active) activeItems.add(item) else inactiveItems.add(item)
        }
        rebuildRows()
        notifyDataSetChanged()
    }

    /** Rebuilds the flat row list from the two source lists and the group state. */
    private fun rebuildRows() {
        rows.clear()
        rows.addAll(activeItems.map { Row.Item(it) })
        if (inactiveItems.isNotEmpty()) {
            rows.add(Row.Header(inactiveItems.size, inactiveExpanded))
            if (inactiveExpanded) {
                rows.addAll(inactiveItems.map { Row.Item(it) })
            }
        }
    }

    override fun getItemViewType(position: Int): Int = when (rows[position]) {
        is Row.Header -> TYPE_HEADER
        is Row.Item -> TYPE_ITEM
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == TYPE_HEADER) {
            HeaderViewHolder(
                ItemNewsGroupHeaderBinding.inflate(inflater, parent, false)
            ) { inactiveExpanded = !inactiveExpanded }
        } else {
            ItemViewHolder(
                ItemNewsBinding.inflate(inflater, parent, false)
            ) { slug -> onItemClick?.invoke(slug) }
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = rows[position]) {
            is Row.Header -> (holder as HeaderViewHolder).bind(row.count, row.expanded)
            is Row.Item -> (holder as ItemViewHolder).bind(row.item)
        }
    }

    override fun getItemCount(): Int = rows.size

    /** Header row for the collapsed inactive group. */
    private class HeaderViewHolder(
        private val binding: ItemNewsGroupHeaderBinding,
        private val onToggle: () -> Unit
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(count: Int, expanded: Boolean) {
            binding.textNewsGroupTitle.text =
                binding.root.context.getString(R.string.news_group_inactive, count)
            // The chevron points right when collapsed, down when expanded.
            binding.imageNewsGroupArrow.rotation = if (expanded) 90f else 0f
            binding.root.setOnClickListener { onToggle() }
        }
    }

    /** Normal news row. */
    private class ItemViewHolder(
        private val binding: ItemNewsBinding,
        private val onItemClick: ((slug: String) -> Unit)?
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: NewsItem) {
            binding.textNewsTitle.text = item.title
            binding.textNewsDate.text = item.date
            binding.root.setOnClickListener { onItemClick?.invoke(item.slug) }
        }
    }

    private companion object {
        const val TYPE_HEADER = 0
        const val TYPE_ITEM = 1
    }
}