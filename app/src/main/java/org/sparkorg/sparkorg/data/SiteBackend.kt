package org.sparkorg.sparkorg.data

import android.content.Context
import java.net.HttpURLConnection

/**
 * [AccountBackend] implementation for the main Spark ORG site.
 *
 * Sign-in uses the v2 JSON API:
 *   - `POST /api/v2/auth/login` with username/password;
 *   - `POST /api/v2/auth/login/2fa` with a TOTP or recovery code when the
 *     first call answers `twofaRequired`.
 *
 * The session is the `spark_admin` cookie issued by the API. A successful
 * second-factor call re-keys the session, so its response cookie (not the
 * pending one) is the value persisted.
 *
 * All methods block: callers must run them off the main thread.
 */
internal object SiteBackend : AccountBackend {

    private const val TAG = "SiteBackend"

    /** Matches the "home" account id in [AccountRepository]. */
    override val accountId: String = "home"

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

    override fun signOut(context: Context, sessionToken: String) {
        // Best effort: the caller clears the local token even on failure.
        val response = SiteAuthApi.logout(baseUrl(context), sessionToken)
        if (response.status != HttpURLConnection.HTTP_OK) {
            AppLog.w(TAG, "Server-side logout failed with HTTP ${response.status}")
        }
    }

    override fun isSessionValid(context: Context, sessionToken: String): Boolean =
        SiteAuthApi.me(baseUrl(context), sessionToken).status == HttpURLConnection.HTTP_OK

    override fun loadProfile(context: Context, sessionToken: String): AccountProfile? {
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
