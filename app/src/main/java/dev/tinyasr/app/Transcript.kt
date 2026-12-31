package dev.tinyasr.app

import org.json.JSONArray

/**
 * Turns the recognizer's JSON event array into displayable text.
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
                            if (glue) open + tail else "$open $tail"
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

    /** Joins words with spaces unless a word requests `join: true`. */
    fun join(words: JSONArray?): String {
        if (words == null) return ""
        val sb = StringBuilder()
        for (i in 0 until words.length()) {
            val word = words.optJSONObject(i) ?: continue
            val text = word.optString("text")
            if (text.isEmpty()) continue
            if (sb.isNotEmpty() && !word.optBoolean("join", false)) {
                sb.append(' ')
            }
            sb.append(text)
        }
        return sb.toString()
    }
}
