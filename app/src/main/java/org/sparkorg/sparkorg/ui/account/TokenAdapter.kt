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
    val lastUsedAt: String?,
    val scopes: List<String> = emptyList(),
    val expiresAt: String? = null,
    val expired: Boolean = false,
    val usable: Boolean = true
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

            binding.textTokenStatus.text = context.getString(
                when {
                    item.expired -> R.string.token_list_expired
                    !item.usable -> R.string.token_list_unusable
                    else -> R.string.token_list_usable
                }
            )
            binding.textTokenStatus.setTextColor(
                context.getColor(
                    if (item.usable) R.color.notice_success else R.color.notice_danger
                )
            )

            val expires = item.expiresAt
            binding.textTokenExpires.text = if (expires.isNullOrBlank()) {
                context.getString(R.string.token_list_never_expires)
            } else {
                context.getString(R.string.token_list_expires, expires.take(16))
            }

            binding.textTokenScopes.text = if (item.scopes.isEmpty()) {
                context.getString(R.string.token_list_scopes_none)
            } else {
                context.getString(
                    R.string.token_list_scopes,
                    item.scopes.joinToString(", ")
                )
            }

            binding.buttonTokenRevoke.setOnClickListener { onRevoke(item) }
        }
    }
}
