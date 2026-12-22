package org.sparkorg.sparkorg.ui.forum

import android.content.Context
import android.content.DialogInterface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.fragment.app.DialogFragment
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import org.sparkorg.sparkorg.R
import org.sparkorg.sparkorg.data.ForumException
import org.sparkorg.sparkorg.data.ForumRepository
import org.sparkorg.sparkorg.data.ForumTag
import org.sparkorg.sparkorg.databinding.DialogForumComposeBinding
import org.sparkorg.sparkorg.util.MarkdownEditor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Composer for a new discussion or a reply.
 *
 * New discussions can select one or more tags. The content field is sent as
 * Markdown, matching Flarum's composer. Network work runs on a view-scoped
 * executor; the dialog stays open on failure so the draft is not lost.
 */
class ForumComposeDialogFragment : DialogFragment() {

    private var _binding: DialogForumComposeBinding? = null
    private val binding get() = _binding!!

    private var networkExecutor: ExecutorService? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private val primaryTags = ArrayList<ForumTag>()
    private val secondaryTags = ArrayList<ForumTag>()
    private val tagIdByChipId = HashMap<Int, String>()

    /** Formatting buttons; disabled together while a post is in flight. */
    private val markdownButtons = ArrayList<View>()

    private var tagsLoaded = false
    private var busy = false
    private var resultSent = false

    private val isReply: Boolean
        get() = requireArguments().getString(ARG_MODE) == MODE_REPLY

    private val isEdit: Boolean
        get() = requireArguments().getString(ARG_MODE) == MODE_EDIT

    /** True for a brand-new discussion (the only mode that needs tags). */
    private val isDiscussion: Boolean
        get() = !isReply && !isEdit

    private val discussionId: String
        get() = requireArguments().getString(ARG_DISCUSSION_ID).orEmpty()

    private val postId: String
        get() = requireArguments().getString(ARG_POST_ID).orEmpty()

    private val initialContent: String
        get() = requireArguments().getString(ARG_INITIAL_CONTENT).orEmpty()

    private val discussionTitle: String
        get() = requireArguments().getString(ARG_DISCUSSION_TITLE).orEmpty()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NO_TITLE, 0)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = DialogForumComposeBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        networkExecutor = Executors.newSingleThreadExecutor()
        binding.buttonForumComposeCancel.setOnClickListener { dismiss() }
        binding.buttonForumComposeSend.setOnClickListener { send() }
        binding.buttonForumComposeRetryTags.setOnClickListener { loadTags() }
        bindMarkdownToolbar()

        if (isEdit) {
            binding.textForumComposeTitle.setText(R.string.forum_post_edit_title)
            binding.textForumComposeContext.visibility = View.GONE
            binding.inputForumComposeTitle.visibility = View.GONE
            binding.inputForumComposeContent.setText(initialContent)
            binding.inputForumComposeContent.setSelection(
                binding.inputForumComposeContent.text?.length ?: 0
            )
            binding.buttonForumComposeSend.setText(R.string.forum_compose_save)
            showTagSection(primary = false, secondary = false)
            binding.buttonForumComposeRetryTags.visibility = View.GONE
            tagsLoaded = true
            updateSendEnabled()
        } else if (isReply) {
            binding.textForumComposeTitle.setText(R.string.forum_compose_reply_title)
            binding.textForumComposeContext.text = getString(
                R.string.forum_compose_reply_to,
                discussionTitle
            )
            binding.textForumComposeContext.visibility = View.VISIBLE
            binding.inputForumComposeTitle.visibility = View.GONE
            showTagSection(primary = false, secondary = false)
            binding.buttonForumComposeRetryTags.visibility = View.GONE
            tagsLoaded = true
            updateSendEnabled()
        } else {
            binding.textForumComposeTitle.setText(R.string.forum_compose_discussion_title)
            binding.textForumComposeContext.visibility = View.GONE
            binding.inputForumComposeTitle.visibility = View.VISIBLE
            loadTags()
        }
    }

    /** Wires the Markdown toolbar to the content field. */
    private fun bindMarkdownToolbar() {
        val bindings = listOf(
            binding.buttonForumMdBold to MarkdownEditor.Action.BOLD,
            binding.buttonForumMdItalic to MarkdownEditor.Action.ITALIC,
            binding.buttonForumMdHeading to MarkdownEditor.Action.HEADING,
            binding.buttonForumMdBullet to MarkdownEditor.Action.BULLET,
            binding.buttonForumMdNumbered to MarkdownEditor.Action.NUMBERED,
            binding.buttonForumMdQuote to MarkdownEditor.Action.QUOTE,
            binding.buttonForumMdCode to MarkdownEditor.Action.CODE,
            binding.buttonForumMdLink to MarkdownEditor.Action.LINK
        )
        markdownButtons.clear()
        for ((button, action) in bindings) {
            markdownButtons.add(button)
            button.setOnClickListener {
                if (busy || _binding == null) return@setOnClickListener
                MarkdownEditor.apply(binding.inputForumComposeContent, action)
            }
        }
    }

    // SOFT_INPUT_ADJUST_RESIZE is deprecated for activities, but it is still
    // the reliable way to keep a dialog's fields above the keyboard on the
    // supported API range; window insets alone do not resize this window.
    @Suppress("DEPRECATION")
    override fun onStart() {
        super.onStart()
        dialog?.window?.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        dialog?.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }

    /** Loads the tag list for a new discussion; replies do not need it. */
    private fun loadTags() {
        if (isReply || busy || _binding == null) return
        tagsLoaded = false
        primaryTags.clear()
        secondaryTags.clear()
        tagIdByChipId.clear()
        binding.groupForumComposePrimaryTags.removeAllViews()
        binding.groupForumComposeSecondaryTags.removeAllViews()
        showTagSection(primary = false, secondary = false)
        binding.buttonForumComposeRetryTags.visibility = View.GONE
        showError(null)
        updateSendEnabled()

        val context = requireContext().applicationContext
        networkExecutor?.execute {
            val loaded = try {
                ForumRepository.tags(context)
            } catch (e: Exception) {
                null
            }
            postToView {
                if (_binding == null) return@postToView
                if (loaded == null) {
                    tagsLoaded = false
                    showTagSection(primary = false, secondary = false)
                    binding.buttonForumComposeRetryTags.visibility = View.VISIBLE
                    showError(getString(R.string.forum_compose_load_tags_failed))
                } else {
                    tagsLoaded = true
                    val primary = loaded.filter { it.isPrimary }
                    val secondary = loaded.filterNot { it.isPrimary }
                    primaryTags.addAll(primary)
                    secondaryTags.addAll(secondary)
                    buildTagChips(primary, secondary)
                }
                updateSendEnabled()
            }
        }
    }

    private fun buildTagChips(
        primary: List<ForumTag>,
        secondary: List<ForumTag>
    ) {
        val context = requireContext()
        binding.groupForumComposePrimaryTags.removeAllViews()
        binding.groupForumComposeSecondaryTags.removeAllViews()
        tagIdByChipId.clear()
        primary.forEach { addChip(binding.groupForumComposePrimaryTags, context, it) }
        secondary.forEach { addChip(binding.groupForumComposeSecondaryTags, context, it) }
        showTagSection(primary.isNotEmpty(), secondary.isNotEmpty())
        binding.buttonForumComposeRetryTags.visibility = View.GONE
    }

    private fun addChip(group: ChipGroup, context: Context, tag: ForumTag) {
        val chip = Chip(context).apply {
            id = View.generateViewId()
            text = tag.name.ifBlank { tag.slug }
            isCheckable = true
            isChecked = false
        }
        tagIdByChipId[chip.id] = tag.id
        group.addView(chip)
    }

    private fun showTagSection(primary: Boolean, secondary: Boolean) {
        if (_binding == null) return
        binding.textForumComposePrimaryLabel.visibility =
            if (primary) View.VISIBLE else View.GONE
        binding.scrollForumComposePrimaryTags.visibility =
            if (primary) View.VISIBLE else View.GONE
        binding.textForumComposeSecondaryLabel.visibility =
            if (secondary) View.VISIBLE else View.GONE
        binding.scrollForumComposeSecondaryTags.visibility =
            if (secondary) View.VISIBLE else View.GONE
    }

    private fun checkedTagIds(group: ChipGroup): List<String> =
        group.checkedChipIds.mapNotNull { tagIdByChipId[it] }

    private fun updateSendEnabled() {
        if (_binding == null) return
        binding.buttonForumComposeSend.isEnabled =
            !busy && (isReply || tagsLoaded)
    }

    private fun send() {
        if (busy || _binding == null) return

        val title = binding.inputForumComposeTitle.text?.toString().orEmpty().trim()
        val content = binding.inputForumComposeContent.text?.toString().orEmpty().trim()

        if (isDiscussion && title.isBlank()) {
            showError(getString(R.string.forum_compose_missing_title))
            return
        }
        if (content.isBlank()) {
            showError(getString(R.string.forum_compose_missing_content))
            return
        }
        if (isDiscussion && !tagsLoaded) {
            showError(getString(R.string.forum_compose_load_tags_failed))
            return
        }
        val primaryIds = if (isDiscussion) {
            checkedTagIds(binding.groupForumComposePrimaryTags)
        } else {
            emptyList()
        }
        // Flarum's primary tags are usually limited to exactly one; only
        // require a choice when the forum actually defines primary tags.
        if (isDiscussion && primaryTags.isNotEmpty() && primaryIds.size != 1) {
            showError(getString(R.string.forum_compose_missing_primary_tag))
            return
        }
        val tagIds = if (isDiscussion) {
            primaryIds + checkedTagIds(binding.groupForumComposeSecondaryTags)
        } else {
            emptyList()
        }

        val context = requireContext().applicationContext
        setBusy(true)
        showError(null)
        networkExecutor?.execute {
            try {
                val newDiscussionId = when {
                    isEdit -> {
                        ForumRepository.editPost(context, postId, content)
                        ""
                    }
                    isReply -> {
                        ForumRepository.reply(context, discussionId, content)
                        ""
                    }
                    else -> ForumRepository.createDiscussion(context, title, content, tagIds)
                }
                postToView {
                    if (_binding == null || !isAdded) return@postToView
                    resultSent = true
                    parentFragmentManager.setFragmentResult(
                        REQUEST_KEY,
                        Bundle().apply {
                            putBoolean(RESULT_SUCCESS, true)
                            putBoolean(RESULT_EDITED, isEdit)
                            if (newDiscussionId.isNotBlank()) {
                                putString(RESULT_DISCUSSION_ID, newDiscussionId)
                            }
                        }
                    )
                    dismissAllowingStateLoss()
                }
            } catch (e: ForumException) {
                postToView {
                    if (_binding == null) return@postToView
                    setBusy(false)
                    showError(messageFor(e))
                }
            } catch (e: Exception) {
                postToView {
                    if (_binding == null) return@postToView
                    setBusy(false)
                    showError(getString(R.string.forum_compose_failed))
                }
            }
        }
    }

    private fun messageFor(e: ForumException): String = when {
        e.status == 401 -> getString(R.string.forum_compose_session_expired)
        e.status == 0 -> getString(R.string.forum_compose_failed)
        !e.detail.isNullOrBlank() -> e.detail.orEmpty()
        else -> getString(R.string.forum_compose_failed)
    }

    private fun setBusy(value: Boolean) {
        if (_binding == null) return
        busy = value
        isCancelable = !value
        binding.inputForumComposeTitle.isEnabled = !value
        binding.inputForumComposeContent.isEnabled = !value
        binding.buttonForumComposeSend.isEnabled =
            !value && (isReply || tagsLoaded)
        binding.buttonForumComposeCancel.isEnabled = !value
        binding.buttonForumComposeRetryTags.isEnabled = !value
        for (button in markdownButtons) button.isEnabled = !value
        setChipsEnabled(binding.groupForumComposePrimaryTags, !value)
        setChipsEnabled(binding.groupForumComposeSecondaryTags, !value)
        binding.progressForumCompose.visibility =
            if (value) View.VISIBLE else View.GONE
    }

    private fun setChipsEnabled(group: ChipGroup, enabled: Boolean) {
        for (i in 0 until group.childCount) {
            group.getChildAt(i).isEnabled = enabled
        }
    }

    private fun showError(message: String?) {
        if (_binding == null) return
        binding.textForumComposeError.text = message.orEmpty()
        binding.textForumComposeError.visibility =
            if (message.isNullOrBlank()) View.GONE else View.VISIBLE
    }

    private fun postToView(block: () -> Unit) {
        mainHandler.post { if (_binding != null) block() }
    }

    override fun onDismiss(dialog: DialogInterface) {
        super.onDismiss(dialog)
        if (!resultSent && isAdded) {
            resultSent = true
            parentFragmentManager.setFragmentResult(
                REQUEST_KEY,
                Bundle().apply { putBoolean(RESULT_SUCCESS, false) }
            )
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        mainHandler.removeCallbacksAndMessages(null)
        networkExecutor?.shutdownNow()
        networkExecutor = null
        _binding = null
    }

    companion object {
        const val ARG_MODE = "mode"
        const val ARG_DISCUSSION_ID = "discussionId"
        const val ARG_DISCUSSION_TITLE = "discussionTitle"
        const val ARG_POST_ID = "postId"
        const val ARG_INITIAL_CONTENT = "initialContent"
        const val MODE_DISCUSSION = "discussion"
        const val MODE_REPLY = "reply"
        const val MODE_EDIT = "edit"

        const val REQUEST_KEY = "forum_compose_request"
        const val RESULT_SUCCESS = "forum_compose_success"
        const val RESULT_EDITED = "forum_compose_edited"
        const val RESULT_DISCUSSION_ID = "forum_compose_discussion_id"
        const val TAG = "ForumComposeDialog"

        fun newDiscussion(): ForumComposeDialogFragment =
            ForumComposeDialogFragment().apply {
                arguments = Bundle().apply {
                    putString(ARG_MODE, MODE_DISCUSSION)
                }
            }

        fun newReply(discussionId: String, title: String): ForumComposeDialogFragment =
            ForumComposeDialogFragment().apply {
                arguments = Bundle().apply {
                    putString(ARG_MODE, MODE_REPLY)
                    putString(ARG_DISCUSSION_ID, discussionId)
                    putString(ARG_DISCUSSION_TITLE, title)
                }
            }

        /**
         * Edits an existing post.
         *
         * Flarum's API only exposes rendered HTML, so [initialContent] is the
         * HTML converted back to Markdown ([HtmlToMarkdown]) rather than its
         * plain text: bold, links, lists, quotes and code survive the edit.
         */
        fun editPost(postId: String, initialContent: String): ForumComposeDialogFragment =
            ForumComposeDialogFragment().apply {
                arguments = Bundle().apply {
                    putString(ARG_MODE, MODE_EDIT)
                    putString(ARG_POST_ID, postId)
                    putString(ARG_INITIAL_CONTENT, initialContent)
                }
            }
    }
}
