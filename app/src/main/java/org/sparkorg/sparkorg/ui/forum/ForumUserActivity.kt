package org.sparkorg.sparkorg.ui.forum

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.method.LinkMovementMethod
import android.view.Gravity
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.text.HtmlCompat
import org.sparkorg.sparkorg.R
import org.sparkorg.sparkorg.data.AppLanguageManager
import org.sparkorg.sparkorg.data.AppLog
import org.sparkorg.sparkorg.data.AppThemeManager
import org.sparkorg.sparkorg.data.ForumException
import org.sparkorg.sparkorg.data.ForumTime
import org.sparkorg.sparkorg.data.ForumUserProfile
import org.sparkorg.sparkorg.data.ForumRepository
import org.sparkorg.sparkorg.data.ImageLoader
import org.sparkorg.sparkorg.databinding.ActivityForumUserBinding
import org.sparkorg.sparkorg.util.applyEdgeToEdge
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Public forum profile reached by tapping an author in a discussion.
 *
 * Flarum exposes bio, join/last-seen timestamps, post counters and group
 * badges on `/api/users/{id}`; no account fields are read. The screen is
 * read-only — profile editing and moderation stay on the web / in the
 * management app.
 */
class ForumUserActivity : AppCompatActivity() {

    private lateinit var binding: ActivityForumUserBinding
    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())

    private var userId: String = ""
    private var generation = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLanguageManager.applyStoredLanguage(this)
        AppThemeManager.applyStoredTheme(this)
        AppLog.init(applicationContext)

        binding = ActivityForumUserBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyEdgeToEdge(binding.root)

        setSupportActionBar(binding.toolbarForumUser)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        binding.toolbarForumUser.setNavigationOnClickListener { finish() }
        binding.buttonForumUserRetry.setOnClickListener { load() }

        userId = intent.getStringExtra(EXTRA_USER_ID).orEmpty()
        if (userId.isBlank()) {
            finish()
            return
        }
        load()
    }

    private fun load() {
        val current = ++generation
        binding.progressForumUser.visibility = View.VISIBLE
        binding.scrollForumUser.visibility = View.GONE
        binding.groupForumUserError.visibility = View.GONE

        executor.execute {
            val result = runCatching {
                ForumRepository.profile(applicationContext, userId)
            }
            handler.post {
                if (isFinishing || isDestroyed || current != generation) return@post
                binding.progressForumUser.visibility = View.GONE
                result.fold(
                    onSuccess = { profile ->
                        render(profile)
                        binding.scrollForumUser.visibility = View.VISIBLE
                    },
                    onFailure = { error ->
                        val message = when (error) {
                            is ForumException -> error.detail
                                ?: getString(R.string.forum_user_load_failed)
                            else -> getString(R.string.forum_user_load_failed)
                        }
                        binding.textForumUserError.text = message
                        binding.groupForumUserError.visibility = View.VISIBLE
                    }
                )
            }
        }
    }

    private fun render(profile: ForumUserProfile) {
        binding.textForumUserName.text = profile.label
        binding.textForumUserHandle.text =
            getString(R.string.forum_user_handle, profile.username)

        val avatar = profile.avatarUrl
        if (avatar.isNullOrBlank()) {
            ImageLoader.cancel(binding.imageForumUserAvatar)
            binding.imageForumUserAvatar.setImageResource(R.drawable.ic_account)
        } else {
            ImageLoader.load(
                binding.imageForumUserAvatar,
                avatar,
                R.drawable.ic_account
            )
        }

        val bio = profile.bioHtml.trim()
        if (bio.isBlank()) {
            binding.textForumUserBio.visibility = View.GONE
        } else {
            binding.textForumUserBio.text = HtmlCompat.fromHtml(
                bio,
                HtmlCompat.FROM_HTML_MODE_LEGACY
            )
            binding.textForumUserBio.movementMethod = LinkMovementMethod.getInstance()
            binding.textForumUserBio.visibility = View.VISIBLE
        }

        renderGroups(profile)

        val meta = ArrayList<String>()
        profile.joinTime?.let {
            meta.add(getString(R.string.forum_user_joined, ForumTime.format(it)))
        }
        profile.lastSeenAt?.let {
            meta.add(getString(R.string.forum_user_last_seen, ForumTime.format(it)))
        }
        meta.add(
            getString(
                R.string.forum_user_counts,
                profile.discussionCount,
                profile.commentCount
            )
        )
        binding.textForumUserMeta.text = meta.joinToString("\n")
    }

    /** One colored bullet per group; unknown colors fall back to the theme. */
    private fun renderGroups(profile: ForumUserProfile) {
        binding.containerForumUserGroups.removeAllViews()
        val fallback = binding.textForumUserMeta.currentTextColor
        for (group in profile.groups) {
            if (group.name.isBlank()) continue
            val color = group.color
                ?.let { runCatching { Color.parseColor(it) }.getOrNull() }
                ?: fallback
            binding.containerForumUserGroups.addView(TextView(this).apply {
                text = getString(R.string.forum_user_group, group.name)
                setTextColor(color)
                textSize = 13f
                gravity = Gravity.CENTER
                setPadding(0, 2, 0, 2)
            })
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        generation++
        handler.removeCallbacksAndMessages(null)
        executor.shutdownNow()
    }

    companion object {
        private const val EXTRA_USER_ID = "forum_user_id"

        fun intent(context: Context, userId: String): Intent =
            Intent(context, ForumUserActivity::class.java)
                .putExtra(EXTRA_USER_ID, userId)
    }
}
