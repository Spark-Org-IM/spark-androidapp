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
        val credential = SiteAuthApi.credential(applicationContext) ?: return
        setBusy(true)
        showError(null)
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
                    showError(errorMessage(response))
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
        val credential = SiteAuthApi.credential(applicationContext) ?: return
        setBusy(true)
        showError(null)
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
                    showError(errorMessage(response))
                }
            }
        }
    }

    private fun disableTotp() {
        if (busy) return
        val password = binding.inputTwoFactorDisablePassword.text?.toString().orEmpty()
        if (password.isBlank()) {
            showError(R.string.two_factor_recovery_need_password)
            return
        }
        val credential = SiteAuthApi.credential(applicationContext) ?: return
        setBusy(true)
        showError(null)
        val base = baseUrl()
        executor.execute {
            val response = SiteAuthApi.totpDisable(base, credential, password, null)
            handler.post {
                if (isFinishing) return@post
                setBusy(false)
                if (response.status in 200..299) {
                    binding.inputTwoFactorDisablePassword.text = null
                    Toast.makeText(
                        this,
                        R.string.two_factor_disabled_success,
                        Toast.LENGTH_SHORT
                    ).show()
                    load()
                } else {
                    showError(errorMessage(response))
                }
            }
        }
    }

    private fun regenerateRecovery() {
        if (busy) return
        val password = binding.inputTwoFactorSudoPassword.text?.toString().orEmpty()
        if (password.isBlank()) {
            showError(R.string.two_factor_recovery_need_password)
            return
        }
        val credential = SiteAuthApi.credential(applicationContext) ?: return
        setBusy(true)
        showError(null)
        val base = baseUrl()
        executor.execute {
            val sudo = SiteAuthApi.sudoVerify(base, credential, password)
            if (sudo.status !in 200..299) {
                handler.post {
                    if (isFinishing) return@post
                    setBusy(false)
                    showError(sudoMessage(sudo))
                }
                return@execute
            }
            val response = SiteAuthApi.recoveryRegenerate(base, credential)
            handler.post {
                if (isFinishing) return@post
                setBusy(false)
                binding.inputTwoFactorSudoPassword.text = null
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
                    showError(errorMessage(response))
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

    private fun sudoMessage(response: SiteAuthApi.Response): Int = when {
        response.status == HttpURLConnection.HTTP_NOT_FOUND -> R.string.two_factor_unsupported
        response.status == HttpURLConnection.HTTP_UNAUTHORIZED ||
            response.status == HttpURLConnection.HTTP_FORBIDDEN ->
            R.string.two_factor_sudo_failed
        else -> R.string.two_factor_sudo_failed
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

    private fun showError(messageRes: Int?) {
        binding.textTwoFactorError.visibility =
            if (messageRes == null) View.GONE else View.VISIBLE
        if (messageRes != null) binding.textTwoFactorError.setText(messageRes)
    }

    private fun baseUrl(): String =
        HomeUrlRepository.getHomeUrl(applicationContext).trimEnd('/')

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        executor.shutdownNow()
    }
}
