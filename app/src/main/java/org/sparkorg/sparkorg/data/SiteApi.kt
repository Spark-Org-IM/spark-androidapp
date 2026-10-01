package org.sparkorg.sparkorg.data

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Shared helpers for the site JSON API (news / contact).
 *
 * All endpoints are rooted at [SettingsRepository.DEFAULT_HOME_URL] and use the
 * language segment mandated by the API contract (zh-cn / en-us).
 */
internal object SiteApi {

    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 10_000

    const val LANG_ZH = "zh-cn"
    const val LANG_EN = "en-us"

    /** Maps the stored app language to an API language segment. */
    fun apiLanguage(context: Context): String {
        return when (SettingsRepository.getAppLanguage(context)) {
            SettingsRepository.LANGUAGE_EN -> LANG_EN
            SettingsRepository.LANGUAGE_ZH -> LANG_ZH
            else -> if (isSystemChinese()) LANG_ZH else LANG_EN
        }
    }

    private fun isSystemChinese(): Boolean {
        val locale = java.util.Locale.getDefault()
        return locale.language.equals("zh", ignoreCase = true)
    }

    /** Builds an absolute API URL for the given path, e.g. "/api/v1/zh-cn/news.json". */
    fun buildUrl(path: String): String =
        SettingsRepository.DEFAULT_HOME_URL.trimEnd('/') + path

    /**
     * Resolves a site-relative path (e.g. "/zh-cn/page/news.html#news-x") against
     * the configured home URL. Absolute URLs are returned unchanged.
     */
    fun toAbsoluteUrl(context: Context, pathOrUrl: String): String {
        if (pathOrUrl.startsWith("http://") || pathOrUrl.startsWith("https://")) {
            return pathOrUrl
        }
        val base = HomeUrlRepository.getHomeUrl(context).trimEnd('/')
        return if (pathOrUrl.startsWith("/")) base + pathOrUrl else "$base/$pathOrUrl"
    }

    /**
     * Performs a blocking GET request and returns the parsed JSON object,
     * or null when the request fails or the response is not valid JSON.
     *
     * Must run off the main thread.
     */
    fun getJson(url: String): JSONObject? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Accept", "application/json")
            }

            val responseCode = connection.responseCode
            if (responseCode != HttpURLConnection.HTTP_OK) {
                AppLog.w("SiteApi", "Unexpected HTTP $responseCode from $url")
                return null
            }

            val body = connection.inputStream.bufferedReader().use { it.readText() }
            JSONObject(body)
        } catch (e: Exception) {
            AppLog.w("SiteApi", "Failed to fetch $url", e)
            null
        } finally {
            connection?.disconnect()
        }
    }
}
