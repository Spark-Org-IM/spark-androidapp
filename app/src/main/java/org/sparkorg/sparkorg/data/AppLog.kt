package org.sparkorg.sparkorg.data

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Central logging entry point with a privacy split.
 *
 *  - Verbose (`d` / `i`) runs only while "record logs" is enabled in Settings.
 *    The user opted in, so these lines may contain details such as URLs.
 *  - Warnings and errors (`w` / `e`) are always written so a problem can be
 *    diagnosed after the fact. They are sanitised first: e-mail addresses,
 *    bearer/session tokens, `spark_…` tokens and query strings are replaced.
 *
 * Everything also goes to logcat; the file copy exists so Settings can export
 * a tar for a bug report. Call [init] once with an application context.
 */
object AppLog {

    private const val TAG = "SparkLog"
    private const val LOG_DIR = "logs"
    private const val LOG_FILE = "spark.log"
    private const val ROTATED_FILE = "spark.1.log"

    /** Rotate at 512 KiB; two files are kept, enough for a recent timeline. */
    private const val MAX_BYTES = 512L * 1024L

    /** Very long messages are cut so one bad request cannot flood the file. */
    private const val MAX_LINE = 4000

    @Volatile
    private var context: Context? = null

    private val writeLock = Any()
    private val stamp = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    private val emailPattern =
        Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""")
    private val sparkTokenPattern = Regex("""spark_[A-Za-z0-9._-]{6,}""")
    private val authPattern = Regex("""(?i)\b(authorization|bearer)\b\s*[:=]?\s*\S+""")
    private val secretParamPattern =
        Regex("""(?i)\b(token|secret|password|passwd|pwd|session|code|key)=([^&\s]+)""")
    private val urlQueryPattern = Regex("""(https?://[^\s?]+)\?[^\s]*""")

    /** Binds the application context and writes a one-time session marker. */
    fun init(appContext: Context) {
        val app = appContext.applicationContext
        val first = context == null
        context = app
        if (!first) return
        append(
            "I",
            TAG,
            "session start: ${app.packageName} v${BuildInfo.versionName} " +
                "(Android ${android.os.Build.VERSION.SDK_INT})"
        )
    }

    /** Returns true when verbose logging is enabled in Settings. */
    fun isEnabled(): Boolean {
        val ctx = context ?: return false
        return SettingsRepository.isLoggingEnabled(ctx)
    }

    /** Verbose message; dropped unless the user enabled logging. */
    fun d(tag: String, message: String) {
        if (!isEnabled()) return
        Log.d(tag, message)
        append("D", tag, message, sanitise = false)
    }

    /** Verbose info; dropped unless the user enabled logging. */
    fun i(tag: String, message: String) {
        if (!isEnabled()) return
        Log.i(tag, message)
        append("I", tag, message, sanitise = false)
    }

    /** Warning; always recorded, sanitised. */
    fun w(tag: String, message: String) {
        Log.w(tag, message)
        append("W", tag, message)
    }

    /** Warning with a stack trace; always recorded, sanitised. */
    fun w(tag: String, message: String, throwable: Throwable) {
        Log.w(tag, message, throwable)
        append("W", tag, message, throwable)
    }

    /** Error; always recorded, sanitised. */
    fun e(tag: String, message: String) {
        Log.e(tag, message)
        append("E", tag, message)
    }

    /** Error with a stack trace; always recorded, sanitised. */
    fun e(tag: String, message: String, throwable: Throwable) {
        Log.e(tag, message, throwable)
        append("E", tag, message, throwable)
    }

    /** Removes personal data and credentials from a line before it is stored. */
    fun sanitize(text: String): String = text
        .replace(urlQueryPattern, "$1?<redacted>")
        .replace(emailPattern, "<email>")
        .replace(sparkTokenPattern, "spark_<redacted>")
        .replace(authPattern, "authorization=<redacted>")
        .replace(secretParamPattern, "$1=<redacted>")

    private fun append(
        level: String,
        tag: String,
        message: String,
        throwable: Throwable? = null,
        // Verbose lines were explicitly opted into, so they keep their detail.
        sanitise: Boolean = true
    ) {
        val ctx = context ?: return
        val body = if (throwable == null) {
            message
        } else {
            message + "\n" + Log.getStackTraceString(throwable)
        }
        val safe = (if (sanitise) sanitize(body) else body).take(MAX_LINE)
        val stampText = synchronized(stamp) { stamp.format(Date()) }
        val line = "$stampText $level/$tag: $safe\n"

        val dir = File(ctx.filesDir, LOG_DIR).apply { mkdirs() }
        val file = File(dir, LOG_FILE)
        synchronized(writeLock) {
            rotateIfNeeded(dir, file)
            try {
                file.appendText(line)
            } catch (_: Exception) {
                // Logging must never crash the caller.
            }
        }
    }

    private fun rotateIfNeeded(dir: File, file: File) {
        if (file.length() < MAX_BYTES) return
        try {
            val rotated = File(dir, ROTATED_FILE)
            if (rotated.exists()) rotated.delete()
            file.renameTo(rotated)
        } catch (_: Exception) {
            // Ignore: the next write simply appends to the existing file.
        }
    }

    /** Small indirection so AppLog does not depend on BuildConfig in tests. */
    private object BuildInfo {
        val versionName: String
            get() = try {
                org.sparkorg.sparkorg.BuildConfig.VERSION_NAME
            } catch (_: Throwable) {
                "?"
            }
    }
}
