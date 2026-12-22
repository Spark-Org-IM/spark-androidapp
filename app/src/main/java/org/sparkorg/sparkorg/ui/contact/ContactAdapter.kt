package org.sparkorg.sparkorg.ui.contact

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import org.sparkorg.sparkorg.data.ImageLoader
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

    /** Fills in a linked account's avatar once the background lookup finishes. */
    fun updateAvatar(slug: String, avatarUrl: String) {
        val index = items.indexOfFirst { it.slug == slug }
        if (index < 0) return
        items[index] = items[index].copy(avatarUrl = avatarUrl)
        notifyItemChanged(index)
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
            // A letter avatar keeps rows scannable for contacts without a
            // linked account or avatar; the picture simply covers it.
            binding.textContactInitial.text = item.name
                .trim()
                .take(1)
                .uppercase()
                .ifBlank { "?" }
            val avatar = item.avatarUrl
            if (avatar.isNullOrBlank()) {
                ImageLoader.cancel(binding.imageContactAvatar)
                binding.imageContactAvatar.visibility = View.GONE
            } else {
                binding.imageContactAvatar.visibility = View.VISIBLE
                ImageLoader.load(binding.imageContactAvatar, avatar)
            }
            binding.root.setOnClickListener { onItemClick?.invoke(item.slug) }
        }
    }
}