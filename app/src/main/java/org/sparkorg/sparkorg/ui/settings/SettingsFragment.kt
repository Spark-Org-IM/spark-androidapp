package org.sparkorg.sparkorg.ui.settings

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import org.sparkorg.sparkorg.MainActivity
import org.sparkorg.sparkorg.R
import org.sparkorg.sparkorg.data.AppLanguageManager
import org.sparkorg.sparkorg.data.AppThemeManager
import org.sparkorg.sparkorg.data.InstanceConfigRepository
import org.sparkorg.sparkorg.data.LogExporter
import org.sparkorg.sparkorg.data.SettingsRepository
import org.sparkorg.sparkorg.data.ThemeColorManager
import org.sparkorg.sparkorg.data.push.PushManager
import org.sparkorg.sparkorg.data.push.PushNotifications
import org.sparkorg.sparkorg.data.push.PushStore
import org.sparkorg.sparkorg.databinding.FragmentSettingsBinding

/**
 * Settings screen: instance addresses, language, theme, theme color and
 * debug logging.
 */
class SettingsFragment : Fragment() {

    private var _binding: FragmentSettingsBinding? = null
    private val binding get() = _binding!!

    /** Guards the push switch while it is being set programmatically. */
    private var suppressPushCallback = false

    /** Android 13+ runtime permission, requested the first time push is on. */
    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            enablePushNow()
        } else {
            setPushSwitch(false)
            PushStore.setEnabled(requireContext(), false)
            toast(R.string.settings_push_permission_denied)
            renderPushSummary()
        }
    }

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

        binding.rowInstanceAddress.setOnClickListener {
            findNavController().navigate(R.id.action_nav_settings_to_nav_instance_address)
        }
        renderInstanceSummary()

        setupLanguageDropdown()
        setupThemeDropdown()
        setupThemeColorDropdown()
        setupLoggingSwitch()
        setupPushSwitch()

        binding.rowExportLogs.setOnClickListener { exportLogs() }

        // Version + a way to drop cached lists after a server change.
        binding.textAboutLine.text = getString(
            R.string.settings_about_line,
            org.sparkorg.sparkorg.BuildConfig.VERSION_NAME
        )
        binding.textAboutLine.setOnClickListener { showAbout() }
    }

    private fun showAbout() {
        val view = layoutInflater.inflate(R.layout.dialog_about, null)
        view.findViewById<android.widget.TextView>(R.id.text_about_version).text =
            getString(R.string.settings_about_line, org.sparkorg.sparkorg.BuildConfig.VERSION_NAME)
        view.findViewById<View>(R.id.row_about_source).setOnClickListener {
            openSourceCode()
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.settings_about_title)
            .setView(view)
            .setNeutralButton(R.string.settings_clear_cache) { _, _ ->
                org.sparkorg.sparkorg.data.ContentCache.clearAll(requireContext())
                toast(R.string.settings_cache_cleared)
            }
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    /**
     * Opens the public source repository. The project is GPL-licensed, so the
     * about screen has to point at the code it was built from.
     */
    private fun openSourceCode() {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(SOURCE_URL)))
        } catch (e: Exception) {
            toast(R.string.link_open_failed)
        }
    }

    /**
     * Packs the log files into a tar and hands it to the system share sheet.
     *
     * The tar is built off the main thread: the logs can reach a megabyte, and
     * copying them in `onClick` would visibly freeze the screen.
     */
    private fun exportLogs() {
        val appContext = requireContext().applicationContext
        Thread {
            val file = LogExporter.export(appContext)
            activity?.runOnUiThread {
                if (_binding == null) return@runOnUiThread
                if (file == null) {
                    toast(R.string.settings_export_logs_empty)
                } else {
                    shareLogFile(file)
                }
            }
        }.start()
    }

    /** Starts the system chooser for an exported tar. */
    private fun shareLogFile(file: java.io.File) {
        val context = requireContext()
        try {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
            val title = getString(R.string.settings_logs_share_title)
            val share = Intent(Intent.ACTION_SEND).apply {
                type = "application/x-tar"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, title)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(share, title))
        } catch (e: Exception) {
            toast(R.string.settings_export_logs_failed)
        }
    }

    override fun onResume() {
        super.onResume()
        // Returning from the instance page may have changed the addresses.
        if (_binding == null) return
        renderInstanceSummary()
        renderPushSummary()
        // A sign-in, a distributor change or a network recovery may have left
        // the hook unsynced; reconciling is cheap and idempotent.
        if (PushStore.isEnabled(requireContext())) {
            // Re-register as well: the distributor may have dropped the
            // registration while the app was in the background.
            PushManager.renew(requireContext())
            PushManager.requestSync(requireContext()) { renderPushSummary() }
        }
    }

    /** Shows the effective main and forum addresses on the single row. */
    private fun renderInstanceSummary() {
        val context = requireContext()
        binding.textInstanceAddressSummary.text = getString(
            R.string.settings_instance_summary,
            InstanceConfigRepository.effectiveMain(context),
            InstanceConfigRepository.effectiveForum(context)
        )
    }

    /** Binds the "record logs" switch to the stored preference. */
    private fun setupLoggingSwitch() {
        binding.switchLogging.isChecked = SettingsRepository.isLoggingEnabled(requireContext())
        binding.switchLogging.setOnCheckedChangeListener { _, isChecked ->
            SettingsRepository.setLoggingEnabled(requireContext(), isChecked)
        }
    }

    /* ── UnifiedPush ──────────────────────────────────────────────────── */

    /** Binds the push switch to the registration state. */
    private fun setupPushSwitch() {
        setPushSwitch(PushStore.isEnabled(requireContext()))
        renderPushSummary()
        binding.switchPush.setOnCheckedChangeListener { _, isChecked ->
            if (suppressPushCallback) return@setOnCheckedChangeListener
            if (isChecked) {
                requestEnablePush()
            } else {
                PushManager.disable(requireContext())
                renderPushSummary()
            }
        }
    }

    /** Sets the switch without re-entering its listener. */
    private fun setPushSwitch(checked: Boolean) {
        if (_binding == null) return
        suppressPushCallback = true
        binding.switchPush.isChecked = checked
        suppressPushCallback = false
    }

    /** Requests the notification permission (Android 13+) before registering. */
    private fun requestEnablePush() {
        val context = requireContext()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !PushNotifications.canPost(context)
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        enablePushNow()
    }

    /** Starts the UnifiedPush registration and reports the outcome once. */
    private fun enablePushNow() {
        val context = requireContext()
        when (PushManager.enable(context, requireActivity())) {
            PushManager.EnableOutcome.ENABLED -> toast(R.string.settings_push_enabled)

            PushManager.EnableOutcome.PENDING_PICK -> Unit

            PushManager.EnableOutcome.NOT_SIGNED_IN ->
                toast(R.string.settings_push_not_signed_in)

            PushManager.EnableOutcome.NO_DISTRIBUTOR -> {
                PushStore.setEnabled(context, false)
                setPushSwitch(false)
                toast(R.string.settings_push_no_distributor)
            }
        }
        renderPushSummary()
    }

    /** Shows the registration state, distributor and last error. */
    private fun renderPushSummary() {
        if (_binding == null) return
        val context = requireContext()
        if (!PushStore.isEnabled(context)) {
            binding.textPushSummary.setText(R.string.settings_push_summary_off)
            return
        }
        val error = PushStore.lastError(context)
        if (!error.isNullOrBlank()) {
            binding.textPushSummary.text = getString(
                R.string.settings_push_summary_error, humanPushError(error)
            )
            return
        }
        if (PushStore.endpoint(context) == null) {
            // Enabled, but the distributor has not answered yet. On a slow
            // link (or before ntfy has connected) this can take a while; say
            // so instead of claiming a registration that does not exist yet.
            binding.textPushSummary.setText(R.string.settings_push_summary_waiting)
            return
        }
        val distributor = PushManager.distributors(context).firstOrNull()
        binding.textPushSummary.text = getString(
            R.string.settings_push_summary_on,
            distributor?.let { labelForDistributor(it) }
                ?: getString(R.string.settings_push_summary_off)
        )
    }

    /** Maps the stored machine codes to something a user can act on. */
    private fun humanPushError(code: String): String = when {
        code == "not_signed_in" -> getString(R.string.settings_push_not_signed_in)
        code == "session_expired" -> getString(R.string.settings_push_session_expired)
        code == "hooks_unauthorized" -> getString(R.string.settings_push_hooks_unauthorized)
        code == "network_error" -> getString(R.string.settings_push_retrying)
        else -> code
    }

    /** The distributor's app label, falling back to its package name. */
    private fun labelForDistributor(packageName: String): String = try {
        val pm = requireContext().packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
    } catch (e: Exception) {
        packageName
    }

    private fun toast(stringRes: Int) {
        if (_binding == null) return
        Toast.makeText(requireContext(), stringRes, Toast.LENGTH_SHORT).show()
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

    /**
     * Populates the theme-color dropdown.
     *
     * The spinner is only usable on Android 12+, where the platform can hand
     * the app a palette derived from the wallpaper. On older releases the
     * row stays visible with an explanation instead of hiding the feature, so
     * users know why the option is missing and minSdk stays at 23.
     */
    private fun setupThemeColorDropdown() {
        if (!ThemeColorManager.isWallpaperColorSupported()) {
            // Keep the explanation visible but remove the unusable control.
            binding.dropdownThemeColor.visibility = View.GONE
            binding.textThemeColorHint.setText(R.string.settings_theme_color_unsupported)
            return
        }
        binding.dropdownThemeColor.visibility = View.VISIBLE
        binding.textThemeColorHint.setText(R.string.settings_theme_color_hint)

        val labels = ThemeColorManager.SELECTABLE_THEME_COLORS.map { value ->
            when (value) {
                SettingsRepository.THEME_COLOR_WALLPAPER ->
                    getString(R.string.settings_theme_color_wallpaper)
                else -> getString(R.string.settings_theme_color_default)
            }
        }

        val adapter = ArrayAdapter(
            requireContext(), R.layout.item_language_dropdown, labels
        )
        binding.dropdownThemeColor.adapter = adapter

        val currentIndex = ThemeColorManager.indexForThemeColor(
            SettingsRepository.getThemeColor(requireContext())
        )
        // setSelection fires onItemSelected immediately. Skip that first
        // callback so opening the screen does not recreate the activity.
        var isInitializing = true
        binding.dropdownThemeColor.setSelection(currentIndex)
        binding.dropdownThemeColor.onItemSelectedListener =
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
                    val value = ThemeColorManager.themeColorForIndex(position)
                    if (SettingsRepository.getThemeColor(requireContext()) == value) return
                    SettingsRepository.setThemeColor(requireContext(), value)
                    // SparkApplication registers the dynamic-color callback
                    // with a precondition, so a recreate is enough to apply
                    // or drop the wallpaper palette right away.
                    requireActivity().recreate()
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
        MaterialAlertDialogBuilder(requireContext())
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
        _binding = null
    }

    private companion object {
        /** Public source repository shown in the About dialog. */
        const val SOURCE_URL = "https://github.com/Spark-Org-IM/spark-androidapp"
    }
}