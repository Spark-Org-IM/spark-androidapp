package org.sparkorg.sparkorg.push

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.core.app.RemoteInput
import org.sparkorg.sparkorg.R
import org.sparkorg.sparkorg.data.AppLog
import org.sparkorg.sparkorg.data.HomeUrlRepository
import org.sparkorg.sparkorg.data.SiteAuthApi
import org.sparkorg.sparkorg.data.push.ApprovalPush
import org.sparkorg.sparkorg.data.push.PushNotifications
import java.net.HttpURLConnection
import java.util.concurrent.Executors

/**
 * Handles the two actions on a phone-approval notification: deny straight from
 * the shade, or approve after typing the 2-character code into the inline
 * reply field.
 *
 * The work runs in a background executor but the process is kept alive with
 * `goAsync()`, so a result still arrives if the app is not in the foreground.
 *
 * Every outcome REPLACES the notification with a short-lived result instead of
 * cancelling it: after an inline reply the system keeps the notification on
 * screen until the app posts an update with the same id, so a plain cancel
 * looks like the tap did nothing. Result text is also the only feedback the
 * user can actually read while the shade is open, because toasts are drawn
 * behind it.
 *
 * Nothing here trusts the notification: the server is still the authority and
 * every error is mapped from its response.
 */
class ApprovalActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val id = intent.getLongExtra(EXTRA_ID, 0L)
        if (id <= 0L) return
        AppLog.i(TAG, "action=$action id=$id")
        val appContext = context.applicationContext
        val pending = goAsync()
        executor.execute {
            try {
                when (action) {
                    ACTION_DENY -> deny(appContext, intent, id)
                    ACTION_APPROVE -> {
                        val code = RemoteInput.getResultsFromIntent(intent)
                            ?.getCharSequence(EXTRA_CODE)
                            ?.toString()
                            .orEmpty()
                        approve(appContext, intent, id, code)
                    }
                }
            } catch (e: Exception) {
                AppLog.w(TAG, "Approval action failed", e)
            } finally {
                pending.finish()
            }
        }
    }

    /* ── approve ────────────────────────────────────────────────────────── */

    private fun approve(context: Context, intent: Intent, id: Long, raw: String) {
        val credential = SiteAuthApi.credential(context) ?: run {
            result(context, intent, R.string.approvals_sign_in, RESULT_LONG)
            return
        }
        val code = normalizeCode(raw)
        if (code == null) {
            val message = string(context, R.string.approvals_code_invalid_format)
            toast(context, message)
            repost(context, intent, message)
            return
        }
        val response = SiteAuthApi.approve(baseUrl(context), credential, id, code)
        if (response.status in 200..299) {
            result(context, intent, R.string.approvals_approved, RESULT_SHORT)
            toast(context, R.string.approvals_approved)
            return
        }
        if (response.status == HttpURLConnection.HTTP_UNAUTHORIZED) {
            result(context, intent, R.string.approvals_sign_in, RESULT_LONG)
            return
        }
        val error = response.body?.optJSONObject("error")
        when (error?.optString("code")) {
            "invalid_code" -> {
                val remaining = (error?.optInt("remaining", -1) ?: -1).coerceAtLeast(0)
                val message = string(context, R.string.approvals_code_wrong, remaining)
                toast(context, message)
                // Re-post the request so the code can be typed again; this also
                // releases the direct-reply hold the inline field leaves behind.
                repost(context, intent, message)
            }
            "approval_locked" -> {
                result(context, intent, R.string.approvals_code_locked, RESULT_MEDIUM)
                toast(context, R.string.approvals_code_locked)
            }
            "invalid_request" -> {
                val message = string(context, R.string.approvals_code_invalid_format)
                toast(context, message)
                repost(context, intent, message)
            }
            "forbidden", "cross_origin" -> {
                result(context, intent, R.string.approvals_code_forbidden, RESULT_LONG)
                toast(context, R.string.approvals_code_forbidden)
            }
            "not_found", "approval_not_pending", "approval_expired" -> {
                result(context, intent, R.string.approvals_handled, RESULT_MEDIUM)
                toast(context, R.string.approvals_handled)
            }
            "rate_limited" -> {
                val retry = error?.optInt("retryAfter", 0) ?: 0
                val message = string(context, R.string.approvals_rate_limited, retry)
                toast(context, message)
                repost(context, intent, message)
            }
            else -> {
                val message = string(context, R.string.approvals_approve_failed)
                toast(context, message)
                // A transient failure (offline, 5xx) leaves the request usable,
                // so keep the action available for a retry.
                repost(context, intent, message)
            }
        }
    }

    /* ── deny ───────────────────────────────────────────────────────────── */

    private fun deny(context: Context, intent: Intent, id: Long) {
        val credential = SiteAuthApi.credential(context) ?: run {
            result(context, intent, R.string.approvals_sign_in, RESULT_LONG)
            return
        }
        val response = SiteAuthApi.deny(baseUrl(context), credential, id)
        when {
            response.status in 200..299 -> {
                result(context, intent, R.string.approvals_denied, RESULT_SHORT)
                toast(context, R.string.approvals_denied)
            }
            response.status == HttpURLConnection.HTTP_NOT_FOUND -> {
                result(context, intent, R.string.approvals_handled, RESULT_MEDIUM)
                toast(context, R.string.approvals_handled)
            }
            response.status == HttpURLConnection.HTTP_UNAUTHORIZED -> {
                result(context, intent, R.string.approvals_sign_in, RESULT_LONG)
            }
            else -> toast(context, R.string.approvals_deny_failed)
        }
    }

    /* ── helpers ────────────────────────────────────────────────────────── */

    /**
     * Replaces the notification with the outcome. Must be a notification (not
     * `cancelApproval`): the system ignores cancels while an inline reply is
     * being confirmed, and this is the only readable feedback in the shade.
     */
    private fun result(context: Context, intent: Intent, outcomeRes: Int, timeoutMs: Long) {
        val id = intent.getLongExtra(EXTRA_ID, 0L)
        if (id <= 0L) return
        val detail = listOf(
            intent.getStringExtra(EXTRA_DETAIL).orEmpty(),
            intent.getStringExtra(EXTRA_IP).orEmpty()
        ).filter { it.isNotBlank() }.joinToString(" · ")
        PushNotifications.showApprovalResult(
            context,
            id,
            context.getString(outcomeRes),
            detail,
            timeoutMs
        )
    }

    /**
     * Rebuilds the notification with an explanation (wrong code, rate limit,
     * unreachable server) so the user can retry from the shade.
     */
    private fun repost(context: Context, intent: Intent, errorText: String) {
        val id = intent.getLongExtra(EXTRA_ID, 0L)
        val deadline = intent.getLongExtra(EXTRA_EXPIRES_AT, 0L)
        if (id <= 0L) return
        if (deadline in 1..System.currentTimeMillis()) {
            // The 5-minute window closed while we were talking to the server.
            result(context, intent, R.string.approvals_handled, RESULT_MEDIUM)
            toast(context, R.string.approvals_handled)
            return
        }
        PushNotifications.showApproval(
            context,
            ApprovalPush(
                id = id,
                kind = intent.getStringExtra(EXTRA_KIND).orEmpty(),
                detail = intent.getStringExtra(EXTRA_DETAIL).orEmpty(),
                ip = intent.getStringExtra(EXTRA_IP).orEmpty(),
                userAgent = intent.getStringExtra(EXTRA_USER_AGENT).orEmpty(),
                expiresIn = 0,
                createdAt = null
            ),
            errorText = errorText,
            expiresAtMs = deadline
        )
    }

    /** Uppercased, spaces stripped; null unless exactly 2 hex characters. */
    private fun normalizeCode(raw: String): String? {
        val code = raw.replace(Regex("\\s+"), "").uppercase()
        return code.takeIf { Regex("^[0-9A-F]{2}$").matches(it) }
    }

    private fun baseUrl(context: Context): String =
        HomeUrlRepository.getHomeUrl(context).trimEnd('/')

    private fun string(context: Context, resId: Int, vararg args: Any): String =
        context.getString(resId, *args)

    private fun toast(context: Context, resId: Int) =
        toast(context, context.getString(resId))

    private fun toast(context: Context, message: String) {
        main.post {
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        const val ACTION_APPROVE = "org.sparkorg.sparkorg.action.APPROVAL_APPROVE"
        const val ACTION_DENY = "org.sparkorg.sparkorg.action.APPROVAL_DENY"

        const val EXTRA_ID = "approval_id"
        const val EXTRA_KIND = "approval_kind"
        const val EXTRA_DETAIL = "approval_detail"
        const val EXTRA_IP = "approval_ip"
        const val EXTRA_USER_AGENT = "approval_user_agent"
        const val EXTRA_EXPIRES_AT = "approval_expires_at"
        const val EXTRA_CODE = "approval_code"

        /** How long the result notification stays on screen. */
        private const val RESULT_SHORT = 4_000L
        private const val RESULT_MEDIUM = 8_000L
        private const val RESULT_LONG = 15_000L

        private const val TAG = "ApprovalAction"

        private val executor = Executors.newSingleThreadExecutor()

        private val main = Handler(Looper.getMainLooper())
    }
}
