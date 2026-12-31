package dev.tinyasr.app

import android.content.Context
import java.io.File

/**
 * Typed access to persisted app preferences, including the last transcript,
 * per-pack language choices, and crash recovery markers.
 */
class Prefs(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(NAME, Context.MODE_PRIVATE)

    // --- last result ---

    fun lastText(): String = prefs.getString(KEY_LAST_TEXT, "") ?: ""

    fun lastMeta(): String = prefs.getString(KEY_LAST_META, "") ?: ""

    fun setLastResult(text: String, meta: String) {
        prefs.edit()
            .putString(KEY_LAST_TEXT, text)
            .putString(KEY_LAST_META, meta)
            .apply()
    }

    // --- crash marker ---

    /** Written synchronously with commit() right before a native call; cleared right after. */
    fun markInflight(what: String) {
        prefs.edit().putString(KEY_INFLIGHT, what).commit()
    }

    fun clearInflight() {
        prefs.edit().remove(KEY_INFLIGHT).commit()
    }

    /** Returns and clears the marker left if the previous process died inside native code. */
    fun takeInflight(): String? {
        val value = prefs.getString(KEY_INFLIGHT, null) ?: return null
        prefs.edit().remove(KEY_INFLIGHT).commit()
        return value
    }

    fun bumpCrash(inflight: String): Int {
        val crashes = prefs.getInt(KEY_CRASHES, 0) + 1
        prefs.edit()
            .putInt(KEY_CRASHES, crashes)
            .putString(KEY_LAST_CRASH, inflight)
            .commit()
        return crashes
    }

    fun lastCrash(): String? = prefs.getString(KEY_LAST_CRASH, null)

    fun clearCrashState() {
        prefs.edit()
            .putInt(KEY_CRASHES, 0)
            .putBoolean(KEY_SAFE_MODE, false)
            .remove(KEY_LAST_CRASH)
            .apply()
    }

    fun safeMode(): Boolean = prefs.getBoolean(KEY_SAFE_MODE, false)

    fun setSafeMode(on: Boolean) {
        prefs.edit().putBoolean(KEY_SAFE_MODE, on).apply()
    }

    // --- per pack ---

    fun lastPack(): String? = prefs.getString(KEY_LAST_PACK, null)

    fun setLastPack(name: String) {
        prefs.edit().putString(KEY_LAST_PACK, name).apply()
    }

    fun choiceFor(pack: File): String? = prefs.getString(KEY_LANG_PREFIX + pack.name, null)

    fun setChoice(pack: File, lang: String) {
        prefs.edit().putString(KEY_LANG_PREFIX + pack.name, lang).apply()
    }

    fun langsFor(pack: File): String = prefs.getString(KEY_LANGS_PREFIX + pack.name, "") ?: ""

    fun setLangs(pack: File, csv: String) {
        prefs.edit().putString(KEY_LANGS_PREFIX + pack.name, csv).apply()
    }

    fun clearPack(name: String) {
        val editor = prefs.edit()
            .remove(KEY_LANG_PREFIX + name)
            .remove(KEY_LANGS_PREFIX + name)
        if (prefs.getString(KEY_LAST_PACK, null) == name) {
            editor.remove(KEY_LAST_PACK)
        }
        editor.apply()
    }

    companion object {
        private const val NAME = "tinyasr"
        private const val KEY_LAST_TEXT = "last_text"
        private const val KEY_LAST_META = "last_meta"
        private const val KEY_INFLIGHT = "inflight"
        private const val KEY_LAST_CRASH = "last_crash"
        private const val KEY_CRASHES = "crashes"
        private const val KEY_SAFE_MODE = "safe_mode"
        private const val KEY_LAST_PACK = "last_pack"
        private const val KEY_LANG_PREFIX = "lang:"
        private const val KEY_LANGS_PREFIX = "langs:"
    }
}
