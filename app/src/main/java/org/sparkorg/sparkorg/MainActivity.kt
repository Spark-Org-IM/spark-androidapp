package org.sparkorg.sparkorg

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Menu
import androidx.appcompat.app.AppCompatActivity
import androidx.navigation.findNavController
import androidx.navigation.ui.AppBarConfiguration
import androidx.navigation.ui.navigateUp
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

        val navController = findNavController(R.id.nav_host_fragment_content_main)

        // Top-level destinations: show drawer toggle instead of up arrow.
        appBarConfiguration = AppBarConfiguration(
            setOf(R.id.nav_home, R.id.nav_news, R.id.nav_contact, R.id.nav_settings),
            binding.drawerLayout
        )

        setupActionBarWithNavController(navController, appBarConfiguration)
        binding.navView.setupWithNavController(navController)
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        // Overlay menu temporarily disabled.
        // menuInflater.inflate(R.menu.main, menu)
        return true
    }

    override fun onSupportNavigateUp(): Boolean {
        val navController = findNavController(R.id.nav_host_fragment_content_main)
        return navController.navigateUp(appBarConfiguration) || super.onSupportNavigateUp()
    }

    private fun openUrl(url: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        startActivity(intent)
    }
}