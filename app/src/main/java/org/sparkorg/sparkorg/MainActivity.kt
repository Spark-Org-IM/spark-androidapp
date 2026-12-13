package org.sparkorg.sparkorg

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Layout
import android.text.StaticLayout
import android.text.TextUtils
import android.view.View
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.ActionBarDrawerToggle
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.GravityCompat
import androidx.drawerlayout.widget.DrawerLayout
import androidx.navigation.NavController
import androidx.navigation.NavOptions
import androidx.navigation.findNavController
import androidx.navigation.ui.AppBarConfiguration
import androidx.navigation.ui.NavigationUI
import androidx.navigation.ui.setupActionBarWithNavController
import androidx.navigation.ui.setupWithNavController
import org.sparkorg.sparkorg.data.AccountProfile
import org.sparkorg.sparkorg.data.AccountRepository
import org.sparkorg.sparkorg.data.AppLanguageManager
import org.sparkorg.sparkorg.data.AppLog
import org.sparkorg.sparkorg.data.AppThemeManager
import org.sparkorg.sparkorg.data.ForumRepository
import org.sparkorg.sparkorg.data.HomeUrlRepository
import org.sparkorg.sparkorg.data.ImageLoader
import org.sparkorg.sparkorg.data.NoticeApi
import org.sparkorg.sparkorg.data.ProfileCache
import org.sparkorg.sparkorg.databinding.ActivityMainBinding
import org.sparkorg.sparkorg.ui.forum.ForumMessagesActivity
import org.sparkorg.sparkorg.ui.forum.ForumNotificationsActivity
import org.sparkorg.sparkorg.ui.notices.NoticeCenterActivity
import org.sparkorg.sparkorg.util.applyEdgeToEdge
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var appBarConfiguration: AppBarConfiguration
    private lateinit var binding: ActivityMainBinding
    private lateinit var navController: NavController

    /** Background loader for the drawer's profile/avatar. */
    private val profileExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    /** Drops stale profile results when a newer refresh starts. */
    private var profileGeneration = 0

    /**
     * Drawer sections and their child destination ids, in display order.
     *
     * The drawer is split by function: the official site and the forum. The
     * section rows are plain menu items; MainActivity expands or collapses
     * them and persists the choice. Only one child is highlighted, and that
     * is moved by hand so hidden entries cannot steal the highlight.
     */
    private val drawerSections: Map<Int, IntArray> = linkedMapOf(
        R.id.nav_section_official to intArrayOf(
            R.id.nav_home,
            R.id.nav_news,
            R.id.nav_search,
            R.id.nav_contact,
            R.id.nav_notices
        ),
        R.id.nav_section_forum to intArrayOf(
            R.id.nav_forum,
            R.id.nav_forum_notifications,
            R.id.nav_forum_messages
        )
    )

    /** Sections currently expanded; their children are visible. */
    private val expandedSections = mutableSetOf<Int>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Apply the stored language before inflating any view.
        AppLanguageManager.applyStoredLanguage(this)

        // Apply the stored theme (light / dark / follow system) before the
        // first layout pass so the window never flashes the wrong background.
        AppThemeManager.applyStoredTheme(this)

        // Bind the context used by the logging gate before any log call.
        AppLog.init(applicationContext)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // DrawerLayout does not offset its children by its own padding, so the
        // content and the drawer are inset individually. The drawer layout
        // itself only paints the app surface behind the system bars.
        applyEdgeToEdge(binding.appBarMain.root, binding.drawerContent)

        setSupportActionBar(binding.appBarMain.toolbar)

        // Home button opens the resolved home URL (built-in default, or a
        // user-updated domain fetched from the API).
        binding.appBarMain.fab.setOnClickListener { view ->
            openUrl(HomeUrlRepository.getHomeUrl(this))
        }

        navController = findNavController(R.id.nav_host_fragment_content_main)

        // Top-level destinations: show drawer toggle instead of up arrow.
        appBarConfiguration = AppBarConfiguration(
            setOf(
                R.id.nav_home,
                R.id.nav_news,
                R.id.nav_contact,
                R.id.nav_forum,
                R.id.nav_search,
                R.id.nav_settings
            ),
            binding.drawerLayout
        )

        setupActionBarWithNavController(navController, appBarConfiguration)
        binding.navView.setupWithNavController(navController)

        // Paint the last known identity before the profile request starts, so
        // the drawer never shows an empty row after a cold start.
        showCachedDrawerIdentity()

        // Restore the section state before the first layout pass; a fresh
        // install starts with the section holding the current destination open.
        restoreDrawerSections()

        // The drawer menu carries the graph destinations. The user and
        // settings entries live in the custom bottom row so they stay pinned
        // to the bottom of the drawer.
        binding.navView.setNavigationItemSelectedListener { item ->
            if (drawerSections.containsKey(item.itemId)) {
                // NavigationView suspends its adapter while the click is being
                // dispatched, and only refreshes it afterwards when the clicked
                // row is checkable. These rows are not, so toggling inline
                // would change the menu while the adapter list stays stale and
                // the drawer keeps the old rows (blank gaps). Defer the toggle
                // until the dispatcher has released its suspension.
                val sectionId = item.itemId
                binding.navView.post {
                    if (!isFinishing && !isDestroyed) toggleDrawerSection(sectionId)
                }
                // Toggling must not navigate or close the drawer.
                return@setNavigationItemSelectedListener true
            }
            val handled = when (item.itemId) {
                R.id.nav_forum -> {
                    // Open a fresh forum list instead of restoring the state
                    // saved when the user left it (for example after posting a
                    // topic and backgrounding the app).
                    navigateForumFromDrawer()
                    true
                }
                R.id.nav_notices -> {
                    startActivity(Intent(this, NoticeCenterActivity::class.java))
                    true
                }
                R.id.nav_forum_notifications -> {
                    openForumScreen(ForumNotificationsActivity::class.java)
                    true
                }
                R.id.nav_forum_messages -> {
                    openForumScreen(ForumMessagesActivity::class.java)
                    true
                }
                else -> NavigationUI.onNavDestinationSelected(item, navController) ||
                    super.onOptionsItemSelected(item)
            }
            if (handled) {
                binding.drawerLayout.closeDrawer(GravityCompat.START)
            }
            handled
        }

        binding.drawerUser.setOnClickListener {
            binding.drawerLayout.closeDrawer(GravityCompat.START)
            startActivity(Intent(this, AccountActivity::class.java))
        }
        binding.drawerSettings.setOnClickListener {
            binding.drawerLayout.closeDrawer(GravityCompat.START)
            if (navController.currentDestination?.id != R.id.nav_settings) {
                navController.navigate(R.id.nav_settings)
            }
        }

        // The toggle owns the hamburger icon and keeps the drawer state in
        // sync with the navigation component. It is created before the
        // content of the drawer is wired so that the icon is correct on the
        // very first frame.
        val drawerToggle = ActionBarDrawerToggle(
            this,
            binding.drawerLayout,
            binding.appBarMain.toolbar,
            R.string.navigation_drawer_open,
            R.string.navigation_drawer_close
        )
        binding.drawerLayout.addDrawerListener(drawerToggle)
        drawerToggle.syncState()

        // The drawer is the second place that shows the signed-in identity;
        // refresh it whenever it becomes visible.
        binding.drawerLayout.addDrawerListener(object : DrawerLayout.SimpleDrawerListener() {
            override fun onDrawerOpened(drawerView: View) {
                refreshDrawerUser()
                refreshNoticeBadge()
            }
        })
        refreshNoticeBadge()

        // On non top-level screens the hamburger must turn back into an up
        // arrow, otherwise a detail screen would still offer the drawer icon
        // and open the drawer instead of going back. Toggle updates the icon
        // on every destination change: the drawer indicator is only enabled
        // while a top-level destination is showing.
        drawerToggle.setToolbarNavigationClickListener {
            // Reached when the indicator is disabled (detail screens). Reuse
            // the same rule as the physical back button.
            onSupportNavigateUp()
        }
        navController.addOnDestinationChangedListener { _, destination, _ ->
            drawerToggle.isDrawerIndicatorEnabled =
                appBarConfiguration.topLevelDestinations.contains(destination.id)
            // The browser shortcut opens the site home; it is only relevant on
            // the Home screen and would otherwise overlap other screens' own
            // floating buttons (for example the forum composer).
            binding.appBarMain.fab.visibility =
                if (destination.id == R.id.nav_home) View.VISIBLE else View.GONE

            // Keep the drawer highlight on the screen that is actually shown,
            // for example after returning from a standalone screen.
            syncDrawerSelection(destination.id)
        }

        // The physical back button must walk the back stack instead of closing
        // the activity. The drawer gets priority: while it is open a back press
        // only closes it. Do not rely on navigateUp(appBarConfiguration) or on
        // previousBackStackEntry: the former returns false for detail screens
        // and the latter can be null when the drawer saved the previous stack
        // (saveState / restoreState). Both make the app close instead of going
        // back. popBackStack() returns true exactly when there is a previous
        // destination to return to, so it is the reliable check here.
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    // Close the drawer first; never touch the back stack while
                    // it is visible.
                    if (binding.drawerLayout.isDrawerOpen(GravityCompat.START)) {
                        binding.drawerLayout.closeDrawer(GravityCompat.START)
                        return
                    }
                    if (!navController.popBackStack()) {
                        // Already at the start destination: let the default
                        // behaviour close the activity.
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
        )

        openForumDiscussionFrom(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openForumDiscussionFrom(intent)
    }

    /**
     * Pushes a discussion detail when another screen (forum notifications or
     * private messages) asked for one.
     */
    private fun openForumDiscussionFrom(intent: Intent?) {
        val discussionId = intent?.getStringExtra(EXTRA_FORUM_DISCUSSION_ID).orEmpty()
        if (discussionId.isBlank() || !::navController.isInitialized) return
        intent?.removeExtra(EXTRA_FORUM_DISCUSSION_ID)
        navigateForumFromDrawer()
        navController.navigate(
            R.id.action_nav_forum_to_nav_forum_detail,
            Bundle().apply { putString("discussionId", discussionId) }
        )
    }

    override fun onResume() {
        super.onResume()
        // Coming back from AccountActivity must update the drawer identity,
        // and the notice badge must reflect any row read in the centre.
        refreshDrawerUser()
        refreshNoticeBadge()
        // Standalone screens (notices, settings via the bottom row) do not
        // emit a destination change, so realign the highlight here as well.
        navController.currentDestination?.let { syncDrawerSelection(it.id) }
    }

    override fun onDestroy() {
        super.onDestroy()
        mainHandler.removeCallbacksAndMessages(null)
        profileExecutor.shutdownNow()
    }

    override fun onSupportNavigateUp(): Boolean {
        // Route the toolbar up arrow through the same dispatcher as the
        // physical back button. This lets a detail screen (the instance
        // address editor) intercept it and ask before discarding edits; the
        // activity's own callback then pops the back stack.
        onBackPressedDispatcher.onBackPressed()
        return true
    }

    /**
     * Opens the forum list from the drawer without restoring the previously
     * saved forum back stack.
     *
     * Posting a topic pushes `nav_forum_detail`; `NavigationUI`'s default
     * restore-state path can then try to restore a stale fragment state when
     * the user returns to the app and picks Forum. A clean navigate to the list
     * is both predictable and avoids that restore path.
     */
    private fun navigateForumFromDrawer() {
        navController.navigate(
            R.id.nav_forum,
            null,
            NavOptions.Builder()
                .setLaunchSingleTop(true)
                .setPopUpTo(navController.graph.startDestinationId, false)
                .build()
        )
    }

    /**
     * Opens [url] in the system browser. Shared with the home screen cards.
     *
     * A device without a browser (or with the URL handler disabled) used to
     * crash here; fail with a toast instead.
     */
    internal fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: android.content.ActivityNotFoundException) {
            org.sparkorg.sparkorg.data.AppLog.w("MainActivity", "No browser for $url", e)
            Toast.makeText(this, R.string.link_open_failed, Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * Opens a forum account screen. The forum has its own token, so these
     * entries are only usable after signing in to the forum.
     */
    private fun openForumScreen(target: Class<*>) {
        if (!ForumRepository.isSignedIn(applicationContext)) {
            Toast.makeText(this, R.string.forum_login_required, Toast.LENGTH_SHORT).show()
            return
        }
        startActivity(Intent(this, target))
    }

    /**
     * Shows the unread count next to the drawer's notice entry.
     *
     * This Material version has no badge support on [NavigationView], so the
     * count is appended to the menu title instead of pulling in a new view.
     */
    private fun refreshNoticeBadge() {
        val item = binding.navView.menu.findItem(R.id.nav_notices) ?: return
        if (!AccountRepository.isSignedIn(applicationContext, "home")) {
            item.title = getString(R.string.menu_notices)
            return
        }
        profileExecutor.execute {
            val result = NoticeApi.unread(applicationContext)
            mainHandler.post {
                if (isFinishing) return@post
                val count = when (result) {
                    is NoticeApi.Result.Ok -> result.value
                    else -> 0
                }
                item.title = if (count > 0) {
                    getString(R.string.menu_notices_unread, count)
                } else {
                    getString(R.string.menu_notices)
                }
            }
        }
    }

    /**
     * Restores expanded drawer sections, opening the current one on a fresh
     * install so the highlighted destination is visible.
     */
    private fun restoreDrawerSections() {
        val prefs = getSharedPreferences(DRAWER_PREFS, MODE_PRIVATE)
        val current = navController.currentDestination?.id
        drawerSections.keys.forEach { section ->
            val holdsCurrent = current != null && current in drawerSections.getValue(section)
            if (prefs.getBoolean(sectionKey(section), holdsCurrent)) {
                expandedSections.add(section)
            }
        }
        applyDrawerSections()
    }

    /** Expands or collapses [sectionId] and remembers the choice. */
    private fun toggleDrawerSection(sectionId: Int) {
        val expand = !expandedSections.contains(sectionId)
        if (expand) expandedSections.add(sectionId) else expandedSections.remove(sectionId)
        getSharedPreferences(DRAWER_PREFS, MODE_PRIVATE).edit()
            .putBoolean(sectionKey(sectionId), expand)
            .apply()
        applyDrawerSections()
    }

    /** Applies [expandedSections] to the menu rows and chevron icons. */
    private fun applyDrawerSections() {
        val menu = binding.navView.menu
        drawerSections.forEach { (section, children) ->
            val expanded = expandedSections.contains(section)
            menu.findItem(section)?.let { item ->
                item.icon = ContextCompat.getDrawable(
                    this,
                    if (expanded) R.drawable.ic_expand_less else R.drawable.ic_expand_more
                )
            }
            children.forEach { child ->
                menu.findItem(child)?.let { it.isVisible = expanded }
            }
        }
    }

    /** Highlights the drawer entry that matches [destinationId], if any. */
    private fun syncDrawerSelection(destinationId: Int) {
        val menu = binding.navView.menu
        // Detail screens have no drawer entry; keep the section highlight they
        // were opened from instead of clearing the whole drawer.
        if (menu.findItem(destinationId) == null) return
        for (index in 0 until menu.size()) {
            val item = menu.getItem(index)
            item.isChecked = item.itemId == destinationId
        }
    }

    /** Stable preference key, independent of the generated resource number. */
    private fun sectionKey(sectionId: Int) =
        "section_${resources.getResourceEntryName(sectionId)}"

    /**
     * Paints the cached identity before the profile request finishes.
     *
     * A cache miss leaves the default row in place; [refreshDrawerUser] then
     * fills it from the network as before.
     */
    private fun showCachedDrawerIdentity() {
        val context = applicationContext
        when {
            AccountRepository.isSignedIn(context, "home") -> {
                val cached = ProfileCache.load(context, "home") ?: return
                bindDrawerName(cached.displayName)
                val avatar = cached.avatarUrl
                if (avatar.isNullOrBlank()) {
                    binding.imageDrawerAvatar.setImageResource(R.drawable.ic_account)
                } else {
                    ImageLoader.load(binding.imageDrawerAvatar, avatar, R.drawable.ic_account)
                }
            }
            ForumRepository.isSignedIn(context) ->
                showDrawerForumName(ForumRepository.displayName(context))
        }
    }

    /**
     * Refreshes the drawer's user row.
     *
     * Signed in to the main site: the avatar from /api/v2/me.json and the
     * full display name. Signed in to the forum only: the forum display name.
     * Nothing signed in: default icon + "用户".
     */
    private fun refreshDrawerUser() {
        val context = applicationContext
        val homeSignedIn = AccountRepository.isSignedIn(context, "home")
        val forumSignedIn = ForumRepository.isSignedIn(context)

        if (!homeSignedIn && !forumSignedIn) {
            // Invalidate any in-flight profile request from before logout.
            profileGeneration++
            showDrawerSignedOut()
            return
        }

        val generation = ++profileGeneration
        if (!homeSignedIn) {
            profileExecutor.execute {
                val name = ForumRepository.displayName(context)
                mainHandler.post {
                    if (isFinishing || generation != profileGeneration) return@post
                    showDrawerForumName(name)
                }
            }
            return
        }

        profileExecutor.execute {
            val profile = AccountRepository.loadProfile(context, "home")
            mainHandler.post {
                if (isFinishing || generation != profileGeneration) return@post
                if (profile == null) {
                    // A failed refresh keeps the cached identity: an offline
                    // start should still show who is signed in.
                    if (ProfileCache.load(context, "home") == null) showDrawerSignedOut()
                } else {
                    showDrawerProfile(profile)
                }
            }
        }
    }

    /** Shows the forum identity when only the forum is signed in. */
    private fun showDrawerForumName(name: String) {
        val display = name.ifBlank { getString(R.string.drawer_user_default) }
        bindDrawerName(display)
        binding.imageDrawerAvatar.setImageResource(R.drawable.ic_account)
    }

    /** Resets the user row to its logged-out state. */
    private fun showDrawerSignedOut() {
        binding.textDrawerUserName.text = getString(R.string.drawer_user_default)
        binding.textDrawerUserName.maxLines = 1
        binding.textDrawerUserName.ellipsize = TextUtils.TruncateAt.END
        binding.textDrawerUserName.setFadeEnabled(false)
        binding.imageDrawerAvatar.setImageResource(R.drawable.ic_account)
    }

    /** Shows the signed-in avatar and display name. */
    private fun showDrawerProfile(profile: AccountProfile) {
        val fullName = profile.displayName
            .ifBlank { profile.username }
            .ifBlank { getString(R.string.drawer_user_default) }
        bindDrawerName(fullName)
        ProfileCache.save(applicationContext, "home", fullName, profile.avatarUrl)

        val avatar = profile.avatarUrl
        if (avatar.isNullOrBlank()) {
            binding.imageDrawerAvatar.setImageResource(R.drawable.ic_account)
        } else {
            // Show the cached bitmap first, then replace it with the fresh
            // copy so an avatar changed under the same URL also updates.
            ImageLoader.load(
                binding.imageDrawerAvatar,
                avatar,
                R.drawable.ic_account,
                refresh = true
            )
        }
    }

    /**
     * Lays out the drawer name.
     *
     * Names wider than 10 half-width units:
     *  - with whitespace and at most 3 wrapped lines → up to 3 lines;
     *  - without whitespace, or more than 3 lines → one line with the
     *    truncated right edge faded out.
     */
    private fun bindDrawerName(fullName: String) {
        val view = binding.textDrawerUserName
        view.text = fullName
        view.post {
            if (isFinishing || view.text?.toString() != fullName) return@post
            val available = view.width - view.compoundPaddingLeft - view.compoundPaddingRight
            if (available <= 0) return@post

            if (visualWidth(fullName) <= DRAWER_NAME_MAX_UNITS) {
                view.maxLines = 1
                view.ellipsize = TextUtils.TruncateAt.END
                view.setFadeEnabled(false)
                return@post
            }

            val layout = StaticLayout.Builder
                .obtain(fullName, 0, fullName.length, view.paint, available)
                .setBreakStrategy(Layout.BREAK_STRATEGY_HIGH_QUALITY)
                .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
                .build()
            val hasWhitespace = fullName.any { it.isWhitespace() }

            if (hasWhitespace && layout.lineCount <= 3) {
                view.maxLines = 3
                view.ellipsize = null
                view.setFadeEnabled(false)
            } else {
                view.maxLines = 1
                view.ellipsize = TextUtils.TruncateAt.END
                val truncated =
                    Layout.getDesiredWidth(fullName, view.paint) > available
                view.setFadeEnabled(truncated)
            }
        }
    }

    /** Approximate display width: CJK/full-width counts as 2, otherwise 1. */
    private fun visualWidth(text: String): Int =
        text.sumOf { if (it.code >= 0x1100) 2 else 1 }

    companion object {
        /** Extra used by the forum notification/message screens. */
        const val EXTRA_FORUM_DISCUSSION_ID = "forumDiscussionId"

        /** "10 half-width characters" from the design note. */
        private const val DRAWER_NAME_MAX_UNITS = 10

        /** Stores which drawer sections are expanded. */
        private const val DRAWER_PREFS = "drawer_sections"
    }
}
