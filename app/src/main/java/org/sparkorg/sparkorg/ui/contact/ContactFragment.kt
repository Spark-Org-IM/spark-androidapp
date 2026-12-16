package org.sparkorg.sparkorg.ui.contact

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
import org.sparkorg.sparkorg.data.ContactRepository
import org.sparkorg.sparkorg.databinding.FragmentContactBinding
import org.sparkorg.sparkorg.ui.detail.ContactDetailFragment
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Contact screen. Renders the cached list immediately (no spinner) and refreshes
 * it from the site JSON API in the background, so opening the tab is instant
 * after the first successful load.
 */
class ContactFragment : Fragment() {

    private var _binding: FragmentContactBinding? = null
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

    private val adapter = ContactAdapter { slug -> openDetail(slug) }

    /** Slugs already looked up in this view; retries wait for the next visit. */
    private val requestedAvatars = HashSet<String>()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentContactBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.listContact.layoutManager = LinearLayoutManager(requireContext())
        binding.listContact.adapter = adapter

        // Fresh pool for this view; the previous one was stopped in onDestroyView.
        networkExecutor = Executors.newSingleThreadExecutor()
        loadContacts()
    }

    /**
     * Shows the cached list right away, then refreshes it from the network.
     *
     * The spinner only appears when there is nothing to show: a warm cache
     * renders instantly and the refresh happens silently behind it.
     */
    private fun loadContacts() {
        val context = requireContext().applicationContext
        val executor = networkExecutor ?: return

        executor.execute {
            val cached = ContactRepository.loadContactsCached(context)
            if (cached != null) {
                val items = cached.toItems(context)
                mainHandler.post {
                    if (_binding == null) return@post
                    // Cache hit: render straight away, no spinner at all.
                    binding.progressContact.visibility = View.GONE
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
            val refreshed = ContactRepository.refreshContacts(context)
            mainHandler.post {
                if (_binding == null) return@post
                if (refreshed != null) applyItems(refreshed.toItems(context))
                binding.progressContact.visibility = View.GONE
            }
        }
    }

    /** Shows the spinner; only reached when no cached list exists. */
    private fun showLoading() {
        binding.progressContact.visibility = View.VISIBLE
        binding.textContactEmpty.visibility = View.GONE
    }

    /** Pushes [items] into the list and toggles the empty placeholder. */
    private fun applyItems(items: List<ContactItem>) {
        binding.textContactEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        adapter.submit(items)
        loadMissingAvatars(items)
    }

    /**
     * Fills in linked-account avatars that are not cached yet.
     *
     * Rows render immediately with the letter fallback; each lookup only
     * updates its own row when it succeeds. [requestedAvatars] keeps a failed
     * lookup from retrying on every pull-to-refresh, and is cleared with the
     * view so the next visit tries again.
     */
    private fun loadMissingAvatars(items: List<ContactItem>) {
        val context = requireContext().applicationContext
        val executor = networkExecutor ?: return
        val pending = items.filter { it.avatarUrl == null && requestedAvatars.add(it.slug) }
        if (pending.isEmpty()) return
        executor.execute {
            for (item in pending) {
                val avatar = ContactRepository.loadContactAvatar(context, item.slug) ?: continue
                mainHandler.post {
                    if (_binding == null) return@post
                    adapter.updateAvatar(item.slug, avatar)
                }
            }
        }
    }

    private fun List<ContactRepository.ContactSummary>.toItems(
        context: android.content.Context
    ): List<ContactItem> {
        return map {
            ContactItem(
                slug = it.slug,
                name = it.name,
                title = it.title,
                avatarUrl = ContactRepository.cachedAvatar(context, it.slug)
            )
        }
    }

    /** Navigates to the detail screen for the tapped contact. */
    private fun openDetail(slug: String) {
        val args = Bundle().apply { putString(ContactDetailFragment.ARG_SLUG, slug) }
        // Use the action id so the detail entry is pushed onto the back stack.
        findNavController().navigate(R.id.action_nav_contact_to_nav_contact_detail, args)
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
        requestedAvatars.clear()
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