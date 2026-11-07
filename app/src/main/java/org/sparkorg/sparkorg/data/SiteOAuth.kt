package org.sparkorg.sparkorg.data

import android.net.Uri
import android.util.Base64
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Configuration and helpers for the OAuth 2.0 authorization-code flow with PKCE.
 *
 * The app is a **public** OAuth client: an APK cannot keep a `client_secret`,
 * so none is shipped. The server therefore requires PKCE S256 for this client,
 * which is what protects the authorization code on the custom-scheme redirect.
 *
 * The server must have a matching client registered:
 *
 * ```
 * client_id    = spark-android
 * client_type  = public
 * redirect_uri = sparkorg://auth
 * ```
 *
 * The redirect URI is matched exactly, so the intent filter in
 * `AndroidManifest.xml` and [REDIRECT_URI] must stay identical.
 */
internal object SiteOAuth {

    /** Registered client id; must match the server's `oauth_clients` row. */
    const val CLIENT_ID = "spark-android"

    /** Exact redirect URI registered for [CLIENT_ID]. */
    const val REDIRECT_URI = "sparkorg://auth"

    /** Only non-private profile data is requested. */
    const val SCOPE = "profile"

    const val CALLBACK_SCHEME = "sparkorg"
    const val CALLBACK_HOST = "auth"

    /** Refresh this long before the access token actually expires. */
    private const val EXPIRY_SKEW_MS = 60_000L

    /** Values kept between opening the browser and receiving the callback. */
    data class Pending(val state: String, val verifier: String) {

        fun encode(): String = JSONObject().apply {
            put("kind", "oauth-pending")
            put("state", state)
            put("verifier", verifier)
        }.toString()

        companion object {
            fun decode(raw: String?): Pending? {
                if (raw.isNullOrBlank()) return null
                return try {
                    val json = JSONObject(raw)
                    if (json.optString("kind") != "oauth-pending") return null
                    val state = json.optString("state")
                    val verifier = json.optString("verifier")
                    if (state.isBlank() || verifier.isBlank()) null else Pending(state, verifier)
                } catch (e: Exception) {
                    null
                }
            }
        }
    }

    /**
     * Tokens persisted as the account's session.
     *
     * The value is stored by [SessionStore], which encrypts it at rest. The
     * refresh token rotates on every refresh, so callers must persist the
     * returned bundle after refreshing.
     */
    data class Tokens(
        val accessToken: String,
        val refreshToken: String?,
        val expiresAtMs: Long,
        val scope: String?
    ) {

        fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean =
            nowMs >= expiresAtMs - EXPIRY_SKEW_MS

        fun encode(): String = JSONObject().apply {
            put("kind", "oauth")
            put("access", accessToken)
            if (refreshToken != null) put("refresh", refreshToken)
            put("expiresAt", expiresAtMs)
            if (!scope.isNullOrBlank()) put("scope", scope)
        }.toString()

        companion object {
            fun decode(raw: String?): Tokens? {
                if (raw.isNullOrBlank()) return null
                return try {
                    val json = JSONObject(raw)
                    if (json.optString("kind") != "oauth") return null
                    val access = json.optString("access")
                    if (access.isBlank()) return null
                    Tokens(
                        accessToken = access,
                        refreshToken = json.optString("refresh").takeIf { it.isNotBlank() },
                        expiresAtMs = json.optLong("expiresAt", 0L),
                        scope = json.optString("scope").takeIf { it.isNotBlank() }
                    )
                } catch (e: Exception) {
                    null
                }
            }

            /** Parses the token endpoint's JSON answer. */
            fun fromResponse(
                body: JSONObject?,
                nowMs: Long = System.currentTimeMillis()
            ): Tokens? {
                if (body == null) return null
                val access = body.optString("access_token")
                if (access.isBlank()) return null
                val expiresIn = body.optLong("expires_in", 3600L).coerceAtLeast(60L)
                return Tokens(
                    accessToken = access,
                    refreshToken = body.optString("refresh_token").takeIf { it.isNotBlank() },
                    expiresAtMs = nowMs + expiresIn * 1000L,
                    scope = body.optString("scope").takeIf { it.isNotBlank() }
                )
            }
        }
    }

    /** Creates a fresh single-use state and PKCE verifier. */
    fun newPending(): Pending {
        val random = SecureRandom()
        return Pending(
            state = randomToken(random, 16),
            verifier = randomToken(random, 32)
        )
    }

    /** S256 challenge: `BASE64URL(SHA256(verifier))` without padding. */
    fun codeChallenge(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(verifier.toByteArray(Charsets.US_ASCII))
        return Base64.encodeToString(
            digest,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
    }

    /** The authorization URL opened in the system browser. */
    fun authorizeUrl(baseUrl: String, pending: Pending): String =
        Uri.parse("${baseUrl.trimEnd('/')}/oauth/authorize").buildUpon()
            .appendQueryParameter("client_id", CLIENT_ID)
            .appendQueryParameter("redirect_uri", REDIRECT_URI)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("scope", SCOPE)
            .appendQueryParameter("state", pending.state)
            .appendQueryParameter("code_challenge", codeChallenge(pending.verifier))
            .appendQueryParameter("code_challenge_method", "S256")
            .build()
            .toString()

    /** True when [uri] is this app's OAuth redirect. */
    fun isCallback(uri: Uri): Boolean =
        uri.scheme.equals(CALLBACK_SCHEME, ignoreCase = true) &&
            uri.host.equals(CALLBACK_HOST, ignoreCase = true)

    /** URL-safe random text without padding (43 chars for 32 bytes). */
    private fun randomToken(random: SecureRandom, size: Int): String {
        val bytes = ByteArray(size)
        random.nextBytes(bytes)
        return Base64.encodeToString(
            bytes,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
    }
}
