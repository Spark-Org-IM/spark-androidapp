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
import java.util.concurrent.Executors

/**
 * News screen. Loads the list from the site JSON API on a background thread
 * and renders it in a simple vertical list.
 */
class NewsFragment : Fragment() {

    private var _binding: FragmentNewsBinding? = null
    private val binding get() = _binding!!

    private val networkExecutor = Executors.newSingleThreadExecutor()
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

        loadNews()
    }

    /** Fetches the news list and updates the UI when the result arrives. */
    private fun loadNews() {
        val context = requireContext().applicationContext
        binding.progressNews.visibility = View.VISIBLE
        binding.textNewsEmpty.visibility = View.GONE

        networkExecutor.execute {
            val items = NewsRepository.loadNews(context)
                .map { NewsItem(it.slug, it.title, it.date) }
            mainHandler.post {
                // The view may already be gone if the user left the screen.
                if (_binding == null) return@post
                binding.progressNews.visibility = View.GONE
                binding.textNewsEmpty.visibility =
                    if (items.isEmpty()) View.VISIBLE else View.GONE
                adapter.submit(items)
            }
        }
    }

    /** Navigates to the detail screen for the tapped news item. */
    private fun openDetail(slug: String) {
        val args = Bundle().apply { putString(NewsDetailFragment.ARG_SLUG, slug) }
        findNavController().navigate(R.id.nav_news_detail, args)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        networkExecutor.shutdownNow()
        _binding = null
    }
}