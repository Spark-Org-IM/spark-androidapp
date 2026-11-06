package org.sparkorg.sparkorg.data

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Blocking HTTP client for the site's v2 authentication endpoints.
 *
 * The site authenticates browser sessions with the `spark_admin` cookie, so the
 * client has to keep the cookie returned by `/api/v2/auth/login` and send it
 * back on the two-factor, profile and logout calls. Cookies are never logged.
 *
 * The API answers JSON; a few endpoints (logout) return an empty JSON array, so
 * a body that cannot be parsed as a JSON object is treated as absent rather
 * than as an error.
 */
internal object SiteAuthApi {

    private const val TAG = "SiteAuthApi"

    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 10_000

    /** Session cookie name set by `Auth::start()` on the PHP side. */
    private const val SESSION_COOKIE = "spark_admin"

    /** Raw HTTP result; [cookie] is the value of a freshly issued session cookie. */
    data class Response(
        val status: Int,
        val body: JSONObject?,
        val cookie: String?
    )

    fun login(baseUrl: String, username: String, password: String): Response =
        postJson(
            "$baseUrl/api/v2/auth/login",
            JSONObject().apply {
                put("username", username)
                put("password", password)
            },
            cookie = null
        )

    fun loginTwoFactor(baseUrl: String, cookie: String, code: String): Response =
        postJson(
            "$baseUrl/api/v2/auth/login/2fa",
            JSONObject().put("code", code),
            cookie
        )

    fun me(baseUrl: String, cookie: String): Response =
        getJson("$baseUrl/api/v2/me.json", cookie)

    fun logout(baseUrl: String, cookie: String): Response =
        postJson("$baseUrl/api/v2/auth/logout", JSONObject(), cookie)

    private fun postJson(url: String, payload: JSONObject, cookie: String?): Response {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                doOutput = true
                // A redirect is not a successful API answer; surface the status.
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                if (!cookie.isNullOrBlank()) {
                    setRequestProperty("Cookie", "$SESSION_COOKIE=$cookie")
                }
            }
            connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            read(connection)
        } catch (e: Exception) {
            AppLog.w(TAG, "POST failed: $url", e)
            Response(0, null, null)
        } finally {
            connection?.disconnect()
        }
    }

    private fun getJson(url: String, cookie: String?): Response {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/json")
                if (!cookie.isNullOrBlank()) {
                    setRequestProperty("Cookie", "$SESSION_COOKIE=$cookie")
                }
            }
            read(connection)
        } catch (e: Exception) {
            AppLog.w(TAG, "GET failed: $url", e)
            Response(0, null, null)
        } finally {
            connection?.disconnect()
        }
    }

    private fun read(connection: HttpURLConnection): Response {
        val status = connection.responseCode
        val stream = if (status in 200..299) connection.inputStream else connection.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        val body = try {
            if (text.isBlank()) null else JSONObject(text)
        } catch (e: Exception) {
            // Logout answers `[]`; that is a success with no object body.
            null
        }
        return Response(status, body, extractCookie(connection.headerFields))
    }

    /**
     * Pulls the `spark_admin` cookie value out of the response headers.
     *
     * A response can carry more than one cookie (for example an expired one
     * followed by the regenerated session), so the last usable value wins and
     * explicit deletions are skipped.
     */
    private fun extractCookie(headers: Map<String, List<String>>): String? {
        val values = headers.entries
            .filter { it.key?.equals("Set-Cookie", ignoreCase = true) == true }
            .flatMap { it.value }
        var result: String? = null
        for (raw in values) {
            val pair = raw.substringBefore(';').trim()
            if (!pair.startsWith("$SESSION_COOKIE=")) continue
            val value = pair.substringAfter('=').trim()
            if (value.isEmpty() || value.equals("deleted", ignoreCase = true)) continue
            result = value
        }
        return result
    }
}
