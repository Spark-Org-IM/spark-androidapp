package org.sparkorg.sparkorg.ui.account

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject
import org.sparkorg.sparkorg.R
import org.sparkorg.sparkorg.data.AppLanguageManager
import org.sparkorg.sparkorg.data.AppLog
import org.sparkorg.sparkorg.data.AppThemeManager
import org.sparkorg.sparkorg.data.HomeUrlRepository
import org.sparkorg.sparkorg.data.SiteAuthApi
import org.sparkorg.sparkorg.databinding.ActivityProfileEditBinding
import org.sparkorg.sparkorg.util.applyEdgeToEdge
import java.net.HttpURLConnection
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Edits the signed-in user's display name, password and profile visibility.
 *
 * Fields the server does not expose are simply left untouched; a 404 on the
 * update endpoint shows a readable message instead of crashing.
 */
class ProfileEditActivity : AppCompatActivity() {

    private lateinit var binding: ActivityProfileEditBinding
    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLanguageManager.applyStoredLanguage(this)
        AppThemeManager.applyStoredTheme(this)
        AppLog.init(applicationContext)

        binding = ActivityProfileEditBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyEdgeToEdge(binding.root)

        setSupportActionBar(binding.toolbarProfileEdit)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        binding.toolbarProfileEdit.setNavigationOnClickListener { finish() }

        binding.buttonProfileSave.setOnClickListener { save() }
        load()
    }

    private fun load() {
        val credential = SiteAuthApi.credential(applicationContext)
        if (credential == null) {
            binding.textProfileStatus.setText(R.string.notice_center_sign_in_required)
            binding.buttonProfileSave.isEnabled = false
            return
        }
        val base = baseUrl()
        executor.execute {
            val response = SiteAuthApi.getAuthorized(base, "/api/v2/me.json", credential)
            handler.post {
                if (isFinishing) return@post
                binding.textProfileStatus.visibility = View.GONE
                val user = response.body?.optJSONObject("user")
                if (response.status != HttpURLConnection.HTTP_OK || user == null) {
                    showError(R.string.profile_edit_failed)
                    return@post
                }
                binding.inputProfileDisplayName.setText(user.optString("display_name"))
                // Since server 0.10.1 `visibility` is an OBJECT with three
                // independent booleans; a missing key means visible (the API's
                // default-visible rule). Reading it as a string used to leave
                // the form on the wrong mode and made every save fail.
                val visibility = user.optJSONObject("visibility")
                binding.checkProfileSearchable.isChecked =
                    visibility?.optBoolean("searchable", true) ?: true
                binding.checkProfileProfile.isChecked =
                    visibility?.optBoolean("profile", true) ?: true
                binding.checkProfileEmail.isChecked =
                    visibility?.optBoolean("email", true) ?: true
            }
        }
    }

    private fun save() {
        val credential = SiteAuthApi.credential(applicationContext) ?: run {
            showError(R.string.notice_center_sign_in_required)
            return
        }
        val displayName = binding.inputProfileDisplayName.text?.toString()?.trim().orEmpty()
        val currentPassword = binding.inputProfileCurrentPassword.text?.toString().orEmpty()
        val newPassword = binding.inputProfileNewPassword.text?.toString().orEmpty()

        if (newPassword.isNotBlank() && currentPassword.isBlank()) {
            showError(R.string.profile_edit_need_current_password)
            return
        }

        val visibility = JSONObject().apply {
            put("searchable", binding.checkProfileSearchable.isChecked)
            put("profile", binding.checkProfileProfile.isChecked)
            put("email", binding.checkProfileEmail.isChecked)
        }

        setBusy(true)
        showError(null)
        val base = baseUrl()
        executor.execute {
            val response = SiteAuthApi.updateMe(
                base,
                credential,
                displayName = displayName,
                currentPassword = currentPassword.takeIf { newPassword.isNotBlank() },
                newPassword = newPassword.takeIf { it.isNotBlank() },
                visibility = visibility
            )
            handler.post {
                if (isFinishing) return@post
                setBusy(false)
                if (response.status in 200..299) {
                    binding.inputProfileCurrentPassword.text = null
                    binding.inputProfileNewPassword.text = null
                    Toast.makeText(
                        this,
                        R.string.profile_edit_saved,
                        Toast.LENGTH_SHORT
                    ).show()
                    finish()
                } else {
                    showError(errorMessage(response))
                }
            }
        }
    }

    private fun errorMessage(response: SiteAuthApi.Response): Int = when {
        response.status == HttpURLConnection.HTTP_NOT_FOUND -> R.string.account_manage_unsupported
        response.status == HttpURLConnection.HTTP_UNAUTHORIZED ->
            R.string.notice_center_sign_in_required
        else -> R.string.profile_edit_failed
    }

    private fun setBusy(value: Boolean) {
        binding.buttonProfileSave.isEnabled = !value
        binding.inputProfileDisplayName.isEnabled = !value
        binding.inputProfileCurrentPassword.isEnabled = !value
        binding.inputProfileNewPassword.isEnabled = !value
        binding.progressProfile.visibility = if (value) View.VISIBLE else View.GONE
    }

    private fun showError(messageRes: Int?) {
        binding.textProfileError.visibility =
            if (messageRes == null) View.GONE else View.VISIBLE
        if (messageRes != null) binding.textProfileError.setText(messageRes)
    }

    private fun baseUrl(): String =
        HomeUrlRepository.getHomeUrl(applicationContext).trimEnd('/')

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        executor.shutdownNow()
    }
}
