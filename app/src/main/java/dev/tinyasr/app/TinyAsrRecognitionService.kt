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

/**
 * Exposes tinyasr as an Android system `RecognitionService` for offline
 * dictation across keyboards and voice inputs.
 */
class TinyAsrRecognitionService : RecognitionService() {

    @Volatile
    private var active: Session? = null

    override fun onStartListening(recognizerIntent: Intent?, callback: Callback) {
        val lang = pickLanguage(recognizerIntent)
        val session = Session(callback)
        active = session
        Thread({ session.run(lang) }, "tinyasr-stt").start()
    }

    override fun onStopListening(callback: Callback) {
        active?.stop = true
    }

    override fun onCancel(callback: Callback) {
        active?.let { s ->
            s.discard = true
            s.stop = true
        }
        active = null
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

        private var sessionHandle = 0L

        fun run(requestedLang: String) {
            val mic = MicCapture()
            var models = 0L
            try {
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

                val effectiveLang = requestedLang.ifEmpty { prefs.choiceFor(pack) ?: "" }
                val chosen = resolveLanguage(models, effectiveLang)
                val beam = prefs.beamMode().coerceAtMost(4)
                callback.readyForSpeech(Bundle())
                callback.beginningOfSpeech()

                sessionHandle = TinyAsr.nativeSessionNew(models, chosen, beam)
                if (sessionHandle == 0L) {
                    Log.e(TAG, "service session failed: ${TinyAsr.lastErrorOrNull()}")
                    safeError(SpeechRecognizer.ERROR_SERVER)
                    return
                }

                lastActivity = SystemClock.elapsedRealtime()
                val sink = Sink()
                val enhance = prefs.audioEnhance()
                val dcBlocker = AudioDsp.DcBlocker(16000)
                mic.start { pcm, length, _ ->
                    if (stop) return@start
                    try {
                        val samples = Engine.pcm16ToFloat(pcm, length)
                        if (enhance) dcBlocker.processInPlace(samples, samples.size)
                        val json = TinyAsr.nativeSessionPush(sessionHandle, samples, samples.size)
                        if (sink.apply(json)) {
                            lastActivity = SystemClock.elapsedRealtime()
                            val partialText = sink.partial
                            if (partialText.isNotEmpty()) {
                                val b = Bundle().apply {
                                    putStringArrayList(
                                        SpeechRecognizer.RESULTS_RECOGNITION,
                                        arrayListOf(partialText)
                                    )
                                }
                                try {
                                    callback.partialResults(b)
                                } catch (_: Throwable) {
                                    stop = true
                                }
                            }
                        }
                    } catch (t: Throwable) {
                        Log.e(TAG, "push failed", t)
                    }
                }

                val start = SystemClock.elapsedRealtime()
                while (!stop) {
                    val now = SystemClock.elapsedRealtime()
                    if (now - start > MAX_MS || now - lastActivity > STOP_AFTER_SILENCE_MS) {
                        break
                    }
                    Thread.sleep(100)
                }

                mic.stop()
                if (discard) return

                val tailPad = FloatArray(AudioDsp.LIVE_TAIL_SILENCE_SAMPLES)
                sink.apply(TinyAsr.nativeSessionPush(sessionHandle, tailPad, tailPad.size))
                sink.apply(TinyAsr.nativeSessionFinish(sessionHandle))
                val result = Bundle().apply {
                    val text = sink.committed.toString()
                    putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(text))
                    putFloatArray(
                        SpeechRecognizer.CONFIDENCE_SCORES,
                        floatArrayOf(if (text.isEmpty()) 0f else 1f)
                    )
                }
                callback.results(result)
                callback.endOfSpeech()
            } catch (t: Throwable) {
                Log.e(TAG, "recognition failed", t)
                if (!discard) {
                    safeError(SpeechRecognizer.ERROR_CLIENT)
                }
            } finally {
                mic.stop()
                if (sessionHandle != 0L) {
                    TinyAsr.nativeSessionFree(sessionHandle)
                    sessionHandle = 0L
                }
                if (models != 0L) {
                    TinyAsr.nativeFree(models)
                }
                active = null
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
            val committed = StringBuilder()

            @Volatile
            var partial = ""

            fun apply(json: String?): Boolean {
                if (json.isNullOrEmpty() || json.length <= 2) return false
                var changed = false
                Transcript.dispatch(
                    json,
                    object : Transcript.Sink {
                        override fun commit(text: String) {
                            if (committed.isNotEmpty()) committed.append(' ')
                            committed.append(text)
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
