package org.sparkorg.sparkorg.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection

/**
 * Client for the site's notice centre (`/api/v2/notices*`).
 *
 * The centre endpoint is new in the 0.9.2 contract. Older servers only expose
 * the three banner notices, so [center] falls back to that shape and marks the
 * page as [Page.legacy]; the UI then shows a short hint instead of failing.
 *
 * Every method blocks and must run on a background thread. Cookies and tokens
 * are never logged.
 */
internal object NoticeApi {

    private const val TAG = "NoticeApi"

    /** How many rows one page asks for. */
    const val PAGE_SIZE = 50

    /** First-page cache; ten minutes fresh, stale copy still readable. */
    private const val CACHE_FIRST_PAGE = "notice_center_page"
    private const val CACHE_TTL_MS = 10L * 60L * 1000L

    /** One notice row. [read] is always true for legacy banner rows. */
    data class Notice(
        val id: Long,
        val title: String,
        val body: String,
        /** One of info / success / warn / danger. */
        val level: String,
        val link: String?,
        val target: String?,
        val read: Boolean,
        /** Archived by the viewer ("已完成"); kept for undo, not shown by default. */
        val done: Boolean = false,
        /** `snooze` deadline, when the viewer postponed this notice. */
        val snoozedUntil: String? = null,
        val createdAt: String?
    )

    /** One page of notices plus the caller's unread counter. */
    data class Page(
        val notices: List<Notice>,
        val unread: Int,
        val hasMore: Boolean,
        /** True when the server only answered the old banner shape. */
        val legacy: Boolean
    )

    sealed class Result<out T> {
        data class Ok<T>(val value: T) : Result<T>()
        object Unauthorized : Result<Nothing>()
        data class Failed(val status: Int, val message: String?) : Result<Nothing>()
    }

    /** Loads one page of the notice centre. */
    fun center(context: Context, limit: Int = PAGE_SIZE, offset: Int = 0): Result<Page> {
        val credential = SiteAuthApi.credential(context) ?: return Result.Unauthorized
        val base = HomeUrlRepository.getHomeUrl(context).trimEnd('/')

        val modern = SiteAuthApi.getAuthorized(
            base,
            "/api/v2/notices.json?scope=center&limit=$limit&offset=$offset",
            credential
        )
        if (modern.status in 200..299) {
            parseCenter(modern.body)?.let {
                // Only the newest first page is worth keeping: it makes the
                // screen readable offline and paints instantly next time.
                if (offset == 0 && limit >= PAGE_SIZE) {
                    modern.body?.let { body ->
                        ContentCache.put(context, CACHE_FIRST_PAGE, body, CACHE_TTL_MS)
                    }
                }
                return Result.Ok(it)
            }
        } else if (modern.status == HttpURLConnection.HTTP_UNAUTHORIZED) {
            return Result.Unauthorized
        }

        // Field missing (old server) or 404: show the banner notices instead.
        val legacy = SiteAuthApi.getAuthorized(base, "/api/v2/notices.json", credential)
        if (legacy.status in 200..299) {
            parseLegacy(legacy.raw, legacy.body)?.let { items ->
                return Result.Ok(Page(items, unread = 0, hasMore = false, legacy = true))
            }
        }
        AppLog.w(
            TAG,
            "Notice centre unavailable: center=${modern.status}, legacy=${legacy.status}"
        )
        return failure(legacy)
    }

    /**
     * The last known first page, fresh or not.
     *
     * The centre renders this before the network call so a slow or dead
     * connection still shows what the user saw last time.
     */
    fun cached(context: Context): Page? {
        val entry = ContentCache.loadAny(context, CACHE_FIRST_PAGE) ?: return null
        return parseCenter(entry.payload)
    }

    /**
     * Applies one viewer action to one notice (2026-12-10 contract):
     * `read` (open it), `done` (archive), `snooze`, `delete`, `restore`.
     *
     * These are per-viewer states, not destructive deletes: `done` and
     * `snooze` stay visible to the server and can be undone.
     */
    fun setState(
        context: Context,
        id: Long,
        action: String,
        until: String? = null
    ): Result<Boolean> {
        val credential = SiteAuthApi.credential(context) ?: return Result.Unauthorized
        val base = HomeUrlRepository.getHomeUrl(context).trimEnd('/')
        val payload = JSONObject().put("id", id).put("action", action)
        if (until != null) payload.put("until", until)
        val response = SiteAuthApi.postAuthorized(
            base,
            "/api/v2/notices/state",
            payload,
            credential
        )
        if (response.status in 200..299) return Result.Ok(true)
        if (response.status == HttpURLConnection.HTTP_UNAUTHORIZED) {
            return Result.Unauthorized
        }
        return failure(response)
    }

    /** Hides one or more notices. */
    fun dismiss(context: Context, ids: List<Long>): Result<Boolean> {
        if (ids.isEmpty()) return Result.Ok(false)
        val credential = SiteAuthApi.credential(context) ?: return Result.Unauthorized
        val base = HomeUrlRepository.getHomeUrl(context).trimEnd('/')
        val array = JSONArray()
        ids.forEach { array.put(it) }
        val response = SiteAuthApi.postAuthorized(
            base,
            "/api/v2/notices/dismiss",
            JSONObject().put("ids", array),
            credential
        )
        if (response.status in 200..299) return Result.Ok(true)
        if (response.status == HttpURLConnection.HTTP_UNAUTHORIZED) {
            return Result.Unauthorized
        }
        // Some builds only accepted a single id early on: retry once.
        if (response.status == HttpURLConnection.HTTP_BAD_REQUEST && ids.size == 1) {
            val retry = SiteAuthApi.postAuthorized(
                base,
                "/api/v2/notices/dismiss",
                JSONObject().put("id", ids.first()),
                credential
            )
            if (retry.status in 200..299) return Result.Ok(true)
            return failure(retry)
        }
        return failure(response)
    }

    /** Marks every notice of the caller as read. Returns `updated`. */
    fun readAll(context: Context): Result<Int> {
        val credential = SiteAuthApi.credential(context) ?: return Result.Unauthorized
        val base = HomeUrlRepository.getHomeUrl(context).trimEnd('/')
        val response = SiteAuthApi.postAuthorized(
            base,
            "/api/v2/notices/read-all",
            JSONObject(),
            credential
        )
        if (response.status in 200..299) {
            return Result.Ok(response.body?.optInt("updated", 0) ?: 0)
        }
        return failure(response)
    }

    /** Returns the unread count; legacy servers have no read state (0). */
    fun unread(context: Context): Result<Int> = when (val page = center(context, 1, 0)) {
        is Result.Ok -> Result.Ok(page.value.unread)
        is Result.Unauthorized -> Result.Unauthorized
        is Result.Failed -> page
    }

    /* ── parsing ──────────────────────────────────────────────────────── */

    private fun parseCenter(body: JSONObject?): Page? {
        if (body == null) return null
        val array = body.optJSONArray("notices") ?: return null
        // `unread` is what makes this a centre answer rather than a banner one.
        if (!body.has("unread")) return null
        val notices = ArrayList<Notice>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            notices.add(parseNotice(item, fallbackId = i.toLong(), readByDefault = false))
        }
        return Page(
            notices = notices,
            unread = body.optInt("unread", 0),
            hasMore = body.optBoolean("hasMore", false),
            legacy = false
        )
    }

    /**
     * The legacy endpoint answers either a bare array or `{notices:[…]}`.
     * It has no read flag, so rows are treated as read and the badge stays 0.
     */
    private fun parseLegacy(raw: String?, body: JSONObject?): List<Notice>? {
        val array = legacyArray(raw, body) ?: return null
        val notices = ArrayList<Notice>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            notices.add(parseNotice(item, fallbackId = i.toLong(), readByDefault = true))
        }
        return notices
    }

    private fun legacyArray(raw: String?, body: JSONObject?): JSONArray? {
        val text = raw?.trim().orEmpty()
        if (text.startsWith("[")) {
            return try {
                JSONArray(text)
            } catch (e: Exception) {
                null
            }
        }
        return body?.optJSONArray("notices") ?: body?.optJSONArray("items")
    }

    private fun parseNotice(
        item: JSONObject,
        fallbackId: Long,
        readByDefault: Boolean
    ): Notice {
        val link = item.optString("link").takeIf {
            it.startsWith("http://", true) || it.startsWith("https://", true)
        }
        return Notice(
            id = item.optLong("id", 0L).takeIf { it > 0L } ?: fallbackId,
            title = item.optString("title"),
            body = item.optString("body"),
            level = item.optString("level").lowercase().ifBlank { "info" },
            link = link,
            target = item.optString("target").takeIf { it.isNotBlank() },
            read = if (item.has("read")) item.optBoolean("read", readByDefault) else readByDefault,
            done = item.optBoolean("done", false),
            snoozedUntil = item.optString("snoozedUntil").takeIf {
                it.isNotBlank() && it != "null"
            },
            createdAt = item.optString("createdAt").takeIf { it.isNotBlank() }
        )
    }

    private fun failure(response: SiteAuthApi.Response): Result<Nothing> =
        if (response.status == HttpURLConnection.HTTP_UNAUTHORIZED) {
            Result.Unauthorized
        } else {
            Result.Failed(
                response.status,
                response.body?.optJSONObject("error")?.optString("message")
                    ?.takeIf { it.isNotBlank() }
            )
        }
}
