package org.sparkorg.sparkorg.ui.search

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import org.sparkorg.sparkorg.R
import org.sparkorg.sparkorg.data.SearchRepository
import org.sparkorg.sparkorg.databinding.ItemSearchResultBinding

/**
 * Renders full-text search results (news and contacts mixed in one list).
 *
 * @param onResultClick called with the tapped result so the host can route to
 *   the matching detail screen; null = no-op.
 */
class SearchAdapter(
    private val onResultClick: ((SearchRepository.SearchResult) -> Unit)? = null
) : RecyclerView.Adapter<SearchAdapter.ViewHolder>() {

    private val results = ArrayList<SearchRepository.SearchResult>()

    /** Replaces the current results and refreshes the list. */
    fun submit(newResults: List<SearchRepository.SearchResult>) {
        results.clear()
        results.addAll(newResults)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemSearchResultBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return ViewHolder(binding) { result -> onResultClick?.invoke(result) }
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(results[position])
    }

    override fun getItemCount(): Int = results.size

    class ViewHolder(
        private val binding: ItemSearchResultBinding,
        private val onResultClick: ((SearchRepository.SearchResult) -> Unit)? = null
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(result: SearchRepository.SearchResult) {
            val context = binding.root.context
            val document = result.document

            binding.textSearchKind.text = context.getString(
                when (document.kind) {
                    SearchRepository.SearchDocument.Kind.NEWS -> R.string.search_kind_news
                    SearchRepository.SearchDocument.Kind.CONTACT -> R.string.search_kind_contact
                }
            )
            binding.textSearchTitle.text = document.title
            binding.textSearchSubtitle.text = document.subtitle
            binding.textSearchSnippet.text = result.snippet
            binding.root.setOnClickListener { onResultClick?.invoke(result) }
        }
    }
}