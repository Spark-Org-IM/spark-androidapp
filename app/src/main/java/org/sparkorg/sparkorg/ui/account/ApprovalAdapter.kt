package org.sparkorg.sparkorg.ui.account

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import org.sparkorg.sparkorg.R
import org.sparkorg.sparkorg.databinding.ItemApprovalBinding
import java.util.concurrent.TimeUnit

/**
 * One browser request waiting for this phone's approval.
 *
 * [expiresAtMs] is an absolute deadline computed from the server's
 * `expiresIn`, so the countdown stays correct between refreshes without
 * trusting the device clock to agree with the server's.
 */
internal data class ApprovalRequest(
    val id: Long,
    val kind: String,
    val detail: String,
    val ip: String,
    val userAgent: String,
    val createdAt: String?,
    val expiresAtMs: Long
) {
    /** "login", "sudo" or the raw server value when this app is older. */
    val isLogin: Boolean get() = kind == "login"

    fun secondsLeft(nowMs: Long): Long =
        TimeUnit.MILLISECONDS.toSeconds(expiresAtMs - nowMs).coerceAtLeast(0L)
}

/**
 * Pending approvals for the phone.
 *
 * The list is never cached: the activity replaces the content on every poll.
 * The countdown is the only text that changes between polls, so it updates by
 * payload instead of rebinding the whole row (which would fight the user's
 * taps).
 */
internal class ApprovalAdapter(
    private val onClickApprove: (ApprovalRequest) -> Unit,
    private val onClickDeny: (ApprovalRequest) -> Unit,
    private val onBecameEmpty: () -> Unit
) : RecyclerView.Adapter<ApprovalAdapter.ViewHolder>() {

    private val items = ArrayList<ApprovalRequest>()

    fun submit(newItems: List<ApprovalRequest>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    /** Copy of the current rows, for resolving a notification's target. */
    fun snapshot(): List<ApprovalRequest> = ArrayList(items)

    /** Drops one row locally, so a handled request disappears immediately. */
    fun remove(id: Long) {
        val index = items.indexOfFirst { it.id == id }
        if (index < 0) return
        items.removeAt(index)
        notifyItemRemoved(index)
    }

    /**
     * Updates the countdowns and drops rows whose 5-minute window has passed,
     * so an unreachable server cannot leave an expired request looking valid.
     */
    fun tick(nowMs: Long) {
        var removed = false
        for (index in items.indices.reversed()) {
            if (items[index].expiresAtMs <= nowMs) {
                items.removeAt(index)
                notifyItemRemoved(index)
                removed = true
            }
        }
        if (items.isNotEmpty()) {
            notifyItemRangeChanged(0, items.size, PAYLOAD_COUNTDOWN)
        } else if (removed) {
            onBecameEmpty()
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemApprovalBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ViewHolder(binding, onClickApprove, onClickDeny)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(items[position])
    }

    override fun onBindViewHolder(
        holder: ViewHolder,
        position: Int,
        payloads: MutableList<Any>
    ) {
        if (payloads.isNotEmpty() && payloads[0] == PAYLOAD_COUNTDOWN) {
            holder.bindCountdown(items[position])
            return
        }
        super.onBindViewHolder(holder, position, payloads)
    }

    override fun getItemCount(): Int = items.size

    class ViewHolder(
        private val binding: ItemApprovalBinding,
        private val onClickApprove: (ApprovalRequest) -> Unit,
        private val onClickDeny: (ApprovalRequest) -> Unit
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: ApprovalRequest) {
            binding.textApprovalKind.setText(
                if (item.isLogin) R.string.approvals_kind_login
                else R.string.approvals_kind_sudo
            )
            binding.textApprovalDetail.text = item.detail
            binding.textApprovalMeta.text = listOf(item.ip, item.userAgent)
                .filter { it.isNotBlank() }
                .joinToString(" · ")
            binding.textApprovalMeta.visibility =
                if (binding.textApprovalMeta.text.isBlank()) View.GONE else View.VISIBLE
            bindCountdown(item)
            binding.buttonApprovalApprove.setOnClickListener { onClickApprove(item) }
            binding.buttonApprovalDeny.setOnClickListener { onClickDeny(item) }
        }

        fun bindCountdown(item: ApprovalRequest) {
            val seconds = item.secondsLeft(System.currentTimeMillis())
            binding.textApprovalCountdown.text = binding.root.context.getString(
                R.string.approvals_expires_in,
                String.format(java.util.Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
            )
        }
    }

    private companion object {
        const val PAYLOAD_COUNTDOWN = "countdown"
    }
}
