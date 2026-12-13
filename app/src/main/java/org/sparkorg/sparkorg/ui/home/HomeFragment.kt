package org.sparkorg.sparkorg.ui.home

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.navigation.fragment.findNavController
import org.sparkorg.sparkorg.MainActivity
import org.sparkorg.sparkorg.R
import org.sparkorg.sparkorg.data.InstanceConfigRepository
import org.sparkorg.sparkorg.data.NewsRepository
import org.sparkorg.sparkorg.data.SiteApi
import org.sparkorg.sparkorg.databinding.FragmentHomeBinding
import org.sparkorg.sparkorg.databinding.ItemHomeCardBinding
import org.sparkorg.sparkorg.databinding.ItemHomeNewsBinding
import org.sparkorg.sparkorg.ui.detail.NewsDetailFragment
import java.net.URI
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Home screen: brand block, pinned news and quick entry cards.
 *
 * The news block mirrors the website's home page: it renders the slugs from
 * `/api/v2/home-news.json` in pick order. The picks are an explicit editorial
 * list, so an empty list hides the block instead of falling back to all news.
 * When the picks endpoint cannot be reached and has no cache, the newest three
 * active headlines are shown as a degraded fallback.
 *
 * Tapping a headline opens the news detail screen; tapping a card opens the
 * matching page of the website.
 */
class HomeFragment : Fragment() {

    private var _binding: FragmentHomeBinding? = null
    private val binding get() = _binding!!

    /** Fallback headline count when the picks endpoint is unavailable. */
    private val fallbackHeadlineCount = 3

    /** Worker thread for the cached read and the network refresh. */
    private var networkExecutor: ExecutorService? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentHomeBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        ViewModelProvider(this).get(HomeViewModel::class.java)
        bindCards()
        // Fresh pool for this view; the previous one is stopped in onDestroyView.
        networkExecutor = Executors.newSingleThreadExecutor()
        loadHeadlines()
    }

    /**
     * Renders the cached headlines first, then refreshes them from the API.
     * A failed refresh keeps whatever is already on screen, and an empty pick
     * list hides the news block instead of leaving a blank gap.
     */
    private fun loadHeadlines() {
        val context = requireContext().applicationContext
        val executor = networkExecutor ?: return

        executor.execute {
            // Stale copy still beats an empty home screen on a dead network.
            val cachedList = (NewsRepository.loadNewsCached(context)
                ?: NewsRepository.loadNewsStale(context)).orEmpty()
            val cachedHome = NewsRepository.loadHomeNewsCached(context)
                ?: NewsRepository.loadHomeNewsStale(context)
            if (cachedHome != null || cachedList.isNotEmpty()) {
                val cached = pickHeadlines(cachedList, cachedHome)
                mainHandler.post {
                    if (_binding != null) bindNews(cached)
                }
            }

            val freshList = NewsRepository.refreshNews(context) ?: cachedList
            val freshHome = NewsRepository.refreshHomeNews(context) ?: cachedHome
            val refreshed = pickHeadlines(freshList, freshHome)
            mainHandler.post {
                if (_binding == null) return@post
                bindNews(refreshed)
            }
        }
    }

    /**
     * Turns the home-news picks into headline rows.
     *
     * The picks payload only carries slug + title, so the full summary (and
     * its date) comes from the news list when available. Dangling slugs are
     * skipped, exactly like the website.
     *
     * A null [home] means the endpoint failed and no cache exists: fall back to
     * the newest active rows so the home screen is not empty. An empty
     * [NewsRepository.HomeNews.picks] is deliberate and produces no rows.
     */
    private fun pickHeadlines(
        list: List<NewsRepository.NewsSummary>,
        home: NewsRepository.HomeNews?
    ): List<NewsRepository.NewsSummary> {
        if (home == null) {
            // Endpoint unavailable: show the newest active entries instead of
            // an empty block. buildFeed applies the same date ordering as the
            // news tab.
            return NewsRepository.buildFeed(list, null).latest.take(fallbackHeadlineCount)
        }
        val bySlug = list.associateBy { it.slug }
        val titles = home.items.associate { it.slug to it.title }
        return home.picks
            .asSequence()
            .mapNotNull { slug ->
                bySlug[slug] ?: titles[slug]?.let { title ->
                    NewsRepository.NewsSummary(
                        slug = slug,
                        title = title,
                        date = "",
                        start = "",
                        active = true,
                        priority = 999,
                        url = ""
                    )
                }
            }
            .distinctBy { it.slug }
            .take(home.max)
            .toList()
    }

    /** Inflates the headline rows; tapping one opens its detail screen. */
    private fun bindNews(items: List<NewsRepository.NewsSummary>) {
        val container = binding.containerHomeNews
        container.removeAllViews()
        val visible = items.isNotEmpty()
        container.visibility = if (visible) View.VISIBLE else View.GONE
        binding.textHomeNewsTitle.visibility = if (visible) View.VISIBLE else View.GONE
        items.forEach { item ->
            val row = ItemHomeNewsBinding.inflate(layoutInflater, container, false)
            row.textHomeNewsDate.text = item.date
            row.textHomeNewsDate.visibility = if (item.date.isBlank()) View.GONE else View.VISIBLE
            row.textHomeNewsTitle.text = item.title
            row.root.setOnClickListener { openDetail(item.slug) }
            container.addView(row.root)
        }
    }

    /** Inflates the quick entry cards below the news block. */
    private fun bindCards() {
        val container = binding.containerHomeCards
        container.removeAllViews()
        val context = requireContext().applicationContext
        val base = InstanceConfigRepository.effectiveMain(context).trimEnd('/')
        val language = SiteApi.apiLanguage(context)
        HomeContent.cards.forEach { item ->
            val card = ItemHomeCardBinding.inflate(layoutInflater, container, false)
            card.textHomeCardTitle.setText(item.titleRes)
            card.textHomeCardDesc.setText(item.descRes)
            card.root.setOnClickListener { openUrl(item.resolve(base, language)) }
            container.addView(card.root)
        }
    }

    /** Opens the news detail screen for [slug]. */
    private fun openDetail(slug: String) {
        val args = Bundle().apply { putString(NewsDetailFragment.ARG_SLUG, slug) }
        findNavController().navigate(R.id.action_nav_home_to_nav_news_detail, args)
    }

    /** Hands the page over to the system browser, like the toolbar menu does. */
    private fun openUrl(url: String) {
        (activity as? MainActivity)?.openUrl(url)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        // The pool belongs to the view; a fragment instance outlives its view,
        // so reusing a shut-down pool would reject every later task.
        mainHandler.removeCallbacksAndMessages(null)
        networkExecutor?.shutdownNow()
        networkExecutor = null
        _binding = null
    }
}

/** Static description of the home screen content. */
private object HomeContent {

    /**
     * A quick entry card.
     *
     * [path] is relative to the effective instance address and may contain
     * `{lang}`. [gitService] marks the card that points at the instance's Git
     * subdomain, so no host name is hard-coded here.
     */
    data class CardItem(
        val titleRes: Int,
        val descRes: Int,
        val path: String? = null,
        val gitService: Boolean = false
    ) {
        fun resolve(base: String, language: String): String {
            if (gitService) return gitServiceUrl(base)
            return base + path.orEmpty().replace("{lang}", language)
        }
    }

    val cards: List<CardItem> = listOf(
        CardItem(
            R.string.home_card_about_title,
            R.string.home_card_about_desc,
            path = "/{lang}/page/about.html"
        ),
        CardItem(
            R.string.home_card_repos_title,
            R.string.home_card_repos_desc,
            gitService = true
        ),
        CardItem(
            R.string.home_card_platform_title,
            R.string.home_card_platform_desc,
            path = "/{lang}/page/platform.html"
        ),
        CardItem(
            R.string.home_card_contact_title,
            R.string.home_card_contact_desc,
            path = "/{lang}/page/contact.html"
        )
    )

    /** `https://example.org` → `https://git.example.org`. */
    private fun gitServiceUrl(base: String): String {
        return try {
            val uri = URI(base)
            val host = uri.host ?: return base
            val scheme = uri.scheme ?: "https"
            "$scheme://git.$host"
        } catch (e: Exception) {
            base
        }
    }
}
