package org.sparkorg.sparkorg.data

import android.content.Context
import org.json.JSONObject

/**
 * Reads the contact list and single contact items from the site JSON API.
 *
 * List endpoint:  /api/v1/{lang}/contact.json
 * Item endpoint:  /api/v1/{lang}/contact/{slug}.json
 */
object ContactRepository {

    private const val TAG = "ContactRepository"

    private const val PATH_CONTACT = "/api/v1/%s/contact.json"
    private const val PATH_CONTACT_ITEM = "/api/v1/%s/contact/%s.json"

    /** A single entry in the contact list. */
    data class ContactSummary(
        val slug: String,
        val name: String,
        val title: String
    )

    /** A named link (homepage / extra link) attached to a contact. */
    data class ContactLink(val name: String, val url: String)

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
        val pgpKey: String
    ) {
        /** Primary phone numbers first, then the extra ones. */
        val allTel: List<String> get() = tel + telExtra

        /** Primary e-mail addresses first, then the extra ones. */
        val allEmail: List<String> get() = email + emailExtra

        /** Primary homepages first, then the extra ones, then social profiles. */
        val allLinks: List<ContactLink> get() = homepage + homepageExtra + social
    }

    /**
     * Loads the contact list. Must run off the main thread.
     * Returns an empty list when the request fails.
     */
    fun loadContacts(context: Context): List<ContactSummary> {
        val lang = SiteApi.apiLanguage(context)
        val url = SiteApi.buildUrl(String.format(PATH_CONTACT, lang))
        val json = SiteApi.getJson(url) ?: return emptyList()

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
        AppLog.d(TAG, "Loaded ${result.size} contacts for $lang")
        return result
    }

    /**
     * Loads a single contact by slug. Must run off the main thread.
     * Returns null when the request fails.
     */
    fun loadContactDetail(context: Context, slug: String): ContactDetail? {
        val lang = SiteApi.apiLanguage(context)
        val url = SiteApi.buildUrl(String.format(PATH_CONTACT_ITEM, lang, slug))
        val json = SiteApi.getJson(url) ?: return null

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
            pgpKey = json.optString("pgpKey")
        )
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
}