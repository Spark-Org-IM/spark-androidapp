package org.sparkorg.sparkorg.ui.settings

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import org.sparkorg.sparkorg.MainActivity
import org.sparkorg.sparkorg.R
import org.sparkorg.sparkorg.data.AppLanguageManager
import org.sparkorg.sparkorg.data.AppThemeManager
import org.sparkorg.sparkorg.data.HomeUrlRepository
import org.sparkorg.sparkorg.data.SettingsRepository
import org.sparkorg.sparkorg.databinding.FragmentSettingsBinding
import java.util.concurrent.Executors

/**
 * Real settings screen. Exposes the home address updater and the app
 * language selector.
 */
class SettingsFragment : Fragment() {

    private var _binding: FragmentSettingsBinding? = null
    private val binding get() = _binding!!

    /** Single background thread used for the blocking domain request. */
    private val networkExecutor = Executors.newSingleThreadExecutor()

    /** Posts refresh results back onto the UI thread. */
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentSettingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.buttonUpdateHomeUrl.setOnClickListener { startHomeUrlRefresh() }
        renderCurrentHomeUrl()

        setupLanguageDropdown()
        setupThemeDropdown()
        setupLoggingSwitch()
    }

    /** Binds the "record logs" switch to the stored preference. */
    private fun setupLoggingSwitch() {
        binding.switchLogging.isChecked = SettingsRepository.isLoggingEnabled(requireContext())
        binding.switchLogging.setOnCheckedChangeListener { _, isChecked ->
            SettingsRepository.setLoggingEnabled(requireContext(), isChecked)
        }
    }

    /** Shows the URL the home button currently resolves to. */
    private fun renderCurrentHomeUrl() {
        val url = HomeUrlRepository.getHomeUrl(requireContext())
        binding.textHomeUrlValue.text =
            getString(R.string.settings_home_url_current, url)
    }

    /**
     * Requests the latest primary domain on a background thread, disabling the
     * button and showing progress until the result comes back.
     */
    private fun startHomeUrlRefresh() {
        val context = requireContext().applicationContext
        binding.buttonUpdateHomeUrl.isEnabled = false
        binding.textHomeUrlStatus.setText(R.string.settings_home_url_updating)

        networkExecutor.execute {
            val updatedUrl = HomeUrlRepository.refreshHomeUrl(context)
            mainHandler.post {
                // The view may already be gone if the user left the screen.
                if (_binding == null) return@post
                binding.buttonUpdateHomeUrl.isEnabled = true
                if (updatedUrl != null) {
                    binding.textHomeUrlValue.text =
                        getString(R.string.settings_home_url_current, updatedUrl)
                    binding.textHomeUrlStatus.text =
                        getString(R.string.settings_home_url_update_success, updatedUrl)
                } else {
                    renderCurrentHomeUrl()
                    binding.textHomeUrlStatus.setText(R.string.settings_home_url_update_failed)
                }
            }
        }
    }

    /**
     * Populates the theme dropdown and applies the user's selection right away.
     *
     * [AppCompatDelegate.setDefaultNightMode] recreates the current activity,
     * so unlike the language selector this needs no restart prompt.
     */
    private fun setupThemeDropdown() {
        val labels = AppThemeManager.SELECTABLE_THEMES.map { theme ->
            when (theme) {
                SettingsRepository.THEME_LIGHT -> getString(R.string.settings_theme_light)
                SettingsRepository.THEME_DARK -> getString(R.string.settings_theme_dark)
                else -> getString(R.string.settings_theme_follow_system)
            }
        }

        val adapter = ArrayAdapter(
            requireContext(), R.layout.item_language_dropdown, labels
        )
        binding.dropdownTheme.adapter = adapter

        val currentIndex = AppThemeManager.indexForTheme(
            SettingsRepository.getThemeMode(requireContext())
        )
        // setSelection fires onItemSelected immediately, which would re-apply
        // and recreate the activity on every screen open. Skip that callback.
        var isInitializing = true
        binding.dropdownTheme.setSelection(currentIndex)
        binding.dropdownTheme.onItemSelectedListener =
            object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(
                    parent: AdapterView<*>?,
                    view: View?,
                    position: Int,
                    id: Long
                ) {
                    if (isInitializing) {
                        isInitializing = false
                        return
                    }
                    val theme = AppThemeManager.themeForIndex(position)
                    if (SettingsRepository.getThemeMode(requireContext()) == theme) return
                    SettingsRepository.setThemeMode(requireContext(), theme)
                    // Takes effect immediately; the activity is recreated with
                    // the new night mode and this fragment is restored after.
                    AppThemeManager.applyTheme(theme)
                }

                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }
    }

    /** Populates the language dropdown and persists the user's selection. */
    private fun setupLanguageDropdown() {
        val labels = AppLanguageManager.SELECTABLE_LANGUAGES.map { language ->
            when (language) {
                SettingsRepository.LANGUAGE_EN -> getString(R.string.settings_language_en)
                SettingsRepository.LANGUAGE_ZH -> getString(R.string.settings_language_zh)
                else -> getString(R.string.settings_language_follow_system)
            }
        }

        // A plain Spinner has no filtering, so the dropdown always opens with
        // every option listed.
        val adapter = ArrayAdapter(
            requireContext(), R.layout.item_language_dropdown, labels
        )
        binding.dropdownLanguage.adapter = adapter

        val currentIndex = AppLanguageManager.indexForLanguage(
            SettingsRepository.getAppLanguage(requireContext())
        )
        // setSelection fires onItemSelected immediately, which would overwrite
        // the stored preference on every screen open. Skip that first callback.
        var isInitializing = true
        binding.dropdownLanguage.setSelection(currentIndex)
        binding.dropdownLanguage.onItemSelectedListener =
            object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(
                    parent: AdapterView<*>?,
                    view: View?,
                    position: Int,
                    id: Long
                ) {
                    if (isInitializing) {
                        isInitializing = false
                        return
                    }
                    val language = AppLanguageManager.languageForIndex(position)
                    // Persist the choice only. Applying the locale in the old
                    // process is unreliable, so the relaunch below lets the new
                    // process pick it up through applyStoredLanguage().
                    SettingsRepository.setAppLanguage(requireContext(), language)
                    confirmRestartForLanguage()
                }

                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }
    }

    /**
     * Asks the user whether to restart now. The choice is already persisted,
     * so cancelling simply keeps the current screen with the old language
     * until the app is restarted manually.
     */
    private fun confirmRestartForLanguage() {
        if (_binding == null) return
        AlertDialog.Builder(requireContext())
            .setMessage(R.string.settings_language_restart_message)
            .setPositiveButton(R.string.settings_language_restart_confirm) { _, _ ->
                restartApp()
            }
            .setNegativeButton(R.string.settings_language_restart_cancel, null)
            .show()
    }

    /** Relaunches the app so the selected language is applied globally. */
    private fun restartApp() {
        val context = requireContext()
        val intent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
        context.startActivity(intent)
        requireActivity().finishAffinity()
        Runtime.getRuntime().exit(0)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        // Only the view is gone here; the fragment itself may come back (for
        // example after returning from a detail screen). The executor must
        // survive that, otherwise a rebuilt view would submit to a terminated
        // pool and crash with RejectedExecutionException.
        mainHandler.removeCallbacksAndMessages(null)
        _binding = null
    }

    override fun onDestroy() {
        super.onDestroy()
        // The fragment is leaving for good, so the worker thread can stop.
        networkExecutor.shutdownNow()
    }
}