package dev.tinyasr.app

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Writes transcripts to app-scoped storage and produces shareable `content://` URIs. */
object ShareFiles {
    private const val TAG = "tinyasr"

    fun newTranscript(context: Context, text: String): File {
        var dir = context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: context.filesDir
        if (!dir.isDirectory && !dir.mkdirs()) {
            dir = context.cacheDir
        }
        pruneOldTranscripts(dir)
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val out = File(dir, "transcript-$stamp.txt")
        FileOutputStream(out).use { os ->
            os.write(text.toByteArray(Charsets.UTF_8))
        }
        return out
    }

    private fun pruneOldTranscripts(dir: File) {
        val cutoff = System.currentTimeMillis() - 24L * 60L * 60L * 1000L
        dir.listFiles()?.forEach { f ->
            if (f.isFile && f.name.startsWith("transcript-") && f.name.endsWith(".txt") && f.lastModified() < cutoff) {
                f.delete()
            }
        }
    }

    fun shareUri(context: Context, file: File): Uri? = try {
        FileProvider.getUriForFile(context, file)
    } catch (t: Throwable) {
        Log.w(TAG, "no shareable uri for $file", t)
        null
    }
}
