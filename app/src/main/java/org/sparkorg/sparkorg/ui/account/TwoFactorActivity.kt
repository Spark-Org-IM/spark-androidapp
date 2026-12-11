package org.sparkorg.sparkorg.ui.account

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.sparkorg.sparkorg.R
import org.sparkorg.sparkorg.data.AppLanguageManager
import org.sparkorg.sparkorg.data.AppLog
import org.sparkorg.sparkorg.data.AppThemeManager
import org.sparkorg.sparkorg.data.HomeUrlRepository
import org.sparkorg.sparkorg.data.SiteAuthApi
import org.sparkorg.sparkorg.databinding.ActivityTwoFactorBinding
import org.sparkorg.sparkorg.util.applyEdgeToEdge
import java.net.HttpURLConnection
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Two-factor status and self-service TOTP management.
 *
 * Status fields (`totp_enabled`, `twofa_login`) are shown as "not provided"
 * when the server omits them. The enable flow is start → show secret → verify
 * code → enable. Recovery-code regeneration first verifies the password
 * through `/api/v2/me/sudo/verify`.
 */
class TwoFactorActivity : AppCompatActivity() {

    private lateinit var binding: ActivityTwoFactorBinding
    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())

    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLanguageManager.applyStoredLanguage(this)
        AppThemeManager.applyStoredTheme(this)
        AppLog.init(applicationContext)

        binding = ActivityTwoFactorBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyEdgeToEdge(binding.root)

        setSupportActionBar(binding.toolbarTwoFactor)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        binding.toolbarTwoFactor.setNavigationOnClickListener { finish() }

        binding.buttonTwoFactorStart.setOnClickListener { startTotp() }
        binding.buttonTwoFactorConfirm.setOnClickListener { enableTotp() }
        binding.buttonTwoFactorDisable.setOnClickListener { disableTotp() }
        binding.buttonTwoFactorRecovery.setOnClickListener { regenerateRecovery() }

        load()
    }

    private fun load() {
        val credential = SiteAuthApi.credential(applicationContext)
        if (credential == null) {
            binding.textTwoFactorStatus.setText(R.string.notice_center_sign_in_required)
            setEnabled(false)
            return
        }
        val base = baseUrl()
        executor.execute {
            val response = SiteAuthApi.getAuthorized(base, "/api/v2/me.json", credential)
            handler.post {
                if (isFinishing) return@post
                val user = response.body?.optJSONObject("user")
                if (response.status != HttpURLConnection.HTTP_OK || user == null) {
                    binding.textTwoFactorStatus.setText(R.string.profile_edit_failed)
                    return@post
                }
                val totp = stateLabel(user, "totp_enabled")
                val twofa = stateLabel(user, "twofa_login")
                binding.textTwoFactorStatus.text = getString(
                    R.string.two_factor_status,
                    totp,
                    twofa
                )
            }
        }
    }

    private fun startTotp() {
        if (busy) return
        // First-time enrolment is a security-policy change (need_policy = 2),
        // so the server refuses a bare credential; confirm identity first.
        SudoDialog.ensure(this, need = 2) { startTotpNow() }
    }

    private fun startTotpNow() {
        if (busy) return
        val credential = SiteAuthApi.credential(applicationContext) ?: return
        setBusy(true)
        clearError()
        val base = baseUrl()
        executor.execute {
            val response = SiteAuthApi.totpStart(base, credential)
            handler.post {
                if (isFinishing) return@post
                setBusy(false)
                val body = response.body
                val secret = body?.optString("secret").orEmpty()
                if (response.status in 200..299 && secret.isNotBlank()) {
                    binding.groupTwoFactorEnable.visibility = View.VISIBLE
                    binding.textTwoFactorSecret.text = secret
                    val uri = body?.optString("otpauthUrl").orEmpty()
                    binding.textTwoFactorUri.text = uri
                    binding.textTwoFactorUri.visibility =
                        if (uri.isBlank()) View.GONE else View.VISIBLE
                    binding.inputTwoFactorCode.requestFocus()
                } else {
                    showErrorFor(response)
                }
            }
        }
    }

    private fun enableTotp() {
        if (busy) return
        val code = binding.inputTwoFactorCode.text?.toString()?.trim().orEmpty()
        if (code.isBlank()) {
            showError(R.string.two_factor_enable_failed)
            return
        }
        // Enabling is also a policy write (need_policy = 2). The authenticator
        // code is checked by /me/totp/enable itself, so only sudo is needed here.
        SudoDialog.ensure(this, need = 2) { enableTotpNow(code) }
    }

    private fun enableTotpNow(code: String) {
        if (busy) return
        val credential = SiteAuthApi.credential(applicationContext) ?: return
        setBusy(true)
        clearError()
        val base = baseUrl()
        executor.execute {
            val response = SiteAuthApi.totpEnable(base, credential, code)
            handler.post {
                if (isFinishing) return@post
                setBusy(false)
                if (response.status in 200..299) {
                    binding.groupTwoFactorEnable.visibility = View.GONE
                    binding.inputTwoFactorCode.text = null
                    Toast.makeText(
                        this,
                        R.string.two_factor_enabled_success,
                        Toast.LENGTH_SHORT
                    ).show()
                    load()
                } else {
                    showErrorFor(response)
                }
            }
        }
    }

    private fun disableTotp() {
        if (busy) return
        // Disabling is a policy write too. The old flow posted the password,
        // which the server only accepts while NOT elevated and only for a
        // password-only account — it can never work once TOTP is on. Elevate
        // with the account's own factor(s) and then disable without a payload.
        SudoDialog.ensure(this, need = 2) { disableTotpNow() }
    }

    private fun disableTotpNow() {
        if (busy) return
        val credential = SiteAuthApi.credential(applicationContext) ?: return
        setBusy(true)
        clearError()
        val base = baseUrl()
        executor.execute {
            val response = SiteAuthApi.totpDisable(base, credential, null, null)
            handler.post {
                if (isFinishing) return@post
                setBusy(false)
                if (response.status in 200..299) {
                    Toast.makeText(
                        this,
                        R.string.two_factor_disabled_success,
                        Toast.LENGTH_SHORT
                    ).show()
                    load()
                } else {
                    showErrorFor(response)
                }
            }
        }
    }

    private fun regenerateRecovery() {
        if (busy) return
        // Rotating recovery codes is a credential change: elevate first, then
        // rotate. A bare password no longer works once TOTP is enabled (the
        // server stops offering it as a sudo factor), so use the shared dialog.
        SudoDialog.ensure(this, need = 1) { regenerateRecoveryNow() }
    }

    private fun regenerateRecoveryNow() {
        if (busy) return
        val credential = SiteAuthApi.credential(applicationContext) ?: return
        setBusy(true)
        clearError()
        val base = baseUrl()
        executor.execute {
            val response = SiteAuthApi.recoveryRegenerate(base, credential)
            handler.post {
                if (isFinishing) return@post
                setBusy(false)
                if (response.status in 200..299) {
                    val codes = recoveryCodes(response.body)
                    if (codes.isEmpty()) {
                        showError(R.string.two_factor_recovery_failed)
                    } else {
                        binding.textTwoFactorRecoveryCodes.visibility = View.VISIBLE
                        binding.textTwoFactorRecoveryCodes.text = buildString {
                            append(getString(R.string.two_factor_recovery_success))
                            append('\n')
                            append(codes.joinToString("\n"))
                        }
                    }
                } else {
                    showErrorFor(response)
                }
            }
        }
    }

    private fun recoveryCodes(body: org.json.JSONObject?): List<String> {
        if (body == null) return emptyList()
        val array = body.optJSONArray("recovery_codes")
            ?: body.optJSONArray("codes")
            ?: body.optJSONArray("recoveryCodes")
        if (array != null) return stringList(array)
        val text = body.optString("codes").ifBlank { body.optString("recovery_codes") }
        return if (text.isBlank()) emptyList() else text.split(Regex("\\s+")).filter { it.isNotBlank() }
    }

    private fun stringList(array: JSONArray): List<String> {
        val result = ArrayList<String>(array.length())
        for (i in 0 until array.length()) {
            array.optString(i).takeIf { it.isNotBlank() }?.let { result.add(it) }
        }
        return result
    }

    private fun stateLabel(user: org.json.JSONObject, key: String): String {
        if (!user.has(key)) return getString(R.string.two_factor_unknown)
        return if (user.optBoolean(key, false)) {
            getString(R.string.two_factor_enabled)
        } else {
            getString(R.string.two_factor_disabled)
        }
    }

    private fun errorMessage(response: SiteAuthApi.Response): Int = when {
        response.status == HttpURLConnection.HTTP_NOT_FOUND -> R.string.two_factor_unsupported
        response.status == HttpURLConnection.HTTP_UNAUTHORIZED ->
            R.string.notice_center_sign_in_required
        else -> R.string.two_factor_enable_failed
    }

    /** Shows the server's own explanation when it provides one. */
    private fun showErrorFor(response: SiteAuthApi.Response) {
        val text = response.body
            ?.optJSONObject("error")
            ?.optString("message")
            ?.takeIf { it.isNotBlank() }
        if (text != null) showError(text) else showError(errorMessage(response))
    }

    private fun setBusy(value: Boolean) {
        busy = value
        binding.progressTwoFactor.visibility = if (value) View.VISIBLE else View.GONE
        setEnabled(!value)
    }

    private fun setEnabled(enabled: Boolean) {
        binding.buttonTwoFactorStart.isEnabled = enabled
        binding.buttonTwoFactorConfirm.isEnabled = enabled
        binding.buttonTwoFactorDisable.isEnabled = enabled
        binding.buttonTwoFactorRecovery.isEnabled = enabled
    }

    private fun clearError() {
        binding.textTwoFactorError.visibility = View.GONE
    }

    private fun showError(messageRes: Int) {
        binding.textTwoFactorError.visibility = View.VISIBLE
        binding.textTwoFactorError.setText(messageRes)
    }

    private fun showError(message: String) {
        binding.textTwoFactorError.visibility = View.VISIBLE
        binding.textTwoFactorError.text = message
    }

    private fun baseUrl(): String =
        HomeUrlRepository.getHomeUrl(applicationContext).trimEnd('/')

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        executor.shutdownNow()
    }
}
