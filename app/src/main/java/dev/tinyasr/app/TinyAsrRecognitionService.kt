package dev.tinyasr.app

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import java.io.File
import java.util.Locale

import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors

/**
 * Exposes tinyasr as an Android system `RecognitionService` for offline
 * dictation across keyboards and voice inputs.
 */
class TinyAsrRecognitionService : RecognitionService() {

    private val sessionLock = Any()
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "tinyasr-stt")
    }

    @Volatile
    private var active: Session? = null

    override fun onStartListening(recognizerIntent: Intent?, callback: Callback) {
        val lang = pickLanguage(recognizerIntent)
        val session = Session(callback)
        synchronized(sessionLock) {
            active?.let { prev ->
                prev.discard = true
                prev.stop = true
            }
            active = session
        }
        worker.execute { session.run(lang) }
    }

    override fun onStopListening(callback: Callback) {
        synchronized(sessionLock) {
            active?.stop = true
        }
    }

    override fun onCancel(callback: Callback) {
        synchronized(sessionLock) {
            active?.let { s ->
                s.discard = true
                s.stop = true
            }
            active = null
        }
    }

    override fun onDestroy() {
        synchronized(sessionLock) {
            active?.let { s ->
                s.discard = true
                s.stop = true
            }
            active = null
        }
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun preferredPack(): File? {
        val packs = ModelStore.packs(this)
        if (packs.isEmpty()) return null
        val saved = Prefs(this).lastPack()
        return packs.firstOrNull { it.name == saved } ?: packs.first()
    }

    private inner class Session(private val callback: Callback) {
        @Volatile
        var stop = false

        @Volatile
        var discard = false

        @Volatile
        var lastActivity = 0L

        private val audioQueue = ConcurrentLinkedQueue<FloatArray>()
        private var sessionHandle = 0L

        fun run(requestedLang: String) {
            val mic = MicCapture()
            var models = 0L
            try {
                if (discard || stop) return
                if (!TinyAsr.isAvailable) {
                    safeError(SpeechRecognizer.ERROR_SERVER)
                    return
                }
                val prefs = Prefs(this@TinyAsrRecognitionService)
                val pack = preferredPack()
                val vadFile = ModelStore.vad(this@TinyAsrRecognitionService)
                if (pack == null || !vadFile.isFile || vadFile.length() == 0L) {
                    safeError(SpeechRecognizer.ERROR_SERVER)
                    return
                }
                TinyAsr.nativePinFast()
                models = TinyAsr.load(pack.absolutePath, vadFile.absolutePath, prefs.threadCount())
                if (models == 0L) {
                    Log.e(TAG, "service load failed: ${TinyAsr.lastErrorOrNull()}")
                    safeError(SpeechRecognizer.ERROR_SERVER)
                    return
                }
                if (discard || stop) return

                val effectiveLang = requestedLang.ifEmpty { prefs.choiceFor(pack) ?: "" }
                val chosen = resolveLanguage(models, effectiveLang)
                val beam = 0 // Greedy decode keeps real-time system dictation lag-free
                try {
                    callback.readyForSpeech(Bundle())
                    callback.beginningOfSpeech()
                } catch (_: Throwable) {
                    return
                }

                sessionHandle = TinyAsr.nativeSessionNew(models, chosen, beam)
                if (sessionHandle == 0L) {
                    Log.e(TAG, "service session failed: ${TinyAsr.lastErrorOrNull()}")
                    safeError(SpeechRecognizer.ERROR_SERVER)
                    return
                }
                if (discard || stop) return

                lastActivity = SystemClock.elapsedRealtime()
                val sink = Sink()
                val enhance = prefs.audioEnhance()
                val dcBlocker = AudioDsp.DcBlocker(16000)

                // Keep urgent audio callback lightweight: copy PCM16 -> float queue only.
                mic.start { pcm, length, _ ->
                    if (stop || discard) return@start
                    val samples = Engine.pcm16ToFloat(pcm, length)
                    if (audioQueue.size < MAX_QUEUED_CHUNKS) {
                        audioQueue.add(samples)
                    }
                }

                val start = SystemClock.elapsedRealtime()
                val batch = ArrayList<FloatArray>(5)
                while (!stop && !discard) {
                    drainBatch(batch, dcBlocker, enhance, sink)
                    val now = SystemClock.elapsedRealtime()
                    if (now - start > MAX_MS || now - lastActivity > STOP_AFTER_SILENCE_MS) {
                        break
                    }
                    if (audioQueue.isEmpty()) {
                        try {
                            Thread.sleep(24)
                        } catch (_: InterruptedException) {
                            break
                        }
                    }
                }

                mic.stop()
                if (discard) return

                // Flush any remaining mic chunks captured right before stop.
                while (audioQueue.isNotEmpty() && !discard) {
                    drainBatch(batch, dcBlocker, enhance, sink)
                }
                if (discard) return

                val tailPad = FloatArray(AudioDsp.LIVE_TAIL_SILENCE_SAMPLES)
                sink.apply(TinyAsr.nativeSessionPush(sessionHandle, tailPad, tailPad.size))
                sink.apply(TinyAsr.nativeSessionFinish(sessionHandle))

                val finalText = sink.committedText().trim().ifEmpty { sink.partial.trim() }
                val result = Bundle().apply {
                    putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(finalText))
                    putFloatArray(
                        SpeechRecognizer.CONFIDENCE_SCORES,
                        floatArrayOf(if (finalText.isEmpty()) 0f else 1f)
                    )
                }
                try {
                    callback.results(result)
                    callback.endOfSpeech()
                } catch (_: Throwable) {
                    // Client disconnected.
                }
            } catch (t: Throwable) {
                Log.e(TAG, "recognition failed", t)
                if (!discard) {
                    safeError(SpeechRecognizer.ERROR_CLIENT)
                }
            } finally {
                mic.stop()
                audioQueue.clear()
                if (sessionHandle != 0L) {
                    TinyAsr.nativeSessionFree(sessionHandle)
                    sessionHandle = 0L
                }
                if (models != 0L) {
                    TinyAsr.nativeFree(models)
                }
                synchronized(sessionLock) {
                    if (active === this) active = null
                }
            }
        }

        private fun drainBatch(
            batch: ArrayList<FloatArray>,
            dcBlocker: AudioDsp.DcBlocker,
            enhance: Boolean,
            sink: Sink
        ) {
            batch.clear()
            var total = 0
            while (batch.size < 5) {
                val next = audioQueue.poll() ?: break
                batch.add(next)
                total += next.size
            }
            if (total == 0) return

            val merged = if (batch.size == 1) {
                batch[0]
            } else {
                FloatArray(total).also { dst ->
                    var off = 0
                    for (arr in batch) {
                        System.arraycopy(arr, 0, dst, off, arr.size)
                        off += arr.size
                    }
                }
            }
            if (enhance) dcBlocker.processInPlace(merged, merged.size)

            val json = TinyAsr.nativeSessionPush(sessionHandle, merged, merged.size)
            if (sink.apply(json)) {
                lastActivity = SystemClock.elapsedRealtime()
                val combined = sink.combinedText()
                if (combined.isNotEmpty()) {
                    val b = Bundle().apply {
                        putStringArrayList(
                            SpeechRecognizer.RESULTS_RECOGNITION,
                            arrayListOf(combined)
                        )
                    }
                    try {
                        callback.partialResults(b)
                    } catch (_: Throwable) {
                        stop = true
                    }
                }
            }
        }

        private fun safeError(code: Int) {
            try {
                callback.error(code)
            } catch (_: Throwable) {
                // Client disconnected.
            }
        }

        private inner class Sink {
            private val committed = StringBuilder()

            @Volatile
            var partial = ""

            fun committedText(): String = committed.toString()

            fun combinedText(): String {
                val p = partial.trim()
                if (p.isEmpty()) return committed.toString().trim()
                if (committed.isEmpty()) return p
                val merged = StringBuilder(committed.length + p.length + 1)
                merged.append(committed)
                Transcript.appendToken(merged, p)
                return merged.toString().trim()
            }

            fun apply(json: String?): Boolean {
                if (json.isNullOrEmpty() || json.length <= 2) return false
                var changed = false
                Transcript.dispatch(
                    json,
                    object : Transcript.Sink {
                        override fun commit(text: String) {
                            Transcript.appendToken(committed, text)
                            changed = true
                        }

                        override fun partial(text: String) {
                            if (text != partial) changed = true
                            partial = text
                        }

                        override fun language(lang: String) {
                            changed = true
                        }
                    }
                )
                return changed
            }
        }
    }

    companion object {
        private const val TAG = "tinyasr"
        private const val MAX_MS = 60_000L
        private const val STOP_AFTER_SILENCE_MS = 4_000L
        private const val MAX_QUEUED_CHUNKS = 48

        private fun pickLanguage(intent: Intent?): String {
            var tag = intent?.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE) ?: return ""
            val dash = tag.indexOf('-')
            if (dash > 0) tag = tag.substring(0, dash)
            val underscore = tag.indexOf('_')
            if (underscore > 0) tag = tag.substring(0, underscore)
            return tag.lowercase(Locale.ROOT)
        }

        private fun resolveLanguage(models: Long, wanted: String): String? {
            val count = TinyAsr.nativeLangCount(models)
            if (count <= 0) return null
            if (wanted.isNotEmpty()) {
                for (i in 0 until count) {
                    val code = TinyAsr.nativeLang(models, i)
                    if (code != null && code.equals(wanted, ignoreCase = true)) {
                        return code
                    }
                }
            }
            return TinyAsr.nativeLang(models, 0)
        }
    }
}
