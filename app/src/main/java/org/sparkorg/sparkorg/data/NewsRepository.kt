package org.sparkorg.sparkorg.data

import android.content.Context

/**
 * Reads the news list and single news items from the site JSON API.
 *
 * List endpoint:  /api/v1/{lang}/news.json
 * Item endpoint:  /api/v1/{lang}/news/{slug}.json
 */
object NewsRepository {

    private const val TAG = "NewsRepository"

    private const val PATH_NEWS = "/api/v1/%s/news.json"
    private const val PATH_NEWS_ITEM = "/api/v1/%s/news/%s.json"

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
     * Loads the news list. Must run off the main thread.
     * Returns an empty list when the request fails.
     */
    fun loadNews(context: Context): List<NewsSummary> {
        val lang = SiteApi.apiLanguage(context)
        val url = SiteApi.buildUrl(String.format(PATH_NEWS, lang))
        val json = SiteApi.getJson(url) ?: return emptyList()

        val items = json.optJSONArray("items") ?: return emptyList()
        val result = ArrayList<NewsSummary>(items.length())
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            result.add(
                NewsSummary(
                    slug = item.optString("slug"),
                    title = item.optString("title"),
                    date = item.optJSONObject("date")?.optString("start").orEmpty(),
                    active = item.optBoolean("active", false)
                )
            )
        }
        AppLog.d(TAG, "Loaded ${result.size} news entries for $lang")
        return result
    }

    /**
     * Loads a single news item by slug. Must run off the main thread.
     * Relative image paths are resolved against the configured home URL so the
     * caller can feed them straight to an image loader. Returns null on failure.
     */
    fun loadNewsDetail(context: Context, slug: String): NewsDetail? {
        val lang = SiteApi.apiLanguage(context)
        val url = SiteApi.buildUrl(String.format(PATH_NEWS_ITEM, lang, slug))
        val json = SiteApi.getJson(url) ?: return null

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
            images = json.optJSONArray("images").toStringList(context),
            priority = json.optInt("priority", 0),
            active = json.optBoolean("active", false)
        )
    }

    /** Parses an image array, turning site-relative paths into absolute URLs. */
    private fun org.json.JSONArray?.toStringList(context: Context): List<String> {
        if (this == null) return emptyList()
        val result = ArrayList<String>(length())
        for (i in 0 until length()) {
            val value = optString(i)
            if (value.isNotBlank()) {
                result.add(SiteApi.toAbsoluteUrl(context, value))
            }
        }
        return result
    }
}
