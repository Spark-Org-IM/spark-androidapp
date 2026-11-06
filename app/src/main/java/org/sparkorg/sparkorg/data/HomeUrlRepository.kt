package org.sparkorg.sparkorg.data

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Resolves the home button URL and keeps it in sync with the remote API.
 *
 * Resolution order:
 *  1. a custom URL set by long-pressing "Update home address" in Settings;
 *  2. the domain cached by the automatic (or manual) sync;
 *  3. the built-in default shipped with this app version
 *     ([SettingsRepository.DEFAULT_HOME_URL]).
 *
 * The primary domain is synchronized automatically on app startup. A custom
 * URL is never overwritten by that automatic sync; tapping "Update home
 * address" (or choosing "Restore automatic" in the custom-address dialog)
 * clears the custom URL and syncs from the API again.
 */
object HomeUrlRepository {

    private const val TAG = "HomeUrlRepository"

    private const val PREFS_NAME = "spark_settings"
    private const val KEY_UPDATED_HOME_URL = "updated_home_url"
    private const val KEY_CUSTOM_HOME_URL = "custom_home_url"

    /** Endpoint returning the domain configuration as JSON. */
    private const val DOMAIN_API_URL = "https://spark-org-im.github.io/api/domain.json"

    /** Field holding the current primary domain inside the JSON response. */
    private const val FIELD_PRIMARY_DOMAIN = "primary_domain"

    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 10_000

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /**
     * Returns the URL the home button should open.
     *
     * Prefers the user's custom URL, then the synced domain, and finally the
     * built-in default shipped with this app version.
     */
    fun getHomeUrl(context: Context): String {
        val preferences = prefs(context)
        val custom = preferences.getString(KEY_CUSTOM_HOME_URL, null)
        if (!custom.isNullOrBlank()) return custom

        val updated = preferences.getString(KEY_UPDATED_HOME_URL, null)
        return if (updated.isNullOrBlank()) SettingsRepository.DEFAULT_HOME_URL else updated
    }

    /** Returns true when a user-defined custom URL is currently active. */
    fun hasCustomHomeUrl(context: Context): Boolean =
        !prefs(context).getString(KEY_CUSTOM_HOME_URL, null).isNullOrBlank()

    /** Returns true when a synced domain is currently cached. */
    fun hasUpdatedHomeUrl(context: Context): Boolean =
        !prefs(context).getString(KEY_UPDATED_HOME_URL, null).isNullOrBlank()

    /**
     * Stores a user-defined URL and returns its normalized form.
     *
     * A custom URL takes precedence over automatic syncs. Use
     * [clearCustomHomeUrl] to return to automatic syncing.
     */
    fun setCustomHomeUrl(context: Context, url: String): String {
        val normalized = normalizeToUrl(url.trim())
        prefs(context).edit().putString(KEY_CUSTOM_HOME_URL, normalized).apply()
        return normalized
    }

    /** Removes the custom URL so the synced domain (or default) is used again. */
    fun clearCustomHomeUrl(context: Context) {
        prefs(context).edit().remove(KEY_CUSTOM_HOME_URL).apply()
    }

    /**
     * Automatic sync used on app startup. Does nothing when a custom URL is
     * active, so a manual override is never silently replaced.
     *
     * Must run off the main thread. Returns the updated URL on success, or
     * null when skipped or when the request fails.
     */
    fun syncHomeUrl(context: Context): String? {
        if (hasCustomHomeUrl(context)) return null
        return refreshHomeUrl(context)
    }

    /**
     * Fetches the latest primary domain from the API and caches it, replacing
     * the cached domain. The custom URL, if any, is left untouched; callers
     * that want to override it should call [clearCustomHomeUrl] first.
     *
     * Must run off the main thread. Returns the updated URL on success, or null
     * when the request fails or the response contains no usable domain.
     */
    fun refreshHomeUrl(context: Context): String? {
        val domain = fetchPrimaryDomain() ?: return null
        val normalized = normalizeToUrl(domain)
        prefs(context).edit().putString(KEY_UPDATED_HOME_URL, normalized).apply()
        return normalized
    }

    /** Performs the blocking HTTP request and extracts the primary domain. */
    private fun fetchPrimaryDomain(): String? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(DOMAIN_API_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Accept", "application/json")
            }

            val responseCode = connection.responseCode
            if (responseCode != HttpURLConnection.HTTP_OK) {
                AppLog.w(TAG, "Unexpected HTTP $responseCode from $DOMAIN_API_URL")
                return null
            }

            val body = connection.inputStream.bufferedReader().use { it.readText() }
            JSONObject(body).optString(FIELD_PRIMARY_DOMAIN).trim()
                .also { AppLog.d(TAG, "Fetched primary domain: $it") }
                .ifBlank { null }
        } catch (e: Exception) {
            // Any network/parse failure falls back to the previously cached value.
            AppLog.w(TAG, "Failed to fetch primary domain", e)
            null
        } finally {
            connection?.disconnect()
        }
    }

    /** Ensures the value is an absolute https URL. */
    private fun normalizeToUrl(domain: String): String =
        if (domain.startsWith("http://") || domain.startsWith("https://")) {
            domain
        } else {
            "https://$domain"
        }
}
