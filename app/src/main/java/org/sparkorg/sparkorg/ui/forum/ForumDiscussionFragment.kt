package org.sparkorg.sparkorg.ui.forum

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.PopupMenu
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.sparkorg.sparkorg.AccountActivity
import org.sparkorg.sparkorg.R
import org.sparkorg.sparkorg.data.ForumDiscussion
import org.sparkorg.sparkorg.data.ForumPost
import org.sparkorg.sparkorg.data.ForumRepository
import org.sparkorg.sparkorg.data.HtmlToMarkdown
import org.sparkorg.sparkorg.databinding.FragmentForumDiscussionBinding
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Forum discussion detail: metadata header plus paginated posts.
 *
 * Reading is public. The reply button asks for a forum sign-in when needed and
 * checks Flarum's `canReply` flag after signing in, so locked topics and
 * permission errors are reported before the composer opens.
 */
class ForumDiscussionFragment : Fragment() {

    private var _binding: FragmentForumDiscussionBinding? = null
    private val binding get() = _binding!!

    private var networkExecutor: ExecutorService? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private val adapter = ForumPostAdapter(
        onReply = { onReplyClicked() },
        isSignedIn = { ForumRepository.isSignedIn(requireContext().applicationContext) },
        onPostMenu = { anchor, post -> showPostMenu(anchor, post) },
        onAuthorClick = { id ->
            startActivity(ForumUserActivity.intent(requireContext(), id))
        }
    )

    private var discussion: ForumDiscussion? = null
    private var nextUrl: String? = null
    private var generation = 0
    private var loadingMore = false

    private var pendingReply = false
    private var signedIn = false
    private var accountStateInitialized = false

    /** True while the user is on the Account screen signing in to the forum. */
    private var awaitingLogin = false

    private val discussionId: String
        get() = requireArguments().getString(ARG_DISCUSSION_ID).orEmpty()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentForumDiscussionBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        networkExecutor = Executors.newSingleThreadExecutor()

        binding.listForumDiscussion.layoutManager = LinearLayoutManager(requireContext())
        binding.listForumDiscussion.adapter = adapter
        binding.swipeForumDiscussion.setOnRefreshListener { reload(fromSwipe = true) }
        binding.listForumDiscussion.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                val manager = recyclerView.layoutManager as? LinearLayoutManager ?: return
                if (manager.findLastVisibleItemPosition() >= adapter.itemCount - 3) {
                    loadMore()
                }
            }
        })
        binding.buttonForumDiscussionRetry.setOnClickListener { reload() }

        childFragmentManager.setFragmentResultListener(
            ForumComposeDialogFragment.REQUEST_KEY,
            viewLifecycleOwner
        ) { _, result ->
            if (!result.getBoolean(ForumComposeDialogFragment.RESULT_SUCCESS)) {
                return@setFragmentResultListener
            }
            val message = if (result.getBoolean(ForumComposeDialogFragment.RESULT_EDITED)) {
                R.string.forum_post_edit_success
            } else {
                R.string.forum_reply_success
            }
            Toast.makeText(requireContext(), message, Toast.LENGTH_SHORT).show()
            reload()
        }

        renderAccountState()
        accountStateInitialized = true
        reload()
    }

    override fun onResume() {
        super.onResume()
        if (_binding == null) return
        val before = signedIn
        renderAccountState()
        if (accountStateInitialized && before != signedIn) {
            reload()
        }
        if (awaitingLogin) {
            awaitingLogin = false
            // Signed in: reload() above reopens the composer through
            // pendingReply. Cancelled: drop the queued reply intent.
            if (!signedIn) pendingReply = false
        }
        accountStateInitialized = true
    }

    private fun renderAccountState() {
        signedIn = ForumRepository.isSignedIn(requireContext().applicationContext)
    }

    private fun reload(fromSwipe: Boolean = false) {
        if (_binding == null) return
        val executor = networkExecutor ?: return
        val context = requireContext().applicationContext

        generation++
        val requestedGeneration = generation
        nextUrl = null
        loadingMore = false
        if (fromSwipe) {
            binding.swipeForumDiscussion.isRefreshing = true
        } else {
            showLoading()
        }

        executor.execute {
            val meta = try {
                ForumRepository.discussion(context, discussionId)
            } catch (e: Exception) {
                null
            }
            val posts = if (meta == null) {
                null
            } else {
                try {
                    ForumRepository.posts(context, discussionId)
                } catch (e: Exception) {
                    null
                }
            }
            mainHandler.post {
                if (_binding == null || requestedGeneration != generation) return@post
                binding.swipeForumDiscussion.isRefreshing = false
                if (meta == null || posts == null) {
                    if (fromSwipe && adapter.itemCount > 0) {
                        binding.groupForumDiscussionMessage.visibility = View.GONE
                        Toast.makeText(
                            requireContext(),
                            R.string.forum_detail_load_failed,
                            Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        showError()
                    }
                    return@post
                }

                discussion = meta
                nextUrl = posts.nextUrl
                adapter.submit(meta, posts.items)
                showContent()

                if (pendingReply) {
                    pendingReply = false
                    replyToDiscussion(meta)
                }
            }
        }
    }

    private fun loadMore() {
        if (_binding == null || loadingMore) return
        val url = nextUrl ?: return
        val executor = networkExecutor ?: return
        val context = requireContext().applicationContext
        val requestedGeneration = generation

        loadingMore = true
        executor.execute {
            val page = try {
                ForumRepository.postsPage(context, url)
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

    private fun onReplyClicked() {
        val current = discussion ?: return
        if (!ForumRepository.isSignedIn(requireContext().applicationContext)) {
            pendingReply = true
            showLogin()
            return
        }
        replyToDiscussion(current)
    }

    private fun replyToDiscussion(current: ForumDiscussion) {
        if (!current.canReply) {
            val message = if (current.isLocked) {
                R.string.forum_detail_locked
            } else {
                R.string.forum_detail_no_reply_permission
            }
            Toast.makeText(requireContext(), message, Toast.LENGTH_LONG).show()
            return
        }
        if (childFragmentManager.findFragmentByTag(ForumComposeDialogFragment.TAG) == null) {
            ForumComposeDialogFragment.newReply(current.id, current.title).show(
                childFragmentManager,
                ForumComposeDialogFragment.TAG
            )
        }
    }

    /** Builds the per-post overflow menu from Flarum's permission flags. */
    private fun showPostMenu(anchor: View, post: ForumPost) {
        if (_binding == null) return
        val popup = PopupMenu(requireContext(), anchor)
        val signedIn = ForumRepository.isSignedIn(requireContext().applicationContext)
        if (post.canEdit) popup.menu.add(0, MENU_EDIT, 0, R.string.forum_post_edit)
        if (post.canDelete) popup.menu.add(0, MENU_DELETE, 1, R.string.forum_post_delete)
        if (signedIn) {
            popup.menu.add(
                0,
                MENU_LIKE,
                2,
                if (post.isLiked) R.string.forum_post_unlike else R.string.forum_post_like
            )
        }
        if (post.canFlag) popup.menu.add(0, MENU_REPORT, 3, R.string.forum_post_report)
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                MENU_EDIT -> {
                    editPost(post)
                    true
                }
                MENU_DELETE -> {
                    confirmDeletePost(post)
                    true
                }
                MENU_LIKE -> {
                    toggleLike(post)
                    true
                }
                MENU_REPORT -> {
                    reportPost(post)
                    true
                }
                else -> false
            }
        }
        popup.show()
    }

    private fun editPost(post: ForumPost) {
        if (_binding == null) return
        if (childFragmentManager.findFragmentByTag(ForumComposeDialogFragment.TAG) != null) return
        ForumComposeDialogFragment.editPost(
            postId = post.id,
            initialContent = HtmlToMarkdown.convert(post.contentHtml)
        ).show(childFragmentManager, ForumComposeDialogFragment.TAG)
    }

    private fun confirmDeletePost(post: ForumPost) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.forum_post_delete_title)
            .setMessage(R.string.forum_post_delete_message)
            .setPositiveButton(R.string.forum_post_delete_confirm) { _, _ ->
                deletePost(post)
            }
            .setNegativeButton(R.string.forum_cancel, null)
            .show()
    }

    private fun deletePost(post: ForumPost) {
        val executor = networkExecutor ?: return
        val context = requireContext().applicationContext
        executor.execute {
            val ok = try {
                ForumRepository.deletePost(context, post.id)
                true
            } catch (e: Exception) {
                false
            }
            mainHandler.post {
                if (_binding == null) return@post
                Toast.makeText(
                    requireContext(),
                    if (ok) R.string.forum_post_delete_success else R.string.forum_post_delete_failed,
                    Toast.LENGTH_SHORT
                ).show()
                if (ok) reload()
            }
        }
    }

    /** Likes immediately and rolls the row back when the request fails. */
    private fun toggleLike(post: ForumPost) {
        val executor = networkExecutor ?: return
        val context = requireContext().applicationContext
        val target = !post.isLiked
        adapter.updatePost(post.copy(isLiked = target))
        executor.execute {
            val ok = try {
                ForumRepository.setLiked(context, post.id, target)
                true
            } catch (e: Exception) {
                false
            }
            if (!ok) {
                mainHandler.post {
                    if (_binding == null) return@post
                    adapter.updatePost(post)
                    Toast.makeText(
                        requireContext(),
                        R.string.forum_post_like_failed,
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    private fun reportPost(post: ForumPost) {
        val input = EditText(requireContext()).apply {
            hint = getString(R.string.forum_post_report_reason_hint)
            setSingleLine(false)
            minLines = 2
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.forum_post_report_title)
            .setMessage(R.string.forum_post_report_message)
            .setView(input)
            .setPositiveButton(R.string.forum_post_report_confirm) { _, _ ->
                sendReport(post, input.text?.toString().orEmpty())
            }
            .setNegativeButton(R.string.forum_cancel, null)
            .show()
    }

    private fun sendReport(post: ForumPost, reason: String) {
        val executor = networkExecutor ?: return
        val context = requireContext().applicationContext
        executor.execute {
            val ok = try {
                ForumRepository.reportPost(context, post.id, reason)
                true
            } catch (e: Exception) {
                false
            }
            mainHandler.post {
                if (_binding == null) return@post
                Toast.makeText(
                    requireContext(),
                    if (ok) R.string.forum_post_report_success else R.string.forum_post_report_failed,
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun showLogin() {
        awaitingLogin = true
        startActivity(
            Intent(requireContext(), AccountActivity::class.java).apply {
                putExtra(AccountActivity.EXTRA_ACCOUNT_ID, FORUM_ACCOUNT_ID)
            }
        )
    }

    private fun showLoading() {
        if (_binding == null) return
        binding.progressForumDiscussion.visibility = View.VISIBLE
        binding.listForumDiscussion.visibility = View.GONE
        binding.groupForumDiscussionMessage.visibility = View.GONE
    }

    private fun showContent() {
        if (_binding == null) return
        binding.progressForumDiscussion.visibility = View.GONE
        binding.listForumDiscussion.visibility = View.VISIBLE
        binding.groupForumDiscussionMessage.visibility = View.GONE
    }

    private fun showError() {
        if (_binding == null) return
        binding.progressForumDiscussion.visibility = View.GONE
        binding.listForumDiscussion.visibility = View.GONE
        binding.groupForumDiscussionMessage.visibility = View.VISIBLE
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

    companion object {
        const val ARG_DISCUSSION_ID = "discussionId"

        /** Account id used by the Account screen's Forum tab. */
        private const val FORUM_ACCOUNT_ID = "forum"

        private const val MENU_EDIT = 1
        private const val MENU_DELETE = 2
        private const val MENU_LIKE = 3
        private const val MENU_REPORT = 4
    }
}
