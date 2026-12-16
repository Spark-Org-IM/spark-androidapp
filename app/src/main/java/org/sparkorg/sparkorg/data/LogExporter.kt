package org.sparkorg.sparkorg.data

import android.content.Context
import android.os.Build
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Packs the app's log files into a tar so they can be shared as one file.
 *
 * The log directory is read as-is: [AppLog] already sanitised everything that
 * was written while verbose logging was off. A small `device.txt` is added so
 * the reader knows which build produced the trace.
 */
object LogExporter {

    private const val LOG_DIR = "logs"
    private const val EXPORT_DIR = "exports"

    /** Creates a tar of the current logs, or null when there is nothing to send. */
    fun export(context: Context): File? {
        val logDir = File(context.filesDir, LOG_DIR)
        val logs = logDir.listFiles()
            ?.filter { it.isFile && it.length() > 0 }
            ?.sortedBy { it.name }
            ?: emptyList()
        if (logs.isEmpty()) return null

        val outDir = File(context.cacheDir, EXPORT_DIR).apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val target = File(outDir, "spark-logs-$stamp.tar")
        FileOutputStream(target).use { output ->
            TarWriter(output).use { tar ->
                for (log in logs) {
                    tar.add(log.name, log.readBytes())
                }
                tar.add("device.txt", deviceInfo(context).toByteArray(Charsets.UTF_8))
            }
        }
        return target
    }

    /** Non-personal build information; no account or device identifier. */
    private fun deviceInfo(context: Context): String = buildString {
        appendLine("app=${context.packageName}")
        appendLine("version=${org.sparkorg.sparkorg.BuildConfig.VERSION_NAME}")
        appendLine("versionCode=${org.sparkorg.sparkorg.BuildConfig.VERSION_CODE}")
        appendLine("android=${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
        appendLine("model=${Build.MANUFACTURER} ${Build.MODEL}")
        appendLine("verboseLogging=${AppLog.isEnabled()}")
    }

    /**
     * Minimal USTAR writer: only regular files with short names are needed,
     * so this avoids pulling in a compression library for one feature.
     */
    private class TarWriter(private val out: OutputStream) : java.io.Closeable {

        fun add(name: String, data: ByteArray) {
            out.write(header(name, data.size))
            out.write(data)
            val padding = (512 - data.size % 512) % 512
            if (padding > 0) out.write(ByteArray(padding))
        }

        private fun header(name: String, size: Int): ByteArray {
            val header = ByteArray(512)
            val safeName = name.take(100)
            safeName.toByteArray(Charsets.UTF_8).copyInto(header, 0)

            writeOctal(header, 100, 8, 0b110_100_100) // 0644
            writeOctal(header, 108, 8, 0)             // uid
            writeOctal(header, 116, 8, 0)             // gid
            writeOctal(header, 124, 12, size.toLong())
            writeOctal(header, 136, 12, System.currentTimeMillis() / 1000)
            // Checksum field starts as spaces, then receives the sum.
            header.fill(' '.code.toByte(), 148, 156)
            header[156] = '0'.code.toByte()           // regular file
            "ustar".toByteArray(Charsets.US_ASCII).copyInto(header, 257)
            header[263] = '0'.code.toByte()           // "00" version
            header[264] = '0'.code.toByte()

            var checksum = 0
            for (byte in header) checksum += byte.toInt() and 0xFF
            val octal = checksum.toString(8).padStart(6, '0') + "\u0000 "
            octal.toByteArray(Charsets.US_ASCII).copyInto(header, 148)
            return header
        }

        private fun writeOctal(header: ByteArray, offset: Int, length: Int, value: Long) {
            val text = value.toString(8).padStart(length - 1, '0') + "\u0000"
            text.toByteArray(Charsets.US_ASCII).copyInto(header, offset)
        }

        override fun close() {
            // Two zero blocks terminate the archive.
            out.write(ByteArray(1024))
            out.flush()
        }
    }
}
