package org.sparkorg.sparkorg.data

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Blocking HTTP client for the site's authentication endpoints.
 *
 * Two families live here:
 *  - the v2 JSON API (`/api/v2/auth/...`, `/api/v2/me.json`), which
 *    authenticates with the `spark_admin` cookie;
 *  - the OAuth 2.0 provider (`/oauth/token`, `/oauth/revoke`,
 *    `/oauth/userinfo`), which authenticates a public client with
 *    `client_id` + PKCE and uses a Bearer token.
 *
 * Cookies and tokens are never logged. A body that cannot be parsed as a JSON
 * object (logout and revoke answer an empty body) is treated as absent rather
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

    /* ── OAuth 2.0 (public client + PKCE S256) ─────────────────────────── */

    /**
     * Exchanges the authorization code for tokens.
     *
     * Only the public-client parameters are sent: no `client_secret` is ever
     * shipped in the APK. The server enforces PKCE for this client.
     */
    fun oauthToken(baseUrl: String, code: String, codeVerifier: String): Response =
        postForm(
            "$baseUrl/oauth/token",
            mapOf(
                "grant_type" to "authorization_code",
                "client_id" to SiteOAuth.CLIENT_ID,
                "code" to code,
                "redirect_uri" to SiteOAuth.REDIRECT_URI,
                "code_verifier" to codeVerifier
            )
        )

    /** Refreshes an expired access token; the refresh token rotates. */
    fun oauthRefresh(baseUrl: String, refreshToken: String): Response =
        postForm(
            "$baseUrl/oauth/token",
            mapOf(
                "grant_type" to "refresh_token",
                "client_id" to SiteOAuth.CLIENT_ID,
                "refresh_token" to refreshToken
            )
        )

    /** Revokes an access or refresh token on sign-out. */
    fun oauthRevoke(baseUrl: String, token: String, tokenTypeHint: String): Response =
        postForm(
            "$baseUrl/oauth/revoke",
            mapOf(
                "client_id" to SiteOAuth.CLIENT_ID,
                "token" to token,
                "token_type_hint" to tokenTypeHint
            )
        )

    /** Loads the OAuth profile. The response also contains e-mail: ignored. */
    fun userInfo(baseUrl: String, accessToken: String): Response =
        getJson("$baseUrl/oauth/userinfo", cookie = null, bearer = accessToken)

    /**
     * Blocking POST of a form-encoded body.
     *
     * The OAuth endpoints are standard RFC 6749 endpoints which read
     * `application/x-www-form-urlencoded`; the v2 JSON API keeps using
     * [postJson].
     */
    private fun postForm(url: String, fields: Map<String, String>): Response {
        var connection: HttpURLConnection? = null
        return try {
            val payload = fields.entries.joinToString("&") { (key, value) ->
                "${URLEncoder.encode(key, "UTF-8")}=${URLEncoder.encode(value, "UTF-8")}"
            }
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                doOutput = true
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/json")
                setRequestProperty(
                    "Content-Type",
                    "application/x-www-form-urlencoded; charset=utf-8"
                )
            }
            connection.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            read(connection)
        } catch (e: Exception) {
            AppLog.w(TAG, "Form POST failed: $url", e)
            Response(0, null, null)
        } finally {
            connection?.disconnect()
        }
    }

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

    private fun getJson(url: String, cookie: String?, bearer: String? = null): Response {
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
                if (!bearer.isNullOrBlank()) {
                    setRequestProperty("Authorization", "Bearer $bearer")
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
            // Logout / revoke answer an empty body: success without an object.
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
