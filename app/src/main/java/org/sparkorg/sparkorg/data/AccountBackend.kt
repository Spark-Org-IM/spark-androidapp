package org.sparkorg.sparkorg.data

import android.content.Context

/**
 * Contract every sign-in backend must satisfy.
 *
 * The Account screen never talks to a specific service directly; it goes
 * through this interface. Adding a new platform therefore means writing one
 * implementation and registering it in [AccountBackends.byAccountId] — no UI
 * change is required.
 *
 * Implementations must be safe to call from a background thread: all methods
 * perform blocking network I/O and must not touch the UI.
 */
internal interface AccountBackend {

    /** Stable identifier, matching the account id in [AccountRepository]. */
    val accountId: String

    /**
     * Signs in with the given credentials.
     *
     * @return [SignInResult.Success] carrying the session token to persist,
     *   [SignInResult.TwoFactorRequired] when the password was accepted but a
     *   second factor is still needed, or a failure describing why the attempt
     *   was rejected.
     */
    fun signIn(context: Context, username: String, password: String): SignInResult

    /**
     * Completes a sign-in that returned [SignInResult.TwoFactorRequired].
     *
     * [pendingToken] is the short-lived token from that result; [code] is a
     * TOTP or one-time recovery code. Backends without a second step keep the
     * default "not supported" answer.
     */
    fun signInTwoFactor(
        context: Context,
        pendingToken: String,
        code: String
    ): SignInResult = SignInResult.Failure(SignInResult.FailureKind.TWO_FACTOR_UNAVAILABLE)

    /**
     * Invalidates the session on the server.
     *
     * Called on sign-out so the token cannot be replayed. Failures are logged
     * and ignored: the local session is cleared regardless.
     */
    fun signOut(context: Context, sessionToken: String)

    /**
     * Checks whether the given token is still accepted by the server.
     *
     * Used on app start to drop a session the server has already revoked.
     * Returns false when the check cannot be performed.
     */
    fun isSessionValid(context: Context, sessionToken: String): Boolean

    /**
     * Loads the non-private profile shown after sign-in.
     *
     * Implementations must never expose private fields (account e-mail,
     * tokens, preferences, PGP private material, ...). Returns null when the
     * profile cannot be loaded or when the backend has no profile concept.
     */
    fun loadProfile(context: Context, sessionToken: String): AccountProfile? = null

    /**
     * URL of the service's web sign-in page, if it has one.
     *
     * The UI opens this in the system browser (never an embedded WebView), so
     * passkeys and the browser's password manager work with the current
     * browser, not the app's WebView engine.
     */
    fun webLoginUrl(context: Context): String? = null
}

/** Non-private account details rendered after a successful sign-in. */
internal data class AccountProfile(
    val username: String,
    val displayName: String,
    val role: String,
    val createdAt: String? = null,
    val lastLoginAt: String? = null,
    val pgpFingerprint: String? = null
)

/** Outcome of an [AccountBackend.signIn] attempt. */
internal sealed class SignInResult {

    /** Credentials accepted; [sessionToken] is the value to persist. */
    data class Success(val sessionToken: String, val username: String) : SignInResult()

    /**
     * The password was accepted, but the account needs a TOTP or recovery code.
     *
     * [pendingToken] must be passed back to [AccountBackend.signInTwoFactor];
     * it is a short-lived server-side session, not the final session token.
     * [methods] lists the accepted factors, so the UI can tell a TOTP user
     * from a passkey-only account that has to use the web flow.
     */
    data class TwoFactorRequired(
        val pendingToken: String,
        val methods: List<String>
    ) : SignInResult()

    /** The reason a sign-in attempt failed, mapped to a user-facing message. */
    enum class FailureKind {
        /** Username or password rejected by the server. */
        INVALID_CREDENTIALS,

        /** The server has password sign-in disabled. */
        PASSWORD_LOGIN_DISABLED,

        /** The server requires a two-factor method the app cannot complete. */
        TWO_FACTOR_UNAVAILABLE,

        /** The entered TOTP / recovery code was rejected. */
        INVALID_CODE,

        /** The pending two-factor session expired; start over with the password. */
        TWO_FACTOR_EXPIRED,

        /** Too many wrong codes; start over with the password. */
        TOO_MANY_ATTEMPTS,

        /** Too many wrong passwords; the account is temporarily locked. */
        LOGIN_LOCKED,

        /** Network error, timeout or malformed response. */
        UNREACHABLE
    }

    /** Credentials rejected; see [kind] for the reason. */
    data class Failure(val kind: FailureKind) : SignInResult()
}

/**
 * Registry mapping an account id to its backend implementation.
 *
 * This is the single place to touch when a new platform is added: implement
 * [AccountBackend], then add one entry below.
 */
internal object AccountBackends {

    private val BACKENDS: Map<String, AccountBackend> = listOf<AccountBackend>(
        SiteBackend,
        KomariBackend
    ).associateBy { it.accountId }

    /**
     * Returns the backend handling [accountId], or null when the account has no
     * sign-in support yet (the UI then keeps the stub behaviour).
     */
    fun byAccountId(accountId: String): AccountBackend? = BACKENDS[accountId]
}
