package org.sparkorg.sparkorg.ui.notices

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.Spannable
import android.text.SpannableString
import android.text.method.LinkMovementMethod
import android.text.style.URLSpan
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.text.HtmlCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.sparkorg.sparkorg.R
import org.sparkorg.sparkorg.data.AppLanguageManager
import org.sparkorg.sparkorg.data.AppLog
import org.sparkorg.sparkorg.data.AppThemeManager
import org.sparkorg.sparkorg.data.NoticeApi
import org.sparkorg.sparkorg.data.SiteApi
import org.sparkorg.sparkorg.databinding.ActivityNoticeDetailBinding
import org.sparkorg.sparkorg.util.applyEdgeToEdge
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Full notice body.
 *
 * The centre used to dismiss a notice the moment it was tapped, which meant a
 * long notice was unreadable and reading was indistinguishable from deleting.
 * This screen shows the whole body (HTML or plain text), marks the notice read
 * on the server, and keeps archive/delete as explicit actions.
 */
class NoticeDetailActivity : AppCompatActivity() {

    private lateinit var binding: ActivityNoticeDetailBinding
    private val executor: ExecutorService = Executors.newSingleThreadExecutor()

    private var id = 0L
    private var link: String? = null
    private var done = false
    private var snoozedUntil: String? = null
    private var stateChanged = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLanguageManager.applyStoredLanguage(this)
        AppThemeManager.applyStoredTheme(this)
        AppLog.init(applicationContext)

        binding = ActivityNoticeDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyEdgeToEdge(binding.root)

        setSupportActionBar(binding.toolbarNoticeDetail)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        binding.toolbarNoticeDetail.setNavigationOnClickListener { finish() }

        id = intent.getLongExtra(EXTRA_ID, 0L)
        done = intent.getBooleanExtra(EXTRA_DONE, false)
        snoozedUntil = intent.getStringExtra(EXTRA_SNOOZED_UNTIL)?.takeIf { it.isNotBlank() }
        link = intent.getStringExtra(EXTRA_LINK)?.takeIf { it.isNotBlank() }

        render()
        markReadIfNeeded()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.notice_detail, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(R.id.action_notice_done)?.title =
            getString(if (done) R.string.notice_detail_restore else R.string.notice_detail_done)
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> {
                finish()
                true
            }
            R.id.action_notice_snooze -> {
                showSnoozeDialog()
                true
            }
            R.id.action_notice_done -> {
                setState(if (done) "restore" else "done")
                true
            }
            R.id.action_notice_delete -> {
                confirmDelete()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    /* ── rendering ──────────────────────────────────────────────────────── */

    private fun render() {
        binding.textNoticeDetailTitle.text =
            intent.getStringExtra(EXTRA_TITLE).orEmpty()
                .ifBlank { getString(R.string.notice_center_untitled) }

        val time = NoticeTime.format(intent.getStringExtra(EXTRA_CREATED_AT))
        binding.textNoticeDetailTime.text = time
        binding.textNoticeDetailTime.visibility =
            if (time.isBlank()) View.GONE else View.VISIBLE
        binding.textNoticeDetailBadge.visibility = if (done) View.VISIBLE else View.GONE
        renderSnoozed()

        val level = intent.getStringExtra(EXTRA_LEVEL).orEmpty()
        binding.viewNoticeDetailLevel.setBackgroundColor(
            getColor(
                when (level) {
                    "danger" -> R.color.notice_danger
                    "warn" -> R.color.notice_warn
                    "success" -> R.color.notice_success
                    else -> R.color.notice_info
                }
            )
        )

        val body = intent.getStringExtra(EXTRA_BODY).orEmpty()
        if (body.isBlank()) {
            binding.textNoticeDetailBody.visibility = View.GONE
        } else {
            binding.textNoticeDetailBody.visibility = View.VISIBLE
            binding.textNoticeDetailBody.text = bodyHtml(body).withAbsoluteLinks()
            binding.textNoticeDetailBody.movementMethod = LinkMovementMethod.getInstance()
        }

        val absolute = link?.let { SiteApi.toAbsoluteUrl(applicationContext, it) }
            ?.takeIf { it.isNotBlank() }
        if (absolute != null) {
            val target: String = absolute
            binding.buttonNoticeDetailLink.visibility = View.VISIBLE
            binding.buttonNoticeDetailLink.setOnClickListener { openExternal(target) }
        } else {
            binding.buttonNoticeDetailLink.visibility = View.GONE
        }
    }

    private fun renderSnoozed() {
        val active = NoticeTime.isFuture(snoozedUntil)
        binding.textNoticeDetailSnoozed.visibility = if (active) View.VISIBLE else View.GONE
        binding.textNoticeDetailSnoozed.text = if (active) {
            getString(
                R.string.notice_snoozed_until,
                NoticeTime.format(snoozedUntil)
            )
        } else {
            ""
        }
    }

    /**
     * The API may send plain text with newlines or markup. Treating a body
     * without tags as text keeps `<` in prose (for example "a<b") literal.
     */
    private fun bodyHtml(body: String): CharSequence {
        val html = if (body.contains('<')) body else body.replace("\n", "<br>")
        return HtmlCompat.fromHtml(html, HtmlCompat.FROM_HTML_MODE_LEGACY)
    }

    /** Same rewrite as the news detail: relative hrefs otherwise go nowhere. */
    private fun CharSequence.withAbsoluteLinks(): CharSequence {
        val spannable: Spannable = if (this is Spannable) this else SpannableString(this)
        val spans = spannable.getSpans(0, spannable.length, URLSpan::class.java)
        for (span in spans) {
            val raw = span.url ?: continue
            val absolute = SiteApi.toAbsoluteUrl(applicationContext, raw)
            if (absolute == raw) continue
            val start = spannable.getSpanStart(span)
            val end = spannable.getSpanEnd(span)
            val flags = spannable.getSpanFlags(span)
            spannable.removeSpan(span)
            spannable.setSpan(URLSpan(absolute), start, end, flags)
        }
        return spannable
    }

    private fun openExternal(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: ActivityNotFoundException) {
            AppLog.w(TAG, "No browser for notice link", e)
            Toast.makeText(this, R.string.notice_center_open_failed, Toast.LENGTH_SHORT).show()
        }
    }

    /* ── state ──────────────────────────────────────────────────────────── */

    /** Opening is read: no banner, no deletion, no data loss. */
    private fun markReadIfNeeded() {
        if (id <= 0L || intent.getBooleanExtra(EXTRA_READ, false)) return
        executor.execute {
            NoticeApi.setState(applicationContext, id, "read")
        }
        stateChanged = true
        finishWith(ACTION_READ)
    }

    private fun showSnoozeDialog() {
        if (id <= 0L) return
        val options = ArrayList<Pair<String, Int?>>()
        if (NoticeTime.isFuture(snoozedUntil)) {
            options.add(getString(R.string.notice_snooze_cancel) to null)
        }
        options.add(getString(R.string.notice_snooze_1h) to 60)
        options.add(getString(R.string.notice_snooze_3h) to 180)
        options.add(getString(R.string.notice_snooze_1d) to 1440)
        options.add(getString(R.string.notice_snooze_3d) to 4320)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.notice_detail_snooze_title)
            .setItems(options.map { it.first }.toTypedArray()) { _, which ->
                when (val minutes = options[which].second) {
                    null -> setState("restore", null)
                    else -> setState("snooze", snoozeUntil(minutes))
                }
            }
            .setNegativeButton(R.string.account_cancel, null)
            .show()
    }

    private fun snoozeUntil(minutes: Int): String {
        val calendar = Calendar.getInstance()
        calendar.add(Calendar.MINUTE, minutes)
        return SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(calendar.time)
    }

    private fun setState(action: String, until: String? = null) {
        if (id <= 0L) {
            finish()
            return
        }
        executor.execute {
            val result = NoticeApi.setState(applicationContext, id, action, until)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                when (result) {
                    is NoticeApi.Result.Ok -> {
                        if (action == "done") {
                            done = true
                            snoozedUntil = null
                        } else if (action == "restore") {
                            done = false
                            snoozedUntil = null
                        } else if (action == "snooze") {
                            done = false
                            snoozedUntil = until
                        }
                        invalidateOptionsMenu()
                        binding.textNoticeDetailBadge.visibility =
                            if (done) View.VISIBLE else View.GONE
                        renderSnoozed()
                        stateChanged = true
                        val name = when (action) {
                            "done" -> ACTION_DONE
                            "restore" -> ACTION_RESTORE
                            "snooze" -> ACTION_SNOOZE
                            else -> ACTION_READ
                        }
                        finishWith(name, until)
                    }
                    is NoticeApi.Result.Unauthorized -> toast(R.string.notice_center_sign_in_required)
                    is NoticeApi.Result.Failed -> toast(R.string.notice_action_failed)
                }
            }
        }
    }

    private fun confirmDelete() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.notice_detail_delete)
            .setMessage(R.string.notice_detail_delete_confirm)
            .setNegativeButton(R.string.account_cancel, null)
            .setPositiveButton(R.string.notice_detail_delete) { _, _ -> delete() }
            .show()
    }

    private fun delete() {
        if (id <= 0L) return
        executor.execute {
            val result = NoticeApi.setState(applicationContext, id, "delete")
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                when (result) {
                    is NoticeApi.Result.Ok -> {
                        stateChanged = true
                        finishWith(ACTION_DELETE)
                    }
                    is NoticeApi.Result.Unauthorized -> toast(R.string.notice_center_sign_in_required)
                    is NoticeApi.Result.Failed -> toast(R.string.notice_action_failed)
                }
            }
        }
    }

    private fun finishWith(action: String, until: String? = null) {
        val data = Intent()
            .putExtra(RESULT_ID, id)
            .putExtra(RESULT_ACTION, action)
        if (until != null) data.putExtra(RESULT_UNTIL, until)
        setResult(RESULT_OK, data)
        if (action != ACTION_READ) finish()
    }

    private fun toast(resId: Int) {
        Toast.makeText(this, resId, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        super.onDestroy()
        executor.shutdownNow()
    }

    companion object {
        const val EXTRA_ID = "notice_id"
        const val EXTRA_TITLE = "notice_title"
        const val EXTRA_BODY = "notice_body"
        const val EXTRA_LEVEL = "notice_level"
        const val EXTRA_LINK = "notice_link"
        const val EXTRA_CREATED_AT = "notice_created_at"
        const val EXTRA_READ = "notice_read"
        const val EXTRA_DONE = "notice_done"
        const val EXTRA_SNOOZED_UNTIL = "notice_snoozed_until"

        const val RESULT_ID = "notice_result_id"
        const val RESULT_ACTION = "notice_result_action"
        const val RESULT_UNTIL = "notice_result_until"

        const val ACTION_READ = "read"
        const val ACTION_DONE = "done"
        const val ACTION_RESTORE = "restore"
        const val ACTION_DELETE = "delete"
        const val ACTION_SNOOZE = "snooze"

        private const val TAG = "NoticeDetail"
    }
}
