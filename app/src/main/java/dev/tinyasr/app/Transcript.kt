package dev.tinyasr.app

import org.json.JSONArray

/**
 * Turns the recognizer's JSON event array into cleanly punctuated display text,
 * with zero-allocation word counting for smooth 120 Hz UI updates.
 *
 * Event types (from `include/tinyasr.h`):
 * - `{"type":"commit","words":[{"text":..,"start":..,"end":..}]}`
 * - `{"type":"partial","open":[...],"tail":[...]}`
 * - `{"type":"language","lang":"uk"}`
 * - `{"type":"eou","at":..,"p":..}`
 */
object Transcript {

    interface Sink {
        fun commit(text: String)
        fun partial(text: String)
        fun language(lang: String)
    }

    /** Returns true when the event array contained text or partial updates. */
    fun dispatch(json: String?, sink: Sink): Boolean {
        if (json.isNullOrEmpty() || json.length <= 2) return false
        val events = JSONArray(json)
        var active = false
        for (i in 0 until events.length()) {
            val event = events.optJSONObject(i) ?: continue
            when (event.optString("type")) {
                "commit" -> {
                    val text = join(event.optJSONArray("words"))
                    if (text.isNotEmpty()) {
                        sink.commit(text)
                        active = true
                    }
                }
                "partial" -> {
                    val openArr = event.optJSONArray("open")
                    val tailArr = event.optJSONArray("tail")
                    val open = join(openArr)
                    val tail = join(tailArr)
                    val combined = when {
                        open.isEmpty() -> tail
                        tail.isEmpty() -> open
                        else -> {
                            val firstTail = tailArr?.optJSONObject(0)
                            val glue = firstTail?.optBoolean("join", false) ?: false
                            if (glue || isAttachedPunctuation(tail)) open + tail else "$open $tail"
                        }
                    }
                    sink.partial(combined)
                    if (combined.isNotEmpty()) active = true
                }
                "language" -> sink.language(event.optString("lang"))
            }
        }
        return active
    }

    /** Appends [text] to [sb] with clean spacing and smart punctuation attachment. */
    fun appendToken(sb: StringBuilder, text: String, forceJoin: Boolean = false) {
        if (text.isEmpty()) return
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        if (sb.isNotEmpty()) {
            val lastChar = sb[sb.length - 1]
            val needsNoSpace = forceJoin ||
                lastChar == ' ' ||
                lastChar == '\n' ||
                lastChar == '(' ||
                lastChar == '[' ||
                lastChar == '“' ||
                isAttachedPunctuation(trimmed)
            if (!needsNoSpace) {
                sb.append(' ')
            }
        }
        sb.append(trimmed)
    }

    /** Joins words with spaces unless a word requests `join: true` or starts with closing punctuation. */
    fun join(words: JSONArray?): String {
        if (words == null) return ""
        val sb = StringBuilder()
        for (i in 0 until words.length()) {
            val word = words.optJSONObject(i) ?: continue
            val text = word.optString("text")
            if (text.isEmpty()) continue
            appendToken(sb, text, forceJoin = word.optBoolean("join", false))
        }
        return sb.toString()
    }

    /** Zero-allocation O(n) word counter safe to call on the UI thread during streaming. */
    fun countWords(cs: CharSequence): Int {
        var count = 0
        var inWord = false
        val len = cs.length
        for (i in 0 until len) {
            val isSpace = Character.isWhitespace(cs[i])
            if (!isSpace && !inWord) {
                count++
                inWord = true
            } else if (isSpace) {
                inWord = false
            }
        }
        return count
    }

    /** Punctuation that should hug the preceding word (includes Bengali danda `।` and double danda `॥`). */
    private fun isAttachedPunctuation(token: String): Boolean {
        if (token.isEmpty()) return false
        return when (token[0]) {
            '.', ',', '!', '?', ':', ';', '…', ')', ']', '}', '%', '”', '’',
            '\u0964', '\u0965', // Bengali / Devanagari danda & double danda
            '\u060C', '\u061B', '\u061F' -> true // Arabic comma, semicolon, question mark
            else -> false
        }
    }
}
