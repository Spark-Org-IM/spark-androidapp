package org.sparkorg.sparkorg.ui.settings

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.FrameLayout
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import org.sparkorg.sparkorg.MainActivity
import org.sparkorg.sparkorg.R
import org.sparkorg.sparkorg.data.AppLanguageManager
import org.sparkorg.sparkorg.data.AppThemeManager
import org.sparkorg.sparkorg.data.HomeUrlRepository
import org.sparkorg.sparkorg.data.SettingsRepository
import org.sparkorg.sparkorg.databinding.FragmentSettingsBinding
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Real settings screen. Exposes the home address updater and the app
 * language selector.
 */
class SettingsFragment : Fragment() {

    private var _binding: FragmentSettingsBinding? = null
    private val binding get() = _binding!!

    /** Single background thread used for the blocking domain request. */
    private var networkExecutor: ExecutorService? = null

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
        // Long-press stores a manual override instead of syncing from the API.
        binding.buttonUpdateHomeUrl.setOnLongClickListener {
            showCustomHomeUrlDialog()
            true
        }
        renderCurrentHomeUrl()

        setupLanguageDropdown()
        setupThemeDropdown()
        setupStatusPollDropdown()
        setupLoggingSwitch()

        // Fresh pool for this view; the previous one was stopped in onDestroyView.
        networkExecutor = Executors.newSingleThreadExecutor()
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
        val context = requireContext()
        val url = HomeUrlRepository.getHomeUrl(context)
        binding.textHomeUrlValue.text =
            getString(R.string.settings_home_url_current, url)
        if (HomeUrlRepository.hasCustomHomeUrl(context)) {
            binding.textHomeUrlStatus.setText(R.string.settings_home_url_custom_active)
        }
    }

    /**
     * Requests the latest primary domain on a background thread, disabling the
     * button and showing progress until the result comes back.
     *
     * A successful refresh also drops any custom override, because tapping the
     * button is an explicit request to go back to the API-provided address.
     */
    private fun startHomeUrlRefresh() {
        val context = requireContext().applicationContext
        binding.buttonUpdateHomeUrl.isEnabled = false
        binding.textHomeUrlStatus.setText(R.string.settings_home_url_updating)

        networkExecutor?.execute {
            val updatedUrl = HomeUrlRepository.refreshHomeUrl(context)
            mainHandler.post {
                // The view may already be gone if the user left the screen.
                if (_binding == null) return@post
                binding.buttonUpdateHomeUrl.isEnabled = true
                if (updatedUrl != null) {
                    HomeUrlRepository.clearCustomHomeUrl(context)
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
     * Opens the long-press dialog for a custom home address. Saving stores an
     * override that automatic syncs will not replace; "Restore automatic"
     * removes it and syncs again.
     */
    private fun showCustomHomeUrlDialog() {
        val context = requireContext()
        val input = EditText(context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine()
            setText(HomeUrlRepository.getHomeUrl(context))
            setSelection(text.length)
            hint = getString(R.string.settings_home_url_custom_hint)
        }
        val container = FrameLayout(context).apply {
            val horizontal = (resources.displayMetrics.density * 24).toInt()
            setPadding(horizontal, 0, horizontal, 0)
            addView(input)
        }

        val builder = AlertDialog.Builder(context)
            .setTitle(R.string.settings_home_url_custom_title)
            .setView(container)
            .setPositiveButton(R.string.settings_home_url_custom_save, null)
            .setNegativeButton(R.string.settings_home_url_custom_cancel, null)

        if (HomeUrlRepository.hasCustomHomeUrl(context)) {
            builder.setNeutralButton(R.string.settings_home_url_custom_restore) { _, _ ->
                HomeUrlRepository.clearCustomHomeUrl(context)
                renderCurrentHomeUrl()
                startHomeUrlRefresh()
            }
        }

        val dialog = builder.create()
        // The default positive-button listener dismisses the dialog even when
        // the input is empty, so validate manually and keep it open on error.
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val raw = input.text.toString().trim()
                if (raw.isEmpty()) {
                    input.error = getString(R.string.settings_home_url_custom_invalid)
                    return@setOnClickListener
                }
                val saved = HomeUrlRepository.setCustomHomeUrl(context, raw)
                if (_binding != null) {
                    binding.textHomeUrlValue.text =
                        getString(R.string.settings_home_url_current, saved)
                    binding.textHomeUrlStatus.text =
                        getString(R.string.settings_home_url_custom_saved, saved)
                }
                dialog.dismiss()
            }
        }
        dialog.show()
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
     * Populates the status refresh interval dropdown and persists the choice.
     * Both the node list and the detail screen read this value on every poll,
     * so the change applies as soon as those screens are reopened.
     */
    private fun setupStatusPollDropdown() {
        val labels = STATUS_POLL_OPTIONS.map { seconds ->
            when (seconds) {
                SettingsRepository.STATUS_POLL_15S -> getString(R.string.settings_status_poll_15s)
                SettingsRepository.STATUS_POLL_60S -> getString(R.string.settings_status_poll_60s)
                else -> getString(R.string.settings_status_poll_30s)
            }
        }

        val adapter = ArrayAdapter(
            requireContext(), R.layout.item_language_dropdown, labels
        )
        binding.dropdownStatusPoll.adapter = adapter

        val currentSeconds = SettingsRepository.getStatusPollIntervalSeconds(requireContext())
        val currentIndex = STATUS_POLL_OPTIONS.indexOf(currentSeconds).coerceAtLeast(0)
        // setSelection fires onItemSelected immediately, which would overwrite
        // the stored preference on every screen open. Skip that first callback.
        var isInitializing = true
        binding.dropdownStatusPoll.setSelection(currentIndex)
        binding.dropdownStatusPoll.onItemSelectedListener =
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
                    SettingsRepository.setStatusPollIntervalSeconds(
                        requireContext(), STATUS_POLL_OPTIONS[position]
                    )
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
        // example after returning from a detail screen). The pool belongs to
        // the view, so it stops here and a fresh one is created on the next
        // onViewCreated. Leaving it alive would leak the thread; keeping the
        // reference and reusing a shut-down pool is what caused the crash.
        mainHandler.removeCallbacksAndMessages(null)
        networkExecutor?.shutdownNow()
        networkExecutor = null
        _binding = null
    }

    override fun onDestroy() {
        super.onDestroy()
        // View teardown already stopped the pool; this covers the case where
        // the fragment is destroyed without a prior onDestroyView.
        networkExecutor?.shutdownNow()
        networkExecutor = null
    }

    companion object {
        /**
         * Selectable status refresh intervals, in seconds. Order defines the
         * dropdown order and must stay in sync with [SettingsRepository].
         */
        private val STATUS_POLL_OPTIONS = intArrayOf(
            SettingsRepository.STATUS_POLL_15S,
            SettingsRepository.STATUS_POLL_30S,
            SettingsRepository.STATUS_POLL_60S
        )
    }
}