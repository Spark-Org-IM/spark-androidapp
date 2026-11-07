package org.sparkorg.sparkorg.data

import android.content.Context
import android.net.Uri
import org.json.JSONObject
import java.net.HttpURLConnection

/**
 * [AccountBackend] implementation for the main Spark ORG site.
 *
 * Two sign-in paths share one stored session:
 *
 *  - **in-app password** via `POST /api/v2/auth/login`, followed by
 *    `POST /api/v2/auth/login/2fa` (TOTP / recovery code) when the server
 *    answers `twofaRequired`. The stored session is the `spark_admin` cookie.
 *  - **system browser OAuth** via `/oauth/authorize` with PKCE S256. The
 *    browser returns `sparkorg://auth?code=…&state=…`; the app exchanges the
 *    code at `/oauth/token` and stores the access/refresh token bundle.
 *
 * A successful second-factor call re-keys the cookie session, so its response
 * cookie (not the pending one) is the value persisted.
 *
 * All methods block: callers must run them off the main thread.
 */
internal object SiteBackend : AccountBackend {

    private const val TAG = "SiteBackend"

    /** Matches the "home" account id in [AccountRepository]. */
    override val accountId: String = "home"

    /* ── password + TOTP ──────────────────────────────────────────────── */

    override fun signIn(context: Context, username: String, password: String): SignInResult {
        val response = SiteAuthApi.login(baseUrl(context), username, password)
        if (response.status == HttpURLConnection.HTTP_UNAUTHORIZED) {
            return SignInResult.Failure(SignInResult.FailureKind.INVALID_CREDENTIALS)
        }
        if (response.status == HTTP_TOO_MANY_REQUESTS) {
            return SignInResult.Failure(SignInResult.FailureKind.LOGIN_LOCKED)
        }
        if (response.status != HttpURLConnection.HTTP_OK) {
            AppLog.w(TAG, "Sign-in rejected with HTTP ${response.status}")
            return SignInResult.Failure(SignInResult.FailureKind.UNREACHABLE)
        }

        val body = response.body
            ?: return SignInResult.Failure(SignInResult.FailureKind.UNREACHABLE)
        val cookie = response.cookie

        if (body.optBoolean("twofaRequired", false)) {
            // The pending session is required for step 2; without the cookie
            // the password step cannot be completed.
            if (cookie.isNullOrBlank()) {
                return SignInResult.Failure(SignInResult.FailureKind.UNREACHABLE)
            }
            val methods = body.optJSONArray("methods")?.let { array ->
                (0 until array.length()).map { array.optString(it) }
            }.orEmpty()
            return SignInResult.TwoFactorRequired(cookie, methods)
        }

        if (!body.optBoolean("ok", false) || cookie.isNullOrBlank()) {
            return SignInResult.Failure(SignInResult.FailureKind.UNREACHABLE)
        }

        AppLog.d(TAG, "Sign-in succeeded for account=$accountId")
        return SignInResult.Success(
            sessionToken = cookie,
            username = body.optJSONObject("user")?.optString("username").orEmpty()
                .ifBlank { username }
        )
    }

    override fun signInTwoFactor(
        context: Context,
        pendingToken: String,
        code: String
    ): SignInResult {
        val response = SiteAuthApi.loginTwoFactor(baseUrl(context), pendingToken, code)
        val body = response.body

        if (response.status == HttpURLConnection.HTTP_OK && body?.optBoolean("ok") == true) {
            // finishLogin() regenerates the session id, so the cookie in THIS
            // response replaces the pending one. Keeping the pending value
            // would persist a session the server already invalidated.
            val cookie = response.cookie ?: pendingToken
            return SignInResult.Success(
                sessionToken = cookie,
                username = body.optJSONObject("user")?.optString("username").orEmpty()
            )
        }

        val errorCode = body?.optJSONObject("error")?.optString("code")
        return when {
            response.status == HTTP_TOO_MANY_REQUESTS ->
                SignInResult.Failure(SignInResult.FailureKind.TOO_MANY_ATTEMPTS)
            response.status == HttpURLConnection.HTTP_UNAUTHORIZED && errorCode == "twofa_expired" ->
                SignInResult.Failure(SignInResult.FailureKind.TWO_FACTOR_EXPIRED)
            response.status == HttpURLConnection.HTTP_UNAUTHORIZED ->
                SignInResult.Failure(SignInResult.FailureKind.INVALID_CODE)
            else ->
                SignInResult.Failure(SignInResult.FailureKind.UNREACHABLE)
        }
    }

    /* ── OAuth through the system browser ─────────────────────────────── */

    /**
     * Builds the authorization URL and stores the PKCE verifier until the
     * browser returns.
     *
     * A public client has no secret; the verifier is the only proof that the
     * app which started the flow is the one redeeming the code.
     */
    override fun beginWebLogin(context: Context): WebLoginRequest? {
        val pending = SiteOAuth.newPending()
        if (!SessionStore.saveOAuthPending(context, accountId, pending.encode())) {
            AppLog.w(TAG, "Cannot start OAuth: pending state was not persisted")
            return null
        }
        AppLog.d(TAG, "Starting OAuth web sign-in for account=$accountId")
        return WebLoginRequest(SiteOAuth.authorizeUrl(baseUrl(context), pending))
    }

    /**
     * Completes the browser flow.
     *
     * `state` is checked against the value stored by [beginWebLogin] before
     * anything else; the PKCE verifier is single-use and is cleared whether
     * the exchange succeeds or fails.
     */
    override fun completeWebLogin(context: Context, callback: Uri): SignInResult {
        if (!SiteOAuth.isCallback(callback)) {
            return SignInResult.Failure(SignInResult.FailureKind.WEB_LOGIN_FAILED)
        }

        val pending = SiteOAuth.Pending.decode(
            SessionStore.getOAuthPending(context, accountId)
        )
        // Single-use: a replayed callback (or a second rotation) must not work.
        SessionStore.clearOAuthPending(context, accountId)

        if (pending == null || callback.getQueryParameter("state") != pending.state) {
            AppLog.w(TAG, "OAuth callback rejected: state mismatch or missing pending state")
            return SignInResult.Failure(SignInResult.FailureKind.WEB_LOGIN_FAILED)
        }

        val error = callback.getQueryParameter("error")
        if (!error.isNullOrBlank()) {
            AppLog.d(TAG, "OAuth denied by user: error=$error")
            return SignInResult.Failure(
                if (error == "access_denied") {
                    SignInResult.FailureKind.WEB_LOGIN_CANCELLED
                } else {
                    SignInResult.FailureKind.WEB_LOGIN_FAILED
                }
            )
        }

        val code = callback.getQueryParameter("code")
        if (code.isNullOrBlank()) {
            return SignInResult.Failure(SignInResult.FailureKind.WEB_LOGIN_FAILED)
        }

        val response = SiteAuthApi.oauthToken(
            baseUrl(context),
            code,
            pending.verifier
        )
        val tokens = SiteOAuth.Tokens.fromResponse(response.body)
        if (response.status != HttpURLConnection.HTTP_OK || tokens == null) {
            AppLog.w(TAG, "OAuth token exchange failed with HTTP ${response.status}")
            return SignInResult.Failure(SignInResult.FailureKind.WEB_LOGIN_FAILED)
        }

        AppLog.d(TAG, "OAuth sign-in succeeded for account=$accountId")
        // The bundle is the persisted session token: it carries the refresh
        // token, which the cookie path does not have.
        return SignInResult.Success(sessionToken = tokens.encode(), username = "")
    }

    /* ── session lifecycle ────────────────────────────────────────────── */

    override fun signOut(context: Context, sessionToken: String) {
        val tokens = SiteOAuth.Tokens.decode(sessionToken)
        if (tokens != null) {
            signOutOAuth(context, tokens)
            return
        }
        // Best effort: the caller clears the local token even on failure.
        val response = SiteAuthApi.logout(baseUrl(context), sessionToken)
        if (response.status != HttpURLConnection.HTTP_OK) {
            AppLog.w(TAG, "Server-side logout failed with HTTP ${response.status}")
        }
    }

    /** Revokes both OAuth tokens; a public client authenticates by id alone. */
    private fun signOutOAuth(context: Context, tokens: SiteOAuth.Tokens) {
        val base = baseUrl(context)
        val access = SiteAuthApi.oauthRevoke(base, tokens.accessToken, "access_token")
        if (access.status != HttpURLConnection.HTTP_OK) {
            AppLog.w(TAG, "Access-token revocation failed with HTTP ${access.status}")
        }
        tokens.refreshToken?.let { refresh ->
            val result = SiteAuthApi.oauthRevoke(base, refresh, "refresh_token")
            if (result.status != HttpURLConnection.HTTP_OK) {
                AppLog.w(TAG, "Refresh-token revocation failed with HTTP ${result.status}")
            }
        }
    }

    override fun isSessionValid(context: Context, sessionToken: String): Boolean {
        if (SiteOAuth.Tokens.decode(sessionToken) != null) {
            return fetchUserInfo(context, sessionToken) != null
        }
        return SiteAuthApi.me(baseUrl(context), sessionToken).status == HttpURLConnection.HTTP_OK
    }

    override fun loadProfile(context: Context, sessionToken: String): AccountProfile? {
        if (SiteOAuth.Tokens.decode(sessionToken) != null) {
            val info = fetchUserInfo(context, sessionToken) ?: return null
            // Only public fields are read. `email` is deliberately ignored.
            return AccountProfile(
                username = info.optString("username"),
                displayName = info.optString("name").ifBlank {
                    info.optString("username")
                },
                role = info.optString("role")
            )
        }

        val response = SiteAuthApi.me(baseUrl(context), sessionToken)
        if (response.status != HttpURLConnection.HTTP_OK) return null
        val user = response.body?.optJSONObject("user") ?: return null

        return AccountProfile(
            username = user.optString("username"),
            displayName = user.optString("display_name").ifBlank {
                user.optString("username")
            },
            role = user.optString("role"),
            createdAt = user.optString("created_at").takeIf { it.isNotBlank() },
            lastLoginAt = user.optString("last_login_at").takeIf { it.isNotBlank() },
            pgpFingerprint = user.optString("pgp_fingerprint").takeIf { it.isNotBlank() }
        )
    }

    /**
     * Loads `/oauth/userinfo`, refreshing the access token first when it is
     * near expiry and once more when the server rejects it.
     *
     * A rotated refresh token is persisted immediately, otherwise the next
     * call would present a token the server has already revoked.
     */
    private fun fetchUserInfo(context: Context, sessionToken: String): JSONObject? {
        val stored = SiteOAuth.Tokens.decode(sessionToken) ?: return null
        val tokens = if (stored.isExpired()) {
            refreshTokens(context, stored) ?: return null
        } else {
            stored
        }

        var response = SiteAuthApi.userInfo(baseUrl(context), tokens.accessToken)
        if (response.status == HttpURLConnection.HTTP_UNAUTHORIZED) {
            val refreshed = refreshTokens(context, tokens) ?: return null
            response = SiteAuthApi.userInfo(baseUrl(context), refreshed.accessToken)
        }
        if (response.status != HttpURLConnection.HTTP_OK) return null
        return response.body
    }

    /** Refreshes the bundle and stores the rotated tokens on success. */
    private fun refreshTokens(
        context: Context,
        tokens: SiteOAuth.Tokens
    ): SiteOAuth.Tokens? {
        val refreshToken = tokens.refreshToken
        if (refreshToken.isNullOrBlank()) {
            AppLog.w(TAG, "OAuth access token expired and no refresh token is stored")
            return null
        }
        val response = SiteAuthApi.oauthRefresh(baseUrl(context), refreshToken)
        val refreshed = SiteOAuth.Tokens.fromResponse(response.body)
        if (response.status != HttpURLConnection.HTTP_OK || refreshed == null) {
            AppLog.w(TAG, "OAuth refresh failed with HTTP ${response.status}")
            return null
        }
        // The old refresh token was revoked by the server: persist the new one.
        SessionStore.saveToken(context, accountId, refreshed.encode())
        return refreshed
    }

    /** Opens the site's login page; the browser handles passkeys / autofill. */
    override fun webLoginUrl(context: Context): String = "${baseUrl(context)}/login"

    /** The site may be reached through a custom or auto-synced home address. */
    private fun baseUrl(context: Context): String =
        HomeUrlRepository.getHomeUrl(context).trimEnd('/')

    private companion object {
        /** Not exposed by [HttpURLConnection]. */
        const val HTTP_TOO_MANY_REQUESTS = 429
    }
}
