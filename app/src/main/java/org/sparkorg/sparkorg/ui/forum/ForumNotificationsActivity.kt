package org.sparkorg.sparkorg.ui.forum

import android.content.Intent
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
import org.sparkorg.sparkorg.MainActivity
import org.sparkorg.sparkorg.R
import org.sparkorg.sparkorg.data.AppLanguageManager
import org.sparkorg.sparkorg.data.AppLog
import org.sparkorg.sparkorg.data.AppThemeManager
import org.sparkorg.sparkorg.data.ForumNotification
import org.sparkorg.sparkorg.data.ForumRepository
import org.sparkorg.sparkorg.databinding.ActivityForumNotificationsBinding
import org.sparkorg.sparkorg.util.applyEdgeToEdge
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * The signed-in forum user's notification list.
 *
 * Tapping a notification opens its discussion in [MainActivity]; Flarum only
 * exposes a bulk "mark all read" endpoint, so opening the list can be marked
 * read from the toolbar.
 */
class ForumNotificationsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityForumNotificationsBinding
    private val adapter = ForumNotificationAdapter { onNotificationClicked(it) }

    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())

    private var nextUrl: String? = null
    private var generation = 0
    private var loadingMore = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLanguageManager.applyStoredLanguage(this)
        AppThemeManager.applyStoredTheme(this)
        AppLog.init(applicationContext)

        binding = ActivityForumNotificationsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyEdgeToEdge(binding.root)

        setSupportActionBar(binding.toolbarForumNotifications)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        binding.toolbarForumNotifications.setNavigationOnClickListener { finish() }

        binding.listForumNotifications.layoutManager = LinearLayoutManager(this)
        binding.listForumNotifications.adapter = adapter
        binding.swipeForumNotifications.setOnRefreshListener { reload(fromSwipe = true) }
        binding.buttonForumNotificationsRetry.setOnClickListener { reload() }
        binding.listForumNotifications.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                val manager = recyclerView.layoutManager as? LinearLayoutManager ?: return
                if (manager.findLastVisibleItemPosition() >= adapter.itemCount - 3) {
                    loadMore()
                }
            }
        })

        reload()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.forum_notifications, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> {
                finish()
                true
            }
            R.id.action_forum_read_all -> {
                markAllRead()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun reload(fromSwipe: Boolean = false) {
        val requested = ++generation
        loadingMore = false
        nextUrl = null
        if (fromSwipe) {
            binding.swipeForumNotifications.isRefreshing = true
        } else {
            binding.progressForumNotifications.visibility = View.VISIBLE
            binding.textForumNotificationsMessage.visibility = View.GONE
        }

        executor.execute {
            val page = try {
                ForumRepository.notifications(applicationContext)
            } catch (e: Exception) {
                null
            }
            handler.post {
                if (isFinishing || requested != generation) return@post
                binding.swipeForumNotifications.isRefreshing = false
                binding.progressForumNotifications.visibility = View.GONE
                if (page == null) {
                    showMessage(R.string.forum_notifications_error)
                    return@post
                }
                nextUrl = page.nextUrl
                adapter.submit(page.items)
                if (page.items.isEmpty()) {
                    showMessage(R.string.forum_notifications_empty)
                } else {
                    binding.textForumNotificationsMessage.visibility = View.GONE
                    binding.buttonForumNotificationsRetry.visibility = View.GONE
                }
            }
        }
    }

    private fun loadMore() {
        if (loadingMore) return
        val url = nextUrl ?: return
        loadingMore = true
        val requested = generation
        executor.execute {
            val page = try {
                ForumRepository.notificationsPage(applicationContext, url)
            } catch (e: Exception) {
                null
            }
            handler.post {
                if (isFinishing || requested != generation) return@post
                loadingMore = false
                if (page == null) {
                    Toast.makeText(
                        this,
                        R.string.forum_notifications_error,
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    nextUrl = page.nextUrl
                    adapter.append(page.items)
                }
            }
        }
    }

    private fun onNotificationClicked(item: ForumNotification) {
        val id = item.discussionId
        if (id.isNullOrBlank()) {
            Toast.makeText(
                this,
                R.string.forum_notifications_no_target,
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        markAllRead(silent = true)
        startActivity(
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(MainActivity.EXTRA_FORUM_DISCUSSION_ID, id)
            }
        )
    }

    private fun markAllRead(silent: Boolean = false) {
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
                    adapter.markAllRead()
                    if (!silent) {
                        Toast.makeText(
                            this,
                            R.string.forum_notifications_marked_read,
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                } else if (!silent) {
                    Toast.makeText(
                        this,
                        R.string.forum_notifications_error,
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    private fun showMessage(messageRes: Int) {
        binding.textForumNotificationsMessage.setText(messageRes)
        binding.textForumNotificationsMessage.visibility = View.VISIBLE
        binding.buttonForumNotificationsRetry.visibility = View.VISIBLE
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        executor.shutdownNow()
    }
}
