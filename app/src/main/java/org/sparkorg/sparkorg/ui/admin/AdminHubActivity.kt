package org.sparkorg.sparkorg.ui.admin

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import org.sparkorg.sparkorg.R
import org.sparkorg.sparkorg.data.AccountRepository
import org.sparkorg.sparkorg.data.AppLanguageManager
import org.sparkorg.sparkorg.data.AppLog
import org.sparkorg.sparkorg.data.AppThemeManager
import org.sparkorg.sparkorg.data.ForumRepository
import org.sparkorg.sparkorg.databinding.ActivityAdminHubBinding

/**
 * Management menu.
 *
 * The drawer's Manage entry opens this hub instead of jumping straight into
 * home-site content. Home management and forum moderation are implemented; the
 * status entry explains its planned scope without performing any request yet.
 *
 * [AdminActivity] still re-checks the live home profile before showing content,
 * so this menu does not need to duplicate that permission check.
 */
class AdminHubActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAdminHubBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Keep language and theme consistent with the rest of the app.
        AppLanguageManager.applyStoredLanguage(this)
        AppThemeManager.applyStoredTheme(this)
        AppLog.init(applicationContext)

        binding = ActivityAdminHubBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.toolbarAdminHub.setNavigationOnClickListener { finish() }

        binding.rowAdminHome.setOnClickListener {
            startActivity(Intent(this, AdminActivity::class.java))
        }
        binding.rowAdminForum.setOnClickListener {
            startActivity(Intent(this, AdminForumActivity::class.java))
        }
        binding.rowAdminStatus.setOnClickListener {
            showPlan(
                R.string.admin_hub_status_plan_title,
                R.string.admin_hub_status_plan_message
            )
        }

        // The drawer hides Manage when no account can manage anything; this
        // guards against a stale screen after an account switch. A forum-only
        // session is enough to reach discussion moderation.
        if (!AccountRepository.isSignedIn(applicationContext, "home") &&
            !ForumRepository.isSignedIn(applicationContext)
        ) {
            Toast.makeText(
                this,
                R.string.admin_sign_in_required,
                Toast.LENGTH_LONG
            ).show()
            finish()
        }
    }

    /** Explains a not-yet-implemented management area. */
    private fun showPlan(titleRes: Int, messageRes: Int) {
        AlertDialog.Builder(this)
            .setTitle(titleRes)
            .setMessage(messageRes)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }
}
