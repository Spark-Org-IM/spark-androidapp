package org.sparkorg.sparkorg.data

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Blocking client for the Flarum JSON:API used by the configured forum.
 *
 * Public endpoints (`/api`, discussions, posts, tags) work without a token.
 * When a forum token is present it is sent as `Authorization: Token …`, which
 * lets Flarum evaluate permissions (`canReply`, `canStartDiscussion`, …) for
 * the signed-in user.
 *
 * Pagination follows the absolute `links.next` URL returned by Flarum, but
 * only when it belongs to the same forum base: the token must never be sent to
 * a different host, even if a response is malformed or malicious.
 *
 * Call from a background thread. Passwords and tokens are never logged.
 */
internal object ForumApi {

    private const val TAG = "ForumApi"

    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 15_000
    private const val PAGE_LIMIT = 20

    /** Flarum's flags extension requires a non-empty reason. */
    private const val DEFAULT_FLAG_REASON = "Reported from the Spark Android app"

    data class LoginResult(val token: String, val userId: String?)

    // ── public reads ──────────────────────────────────────────────────────

    fun discussions(
        base: String,
        token: String?,
        query: String,
        tagSlug: String?
    ): ForumPage<ForumDiscussion> {
        val params = ArrayList<Pair<String, String>>()
        params.add("sort" to "-lastPostedAt")
        params.add("page[limit]" to PAGE_LIMIT.toString())
        params.add("page[offset]" to "0")
        if (query.isNotBlank()) params.add("filter[q]" to query.trim())
        if (!tagSlug.isNullOrBlank()) params.add("filter[tag]" to tagSlug)
        val json = requestJson(
            "GET",
            buildUrl(base, "/api/discussions", params),
            token,
            null
        )
        return parseDiscussionPage(base, json)
    }

    fun discussionsPage(
        base: String,
        token: String?,
        url: String
    ): ForumPage<ForumDiscussion> {
        val json = requestJson("GET", url, token, null)
        return parseDiscussionPage(base, json)
    }

    fun discussion(base: String, token: String?, id: String): ForumDiscussion {
        val json = requestJson(
            "GET",
            apiUrl(base, "/discussions/${Uri.encode(id)}"),
            token,
            null
        )
        val data = json.optJSONObject("data") ?: throw ForumException(0, null)
        return parseDiscussion(data, ResourceIndex(json.optJSONArray("included")))
    }

    fun posts(
        base: String,
        token: String?,
        discussionId: String,
        viewerId: String? = null
    ): ForumPage<ForumPost> {
        val params = ArrayList<Pair<String, String>>()
        params.add("filter[discussion]" to discussionId)
        params.add("sort" to "number")
        // Flarum 1.x only exposes likes as a relationship, so both the id of
        // the signed-in user and this include are needed to resolve "isLiked".
        // `user` is requested too: passing any include replaces Flarum's
        // default includes, and without it every post lost its author name
        // and avatar ("论坛用户").
        params.add("include" to "user,likes")
        params.add("page[limit]" to PAGE_LIMIT.toString())
        params.add("page[offset]" to "0")
        val json = requestJson(
            "GET",
            buildUrl(base, "/api/posts", params),
            token,
            null
        )
        return parsePostPage(base, json, viewerId)
    }

    fun postsPage(
        base: String,
        token: String?,
        url: String,
        viewerId: String? = null
    ): ForumPage<ForumPost> {
        // Flarum keeps `include=likes` in links.next, so the viewer id is the
        // only context the next page needs.
        val json = requestJson("GET", url, token, null)
        return parsePostPage(base, json, viewerId)
    }

    fun tags(base: String, token: String?): List<ForumTag> {
        val json = requestJson("GET", apiUrl(base, "/tags"), token, null)
        val data = json.optJSONArray("data") ?: return emptyList()
        val result = ArrayList<ForumTag>()
        for (i in 0 until data.length()) {
            val obj = data.optJSONObject(i) ?: continue
            result.add(parseTag(obj))
        }
        return result
    }

    // ── authentication / user ─────────────────────────────────────────────

    fun login(base: String, identification: String, password: String): LoginResult {
        val payload = JSONObject()
            .put("identification", identification)
            .put("password", password)
            .put("remember", true)
        val json = requestJson(
            "POST",
            apiUrl(base, "/token"),
            null,
            payload.toString()
        )
        val token = str(json, "token")
        if (token.isBlank()) throw ForumException(401, null)
        val userId = json.optInt("userId", 0).takeIf { it > 0 }?.toString()
        return LoginResult(token, userId)
    }

    /** Returns the signed-in user, or null when the endpoint is not readable. */
    fun user(base: String, token: String, userId: String): ForumUser? {
        return try {
            val json = requestJson(
                "GET",
                apiUrl(base, "/users/${Uri.encode(userId)}"),
                token,
                null
            )
            val data = json.optJSONObject("data") ?: return null
            parseUser(data)
        } catch (e: ForumException) {
            if (e.status in 400..499) null else throw e
        }
    }

    /**
     * Reads a public forum profile, including group badges.
     *
     * Flarum returns the group resources in `included`; unknown ids are simply
     * skipped so a changed extension cannot break the screen.
     */
    fun profile(base: String, token: String?, userId: String): ForumUserProfile {
        val json = requestJson(
            "GET",
            apiUrl(base, "/users/${Uri.encode(userId)}"),
            token,
            null
        )
        val data = json.optJSONObject("data") ?: throw ForumException(0, null)
        return parseProfile(data, ResourceIndex(json.optJSONArray("included")))
    }

    // ── writes ────────────────────────────────────────────────────────────

    fun createDiscussion(
        base: String,
        token: String,
        title: String,
        content: String,
        tagIds: List<String>
    ): String {
        val attributes = JSONObject()
            .put("title", title)
            .put("content", content)
        val data = JSONObject()
            .put("type", "discussions")
            .put("attributes", attributes)
        if (tagIds.isNotEmpty()) {
            val tags = JSONArray()
            tagIds.forEach { id ->
                tags.put(JSONObject().put("type", "tags").put("id", id))
            }
            data.put(
                "relationships",
                JSONObject().put("tags", JSONObject().put("data", tags))
            )
        }
        val body = JSONObject().put("data", data).toString()
        val json = requestJson("POST", apiUrl(base, "/discussions"), token, body)
        val id = str(json.optJSONObject("data"), "id")
        if (id.isBlank()) throw ForumException(0, null)
        return id
    }

    fun createPost(
        base: String,
        token: String,
        discussionId: String,
        content: String
    ): String {
        val data = JSONObject()
            .put("type", "posts")
            .put("attributes", JSONObject().put("content", content))
            .put(
                "relationships",
                JSONObject().put(
                    "discussion",
                    JSONObject().put(
                        "data",
                        JSONObject().put("type", "discussions").put("id", discussionId)
                    )
                )
            )
        val body = JSONObject().put("data", data).toString()
        val json = requestJson("POST", apiUrl(base, "/posts"), token, body)
        val id = str(json.optJSONObject("data"), "id")
        if (id.isBlank()) throw ForumException(0, null)
        return id
    }

    /** Edits a post's Markdown content via Flarum's PATCH endpoint. */
    fun editPost(base: String, token: String, postId: String, content: String) {
        val data = JSONObject()
            .put("type", "posts")
            .put("id", postId)
            .put("attributes", JSONObject().put("content", content))
        requestUnit(
            "POST",
            apiUrl(base, "/posts/${Uri.encode(postId)}"),
            token,
            JSONObject().put("data", data).toString(),
            overrideMethod = "PATCH"
        )
    }

    /** Deletes a post. Flarum answers 204 on success. */
    fun deletePost(base: String, token: String, postId: String) {
        requestUnit(
            "POST",
            apiUrl(base, "/posts/${Uri.encode(postId)}"),
            token,
            null,
            overrideMethod = "DELETE"
        )
    }

    /**
     * Likes or unlikes a post.
     *
     * Flarum 1.x has no `/posts/{id}/likes` endpoint: the likes extension
     * writes through a normal post update. The `isLiked` attribute is only
     * returned by 2.x, but the write shape is the same on both lines.
     */
    fun setLiked(base: String, token: String, postId: String, liked: Boolean) {
        val data = JSONObject()
            .put("type", "posts")
            .put("id", postId)
            .put("attributes", JSONObject().put("isLiked", liked))
        requestUnit(
            "POST",
            apiUrl(base, "/posts/${Uri.encode(postId)}"),
            token,
            JSONObject().put("data", data).toString(),
            overrideMethod = "PATCH"
        )
    }

    /** Reports a post through the Flarum flags extension. */
    fun reportPost(base: String, token: String, postId: String, reason: String) {
        val data = JSONObject()
            .put("type", "flags")
            .put(
                "attributes",
                JSONObject().put("reason", reason.trim().ifBlank { DEFAULT_FLAG_REASON })
            )
        requestUnit(
            "POST",
            apiUrl(base, "/posts/${Uri.encode(postId)}/flag"),
            token,
            JSONObject().put("data", data).toString()
        )
    }

    /** Withdraws the caller's report of a post. */
    fun unreportPost(base: String, token: String, postId: String) {
        requestUnit(
            "POST",
            apiUrl(base, "/posts/${Uri.encode(postId)}/flag"),
            token,
            null,
            overrideMethod = "DELETE"
        )
    }

    /** Searches users for a private-message recipient. */
    fun users(base: String, token: String, query: String): List<ForumUser> {
        if (query.isBlank()) return emptyList()
        val params = ArrayList<Pair<String, String>>()
        params.add("filter[q]" to query.trim())
        params.add("page[limit]" to "20")
        val json = requestJson(
            "GET",
            buildUrl(base, "/api/users", params),
            token,
            null
        )
        val data = json.optJSONArray("data") ?: return emptyList()
        val result = ArrayList<ForumUser>()
        for (i in 0 until data.length()) {
            val obj = data.optJSONObject(i) ?: continue
            result.add(parseUser(obj))
        }
        return result
    }

    /**
     * Starts a private discussion (Byōbu) with [recipientIds].
     *
     * Byōbu reads the `recipientUsers` relationship on the created discussion;
     * the title/content payload is the same as a normal discussion.
     */
    fun createPrivateDiscussion(
        base: String,
        token: String,
        title: String,
        content: String,
        recipientIds: List<String>
    ): String {
        val recipients = JSONArray()
        recipientIds.forEach { id ->
            recipients.put(JSONObject().put("type", "users").put("id", id))
        }
        val data = JSONObject()
            .put("type", "discussions")
            .put("attributes", JSONObject().put("title", title).put("content", content))
            .put(
                "relationships",
                JSONObject().put(
                    "recipientUsers",
                    JSONObject().put("data", recipients)
                )
            )
        val json = requestJson(
            "POST",
            apiUrl(base, "/discussions"),
            token,
            JSONObject().put("data", data).toString()
        )
        val id = str(json.optJSONObject("data"), "id")
        if (id.isBlank()) throw ForumException(0, null)
        return id
    }

    // ── notifications ─────────────────────────────────────────────────────

    fun notifications(base: String, token: String): ForumPage<ForumNotification> {
        val params = ArrayList<Pair<String, String>>()
        params.add("page[limit]" to PAGE_LIMIT.toString())
        params.add("page[offset]" to "0")
        val json = requestJson(
            "GET",
            buildUrl(base, "/api/notifications", params),
            token,
            null
        )
        return parseNotificationPage(base, json)
    }

    fun notificationsPage(
        base: String,
        token: String,
        url: String
    ): ForumPage<ForumNotification> {
        val json = requestJson("GET", url, token, null)
        return parseNotificationPage(base, json)
    }

    /** Marks every notification of the signed-in user as read. */
    fun markNotificationsRead(base: String, token: String) {
        requestUnit(
            "POST",
            apiUrl(base, "/notifications/read"),
            token,
            JSONObject().put("data", JSONObject().put("type", "notifications")).toString()
        )
    }

    // ── page parsing ──────────────────────────────────────────────────────

    private fun parseDiscussionPage(
        base: String,
        json: JSONObject
    ): ForumPage<ForumDiscussion> {
        val index = ResourceIndex(json.optJSONArray("included"))
        val data = json.optJSONArray("data")
        val items = ArrayList<ForumDiscussion>()
        if (data != null) {
            for (i in 0 until data.length()) {
                val obj = data.optJSONObject(i) ?: continue
                items.add(parseDiscussion(obj, index))
            }
        }
        val links = json.optJSONObject("links")
        return ForumPage(items, safeNext(base, str(links, "next")))
    }

    private fun parsePostPage(
        base: String,
        json: JSONObject,
        viewerId: String?
    ): ForumPage<ForumPost> {
        val index = ResourceIndex(json.optJSONArray("included"))
        val data = json.optJSONArray("data")
        val items = ArrayList<ForumPost>()
        if (data != null) {
            for (i in 0 until data.length()) {
                val obj = data.optJSONObject(i) ?: continue
                items.add(parsePost(obj, index, viewerId))
            }
        }
        val links = json.optJSONObject("links")
        return ForumPage(items, safeNext(base, str(links, "next")))
    }

    private fun parseDiscussion(obj: JSONObject, index: ResourceIndex): ForumDiscussion {
        val attrs = obj.optJSONObject("attributes") ?: JSONObject()
        val author = index.get("users", relationshipId(obj, "user"))
            ?: index.get("users", relationshipId(obj, "lastPostedUser"))
        val authorAttrs = author?.optJSONObject("attributes")
        val firstPost = index.get("posts", relationshipId(obj, "firstPost"))
        val firstPostAttrs = firstPost?.optJSONObject("attributes")

        val tags = relationshipIds(obj, "tags").mapNotNull { tagId ->
            index.get("tags", tagId)?.let { parseTag(it) }
        }

        val id = str(obj, "id")
        val createdAt = str(attrs, "createdAt")
        return ForumDiscussion(
            id = id,
            title = str(attrs, "title").ifBlank { "#$id" },
            authorName = userName(authorAttrs),
            authorAvatar = str(authorAttrs, "avatarUrl").takeIf { it.isNotBlank() },
            authorId = relationshipId(obj, "user")
                ?: relationshipId(obj, "lastPostedUser"),
            createdAt = createdAt,
            lastPostedAt = str(attrs, "lastPostedAt").ifBlank { createdAt },
            commentCount = attrs.optInt("commentCount", 1),
            tags = tags,
            excerpt = forumPlainText(str(firstPostAttrs, "contentHtml")),
            canReply = attrs.optBoolean("canReply", false),
            isSticky = attrs.optBoolean("isSticky", false),
            isLocked = attrs.optBoolean("isLocked", false),
            isPrivateDiscussion = attrs.optBoolean("isPrivateDiscussion", false),
            recipientUserIds = relationshipIds(obj, "recipientUsers")
        )
    }

    private fun parsePost(
        obj: JSONObject,
        index: ResourceIndex,
        viewerId: String?
    ): ForumPost {
        val attrs = obj.optJSONObject("attributes") ?: JSONObject()
        val author = index.get("users", relationshipId(obj, "user"))
        val authorAttrs = author?.optJSONObject("attributes")
        val event = attrs.optJSONObject("content")
        val editedAt = str(attrs, "editedAt")
        // Flarum 2.x returns `isLiked`; 1.x only lists the users who liked the
        // post under relationships.likes, so compare those ids with the
        // signed-in user instead.
        val isLiked = if (attrs.has("isLiked")) {
            attrs.optBoolean("isLiked", false)
        } else {
            !viewerId.isNullOrBlank() &&
                relationshipIds(obj, "likes").contains(viewerId)
        }
        return ForumPost(
            id = str(obj, "id"),
            number = attrs.optInt("number", 0),
            authorName = userName(authorAttrs),
            authorAvatar = str(authorAttrs, "avatarUrl").takeIf { it.isNotBlank() },
            authorId = relationshipId(obj, "user"),
            createdAt = str(attrs, "createdAt"),
            editedAt = editedAt.takeIf { it.isNotBlank() },
            contentType = str(attrs, "contentType").ifBlank { "comment" },
            contentHtml = str(attrs, "contentHtml"),
            eventTitle = str(event, "title").takeIf { it.isNotBlank() },
            isLiked = isLiked,
            canEdit = attrs.optBoolean("canEdit", false),
            canDelete = attrs.optBoolean("canDelete", false),
            canFlag = attrs.optBoolean("canFlag", false)
        )
    }

    private fun parseNotificationPage(
        base: String,
        json: JSONObject
    ): ForumPage<ForumNotification> {
        val index = ResourceIndex(json.optJSONArray("included"))
        val data = json.optJSONArray("data")
        val items = ArrayList<ForumNotification>()
        if (data != null) {
            for (i in 0 until data.length()) {
                val obj = data.optJSONObject(i) ?: continue
                items.add(parseNotification(obj, index))
            }
        }
        val next = str(json.optJSONObject("links"), "next")
        return ForumPage(items, safeNext(base, next))
    }

    private fun parseNotification(obj: JSONObject, index: ResourceIndex): ForumNotification {
        val attrs = obj.optJSONObject("attributes") ?: JSONObject()
        val subjectType = relationshipType(obj, "subject")
        val subjectId = relationshipId(obj, "subject")
        val discussionId = when (subjectType) {
            "discussions" -> subjectId
            "posts" -> index.get("posts", subjectId)
                ?.let { relationshipId(it, "discussion") }
            else -> null
        }
        val from = index.get("users", relationshipId(obj, "fromUser"))
        val fromAttrs = from?.optJSONObject("attributes")
        return ForumNotification(
            id = str(obj, "id"),
            contentType = str(attrs, "contentType"),
            content = str(attrs, "content"),
            createdAt = str(attrs, "createdAt"),
            isRead = attrs.optBoolean("isRead", false),
            discussionId = discussionId,
            fromName = userName(fromAttrs),
            fromAvatar = str(fromAttrs, "avatarUrl").takeIf { it.isNotBlank() }
        )
    }

    private fun parseTag(obj: JSONObject): ForumTag {
        val attrs = obj.optJSONObject("attributes") ?: JSONObject()
        return ForumTag(
            id = str(obj, "id"),
            name = str(attrs, "name").ifBlank { str(attrs, "slug") },
            slug = str(attrs, "slug"),
            description = str(attrs, "description"),
            color = str(attrs, "color"),
            discussionCount = attrs.optInt("discussionCount", 0),
            position = if (attrs.isNull("position")) null else attrs.optInt("position", 0)
        )
    }

    private fun parseUser(obj: JSONObject): ForumUser {
        val attrs = obj.optJSONObject("attributes") ?: JSONObject()
        return ForumUser(
            id = str(obj, "id"),
            username = str(attrs, "username"),
            displayName = str(attrs, "displayName"),
            avatarUrl = str(attrs, "avatarUrl").takeIf { it.isNotBlank() }
        )
    }

    private fun parseProfile(obj: JSONObject, index: ResourceIndex): ForumUserProfile {
        val attrs = obj.optJSONObject("attributes") ?: JSONObject()
        val groups = relationshipIds(obj, "groups").mapNotNull { groupId ->
            index.get("groups", groupId)?.let { parseGroup(it) }
        }
        return ForumUserProfile(
            id = str(obj, "id"),
            username = str(attrs, "username"),
            displayName = str(attrs, "displayName"),
            avatarUrl = str(attrs, "avatarUrl").takeIf { it.isNotBlank() },
            bioHtml = str(attrs, "bio"),
            joinTime = str(attrs, "joinTime").takeIf { it.isNotBlank() },
            lastSeenAt = str(attrs, "lastSeenAt").takeIf { it.isNotBlank() },
            discussionCount = attrs.optInt("discussionCount", 0),
            commentCount = attrs.optInt("commentCount", 0),
            groups = groups
        )
    }

    private fun parseGroup(obj: JSONObject): ForumGroup {
        val attrs = obj.optJSONObject("attributes") ?: JSONObject()
        val name = str(attrs, "nameSingular").ifBlank {
            str(attrs, "namePlural").ifBlank { str(attrs, "name") }
        }
        return ForumGroup(
            id = str(obj, "id"),
            name = name,
            color = str(attrs, "color").takeIf { it.isNotBlank() },
            icon = str(attrs, "icon").takeIf { it.isNotBlank() }
        )
    }

    private fun userName(attrs: JSONObject?): String {
        val display = str(attrs, "displayName")
        return display.ifBlank { str(attrs, "username") }
    }

    // ── JSON:API helpers ──────────────────────────────────────────────────

    /** Merges the `included` array into a `type:id` lookup table. */
    private class ResourceIndex(included: JSONArray?) {
        private val resources = HashMap<String, JSONObject>()

        init {
            if (included != null) {
                for (i in 0 until included.length()) {
                    val obj = included.optJSONObject(i) ?: continue
                    resources["${str(obj, "type")}:${str(obj, "id")}"] = obj
                }
            }
        }

        fun get(type: String, id: String?): JSONObject? {
            if (id.isNullOrBlank()) return null
            return resources["$type:$id"]
        }
    }

    private fun relationshipId(obj: JSONObject, name: String): String? {
        val relationship = obj.optJSONObject("relationships")
            ?.optJSONObject(name)
            ?: return null
        val data = relationship.optJSONObject("data") ?: return null
        return str(data, "id").takeIf { it.isNotBlank() }
    }

    private fun relationshipType(obj: JSONObject, name: String): String {
        val relationship = obj.optJSONObject("relationships")
            ?.optJSONObject(name)
            ?: return ""
        val data = relationship.optJSONObject("data") ?: return ""
        return str(data, "type")
    }

    private fun relationshipIds(obj: JSONObject, name: String): List<String> {
        val relationship = obj.optJSONObject("relationships")
            ?.optJSONObject(name)
            ?: return emptyList()
        val data = relationship.optJSONArray("data") ?: return emptyList()
        val ids = ArrayList<String>()
        for (i in 0 until data.length()) {
            val item = data.optJSONObject(i) ?: continue
            str(item, "id").takeIf { it.isNotBlank() }?.let { ids.add(it) }
        }
        return ids
    }

    private fun str(obj: JSONObject?, key: String): String {
        if (obj == null || obj.isNull(key)) return ""
        return obj.optString(key, "")
    }

    // ── HTTP ──────────────────────────────────────────────────────────────

    private fun apiUrl(base: String, path: String): String {
        val root = InstanceConfigRepository.normalizeForumUrl(base) ?: base.trimEnd('/')
        return root + "/api" + path
    }

    private fun buildUrl(
        base: String,
        path: String,
        params: List<Pair<String, String>>
    ): String {
        val root = InstanceConfigRepository.normalizeForumUrl(base) ?: base.trimEnd('/')
        val builder = Uri.parse(root + path).buildUpon()
        params.forEach { builder.appendQueryParameter(it.first, it.second) }
        return builder.build().toString()
    }

    /**
     * Accepts `links.next` only when it points inside the configured forum.
     * This keeps the token from leaking if the API returns a foreign URL.
     */
    private fun safeNext(base: String, next: String): String? {
        if (next.isBlank()) return null
        val root = (InstanceConfigRepository.normalizeForumUrl(base) ?: base.trimEnd('/')) + "/"
        return next.takeIf { it.startsWith(root) }
    }

    private fun requestJson(
        method: String,
        url: String,
        token: String?,
        body: String?,
        overrideMethod: String? = null
    ): JSONObject {
        val text = request(method, url, token, body, overrideMethod)
        if (text.isBlank()) return JSONObject()
        return try {
            JSONObject(text)
        } catch (e: Exception) {
            AppLog.w(TAG, "Forum $method response was not valid JSON", e)
            throw ForumException(0, null)
        }
    }

    /** Runs a write whose response body is irrelevant (204 and similar). */
    private fun requestUnit(
        method: String,
        url: String,
        token: String?,
        body: String?,
        overrideMethod: String? = null
    ) {
        request(method, url, token, body, overrideMethod)
    }

    private fun request(
        method: String,
        url: String,
        token: String?,
        body: String?,
        overrideMethod: String? = null
    ): String {
        var connection: HttpURLConnection? = null
        return try {
            val http = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Accept", "application/vnd.api+json, application/json")
                if (!token.isNullOrBlank()) {
                    setRequestProperty("Authorization", "Token $token")
                }
                if (!overrideMethod.isNullOrBlank()) {
                    // Flarum sits on Symfony's HTTP layer, which honours this
                    // header for PATCH/DELETE sent as POST.
                    setRequestProperty("X-HTTP-Method-Override", overrideMethod)
                }
                if (body != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                }
            }
            connection = http

            if (body != null) {
                http.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }

            val status = http.responseCode
            val stream = if (status in 200..299) http.inputStream else http.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (status !in 200..299) {
                throw ForumException(status, errorDetail(text))
            }
            text
        } catch (e: ForumException) {
            throw e
        } catch (e: Exception) {
            // Never include the request body (it may contain a password or a
            // post draft) in the log.
            AppLog.w(TAG, "Forum $method request failed", e)
            throw ForumException(0, null)
        } finally {
            connection?.disconnect()
        }
    }

    private fun errorDetail(body: String): String? {
        return try {
            val errors = JSONObject(body).optJSONArray("errors") ?: return null
            val first = errors.optJSONObject(0) ?: return null
            val detail = str(first, "detail").ifBlank { str(first, "code") }
            detail.take(300).ifBlank { null }
        } catch (e: Exception) {
            null
        }
    }
}
