package org.sparkorg.sparkorg.ui.forum

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import org.sparkorg.sparkorg.AccountActivity
import org.sparkorg.sparkorg.R
import org.sparkorg.sparkorg.data.ForumDiscussion
import org.sparkorg.sparkorg.data.ForumRepository
import org.sparkorg.sparkorg.data.ForumTag
import org.sparkorg.sparkorg.databinding.FragmentForumBinding
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Forum discussion list.
 *
 * Public browsing is always available. Signing in only unlocks posting: the
 * forum token is separate from the main-site account and is stored encrypted
 * by [org.sparkorg.sparkorg.data.ForumSessionStore].
 */
class ForumFragment : Fragment() {

    private var _binding: FragmentForumBinding? = null
    private val binding get() = _binding!!

    private var networkExecutor: ExecutorService? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private val adapter = ForumAdapter { discussion -> openDiscussion(discussion.id) }

    private var generation = 0
    private var nextUrl: String? = null
    private var loading = false
    private var loadingMore = false

    private var currentQuery = ""
    private var selectedTagSlug: String? = null

    private val tagByChipId = HashMap<Int, ForumTag?>()
    private var suppressTagCallback = false

    private var signedIn = false
    private var accountStateInitialized = false

    /** True while the user is on the Account screen signing in to the forum. */
    private var awaitingLogin = false

    private enum class PendingAction { NONE, NEW_DISCUSSION }

    private var pendingAction = PendingAction.NONE

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentForumBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        networkExecutor = Executors.newSingleThreadExecutor()

        // The fragment instance survives a trip to the discussion detail, so
        // keep the query visible in the recreated search field.
        if (savedInstanceState != null) {
            currentQuery = savedInstanceState.getString(STATE_QUERY).orEmpty()
            selectedTagSlug = savedInstanceState.getString(STATE_TAG)
        }
        binding.editForumSearch.setText(currentQuery)

        binding.listForum.layoutManager = LinearLayoutManager(requireContext())
        binding.listForum.adapter = adapter
        binding.swipeForum.setOnRefreshListener { reload(fromSwipe = true) }
        binding.listForum.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                val manager = recyclerView.layoutManager as? LinearLayoutManager ?: return
                if (manager.findLastVisibleItemPosition() >= adapter.itemCount - 3) {
                    loadMore()
                }
            }
        })

        binding.buttonForumSearch.setOnClickListener { search() }
        binding.editForumSearch.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                search()
                true
            } else {
                false
            }
        }

        binding.groupForumTags.setOnCheckedStateChangeListener { _, checkedIds ->
            if (suppressTagCallback) return@setOnCheckedStateChangeListener
            val slug = checkedIds.firstOrNull()?.let { tagByChipId[it]?.slug }
            if (slug == selectedTagSlug) return@setOnCheckedStateChangeListener
            selectedTagSlug = slug
            reload()
        }

        binding.buttonForumAccount.setOnClickListener { onAccountClicked() }
        binding.fabForumNew.setOnClickListener { onNewDiscussionClicked() }
        binding.buttonForumRetry.setOnClickListener { reload() }

        childFragmentManager.setFragmentResultListener(
            ForumComposeDialogFragment.REQUEST_KEY,
            viewLifecycleOwner
        ) { _, result ->
            if (!result.getBoolean(ForumComposeDialogFragment.RESULT_SUCCESS)) {
                return@setFragmentResultListener
            }
            val newId = result.getString(ForumComposeDialogFragment.RESULT_DISCUSSION_ID).orEmpty()
            if (newId.isNotBlank()) {
                Toast.makeText(
                    requireContext(),
                    R.string.forum_discussion_created,
                    Toast.LENGTH_SHORT
                ).show()
                openDiscussion(newId)
            } else {
                reload()
            }
        }

        renderAccount()
        accountStateInitialized = true
        loadTags()
        reload()
    }

    override fun onResume() {
        super.onResume()
        if (_binding == null) return
        val before = signedIn
        renderAccount()
        if (accountStateInitialized && before != signedIn) {
            reload()
        }
        if (awaitingLogin) {
            awaitingLogin = false
            if (signedIn && pendingAction == PendingAction.NEW_DISCUSSION) {
                showComposeDiscussion()
            }
            pendingAction = PendingAction.NONE
        }
        accountStateInitialized = true
    }

    private fun renderAccount() {
        if (_binding == null) return
        val context = requireContext().applicationContext
        signedIn = ForumRepository.isSignedIn(context)
        if (signedIn) {
            val name = ForumRepository.displayName(context).ifBlank {
                getString(R.string.forum_account_unnamed)
            }
            binding.textForumAccount.text =
                getString(R.string.forum_account_signed_in, name)
            binding.buttonForumAccount.setText(R.string.forum_logout)
        } else {
            binding.textForumAccount.setText(R.string.forum_account_signed_out)
            binding.buttonForumAccount.setText(R.string.forum_login)
        }
    }

    private fun onAccountClicked() {
        if (signedIn) {
            confirmLogout()
        } else {
            pendingAction = PendingAction.NONE
            showLogin()
        }
    }

    private fun confirmLogout() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.forum_logout_title)
            .setMessage(R.string.forum_logout_message)
            .setPositiveButton(R.string.forum_logout_confirm) { _, _ ->
                ForumRepository.logout(requireContext().applicationContext)
                renderAccount()
                reload()
            }
            .setNegativeButton(R.string.forum_cancel, null)
            .show()
    }

    private fun onNewDiscussionClicked() {
        if (signedIn) {
            showComposeDiscussion()
        } else {
            pendingAction = PendingAction.NEW_DISCUSSION
            showLogin()
        }
    }

    private fun showLogin() {
        // Forum sign-in lives with the other accounts so all sessions are
        // managed in one screen. The token still goes to the forum-only store.
        awaitingLogin = true
        startActivity(
            Intent(requireContext(), AccountActivity::class.java).apply {
                putExtra(AccountActivity.EXTRA_ACCOUNT_ID, FORUM_ACCOUNT_ID)
            }
        )
    }

    private fun showComposeDiscussion() {
        if (childFragmentManager.findFragmentByTag(ForumComposeDialogFragment.TAG) == null) {
            ForumComposeDialogFragment.newDiscussion().show(
                childFragmentManager,
                ForumComposeDialogFragment.TAG
            )
        }
    }

    private fun loadTags() {
        val context = requireContext().applicationContext
        networkExecutor?.execute {
            val tags = try {
                ForumRepository.tags(context)
            } catch (e: Exception) {
                null
            }
            mainHandler.post {
                if (_binding == null) return@post
                buildTagChips(tags ?: emptyList())
            }
        }
    }

    private fun buildTagChips(tags: List<ForumTag>) {
        if (_binding == null) return
        val context = requireContext()
        if (selectedTagSlug != null && tags.none { it.slug == selectedTagSlug }) {
            selectedTagSlug = null
        }

        suppressTagCallback = true
        binding.groupForumTags.removeAllViews()
        tagByChipId.clear()

        val allChip = Chip(context).apply {
            id = View.generateViewId()
            text = getString(R.string.forum_tag_all)
            isCheckable = true
            isChecked = selectedTagSlug == null
        }
        tagByChipId[allChip.id] = null
        binding.groupForumTags.addView(allChip)

        tags.forEach { tag ->
            val chip = Chip(context).apply {
                id = View.generateViewId()
                text = tag.name.ifBlank { tag.slug }
                isCheckable = true
                isChecked = tag.slug == selectedTagSlug
            }
            tagByChipId[chip.id] = tag
            binding.groupForumTags.addView(chip)
        }
        suppressTagCallback = false
        binding.scrollForumTags.visibility = View.VISIBLE
    }

    private fun search() {
        hideKeyboard()
        reload()
    }

    private fun hideKeyboard() {
        if (_binding == null) return
        val manager = requireContext()
            .getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        manager?.hideSoftInputFromWindow(binding.editForumSearch.windowToken, 0)
        binding.editForumSearch.clearFocus()
    }

    private fun reload(fromSwipe: Boolean = false) {
        if (_binding == null) return
        val executor = networkExecutor ?: return
        val context = requireContext().applicationContext

        generation++
        val requestedGeneration = generation
        currentQuery = binding.editForumSearch.text?.toString().orEmpty().trim()
        nextUrl = null
        loading = true
        loadingMore = false

        if (fromSwipe) {
            // Keep the current list visible while refreshing; the spinner is
            // the only loading feedback.
            binding.swipeForum.isRefreshing = true
        } else {
            adapter.submit(emptyList())
            showLoading()
        }

        executor.execute {
            val page = try {
                ForumRepository.discussions(context, currentQuery, selectedTagSlug)
            } catch (e: Exception) {
                null
            }
            mainHandler.post {
                if (_binding == null || requestedGeneration != generation) return@post
                loading = false
                binding.swipeForum.isRefreshing = false
                binding.progressForum.visibility = View.GONE
                if (page == null) {
                    if (fromSwipe && adapter.itemCount > 0) {
                        // A failed refresh must not clear the visible list.
                        binding.groupForumMessage.visibility = View.GONE
                        Toast.makeText(
                            requireContext(),
                            R.string.forum_load_failed,
                            Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        showMessage(getString(R.string.forum_load_failed), retry = true)
                    }
                    return@post
                }

                nextUrl = page.nextUrl
                adapter.submit(page.items)
                if (page.items.isEmpty()) {
                    val message = if (currentQuery.isBlank()) {
                        getString(R.string.forum_empty)
                    } else {
                        getString(R.string.forum_no_result, currentQuery)
                    }
                    showMessage(message, retry = false)
                } else {
                    hideMessage()
                }
            }
        }
    }

    private fun loadMore() {
        if (_binding == null || loading || loadingMore) return
        val url = nextUrl ?: return
        val executor = networkExecutor ?: return
        val context = requireContext().applicationContext
        val requestedGeneration = generation

        loadingMore = true
        executor.execute {
            val page = try {
                ForumRepository.discussionsPage(context, url)
            } catch (e: Exception) {
                null
            }
            mainHandler.post {
                if (_binding == null || requestedGeneration != generation) return@post
                loadingMore = false
                if (page == null) {
                    Toast.makeText(
                        requireContext(),
                        R.string.forum_more_failed,
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    nextUrl = page.nextUrl
                    adapter.append(page.items)
                }
            }
        }
    }

    private fun showLoading() {
        if (_binding == null) return
        binding.progressForum.visibility = View.VISIBLE
        binding.groupForumMessage.visibility = View.GONE
    }

    private fun showMessage(message: String, retry: Boolean) {
        if (_binding == null) return
        binding.progressForum.visibility = View.GONE
        binding.groupForumMessage.visibility = View.VISIBLE
        binding.textForumMessage.text = message
        binding.buttonForumRetry.visibility = if (retry) View.VISIBLE else View.GONE
    }

    private fun hideMessage() {
        if (_binding == null) return
        binding.groupForumMessage.visibility = View.GONE
    }

    private fun openDiscussion(id: String) {
        val args = Bundle().apply {
            putString(ForumDiscussionFragment.ARG_DISCUSSION_ID, id)
        }
        findNavController().navigate(
            R.id.action_nav_forum_to_nav_forum_detail,
            args
        )
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_QUERY, currentQuery)
        outState.putString(STATE_TAG, selectedTagSlug)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        mainHandler.removeCallbacksAndMessages(null)
        networkExecutor?.shutdownNow()
        networkExecutor = null
        _binding = null
    }

    override fun onDestroy() {
        super.onDestroy()
        networkExecutor?.shutdownNow()
        networkExecutor = null
    }

    private companion object {
        const val STATE_QUERY = "forum_query"
        const val STATE_TAG = "forum_tag"

        /** Account id used by the Account screen's Forum tab. */
        const val FORUM_ACCOUNT_ID = "forum"
    }
}
