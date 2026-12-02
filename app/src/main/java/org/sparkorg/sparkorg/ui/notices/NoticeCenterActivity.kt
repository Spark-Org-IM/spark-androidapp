package org.sparkorg.sparkorg.ui.notices

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.sparkorg.sparkorg.R
import org.sparkorg.sparkorg.data.AppLanguageManager
import org.sparkorg.sparkorg.data.AppLog
import org.sparkorg.sparkorg.data.AppThemeManager
import org.sparkorg.sparkorg.data.NoticeApi
import org.sparkorg.sparkorg.databinding.ActivityNoticeCenterBinding
import org.sparkorg.sparkorg.util.applyEdgeToEdge
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Notice centre: paginated history, unread markers and "mark all read".
 *
 * A tap dismisses the row locally and on the server, then opens its link. The
 * old banner-only API is displayed as-is with a short hint.
 */
class NoticeCenterActivity : AppCompatActivity() {

    private lateinit var binding: ActivityNoticeCenterBinding
    private val adapter = NoticeAdapter { onNoticeClicked(it) }

    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())

    private var generation = 0
    private var hasMore = false
    private var loadingMore = false

    /** True when the server only returned the old banner notices. */
    private var legacyMode = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLanguageManager.applyStoredLanguage(this)
        AppThemeManager.applyStoredTheme(this)
        AppLog.init(applicationContext)

        binding = ActivityNoticeCenterBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyEdgeToEdge(binding.root)

        setSupportActionBar(binding.toolbarNoticeCenter)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        binding.toolbarNoticeCenter.setNavigationOnClickListener { finish() }

        binding.listNoticeCenter.layoutManager = LinearLayoutManager(this)
        binding.listNoticeCenter.adapter = adapter
        binding.swipeNoticeCenter.setOnRefreshListener { reload(fromSwipe = true) }
        binding.listNoticeCenter.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                val manager = recyclerView.layoutManager as? LinearLayoutManager ?: return
                if (manager.findLastVisibleItemPosition() >= adapter.itemCount - 3) {
                    loadMore()
                }
            }
        })
        binding.buttonNoticeRetry.setOnClickListener { reload() }

        reload()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.notice_center, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> {
                finish()
                true
            }
            R.id.action_notice_read_all -> {
                markAllRead()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun reload(fromSwipe: Boolean = false) {
        val requested = ++generation
        loadingMore = false
        if (fromSwipe) {
            binding.swipeNoticeCenter.isRefreshing = true
        } else {
            showLoading()
        }

        executor.execute {
            val result = NoticeApi.center(applicationContext, NoticeApi.PAGE_SIZE, 0)
            handler.post {
                if (isFinishing || requested != generation) return@post
                binding.swipeNoticeCenter.isRefreshing = false
                binding.progressNoticeCenter.visibility = View.GONE
                when (result) {
                    is NoticeApi.Result.Ok -> {
                        val page = result.value
                        hasMore = page.hasMore
                        legacyMode = page.legacy
                        binding.textNoticeLegacy.visibility =
                            if (page.legacy) View.VISIBLE else View.GONE
                        adapter.submit(page.notices)
                        if (page.notices.isEmpty()) {
                            showMessage(R.string.notice_center_empty)
                        } else {
                            hideMessage()
                        }
                    }
                    is NoticeApi.Result.Unauthorized -> {
                        showMessage(R.string.notice_center_sign_in_required)
                    }
                    is NoticeApi.Result.Failed -> {
                        if (fromSwipe && adapter.hasItems()) {
                            hideMessage()
                            Toast.makeText(
                                this,
                                R.string.notice_center_error,
                                Toast.LENGTH_SHORT
                            ).show()
                        } else {
                            showMessage(R.string.notice_center_error)
                        }
                    }
                }
            }
        }
    }

    private fun loadMore() {
        if (loadingMore || !hasMore) return
        val offset = adapter.itemCount
        if (offset <= 0) return
        loadingMore = true
        val requested = generation
        executor.execute {
            val result = NoticeApi.center(applicationContext, NoticeApi.PAGE_SIZE, offset)
            handler.post {
                if (isFinishing || requested != generation) return@post
                loadingMore = false
                when (result) {
                    is NoticeApi.Result.Ok -> {
                        hasMore = result.value.hasMore
                        adapter.append(result.value.notices)
                    }
                    is NoticeApi.Result.Failed -> Toast.makeText(
                        this,
                        R.string.notice_center_load_more_failed,
                        Toast.LENGTH_SHORT
                    ).show()
                    is NoticeApi.Result.Unauthorized -> Unit
                }
            }
        }
    }

    private fun onNoticeClicked(item: NoticeApi.Notice) {
        // Take it offline immediately; the server call is best-effort so a
        // flaky connection never keeps a stale row on screen.
        adapter.remove(item.id)
        if (!adapter.hasItems()) showMessage(R.string.notice_center_empty)

        // Banner rows have no dismiss endpoint; their synthetic ids are local.
        if (!legacyMode) {
            executor.execute {
                NoticeApi.dismiss(applicationContext, listOf(item.id))
            }
        }

        val link = item.link
        if (link.isNullOrBlank()) return
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)))
        } catch (e: ActivityNotFoundException) {
            AppLog.w(TAG, "No browser for notice link", e)
            Toast.makeText(this, R.string.notice_center_open_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun markAllRead() {
        executor.execute {
            val result = NoticeApi.readAll(applicationContext)
            handler.post {
                if (isFinishing) return@post
                when (result) {
                    is NoticeApi.Result.Ok -> {
                        adapter.markAllRead()
                        Toast.makeText(
                            this,
                            R.string.notice_center_all_read,
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    is NoticeApi.Result.Unauthorized -> Toast.makeText(
                        this,
                        R.string.notice_center_sign_in_required,
                        Toast.LENGTH_SHORT
                    ).show()
                    is NoticeApi.Result.Failed -> Toast.makeText(
                        this,
                        R.string.notice_center_error,
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    private fun showLoading() {
        binding.progressNoticeCenter.visibility = View.VISIBLE
        binding.groupNoticeMessage.visibility = View.GONE
    }

    private fun showMessage(messageRes: Int) {
        binding.progressNoticeCenter.visibility = View.GONE
        binding.groupNoticeMessage.visibility = View.VISIBLE
        binding.textNoticeMessage.setText(messageRes)
        binding.buttonNoticeRetry.visibility =
            if (messageRes == R.string.notice_center_sign_in_required) View.GONE else View.VISIBLE
    }

    private fun hideMessage() {
        binding.groupNoticeMessage.visibility = View.GONE
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        executor.shutdownNow()
    }

    private companion object {
        const val TAG = "NoticeCenter"
    }
}
