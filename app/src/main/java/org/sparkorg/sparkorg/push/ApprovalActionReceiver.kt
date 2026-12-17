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
 * Feedback is a toast plus an updated notification; a handled request removes
 * its own notification.
 *
 * Nothing here trusts the notification: the server is still the authority and
 * every error is mapped from its response.
 */
class ApprovalActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val id = intent.getLongExtra(EXTRA_ID, 0L)
        if (id <= 0L) return
        val appContext = context.applicationContext
        val pending = goAsync()
        executor.execute {
            try {
                when (action) {
                    ACTION_DENY -> deny(appContext, id)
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
            toast(context, R.string.approvals_sign_in)
            return
        }
        val code = normalizeCode(raw)
        if (code == null) {
            toast(context, R.string.approvals_code_invalid_format)
            repost(context, intent, string(context, R.string.approvals_code_invalid_format))
            return
        }
        val response = SiteAuthApi.approve(baseUrl(context), credential, id, code)
        if (response.status in 200..299) {
            PushNotifications.cancelApproval(context, id)
            toast(context, R.string.approvals_approved)
            return
        }
        val error = response.body?.optJSONObject("error")
        when (error?.optString("code")) {
            "invalid_code" -> {
                val remaining = (error?.optInt("remaining", -1) ?: -1).coerceAtLeast(0)
                val message = string(context, R.string.approvals_code_wrong, remaining)
                toast(context, message)
                repost(context, intent, message)
            }
            "approval_locked" -> {
                PushNotifications.cancelApproval(context, id)
                toast(context, R.string.approvals_code_locked)
            }
            "invalid_request" -> {
                toast(context, R.string.approvals_code_invalid_format)
                repost(context, intent, string(context, R.string.approvals_code_invalid_format))
            }
            "forbidden", "cross_origin" -> {
                PushNotifications.cancelApproval(context, id)
                toast(context, R.string.approvals_code_forbidden)
            }
            "not_found", "approval_not_pending", "approval_expired" -> {
                PushNotifications.cancelApproval(context, id)
                toast(context, R.string.approvals_handled)
            }
            "rate_limited" -> {
                val retry = error?.optInt("retryAfter", 0) ?: 0
                toast(context, string(context, R.string.approvals_rate_limited, retry))
                repost(context, intent, string(context, R.string.approvals_rate_limited, retry))
            }
            else -> {
                toast(context, R.string.approvals_approve_failed)
                repost(context, intent, string(context, R.string.approvals_approve_failed))
            }
        }
    }

    /* ── deny ───────────────────────────────────────────────────────────── */

    private fun deny(context: Context, id: Long) {
        val credential = SiteAuthApi.credential(context) ?: run {
            toast(context, R.string.approvals_sign_in)
            return
        }
        val response = SiteAuthApi.deny(baseUrl(context), credential, id)
        when {
            response.status in 200..299 -> {
                PushNotifications.cancelApproval(context, id)
                toast(context, R.string.approvals_denied)
            }
            response.status == HttpURLConnection.HTTP_NOT_FOUND -> {
                PushNotifications.cancelApproval(context, id)
                toast(context, R.string.approvals_handled)
            }
            else -> toast(context, R.string.approvals_deny_failed)
        }
    }

    /* ── helpers ────────────────────────────────────────────────────────── */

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
            PushNotifications.cancelApproval(context, id)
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

        private const val TAG = "ApprovalAction"

        private val executor = Executors.newSingleThreadExecutor()

        private val main = Handler(Looper.getMainLooper())
    }
}
