package org.sparkorg.sparkorg.ui.forum

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.sparkorg.sparkorg.MainActivity
import org.sparkorg.sparkorg.R
import org.sparkorg.sparkorg.data.AppLanguageManager
import org.sparkorg.sparkorg.data.AppLog
import org.sparkorg.sparkorg.data.AppThemeManager
import org.sparkorg.sparkorg.data.ForumDiscussion
import org.sparkorg.sparkorg.data.ForumRepository
import org.sparkorg.sparkorg.data.ForumUser
import org.sparkorg.sparkorg.databinding.ActivityForumMessagesBinding
import org.sparkorg.sparkorg.databinding.DialogForumNewMessageBinding
import org.sparkorg.sparkorg.util.applyEdgeToEdge
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Private messages: Byōbu discussions where the signed-in user is a recipient.
 *
 * The list reuses the normal discussion row. "New message" searches users by
 * name through `/api/users`, then creates a discussion with the chosen user in
 * the `recipientUsers` relationship.
 */
class ForumMessagesActivity : AppCompatActivity() {

    private lateinit var binding: ActivityForumMessagesBinding
    private val adapter = ForumAdapter { openDiscussion(it) }

    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())

    private var nextUrl: String? = null
    private var generation = 0
    private var loadingMore = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLanguageManager.applyStoredLanguage(this)
        AppThemeManager.applyStoredTheme(this)
        AppLog.init(applicationContext)

        binding = ActivityForumMessagesBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyEdgeToEdge(binding.root)

        setSupportActionBar(binding.toolbarForumMessages)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        binding.toolbarForumMessages.setNavigationOnClickListener { finish() }

        binding.listForumMessages.layoutManager = LinearLayoutManager(this)
        binding.listForumMessages.adapter = adapter
        binding.swipeForumMessages.setOnRefreshListener { reload(fromSwipe = true) }
        binding.buttonForumMessagesRetry.setOnClickListener { reload() }
        binding.listForumMessages.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                val manager = recyclerView.layoutManager as? LinearLayoutManager ?: return
                if (manager.findLastVisibleItemPosition() >= adapter.itemCount - 3) {
                    loadMore()
                }
            }
        })
        binding.buttonForumMessagesNew.setOnClickListener { showRecipientSearch() }

        reload()
    }

    override fun onResume() {
        super.onResume()
        // A discussion may have been replied to while it was open.
        if (adapter.itemCount > 0) reload(fromSwipe = true)
    }

    private fun reload(fromSwipe: Boolean = false) {
        val requested = ++generation
        loadingMore = false
        nextUrl = null
        if (fromSwipe) {
            binding.swipeForumMessages.isRefreshing = true
        } else {
            binding.progressForumMessages.visibility = View.VISIBLE
            binding.textForumMessagesMessage.visibility = View.GONE
        }
        executor.execute {
            val page = try {
                ForumRepository.privateDiscussions(applicationContext)
            } catch (e: Exception) {
                null
            }
            handler.post {
                if (isFinishing || requested != generation) return@post
                binding.swipeForumMessages.isRefreshing = false
                binding.progressForumMessages.visibility = View.GONE
                if (page == null) {
                    showMessage(R.string.forum_messages_error)
                    return@post
                }
                nextUrl = page.nextUrl
                adapter.submit(page.items)
                if (page.items.isEmpty()) {
                    showMessage(R.string.forum_messages_empty)
                } else {
                    binding.textForumMessagesMessage.visibility = View.GONE
                    binding.buttonForumMessagesRetry.visibility = View.GONE
                }
            }
        }
    }

    private fun loadMore() {
        if (loadingMore) return
        val url = nextUrl ?: return
        loadingMore = true
        val requested = generation
        executor.execute {
            val page = try {
                ForumRepository.discussionsPage(applicationContext, url)
            } catch (e: Exception) {
                null
            }
            handler.post {
                if (isFinishing || requested != generation) return@post
                loadingMore = false
                if (page != null) {
                    nextUrl = page.nextUrl
                    adapter.append(page.items.filter { it.isPrivateDiscussion })
                }
            }
        }
    }

    private fun showRecipientSearch() {
        val input = EditText(this).apply {
            hint = getString(R.string.forum_messages_search_hint)
            setSingleLine(true)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.forum_messages_search_title)
            .setView(input)
            .setPositiveButton(R.string.forum_messages_search) { _, _ ->
                searchRecipients(input.text?.toString().orEmpty().trim())
            }
            .setNegativeButton(R.string.forum_cancel, null)
            .show()
    }

    private fun searchRecipients(query: String) {
        if (query.isBlank()) return
        executor.execute {
            val users = try {
                ForumRepository.searchUsers(applicationContext, query)
            } catch (e: Exception) {
                null
            }
            handler.post {
                if (isFinishing) return@post
                if (users.isNullOrEmpty()) {
                    Toast.makeText(
                        this,
                        R.string.forum_messages_no_user,
                        Toast.LENGTH_SHORT
                    ).show()
                    return@post
                }
                if (users.size == 1) {
                    showComposer(users.first())
                } else {
                    pickRecipient(users)
                }
            }
        }
    }

    private fun pickRecipient(users: List<ForumUser>) {
        val labels = users.map { it.label.ifBlank { it.username } }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.forum_messages_pick_user)
            .setItems(labels) { _, which ->
                users.getOrNull(which)?.let { showComposer(it) }
            }
            .setNegativeButton(R.string.forum_cancel, null)
            .show()
    }

    private fun showComposer(recipient: ForumUser) {
        val dialogBinding = DialogForumNewMessageBinding.inflate(layoutInflater)
        dialogBinding.textForumMessageRecipient.text = getString(
            R.string.forum_messages_to,
            recipient.label.ifBlank { recipient.username }
        )
        val dialog = MaterialAlertDialogBuilder(this)
            .setView(dialogBinding.root)
            .create()
        dialogBinding.buttonForumMessageCancel.setOnClickListener { dialog.dismiss() }
        dialogBinding.buttonForumMessageSend.setOnClickListener {
            sendMessage(dialog, dialogBinding, recipient)
        }
        dialog.show()
    }

    private fun sendMessage(
        dialog: AlertDialog,
        dialogBinding: DialogForumNewMessageBinding,
        recipient: ForumUser
    ) {
        val title = dialogBinding.inputForumMessageTitle.text?.toString().orEmpty().trim()
        val content = dialogBinding.inputForumMessageContent.text?.toString().orEmpty().trim()
        val error = when {
            title.isBlank() -> R.string.forum_compose_missing_title
            content.isBlank() -> R.string.forum_compose_missing_content
            else -> null
        }
        if (error != null) {
            dialogBinding.textForumMessageError.setText(error)
            dialogBinding.textForumMessageError.visibility = View.VISIBLE
            return
        }

        dialogBinding.textForumMessageError.visibility = View.GONE
        dialogBinding.buttonForumMessageSend.isEnabled = false
        dialogBinding.progressForumMessage.visibility = View.VISIBLE
        executor.execute {
            val discussionId = try {
                ForumRepository.createPrivateDiscussion(
                    applicationContext,
                    title,
                    content,
                    listOf(recipient.id)
                )
            } catch (e: Exception) {
                null
            }
            handler.post {
                if (isFinishing) return@post
                dialogBinding.buttonForumMessageSend.isEnabled = true
                dialogBinding.progressForumMessage.visibility = View.GONE
                if (discussionId == null) {
                    dialogBinding.textForumMessageError.setText(R.string.forum_messages_send_failed)
                    dialogBinding.textForumMessageError.visibility = View.VISIBLE
                    return@post
                }
                dialog.dismiss()
                Toast.makeText(
                    this,
                    R.string.forum_messages_sent,
                    Toast.LENGTH_SHORT
                ).show()
                openDiscussionId(discussionId)
            }
        }
    }

    private fun openDiscussion(item: ForumDiscussion) {
        openDiscussionId(item.id)
    }

    private fun openDiscussionId(id: String) {
        if (id.isBlank()) return
        startActivity(
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(MainActivity.EXTRA_FORUM_DISCUSSION_ID, id)
            }
        )
    }

    private fun showMessage(messageRes: Int) {
        binding.textForumMessagesMessage.setText(messageRes)
        binding.textForumMessagesMessage.visibility = View.VISIBLE
        binding.buttonForumMessagesRetry.visibility = View.VISIBLE
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        executor.shutdownNow()
    }
}
