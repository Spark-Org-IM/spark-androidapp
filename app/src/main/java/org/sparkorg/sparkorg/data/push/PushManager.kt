package org.sparkorg.sparkorg.data.push

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import org.sparkorg.sparkorg.data.AppLog
import org.sparkorg.sparkorg.data.SessionStore
import org.unifiedpush.android.connector.UnifiedPush
import java.util.concurrent.Executors

/**
 * Owns the UnifiedPush registration and its server-side hook.
 *
 * Flow:
 *  1. `UnifiedPush.register()` asks the user's distributor (ntfy / NextPush /
 *     …) for an endpoint;
 *  2. [SparkPushService.onNewEndpoint] stores it and calls [requestSync];
 *  3. [syncHook] creates (or reuses) an outbound hook on the site whose
 *     `target_url` is that endpoint and `format=json`.
 *
 * Only one instance ("spark") is used, so a reinstall or a changed endpoint
 * can always be reconciled by listing the account's hooks and keeping the one
 * that points at the current endpoint.
 */
internal object PushManager {

    private const val TAG = "PushManager"

    /** UnifiedPush registration instance; one account per install. */
    const val INSTANCE = "spark"

    /** Label shown by the distributor UI for this registration. */
    private const val LABEL = "Spark Manage"

    private const val ACCOUNT_HOME = "home"

    /** First retry delay; doubles per attempt up to [RETRY_MAX_DELAY_MS]. */
    private const val RETRY_BASE_MS = 15_000L
    private const val RETRY_MAX_DELAY_MS = 5 * 60_000L

    /** Give up after roughly 12 minutes; the next app start tries again. */
    private const val RETRY_LIMIT = 6

    private val executor = Executors.newSingleThreadExecutor()

    /** Retry timers must run on the main thread. */
    private val main = Handler(Looper.getMainLooper())

    /** At most one retry is armed; [retryAttempt] drives the backoff. */
    private var retryRunnable: Runnable? = null
    private var retryAttempt = 0


    enum class EnableOutcome {
        /** Registered (or already was); the endpoint may arrive later. */
        ENABLED,

        /** Several distributors are installed; the picker was shown. */
        PENDING_PICK,

        /** No distributor app installed. */
        NO_DISTRIBUTOR,

        /** Registered, but the site session is missing so no hook exists yet. */
        NOT_SIGNED_IN
    }

    /** Package names of the installed UnifiedPush distributors. */
    fun distributors(context: Context): List<String> =
        runCatching { UnifiedPush.getDistributors(context.applicationContext) }
            .getOrElse {
                AppLog.w(TAG, "Cannot list distributors", it)
                emptyList()
            }

    /**
     * Turns push on.
     *
     * With several distributors installed [activity] is used to show the
     * system picker; the actual registration runs from its callback, so the
     * endpoint arrives asynchronously through the service either way.
     */
    fun enable(context: Context, activity: Activity?): EnableOutcome {
        val ctx = context.applicationContext
        val available = distributors(ctx)
        if (available.isEmpty()) return EnableOutcome.NO_DISTRIBUTOR

        clearRetry()
        PushStore.setEnabled(ctx, true)
        PushStore.setLastError(ctx, null)

        when {
            available.size == 1 -> {
                saveAndRegister(ctx, available.first())
            }

            activity != null -> {
                UnifiedPush.tryPickDistributor(activity) { success ->
                    if (success && PushStore.isEnabled(ctx)) {
                        // tryPickDistributor saved the choice itself.
                        register(ctx)
                    }
                }
                return EnableOutcome.PENDING_PICK
            }

            else -> {
                // Cannot pick without an Activity; keep the preference but
                // report that registration did not start.
                return EnableOutcome.NO_DISTRIBUTOR
            }
        }

        return if (isSignedIn(ctx)) EnableOutcome.ENABLED else EnableOutcome.NOT_SIGNED_IN
    }

    /** Turns push off and removes the hook from the site. */
    fun disable(context: Context) {
        val ctx = context.applicationContext
        clearRetry()
        PushStore.setEnabled(ctx, false)
        PushStore.setLastError(ctx, null)

        runCatching { UnifiedPush.unregister(ctx, INSTANCE) }
            .onFailure { AppLog.w(TAG, "Unregister failed", it) }

        val hookId = PushStore.hookId(ctx)
        PushStore.setHook(ctx, 0, null)
        PushStore.clearEndpoint(ctx)

        if (hookId > 0L) {
            executor.execute { PushApi.deleteHook(ctx, hookId) }
        }
    }

    /** True when the home account has a stored token. */
    fun isSignedIn(context: Context): Boolean =
        SessionStore.getToken(context.applicationContext, ACCOUNT_HOME)
            ?.isNotBlank() == true

    /**
     * Re-registers with the saved distributor on every app start / screen
     * resume.
     *
     * UnifiedPush asks clients to call `register` at every start so the
     * connector and the distributor cannot drift apart. A reboot, a
     * distributor update or a restored backup can otherwise leave the saved
     * endpoint dead while the local "enabled" flag still says push is on. The
     * distributor answers through [org.sparkorg.sparkorg.push.SparkPushService.onNewEndpoint],
     * which stores the (possibly new) endpoint and re-creates the site hook.
     *
     * Does nothing when push is off or no distributor is available.
     */
    fun renew(context: Context) {
        val ctx = context.applicationContext
        if (!PushStore.isEnabled(ctx)) return

        // After a restore the saved choice can be missing. Pick automatically
        // only when there is exactly one distributor; never show a picker
        // from a background start.
        if (UnifiedPush.getSavedDistributor(ctx).isNullOrBlank()) {
            val only = distributors(ctx).singleOrNull() ?: return
            UnifiedPush.saveDistributor(ctx, only)
        }

        runCatching { UnifiedPush.register(ctx, INSTANCE, LABEL) }
            .onFailure {
                AppLog.w(TAG, "Re-register failed", it)
                scheduleRetry(ctx, register = true)
            }
    }

    /**
     * Schedules [syncHook] on the shared background thread.
     *
     * [onComplete] runs on the main thread afterwards, so a screen can redraw
     * the state it just tried to reconcile instead of showing the previous
     * error until the next resume.
     */
    fun requestSync(context: Context, onComplete: (() -> Unit)? = null) {
        val ctx = context.applicationContext
        executor.execute {
            val retry = try {
                syncHook(ctx)
            } catch (e: Exception) {
                AppLog.w(TAG, "Hook sync failed", e)
                false
            }
            if (retry) scheduleRetry(ctx) else clearRetry()
            if (onComplete != null) {
                main.post(onComplete)
            }
        }
    }

    /**
     * Called when the distributor delivered a (possibly new) endpoint.
     *
     * A pending retry is for the previous state, so drop it and reconcile
     * immediately with the new endpoint.
     */
    fun onEndpointArrived(context: Context) {
        clearRetry()
        requestSync(context)
    }

    /** Drops any armed retry, e.g. after the registration was removed. */
    fun cancelRetries() {
        clearRetry()
    }

    /** Schedules deleting [hookId] without touching the current registration. */
    fun requestHookDelete(context: Context, hookId: Long) {
        val ctx = context.applicationContext
        executor.execute { PushApi.deleteHook(ctx, hookId) }
    }

    /**
     * Reconciles the site hook with the current endpoint.
     *
     * Lists the account's hooks, reuses the one already pointing at the
     * endpoint, and otherwise deletes this app's stale hooks before creating a
     * fresh one. Runs on the shared background thread only.
     *
     * @return true when the failure looks transient (offline, timeout, 5xx)
     *   and a later retry may succeed.
     */
    fun syncHook(context: Context): Boolean {
        if (!PushStore.isEnabled(context)) return false
        val endpoint = PushStore.endpoint(context)
        if (endpoint == null) {
            // Registration is still pending; the distributor can take a while
            // on a slow link. Clear only a stale "not signed in" left by an
            // earlier run, never a genuine registration failure.
            if (PushStore.lastError(context) == "not_signed_in" && isSignedIn(context)) {
                PushStore.setLastError(context, null)
            }
            return false
        }

        return when (val listed = PushApi.listHooks(context)) {
            is PushApi.Result.Unauthorized -> {
                if (PushStore.isEnabled(context)) {
                    PushStore.setLastError(context, unauthorizedCode(context))
                }
                false
            }

            is PushApi.Result.Failed -> {
                if (PushStore.isEnabled(context)) {
                    PushStore.setLastError(context, errorText(listed.status, listed.message))
                }
                isRetryable(listed.status)
            }

            is PushApi.Result.Ok -> reconcile(context, endpoint, listed.value)
        }
    }

    /**
     * Applies one successful hook listing for [endpoint].
     *
     * Every write re-checks that push is still on and the endpoint is still the
     * current one: a listing can take tens of seconds on a slow link, and the
     * user may have turned push off or received a new endpoint meanwhile.
     */
    private fun reconcile(
        context: Context,
        endpoint: String,
        hooks: List<PushApi.Hook>
    ): Boolean {
        val mine = hooks.filter { it.name == PushApi.HOOK_NAME }
        val matching = mine.firstOrNull { it.targetUrl == endpoint }
        if (matching != null) {
            // Keep the id; the secret is only needed for signature checks,
            // which UnifiedPush does not forward.
            if (stillCurrent(context, endpoint)) {
                PushStore.setHook(context, matching.id, null)
                PushStore.setLastError(context, null)
            }
            return false
        }

        // An old endpoint for a replaced registration: remove it so the
        // account does not accumulate dead hooks (max 5).
        mine.forEach { PushApi.deleteHook(context, it.id) }
        if (!stillCurrent(context, endpoint)) return false

        return when (val created = PushApi.createOutbound(context, endpoint)) {
            is PushApi.Result.Ok -> {
                if (stillCurrent(context, endpoint)) {
                    PushStore.setHook(context, created.value.id, created.value.secret)
                    PushStore.setLastError(context, null)
                } else {
                    // Disabled or replaced mid-request: do not leave an orphan.
                    executor.execute { PushApi.deleteHook(context, created.value.id) }
                }
                false
            }

            is PushApi.Result.Unauthorized -> {
                if (PushStore.isEnabled(context)) {
                    PushStore.setLastError(context, unauthorizedCode(context))
                }
                false
            }

            is PushApi.Result.Failed -> {
                if (PushStore.isEnabled(context)) {
                    PushStore.setLastError(context, errorText(created.status, created.message))
                }
                isRetryable(created.status)
            }
        }
    }

    /* ── plumbing ─────────────────────────────────────────────────────── */

    private fun saveAndRegister(context: Context, distributor: String) {
        UnifiedPush.saveDistributor(context, distributor)
        register(context)
    }

    private fun register(context: Context) {
        runCatching { UnifiedPush.register(context, INSTANCE, LABEL) }
            .onFailure {
                PushStore.setLastError(context, it.message ?: it.javaClass.simpleName)
                AppLog.w(TAG, "Register failed", it)
                scheduleRetry(context, register = true)
            }
    }

    /**
     * Re-registers after the distributor reported a transient network failure.
     *
     * `register()` is otherwise only called at startup and when Settings
     * resumes; a phone that just left a tunnel would stay unregistered until
     * then.
     */
    fun retryRegistration(context: Context) {
        scheduleRetry(context.applicationContext, register = true)
    }

    private fun errorText(status: Int, message: String?): String =
        message?.takeIf { it.isNotBlank() }
            ?: if (status == 0) "network_error" else "http_$status"

    /** Offline, timeout, rate limit and server errors are worth retrying. */
    private fun isRetryable(status: Int): Boolean =
        status == 0 || status == 429 || status in 500..599

    /** True while push is on and [endpoint] is still the active registration. */
    private fun stillCurrent(context: Context, endpoint: String): Boolean =
        PushStore.isEnabled(context) && PushStore.endpoint(context) == endpoint

    /**
     * Arms one retry, doubling the delay per attempt.
     *
     * Runs on the main thread so it can be cancelled cheaply and coalesced with
     * other retry sources; the actual work is posted back to [executor].
     */
    @Synchronized
    private fun scheduleRetry(context: Context, register: Boolean = false) {
        val ctx = context.applicationContext
        if (!PushStore.isEnabled(ctx)) {
            clearRetryLocked()
            return
        }
        if (retryAttempt >= RETRY_LIMIT) {
            AppLog.w(TAG, "Push retry limit reached; waiting for the next app start")
            return
        }
        retryRunnable?.let { main.removeCallbacks(it) }
        val delay = minOf(
            RETRY_BASE_MS shl retryAttempt.coerceAtMost(5),
            RETRY_MAX_DELAY_MS
        )
        retryAttempt++
        val runnable = Runnable {
            synchronized(this) { retryRunnable = null }
            if (!PushStore.isEnabled(ctx)) return@Runnable
            if (register) {
                renew(ctx)
                requestSync(ctx)
            } else {
                requestSync(ctx)
            }
        }
        retryRunnable = runnable
        main.postDelayed(runnable, delay)
    }

    /** Cancels any armed retry and restarts the backoff sequence. */
    @Synchronized
    private fun clearRetry() {
        clearRetryLocked()
    }

    private fun clearRetryLocked() {
        retryRunnable?.let { main.removeCallbacks(it) }
        retryRunnable = null
        retryAttempt = 0
    }

    /**
     * Tells the three ways a hook call can answer 401 apart:
     *  - no local session at all (`not_signed_in`);
     *  - a saved session the server rejects (`session_expired`);
     *  - a valid session that only the hooks endpoint rejects.
     */
    private fun unauthorizedCode(context: Context): String = when {
        !isSignedIn(context) -> "not_signed_in"
        PushApi.sessionValid(context) -> "hooks_unauthorized"
        else -> "session_expired"
    }
}
