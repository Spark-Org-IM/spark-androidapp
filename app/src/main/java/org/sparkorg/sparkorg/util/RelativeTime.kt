package org.sparkorg.sparkorg.util

import android.content.Context
import org.sparkorg.sparkorg.R
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Human-friendly timestamps for list rows.
 *
 * Recent items read as "just now / 5 min ago / 3 h ago", yesterday keeps the
 * clock time, and older rows fall back to a short date. Exact timestamps are
 * still used where precision matters (detail screens, edited-at).
 */
internal object RelativeTime {

    private val SQL = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
    private val ISO = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)

    fun format(context: Context, raw: String?): String {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty() || text == "null") return ""
        val date = parse(text) ?: return text.take(16).replace('T', ' ')
        val now = System.currentTimeMillis()
        val diff = now - date.time
        val res = context.resources
        return when {
            diff in 0 until MINUTE -> res.getString(R.string.time_just_now)
            diff in MINUTE until HOUR -> res.getString(
                R.string.time_minutes_ago,
                (diff / MINUTE).toInt()
            )
            diff in HOUR until DAY -> res.getString(
                R.string.time_hours_ago,
                (diff / HOUR).toInt()
            )
            isYesterday(date) -> res.getString(
                R.string.time_yesterday,
                clock(date)
            )
            sameYear(date) -> SimpleDateFormat(
                "MM-dd HH:mm",
                Locale.getDefault()
            ).format(date)
            else -> SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(date)
        }
    }

    private fun isYesterday(date: Date): Boolean {
        val yesterday = Calendar.getInstance().apply {
            add(Calendar.DAY_OF_YEAR, -1)
        }
        val target = Calendar.getInstance().apply { time = date }
        return yesterday.get(Calendar.YEAR) == target.get(Calendar.YEAR) &&
            yesterday.get(Calendar.DAY_OF_YEAR) == target.get(Calendar.DAY_OF_YEAR)
    }

    private fun sameYear(date: Date): Boolean {
        val now = Calendar.getInstance()
        val target = Calendar.getInstance().apply { time = date }
        return now.get(Calendar.YEAR) == target.get(Calendar.YEAR)
    }

    private fun clock(date: Date): String =
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(date)

    private fun parse(text: String): Date? {
        val cleaned = text
            .replace(Regex("\\.\\d+"), "")
            .replace(Regex("Z$"), "")
            .replace(Regex("([+-]\\d{2}):(\\d{2})$"), "")
        val source = if (cleaned.contains('T')) ISO else SQL
        return try {
            source.parse(cleaned)
        } catch (e: Exception) {
            null
        }
    }

    private const val MINUTE = 60_000L
    private const val HOUR = 60 * MINUTE
    private const val DAY = 24 * HOUR
}
