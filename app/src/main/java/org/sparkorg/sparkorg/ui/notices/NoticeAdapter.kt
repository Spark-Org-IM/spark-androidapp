package org.sparkorg.sparkorg.ui.notices

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import org.sparkorg.sparkorg.R
import org.sparkorg.sparkorg.data.NoticeApi
import org.sparkorg.sparkorg.databinding.ItemNoticeBinding
import org.sparkorg.sparkorg.util.RelativeTime
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Renders the notice centre.
 *
 * Opening a row is now read-only: it marks the notice read and shows it in a
 * detail screen. Archiving (the server's `done`, with undo) is a separate
 * gesture, so reading a notice can never silently destroy it.
 */
internal class NoticeAdapter(
    private val onOpen: (NoticeApi.Notice) -> Unit,
    private val onArchive: (NoticeApi.Notice) -> Unit
) : RecyclerView.Adapter<NoticeAdapter.ViewHolder>() {

    /** Which slice of the loaded rows is currently shown. */
    enum class Filter { ALL, UNREAD, DONE }

    /** Every loaded row; archived rows are hidden outside [Filter.DONE]. */
    private val all = ArrayList<NoticeApi.Notice>()

    var filter: Filter = Filter.ALL
        set(value) {
            if (field == value) return
            field = value
            notifyDataSetChanged()
        }

    private fun visible(): List<NoticeApi.Notice> = when (filter) {
        Filter.ALL -> all.filter { !it.done }
        Filter.UNREAD -> all.filter {
            !it.done && !it.read && !NoticeTime.isFuture(it.snoozedUntil)
        }
        Filter.DONE -> all.filter { it.done }
    }

    /** Number of rows [f] would show; drives the chip labels. */
    fun countFor(f: Filter): Int = when (f) {
        Filter.ALL -> all.count { !it.done }
        Filter.UNREAD -> all.count {
            !it.done && !it.read && !NoticeTime.isFuture(it.snoozedUntil)
        }
        Filter.DONE -> all.count { it.done }
    }

    /** Total loaded rows, including archived ones. */
    fun loadedCount(): Int = all.size

    fun submit(newItems: List<NoticeApi.Notice>) {
        all.clear()
        all.addAll(newItems)
        notifyDataSetChanged()
    }

    fun append(newItems: List<NoticeApi.Notice>) {
        // Ids are stable across pages; a repeated id must not show twice.
        val known = all.mapTo(HashSet()) { it.id }
        val fresh = newItems.filter { it.id !in known }
        if (fresh.isEmpty()) return
        val start = itemCount
        all.addAll(fresh)
        notifyItemRangeInserted(start, fresh.size)
    }

    /** Replaces one row (read flag, done flag) without reloading the page. */
    fun update(notice: NoticeApi.Notice) {
        val index = all.indexOfFirst { it.id == notice.id }
        if (index < 0) return
        all[index] = notice
        notifyDataSetChanged()
    }

    fun remove(id: Long) {
        val index = all.indexOfFirst { it.id == id }
        if (index < 0) return
        all.removeAt(index)
        notifyDataSetChanged()
    }

    /** Marks one row read (opening it must not require a network round trip). */
    fun markRead(id: Long) {
        val index = all.indexOfFirst { it.id == id }
        if (index < 0 || all[index].read) return
        all[index] = all[index].copy(read = true)
        notifyDataSetChanged()
    }

    /** Archives or unarchives one row, keeping the list order stable. */
    fun setDone(id: Long, done: Boolean) {
        val index = all.indexOfFirst { it.id == id }
        if (index < 0) return
        val item = all[index]
        val updated = if (done) {
            item.copy(done = true, read = true, snoozedUntil = null)
        } else {
            item.copy(done = false)
        }
        if (updated == item) return
        all[index] = updated
        notifyDataSetChanged()
    }

    /** Restores one row to unread (server `restore` clears done/snooze/read). */
    fun restore(id: Long) {
        val index = all.indexOfFirst { it.id == id }
        if (index < 0) return
        all[index] = all[index].copy(done = false, read = false, snoozedUntil = null)
        notifyDataSetChanged()
    }

    /** Records a snooze (or clears it when [until] is null). */
    fun setSnoozed(id: Long, until: String?) {
        val index = all.indexOfFirst { it.id == id }
        if (index < 0) return
        val item = all[index]
        val updated = if (until == null) {
            item.copy(snoozedUntil = null)
        } else {
            item.copy(read = false, done = false, snoozedUntil = until)
        }
        if (updated == item) return
        all[index] = updated
        notifyDataSetChanged()
    }

    fun markAllRead() {
        for (i in all.indices) all[i] = all[i].copy(read = true)
        notifyDataSetChanged()
    }

    /** Row at a RecyclerView position, or null when it moved meanwhile. */
    fun itemAt(position: Int): NoticeApi.Notice? = visible().getOrNull(position)

    fun hasVisibleItems(): Boolean = visible().isNotEmpty()

    fun unreadCount(): Int = all.count {
        !it.read && !it.done && !NoticeTime.isFuture(it.snoozedUntil)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemNoticeBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = visible()[position]
        holder.bind(item)
    }

    override fun getItemCount(): Int = visible().size

    inner class ViewHolder(
        private val binding: ItemNoticeBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: NoticeApi.Notice) {
            val context = binding.root.context
            binding.textNoticeTitle.text = item.title.ifBlank {
                context.getString(R.string.notice_center_untitled)
            }
            binding.textNoticeBody.text = item.body
            binding.textNoticeBody.visibility =
                if (item.body.isBlank()) View.GONE else View.VISIBLE

            val time = RelativeTime.format(context, item.createdAt)
            binding.textNoticeTime.text = time
            binding.textNoticeTime.visibility =
                if (time.isBlank()) View.GONE else View.VISIBLE

            val snoozed = NoticeTime.isFuture(item.snoozedUntil)
            binding.textNoticeUnread.visibility =
                if (item.read || item.done || snoozed) View.GONE else View.VISIBLE
            binding.textNoticeSnoozed.visibility = if (snoozed) View.VISIBLE else View.GONE
            binding.textNoticeSnoozed.text = if (snoozed) {
                context.getString(
                    R.string.notice_snoozed_until,
                    NoticeTime.format(item.snoozedUntil)
                )
            } else {
                ""
            }

            val color = when (item.level) {
                "danger" -> R.color.notice_danger
                "warn" -> R.color.notice_warn
                "success" -> R.color.notice_success
                else -> R.color.notice_info
            }
            // Tint the rounded stripe instead of painting a square block.
            binding.viewNoticeLevel.backgroundTintList = ColorStateList.valueOf(
                ContextCompat.getColor(context, color)
            )

            binding.root.setOnClickListener { onOpen(item) }
            binding.root.setOnLongClickListener {
                onArchive(item)
                true
            }
        }
    }
}

/**
 * Notices are stamped by the server in its own local time
 * (`yyyy-MM-dd HH:mm:ss`); ISO strings are accepted too. Today's notices show
 * only the clock, this year's month and day, older ones the full date.
 */
internal object NoticeTime {

    private val SQL = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
    private val ISO = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)

    /** True when [raw] is a valid timestamp strictly in the future. */
    fun isFuture(raw: String?): Boolean {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty() || text == "null") return false
        val date = parse(text) ?: return false
        return date.time > System.currentTimeMillis()
    }

    fun format(raw: String?): String {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty() || text == "null") return ""
        val date = parse(text) ?: return text.take(16).replace('T', ' ')
        val now = Date()
        val sameYear = SimpleDateFormat("yyyy", Locale.US).format(date) ==
            SimpleDateFormat("yyyy", Locale.US).format(now)
        val sameDay = SimpleDateFormat("yyyyMMdd", Locale.US).format(date) ==
            SimpleDateFormat("yyyyMMdd", Locale.US).format(now)
        val pattern = when {
            sameDay -> "HH:mm"
            sameYear -> "MM-dd HH:mm"
            else -> "yyyy-MM-dd HH:mm"
        }
        return SimpleDateFormat(pattern, Locale.getDefault()).format(date)
    }

    private fun parse(text: String): Date? {
        val cleaned = text
            .replace(Regex("\\.\\d+"), "")
            .replace(Regex("Z$"), "")
            .replace(Regex("([+-]\\d{2}):(\\d{2})$"), "")
        val source = when {
            cleaned.contains(' ') -> SQL
            cleaned.contains('T') -> ISO
            else -> SQL
        }
        return try {
            source.parse(cleaned)
        } catch (e: Exception) {
            null
        }
    }
}
