package org.sparkorg.sparkorg.ui.search

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.content.Context
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import org.sparkorg.sparkorg.R
import org.sparkorg.sparkorg.data.AppLog
import org.sparkorg.sparkorg.data.SearchRepository
import org.sparkorg.sparkorg.databinding.FragmentSearchBinding
import org.sparkorg.sparkorg.ui.detail.ContactDetailFragment
import org.sparkorg.sparkorg.ui.detail.NewsDetailFragment
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Search screen. Builds a local full-text index once (news + contacts) and
 * then filters it as the user types, so cached content stays searchable
 * offline even though v2 also offers a server-side search endpoint.
 *
 * All index building and matching happens on a single background executor;
 * only the final list update is posted back to the main thread.
 */
class SearchFragment : Fragment() {

    private var _binding: FragmentSearchBinding? = null
    private val binding get() = _binding!!

    /**
     * Worker thread for index building and matching.
     *
     * Created per view lifetime and shut down in [onDestroyView]: a fragment
     * instance outlives its view (back stack, configuration change), so a
     * fragment-scoped executor would be reused after it was already shut down
     * and every new task would be rejected with RejectedExecutionException.
     */
    private var networkExecutor: ExecutorService? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private val adapter = SearchAdapter { result -> openDetail(result) }

    /** Aggregated corpus; empty until the index finishes building. */
    private var documents: List<SearchRepository.SearchDocument> = emptyList()

    /** Debounces keystrokes so every character does not trigger a scan. */
    private val searchRunnable = Runnable { runSearch() }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentSearchBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.listSearch.layoutManager = LinearLayoutManager(requireContext())
        binding.listSearch.adapter = adapter

        binding.editSearch.doAfterTextChanged { text ->
            mainHandler.removeCallbacks(searchRunnable)
            // Empty query clears the list instantly; typing waits for a pause.
            if (text.isNullOrBlank()) {
                adapter.submit(emptyList())
                showStatus(getString(R.string.search_empty_prompt))
            } else {
                mainHandler.postDelayed(searchRunnable, SEARCH_DEBOUNCE_MS)
            }
        }

        binding.editSearch.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                mainHandler.removeCallbacks(searchRunnable)
                runSearch()
                hideKeyboard()
                true
            } else {
                false
            }
        }

        // Fresh pool for this view; the previous one was stopped in onDestroyView.
        networkExecutor = Executors.newSingleThreadExecutor()
        buildIndex()
    }

    /**
     * Loads the index for the search screen.
     *
     * The cached lists are resolved first so already-known titles become
     * searchable right away; only then does the full network fetch run to widen
     * the bodies. The spinner is therefore limited to the brief cache read.
     */
    private fun buildIndex() {
        val context = requireContext().applicationContext
        binding.progressSearch.visibility = View.VISIBLE
        showStatus(null)

        networkExecutor?.execute {
            // Cheap, offline: gives the user something to search immediately.
            val cachedIndex = SearchRepository.buildCachedIndex(context)
            mainHandler.post {
                if (_binding == null) return@post
                documents = cachedIndex
                binding.progressSearch.visibility = View.GONE
                showStatus(getString(R.string.search_empty_prompt))
                if (binding.editSearch.text?.isNotBlank() == true) runSearch()
            }

            // Expensive, online: replaces the cached index once details arrive.
            val fullIndex = SearchRepository.buildIndex(context)
            mainHandler.post {
                if (_binding == null) return@post
                documents = fullIndex
                if (binding.editSearch.text?.isNotBlank() == true) runSearch()
                AppLog.d(TAG, "Search index ready: ${fullIndex.size} documents")
            }
        }
    }

    /** Filters the cached index against the current query. */
    private fun runSearch() {
        val query = binding.editSearch.text?.toString().orEmpty().trim()
        if (query.isEmpty()) {
            adapter.submit(emptyList())
            showStatus(getString(R.string.search_empty_prompt))
            return
        }

        val results = SearchRepository.search(documents, query)
        adapter.submit(results)
        showStatus(
            if (results.isEmpty()) {
                getString(R.string.search_no_result, query)
            } else {
                getString(R.string.search_result_count, results.size)
            }
        )
    }

    /** Routes a tapped result to the matching detail screen. */
    private fun openDetail(result: SearchRepository.SearchResult) {
        val slug = result.document.slug
        val args = Bundle().apply { putString(NewsDetailFragment.ARG_SLUG, slug) }
        // Action ids keep the detail entry stacked so back returns to search.
        val destination = when (result.document.kind) {
            SearchRepository.SearchDocument.Kind.NEWS ->
                R.id.action_nav_search_to_nav_news_detail
            SearchRepository.SearchDocument.Kind.CONTACT ->
                R.id.action_nav_search_to_nav_contact_detail
        }
        // ContactDetailFragment reuses the same argument key name.
        findNavController().navigate(destination, args)
    }

    /** Shows [message] in the status line; null hides it. */
    private fun showStatus(message: String?) {
        val view = _binding?.textSearchStatus ?: return
        view.text = message.orEmpty()
        view.visibility = if (message.isNullOrEmpty()) View.GONE else View.VISIBLE
    }

    private fun hideKeyboard() {
        val manager = requireContext()
            .getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        manager.hideSoftInputFromWindow(binding.editSearch.windowToken, 0)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        // Only the view is gone here; the fragment itself may come back (for
        // example after returning from a detail screen). The pool belongs to
        // the view, so it stops here and a fresh one is created on the next
        // onViewCreated. Leaving it alive would leak the thread; keeping the
        // reference and reusing a shut-down pool is what caused the crash.
        mainHandler.removeCallbacks(searchRunnable)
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

    private companion object {
        const val TAG = "SearchFragment"
        const val SEARCH_DEBOUNCE_MS = 250L
    }
}