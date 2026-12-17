package org.sparkorg.sparkorg.ui.account

import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import org.sparkorg.sparkorg.R
import org.sparkorg.sparkorg.data.AppLanguageManager
import org.sparkorg.sparkorg.data.AppLog
import org.sparkorg.sparkorg.data.AppThemeManager
import org.sparkorg.sparkorg.data.HomeUrlRepository
import org.sparkorg.sparkorg.data.SiteAuthApi
import org.sparkorg.sparkorg.data.push.PushNotifications
import org.sparkorg.sparkorg.databinding.ActivityApprovalCenterBinding
import org.sparkorg.sparkorg.util.applyEdgeToEdge
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Phone approvals for browser sign-ins and sudo elevations (server 0.18.0).
 *
 * The browser shows a 2-character consent code; only the person holding the
 * phone can read it, so approving always requires typing it — a stray tap or a
 * remote attacker cannot authorize anything.
 *
 * The app only lists / approves / denies. Signing in and elevating are then
 * completed by the browser's own polling, so this device's session is never
 * touched.
 *
 * The list is polled every few seconds while the screen is visible and never
 * cached. The countdown is derived from the server's `expiresIn`, so a slow or
 * unresponsive network cannot make an expired request look valid.
 */
class ApprovalCenterActivity : AppCompatActivity() {

    private lateinit var binding: ActivityApprovalCenterBinding
    private val adapter = ApprovalAdapter(
        { showCodeDialog(it) },
        ::confirmDeny,
        { showEmpty(R.string.approvals_empty) }
    )
    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())

    /** Bumped on every start/stop so stale responses are dropped. */
    private var generation = 0

    /** True while a list request is in flight, so polls cannot overlap. */
    private var loading = false

    /** True while an approve/deny request is in flight. */
    private var submitting = false

    /** Ids shown by the last refresh, so vanished requests drop their banner. */
    private val knownIds = mutableSetOf<Long>()

    /**
     * Request the notification pointed at, plus whether the user tapped
     * "deny". Consumed once so polling never reopens the dialog.
     */
    private var focusId = 0L
    private var focusDeny = false

    /**
     * Timestamp of the last approve/deny. A list response that started before
     * it is discarded: it may still contain the row the user just handled.
     */
    private var lastActionAtMs = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLanguageManager.applyStoredLanguage(this)
        AppThemeManager.applyStoredTheme(this)
        AppLog.init(applicationContext)

        binding = ActivityApprovalCenterBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyEdgeToEdge(binding.root)

        setSupportActionBar(binding.toolbarApprovals)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        binding.toolbarApprovals.setNavigationOnClickListener { finish() }

        binding.listApprovals.layoutManager = LinearLayoutManager(this)
        binding.listApprovals.adapter = adapter

        readFocus(intent)

        if (SiteAuthApi.credential(applicationContext) == null) {
            showEmpty(R.string.approvals_sign_in)
        }
    }

    /* ── opened from a notification ─────────────────────────────────────── */

    /**
     * The notification's buttons carry the request id and the direction, so the
     * user lands straight in the dialog instead of hunting for the row. Reading
     * extras is safe: only this app's own PendingIntents launch this screen.
     */
    private fun readFocus(intent: Intent?) {
        val id = intent?.getLongExtra(EXTRA_APPROVAL_ID, 0L) ?: 0L
        focusId = if (id > 0L) id else 0L
        focusDeny = intent?.getBooleanExtra(EXTRA_APPROVAL_DENY, false) == true
    }

    /** Opens the code (or deny) dialog for the focused request, once. */
    private fun actOnFocus(request: ApprovalRequest) {
        focusId = 0L
        if (focusDeny) confirmDeny(request) else showCodeDialog(request)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        readFocus(intent)
        if (focusId <= 0L) return
        // Already loaded? Act at once. Otherwise the next poll delivers the row.
        val known = adapter.snapshot().firstOrNull { it.id == focusId }
        if (known != null) {
            actOnFocus(known)
        } else {
            scheduleRefresh(0L)
        }
    }

    override fun onResume() {
        super.onResume()
        if (SiteAuthApi.credential(applicationContext) == null) {
            showEmpty(R.string.approvals_sign_in)
            return
        }
        startPolling()
    }

    override fun onPause() {
        stopPolling()
        super.onPause()
    }

    /* ── polling ────────────────────────────────────────────────────────── */

    private fun startPolling() {
        generation++
        loading = false
        scheduleRefresh(0L)
        scheduleTick()
    }

    private fun stopPolling() {
        generation++
        loading = false
        handler.removeCallbacksAndMessages(null)
    }

    private fun scheduleRefresh(delayMs: Long) {
        val gen = generation
        handler.postDelayed({
            if (gen != generation) return@postDelayed
            refresh(gen)
        }, delayMs)
    }

    private fun refresh(gen: Int) {
        if (loading) return
        val credential = SiteAuthApi.credential(applicationContext) ?: run {
            showEmpty(R.string.approvals_sign_in)
            return
        }
        loading = true
        val base = baseUrl()
        val startedAt = System.currentTimeMillis()
        executor.execute {
            val response = SiteAuthApi.approvals(base, credential)
            handler.post {
                if (gen != generation || isFinishing || isDestroyed) return@post
                loading = false
                // A response that predates the user's last action is stale.
                if (startedAt >= lastActionAtMs) render(response)
                scheduleRefresh(REFRESH_INTERVAL_MS)
            }
        }
    }

    private fun render(response: SiteAuthApi.Response) {
        binding.progressApprovals.visibility = View.GONE
        if (response.status !in 200..299) {
            when (response.status) {
                java.net.HttpURLConnection.HTTP_UNAUTHORIZED -> showEmpty(R.string.approvals_sign_in)
                java.net.HttpURLConnection.HTTP_NOT_FOUND,
                java.net.HttpURLConnection.HTTP_BAD_METHOD -> showEmpty(R.string.approvals_unsupported)
                else -> if (adapter.itemCount == 0) showEmpty(R.string.approvals_error)
            }
            return
        }
        val requests = parse(response.body?.optJSONArray("requests"))
        // A request approved on another device (or expired server-side) must
        // not keep a dead banner on this phone.
        val current = requests.mapTo(HashSet()) { it.id }
        knownIds.filterNot { it in current }
            .forEach { PushNotifications.cancelApproval(this, it) }
        knownIds.clear()
        knownIds.addAll(current)
        adapter.submit(requests)
        if (requests.isEmpty()) showEmpty(R.string.approvals_empty) else hideEmpty()

        // Arrived from a notification? Open that row's dialog now that the list
        // is authoritative. A request the server no longer lists is gone.
        val focus = focusId
        if (focus > 0L) {
            focusId = 0L
            val request = requests.firstOrNull { it.id == focus }
            if (request != null) {
                actOnFocus(request)
            } else {
                alert(R.string.approvals_handled)
            }
        }
    }

    private fun parse(array: org.json.JSONArray?): List<ApprovalRequest> {
        if (array == null) return emptyList()
        val now = System.currentTimeMillis()
        val result = ArrayList<ApprovalRequest>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val id = item.optLong("id", 0L)
            if (id <= 0L) continue
            val expiresIn = item.optInt("expiresIn", 0)
            if (expiresIn <= 0) continue
            result.add(
                ApprovalRequest(
                    id = id,
                    kind = item.optString("kind"),
                    detail = item.optString("detail").ifBlank { item.optString("ip") },
                    ip = item.optString("ip"),
                    userAgent = item.optString("userAgent"),
                    createdAt = item.optString("createdAt").takeIf { it.isNotBlank() },
                    expiresAtMs = now + TimeUnit.SECONDS.toMillis(expiresIn.toLong())
                )
            )
        }
        return result
    }

    private fun scheduleTick() {
        val gen = generation
        handler.postDelayed({
            if (gen != generation) return@postDelayed
            adapter.tick(System.currentTimeMillis())
            scheduleTick()
        }, TICK_INTERVAL_MS)
    }

    private fun showEmpty(textRes: Int) {
        binding.progressApprovals.visibility = View.GONE
        binding.textApprovalsEmpty.visibility = View.VISIBLE
        binding.textApprovalsEmpty.setText(textRes)
    }

    private fun hideEmpty() {
        binding.textApprovalsEmpty.visibility = View.GONE
    }

    /* ── approve ────────────────────────────────────────────────────────── */

    /**
     * Asks for the consent code. [remaining] is the server's count of tries
     * left after a wrong code, or null on the first attempt.
     */
    private fun showCodeDialog(request: ApprovalRequest, remaining: Int? = null) {
        if (submitting) return
        val input = EditText(this).apply {
            hint = getString(R.string.approvals_code_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            filters = arrayOf(InputFilter.LengthFilter(3))
            isSingleLine = true
        }
        val message = buildString {
            append(
                getString(
                    if (request.isLogin) R.string.approvals_code_message_login
                    else R.string.approvals_code_message_sudo,
                    request.detail
                )
            )
            if (remaining != null) {
                append("\n\n")
                append(getString(R.string.approvals_code_wrong, remaining))
            }
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.approvals_code_title)
            .setMessage(message)
            .setView(input)
            .setPositiveButton(R.string.approvals_approve, null)
            .setNegativeButton(R.string.account_cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val code = normalizeCode(input.text?.toString().orEmpty())
                if (code == null) {
                    input.error = getString(R.string.approvals_code_invalid_format)
                    return@setOnClickListener
                }
                dialog.dismiss()
                approve(request, code)
            }
        }
        dialog.show()
        input.requestFocus()
    }

    /** Uppercased, spaces stripped; null unless exactly 2 hex characters. */
    private fun normalizeCode(raw: String): String? {
        val code = raw.replace(Regex("\\s+"), "").uppercase()
        return code.takeIf { Regex("^[0-9A-F]{2}$").matches(it) }
    }

    private fun approve(request: ApprovalRequest, code: String) {
        val credential = SiteAuthApi.credential(applicationContext) ?: return
        if (submitting) return
        submitting = true
        val base = baseUrl()
        executor.execute {
            val response = SiteAuthApi.approve(base, credential, request.id, code)
            handler.post {
                if (isFinishing || isDestroyed) return@post
                submitting = false
                lastActionAtMs = System.currentTimeMillis()
                handleApproveResponse(request, response)
                scheduleRefresh(0L)
            }
        }
    }

    private fun handleApproveResponse(request: ApprovalRequest, response: SiteAuthApi.Response) {
        if (response.status in 200..299) {
            adapter.remove(request.id)
            PushNotifications.cancelApproval(this, request.id)
            Toast.makeText(this, R.string.approvals_approved, Toast.LENGTH_SHORT).show()
            return
        }
        val error = response.body?.optJSONObject("error")
        when (error?.optString("code")) {
            "invalid_code" -> {
                val remaining = error?.optInt("remaining", -1) ?: -1
                showCodeDialog(request, remaining.coerceAtLeast(0))
            }
            "approval_locked" -> {
                adapter.remove(request.id)
                PushNotifications.cancelApproval(this, request.id)
                alert(R.string.approvals_code_locked)
            }
            "invalid_request" -> alert(R.string.approvals_code_invalid_format)
            "forbidden", "cross_origin" -> alert(R.string.approvals_code_forbidden)
            "not_found", "approval_not_pending", "approval_expired" -> {
                adapter.remove(request.id)
                PushNotifications.cancelApproval(this, request.id)
                alert(R.string.approvals_handled)
            }
            "rate_limited" -> {
                val retry = error?.optInt("retryAfter", 0) ?: 0
                alert(getString(R.string.approvals_rate_limited, retry))
            }
            else -> alert(R.string.approvals_approve_failed)
        }
    }

    /* ── deny ───────────────────────────────────────────────────────────── */

    private fun confirmDeny(request: ApprovalRequest) {
        if (submitting) return
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.approvals_deny_title)
            .setMessage(R.string.approvals_deny_message)
            .setPositiveButton(R.string.approvals_deny) { _, _ -> deny(request) }
            .setNegativeButton(R.string.account_cancel, null)
            .show()
    }

    private fun deny(request: ApprovalRequest) {
        val credential = SiteAuthApi.credential(applicationContext) ?: return
        if (submitting) return
        submitting = true
        val base = baseUrl()
        executor.execute {
            val response = SiteAuthApi.deny(base, credential, request.id)
            handler.post {
                if (isFinishing || isDestroyed) return@post
                submitting = false
                lastActionAtMs = System.currentTimeMillis()
                if (response.status in 200..299) {
                    adapter.remove(request.id)
                    PushNotifications.cancelApproval(this, request.id)
                    Toast.makeText(this, R.string.approvals_denied, Toast.LENGTH_SHORT).show()
                } else if (response.status == java.net.HttpURLConnection.HTTP_NOT_FOUND) {
                    adapter.remove(request.id)
                    PushNotifications.cancelApproval(this, request.id)
                    alert(R.string.approvals_handled)
                } else {
                    alert(R.string.approvals_deny_failed)
                }
                scheduleRefresh(0L)
            }
        }
    }

    private fun alert(textRes: Int) = alert(getString(textRes))

    private fun alert(message: String) {
        MaterialAlertDialogBuilder(this)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun baseUrl(): String =
        HomeUrlRepository.getHomeUrl(applicationContext).trimEnd('/')

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        executor.shutdownNow()
    }

    companion object {
        /** Set by the notification buttons; the row to open on arrival. */
        const val EXTRA_APPROVAL_ID = "approval_id"
        const val EXTRA_APPROVAL_DENY = "approval_deny"
    }

    private companion object {
        /** List poll interval; the server asks for 2–3 seconds. */
        const val REFRESH_INTERVAL_MS = 2_500L

        /** Countdown refresh; independent of the network. */
        const val TICK_INTERVAL_MS = 1_000L
    }
}
