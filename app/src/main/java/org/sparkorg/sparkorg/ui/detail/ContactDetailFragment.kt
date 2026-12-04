package org.sparkorg.sparkorg.ui.detail

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.widget.TextViewCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.sparkorg.sparkorg.R
import org.sparkorg.sparkorg.data.AppLog
import org.sparkorg.sparkorg.data.ContactRepository
import org.sparkorg.sparkorg.data.ImageLoader
import org.sparkorg.sparkorg.data.SiteApi
import org.sparkorg.sparkorg.databinding.FragmentContactDetailBinding

/**
 * Shows a single contact rendered natively from the JSON API payload.
 *
 * The payload is fetched from /api/v2/{lang}/contact/{slug}.json; no WebView is
 * involved. Phone numbers, e-mail addresses and links are laid out as tappable
 * rows that hand off to the matching system app.
 */
class ContactDetailFragment : Fragment() {

    private var _binding: FragmentContactDetailBinding? = null
    private val binding get() = _binding!!

    /** Slug of the contact to display, supplied by the navigation graph. */
    private val slug: String get() = requireArguments().getString(ARG_SLUG).orEmpty()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentContactDetailBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.buttonContactDetailRetry.setOnClickListener { loadDetail() }
        loadDetail()
    }

    /**
     * Renders the cached contact first (no spinner), then refreshes it from the API.
     *
     * The spinner only appears when no cached payload exists; a warm cache is
     * shown immediately and the network result replaces it silently.
     */
    private fun loadDetail() {
        viewLifecycleOwner.lifecycleScope.launch {
            val context = requireContext().applicationContext
            val cached = withContext(Dispatchers.IO) {
                ContactRepository.loadContactDetailCached(context, slug)
            }
            if (_binding == null) return@launch

            if (cached != null) {
                render(cached)
            } else {
                showLoading()
            }

            // Opening an item always refreshes it: the cache is replaced when
            // the request succeeds, and kept as-is when it fails.
            val fresh = withContext(Dispatchers.IO) {
                ContactRepository.loadContactDetail(context, slug)
            }
            if (_binding == null) return@launch
            if (fresh != null) {
                render(fresh)
            } else if (cached == null) {
                showError()
            }
        }
    }

    private fun render(detail: ContactRepository.ContactDetail) {
        binding.scrollContactDetail.visibility = View.VISIBLE
        binding.progressContactDetail.visibility = View.GONE
        binding.groupContactDetailError.visibility = View.GONE

        binding.textContactDetailName.text = detail.name.ifBlank {
            detail.user?.name.orEmpty()
        }
        binding.textContactDetailTitle.text = detail.title
        binding.textContactDetailTitle.visibility =
            if (detail.title.isBlank()) View.GONE else View.VISIBLE
        renderUser(detail.user)

        renderTel(detail.allTel)
        renderEmail(detail.allEmail)
        renderLinks(detail.allLinks)
        renderPgp(detail)
    }

    /**
     * Renders the linked site account ("账号为主"): circle avatar plus
     * `@handle`. Everything stays hidden when the site returns no `user`, so
     * unlinked contacts look exactly as before.
     */
    private fun renderUser(user: ContactRepository.ContactUser?) {
        val avatarView = binding.imageContactDetailAvatar
        val handleView = binding.textContactDetailHandle
        if (user == null) {
            ImageLoader.cancel(avatarView)
            avatarView.visibility = View.GONE
            handleView.visibility = View.GONE
            return
        }

        if (user.handle.isBlank()) {
            handleView.visibility = View.GONE
        } else {
            handleView.text = getString(R.string.contact_detail_handle, user.handle)
            handleView.visibility = View.VISIBLE
        }

        val avatar = user.avatarUrl
        if (avatar.isNullOrBlank()) {
            ImageLoader.cancel(avatarView)
            avatarView.visibility = View.GONE
            return
        }
        // The server stores avatar paths without a leading slash
        // ("assets/uploads/…"), so use the shared resolver rather than
        // concatenating here.
        val url = SiteApi.toAbsoluteUrl(requireContext(), avatar)
        avatarView.visibility = View.VISIBLE
        ImageLoader.load(avatarView, url, R.drawable.ic_account)
    }

    /** Adds one clickable row per phone number; tapping starts a dial intent. */
    private fun renderTel(numbers: List<String>) {
        val container: LinearLayout = binding.layoutContactDetailTel
        container.removeAllViews()
        if (numbers.isEmpty()) {
            container.visibility = View.GONE
            return
        }

        container.visibility = View.VISIBLE
        addSectionTitle(container, getString(R.string.contact_section_tel))
        numbers.forEach { number ->
            container.addView(createRow(number) { openUri(Uri.parse("tel:$number")) })
        }
    }

    /** Adds one clickable row per e-mail address; tapping starts a mail intent. */
    private fun renderEmail(addresses: List<String>) {
        val container: LinearLayout = binding.layoutContactDetailEmail
        container.removeAllViews()
        if (addresses.isEmpty()) {
            container.visibility = View.GONE
            return
        }

        container.visibility = View.VISIBLE
        addSectionTitle(container, getString(R.string.contact_section_email))
        addresses.forEach { address ->
            container.addView(createRow(address) { openUri(Uri.parse("mailto:$address")) })
        }
    }

    /** Adds one clickable row per link, labelled by its display name. */
    private fun renderLinks(links: List<ContactRepository.ContactLink>) {
        val container: LinearLayout = binding.layoutContactDetailLinks
        container.removeAllViews()
        if (links.isEmpty()) {
            container.visibility = View.GONE
            return
        }

        container.visibility = View.VISIBLE
        addSectionTitle(container, getString(R.string.contact_section_links))
        links.forEach { link ->
            val label = link.name.ifBlank { link.url }
            container.addView(createRow(label) { openUri(Uri.parse(link.url)) })
        }
    }

    /** Shows the PGP fingerprint, plus a button that copies the full public key. */
    private fun renderPgp(detail: ContactRepository.ContactDetail) {
        val hasFingerprint = detail.pgpFingerprint.isNotBlank()
        val hasKey = detail.pgpKey.isNotBlank()

        binding.textContactDetailPgpLabel.visibility =
            if (hasFingerprint) View.VISIBLE else View.GONE
        binding.textContactDetailPgp.visibility = if (hasFingerprint) View.VISIBLE else View.GONE
        binding.textContactDetailPgp.text = detail.pgpFingerprint

        binding.buttonContactDetailPgp.visibility = if (hasKey) View.VISIBLE else View.GONE
        binding.buttonContactDetailPgp.setOnClickListener {
            copyToClipboard(detail.pgpKey)
            Toast.makeText(requireContext(), R.string.contact_pgp_key_copied, Toast.LENGTH_SHORT)
                .show()
        }
    }

    /** A bold section header inserted at the top of a populated section. */
    private fun addSectionTitle(container: LinearLayout, title: String) {
        val header = TextView(requireContext()).apply {
            text = title
            setTextAppearanceCompat(com.google.android.material.R.style.TextAppearance_Material3_TitleSmall)
            setPadding(0, dp(12), 0, dp(4))
        }
        container.addView(header)
    }

    /** A single full-width, selectable and clickable value row. */
    private fun createRow(value: String, onClick: () -> Unit): TextView {
        return TextView(requireContext()).apply {
            text = value
            setTextAppearanceCompat(com.google.android.material.R.style.TextAppearance_Material3_BodyLarge)
            setPadding(0, dp(8), 0, dp(8))
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
    }

    /** Sends [uri] to the OS, reporting a missing handler instead of crashing. */
    private fun openUri(uri: Uri) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (e: ActivityNotFoundException) {
            AppLog.w(TAG, "No activity for $uri", e)
            Toast.makeText(requireContext(), R.string.contact_no_handler, Toast.LENGTH_SHORT).show()
        }
    }

    /** Copies [text] to the system clipboard as a plain label. */
    private fun copyToClipboard(text: String) {
        val manager = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        manager.setPrimaryClip(ClipData.newPlainText(getString(R.string.contact_pgp_fingerprint), text))
    }

    /** Converts a dp value into the matching pixel size. */
    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    /** Applies a Material text appearance on every supported API level. */
    private fun TextView.setTextAppearanceCompat(styleRes: Int) {
        TextViewCompat.setTextAppearance(this, styleRes)
    }

    private fun showLoading() {
        binding.progressContactDetail.visibility = View.VISIBLE
        binding.scrollContactDetail.visibility = View.GONE
        binding.groupContactDetailError.visibility = View.GONE
    }

    private fun showError() {
        binding.progressContactDetail.visibility = View.GONE
        binding.scrollContactDetail.visibility = View.GONE
        binding.groupContactDetailError.visibility = View.VISIBLE
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        const val TAG = "ContactDetailFragment"
        const val ARG_SLUG = "slug"
    }
}