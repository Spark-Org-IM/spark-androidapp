package org.sparkorg.sparkorg

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Menu
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.ActionBarDrawerToggle
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.GravityCompat
import androidx.navigation.NavController
import androidx.navigation.findNavController
import androidx.navigation.ui.AppBarConfiguration
import androidx.navigation.ui.NavigationUI
import androidx.navigation.ui.setupActionBarWithNavController
import androidx.navigation.ui.setupWithNavController

import org.sparkorg.sparkorg.data.AppLanguageManager
import org.sparkorg.sparkorg.data.AppLog
import org.sparkorg.sparkorg.data.AppThemeManager
import org.sparkorg.sparkorg.data.HomeUrlRepository
import org.sparkorg.sparkorg.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {

    private lateinit var appBarConfiguration: AppBarConfiguration
    private lateinit var binding: ActivityMainBinding
    private lateinit var navController: NavController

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
                R.id.nav_status,
                R.id.nav_search,
                R.id.nav_settings
            ),
            binding.drawerLayout
        )

        setupActionBarWithNavController(navController, appBarConfiguration)
        binding.navView.setupWithNavController(navController)

        // The account entry has no destination in the navigation graph: it
        // opens a standalone multi-tab activity instead. Handle it here and
        // leave every other item to the default NavigationUI behaviour.
        binding.navView.setNavigationItemSelectedListener { item ->
            if (item.itemId == R.id.nav_account) {
                binding.drawerLayout.closeDrawer(GravityCompat.START)
                startActivity(Intent(this, AccountActivity::class.java))
                true
            } else {
                // Delegate to the navigation component for the graph-backed
                // entries. It navigates but does NOT close the drawer: the
                // default auto-close is installed by setupWithNavController,
                // and setting a custom listener replaces it. Close the drawer
                // explicitly after a successful navigation.
                val handled = NavigationUI.onNavDestinationSelected(item, navController) ||
                    super.onOptionsItemSelected(item)
                if (handled) {
                    binding.drawerLayout.closeDrawer(GravityCompat.START)
                }
                handled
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
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        // Overlay menu temporarily disabled.
        // menuInflater.inflate(R.menu.main, menu)
        return true
    }

    override fun onSupportNavigateUp(): Boolean {
        // The toolbar up arrow must behave exactly like the physical back
        // button. navigateUp(appBarConfiguration) reports false for detail
        // screens, which made the arrow close the app. popBackStack() has the
        // right semantics: it returns true whenever a previous destination
        // exists, so both entry points now share the same rule.
        if (navController.popBackStack()) {
            return true
        }
        return super.onSupportNavigateUp()
    }

    /** Opens [url] in the system browser. Shared with the home screen cards. */
    internal fun openUrl(url: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        startActivity(intent)
    }
}