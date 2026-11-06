package org.sparkorg.sparkorg

import android.app.Application
import org.sparkorg.sparkorg.data.AppLog
import org.sparkorg.sparkorg.data.ContactRepository
import org.sparkorg.sparkorg.data.HomeUrlRepository
import org.sparkorg.sparkorg.data.NewsRepository
import java.util.concurrent.Executors

/**
 * Application entry point.
 *
 * Synchronizes the home address and launches a one-shot background prefetch of
 * the news and contact lists so the list screens can render from
 * [org.sparkorg.sparkorg.data.ContentCache] on the next visit instead of
 * showing a spinner. A single-thread executor keeps the requests sequential,
 * which matters because they share the same host and connection pool.
 *
 * Failures are non-fatal: the screens fall back to their own loads, and the
 * home address falls back to the last synced value or the built-in default.
 */
class SparkApplication : Application() {

    private val prefetchExecutor = Executors.newSingleThreadExecutor()

    override fun onCreate() {
        super.onCreate()

        // Never blocks startup: the lists are only needed once a screen opens.
        prefetchExecutor.execute {
            val context = applicationContext
            try {
                NewsRepository.refreshNews(context)
            } catch (e: Exception) {
                AppLog.w(TAG, "News prefetch failed", e)
            }
            try {
                ContactRepository.refreshContacts(context)
            } catch (e: Exception) {
                AppLog.w(TAG, "Contact prefetch failed", e)
            }
            // Automatic home-address sync runs last so a slow domain request
            // cannot delay the content prefetch above. Skipped when the user
            // set a custom address, so it is never overwritten silently.
            try {
                HomeUrlRepository.syncHomeUrl(context)
            } catch (e: Exception) {
                AppLog.w(TAG, "Home address sync failed", e)
            }
        }
    }

    private companion object {
        const val TAG = "SparkApplication"
    }
}
