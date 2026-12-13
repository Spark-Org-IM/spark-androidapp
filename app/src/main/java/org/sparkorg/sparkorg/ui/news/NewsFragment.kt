package org.sparkorg.sparkorg.ui.news

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import org.sparkorg.sparkorg.R
import org.sparkorg.sparkorg.data.NewsRepository
import org.sparkorg.sparkorg.databinding.FragmentNewsBinding
import org.sparkorg.sparkorg.ui.detail.NewsDetailFragment
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * News screen. Renders the cached list immediately (no spinner) and refreshes
 * it from the site JSON API in the background, so opening the tab is instant
 * after the first successful load.
 */
class NewsFragment : Fragment() {

    private var _binding: FragmentNewsBinding? = null
    private val binding get() = _binding!!

    /**
     * Worker thread for the cached read and the network refresh.
     *
     * Created per view lifetime and shut down in [onDestroyView]: a fragment
     * instance outlives its view (back stack, configuration change), so a
     * fragment-scoped executor would be reused after it was already shut down
     * and every new task would be rejected with RejectedExecutionException.
     */
    private var networkExecutor: ExecutorService? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private val adapter = NewsAdapter { slug -> openDetail(slug) }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentNewsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.listNews.layoutManager = LinearLayoutManager(requireContext())
        binding.listNews.adapter = adapter
        binding.swipeNews.setOnRefreshListener { loadNews(fromPull = true) }
        binding.buttonNewsRetry.setOnClickListener {
            showLoading()
            loadNews()
        }

        // Fresh pool for this view; the previous one was stopped in onDestroyView.
        networkExecutor = Executors.newSingleThreadExecutor()
        loadNews()
    }

    /**
     * Shows the cached list right away, then refreshes it from the network.
     *
     * The feed is the news list merged with the home-page picks: pinned entries
     * keep the pick order and everything else is ordered by date. The spinner
     * only appears when there is nothing to show; a failed refresh keeps the
     * cached feed on screen.
     */
    private fun loadNews(fromPull: Boolean = false) {
        val context = requireContext().applicationContext
        val executor = networkExecutor ?: return

        executor.execute {
            // A delayed refresh must still show yesterday's copy, so the
            // stale cache is a fallback, not an error.
            val cachedList = NewsRepository.loadNewsCached(context)
                ?: NewsRepository.loadNewsStale(context)
            val cachedHome = NewsRepository.loadHomeNewsCached(context)
                ?: NewsRepository.loadHomeNewsStale(context)
            if (cachedList != null) {
                val feed = NewsRepository.buildFeed(cachedList, cachedHome)
                mainHandler.post {
                    if (_binding == null) return@post
                    // Cache hit: render straight away, no spinner at all.
                    binding.progressNews.visibility = View.GONE
                    applyFeed(feed)
                }
            } else {
                mainHandler.post {
                    if (_binding == null) return@post
                    // Cold start: nothing to show yet, so the spinner is fair.
                    showLoading()
                }
            }

            // Always refresh: a missing cache fills itself in, a stale one is
            // replaced. A failed refresh keeps whatever is already on screen.
            val freshList = NewsRepository.refreshNews(context)
            val freshHome = NewsRepository.refreshHomeNews(context)
            val list = freshList ?: cachedList
            val home = freshHome ?: cachedHome
            val stale = freshList == null && cachedList != null
            mainHandler.post {
                if (_binding == null) return@post
                if (list != null) {
                    applyFeed(NewsRepository.buildFeed(list, home))
                } else if (cachedList == null) {
                    showLoadFailed()
                }
                binding.textNewsStale.visibility =
                    if (stale) View.VISIBLE else View.GONE
                binding.swipeNews.isRefreshing = false
                binding.progressNews.visibility = View.GONE
                if (freshList == null && fromPull && list != null) {
                    // The user asked for fresh content; say it did not arrive.
                    android.widget.Toast.makeText(
                        requireContext(),
                        R.string.news_refresh_failed,
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    /** Shows the spinner; only reached when no cached list exists. */
    private fun showLoading() {
        binding.progressNews.visibility = View.VISIBLE
        binding.groupNewsStatus.visibility = View.GONE
    }

    /** No cache and the refresh failed: offer a readable message and a retry. */
    private fun showLoadFailed() {
        binding.textNewsEmpty.setText(R.string.news_load_failed)
        binding.buttonNewsRetry.visibility = View.VISIBLE
        binding.groupNewsStatus.visibility = View.VISIBLE
        adapter.submit(emptyList(), emptyList(), emptyList())
    }

    /** Pushes the three feed sections into the list and toggles the placeholder. */
    private fun applyFeed(feed: NewsRepository.NewsFeed) {
        binding.textNewsEmpty.setText(R.string.news_empty)
        binding.buttonNewsRetry.visibility = View.GONE
        binding.groupNewsStatus.visibility =
            if (feed.isEmpty) View.VISIBLE else View.GONE
        adapter.submit(
            pinned = feed.pinned.toItems(pinned = true),
            latest = feed.latest.toItems(pinned = false),
            archived = feed.archived.toItems(pinned = false)
        )
    }

    private fun List<NewsRepository.NewsSummary>.toItems(pinned: Boolean): List<NewsItem> =
        map { NewsItem(it.slug, it.title, it.date, pinned) }

    /** Navigates to the detail screen for the tapped news item. */
    private fun openDetail(slug: String) {
        val args = Bundle().apply { putString(NewsDetailFragment.ARG_SLUG, slug) }
        // Use the action id so the detail entry is pushed onto the back stack.
        findNavController().navigate(R.id.action_nav_news_to_nav_news_detail, args)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        // Only the view is gone here; the fragment itself may come back (for
        // example after returning from a detail screen). The pool belongs to
        // the view, so it stops here and a fresh one is created on the next
        // onViewCreated. Leaving it alive would leak the thread; keeping the
        // reference and reusing a shut-down pool is what caused the crash.
        mainHandler.removeCallbacksAndMessages(null)
        networkExecutor?.shutdownNow()
        networkExecutor = null
        _binding = null
    }

    override fun onDestroy() {
        super.onDestroy()
        // View teardown already stopped the pool; this covers the case where
        // the fragment is destroyed without a prior onDestroyView.
        networkExecutor?.shutdownNow()
        networkExecutor = null
    }
}