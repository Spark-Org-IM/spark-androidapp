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

        // Fresh pool for this view; the previous one was stopped in onDestroyView.
        networkExecutor = Executors.newSingleThreadExecutor()
        loadNews()
    }

    /**
     * Shows the cached list right away, then refreshes it from the network.
     *
     * The spinner only appears when there is nothing to show: a warm cache
     * renders instantly and the refresh happens silently behind it.
     */
    private fun loadNews() {
        val context = requireContext().applicationContext
        val executor = networkExecutor ?: return

        executor.execute {
            val cached = NewsRepository.loadNewsCached(context)
            if (cached != null) {
                val items = cached.toItems()
                mainHandler.post {
                    if (_binding == null) return@post
                    // Cache hit: render straight away, no spinner at all.
                    binding.progressNews.visibility = View.GONE
                    applyItems(items)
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
            val refreshed = NewsRepository.refreshNews(context)
            mainHandler.post {
                if (_binding == null) return@post
                if (refreshed != null) applyItems(refreshed.toItems())
                binding.progressNews.visibility = View.GONE
            }
        }
    }

    /** Shows the spinner; only reached when no cached list exists. */
    private fun showLoading() {
        binding.progressNews.visibility = View.VISIBLE
        binding.textNewsEmpty.visibility = View.GONE
    }

    /** Pushes [items] into the list and toggles the empty placeholder. */
    private fun applyItems(items: List<NewsItem>) {
        binding.textNewsEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        adapter.submit(items)
    }

    private fun List<NewsRepository.NewsSummary>.toItems(): List<NewsItem> =
        map { NewsItem(it.slug, it.title, it.date, it.active) }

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