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
 *  - **system browser** via `/oauth/authorize` with PKCE S256. The browser
 *    returns `sparkorg://auth?code=…&state=…`; the app exchanges the code for
 *    a **v2 personal token** (`spark_...`), so every later call goes through
 *    `/api/v2` with the account's live permissions.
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

    /* ── Browser sign-in (returns a v2 personal token) ────────────────── */

    /**
     * Builds the authorization URL and stores the PKCE verifier until the
     * browser returns.
     *
     * A public client has no secret; the verifier is the only proof that the
     * app which started the flow is the one redeeming the code.
     */
    override fun beginWebLogin(context: Context): WebLoginRequest? {
        val pending = SiteWebLogin.newPending()
        if (!SessionStore.saveOAuthPending(context, accountId, pending.encode())) {
            AppLog.w(TAG, "Cannot start web sign-in: pending state was not persisted")
            return null
        }
        AppLog.d(TAG, "Starting browser sign-in for account=$accountId")
        return WebLoginRequest(SiteWebLogin.authorizeUrl(baseUrl(context), pending))
    }

    /**
     * Completes the browser flow.
     *
     * `state` is checked against the value stored by [beginWebLogin] before
     * anything else; the PKCE verifier is single-use and is cleared whether
     * the exchange succeeds or fails.
     */
    override fun completeWebLogin(context: Context, callback: Uri): SignInResult {
        if (!SiteWebLogin.isCallback(callback)) {
            return SignInResult.Failure(SignInResult.FailureKind.WEB_LOGIN_FAILED)
        }

        val pending = SiteWebLogin.Pending.decode(
            SessionStore.getOAuthPending(context, accountId)
        )
        // Single-use: a replayed callback (or a second rotation) must not work.
        SessionStore.clearOAuthPending(context, accountId)

        if (pending == null || callback.getQueryParameter("state") != pending.state) {
            AppLog.w(TAG, "Callback rejected: state mismatch or missing pending state")
            return SignInResult.Failure(SignInResult.FailureKind.WEB_LOGIN_FAILED)
        }

        val error = callback.getQueryParameter("error")
        if (!error.isNullOrBlank()) {
            AppLog.d(TAG, "Browser sign-in denied by user: error=$error")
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

        val response = SiteAuthApi.appToken(
            baseUrl(context),
            code,
            pending.verifier
        )
        val personalToken = SiteWebLogin.PersonalToken.fromResponse(response.body)
        if (response.status != HttpURLConnection.HTTP_OK || personalToken == null) {
            AppLog.w(TAG, "App-token exchange failed with HTTP ${response.status}")
            return SignInResult.Failure(SignInResult.FailureKind.WEB_LOGIN_FAILED)
        }

        AppLog.d(TAG, "Web sign-in succeeded for account=$accountId")
        // The bundle is a v2 personal token: `/api/v2` resolves its authority
        // from the account's live permissions on every request.
        return SignInResult.Success(
            sessionToken = personalToken.encode(),
            username = ""
        )
    }

    /* ── session lifecycle ────────────────────────────────────────────── */

    override fun signOut(context: Context, sessionToken: String) {
        val personalToken = SiteWebLogin.PersonalToken.decode(sessionToken)
        if (personalToken != null) {
            signOutPersonalToken(context, personalToken)
            return
        }
        // Best effort: the caller clears the local token even on failure.
        val response = SiteAuthApi.logout(baseUrl(context), sessionToken)
        if (response.status != HttpURLConnection.HTTP_OK) {
            AppLog.w(TAG, "Server-side logout failed with HTTP ${response.status}")
        }
    }

    /** Revokes the stored personal token; a missing id is cleared locally only. */
    private fun signOutPersonalToken(context: Context, token: SiteWebLogin.PersonalToken) {
        val tokenId = token.tokenId
        if (tokenId == null) {
            AppLog.w(TAG, "Personal token has no id; clearing it locally only")
            return
        }
        val response = SiteAuthApi.revokePersonalToken(
            baseUrl(context),
            token.token,
            tokenId
        )
        if (response.status != HttpURLConnection.HTTP_OK) {
            AppLog.w(TAG, "Token revocation failed with HTTP ${response.status}")
        }
    }

    override fun isSessionValid(context: Context, sessionToken: String): Boolean {
        if (SiteWebLogin.PersonalToken.decode(sessionToken) != null) {
            return loadV2User(context, sessionToken) != null
        }
        return SiteAuthApi.me(baseUrl(context), sessionToken).status == HttpURLConnection.HTTP_OK
    }

    override fun loadProfile(context: Context, sessionToken: String): AccountProfile? {
        val user = if (SiteWebLogin.PersonalToken.decode(sessionToken) != null) {
            loadV2User(context, sessionToken) ?: return null
        } else {
            val response = SiteAuthApi.me(baseUrl(context), sessionToken)
            if (response.status != HttpURLConnection.HTTP_OK) return null
            response.body?.optJSONObject("user") ?: return null
        }

        // Only public fields are read. `email` / `permissions` / `preferences`
        // are deliberately never displayed.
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

    /** The `user` object from `/api/v2/me.json` for a personal token. */
    private fun loadV2User(context: Context, sessionToken: String): JSONObject? {
        val personalToken = SiteWebLogin.PersonalToken.decode(sessionToken) ?: return null
        val response = SiteAuthApi.meBearer(baseUrl(context), personalToken.token)
        if (response.status != HttpURLConnection.HTTP_OK) return null
        return response.body?.optJSONObject("user")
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
