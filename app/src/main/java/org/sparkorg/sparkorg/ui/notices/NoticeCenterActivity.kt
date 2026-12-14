package org.sparkorg.sparkorg.ui.notices

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.snackbar.Snackbar
import org.sparkorg.sparkorg.R
import org.sparkorg.sparkorg.data.AppLanguageManager
import org.sparkorg.sparkorg.data.AppThemeManager
import org.sparkorg.sparkorg.data.NoticeApi
import org.sparkorg.sparkorg.databinding.ActivityNoticeCenterBinding
import org.sparkorg.sparkorg.util.applyEdgeToEdge
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Notice centre: paginated history, unread markers and "mark all read".
 *
 * Reading and archiving are deliberately separate:
 *  - a tap opens the full notice in [NoticeDetailActivity] and marks it read;
 *  - a left swipe (or long press) archives it, with an undo snackbar;
 *  - nothing is ever deleted just by reading it.
 *
 * The last first page is cached, so the screen paints instantly and stays
 * readable when the network is down; a silent refresh then replaces it.
 */
class NoticeCenterActivity : AppCompatActivity() {

    private lateinit var binding: ActivityNoticeCenterBinding
    private val adapter = NoticeAdapter(::openNotice, ::archiveNotice)

    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())

    private var generation = 0
    private var hasMore = false
    private var loadingMore = false

    /** Server-side offset of the next page; never derived from row count. */
    private var nextOffset = 0

    /** True when the server only returned the old banner notices. */
    private var legacyMode = false

    /** Shown row count of the last render, used to avoid redundant snackbars. */
    private var renderedFromCache = false

    private val detailLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data ?: return@registerForActivityResult
        val id = data.getLongExtra(NoticeDetailActivity.RESULT_ID, 0L)
        if (id <= 0L) return@registerForActivityResult
        when (data.getStringExtra(NoticeDetailActivity.RESULT_ACTION)) {
            NoticeDetailActivity.ACTION_READ -> adapter.markRead(id)
            NoticeDetailActivity.ACTION_DONE -> adapter.setDone(id, true)
            NoticeDetailActivity.ACTION_RESTORE -> adapter.setDone(id, false)
            NoticeDetailActivity.ACTION_DELETE -> {
                adapter.remove(id)
                if (!adapter.hasVisibleItems()) showMessage(R.string.notice_center_empty)
                offerUndoRestore(id)
            }
        }
        updateTitle()
        refreshChips()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLanguageManager.applyStoredLanguage(this)
        AppThemeManager.applyStoredTheme(this)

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
        binding.chipNoticeAll.setOnClickListener {
            applyFilter(NoticeAdapter.Filter.ALL)
        }
        binding.chipNoticeUnread.setOnClickListener {
            applyFilter(NoticeAdapter.Filter.UNREAD)
        }
        binding.chipNoticeDone.setOnClickListener {
            applyFilter(NoticeAdapter.Filter.DONE)
        }
        attachSwipeToArchive()

        // Cached rows first: the screen is usable before the network answers.
        NoticeApi.cached(applicationContext)?.let {
            render(it, fromCache = true)
        }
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

    /* ── loading ────────────────────────────────────────────────────────── */

    private fun reload(fromSwipe: Boolean = false) {
        val requested = ++generation
        loadingMore = false
        if (fromSwipe) {
            binding.swipeNoticeCenter.isRefreshing = true
        } else if (!renderedFromCache) {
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
                        binding.textNoticeStale.visibility = View.GONE
                        render(result.value, fromCache = false)
                    }
                    is NoticeApi.Result.Unauthorized -> showMessage(
                        R.string.notice_center_sign_in_required
                    )
                    is NoticeApi.Result.Failed -> if (adapter.hasVisibleItems()) {
                        // Keep what is on screen; say it may be outdated.
                        binding.textNoticeStale.visibility = View.VISIBLE
                        hideMessage()
                        if (fromSwipe) toast(R.string.notice_center_error)
                    } else {
                        showMessage(R.string.notice_center_error)
                    }
                }
            }
        }
    }

    private fun render(page: NoticeApi.Page, fromCache: Boolean) {
        binding.progressNoticeCenter.visibility = View.GONE
        renderedFromCache = fromCache
        hasMore = page.hasMore && !page.legacy
        nextOffset = page.notices.size
        legacyMode = page.legacy
        binding.textNoticeLegacy.visibility =
            if (page.legacy) View.VISIBLE else View.GONE
        binding.textNoticeStale.visibility = View.GONE
        adapter.submit(page.notices)
        updateTitle()
        refreshChips()
        if (adapter.hasVisibleItems()) hideMessage()
        else showMessage(R.string.notice_center_empty)
    }

    private fun loadMore() {
        if (loadingMore || !hasMore || legacyMode) return
        loadingMore = true
        val requested = generation
        val offset = nextOffset
        executor.execute {
            val result = NoticeApi.center(applicationContext, NoticeApi.PAGE_SIZE, offset)
            handler.post {
                if (isFinishing || requested != generation) return@post
                loadingMore = false
                when (result) {
                    is NoticeApi.Result.Ok -> {
                        hasMore = result.value.hasMore
                        nextOffset = offset + result.value.notices.size
                        adapter.append(result.value.notices)
                        updateTitle()
                        refreshChips()
                    }
                    is NoticeApi.Result.Failed -> toast(
                        R.string.notice_center_load_more_failed
                    )
                    is NoticeApi.Result.Unauthorized -> Unit
                }
            }
        }
    }

    /* ── row actions ────────────────────────────────────────────────────── */

    /** Switches the chip filter and keeps the empty state in sync. */
    private fun applyFilter(filter: NoticeAdapter.Filter) {
        adapter.filter = filter
        if (adapter.hasVisibleItems()) hideMessage()
        else showMessage(R.string.notice_center_empty)
        refreshChips()
    }

    /** Updates the chip labels with live counts. */
    private fun refreshChips() {
        binding.chipNoticeAll.text = getString(
            R.string.notice_filter_all,
            adapter.countFor(NoticeAdapter.Filter.ALL)
        )
        binding.chipNoticeUnread.text = getString(
            R.string.notice_filter_unread,
            adapter.countFor(NoticeAdapter.Filter.UNREAD)
        )
        binding.chipNoticeDone.text = getString(
            R.string.notice_filter_done,
            adapter.countFor(NoticeAdapter.Filter.DONE)
        )
    }

    private fun openNotice(item: NoticeApi.Notice) {
        adapter.markRead(item.id)
        updateTitle()
        refreshChips()
        val intent = Intent(this, NoticeDetailActivity::class.java).apply {
            putExtra(NoticeDetailActivity.EXTRA_ID, item.id)
            putExtra(NoticeDetailActivity.EXTRA_TITLE, item.title)
            putExtra(NoticeDetailActivity.EXTRA_BODY, item.body)
            putExtra(NoticeDetailActivity.EXTRA_LEVEL, item.level)
            putExtra(NoticeDetailActivity.EXTRA_LINK, item.link)
            putExtra(NoticeDetailActivity.EXTRA_CREATED_AT, item.createdAt)
            putExtra(NoticeDetailActivity.EXTRA_READ, item.read)
            putExtra(NoticeDetailActivity.EXTRA_DONE, item.done)
        }
        detailLauncher.launch(intent)
    }

    private fun attachSwipeToArchive() {
        val callback = object : ItemTouchHelper.SimpleCallback(
            0,
            ItemTouchHelper.LEFT
        ) {
            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean = false

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                val item = adapter.itemAt(viewHolder.bindingAdapterPosition)
                // The adapter updates itself on the next loop turn; mutating
                // the list inside onSwiped would be a layout-time notify.
                handler.post {
                    if (item == null || legacyMode || item.done) adapter.notifyDataSetChanged()
                    else archiveNotice(item)
                }
            }
        }
        ItemTouchHelper(callback).attachToRecyclerView(binding.listNoticeCenter)
    }

    private fun archiveNotice(item: NoticeApi.Notice) {
        if (legacyMode || item.done) return
        adapter.setDone(item.id, true)
        updateTitle()
        refreshChips()
        if (!adapter.hasVisibleItems()) showMessage(R.string.notice_center_empty)
        executor.execute {
            val result = NoticeApi.setState(applicationContext, item.id, "done")
            handler.post {
                if (result !is NoticeApi.Result.Ok) {
                    adapter.setDone(item.id, false)
                    updateTitle()
                    refreshChips()
                    if (adapter.hasVisibleItems()) hideMessage()
                    toast(R.string.notice_action_failed)
                    return@post
                }
                Snackbar.make(
                    binding.root,
                    R.string.notice_center_archived,
                    Snackbar.LENGTH_LONG
                ).setAction(R.string.notice_action_undo) {
                    undo(item.id, "restore")
                }.show()
            }
        }
    }

    private fun offerUndoRestore(id: Long) {
        Snackbar.make(
            binding.root,
            R.string.notice_detail_deleted,
            Snackbar.LENGTH_LONG
        ).setAction(R.string.notice_action_undo) {
            undo(id, "restore")
        }.show()
    }

    private fun undo(id: Long, action: String) {
        executor.execute {
            val result = NoticeApi.setState(applicationContext, id, action)
            handler.post {
                if (result is NoticeApi.Result.Ok) {
                    reload()
                } else {
                    toast(R.string.notice_action_failed)
                }
            }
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
                        updateTitle()
                        refreshChips()
                        toast(R.string.notice_center_all_read)
                    }
                    is NoticeApi.Result.Unauthorized -> toast(
                        R.string.notice_center_sign_in_required
                    )
                    is NoticeApi.Result.Failed -> toast(R.string.notice_center_error)
                }
            }
        }
    }

    private fun updateTitle() {
        val unread = adapter.unreadCount()
        supportActionBar?.title = if (unread > 0) {
            getString(R.string.notice_center_title_unread, unread)
        } else {
            getString(R.string.notice_center_title)
        }
    }

    /* ── states ─────────────────────────────────────────────────────────── */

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

    private fun toast(resId: Int) {
        Toast.makeText(this, resId, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        executor.shutdownNow()
    }
}
