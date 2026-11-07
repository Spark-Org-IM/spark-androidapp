package org.sparkorg.sparkorg.data

import android.content.Context
import org.json.JSONObject

/**
 * Reads the news list and single news items from the site's **v2** JSON API.
 *
 * List endpoint:  /api/v2/{lang}/news.json
 * Item endpoint:  /api/v2/{lang}/news/{slug}.json
 *
 * The list is paginated by the API; [SiteApi.getCollection] follows `hasMore`
 * and returns every entry. Every read is cached on disk through [ContentCache]:
 * callers can ask for a cached copy first (so the UI renders instantly) and
 * refresh in the background.
 */
object NewsRepository {

    private const val TAG = "NewsRepository"

    private const val PATH_NEWS = "/api/v2/%s/news.json"
    private const val PATH_NEWS_ITEM = "/api/v2/%s/news/%s.json"

    // `accuracy` values accepted by the API, matching the detail screen.
    private const val ACCURACY_HOUR = "hour"
    private const val ACCURACY_MINUTE = "minute"
    private const val ACCURACY_SECOND = "second"
    private const val ACCURACY_DAY = "day"
    private const val ACCURACY_MONTH = "month"
    private const val ACCURACY_YEAR = "year"

    // Prefix lengths of "YYYY-MM-DD HH:mm:ss" for each accuracy level.
    private const val DATE_LENGTH_YEAR = 4
    private const val DATE_LENGTH_MONTH = 7
    private const val DATE_LENGTH_DAY = 10
    private const val DATE_LENGTH_HOUR = 16
    private const val DATE_LENGTH_SECOND = 19

    /** A single entry in the news list. */
    data class NewsSummary(
        val slug: String,
        val title: String,
        val date: String,
        val active: Boolean
    )

    /** A publication date together with how precise it is ("hour"/"day"/"month"/"year"). */
    data class NewsDate(
        val start: String,
        val accuracy: String
    )

    /** Where the event described by a news item takes place. */
    data class NewsPlace(
        val desc: String,
        val geo: String
    )

    /** Full news detail as returned by the item endpoint. */
    data class NewsDetail(
        val slug: String,
        val title: String,
        /** Rich text; may contain a limited subset of HTML (br / a / strong / ...). */
        val desc: String,
        val date: NewsDate?,
        val place: NewsPlace?,
        /** Site-relative image paths, already resolved to absolute URLs by the repository. */
        val images: List<String>,
        val priority: Int,
        val active: Boolean
    )

    /**
     * Loads the news list from the network. Must run off the main thread.
     * On success the raw payload is written to the [ContentCache]. Returns an
     * empty list when the request fails.
     */
    fun loadNews(context: Context): List<NewsSummary> {
        return fetchNews(context)?.let { parseNewsList(it) } ?: emptyList()
    }

    /**
     * Returns the cached news list when it is still fresh, without any network
     * access. Must run off the main thread. Returns null when there is no cache.
     */
    fun loadNewsCached(context: Context): List<NewsSummary>? {
        val json = ContentCache.load(context, ContentCache.KEY_NEWS_LIST) ?: return null
        return parseNewsList(json)
    }

    /**
     * Fetches the news list from the API and refreshes the cache.
     * Returns null on failure so callers can keep showing cached data.
     */
    fun refreshNews(context: Context): List<NewsSummary>? {
        val json = fetchNews(context) ?: return null
        return parseNewsList(json)
    }

    /** Performs the list request and caches a successful payload. */
    private fun fetchNews(context: Context): JSONObject? {
        val lang = SiteApi.apiLanguage(context)
        val json = SiteApi.getCollection(context, String.format(PATH_NEWS, lang))
            ?: return null
        ContentCache.put(context, ContentCache.KEY_NEWS_LIST, json)
        return json
    }

    /** Maps a list payload to [NewsSummary] entries. */
    private fun parseNewsList(json: JSONObject): List<NewsSummary> {
        val items = json.optJSONArray("items") ?: return emptyList()
        val result = ArrayList<NewsSummary>(items.length())
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            result.add(
                NewsSummary(
                    slug = item.optString("slug"),
                    title = item.optString("title"),
                    date = item.optJSONObject("date").toDisplayDate(),
                    active = item.optBoolean("active", false)
                )
            )
        }
        AppLog.d(TAG, "Parsed ${result.size} news entries")
        return result
    }

    /**
     * Loads a single news item from the network. Must run off the main thread.
     * The raw payload is cached, so the next open can render instantly.
     * Relative image paths are resolved against the configured home URL.
     * Returns null on failure.
     */
    fun loadNewsDetail(context: Context, slug: String): NewsDetail? {
        val lang = SiteApi.apiLanguage(context)
        val url = SiteApi.buildUrl(context, String.format(PATH_NEWS_ITEM, lang, slug))
        val json = SiteApi.getJson(url) ?: return null
        ContentCache.put(context, ContentCache.KEY_NEWS_ITEM + slug, json)
        return parseNewsDetail(context, slug, json)
    }

    /**
     * Returns the cached news item when it is still fresh, without any network
     * access. Must run off the main thread. Returns null when there is no cache.
     */
    fun loadNewsDetailCached(context: Context, slug: String): NewsDetail? {
        val json = ContentCache.load(context, ContentCache.KEY_NEWS_ITEM + slug) ?: return null
        return parseNewsDetail(context, slug, json)
    }

    /** Maps an item payload to a [NewsDetail]. */
    private fun parseNewsDetail(context: Context, slug: String, json: JSONObject): NewsDetail {
        val dateJson = json.optJSONObject("date")
        val placeJson = json.optJSONObject("place")

        return NewsDetail(
            slug = json.optString("slug", slug),
            title = json.optString("title"),
            desc = json.optString("desc"),
            date = dateJson?.let {
                NewsDate(
                    start = it.optString("start"),
                    accuracy = it.optString("accuracy")
                )
            },
            place = placeJson?.let {
                NewsPlace(
                    desc = it.optString("desc"),
                    geo = it.optString("geo")
                )
            },
            images = json.optJSONArray("images").toImageList(context),
            priority = json.optInt("priority", 0),
            active = json.optBoolean("active", false)
        )
    }

    /**
     * Converts a list-endpoint date object into the string shown in the list.
     *
     * The API always sends a full timestamp ("2026-09-25 00:00:00") plus an
     * `accuracy` field telling how precise that date really is. Rendering the
     * raw `start` would show meaningless trailing zeros, so the string is
     * trimmed to the declared granularity. Unknown accuracy keeps the full
     * value rather than guessing.
     */
    private fun org.json.JSONObject?.toDisplayDate(): String {
        if (this == null) return ""
        val start = optString("start")
        return when (optString("accuracy").lowercase()) {
            ACCURACY_HOUR -> start.take(DATE_LENGTH_HOUR)
            ACCURACY_MINUTE -> start.take(DATE_LENGTH_HOUR)
            ACCURACY_SECOND -> start.take(DATE_LENGTH_SECOND)
            ACCURACY_DAY -> start.take(DATE_LENGTH_DAY)
            ACCURACY_MONTH -> start.take(DATE_LENGTH_MONTH)
            ACCURACY_YEAR -> start.take(DATE_LENGTH_YEAR)
            else -> start
        }
    }

    /**
     * Parses the v2 image array `[{ url, alt }]`, turning site-relative paths
     * into absolute URLs. Plain strings are still accepted for old cached
     * payloads.
     */
    private fun org.json.JSONArray?.toImageList(context: Context): List<String> {
        if (this == null) return emptyList()
        val result = ArrayList<String>(length())
        for (i in 0 until length()) {
            val entry = optJSONObject(i)
            val value = if (entry != null) entry.optString("url") else optString(i)
            if (value.isNotBlank()) {
                result.add(SiteApi.toAbsoluteUrl(context, value))
            }
        }
        return result
    }
}
