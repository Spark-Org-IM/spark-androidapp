package org.sparkorg.sparkorg

import android.app.Application
import org.sparkorg.sparkorg.data.AppLog
import org.sparkorg.sparkorg.data.ContactRepository
import org.sparkorg.sparkorg.data.NewsRepository
import java.util.concurrent.Executors

/**
 * Application entry point.
 *
 * Launches a one-shot background prefetch of the news and contact lists so the
 * list screens can render from [org.sparkorg.sparkorg.data.ContentCache] on the
 * next visit instead of showing a spinner. A single-thread executor keeps the
 * two requests sequential, which matters because they share the same host and
 * connection pool.
 *
 * Prefetch failures are non-fatal: the screens fall back to their own loads.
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
        }
    }

    private companion object {
        const val TAG = "SparkApplication"
    }
}
