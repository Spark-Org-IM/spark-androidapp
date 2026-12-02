package org.sparkorg.sparkorg.data

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Synchronizes the main and forum addresses from the static sync source.
 *
 * The source (default: `spark-org-im.github.io/api/services.json`) returns
 * either JSON with `home_domain` + `services.FORUM`, or a plain-text home
 * domain (the `home.txt` / `domain.txt` endpoints).
 *
 * Automatic updates never fill the user's blank input fields; they update the
 * cached `autoMainUrl` / `autoForumUrl` only. If an account is signed in and
 * the effective main address changes, the old credential is probed against the
 * new address first:
 *
 *  - accepted  → apply the new address and keep the session;
 *  - rejected  → revoke on the old server, clear the local session, apply;
 *  - unreachable → keep the old address/session and retry on the next sync.
 *
 * The forum token is deliberately independent of the main-site account. When
 * the effective forum address changes, the local forum token is cleared
 * because it belongs to the old forum server.
 *
 * Manual address changes made on the instance page are handled by the page's
 * own conflict flow and never sign out here.
 *
 * Blocking; call from a background thread.
 */
internal object InstanceSyncService {

    private const val TAG = "InstanceSync"

    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 10_000

    /** Result of one sync attempt. */
    data class Outcome(
        val success: Boolean,
        val mainUrl: String,
        val forumUrl: String,
        val mainChanged: Boolean,
        val forumChanged: Boolean,
        val mainHeld: Boolean,
        val signedOutAccounts: List<String>,
        val messages: List<String>
    )

    private data class Parsed(val home: String?, val forum: String?)

    private enum class CredentialCheck { VALID, INVALID, UNREACHABLE }

    /** Fetches the source and applies whatever can be applied safely. */
    fun sync(context: Context): Outcome {
        val messages = ArrayList<String>()
        val signedOut = ArrayList<String>()
        val oldMain = InstanceConfigRepository.effectiveMain(context)
        val oldForum = InstanceConfigRepository.effectiveForum(context)

        val parsed = try {
            fetch(InstanceConfigRepository.syncUrl(context))
        } catch (e: Exception) {
            AppLog.w(TAG, "Sync request failed", e)
            null
        }
        if (parsed == null) {
            messages.add("Sync source unreachable or malformed.")
            return Outcome(
                success = false,
                mainUrl = oldMain,
                forumUrl = oldForum,
                mainChanged = false,
                forumChanged = false,
                mainHeld = false,
                signedOutAccounts = signedOut,
                messages = messages
            )
        }

        var mainHeld = false

        // ── Main business server ──────────────────────────────────────────
        parsed.home?.let { home ->
            if (InstanceConfigRepository.mainOverride(context) != null) {
                // Manual value wins; only refresh the fallback cache.
                InstanceConfigRepository.setAutoMain(context, home)
            } else if (home == oldMain || !AccountRepository.isSignedIn(context, "home")) {
                InstanceConfigRepository.setAutoMain(context, home)
            } else {
                when (checkMainCredential(context, home)) {
                    CredentialCheck.VALID -> {
                        InstanceConfigRepository.setAutoMain(context, home)
                        messages.add("Main server updated; existing login kept.")
                    }
                    CredentialCheck.INVALID -> {
                        revokeHomeOnOld(context, oldMain)
                        AccountRepository.clearSession(context, "home")
                        InstanceConfigRepository.setAutoMain(context, home)
                        signedOut.add("home")
                        messages.add("Main server updated; old login was signed out.")
                    }
                    CredentialCheck.UNREACHABLE -> {
                        mainHeld = true
                        messages.add("Main server update held: $home is unreachable.")
                    }
                }
            }
        }

        // ── Forum server ──────────────────────────────────────────────────
        // The forum token is separate from the main-site account, so the
        // automatic sync never probes or revokes it. It is cleared below if
        // the effective forum address actually changes.
        parsed.forum?.let { forum ->
            InstanceConfigRepository.setAutoForum(context, forum)
        }

        val newMain = InstanceConfigRepository.effectiveMain(context)
        val newForum = InstanceConfigRepository.effectiveForum(context)
        if (newMain != oldMain) {
            ContentCache.clearAll(context)
            messages.add("Content cache cleared for the new main server.")
        }
        if (newForum != oldForum) {
            ForumSessionStore.clear(context)
            messages.add("Forum server changed; local forum login was cleared.")
        }

        return Outcome(
            success = true,
            mainUrl = newMain,
            forumUrl = newForum,
            mainChanged = newMain != oldMain,
            forumChanged = newForum != oldForum,
            mainHeld = mainHeld,
            signedOutAccounts = signedOut,
            messages = messages
        )
    }

    // ── credential probes ─────────────────────────────────────────────────

    private fun checkMainCredential(context: Context, newBase: String): CredentialCheck {
        val token = SessionStore.getToken(context, "home")
            ?: return CredentialCheck.INVALID
        val personal = SiteWebLogin.PersonalToken.decode(token)
        val response = if (personal != null) {
            SiteAuthApi.meBearer(newBase, personal.token)
        } else {
            SiteAuthApi.me(newBase, token)
        }
        return when {
            response.status == HttpURLConnection.HTTP_OK -> CredentialCheck.VALID
            response.status == HttpURLConnection.HTTP_UNAUTHORIZED ||
                response.status == HttpURLConnection.HTTP_FORBIDDEN -> CredentialCheck.INVALID
            response.status == 0 || response.status in 500..599 -> CredentialCheck.UNREACHABLE
            else -> CredentialCheck.INVALID
        }
    }

    // ── old-server revocation ─────────────────────────────────────────────

    private fun revokeHomeOnOld(context: Context, oldBase: String) {
        val token = SessionStore.getToken(context, "home") ?: return
        val personal = SiteWebLogin.PersonalToken.decode(token)
        if (personal != null) {
            val id = personal.tokenId ?: return
            SiteAuthApi.revokePersonalToken(oldBase, personal.token, id)
        } else {
            SiteAuthApi.logout(oldBase, token)
        }
    }

    // ── source parsing ────────────────────────────────────────────────────

    private fun fetch(syncUrl: String): Parsed? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(syncUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Accept", "application/json, text/plain")
            }
            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                AppLog.w(TAG, "Sync source answered HTTP ${connection.responseCode}")
                return null
            }
            val body = connection.inputStream.bufferedReader().use { it.readText() }.trim()
            if (body.isEmpty()) null else parse(body)
        } catch (e: Exception) {
            AppLog.w(TAG, "Failed to fetch $syncUrl", e)
            null
        } finally {
            connection?.disconnect()
        }
    }

    /** Reads a JSON string, treating a missing or explicit null as blank. */
    private fun value(obj: JSONObject?, key: String): String {
        if (obj == null || !obj.has(key) || obj.isNull(key)) return ""
        return obj.optString(key, "")
    }

    private fun parse(body: String): Parsed? {
        if (!body.startsWith("{")) {
            // home.txt / domain.txt: one bare domain, no forum data.
            val home = InstanceConfigRepository.normalizeUrl(
                body.lineSequence().firstOrNull { it.isNotBlank() }
            )
            return home?.let { Parsed(it, null) }
        }

        return try {
            val json = JSONObject(body)
            val services = json.optJSONObject("services")
            val home = InstanceConfigRepository.normalizeUrl(
                value(json, "home_domain").ifBlank {
                    value(services, "HOME")
                }
            )
            val forum = InstanceConfigRepository.normalizeForumUrl(
                value(services, "FORUM")
            )
            if (home == null && forum == null) {
                null
            } else {
                Parsed(home, forum)
            }
        } catch (e: Exception) {
            AppLog.w(TAG, "Malformed sync source", e)
            null
        }
    }
}
