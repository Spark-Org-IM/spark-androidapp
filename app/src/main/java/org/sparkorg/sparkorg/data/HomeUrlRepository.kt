package org.sparkorg.sparkorg.data

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Resolves the home button URL and can refresh it from the remote API.
 *
 * The app ships with a built-in default domain ([SettingsRepository.DEFAULT_HOME_URL]).
 * That default is only refreshed when the user explicitly taps "Update home address"
 * in Settings, which fetches the latest primary domain from the API and caches it.
 */
object HomeUrlRepository {

    private const val TAG = "HomeUrlRepository"

    private const val PREFS_NAME = "spark_settings"
    private const val KEY_UPDATED_HOME_URL = "updated_home_url"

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
     * Prefers the user-updated domain when present, otherwise falls back to the
     * built-in default shipped with this app version.
     */
    fun getHomeUrl(context: Context): String {
        val updated = prefs(context).getString(KEY_UPDATED_HOME_URL, null)
        return if (updated.isNullOrBlank()) SettingsRepository.DEFAULT_HOME_URL else updated
    }

    /** Returns true when a user-updated domain is currently cached. */
    fun hasUpdatedHomeUrl(context: Context): Boolean =
        !prefs(context).getString(KEY_UPDATED_HOME_URL, null).isNullOrBlank()

    /**
     * Fetches the latest primary domain from the API and caches it.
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
            // Any network/parse failure falls back to the built-in default.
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
