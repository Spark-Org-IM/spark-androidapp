package org.sparkorg.sparkorg.data

import android.content.Context
import org.json.JSONObject

/**
 * Reads the contact list and single contact items from the site's **v2** JSON API.
 *
 * List endpoint:  /api/v2/{lang}/contact.json
 * Item endpoint:  /api/v2/{lang}/contact/{slug}.json
 *
 * The list is paginated by the API; [SiteApi.getCollection] follows `hasMore`
 * and returns every entry. Every read is cached on disk through [ContentCache]:
 * callers can ask for a cached copy first (so the UI renders instantly) and
 * refresh in the background.
 */
object ContactRepository {

    private const val TAG = "ContactRepository"

    private const val PATH_CONTACT = "/api/v2/%s/contact.json"
    private const val PATH_CONTACT_ITEM = "/api/v2/%s/contact/%s.json"

    /** A single entry in the contact list. */
    data class ContactSummary(
        val slug: String,
        val name: String,
        val title: String
    )

    /** A named link (homepage / extra link) attached to a contact. */
    data class ContactLink(val name: String, val url: String)

    /**
     * The site account a contact is linked to ("账号为主", 2026-12-03).
     *
     * The web card shows this account's avatar and `@handle`; [avatarUrl] may
     * be a site-relative path, so callers resolve it against the base URL.
     */
    data class ContactUser(
        val name: String,
        val handle: String,
        val avatarUrl: String?
    )

    /** Full contact detail as returned by the item endpoint. */
    data class ContactDetail(
        val slug: String,
        val name: String,
        val title: String,
        val tel: List<String>,
        val telExtra: List<String>,
        val email: List<String>,
        val emailExtra: List<String>,
        val homepage: List<ContactLink>,
        val homepageExtra: List<ContactLink>,
        val social: List<ContactLink>,
        val pgpFingerprint: String,
        val pgpKey: String,
        /** Linked account, when the site returns one. */
        val user: ContactUser? = null
    ) {
        /** Primary phone numbers first, then the extra ones. */
        val allTel: List<String> get() = tel + telExtra

        /** Primary e-mail addresses first, then the extra ones. */
        val allEmail: List<String> get() = email + emailExtra

        /** Primary homepages first, then the extra ones, then social profiles. */
        val allLinks: List<ContactLink> get() = homepage + homepageExtra + social
    }

    /**
     * Loads the contact list from the network. Must run off the main thread.
     * On success the raw payload is cached. Returns an empty list on failure.
     */
    fun loadContacts(context: Context): List<ContactSummary> {
        return fetchContacts(context)?.let { parseContactList(it) } ?: emptyList()
    }

    /**
     * Returns the cached contact list while it is still fresh, without any
     * network access. Must run off the main thread. Returns null when there is
     * no cache, so callers can fall back to a loading indicator.
     */
    fun loadContactsCached(context: Context): List<ContactSummary>? {
        val json = ContentCache.load(context, ContentCache.KEY_CONTACT_LIST) ?: return null
        return parseContactList(json)
    }

    /**
     * Fetches the contact list from the API and refreshes the cache.
     * Returns null on failure so callers can keep showing cached data.
     */
    fun refreshContacts(context: Context): List<ContactSummary>? {
        val json = fetchContacts(context) ?: return null
        return parseContactList(json)
    }

    /** Performs the list request and caches a successful payload. */
    private fun fetchContacts(context: Context): JSONObject? {
        val lang = SiteApi.contentLanguage(context)
        val json = SiteApi.getCollection(context, String.format(PATH_CONTACT, lang))
            ?: return null
        ContentCache.put(context, ContentCache.KEY_CONTACT_LIST, json)
        return json
    }

    /** Maps a list payload to [ContactSummary] entries. */
    private fun parseContactList(json: JSONObject): List<ContactSummary> {
        val items = json.optJSONArray("items") ?: return emptyList()
        val result = ArrayList<ContactSummary>(items.length())
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            result.add(
                ContactSummary(
                    slug = item.optString("slug"),
                    name = item.optString("name"),
                    title = item.optString("title")
                )
            )
        }
        AppLog.d(TAG, "Parsed ${result.size} contacts")
        return result
    }

    /**
     * Loads a single contact from the network. Must run off the main thread.
     * The raw payload is cached, so the next open can render instantly.
     * Returns null when the request fails.
     */
    fun loadContactDetail(context: Context, slug: String): ContactDetail? {
        val lang = SiteApi.contentLanguage(context)
        val url = SiteApi.buildUrl(context, String.format(PATH_CONTACT_ITEM, lang, slug))
        val json = SiteApi.getJson(url) ?: return null
        ContentCache.put(context, ContentCache.KEY_CONTACT_ITEM + slug, json)
        return parseContactDetail(slug, json)
    }

    /**
     * Returns the cached contact detail while it is still fresh, without any
     * network access. Must run off the main thread. Returns null when there is
     * no cache, so callers can fall back to a loading indicator.
     */
    fun loadContactDetailCached(context: Context, slug: String): ContactDetail? {
        val json = ContentCache.load(context, ContentCache.KEY_CONTACT_ITEM + slug) ?: return null
        return parseContactDetail(slug, json)
    }

    /** Maps an item payload to a [ContactDetail]. */
    private fun parseContactDetail(slug: String, json: JSONObject): ContactDetail {
        return ContactDetail(
            slug = json.optString("slug", slug),
            name = json.optString("name"),
            title = json.optString("title"),
            tel = json.optJSONArray("tel").toStringList(),
            telExtra = json.optJSONArray("telExtra").toStringList(),
            email = json.optJSONArray("email").toStringList(),
            emailExtra = json.optJSONArray("emailExtra").toStringList(),
            homepage = json.optJSONArray("homepage").toLinkList(),
            homepageExtra = json.optJSONArray("homepageExtra").toLinkList(),
            social = json.optJSONArray("social").toLinkList(),
            pgpFingerprint = json.optString("pgpFingerprint"),
            pgpKey = json.optString("pgpKey"),
            user = parseContactUser(json.optJSONObject("user"))
        )
    }

    /** Maps the optional `user` object of a contact item. */
    private fun parseContactUser(json: JSONObject?): ContactUser? {
        if (json == null) return null
        val name = json.optString("name")
        val handle = json.optString("handle")
        val avatar = json.optString("avatar").takeIf { it.isNotBlank() }
        if (name.isBlank() && handle.isBlank() && avatar == null) return null
        return ContactUser(name = name, handle = handle, avatarUrl = avatar)
    }

    /** Parses a plain string array, dropping blank entries. */
    private fun org.json.JSONArray?.toStringList(): List<String> {
        if (this == null) return emptyList()
        val result = ArrayList<String>(length())
        for (i in 0 until length()) {
            val value = optString(i)
            if (value.isNotBlank()) result.add(value)
        }
        return result
    }

    /** Parses a link array; entries without a URL are skipped. */
    private fun org.json.JSONArray?.toLinkList(): List<ContactLink> {
        if (this == null) return emptyList()
        val result = ArrayList<ContactLink>(length())
        for (i in 0 until length()) {
            val item: JSONObject = optJSONObject(i) ?: continue
            val url = item.optString("url")
            if (url.isNotBlank()) {
                result.add(ContactLink(item.optString("name"), url))
            }
        }
        return result
    }

    /* ── linked-account avatars ─────────────────────────────────────────── */

    /**
     * Avatars of the site accounts behind contact rows.
     *
     * The list endpoint does not carry the `user` object, so rows start with
     * the letter fallback and this cache fills in the real picture after a
     * detail request. Only successful results are stored: a contact without a
     * linked account (or without an avatar) is retried on the next visit
     * instead of being remembered as "no avatar" forever.
     */
    private const val AVATAR_PREFS = "spark_contact_avatars"

    private fun avatarPrefs(context: Context) =
        context.applicationContext.getSharedPreferences(AVATAR_PREFS, Context.MODE_PRIVATE)

    /** Returns the last known absolute avatar URL for [slug], if cached. */
    fun cachedAvatar(context: Context, slug: String): String? {
        if (slug.isBlank()) return null
        val value = avatarPrefs(context).getString(slug, null)
            ?.takeIf { it.isNotBlank() }
            ?: return null
        // A custom instance address may have changed since the entry was
        // stored; an avatar on the previous host would 404, so treat it as
        // unknown and let the next detail request resolve it again.
        val base = HomeUrlRepository.getHomeUrl(context).trimEnd('/')
        return if (value.startsWith(base)) value else null
    }

    /**
     * Resolves the linked account's avatar for one contact. Runs off the main
     * thread.
     *
     * A cached item payload is consulted first: the list endpoint carries no
     * `user`, so this is the only way to learn the avatar, and reusing the
     * cached copy keeps a warm start from hitting the network once per row.
     * Only when there is no cached payload (first run, or a cached copy from
     * before the site started returning `user`) is the item endpoint called.
     */
    fun loadContactAvatar(context: Context, slug: String): String? {
        cachedAvatar(context, slug)?.let { return it }
        val cached = loadContactDetailCached(context, slug)?.user?.avatarUrl
        if (!cached.isNullOrBlank()) return rememberAvatar(context, slug, cached)
        val fresh = loadContactDetail(context, slug)?.user?.avatarUrl
        if (fresh.isNullOrBlank()) return null
        return rememberAvatar(context, slug, fresh)
    }

    /** Resolves a site-relative avatar path and stores it for the list rows. */
    private fun rememberAvatar(context: Context, slug: String, avatar: String): String {
        val absolute = SiteApi.toAbsoluteUrl(context, avatar)
        avatarPrefs(context).edit().putString(slug, absolute).apply()
        return absolute
    }
}