package org.sparkorg.sparkorg.data

import android.content.Context

/**
 * Stores app-wide preferences backed by SharedPreferences.
 *
 * Two options are supported:
 *  - home FAB target (official site vs. GitHub backup page);
 *  - app language (follow system / English / Simplified Chinese).
 */
object SettingsRepository {

    private const val PREFS_NAME = "spark_settings"
    private const val KEY_USE_GITHUB_TARGET = "use_github_target"
    private const val KEY_APP_LANGUAGE = "app_language"

    const val OFFICIAL_URL = "https://sparkorg.dpdns.org"
    const val GITHUB_URL = "https://spark-org-im.github.io/"

    /** Language preference values; [LANGUAGE_SYSTEM] follows the device locale. */
    const val LANGUAGE_SYSTEM = "system"
    const val LANGUAGE_EN = "en"
    const val LANGUAGE_ZH = "zh"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Returns true when the home button should open the GitHub backup page. */
    fun isGithubTargetEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_USE_GITHUB_TARGET, false)

    /** Persists the home button target preference. */
    fun setGithubTargetEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_USE_GITHUB_TARGET, enabled).apply()
    }

    /** Returns the URL the home button should open for the current preference. */
    fun resolveHomeTarget(context: Context): String =
        if (isGithubTargetEnabled(context)) GITHUB_URL else OFFICIAL_URL

    /** Returns the stored language preference; defaults to [LANGUAGE_SYSTEM]. */
    fun getAppLanguage(context: Context): String =
        prefs(context).getString(KEY_APP_LANGUAGE, LANGUAGE_SYSTEM) ?: LANGUAGE_SYSTEM

    /** Persists the language preference (one of the LANGUAGE_* constants). */
    fun setAppLanguage(context: Context, language: String) {
        prefs(context).edit().putString(KEY_APP_LANGUAGE, language).apply()
    }
}
