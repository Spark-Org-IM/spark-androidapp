package org.sparkorg.sparkorg.data

import android.content.Context

/**
 * Forum operations used by the UI.
 *
 * Public reads transparently retry without a token when Flarum rejects a
 * stale token with 401, so browsing keeps working after a session expires.
 * Writes clear the expired token and let the caller ask the user to sign in
 * again.
 *
 * Every method is blocking and must run on a background thread.
 */
internal object ForumRepository {

    fun base(context: Context): String =
        InstanceConfigRepository.effectiveForum(context)

    fun isSignedIn(context: Context): Boolean =
        ForumSessionStore.token(context) != null

    fun displayName(context: Context): String =
        ForumSessionStore.displayName(context)

    fun discussions(
        context: Context,
        query: String,
        tagSlug: String?
    ): ForumPage<ForumDiscussion> = read(context) { token ->
        ForumApi.discussions(base(context), token, query, tagSlug)
    }

    fun discussionsPage(
        context: Context,
        url: String
    ): ForumPage<ForumDiscussion> = read(context) { token ->
        ForumApi.discussionsPage(base(context), token, url)
    }

    fun discussion(context: Context, id: String): ForumDiscussion = read(context) { token ->
        ForumApi.discussion(base(context), token, id)
    }

    fun posts(context: Context, discussionId: String): ForumPage<ForumPost> =
        read(context) { token ->
            ForumApi.posts(
                base(context),
                token,
                discussionId,
                ForumSessionStore.userId(context)
            )
        }

    fun postsPage(context: Context, url: String): ForumPage<ForumPost> =
        read(context) { token ->
            ForumApi.postsPage(
                base(context),
                token,
                url,
                ForumSessionStore.userId(context)
            )
        }

    fun tags(context: Context): List<ForumTag> = read(context) { token ->
        ForumApi.tags(base(context), token)
    }

    /** Public profile read; the token is optional and only adds viewer fields. */
    fun profile(context: Context, userId: String): ForumUserProfile =
        read(context) { token ->
            ForumApi.profile(base(context), token, userId)
        }

    /**
     * Exchanges forum credentials for a Flarum token.
     *
     * The password is passed through to the HTTPS request and is not stored.
     * The display name is fetched once so the forum screen can show who is
     * signed in; if that extra request fails the login still succeeds.
     */
    fun login(context: Context, identification: String, password: String): ForumUser {
        val forumBase = base(context)
        val login = ForumApi.login(forumBase, identification.trim(), password)
        val user = login.userId?.let { userId ->
            runCatching { ForumApi.user(forumBase, login.token, userId) }.getOrNull()
        }
        val fallbackName = identification.trim().takeUnless { it.contains('@') }.orEmpty()
        val label = user?.label.orEmpty().ifBlank { fallbackName }
        val stored = ForumSessionStore.save(
            context,
            login.token,
            login.userId,
            label,
            forumBase
        )
        if (!stored) throw ForumException(ForumException.LOCAL_FAILURE, null)
        return user ?: ForumUser(
            id = login.userId.orEmpty(),
            username = fallbackName,
            displayName = label,
            avatarUrl = null
        )
    }

    fun logout(context: Context) {
        ForumSessionStore.clear(context)
    }

    fun createDiscussion(
        context: Context,
        title: String,
        content: String,
        tagIds: List<String>
    ): String = write(context) { token ->
        ForumApi.createDiscussion(
            base(context),
            token,
            title.trim(),
            content.trim(),
            tagIds
        )
    }

    fun reply(context: Context, discussionId: String, content: String): String =
        write(context) { token ->
            ForumApi.createPost(
                base(context),
                token,
                discussionId,
                content.trim()
            )
        }

    fun editPost(context: Context, postId: String, content: String) {
        write(context) { token ->
            ForumApi.editPost(base(context), token, postId, content.trim())
        }
    }

    fun deletePost(context: Context, postId: String) {
        write(context) { token ->
            ForumApi.deletePost(base(context), token, postId)
        }
    }

    fun setLiked(context: Context, postId: String, liked: Boolean) {
        write(context) { token ->
            ForumApi.setLiked(base(context), token, postId, liked)
        }
    }

    fun reportPost(context: Context, postId: String, reason: String) {
        write(context) { token ->
            ForumApi.reportPost(base(context), token, postId, reason)
        }
    }

    fun unreportPost(context: Context, postId: String) {
        write(context) { token ->
            ForumApi.unreportPost(base(context), token, postId)
        }
    }

    fun notifications(context: Context): ForumPage<ForumNotification> =
        write(context) { token ->
            ForumApi.notifications(base(context), token)
        }

    fun notificationsPage(context: Context, url: String): ForumPage<ForumNotification> =
        write(context) { token ->
            ForumApi.notificationsPage(base(context), token, url)
        }

    fun markNotificationsRead(context: Context) {
        write(context) { token ->
            ForumApi.markNotificationsRead(base(context), token)
        }
    }

    fun searchUsers(context: Context, query: String): List<ForumUser> =
        write(context) { token ->
            ForumApi.users(base(context), token, query)
        }

    fun createPrivateDiscussion(
        context: Context,
        title: String,
        content: String,
        recipientIds: List<String>
    ): String = write(context) { token ->
        ForumApi.createPrivateDiscussion(
            base(context),
            token,
            title.trim(),
            content.trim(),
            recipientIds
        )
    }

    /**
     * Loads private (direct-message) discussions.
     *
     * Byōbu exposes `is:private` as a search gambit. When the server does not
     * understand it, fall back to filtering the public list so the entry is
     * never a dead end.
     */
    fun privateDiscussions(context: Context): ForumPage<ForumDiscussion> {
        val direct = discussions(context, "is:private", null)
        if (direct.items.isNotEmpty()) return direct
        val page = discussions(context, "", null)
        return ForumPage(page.items.filter { it.isPrivateDiscussion }, page.nextUrl)
    }

    /** Runs a read; a stale token is dropped and the request retried anonymously. */
    private fun <T> read(context: Context, block: (String?) -> T): T {
        val token = ForumSessionStore.token(context)
        return try {
            block(token)
        } catch (e: ForumException) {
            if (e.status == 401 && token != null) {
                ForumSessionStore.clear(context)
                block(null)
            } else {
                throw e
            }
        }
    }

    private fun <T> write(context: Context, block: (String) -> T): T {
        val token = ForumSessionStore.token(context)
            ?: throw ForumException(401, null)
        return try {
            block(token)
        } catch (e: ForumException) {
            if (e.status == 401) ForumSessionStore.clear(context)
            throw e
        }
    }
}
