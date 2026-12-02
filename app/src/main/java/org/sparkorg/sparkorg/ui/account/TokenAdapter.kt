package org.sparkorg.sparkorg.ui.account

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import org.sparkorg.sparkorg.R
import org.sparkorg.sparkorg.databinding.ItemTokenBinding

/** One row of the personal-token list. */
internal data class PersonalTokenItem(
    val id: Long,
    val label: String,
    val createdAt: String?,
    val lastUsedAt: String?
)

internal class TokenAdapter(
    private val onRevoke: (PersonalTokenItem) -> Unit
) : RecyclerView.Adapter<TokenAdapter.ViewHolder>() {

    private val items = ArrayList<PersonalTokenItem>()

    fun submit(newItems: List<PersonalTokenItem>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemTokenBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ViewHolder(binding, onRevoke)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    class ViewHolder(
        private val binding: ItemTokenBinding,
        private val onRevoke: (PersonalTokenItem) -> Unit
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: PersonalTokenItem) {
            val context = binding.root.context
            binding.textTokenLabel.text = item.label.ifBlank {
                context.getString(R.string.token_list_untitled)
            }

            val created = item.createdAt
            binding.textTokenCreated.text = if (created.isNullOrBlank()) {
                ""
            } else {
                context.getString(R.string.token_list_created_at, created.take(16))
            }
            binding.textTokenCreated.visibility =
                if (binding.textTokenCreated.text.isBlank()) View.GONE else View.VISIBLE

            val used = item.lastUsedAt
            binding.textTokenLastUsed.text = if (used.isNullOrBlank()) {
                context.getString(R.string.token_list_never_used)
            } else {
                context.getString(R.string.token_list_last_used, used.take(16))
            }

            binding.buttonTokenRevoke.setOnClickListener { onRevoke(item) }
        }
    }
}
