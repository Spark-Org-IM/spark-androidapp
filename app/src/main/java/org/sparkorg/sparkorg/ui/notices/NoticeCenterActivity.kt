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
import com.google.android.material.tabs.TabLayout
import org.sparkorg.sparkorg.MainActivity
import org.sparkorg.sparkorg.R
import org.sparkorg.sparkorg.data.AppLanguageManager
import org.sparkorg.sparkorg.data.AppThemeManager
import org.sparkorg.sparkorg.data.ForumNotification
import org.sparkorg.sparkorg.data.ForumRepository
import org.sparkorg.sparkorg.data.NoticeApi
import org.sparkorg.sparkorg.databinding.ActivityNoticeCenterBinding
import org.sparkorg.sparkorg.ui.forum.ForumNotificationAdapter
import org.sparkorg.sparkorg.util.applyEdgeToEdge
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Notice centre: two feeds in one screen.
 *
 *  - "Site": paginated notice history, unread markers and "mark all read".
 *    Reading and archiving are deliberately separate: a tap opens the full
 *    notice in [NoticeDetailActivity] and marks it read, a left swipe (or long
 *    press) archives it with an undo snackbar, and nothing is deleted just by
 *    reading it.
 *  - "Forum": the signed-in Flarum user's notifications. They used to live in
 *    a separate activity, which meant two places to check for the same thing.
 *
 * The last first page of the site feed is cached, so the screen paints
 * instantly and stays readable when the network is down; a silent refresh then
 * replaces it.
 */
class NoticeCenterActivity : AppCompatActivity() {

    private lateinit var binding: ActivityNoticeCenterBinding
    private val adapter = NoticeAdapter(::openNotice, ::archiveNotice)
    private val forumAdapter = ForumNotificationAdapter(::openForumNotification)

    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())

    private var generation = 0
    private var hasMore = false
    private var loadingMore = false

    /** Forum notification pagination; separate from the site feed above. */
    private var forumNextUrl: String? = null
    private var forumGeneration = 0
    private var forumLoadingMore = false
    private var forumLoaded = false

    /** Forum session state at the last resume; a change invalidates the tab. */
    private var forumSignedIn = false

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
            NoticeDetailActivity.ACTION_RESTORE -> adapter.restore(id)
            NoticeDetailActivity.ACTION_SNOOZE -> {
                val until = data.getStringExtra(NoticeDetailActivity.RESULT_UNTIL)
                adapter.setSnoozed(id, until)
                if (until != null) {
                    Snackbar.make(
                        binding.root,
                        getString(
                            R.string.notice_snooze_done,
                            NoticeTime.format(until)
                        ),
                        Snackbar.LENGTH_LONG
                    ).setAction(R.string.notice_action_undo) {
                        undo(id, "restore")
                    }.show()
                }
            }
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

        // Two sources share this screen: the site feed and the forum feed.
        binding.tabNoticeCenter.addOnTabSelectedListener(
            object : TabLayout.OnTabSelectedListener {
                override fun onTabSelected(tab: TabLayout.Tab) = showTab(tab.position)
                override fun onTabUnselected(tab: TabLayout.Tab) = Unit
                override fun onTabReselected(tab: TabLayout.Tab) = Unit
            }
        )
        binding.listForumNotifications.layoutManager = LinearLayoutManager(this)
        binding.listForumNotifications.adapter = forumAdapter
        binding.swipeForumNotifications.setOnRefreshListener { reloadForum(fromSwipe = true) }
        binding.listForumNotifications.addOnScrollListener(
            object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    val manager = recyclerView.layoutManager as? LinearLayoutManager ?: return
                    if (manager.findLastVisibleItemPosition() >= forumAdapter.itemCount - 3) {
                        loadMoreForum()
                    }
                }
            }
        )
        binding.buttonForumNotificationsRetry.setOnClickListener { reloadForum() }
        showTab(0)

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
                if (binding.tabNoticeCenter.selectedTabPosition == TAB_FORUM) {
                    markForumAllRead()
                } else {
                    markAllRead()
                }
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
            putExtra(NoticeDetailActivity.EXTRA_SNOOZED_UNTIL, item.snoozedUntil)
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
        if (binding.tabNoticeCenter.selectedTabPosition == TAB_FORUM) {
            updateForumTitle()
            return
        }
        val unread = adapter.unreadCount()
        supportActionBar?.title = if (unread > 0) {
            getString(R.string.notice_center_title_unread, unread)
        } else {
            getString(R.string.notice_center_title)
        }
    }

    /**
     * Reloads the forum tab when the session changed while this screen was
     * in the background (signed in or out on the Account screen), so the tab
     * never shows a stale "sign in first" note or the previous account's rows.
     */
    override fun onResume() {
        super.onResume()
        val signedIn = ForumRepository.isSignedIn(applicationContext)
        if (signedIn == forumSignedIn) return
        forumSignedIn = signedIn
        forumLoaded = false
        forumNextUrl = null
        forumAdapter.submit(emptyList())
        if (binding.tabNoticeCenter.selectedTabPosition == TAB_FORUM) {
            reloadForum()
        }
    }

    /* ── forum notifications (second tab) ───────────────────────────────── */

    /** Shows the tab matching [position] and lazily loads the forum feed. */
    private fun showTab(position: Int) {
        val forum = position == TAB_FORUM
        binding.containerNoticeSite.visibility = if (forum) View.GONE else View.VISIBLE
        binding.containerNoticeForum.visibility = if (forum) View.VISIBLE else View.GONE
        if (forum) {
            if (!forumLoaded) reloadForum()
            updateForumTitle()
        } else {
            updateTitle()
            refreshChips()
        }
    }

    private fun reloadForum(fromSwipe: Boolean = false) {
        val context = applicationContext
        if (!ForumRepository.isSignedIn(context)) {
            forumLoaded = true
            binding.progressForumNotifications.visibility = View.GONE
            showForumMessage(R.string.forum_notifications_sign_in, retry = false)
            updateForumTitle()
            return
        }
        val requested = ++forumGeneration
        forumLoadingMore = false
        forumNextUrl = null
        if (fromSwipe) {
            binding.swipeForumNotifications.isRefreshing = true
        } else {
            binding.progressForumNotifications.visibility = View.VISIBLE
            binding.groupForumNotificationsMessage.visibility = View.GONE
        }
        executor.execute {
            val page = try {
                ForumRepository.notifications(context)
            } catch (e: Exception) {
                null
            }
            handler.post {
                if (isFinishing || requested != forumGeneration) return@post
                binding.swipeForumNotifications.isRefreshing = false
                binding.progressForumNotifications.visibility = View.GONE
                if (page == null) {
                    showForumMessage(R.string.forum_notifications_error, retry = true)
                    return@post
                }
                forumLoaded = true
                forumNextUrl = page.nextUrl
                forumAdapter.submit(page.items)
                if (page.items.isEmpty()) {
                    showForumMessage(R.string.forum_notifications_empty, retry = false)
                } else {
                    binding.groupForumNotificationsMessage.visibility = View.GONE
                }
                updateForumTitle()
            }
        }
    }

    private fun loadMoreForum() {
        if (forumLoadingMore) return
        val url = forumNextUrl ?: return
        forumLoadingMore = true
        val requested = forumGeneration
        executor.execute {
            val page = try {
                ForumRepository.notificationsPage(applicationContext, url)
            } catch (e: Exception) {
                null
            }
            handler.post {
                if (isFinishing || requested != forumGeneration) return@post
                forumLoadingMore = false
                if (page == null) {
                    toast(R.string.forum_notifications_error)
                } else {
                    forumNextUrl = page.nextUrl
                    forumAdapter.append(page.items)
                }
                updateForumTitle()
            }
        }
    }

    private fun updateForumTitle() {
        val unread = forumAdapter.unreadCount()
        supportActionBar?.title = if (unread > 0) {
            getString(R.string.forum_notifications_title_unread, unread)
        } else {
            getString(R.string.forum_notifications_title)
        }
    }

    /** Opens the discussion behind a forum notification. */
    private fun openForumNotification(item: ForumNotification) {
        val id = item.discussionId
        if (id.isNullOrBlank()) {
            toast(R.string.forum_notifications_no_target)
            return
        }
        markForumAllRead(silent = true)
        startActivity(
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(MainActivity.EXTRA_FORUM_DISCUSSION_ID, id)
            }
        )
    }

    private fun markForumAllRead(silent: Boolean = false) {
        executor.execute {
            val ok = try {
                ForumRepository.markNotificationsRead(applicationContext)
                true
            } catch (e: Exception) {
                false
            }
            handler.post {
                if (isFinishing) return@post
                if (ok) {
                    forumAdapter.markAllRead()
                    updateForumTitle()
                    if (!silent) toast(R.string.forum_notifications_marked_read)
                } else if (!silent) {
                    toast(R.string.forum_notifications_error)
                }
            }
        }
    }

    private fun showForumMessage(messageRes: Int, retry: Boolean) {
        binding.progressForumNotifications.visibility = View.GONE
        binding.groupForumNotificationsMessage.visibility = View.VISIBLE
        binding.textForumNotificationsMessage.setText(messageRes)
        binding.buttonForumNotificationsRetry.visibility =
            if (retry) View.VISIBLE else View.GONE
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

    private companion object {
        /** Second tab: the signed-in forum user's notifications. */
        const val TAB_FORUM = 1
    }
}
