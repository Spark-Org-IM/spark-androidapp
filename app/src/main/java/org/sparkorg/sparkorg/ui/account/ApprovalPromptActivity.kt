package org.sparkorg.sparkorg.ui.account

import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.text.InputType
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.sparkorg.sparkorg.R
import org.sparkorg.sparkorg.data.AppLanguageManager
import org.sparkorg.sparkorg.data.AppLog
import org.sparkorg.sparkorg.data.AppThemeManager
import org.sparkorg.sparkorg.data.HomeUrlRepository
import org.sparkorg.sparkorg.data.SiteAuthApi
import org.sparkorg.sparkorg.data.push.PushNotifications
import java.net.HttpURLConnection
import java.util.concurrent.Executors

/**
 * The consent prompt, floating over whatever is on screen.
 *
 * The notification buttons cannot carry the decision themselves: on some ROMs
 * (HONOR MagicOS / Android 15 among them) the inline reply and the broadcast
 * behind the button are never delivered, so the tap used to do nothing at all.
 * An activity started from a PendingIntent is always honoured, and a
 * dialog-shaped host keeps the interaction as light as the notification.
 *
 * Two outcomes are possible here, both decided by the server: approve with the
 * 2-character code shown in the browser, or deny. Everything that needs more
 * room (signing in, the full list) hands over to [ApprovalCenterActivity].
 */
class ApprovalPromptActivity : AppCompatActivity() {

    private val executor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())

    private var requestId = 0L
    private var kind = ""
    private var detail = ""
    private var denyRequest = false

    /** True while the approve/deny request is in flight. */
    private var submitting = false

    /** The dialog currently on screen. */
    private var dialog: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLanguageManager.applyStoredLanguage(this)
        AppThemeManager.applyStoredTheme(this)
        AppLog.init(applicationContext)

        requestId = intent.getLongExtra(EXTRA_ID, 0L)
        kind = intent.getStringExtra(EXTRA_KIND).orEmpty()
        detail = intent.getStringExtra(EXTRA_DETAIL).orEmpty()
        denyRequest = intent.getBooleanExtra(EXTRA_DENY, false)

        if (requestId <= 0L) {
            close()
            return
        }
        if (SiteAuthApi.credential(applicationContext) == null) {
            // Signing in needs the full screen, so hand over rather than ask for
            // a code this device cannot use yet.
            openList()
            return
        }

        // The banner disappears at the server's deadline; a prompt that outlived
        // it could only answer "expired", so close at the same moment.
        val deadline = intent.getLongExtra(EXTRA_EXPIRES_AT, 0L)
        if (deadline > 0L) {
            val left = deadline - System.currentTimeMillis()
            if (left <= 0L) {
                close()
                return
            }
            handler.postDelayed({ close() }, left)
        }

        if (denyRequest) showDenyPrompt() else showCodePrompt(null)
    }

    /* ── prompts ────────────────────────────────────────────────────────── */

    /**
     * Asks for the consent code. [remaining] is the server's count of tries
     * left after a wrong code, or null on the first attempt.
     */
    private fun showCodePrompt(remaining: Int?) {
        val input = EditText(this).apply {
            hint = getString(R.string.approvals_code_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            filters = arrayOf(InputFilter.LengthFilter(3))
            isSingleLine = true
        }
        val message = buildString {
            append(
                getString(
                    if (kind == "login") R.string.approvals_code_message_login
                    else R.string.approvals_code_message_sudo,
                    detail
                )
            )
            if (remaining != null) {
                append("\n\n")
                append(getString(R.string.approvals_code_wrong, remaining))
            }
        }
        val shown = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.approvals_code_title)
            .setMessage(message)
            .setView(input)
            .setPositiveButton(R.string.approvals_approve, null)
            .setNegativeButton(R.string.account_cancel) { _, _ -> close() }
            .setNeutralButton(R.string.approvals_open_list) { _, _ -> openList() }
            .create()
        shown.setOnShowListener {
            shown.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val code = normalizeCode(input.text?.toString().orEmpty())
                if (code == null) {
                    input.error = getString(R.string.approvals_code_invalid_format)
                    return@setOnClickListener
                }
                approve(code)
            }
        }
        shown.setOnCancelListener { close() }
        shown.show()
        dialog = shown
        input.requestFocus()
    }

    private fun showDenyPrompt() {
        val shown = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.approvals_deny_title)
            .setMessage(R.string.approvals_deny_message)
            .setPositiveButton(R.string.approvals_deny) { _, _ -> deny() }
            .setNegativeButton(R.string.account_cancel) { _, _ -> close() }
            .setNeutralButton(R.string.approvals_open_list) { _, _ -> openList() }
            .create()
        shown.setOnCancelListener { close() }
        shown.show()
        dialog = shown
    }

    /** Replaces the prompt: one calm line while the request is in flight. */
    private fun showBusy() {
        dialog?.dismiss()
        dialog = MaterialAlertDialogBuilder(this)
            .setMessage(R.string.approvals_submitting)
            .setCancelable(false)
            .show()
    }

    /* ── requests ───────────────────────────────────────────────────────── */

    private fun approve(code: String) {
        val credential = SiteAuthApi.credential(applicationContext) ?: run {
            openList()
            return
        }
        if (submitting) return
        submitting = true
        showBusy()
        guardTimeout()
        val base = baseUrl()
        executor.execute {
            val response = SiteAuthApi.approve(base, credential, requestId, code)
            handler.post {
                if (isFinishing || isDestroyed) return@post
                submitting = false
                handler.removeCallbacks(timeoutRunnable)
                handleApproval(response)
            }
        }
    }

    private fun handleApproval(response: SiteAuthApi.Response) {
        if (response.status in 200..299) {
            PushNotifications.cancelApproval(this, requestId)
            toast(R.string.approvals_approved)
            close()
            return
        }
        val error = response.body?.optJSONObject("error")
        when (error?.optString("code")) {
            // The code can be mistyped; keep the prompt so the user can retry.
            "invalid_code" -> {
                dialog?.dismiss()
                dialog = null
                showCodePrompt((error?.optInt("remaining", -1) ?: -1).coerceAtLeast(0))
            }
            "approval_locked" -> handled(R.string.approvals_code_locked)
            "invalid_request" -> finishWithAlert(getString(R.string.approvals_code_invalid_format))
            "forbidden", "cross_origin" -> handled(R.string.approvals_code_forbidden)
            "not_found", "approval_not_pending", "approval_expired" ->
                handled(R.string.approvals_handled)
            "rate_limited" -> finishWithAlert(
                getString(R.string.approvals_rate_limited, error?.optInt("retryAfter", 0) ?: 0)
            )
            else -> finishWithAlert(getString(R.string.approvals_approve_failed))
        }
    }

    private fun deny() {
        val credential = SiteAuthApi.credential(applicationContext) ?: run {
            openList()
            return
        }
        if (submitting) return
        submitting = true
        showBusy()
        guardTimeout()
        val base = baseUrl()
        executor.execute {
            val response = SiteAuthApi.deny(base, credential, requestId)
            handler.post {
                if (isFinishing || isDestroyed) return@post
                submitting = false
                handler.removeCallbacks(timeoutRunnable)
                when {
                    response.status in 200..299 -> {
                        PushNotifications.cancelApproval(this, requestId)
                        toast(R.string.approvals_denied)
                        close()
                    }
                    response.status == HttpURLConnection.HTTP_NOT_FOUND ->
                        handled(R.string.approvals_handled)
                    else -> finishWithAlert(getString(R.string.approvals_deny_failed))
                }
            }
        }
    }

    /**
     * A request that never answers must not leave a dead dialog on screen: the
     * busy line is replaced with the failure message after [TIMEOUT_MS].
     */
    private fun guardTimeout() {
        handler.removeCallbacks(timeoutRunnable)
        handler.postDelayed(timeoutRunnable, TIMEOUT_MS)
    }

    /** One-shot failure message for a submit that never answers. */
    private val timeoutRunnable = Runnable {
        if (!submitting) return@Runnable
        submitting = false
        finishWithAlert(getString(R.string.approvals_approve_failed))
    }

    /* ── helpers ────────────────────────────────────────────────────────── */

    /** Request is gone server-side: drop its notification and say so. */
    private fun handled(textRes: Int) {
        PushNotifications.cancelApproval(this, requestId)
        finishWithAlert(getString(textRes))
    }

    private fun finishWithAlert(message: String) {
        dialog?.dismiss()
        dialog = MaterialAlertDialogBuilder(this)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok) { _, _ -> close() }
            .create()
        dialog?.setOnCancelListener { close() }
        dialog?.show()
    }

    /** Uppercased, spaces stripped; null unless exactly 2 hex characters. */
    private fun normalizeCode(raw: String): String? {
        val code = raw.replace(Regex("\\s+"), "").uppercase()
        return code.takeIf { Regex("^[0-9A-F]{2}$").matches(it) }
    }

    /** The full page, positioned on this request when it is still listed. */
    private fun openList() {
        startActivity(
            Intent(this, ApprovalCenterActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(ApprovalCenterActivity.EXTRA_APPROVAL_ID, requestId)
                putExtra(ApprovalCenterActivity.EXTRA_APPROVAL_DENY, denyRequest)
            }
        )
        close()
    }

    /**
     * Closes the prompt.
     *
     * The prompt lives in its own task (`excludeFromRecents`, separate
     * affinity), so it never leaves a black card in recents. Removing that task
     * returns to whatever was in front before: the app if it was already open,
     * otherwise the launcher. The app's own task is never touched.
     */
    private fun close() {
        if (isTaskRoot) finishAndRemoveTask() else finish()
    }

    private fun baseUrl(): String =
        HomeUrlRepository.getHomeUrl(applicationContext).trimEnd('/')

    private fun toast(resId: Int) {
        Toast.makeText(this, resId, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        executor.shutdownNow()
    }

    companion object {
        /** Filled in by the notification action's PendingIntent. */
        const val EXTRA_ID = "approval_id"
        const val EXTRA_KIND = "approval_kind"
        const val EXTRA_DETAIL = "approval_detail"
        const val EXTRA_DENY = "approval_deny"
        const val EXTRA_EXPIRES_AT = "approval_expires_at"

        /** Give up on an unanswered request rather than hang forever. */
        private const val TIMEOUT_MS = 25_000L
    }
}
