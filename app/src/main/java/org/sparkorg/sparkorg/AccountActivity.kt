package org.sparkorg.sparkorg

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.commitNow
import com.google.android.material.tabs.TabLayout
import org.sparkorg.sparkorg.data.AccountRepository
import org.sparkorg.sparkorg.data.AppLanguageManager
import org.sparkorg.sparkorg.data.AppLog
import org.sparkorg.sparkorg.data.AppThemeManager
import org.sparkorg.sparkorg.data.SiteWebLogin
import org.sparkorg.sparkorg.databinding.ActivityAccountBinding

/**
 * Standalone screen that hosts one tab per account.
 *
 * The tabs are tap-only: there is no swipe gesture and no ViewPager2
 * dependency. Each tab shows an [AccountFragment] bound to a single account.
 */
class AccountActivity : AppCompatActivity() {

    private companion object {
        const val TAG = "AccountActivity"

        /** Key of the fragment currently shown in [container_account]. */
        const val STATE_SELECTED_INDEX = "selected_index"

        /** Tag prefix used to find an already-created fragment. */
        const val FRAGMENT_TAG_PREFIX = "account_tab_"

        /** The account that owns the browser sign-in flow. */
        const val HOME_ACCOUNT_ID = "home"
    }

    private lateinit var binding: ActivityAccountBinding

    private val accounts by lazy { AccountRepository.getAccounts(applicationContext) }

    /** Index of the tab currently displayed. Restored across recreation. */
    private var selectedIndex = 0

    /**
     * Browser callback waiting to be delivered to the home fragment.
     *
     * Kept only in memory: once delivered (or after a configuration change)
     * the intent must not be replayed, because the PKCE state is single-use.
     */
    private var pendingWebLoginCallback: Uri? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Keep language and theme consistent with the rest of the app.
        AppLanguageManager.applyStoredLanguage(this)
        AppThemeManager.applyStoredTheme(this)

        // The logging gate reads a preference, so bind it before any log call.
        AppLog.init(applicationContext)

        binding = ActivityAccountBinding.inflate(layoutInflater)
        setContentView(binding.root)

        selectedIndex = savedInstanceState?.getInt(STATE_SELECTED_INDEX) ?: 0

        binding.toolbarAccount.setNavigationOnClickListener { finish() }

        buildTabs()

        // A browser sign-in returns as a VIEW intent on this activity. Consume
        // it only on a fresh launch: a configuration change must not replay it.
        if (savedInstanceState == null) {
            prepareWebLoginCallback(intent)
        }

        showTab(selectedIndex)
        dispatchWebLoginCallback()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        prepareWebLoginCallback(intent)
        showTab(selectedIndex)
        dispatchWebLoginCallback()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_SELECTED_INDEX, selectedIndex)
    }

    /** Creates one tab per configured account and wires the selection change. */
    private fun buildTabs() {
        val tabLayout = binding.tabAccount
        tabLayout.removeAllTabs()

        accounts.forEachIndexed { index, account ->
            val title = if (account.displayName.isBlank()) {
                getString(R.string.account_tab_default, index + 1)
            } else {
                account.displayName
            }
            tabLayout.addTab(tabLayout.newTab().setText(title))
        }

        tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                showTab(tab.position)
            }

            override fun onTabUnselected(tab: TabLayout.Tab) = Unit

            override fun onTabReselected(tab: TabLayout.Tab) = Unit
        })
    }

    /**
     * Recognizes a `sparkorg://auth` browser callback and selects the home tab
     * so the fragment that owns the flow receives it.
     */
    private fun prepareWebLoginCallback(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW) return
        val data = intent.data ?: return
        if (!SiteWebLogin.isCallback(data)) return

        pendingWebLoginCallback = data
        val index = accounts.indexOfFirst { it.id == HOME_ACCOUNT_ID }
        if (index >= 0) {
            selectedIndex = index
            // Keep the tab indicator in sync; select() triggers onTabSelected.
            binding.tabAccount.getTabAt(index)?.select()
        }
    }

    /**
     * Hands the pending callback to the home fragment, then forgets it.
     *
     * The fragment validates the callback's `state` against the encrypted
     * value saved when the flow started, so a forged intent is rejected.
     */
    private fun dispatchWebLoginCallback() {
        val callback = pendingWebLoginCallback ?: return
        val fragment = supportFragmentManager.findFragmentByTag(
            FRAGMENT_TAG_PREFIX + HOME_ACCOUNT_ID
        ) as? AccountFragment ?: return

        pendingWebLoginCallback = null
        // Replace the launch intent so onSaveInstanceState/restore cannot
        // replay the single-use code.
        setIntent(Intent(this, AccountActivity::class.java))
        fragment.handleWebLoginCallback(callback)
    }

    /**
     * Swaps the visible fragment for [index].
     *
     * Fragments are added lazily and kept alive afterwards (attach/detach), so
     * switching tabs does not rebuild the card each time. The transaction is
     * synchronous so a just-arrived browser callback can be delivered right away.
     */
    private fun showTab(index: Int) {
        val account = accounts.getOrNull(index)
        if (account == null) {
            AppLog.w(TAG, "showTab: no account at index=$index")
            return
        }
        selectedIndex = index

        val tag = FRAGMENT_TAG_PREFIX + account.id
        supportFragmentManager.commitNow {
            setReorderingAllowed(true)

            accounts.forEachIndexed { i, other ->
                val existing = supportFragmentManager.findFragmentByTag(
                    FRAGMENT_TAG_PREFIX + other.id
                )
                if (existing != null) {
                    if (i == index) attach(existing) else detach(existing)
                }
            }

            // The target fragment does not exist yet: create it now.
            if (supportFragmentManager.findFragmentByTag(tag) == null) {
                add(
                    R.id.container_account,
                    AccountFragment.newInstance(account.id),
                    tag
                )
            }
        }
    }
}
