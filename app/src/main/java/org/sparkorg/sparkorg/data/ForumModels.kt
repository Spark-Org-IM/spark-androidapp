package org.sparkorg.sparkorg.data

import androidx.core.text.HtmlCompat
import java.text.SimpleDateFormat
import java.util.Locale

/** One row on the forum discussion list. */
internal data class ForumDiscussion(
    val id: String,
    val title: String,
    val authorName: String,
    val authorAvatar: String?,
    /** Flarum user id of the author, when the response included it. */
    val authorId: String? = null,
    val createdAt: String,
    val lastPostedAt: String,
    val commentCount: Int,
    val tags: List<ForumTag>,
    val excerpt: String,
    val canReply: Boolean,
    val isSticky: Boolean,
    val isLocked: Boolean,
    /** Byōbu marks private (direct-message) discussions with this flag. */
    val isPrivateDiscussion: Boolean = false,
    /** User ids of a private discussion's recipients. */
    val recipientUserIds: List<String> = emptyList()
) {
    /** Flarum's commentCount includes the first post. */
    val replyCount: Int get() = (commentCount - 1).coerceAtLeast(0)
}

/** One post inside a discussion, including Flarum's system/event posts. */
internal data class ForumPost(
    val id: String,
    val number: Int,
    val authorName: String,
    val authorAvatar: String?,
    /** Flarum user id of the author, when the response included it. */
    val authorId: String? = null,
    val createdAt: String,
    val editedAt: String?,
    val contentType: String,
    val contentHtml: String,
    val eventTitle: String?,
    /** Whether the signed-in user has liked this post (Flarum likes). */
    val isLiked: Boolean = false,
    val canEdit: Boolean = false,
    val canDelete: Boolean = false,
    /** Permission to report this post (Flarum flags). */
    val canFlag: Boolean = false
) {
    val isComment: Boolean get() = contentType == "comment"
}

/** One row of the signed-in user's Flarum notification list. */
internal data class ForumNotification(
    val id: String,
    val contentType: String,
    val content: String,
    val createdAt: String,
    val isRead: Boolean,
    /** Discussion to open on tap, when the subject could be resolved. */
    val discussionId: String?,
    val fromName: String,
    val fromAvatar: String?
)

/**
 * A Flarum tag.
 *
 * Flarum does not expose an `isPrimary` flag in the tags payload; primary tags
 * (the ones shown in the forum navigation) are exactly the tags with a
 * non-null `position`, while secondary tags have `position: null`.
 */
internal data class ForumTag(
    val id: String,
    val name: String,
    val slug: String,
    val description: String,
    val color: String,
    val discussionCount: Int,
    val position: Int?
) {
    val isPrimary: Boolean get() = position != null
}

/** The signed-in forum user, as returned by `/api/users/{id}`. */
internal data class ForumUser(
    val id: String,
    val username: String,
    val displayName: String,
    val avatarUrl: String?
) {
    val label: String
        get() = displayName.ifBlank { username }
}

/** One group badge shown on a forum profile. */
internal data class ForumGroup(
    val id: String,
    val name: String,
    val color: String?,
    val icon: String?
)

/**
 * A forum user's public profile.
 *
 * Flarum exposes `bio`, join/last-seen timestamps and post counters on
 * `/api/users/{id}`; groups arrive through the `included` array. Email and
 * other account fields are never requested.
 */
internal data class ForumUserProfile(
    val id: String,
    val username: String,
    val displayName: String,
    val avatarUrl: String?,
    val bioHtml: String,
    val joinTime: String?,
    val lastSeenAt: String?,
    val discussionCount: Int,
    val commentCount: Int,
    val groups: List<ForumGroup>
) {
    val label: String
        get() = displayName.ifBlank { username }
}

/** One JSON:API page plus the absolute URL of the next page, if any. */
internal data class ForumPage<T>(
    val items: List<T>,
    val nextUrl: String?
)

/**
 * A failed forum request.
 *
 * [status] is:
 *  - a positive HTTP status for a rejected request;
 *  - 0 for a network/parse failure;
 *  - -1 for a local failure (the encrypted token store is unavailable).
 *
 * [detail] carries a Flarum validation message when the server supplied one;
 * it never contains the submitted password or token.
 */
internal class ForumException(
    val status: Int,
    val detail: String? = null
) : Exception(detail ?: "forum request failed (status=$status)") {

    companion object {
        /** The encrypted token store could not persist a new token. */
        const val LOCAL_FAILURE = -1
    }
}

/** Formats Flarum's ISO-8601 timestamps without requiring API 26 java.time. */
internal object ForumTime {

    fun format(iso: String?): String {
        if (iso.isNullOrBlank()) return ""
        val cleaned = iso
            .replace(Regex("\\.\\d+"), "")
            .replace(Regex("Z$"), "+0000")
            .replace(Regex("([+-]\\d{2}):(\\d{2})$"), "$1$2")
        return try {
            val parser = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US)
            val date = parser.parse(cleaned) ?: return iso
            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(date)
        } catch (e: Exception) {
            iso
        }
    }
}

/** Converts Flarum's rendered HTML into a short plain-text excerpt. */
internal fun forumPlainText(html: String?): String {
    if (html.isNullOrBlank()) return ""
    val text = HtmlCompat.fromHtml(html, HtmlCompat.FROM_HTML_MODE_LEGACY).toString()
    return text.replace(Regex("\\s+"), " ").trim()
}
