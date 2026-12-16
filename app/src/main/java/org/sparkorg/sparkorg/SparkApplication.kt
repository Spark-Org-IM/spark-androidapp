package org.sparkorg.sparkorg

import android.app.Application
import org.sparkorg.sparkorg.data.AppLog
import org.sparkorg.sparkorg.data.ContactRepository
import org.sparkorg.sparkorg.data.InstanceSyncService
import org.sparkorg.sparkorg.data.NewsRepository
import org.sparkorg.sparkorg.data.ThemeColorManager
import org.sparkorg.sparkorg.data.push.PushManager
import org.sparkorg.sparkorg.data.push.PushNotifications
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

        // Bind logging before anything else so process-start failures (push
        // registration, address sync) reach the exported log as well.
        AppLog.init(this)

        // No-op below Android 12; below that the built-in theme is used.
        ThemeColorManager.install(this)

        // The channel must exist before the first notification is posted.
        PushNotifications.ensureChannel(this)

        // UnifiedPush asks every client to register on each start so the
        // connector and the distributor stay in sync. Without this a reboot
        // or distributor update can leave a dead endpoint behind even though
        // push is shown as enabled.
        try {
            PushManager.renew(this)
        } catch (e: Exception) {
            AppLog.w(TAG, "Push re-registration failed", e)
        }

        // Never blocks startup: the lists are only needed once a screen opens.
        prefetchExecutor.execute {
            val context = applicationContext

            // Resolve the instance addresses first: the content prefetch below
            // must use the effective main server, not yesterday's address.
            try {
                InstanceSyncService.sync(context)
            } catch (e: Exception) {
                AppLog.w(TAG, "Instance address sync failed", e)
            }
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
            // Recreate a hook that was lost (reinstall, new endpoint, or a
            // sign-in that happened after push was enabled). No-op when push
            // is off or an endpoint has not arrived yet; transient network
            // failures are retried with backoff.
            try {
                PushManager.requestSync(context)
            } catch (e: Exception) {
                AppLog.w(TAG, "Push hook sync failed", e)
            }
        }
    }

    private companion object {
        const val TAG = "SparkApplication"
    }
}
