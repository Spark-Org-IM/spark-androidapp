package org.sparkorg.sparkorg.data

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Blocking HTTP client for the site's authentication endpoints.
 *
 * Two families live here:
 *  - the v2 JSON API (`/api/v2/auth/...`, `/api/v2/me.json`), authenticated
 *    with either the `spark_admin` cookie or a `spark_...` personal token;
 *  - Device Code login (`/api/v2/auth/device/code` +
 *    `/api/v2/auth/device/token`), which needs no client registration and
 *    returns a v2 personal token on approval.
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
        val cookie: String?,
        /** Raw response text, kept for endpoints that may answer an array. */
        val raw: String? = null
    )

    /**
     * How a request authenticates: an old `spark_admin` cookie session or a
     * v2 personal token (Bearer). Exactly one field is set.
     */
    data class Credential(val cookie: String? = null, val bearer: String? = null)

    /** Resolves the stored credential of [accountId] for an authorized call. */
    fun credential(context: Context, accountId: String = "home"): Credential? {
        val stored = SessionStore.getToken(context, accountId)
            ?.takeIf { it.isNotBlank() }
            ?: return null
        val personal = SiteWebLogin.PersonalToken.decode(stored)
        return if (personal != null) {
            Credential(bearer = personal.token)
        } else {
            Credential(cookie = stored)
        }
    }

    fun login(baseUrl: String, username: String, password: String): Response =
        postJson(
            "$baseUrl/api/v2/auth/login",
            JSONObject().apply {
                put("username", username)
                put("password", password)
            },
            cookie = null
        )

    /**
     * Exchanges username + password for a personal token in ONE request.
     *
     * This is the server's documented machine-client path
     * (`POST /api/v2/auth/token`). Unlike login-then-mint it needs no browser
     * session and no sudo elevation, so it works for accounts that have no
     * second factor. An account with TOTP enabled is refused with
     * `403 login_requires_2fa`; callers then fall back to [login] and the
     * second-factor endpoint.
     */
    fun loginForToken(
        baseUrl: String,
        username: String,
        password: String,
        label: String
    ): Response =
        postJson(
            "$baseUrl/api/v2/auth/token",
            JSONObject().apply {
                put("username", username)
                put("password", password)
                if (label.isNotBlank()) put("label", label)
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

    /* ── Device Code login (RFC 8628) ─────────────────────────────────── */

    /**
     * Asks the server for a device_code + user_code.
     *
     * This endpoint is public and needs no client registration; the device
     * code is the secret the app later polls with. `label` is the desired
     * personal-token name; servers that do not support it simply ignore it.
     */
    fun deviceCode(baseUrl: String, label: String): Response =
        postJson(
            "$baseUrl/api/v2/auth/device/code",
            JSONObject().apply {
                put("client", "spark-android")
                put("label", label)
            },
            cookie = null
        )

    /**
     * Polls the device-code endpoint.
     *
     * A pending request answers `authorization_pending`; approval answers the
     * v2 personal token; denial/expiry answer `access_denied`/`expired_token`.
     */
    fun deviceToken(baseUrl: String, deviceCode: String): Response =
        postJson(
            "$baseUrl/api/v2/auth/device/token",
            JSONObject().put("device_code", deviceCode),
            cookie = null
        )

    /**
     * Creates a personal token for the current session.
     *
     * Called after password/2FA login (with the session cookie) and after a
     * Device Code approval (with the device token as Bearer) when the server
     * did not honour the requested label. The response is the same
     * `{token, plaintext}` shape the device endpoint uses.
     */
    fun createPersonalToken(
        baseUrl: String,
        label: String,
        cookie: String?,
        bearer: String?
    ): Response =
        postJson(
            "$baseUrl/api/v2/me/tokens",
            JSONObject().put("label", label),
            cookie = cookie,
            bearer = bearer
        )

    /** Loads `/api/v2/me.json` with a v2 personal token. */
    fun meBearer(baseUrl: String, token: String): Response =
        getJson("$baseUrl/api/v2/me.json", cookie = null, bearer = token)

    /** Revokes one of the caller's own personal tokens. */
    fun revokePersonalToken(baseUrl: String, token: String, tokenId: Long): Response =
        postJson(
            "$baseUrl/api/v2/me/tokens/$tokenId/revoke",
            JSONObject(),
            cookie = null,
            bearer = token
        )

    /* ── self-service account API ─────────────────────────────────────── */

    /** Generic authenticated GET; [path] starts with `/api/v2`. */
    fun getAuthorized(baseUrl: String, path: String, credential: Credential): Response =
        getJson(baseUrl.trimEnd('/') + path, credential.cookie, credential.bearer)

    /** Generic authenticated POST; [path] starts with `/api/v2`. */
    fun postAuthorized(
        baseUrl: String,
        path: String,
        payload: JSONObject,
        credential: Credential
    ): Response = postJson(
        baseUrl.trimEnd('/') + path,
        payload,
        cookie = credential.cookie,
        bearer = credential.bearer
    )

    /**
     * Updates the caller's profile. Only non-null fields are sent, so the
     * display name can change without resending the password and vice versa.
     *
     * `visibility` is a JSON OBJECT (`{"searchable":true,"profile":true,
     * "email":true}`), not a mode string: since server 0.10.1 the API treats the
     * three keys as independent booleans and rejects a string with
     * `400 invalid_request`.
     */
    fun updateMe(
        baseUrl: String,
        credential: Credential,
        displayName: String? = null,
        currentPassword: String? = null,
        newPassword: String? = null,
        visibility: JSONObject? = null
    ): Response {
        val payload = JSONObject()
        if (displayName != null) payload.put("display_name", displayName)
        if (currentPassword != null) payload.put("current_password", currentPassword)
        if (newPassword != null) payload.put("password", newPassword)
        if (visibility != null) payload.put("visibility", visibility)
        return postAuthorized(baseUrl, "/api/v2/me", payload, credential)
    }

    /** Lists the caller's personal tokens. */
    fun myTokens(baseUrl: String, credential: Credential): Response =
        getAuthorized(baseUrl, "/api/v2/me/tokens.json", credential)

    /* ── phone approvals (server 0.18.0) ───────────────────────────────── */

    /**
     * Pending browser requests waiting for this phone: sign-ins and sudo
     * elevations, newest first. Never carries the consent code (it is shown
     * on the browser screen and typed here) and never the browser token.
     */
    fun approvals(baseUrl: String, credential: Credential): Response =
        getAuthorized(baseUrl, "/api/v2/me/approvals.json", credential)

    /**
     * Approves one request with the 2-character consent code from the browser.
     *
     * The server only accepts the code via this call; passing it proves the
     * person holding the phone can see the browser screen, so a stray tap or a
     * remote attacker cannot approve anything.
     */
    fun approve(
        baseUrl: String,
        credential: Credential,
        id: Long,
        code: String
    ): Response = postAuthorized(
        baseUrl,
        "/api/v2/me/approvals/$id/approve",
        JSONObject().put("code", code),
        credential
    )

    /** Refuses one request; a refusal can only ever subtract authority. */
    fun deny(baseUrl: String, credential: Credential, id: Long): Response =
        postAuthorized(
            baseUrl,
            "/api/v2/me/approvals/$id/deny",
            JSONObject(),
            credential
        )

    /** Revokes a personal token by id. */
    fun revokeToken(baseUrl: String, credential: Credential, tokenId: Long): Response =
        postAuthorized(
            baseUrl,
            "/api/v2/me/tokens/$tokenId/revoke",
            JSONObject(),
            credential
        )

    /** Starts TOTP enrolment; answers `{secret, otpauthUrl}`. */
    fun totpStart(baseUrl: String, credential: Credential): Response =
        postAuthorized(baseUrl, "/api/v2/me/totp/start", JSONObject(), credential)

    /** Confirms TOTP enrolment with a code from the authenticator. */
    fun totpEnable(baseUrl: String, credential: Credential, code: String): Response =
        postAuthorized(
            baseUrl,
            "/api/v2/me/totp/enable",
            JSONObject().put("code", code),
            credential
        )

    /** Disables TOTP; the server accepts a password and/or a code. */
    fun totpDisable(
        baseUrl: String,
        credential: Credential,
        password: String?,
        code: String?
    ): Response {
        val payload = JSONObject()
        if (!password.isNullOrBlank()) payload.put("password", password)
        if (!code.isNullOrBlank()) payload.put("code", code)
        return postAuthorized(baseUrl, "/api/v2/me/totp/disable", payload, credential)
    }

    /** Regenerates recovery codes; the server requires a recent sudo step. */
    fun recoveryRegenerate(baseUrl: String, credential: Credential): Response =
        postAuthorized(baseUrl, "/api/v2/me/recovery/regenerate", JSONObject(), credential)

    /**
     * Confirms ONE sudo factor: either the current password, or a TOTP /
     * recovery / mailed code (`method` selects the channel; TOTP is the
     * default when omitted). Answers `{method, points, level, expiresIn}`.
     */
    fun sudoVerify(
        baseUrl: String,
        credential: Credential,
        password: String? = null,
        code: String? = null,
        method: String? = null
    ): Response {
        val payload = JSONObject()
        if (!password.isNullOrBlank()) payload.put("password", password)
        if (!code.isNullOrBlank()) {
            payload.put("code", code)
            if (!method.isNullOrBlank()) payload.put("method", method)
        }
        return postAuthorized(baseUrl, "/api/v2/me/sudo/verify", payload, credential)
    }

    /**
     * Reads the sudo state: `required`, `need`, `points`, `methods` and the
     * per-method hint. Lets a caller ask for the factor the account actually
     * has instead of guessing (a TOTP account cannot elevate with a password).
     */
    fun sudoStatus(baseUrl: String, credential: Credential, need: Int = 1): Response =
        getAuthorized(baseUrl, "/api/v2/me/sudo.json?need=$need", credential)

    /**
     * Mails a sudo code to the account's verified security address.
     *
     * Answers `{email, method, points, expiresIn}`; the app then verifies it
     * with [sudoVerify] and `method = "email"`. Worth 2 points, so it is how
     * an account that also has a verified mailbox reaches `need_policy`.
     */
    fun sudoSendCode(baseUrl: String, credential: Credential): Response =
        postAuthorized(baseUrl, "/api/v2/me/sudo/send-code", JSONObject(), credential)

    private fun postJson(
        url: String,
        payload: JSONObject,
        cookie: String?,
        bearer: String? = null
    ): Response {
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
                if (!bearer.isNullOrBlank()) {
                    setRequestProperty("Authorization", "Bearer $bearer")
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
        return Response(status, body, extractCookie(connection.headerFields), text)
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
            .filter { it.key.equals("Set-Cookie", ignoreCase = true) }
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
