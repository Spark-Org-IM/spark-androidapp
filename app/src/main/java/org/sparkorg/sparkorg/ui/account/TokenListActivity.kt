package org.sparkorg.sparkorg.ui.account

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
import org.json.JSONObject
import org.sparkorg.sparkorg.R
import org.sparkorg.sparkorg.data.AppLanguageManager
import org.sparkorg.sparkorg.data.AppLog
import org.sparkorg.sparkorg.data.AppThemeManager
import org.sparkorg.sparkorg.data.HomeUrlRepository
import org.sparkorg.sparkorg.data.SiteAuthApi
import org.sparkorg.sparkorg.data.SiteWebLogin
import org.sparkorg.sparkorg.data.TokenLabelRepository
import org.sparkorg.sparkorg.databinding.ActivityTokenListBinding
import org.sparkorg.sparkorg.util.applyEdgeToEdge
import java.net.HttpURLConnection
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Lists, creates and revokes the caller's personal tokens.
 *
 * A newly created token's plaintext is shown exactly once; the list only ever
 * carries metadata.
 */
class TokenListActivity : AppCompatActivity() {

    private lateinit var binding: ActivityTokenListBinding
    private val adapter = TokenAdapter { confirmRevoke(it) }
    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())

    private var loading = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLanguageManager.applyStoredLanguage(this)
        AppThemeManager.applyStoredTheme(this)
        AppLog.init(applicationContext)

        binding = ActivityTokenListBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyEdgeToEdge(binding.root)

        setSupportActionBar(binding.toolbarTokenList)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        binding.toolbarTokenList.setNavigationOnClickListener { finish() }

        binding.listTokens.layoutManager = LinearLayoutManager(this)
        binding.listTokens.adapter = adapter
        binding.buttonTokenCreate.setOnClickListener { showCreateDialog() }

        load()
    }

    private fun load() {
        if (loading) return
        val credential = SiteAuthApi.credential(applicationContext)
        if (credential == null) {
            binding.textTokenEmpty.visibility = View.VISIBLE
            binding.textTokenEmpty.setText(R.string.notice_center_sign_in_required)
            binding.buttonTokenCreate.isEnabled = false
            return
        }
        loading = true
        binding.progressTokens.visibility = View.VISIBLE
        val base = baseUrl()
        executor.execute {
            val response = SiteAuthApi.myTokens(base, credential)
            handler.post {
                if (isFinishing) return@post
                loading = false
                binding.progressTokens.visibility = View.GONE
                if (response.status !in 200..299) {
                    binding.textTokenEmpty.visibility = View.VISIBLE
                    binding.textTokenEmpty.setText(
                        if (response.status == HttpURLConnection.HTTP_NOT_FOUND) {
                            R.string.account_manage_unsupported
                        } else {
                            R.string.token_list_error
                        }
                    )
                    return@post
                }
                val tokens = parseTokens(response.body)
                adapter.submit(tokens)
                binding.textTokenEmpty.visibility =
                    if (tokens.isEmpty()) View.VISIBLE else View.GONE
                binding.textTokenEmpty.setText(R.string.token_list_empty)
            }
        }
    }

    private fun parseTokens(body: JSONObject?): List<PersonalTokenItem> {
        val array = body?.optJSONArray("tokens")
            ?: body?.optJSONArray("items")
            ?: return emptyList()
        val result = ArrayList<PersonalTokenItem>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val id = item.optLong("id", 0L)
            if (id <= 0L) continue
            val scopes = ArrayList<String>()
            item.optJSONArray("scopes")?.let { array ->
                for (j in 0 until array.length()) {
                    val scope = array.optString(j)
                    if (scope.isNotBlank()) scopes.add(scope)
                }
            }
            val expired = item.optBoolean("expired", false)
            val usable = if (item.has("usable")) {
                item.optBoolean("usable", !expired)
            } else {
                !expired && item.optString("revoked_at").let { it.isBlank() || it == "null" }
            }
            result.add(
                PersonalTokenItem(
                    id = id,
                    label = item.optString("label").ifBlank { item.optString("name") },
                    createdAt = item.optString("created_at")
                        .ifBlank { item.optString("createdAt") }
                        .takeIf { it.isNotBlank() },
                    lastUsedAt = item.optString("last_used_at")
                        .ifBlank { item.optString("lastUsedAt") }
                        .takeIf { it.isNotBlank() },
                    scopes = scopes,
                    expiresAt = item.optString("expires_at")
                        .ifBlank { item.optString("expiresAt") }
                        .takeIf { it.isNotBlank() && it != "null" },
                    expired = expired,
                    usable = usable
                )
            )
        }
        return result
    }

    private fun showCreateDialog() {
        val input = EditText(this).apply {
            hint = getString(R.string.token_list_create_hint)
            setText(TokenLabelRepository.effectiveLabel(applicationContext, ACCOUNT_HOME))
            setSelection(text.length)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.token_list_create)
            .setView(input)
            .setPositiveButton(R.string.token_list_create_confirm) { _, _ ->
                createToken(input.text?.toString().orEmpty().trim())
            }
            .setNegativeButton(R.string.account_cancel, null)
            .show()
    }

    private fun createToken(label: String) {
        val name = label.ifBlank {
            TokenLabelRepository.effectiveLabel(applicationContext, ACCOUNT_HOME)
        }
        // Minting a personal token is a sudo write since server 0.13.0; a fresh
        // sign-in session is not elevated, so confirm the account's factor
        // first and only then create the token.
        SudoDialog.ensure(this, need = 1) { createTokenNow(name) }
    }

    private fun createTokenNow(name: String) {
        val credential = SiteAuthApi.credential(applicationContext) ?: return
        binding.buttonTokenCreate.isEnabled = false
        val base = baseUrl()
        executor.execute {
            val response = SiteAuthApi.postAuthorized(
                base,
                "/api/v2/me/tokens",
                JSONObject().put("label", name),
                credential
            )
            handler.post {
                if (isFinishing) return@post
                binding.buttonTokenCreate.isEnabled = true
                if (response.status !in 200..299) {
                    val message = response.body
                        ?.optJSONObject("error")
                        ?.optString("message")
                        ?.takeIf { it.isNotBlank() }
                    Toast.makeText(
                        this,
                        message ?: getString(R.string.token_list_create_failed),
                        Toast.LENGTH_SHORT
                    ).show()
                    return@post
                }
                val plaintext = SiteWebLogin.PersonalToken.fromResponse(response.body)?.token
                    ?: response.body?.optString("token")?.takeIf { it.startsWith("spark_") }
                if (plaintext.isNullOrBlank()) {
                    Toast.makeText(
                        this,
                        R.string.token_list_create_failed,
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    showPlaintext(plaintext)
                    load()
                }
            }
        }
    }

    private fun showPlaintext(plaintext: String) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.token_list_created_once)
            .setMessage(plaintext)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun confirmRevoke(token: PersonalTokenItem) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.token_list_revoke_title)
            .setMessage(R.string.token_list_revoke_message)
            .setPositiveButton(R.string.token_list_revoke) { _, _ -> revoke(token) }
            .setNegativeButton(R.string.account_cancel, null)
            .show()
    }

    private fun revoke(token: PersonalTokenItem) {
        val credential = SiteAuthApi.credential(applicationContext) ?: return
        val base = baseUrl()
        executor.execute {
            val response = SiteAuthApi.revokeToken(base, credential, token.id)
            handler.post {
                if (isFinishing) return@post
                if (response.status in 200..299) {
                    Toast.makeText(this, R.string.token_list_revoked, Toast.LENGTH_SHORT).show()
                    load()
                } else {
                    Toast.makeText(
                        this,
                        R.string.token_list_revoke_failed,
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    private fun baseUrl(): String =
        HomeUrlRepository.getHomeUrl(applicationContext).trimEnd('/')

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        executor.shutdownNow()
    }

    private companion object {
        const val ACCOUNT_HOME = "home"
    }
}
