package dev.tinyasr.app

import android.content.Context
import java.io.File
import java.util.Locale

/** Small pure formatting helpers shared by the main screen and dialogs. */
object Formatters {

    fun size(bytes: Long): String = when {
        bytes >= 1024L * 1024L * 1024L ->
            String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
        bytes >= 1024L * 1024L ->
            String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L ->
            String.format(Locale.US, "%.0f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    fun duration(ms: Long): String = if (ms >= 60_000L) {
        val sec = ms / 1000L
        String.format(Locale.US, "%d:%02d", sec / 60L, sec % 60L)
    } else {
        String.format(Locale.US, "%.1fs", ms / 1000.0)
    }

    fun beamLabel(beam: Int): String = if (beam == 0) "greedy" else "beam $beam"

    fun languageLabel(code: String): String {
        val parts = code.split('_', '-').filter { it.isNotEmpty() }
        val base = parts.firstOrNull() ?: return code
        val display = try {
            Locale.forLanguageTag(base).getDisplayLanguage(Locale.ENGLISH)
        } catch (_: Throwable) {
            ""
        }
        val qualifier = if (parts.size > 1) {
            parts.drop(1).joinToString(" ") { p ->
                p.replaceFirstChar { ch ->
                    if (ch.isLowerCase()) ch.titlecase(Locale.ENGLISH) else ch.toString()
                }
            }
        } else {
            ""
        }
        return when {
            display.isNotEmpty() && !display.equals(base, ignoreCase = true) && qualifier.isNotEmpty() ->
                "$code · $display ($qualifier)"
            display.isNotEmpty() && !display.equals(base, ignoreCase = true) ->
                "$code · $display"
            else -> code
        }
    }

    fun describeModelFile(context: Context, prefs: Prefs, file: File): String {
        val fileSize = size(file.length())
        val lower = file.name.lowercase(Locale.ROOT)
        return when {
            lower == ModelStore.VAD -> "${context.getString(R.string.model_role_vad)} · $fileSize"
            lower == ModelStore.LID -> "${context.getString(R.string.model_role_lid)} · $fileSize"
            lower == ModelStore.PAR -> "${context.getString(R.string.model_role_par)} · $fileSize"
            else -> {
                val ver = ModelStore.tzfVersion(file)
                val verTag = if (ver > 0) "TZF$ver · " else ""
                val langs = ModelStore.readLanguages(file).ifEmpty {
                    prefs.langsFor(file).split(',').map { it.trim() }.filter { it.isNotEmpty() }
                }
                val langTag = if (langs.isNotEmpty()) " · ${langs.joinToString(", ")}" else ""
                "$verTag$fileSize$langTag"
            }
        }
    }
}
