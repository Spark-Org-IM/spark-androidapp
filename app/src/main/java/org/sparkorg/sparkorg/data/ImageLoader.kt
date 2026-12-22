package org.sparkorg.sparkorg.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Minimal asynchronous image loader.
 *
 * The project deliberately ships no image library, so this class covers the
 * single use case we need: load a remote image once, cache it in memory and on
 * disk, and hand it back on the main thread. A view tag guards against
 * recycled views showing a stale bitmap.
 *
 * The disk layer exists so the drawer can paint the previous avatar before
 * the profile request returns (and after a cold start, when the memory cache
 * is empty). Pass `refresh = true` for an avatar that may change under the
 * same URL: the cached bitmap is shown immediately, then the network copy
 * replaces it and is written back to both caches.
 */
object ImageLoader {

    private const val TAG = "ImageLoader"
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 10_000
    private const val DISK_DIR = "image-cache"

    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newFixedThreadPool(4)

    /** Roughly one eighth of the available heap, expressed in kilobytes. */
    private val cache = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 1024 / 8).toInt()
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    /**
     * Loads [url] into [view] on the main thread.
     *
     * Any previous request for the same view is cancelled by overwriting its
     * tag, so fast scrolling never shows the wrong picture. When
     * [placeholderResId] is supplied it is shown immediately and remains if the
     * download fails (used by the drawer avatar).
     *
     * With [refresh] set, a cached bitmap is still shown first but is followed
     * by a fresh download so the cache tracks server-side changes.
     */
    fun load(
        view: ImageView,
        url: String,
        placeholderResId: Int? = null,
        refresh: Boolean = false
    ) {
        val token = AtomicInteger()
        view.tag = token
        if (placeholderResId != null) {
            view.setImageResource(placeholderResId)
        } else {
            view.setImageDrawable(null)
        }

        val memory = synchronized(cache) { cache.get(url) }
        if (memory != null) {
            view.setImageBitmap(memory)
            if (!refresh) return
        }

        val appContext = view.context.applicationContext
        executor.execute {
            // A stale request must not touch the disk cache any more.
            if (view.tag !== token) return@execute

            if (memory == null) {
                val fromDisk = readDisk(appContext, url)
                if (fromDisk != null) {
                    synchronized(cache) { cache.put(url, fromDisk) }
                    mainHandler.post {
                        if (view.tag === token) view.setImageBitmap(fromDisk)
                    }
                    if (!refresh) return@execute
                }
            }

            val downloaded = download(url) ?: return@execute
            writeDisk(appContext, url, downloaded)
            synchronized(cache) { cache.put(url, downloaded) }
            mainHandler.post {
                // Skip if the view was recycled for another URL in the meantime.
                if (view.tag === token) view.setImageBitmap(downloaded)
            }
        }
    }

    /** Cancels any pending result for [view] without clearing the current bitmap. */
    fun cancel(view: ImageView) {
        view.tag = AtomicInteger()
    }

    private fun download(url: String): Bitmap? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Accept", "image/*")
            }
            if (connection.responseCode != HttpURLConnection.HTTP_OK) return null
            connection.inputStream.use { BitmapFactory.decodeStream(it) }
        } catch (e: Exception) {
            AppLog.w(TAG, "Error fetching $url", e)
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun diskFile(context: Context, url: String): File {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(url.toByteArray(Charsets.UTF_8))
        val name = digest.joinToString("") { "%02x".format(it) }
        return File(File(context.cacheDir, DISK_DIR), name)
    }

    private fun readDisk(context: Context, url: String): Bitmap? = try {
        val file = diskFile(context, url)
        if (file.isFile) BitmapFactory.decodeFile(file.absolutePath) else null
    } catch (e: Exception) {
        AppLog.w(TAG, "Error reading cached image $url", e)
        null
    }

    private fun writeDisk(context: Context, url: String, bitmap: Bitmap) {
        try {
            val file = diskFile(context, url)
            file.parentFile?.mkdirs()
            // Write to a private temp file first so a concurrent reader never
            // sees a half-written bitmap.
            val temp = File(file.parentFile, "${file.name}.${Thread.currentThread().id}.tmp")
            temp.outputStream().use { output ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
            }
            if (!temp.renameTo(file)) temp.delete()
        } catch (e: Exception) {
            AppLog.w(TAG, "Error caching image $url", e)
        }
    }
}
