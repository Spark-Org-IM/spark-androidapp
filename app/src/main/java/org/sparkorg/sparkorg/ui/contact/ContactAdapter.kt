package org.sparkorg.sparkorg.ui.contact

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import org.sparkorg.sparkorg.databinding.ItemContactBinding

/**
 * Renders the contact list entries.
 *
 * @param onItemClick called with the slug when a row is tapped; null = no-op.
 */
class ContactAdapter(
    private val onItemClick: ((slug: String) -> Unit)? = null
) : RecyclerView.Adapter<ContactAdapter.ViewHolder>() {

    private val items = ArrayList<ContactItem>()

    /** Replaces the current entries and refreshes the list. */
    fun submit(newItems: List<ContactItem>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemContactBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return ViewHolder(binding) { slug -> onItemClick?.invoke(slug) }
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    class ViewHolder(
        private val binding: ItemContactBinding,
        private val onItemClick: ((slug: String) -> Unit)? = null
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: ContactItem) {
            binding.textContactName.text = item.name
            binding.textContactTitle.text = item.title
            // A letter avatar keeps rows scannable without loading images.
            binding.textContactInitial.text = item.name
                .trim()
                .take(1)
                .uppercase()
                .ifBlank { "?" }
            binding.root.setOnClickListener { onItemClick?.invoke(item.slug) }
        }
    }
}