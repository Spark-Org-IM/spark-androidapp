package org.sparkorg.sparkorg.data

import android.content.Context
import java.security.MessageDigest

/**
 * Last successfully loaded drawer identity.
 *
 * The profile request still runs on every resume; the cached name and avatar
 * URL only fill the drawer until that request returns. Entries are keyed by a
 * hash of the current session token, so signing out or switching accounts
 * never shows the previous account's identity.
 *
 * Nothing here is secret: the display name and avatar URL are public profile
 * fields, so plain [android.content.SharedPreferences] is enough. The session
 * token itself is never written to this file.
 */
internal object ProfileCache {

    private const val PREFS_NAME = "spark_profile_cache"

    /** Cached drawer identity for one account. */
    data class Entry(val displayName: String, val avatarUrl: String?)

    fun load(context: Context, accountId: String): Entry? {
        val token = SessionStore.getToken(context, accountId) ?: return null
        val prefs = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getString(key(accountId, "hash"), null) != tokenHash(token)) return null
        val name = prefs.getString(key(accountId, "name"), null)
            ?.takeIf { it.isNotBlank() } ?: return null
        return Entry(name, prefs.getString(key(accountId, "avatar"), null))
    }

    fun save(context: Context, accountId: String, displayName: String, avatarUrl: String?) {
        val token = SessionStore.getToken(context, accountId) ?: return
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(key(accountId, "hash"), tokenHash(token))
            .putString(key(accountId, "name"), displayName)
            .putString(key(accountId, "avatar"), avatarUrl)
            .apply()
    }

    private fun key(accountId: String, field: String) = "profile_${accountId}_$field"

    /** Short, non-reversible fingerprint used to match the cache to a session. */
    private fun tokenHash(token: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(token.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(32)
}
