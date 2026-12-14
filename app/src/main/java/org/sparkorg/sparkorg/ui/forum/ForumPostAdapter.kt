package org.sparkorg.sparkorg.ui.forum

import android.content.Context
import android.text.Spannable
import android.text.SpannableString
import android.text.method.LinkMovementMethod
import android.text.style.URLSpan
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.text.HtmlCompat
import androidx.recyclerview.widget.RecyclerView
import org.sparkorg.sparkorg.R
import org.sparkorg.sparkorg.data.ForumDiscussion
import org.sparkorg.sparkorg.data.ForumPost
import org.sparkorg.sparkorg.data.ForumTime
import org.sparkorg.sparkorg.data.ImageLoader
import org.sparkorg.sparkorg.data.InstanceConfigRepository
import org.sparkorg.sparkorg.databinding.ItemForumPostBinding
import org.sparkorg.sparkorg.databinding.ItemForumPostHeaderBinding
import org.sparkorg.sparkorg.util.RelativeTime

/**
 * Discussion detail: row 0 is the discussion header, the rest are posts.
 *
 * Flarum mixes normal comments with system/event posts (`discussionLocked`,
 * `discussionStickied`, …); the latter are rendered as muted event lines.
 */
internal class ForumPostAdapter(
    private val onReply: () -> Unit,
    private val isSignedIn: () -> Boolean,
    private val onPostMenu: (View, ForumPost) -> Unit,
    private val onAuthorClick: (String) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private var discussion: ForumDiscussion? = null
    private val posts = ArrayList<ForumPost>()

    fun submit(newDiscussion: ForumDiscussion, newPosts: List<ForumPost>) {
        discussion = newDiscussion
        posts.clear()
        posts.addAll(newPosts)
        notifyDataSetChanged()
    }

    fun append(newPosts: List<ForumPost>) {
        if (newPosts.isEmpty()) return
        val start = itemCount
        posts.addAll(newPosts)
        notifyItemRangeInserted(start, newPosts.size)
    }

    /** Replaces one post in place (used by the optimistic like toggle). */
    fun updatePost(post: ForumPost) {
        val index = posts.indexOfFirst { it.id == post.id }
        if (index < 0) return
        posts[index] = post
        notifyItemChanged(index + 1)
    }

    override fun getItemCount(): Int =
        (if (discussion == null) 0 else 1) + posts.size

    override fun getItemViewType(position: Int): Int =
        if (position == 0) TYPE_HEADER else TYPE_POST

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == TYPE_HEADER) {
            HeaderHolder(
                ItemForumPostHeaderBinding.inflate(inflater, parent, false),
                onReply
            )
        } else {
            PostHolder(
                ItemForumPostBinding.inflate(inflater, parent, false),
                isSignedIn,
                onPostMenu,
                onAuthorClick
            )
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        if (holder is HeaderHolder) {
            discussion?.let { holder.bind(it) }
        } else if (holder is PostHolder) {
            holder.bind(posts[position - 1])
        }
    }

    private class HeaderHolder(
        private val binding: ItemForumPostHeaderBinding,
        private val onReply: () -> Unit
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: ForumDiscussion) {
            val context = binding.root.context
            val author = item.authorName.ifBlank {
                context.getString(R.string.forum_account_unnamed)
            }
            binding.textForumDetailTitle.text = item.title
            binding.textForumDetailMeta.text = context.getString(
                R.string.forum_detail_meta,
                author,
                ForumTime.format(item.createdAt)
            )

            binding.textForumDetailTags.text = item.tags.joinToString(" · ") { it.name }
            binding.textForumDetailTags.visibility =
                if (item.tags.isEmpty()) View.GONE else View.VISIBLE

            val status = ArrayList<String>()
            if (item.isSticky) status.add(context.getString(R.string.forum_sticky))
            if (item.isLocked) status.add(context.getString(R.string.forum_locked))
            status.add(context.getString(R.string.forum_replies, item.replyCount))
            binding.textForumDetailStatus.text = status.joinToString(" · ")

            binding.buttonForumReply.setOnClickListener { onReply() }
        }
    }

    private class PostHolder(
        private val binding: ItemForumPostBinding,
        private val isSignedIn: () -> Boolean,
        private val onPostMenu: (View, ForumPost) -> Unit,
        private val onAuthorClick: (String) -> Unit
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(post: ForumPost) {
            val context = binding.root.context
            val author = post.authorName.ifBlank {
                context.getString(R.string.forum_account_unnamed)
            }
            binding.textForumPostAuthor.text = author
            binding.textForumPostTime.text = RelativeTime.format(context, post.createdAt)
            binding.imageForumPostAvatar.contentDescription = author

            val authorId = post.authorId
            if (authorId.isNullOrBlank()) {
                binding.textForumPostAuthor.setOnClickListener(null)
                binding.imageForumPostAvatar.setOnClickListener(null)
            } else {
                val open = View.OnClickListener { onAuthorClick(authorId) }
                binding.textForumPostAuthor.setOnClickListener(open)
                binding.imageForumPostAvatar.setOnClickListener(open)
            }

            if (post.number > 0) {
                binding.textForumPostFloor.text = context.getString(
                    R.string.forum_post_floor,
                    post.number
                )
                binding.textForumPostFloor.visibility = View.VISIBLE
            } else {
                binding.textForumPostFloor.visibility = View.GONE
            }

            val edited = post.editedAt
            if (edited.isNullOrBlank()) {
                binding.textForumPostEdited.visibility = View.GONE
            } else {
                binding.textForumPostEdited.text = context.getString(
                    R.string.forum_post_edited,
                    ForumTime.format(edited)
                )
                binding.textForumPostEdited.visibility = View.VISIBLE
            }

            val avatar = post.authorAvatar
            if (avatar.isNullOrBlank()) {
                ImageLoader.cancel(binding.imageForumPostAvatar)
                binding.imageForumPostAvatar.setImageResource(R.drawable.ic_account)
            } else {
                ImageLoader.load(
                    binding.imageForumPostAvatar,
                    avatar,
                    R.drawable.ic_account
                )
            }

            val hasMenu = post.isComment &&
                (isSignedIn() || post.canEdit || post.canDelete || post.canFlag)
            binding.buttonForumPostMore.visibility =
                if (hasMenu) View.VISIBLE else View.GONE
            binding.buttonForumPostMore.setOnClickListener {
                onPostMenu(it, post)
            }

            bindContent(context, post)
        }

        private fun bindContent(context: Context, post: ForumPost) {
            val event = if (post.isComment) null else eventText(context, post)
            binding.textForumPostContent.alpha = 1f
            val bodyColor = com.google.android.material.color.MaterialColors.getColor(
                binding.root,
                com.google.android.material.R.attr.colorOnSurface
            )
            val mutedColor = com.google.android.material.color.MaterialColors.getColor(
                binding.root,
                com.google.android.material.R.attr.colorOnSurfaceVariant
            )
            when {
                event != null -> {
                    binding.textForumPostContent.text = event
                    binding.textForumPostContent.setTextColor(mutedColor)
                    binding.textForumPostContent.movementMethod = null
                }
                post.contentHtml.isNotBlank() -> {
                    binding.textForumPostContent.text = HtmlCompat.fromHtml(
                        post.contentHtml,
                        HtmlCompat.FROM_HTML_MODE_LEGACY
                    ).withAbsoluteLinks(context)
                    binding.textForumPostContent.setTextColor(bodyColor)
                    binding.textForumPostContent.movementMethod =
                        LinkMovementMethod.getInstance()
                }
                post.isComment -> {
                    binding.textForumPostContent.text =
                        context.getString(R.string.forum_content_empty)
                    binding.textForumPostContent.setTextColor(mutedColor)
                    binding.textForumPostContent.movementMethod = null
                }
                else -> {
                    binding.textForumPostContent.text =
                        context.getString(R.string.forum_event_unknown)
                    binding.textForumPostContent.setTextColor(mutedColor)
                    binding.textForumPostContent.movementMethod = null
                }
            }
            renderImages(context, post)
        }

        /**
         * Flarum stores inline attachments as `<img>` in the rendered HTML,
         * which Html.fromHtml drops. Each source becomes its own image view so
         * a screenshot or photo post keeps its content.
         */
        private fun renderImages(context: Context, post: ForumPost) {
            val container = binding.imageForumPostImages
            container.removeAllViews()
            val sources = if (post.contentHtml.isBlank()) {
                emptyList<String>()
            } else {
                IMG_SRC.findAll(post.contentHtml)
                    .map { it.groupValues[1] }
                    .filter { it.isNotBlank() }
                    .take(MAX_IMAGES)
                    .toList()
            }
            container.visibility = if (sources.isEmpty()) View.GONE else View.VISIBLE
            for (raw in sources) {
                val image = ImageView(context).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = (4 * context.resources.displayMetrics.density).toInt() }
                    adjustViewBounds = true
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    contentDescription = context.getString(R.string.forum_post_image)
                }
                container.addView(image)
                ImageLoader.load(image, absoluteUrl(context, raw))
            }
        }

        /** Makes hrefs inside a post openable (Flarum emits site-relative URLs). */
        private fun CharSequence.withAbsoluteLinks(context: Context): CharSequence {
            val spannable: Spannable = if (this is Spannable) this else SpannableString(this)
            val spans = spannable.getSpans(0, spannable.length, URLSpan::class.java)
            for (span in spans) {
                val raw = span.url ?: continue
                val absolute = absoluteUrl(context, raw)
                if (absolute == raw) continue
                val start = spannable.getSpanStart(span)
                val end = spannable.getSpanEnd(span)
                val flags = spannable.getSpanFlags(span)
                spannable.removeSpan(span)
                spannable.setSpan(URLSpan(absolute), start, end, flags)
            }
            return spannable
        }

        /**
         * Flarum emits site-relative paths for its own pages. Resolving them
         * against the forum host (not the main site) keeps in-post links and
         * attachments pointing at the right server.
         */
        private fun absoluteUrl(context: Context, raw: String): String {
            if (raw.startsWith("http://", true) || raw.startsWith("https://", true)) return raw
            val base = InstanceConfigRepository.effectiveForum(context).trimEnd('/')
            return if (raw.startsWith("/")) base + raw else "$base/$raw"
        }

        /** Localized text for Flarum's system/event posts; null when unknown. */
        private fun eventText(context: Context, post: ForumPost): String? =
            when (post.contentType) {
                "discussionLocked" -> context.getString(R.string.forum_event_locked)
                "discussionUnlocked" -> context.getString(R.string.forum_event_unlocked)
                "discussionStickied" -> context.getString(R.string.forum_event_stickied)
                "discussionUnstickied" -> context.getString(R.string.forum_event_unstickied)
                "discussionRenamed" -> context.getString(
                    R.string.forum_event_renamed,
                    post.eventTitle.orEmpty()
                )
                "discussionHidden", "postHidden" ->
                    context.getString(R.string.forum_event_hidden)
                "discussionDeleted", "postDeleted" ->
                    context.getString(R.string.forum_event_deleted)
                else -> null
            }
    }

    private companion object {
        const val TYPE_HEADER = 0
        const val TYPE_POST = 1

        /** Inline attachments: enough for a post, bounded so a thread stays light. */
        const val MAX_IMAGES = 4

        val IMG_SRC = Regex(
            """<img[^>]+src\s*=\s*["']([^"']+)["']""",
            RegexOption.IGNORE_CASE
        )
    }
}
