package org.sparkorg.sparkorg.ui.account

import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject
import org.sparkorg.sparkorg.R
import org.sparkorg.sparkorg.data.HomeUrlRepository
import org.sparkorg.sparkorg.data.SiteAuthApi
import java.util.concurrent.Executors

/**
 * Confirms identity for a sudo-protected self-service write.
 *
 * Since server 0.13.0 a sensitive account write (minting a personal token,
 * enabling TOTP, rotating recovery codes, ...) needs "sudo" points; a fresh
 * sign-in session is NOT elevated. Elevation is additive: every DISTINCT factor
 * the account verifies adds its value (password 1, TOTP/recovery 1, mailed code
 * 2), and some operations need 2 points.
 *
 * The dialog therefore asks for factors one at a time, re-reading
 * `/api/v2/me/sudo.json` after each success, until the requirement is met. Only
 * factors the app can actually complete are offered:
 *
 *  - the current password (only offered to an account with no second factor);
 *  - a TOTP / recovery code (when the account has an authenticator);
 *  - a mailed code (the app asks the server to send it).
 *
 * A passkey needs a browser WebAuthn assertion and GPG/OAuth need external
 * tools, so an account that can only use those is told to finish on the site.
 */
internal object SudoDialog {

    private val executor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())

    private enum class Factor { PASSWORD, TOTP, EMAIL }

    /**
     * Ensures [need] sudo points and then runs [onReady] on the main thread.
     * [onReady] runs exactly once — immediately when the credential is already
     * elevated, otherwise after the account confirms its factors.
     *
     * Must be called on the main thread.
     */
    fun ensure(activity: AppCompatActivity, need: Int, onReady: () -> Unit) {
        val credential = SiteAuthApi.credential(activity) ?: run {
            toast(activity, R.string.notice_center_sign_in_required)
            return
        }
        val base = HomeUrlRepository.getHomeUrl(activity).trimEnd('/')
        request(activity, base, credential, need.coerceAtLeast(1), HashSet(), onReady)
    }

    private fun request(
        activity: AppCompatActivity,
        base: String,
        credential: SiteAuthApi.Credential,
        need: Int,
        tried: MutableSet<Factor>,
        onReady: () -> Unit
    ) {
        executor.execute {
            val response = SiteAuthApi.sudoStatus(base, credential, need)
            val body = response.body
            if (response.status !in 200..299 || body == null) {
                fail(activity, R.string.sudo_dialog_failed)
                return@execute
            }
            if (!body.optBoolean("required", true)) {
                handler.post { if (!activity.isFinishing) onReady() }
                return@execute
            }

            val required = body.optInt("need", need).coerceAtLeast(1)
            val points = body.optInt("points", 0)
            val methods = stringList(body.optJSONArray("methods"))
            val methodPoints = body.optJSONObject("methodPoints")
            val factor = chooseFactor(methods, methodPoints, required - points, tried)

            handler.post {
                if (activity.isFinishing) return@post
                if (factor == null) {
                    toast(activity, R.string.sudo_dialog_use_web)
                    return@post
                }
                if (factor == Factor.EMAIL) {
                    sendMailedCode(activity, base, credential, required, tried, onReady)
                } else {
                    prompt(activity, base, credential, factor, "", required, tried, onReady)
                }
            }
        }
    }

    private fun sendMailedCode(
        activity: AppCompatActivity,
        base: String,
        credential: SiteAuthApi.Credential,
        need: Int,
        tried: MutableSet<Factor>,
        onReady: () -> Unit
    ) {
        executor.execute {
            val response = SiteAuthApi.sudoSendCode(base, credential)
            val email = response.body?.optString("email").orEmpty()
            val error = response.body?.optJSONObject("error")
                ?.optString("message")
                ?.takeIf { it.isNotBlank() }
            handler.post {
                if (activity.isFinishing) return@post
                if (response.status !in 200..299) {
                    toast(activity, error ?: activity.getString(R.string.sudo_dialog_failed))
                    return@post
                }
                prompt(activity, base, credential, Factor.EMAIL, email, need, tried, onReady)
            }
        }
    }

    /** Highest-value factor the app supports that has not been used yet. */
    private fun chooseFactor(
        methods: List<String>,
        methodPoints: JSONObject?,
        gap: Int,
        tried: Set<Factor>
    ): Factor? {
        if (gap <= 0) return null
        val candidates = ArrayList<Pair<Factor, Int>>()
        fun add(method: String, factor: Factor, default: Int) {
            if (method !in methods || factor in tried) return
            val points = methodPoints?.optInt(method, default) ?: default
            if (points > 0) candidates.add(factor to points)
        }
        add("password", Factor.PASSWORD, 1)
        add("email", Factor.EMAIL, 2)
        add("totp", Factor.TOTP, 1)
        // Prefer the CHEAPEST single factor that already reaches the gap, so a
        // 1-point policy does not turn into an unnecessary e-mail round-trip.
        val enough = candidates.filter { it.second >= gap }.minByOrNull { it.second }
        return (enough ?: candidates.maxByOrNull { it.second })?.first
    }

    private fun prompt(
        activity: AppCompatActivity,
        base: String,
        credential: SiteAuthApi.Credential,
        factor: Factor,
        email: String,
        need: Int,
        tried: MutableSet<Factor>,
        onReady: () -> Unit
    ) {
        val input = EditText(activity).apply {
            inputType = when (factor) {
                Factor.PASSWORD ->
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                else -> InputType.TYPE_CLASS_TEXT
            }
            hint = activity.getString(
                when (factor) {
                    Factor.PASSWORD -> R.string.sudo_dialog_password_hint
                    Factor.TOTP -> R.string.sudo_dialog_code_hint
                    Factor.EMAIL -> R.string.sudo_dialog_email_hint
                }
            )
            maxLines = 1
        }
        val message = when (factor) {
            Factor.PASSWORD -> activity.getString(R.string.sudo_dialog_password_message)
            Factor.TOTP -> activity.getString(R.string.sudo_dialog_code_message)
            Factor.EMAIL -> activity.getString(R.string.sudo_dialog_email_message, email)
        }
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.sudo_dialog_title)
            .setMessage(message)
            .setView(input)
            .setPositiveButton(R.string.sudo_dialog_confirm, null)
            .setNegativeButton(R.string.account_cancel, null)
            .create()
        dialog.setOnShowListener {
            val confirm = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            confirm.setOnClickListener {
                val value = input.text?.toString()?.trim().orEmpty()
                if (value.isEmpty()) return@setOnClickListener
                confirm.isEnabled = false
                executor.execute {
                    val response = when (factor) {
                        Factor.PASSWORD ->
                            SiteAuthApi.sudoVerify(base, credential, password = value)
                        Factor.TOTP ->
                            SiteAuthApi.sudoVerify(base, credential, code = value, method = "totp")
                        Factor.EMAIL ->
                            SiteAuthApi.sudoVerify(base, credential, code = value, method = "email")
                    }
                    handler.post {
                        if (activity.isFinishing) return@post
                        if (response.status in 200..299) {
                            dialog.dismiss()
                            tried.add(factor)
                            // Re-read the state: 2-point policies may still be short.
                            request(activity, base, credential, need, tried, onReady)
                        } else {
                            confirm.isEnabled = true
                            val message = response.body
                                ?.optJSONObject("error")
                                ?.optString("message")
                                ?.takeIf { it.isNotBlank() }
                            toast(
                                activity,
                                message ?: activity.getString(R.string.sudo_dialog_failed)
                            )
                        }
                    }
                }
            }
        }
        dialog.show()
    }

    private fun stringList(array: org.json.JSONArray?): List<String> {
        if (array == null) return emptyList()
        val out = ArrayList<String>(array.length())
        for (i in 0 until array.length()) {
            array.optString(i).takeIf { it.isNotBlank() }?.let { out.add(it) }
        }
        return out
    }

    private fun fail(activity: AppCompatActivity, messageRes: Int) {
        handler.post { if (!activity.isFinishing) toast(activity, messageRes) }
    }

    private fun toast(activity: AppCompatActivity, messageRes: Int) {
        Toast.makeText(activity, messageRes, Toast.LENGTH_SHORT).show()
    }

    private fun toast(activity: AppCompatActivity, message: String) {
        Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
    }
}
