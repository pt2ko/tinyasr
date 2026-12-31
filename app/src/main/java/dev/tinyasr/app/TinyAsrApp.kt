package dev.tinyasr.app

import android.app.Application
import android.content.Context
import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Installs a lightweight crash recorder so any unexpected exception is saved
 * to [getFilesDir]/last_crash.txt and shown cleanly inside the app on the next
 * launch instead of looping on Android's generic "clear cache" dialog.
 */
class TinyAsrApp : Application() {

    override fun onCreate() {
        super.onCreate()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        val crashFile = File(filesDir, CRASH_FILE)

        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                writeCrash(crashFile, thread, throwable)
            } catch (_: Throwable) {
                // Never mask the original failure.
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    companion object {
        private const val TAG = "tinyasr"
        private const val CRASH_FILE = "last_crash.txt"
        private const val MAX_CRASH_BYTES = 16 * 1024

        private fun writeCrash(file: File, thread: Thread?, t: Throwable) {
            val sw = StringWriter()
            PrintWriter(sw).use { pw ->
                val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
                pw.println("$stamp  thread=${thread?.name ?: "unknown"}")
                t.printStackTrace(pw)
                pw.flush()
            }
            val trace = sw.toString()
            Log.e(TAG, "uncaught exception:\n$trace")
            try {
                FileOutputStream(file, false).use { os ->
                    os.write(trace.toByteArray(Charsets.UTF_8))
                    os.flush()
                }
            } catch (_: Throwable) {
                // ignore
            }
        }

        fun readLastCrash(context: Context): String? {
            val file = File(context.filesDir, CRASH_FILE)
            if (!file.isFile || file.length() == 0L) return null
            return try {
                FileInputStream(file).use { input ->
                    val cap = minOf(file.length(), MAX_CRASH_BYTES.toLong()).toInt()
                    val buf = ByteArray(cap)
                    var off = 0
                    while (off < cap) {
                        val n = input.read(buf, off, cap - off)
                        if (n < 0) break
                        off += n
                    }
                    String(buf, 0, off, Charsets.UTF_8)
                }
            } catch (_: Throwable) {
                null
            }
        }

        fun clearLastCrash(context: Context) {
            val file = File(context.filesDir, CRASH_FILE)
            if (file.exists()) {
                file.delete()
            }
        }
    }
}
