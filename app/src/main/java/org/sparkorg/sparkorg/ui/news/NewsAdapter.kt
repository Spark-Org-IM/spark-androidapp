package org.sparkorg.sparkorg.ui.news

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import org.sparkorg.sparkorg.R
import org.sparkorg.sparkorg.databinding.ItemNewsBinding
import org.sparkorg.sparkorg.databinding.ItemNewsGroupHeaderBinding

/**
 * Renders the news list in three sections:
 *
 * - pinned (home-page picks, in pick order);
 * - latest (remaining active entries);
 * - archived (remaining inactive entries behind a collapsible header).
 *
 * The pinned/latest split comes from the repository; this adapter only lays
 * the sections out.
 *
 * @param onItemClick called with the slug when a news row is tapped; null = no-op.
 */
class NewsAdapter(
    private val onItemClick: ((slug: String) -> Unit)? = null
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    /** A flattened list row: a section label, the archive header, or an entry. */
    private sealed class Row {
        data class Section(val titleRes: Int) : Row()
        data class ArchiveHeader(val count: Int, val expanded: Boolean) : Row()
        data class Item(val item: NewsItem) : Row()
    }

    private val pinnedItems = ArrayList<NewsItem>()
    private val latestItems = ArrayList<NewsItem>()
    private val archivedItems = ArrayList<NewsItem>()
    private val rows = ArrayList<Row>()

    /** Whether the archived group is currently expanded. */
    var archivedExpanded: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            rebuildRows()
            notifyDataSetChanged()
        }

    /** Replaces the current sections and refreshes the list. */
    fun submit(
        pinned: List<NewsItem>,
        latest: List<NewsItem>,
        archived: List<NewsItem>
    ) {
        pinnedItems.clear()
        pinnedItems.addAll(pinned)
        latestItems.clear()
        latestItems.addAll(latest)
        archivedItems.clear()
        archivedItems.addAll(archived)
        rebuildRows()
        notifyDataSetChanged()
    }

    /** Rebuilds the flat row list from the sections and the group state. */
    private fun rebuildRows() {
        rows.clear()

        if (pinnedItems.isNotEmpty()) {
            rows.add(Row.Section(R.string.news_section_pinned))
            rows.addAll(pinnedItems.map { Row.Item(it) })
        }

        // Only label the "latest" block when a pinned block exists above it;
        // otherwise the label is just noise.
        if (latestItems.isNotEmpty()) {
            if (pinnedItems.isNotEmpty()) {
                rows.add(Row.Section(R.string.news_section_latest))
            }
            rows.addAll(latestItems.map { Row.Item(it) })
        }

        if (archivedItems.isNotEmpty()) {
            rows.add(Row.ArchiveHeader(archivedItems.size, archivedExpanded))
            if (archivedExpanded) {
                rows.addAll(archivedItems.map { Row.Item(it) })
            }
        }
    }

    override fun getItemViewType(position: Int): Int = when (rows[position]) {
        is Row.Section -> TYPE_SECTION
        is Row.ArchiveHeader -> TYPE_HEADER
        is Row.Item -> TYPE_ITEM
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_SECTION -> SectionViewHolder(
                ItemNewsGroupHeaderBinding.inflate(inflater, parent, false)
            )
            TYPE_HEADER -> ArchiveHeaderViewHolder(
                ItemNewsGroupHeaderBinding.inflate(inflater, parent, false)
            ) { archivedExpanded = !archivedExpanded }
            else -> ItemViewHolder(
                ItemNewsBinding.inflate(inflater, parent, false)
            ) { slug -> onItemClick?.invoke(slug) }
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = rows[position]) {
            is Row.Section -> (holder as SectionViewHolder).bind(row.titleRes)
            is Row.ArchiveHeader ->
                (holder as ArchiveHeaderViewHolder).bind(row.count, row.expanded)
            is Row.Item -> (holder as ItemViewHolder).bind(row.item)
        }
    }

    override fun getItemCount(): Int = rows.size

    /** Non-interactive section label ("Pinned" / "Latest"). */
    private class SectionViewHolder(
        private val binding: ItemNewsGroupHeaderBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(titleRes: Int) {
            binding.textNewsGroupTitle.setText(titleRes)
            binding.imageNewsGroupArrow.visibility = View.GONE
            binding.root.isClickable = false
        }
    }

    /** Collapsible header for the archived group. */
    private class ArchiveHeaderViewHolder(
        private val binding: ItemNewsGroupHeaderBinding,
        private val onToggle: () -> Unit
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(count: Int, expanded: Boolean) {
            binding.imageNewsGroupArrow.visibility = View.VISIBLE
            binding.textNewsGroupTitle.text =
                binding.root.context.getString(R.string.news_group_inactive, count)
            // The chevron points right when collapsed, down when expanded.
            binding.imageNewsGroupArrow.rotation = if (expanded) 90f else 0f
            binding.root.isClickable = true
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
            binding.textNewsPinned.visibility =
                if (item.pinned) View.VISIBLE else View.GONE
            binding.root.setOnClickListener { onItemClick?.invoke(item.slug) }
        }
    }

    private companion object {
        const val TYPE_SECTION = 0
        const val TYPE_HEADER = 1
        const val TYPE_ITEM = 2
    }
}
