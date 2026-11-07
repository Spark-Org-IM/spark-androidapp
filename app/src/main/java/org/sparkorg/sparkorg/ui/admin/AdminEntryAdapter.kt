package org.sparkorg.sparkorg.ui.admin

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import org.sparkorg.sparkorg.R
import org.sparkorg.sparkorg.data.AdminSummary
import org.sparkorg.sparkorg.databinding.ItemAdminEntryBinding

/**
 * Renders one management list.
 *
 * Each row shows the entry's current-language title, its slug and its
 * priority (plus active state for news). Tapping the row edits it; the trash
 * button asks the activity for confirmation before deleting.
 */
internal class AdminEntryAdapter(
    private val onEdit: (AdminSummary) -> Unit,
    private val onDelete: (AdminSummary) -> Unit
) : RecyclerView.Adapter<AdminEntryAdapter.Holder>() {

    private val items = ArrayList<AdminSummary>()

    fun submit(newItems: List<AdminSummary>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(ItemAdminEntryBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.bind(items[position], onEdit, onDelete)
    }

    override fun getItemCount(): Int = items.size

    class Holder(
        private val binding: ItemAdminEntryBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(
            item: AdminSummary,
            onEdit: (AdminSummary) -> Unit,
            onDelete: (AdminSummary) -> Unit
        ) {
            val context = binding.root.context
            binding.textAdminEntryTitle.text = item.title.ifBlank { item.slug }
            binding.textAdminEntrySlug.text = item.slug
            binding.textAdminEntryMeta.text = buildMeta(context, item)
            binding.root.setOnClickListener { onEdit(item) }
            binding.buttonAdminEntryDelete.setOnClickListener { onDelete(item) }
        }

        private fun buildMeta(
            context: android.content.Context,
            item: AdminSummary
        ): String {
            val active = item.active
                ?: return context.getString(R.string.admin_priority, item.priority)
            val status = context.getString(
                if (active) R.string.admin_status_active else R.string.admin_status_inactive
            )
            return context.getString(R.string.admin_meta_with_status, item.priority, status)
        }
    }
}
