package org.sparkorg.sparkorg.data

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * HTTP client for the Komari status page API.
 *
 * The status service lives on a *different* domain than the main site
 * (status.sparkorg.dpdns.org vs sparkorg.dpdns.org), so it intentionally does
 * not reuse [SiteApi]'s base-URL builder. The blocking GET pattern (timeouts,
 * JSON parsing, logging) mirrors [SiteApi.getJson] so the two clients behave
 * identically. Every method here must run off the main thread.
 */
internal object KomariApi {

    /** Root of the Komari status service. */
    const val BASE_URL = "https://status.sparkorg.dpdns.org"

    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 10_000

    /** Fetches the site-wide public settings (sitename, description, ...). */
    fun getPublicInfo(): JSONObject? =
        getJson("$BASE_URL/api/public")

    /** Fetches the Komari server version. */
    fun getVersion(): String? {
        val json = getJson("$BASE_URL/api/version") ?: return null
        // The payload shape varies by version; read defensively.
        return json.optString("version")
            .ifBlank { json.optString("data").takeUnless { it.isBlank() } }
    }

    /** Fetches the full node list. */
    fun getNodes(): JSONArray? {
        val json = getJson("$BASE_URL/api/nodes") ?: return null
        return json.optJSONArray("data")
    }

    /**
     * Fetches the most recent metric samples for one node.
     *
     * The server keeps roughly one minute of history (sampled every 3-4 s), so
     * a single call returns a handful of points. Returns the raw array under
     * the "data" key, or null on failure.
     */
    fun getRecentMetrics(uuid: String): JSONArray? {
        val json = getJson("$BASE_URL/api/recent/$uuid") ?: return null
        return json.optJSONArray("data")
    }

    /**
     * Fetches only the newest sample timestamp for one node.
     *
     * The online dot needs a single value, not the whole minute of history, so
     * this returns the raw `updated_at` string of the last array element. The
     * caller parses it with the shared UTC parser; keeping the parse out of the
     * API layer matches [getNodes], which also returns wire-format data.
     *
     * Returns null when the request fails or the sample list is empty.
     */
    fun getLatestSampleTimestamp(uuid: String): String? {
        val samples = getRecentMetrics(uuid) ?: return null
        if (samples.length() == 0) return null
        val last = samples.optJSONObject(samples.length() - 1) ?: return null
        return last.optString("updated_at").takeUnless { it.isBlank() }
    }

    /** Blocking GET returning the parsed JSON object, or null on failure. */
    private fun getJson(url: String): JSONObject? {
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
                AppLog.w("KomariApi", "Unexpected HTTP $responseCode from $url")
                return null
            }
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            JSONObject(body)
        } catch (e: Exception) {
            AppLog.w("KomariApi", "Failed to fetch $url", e)
            null
        } finally {
            connection?.disconnect()
        }
    }
}