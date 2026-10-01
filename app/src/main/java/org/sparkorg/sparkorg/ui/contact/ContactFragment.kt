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
 * Contact screen. Loads the list from the site JSON API on a background thread
 * and renders it in a simple vertical list.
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

    /** Fetches the contact list and updates the UI when the result arrives. */
    private fun loadContacts() {
        val context = requireContext().applicationContext
        binding.progressContact.visibility = View.VISIBLE
        binding.textContactEmpty.visibility = View.GONE

        networkExecutor.execute {
            val items = ContactRepository.loadContacts(context)
                .map { ContactItem(it.slug, it.name, it.title) }
            mainHandler.post {
                // The view may already be gone if the user left the screen.
                if (_binding == null) return@post
                binding.progressContact.visibility = View.GONE
                binding.textContactEmpty.visibility =
                    if (items.isEmpty()) View.VISIBLE else View.GONE
                adapter.submit(items)
            }
        }
    }

    /** Navigates to the detail screen for the tapped contact. */
    private fun openDetail(slug: String) {
        val args = Bundle().apply { putString(ContactDetailFragment.ARG_SLUG, slug) }
        findNavController().navigate(R.id.nav_contact_detail, args)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        networkExecutor.shutdownNow()
        _binding = null
    }
}