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

        // Bind the toolbar icon to the drawer explicitly. Setting the icon is
        // normally inferred from the current destination, but that inference
        // turned the home icon into an up arrow whose click did nothing (or
        // navigated home) instead of opening the drawer. The toggle owns the
        // icon and the click from now on.
        val drawerToggle = ActionBarDrawerToggle(
            this,
            binding.drawerLayout,
            binding.appBarMain.toolbar,
            R.string.navigation_drawer_open,
            R.string.navigation_drawer_close
        )
        binding.drawerLayout.addDrawerListener(drawerToggle)
        drawerToggle.syncState()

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

    private fun openUrl(url: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        startActivity(intent)
    }
}