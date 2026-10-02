package org.sparkorg.sparkorg.data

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
     *   or a failure describing why the attempt was rejected.
     */
    fun signIn(username: String, password: String): SignInResult

    /**
     * Invalidates the session on the server.
     *
     * Called on sign-out so the token cannot be replayed. Failures are logged
     * and ignored: the local session is cleared regardless.
     */
    fun signOut(sessionToken: String)

    /**
     * Checks whether the given token is still accepted by the server.
     *
     * Used on app start to drop a session the server has already revoked.
     * Returns false when the check cannot be performed.
     */
    fun isSessionValid(sessionToken: String): Boolean
}

/** Outcome of an [AccountBackend.signIn] attempt. */
internal sealed class SignInResult {

    /** Credentials accepted; [sessionToken] is the value to persist. */
    data class Success(val sessionToken: String, val username: String) : SignInResult()

    /** The reason a sign-in attempt failed, mapped to a user-facing message. */
    enum class FailureKind {
        /** Username or password rejected by the server. */
        INVALID_CREDENTIALS,

        /** The server has password sign-in disabled. */
        PASSWORD_LOGIN_DISABLED,

        /** The server requires a 2FA code that the form did not provide. */
        TWO_FACTOR_REQUIRED,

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

    private val BACKENDS: Map<String, AccountBackend> = listOf(
        KomariBackend
    ).associateBy { it.accountId }

    /**
     * Returns the backend handling [accountId], or null when the account has no
     * sign-in support yet (the UI then keeps the stub behaviour).
     */
    fun byAccountId(accountId: String): AccountBackend? = BACKENDS[accountId]
}
