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
import java.util.concurrent.Executors

/**
 * Contact screen. Renders the cached list immediately (no spinner) and refreshes
 * it from the site JSON API in the background, so opening the tab is instant
 * after the first successful load.
 */
class ContactFragment : Fragment() {

    private var _binding: FragmentContactBinding? = null
    private val binding get() = _binding!!

    private val networkExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private val adapter = ContactAdapter { slug -> openDetail(slug) }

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

        networkExecutor.execute {
            val cached = ContactRepository.loadContactsCached(context)
            if (cached != null) {
                val items = cached.toItems()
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
                if (refreshed != null) applyItems(refreshed.toItems())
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
    }

    private fun List<ContactRepository.ContactSummary>.toItems(): List<ContactItem> =
        map { ContactItem(it.slug, it.name, it.title) }

    /** Navigates to the detail screen for the tapped contact. */
    private fun openDetail(slug: String) {
        val args = Bundle().apply { putString(ContactDetailFragment.ARG_SLUG, slug) }
        // Use the action id so the detail entry is pushed onto the back stack.
        findNavController().navigate(R.id.action_nav_contact_to_nav_contact_detail, args)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        // Only the view is gone here; the fragment itself may come back (for
        // example after returning from a detail screen). The executor must
        // survive that, otherwise a rebuilt view would submit to a terminated
        // pool and crash with RejectedExecutionException.
        mainHandler.removeCallbacksAndMessages(null)
        _binding = null
    }

    override fun onDestroy() {
        super.onDestroy()
        // The fragment is leaving for good, so the worker thread can stop.
        networkExecutor.shutdownNow()
    }
}