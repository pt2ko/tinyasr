package dev.tinyasr.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognizerIntent
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.view.animation.OvershootInterpolator
import android.widget.Button
import android.widget.TextView
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Handles standard Android [RecognizerIntent.ACTION_RECOGNIZE_SPEECH] requests
 * so users can pick **tinyasr** directly in Android's voice-to-text chooser
 * ("Always" / "Just once") across apps and test dictation in one tap.
 *
 * Uses fast greedy streaming (`beam = 0`), optional linear DC-offset filtering,
 * 240 ms trailing silence padding, and smart punctuation attachment.
 */
class SpeechRecognizeActivity : Activity() {

    private val ui = Handler(Looper.getMainLooper())
    private val mic = MicCapture()
    private val queue = ConcurrentLinkedQueue<FloatArray>()
    private val draining = AtomicBoolean(false)
    private val committed = StringBuilder()

    @Volatile
    private var listening = false

    @Volatile
    private var finishing = false

    @Volatile
    private var sessionHandle = 0L

    private var dcBlocker = AudioDsp.DcBlocker(16000)
    private var enhanceAudio = false
    private var lastPartial = ""

    private lateinit var prefs: Prefs
    private lateinit var cardView: View
    private lateinit var promptView: TextView
    private lateinit var timerView: TextView
    private lateinit var statusView: TextView
    private lateinit var textView: TextView
    private lateinit var partialView: TextView
    private lateinit var tapeDeck: TapeDeckMeterView
    private lateinit var doneBtn: Button
    private lateinit var cancelBtn: Button
    private var startMs = 0L

    private val timerTick = object : Runnable {
        override fun run() {
            if (isDestroyed || isFinishing || !listening || finishing) return
            val elapsedMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(0L)
            val sec = elapsedMs / 1000L
            val tenths = (elapsedMs % 1000L) / 100L
            timerView.text = String.format(Locale.US, "%02d:%02d.%d", sec / 60L, sec % 60L, tenths)
            ui.postDelayed(this, 100L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_speech_recognize)
        setFinishOnTouchOutside(true)
        applyDialogWidth()

        prefs = Prefs(this)
        cardView = findViewById(R.id.srCard)
        promptView = findViewById(R.id.srPrompt)
        timerView = findViewById(R.id.srTimer)
        statusView = findViewById(R.id.srStatus)
        textView = findViewById(R.id.srText)
        partialView = findViewById(R.id.srPartial)
        tapeDeck = findViewById(R.id.srTapeDeck)
        doneBtn = findViewById(R.id.srDoneBtn)
        cancelBtn = findViewById(R.id.srCancelBtn)

        cardView.alpha = 0f
        cardView.scaleX = 0.94f
        cardView.scaleY = 0.94f
        cardView.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(240L)
            .setInterpolator(OvershootInterpolator(1.1f))
            .start()

        val prompt = intent?.getStringExtra(RecognizerIntent.EXTRA_PROMPT)?.takeIf { it.isNotBlank() }
        promptView.text = prompt ?: getString(R.string.sr_default_prompt)

        UiMotion.attachPressScale(doneBtn)
        UiMotion.attachPressScale(cancelBtn)
        doneBtn.setOnClickListener {
            UiMotion.haptic(it)
            stopAndReturn()
        }
        cancelBtn.setOnClickListener {
            UiMotion.haptic(it)
            cancelAndClose()
        }

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
            return
        }
        startListening()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyDialogWidth()
    }

    private fun applyDialogWidth() {
        val dm = resources.displayMetrics
        val maxPx = (480f * dm.density).toInt()
        val targetWidth = minOf((dm.widthPixels * 0.90f).toInt(), maxPx).coerceAtLeast(1)
        window?.setLayout(targetWidth, WindowManager.LayoutParams.WRAP_CONTENT)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_MIC) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startListening()
            } else {
                showErrorAndDisableDone(getString(R.string.mic_denied))
            }
        }
    }

    private fun preferredPack(): File? {
        val packs = ModelStore.packs(this)
        if (packs.isEmpty()) return null
        val saved = prefs.lastPack()
        return packs.firstOrNull { it.name == saved } ?: packs.first()
    }

    private fun pickRequestedLang(): String {
        val raw = intent?.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE) ?: return ""
        var tag = raw.trim()
        val dash = tag.indexOf('-')
        if (dash > 0) tag = tag.substring(0, dash)
        val underscore = tag.indexOf('_')
        if (underscore > 0) tag = tag.substring(0, underscore)
        return tag.lowercase(Locale.ROOT)
    }

    private fun resolveLang(wanted: String, available: Array<String>): String {
        if (wanted.isNotEmpty()) {
            available.firstOrNull { it.equals(wanted, ignoreCase = true) }?.let { return it }
        }
        return available.firstOrNull() ?: wanted.ifEmpty { "en" }
    }

    private fun startListening() {
        if (!TinyAsr.isAvailable) {
            showErrorAndDisableDone(TinyAsr.unavailableReason ?: getString(R.string.status_engine_missing))
            return
        }
        val pack = preferredPack()
        if (pack == null) {
            showErrorAndDisableDone(getString(R.string.err_no_pack))
            return
        }
        if (!ModelStore.hasVad(this)) {
            showErrorAndDisableDone(getString(R.string.status_no_vad))
            return
        }

        val wantedLang = pickRequestedLang().ifEmpty { prefs.choiceFor(pack) ?: "" }
        enhanceAudio = prefs.audioEnhance()
        dcBlocker = AudioDsp.DcBlocker(16000)
        committed.setLength(0)
        lastPartial = ""
        textView.text = ""
        partialView.text = ""
        partialView.visibility = View.VISIBLE
        queue.clear()
        draining.set(false)
        listening = true
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        statusView.setText(R.string.live_starting)
        timerView.text = "00:00.0"
        timerView.setTextColor(getColor(R.color.on_surface_subtle))
        doneBtn.isEnabled = false

        Engine.get().setThreads(prefs.threadCount())
        Engine.get().submit(
            packPath = pack.absolutePath,
            job = { handle ->
                if (!listening || finishing) return@submit
                val chosenLang = resolveLang(wantedLang, handle.langs)
                TinyAsr.nativePinFast()
                val session = TinyAsr.nativeSessionNew(handle.models, chosenLang, 0)
                if (session == 0L) {
                    val reason = TinyAsr.lastErrorOrNull() ?: getString(R.string.err_session)
                    throw IllegalStateException(reason)
                }
                if (!listening || finishing) {
                    TinyAsr.nativeSessionFree(session)
                    return@submit
                }
                sessionHandle = session
                postUi {
                    if (!listening || finishing) return@postUi
                    UiMotion.swapText(statusView, getString(R.string.live_running, chosenLang))
                    doneBtn.isEnabled = true
                    tapeDeck.setMode(TapeDeckMeterView.Mode.LIVE)
                    startMs = SystemClock.elapsedRealtime()
                    timerView.setTextColor(getColor(R.color.accent_live))
                    ui.removeCallbacks(timerTick)
                    ui.postDelayed(timerTick, 100L)
                    try {
                        mic.start(::onAudioChunk)
                    } catch (t: Throwable) {
                        Log.e(TAG, "speech activity mic failed", t)
                        showErrorAndDisableDone(t.message ?: t::class.java.simpleName)
                        cleanupSessionOnly()
                    }
                }
            },
            callback = { error ->
                if (error != null && listening && !finishing) {
                    listening = false
                    sessionHandle = 0L
                    postUi { showErrorAndDisableDone(error) }
                }
            }
        )
    }

    private fun onAudioChunk(pcm: ByteArray, length: Int, level: Float) {
        val session = sessionHandle
        if (!listening || finishing || session == 0L) return

        tapeDeck.pushLevel(level)
        val samples = Engine.pcm16ToFloat(pcm, length)
        if (enhanceAudio) {
            dcBlocker.processInPlace(samples, samples.size)
        }
        if (queue.size < 40) {
            queue.add(samples)
        }
        scheduleDrain(session)
    }

    private fun scheduleDrain(session: Long) {
        if (!draining.compareAndSet(false, true)) return
        Engine.get().submit(
            packPath = null,
            job = {
                try {
                    val batch = ArrayList<FloatArray>(5)
                    while (listening && !finishing && sessionHandle == session) {
                        batch.clear()
                        var total = 0
                        while (batch.size < 5) {
                            val next = queue.poll() ?: break
                            batch.add(next)
                            total += next.size
                        }
                        if (total == 0) break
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
                        handleEvents(TinyAsr.nativeSessionPush(session, merged, merged.size))
                    }
                } finally {
                    draining.set(false)
                    if (listening && !finishing && sessionHandle == session && queue.isNotEmpty()) {
                        scheduleDrain(session)
                    }
                }
            }
        )
    }

    private fun handleEvents(json: String?) {
        if (json.isNullOrEmpty() || json.length <= 2) return
        try {
            var changed = false
            var preview: String? = null
            Transcript.dispatch(
                json,
                object : Transcript.Sink {
                    override fun commit(text: String) {
                        Transcript.appendToken(committed, text)
                        changed = true
                    }

                    override fun partial(text: String) {
                        preview = text
                    }

                    override fun language(lang: String) = Unit
                }
            )
            if (changed || preview != null) {
                val textSnapshot = committed.toString()
                val partialSnapshot = preview ?: ""
                lastPartial = partialSnapshot
                postUi {
                    if (textSnapshot.isNotEmpty()) {
                        textView.text = textSnapshot
                    }
                    partialView.text = partialSnapshot
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "speech activity bad events: $json", e)
        }
    }

    private fun stopAndReturn() {
        if (finishing) return
        finishing = true
        listening = false
        doneBtn.isEnabled = false
        cancelBtn.isEnabled = false
        ui.removeCallbacks(timerTick)
        mic.stop()
        tapeDeck.setMode(TapeDeckMeterView.Mode.IDLE)
        UiMotion.swapText(statusView, getString(R.string.sr_finishing))

        val session = sessionHandle
        sessionHandle = 0L
        if (session == 0L) {
            finishWithText(committed.toString().trim())
            return
        }

        Engine.get().submit(
            packPath = null,
            job = {
                try {
                    while (true) {
                        val rem = queue.poll() ?: break
                        handleEvents(TinyAsr.nativeSessionPush(session, rem, rem.size))
                    }
                    val pad = FloatArray(AudioDsp.LIVE_TAIL_SILENCE_SAMPLES)
                    handleEvents(TinyAsr.nativeSessionPush(session, pad, pad.size))
                    handleEvents(TinyAsr.nativeSessionFinish(session))
                } finally {
                    queue.clear()
                    TinyAsr.nativeSessionFree(session)
                }
            },
            callback = {
                val finalText = committed.toString().trim().ifEmpty { lastPartial.trim() }
                postUi { finishWithText(finalText) }
            }
        )
    }

    private fun finishWithText(text: String) {
        window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (text.isNotEmpty()) {
            val out = Intent().apply {
                putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS, arrayListOf(text))
                putExtra(RecognizerIntent.EXTRA_CONFIDENCE_SCORES, floatArrayOf(1f))
            }
            setResult(RESULT_OK, out)
        } else {
            setResult(RESULT_CANCELED)
        }
        finish()
    }

    private fun cancelAndClose() {
        if (finishing) return
        finishing = true
        listening = false
        cleanupSessionOnly()
        setResult(RESULT_CANCELED)
        finish()
    }

    private fun cleanupSessionOnly() {
        ui.removeCallbacks(timerTick)
        mic.stop()
        tapeDeck.setMode(TapeDeckMeterView.Mode.IDLE)
        window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val session = sessionHandle
        sessionHandle = 0L
        if (session != 0L) {
            Engine.get().submit(
                packPath = null,
                job = {
                    queue.clear()
                    TinyAsr.nativeSessionFree(session)
                }
            )
        } else {
            queue.clear()
        }
    }

    private fun showErrorAndDisableDone(message: String) {
        ui.removeCallbacks(timerTick)
        timerView.text = "00:00.0"
        timerView.setTextColor(getColor(R.color.on_surface_subtle))
        tapeDeck.setMode(TapeDeckMeterView.Mode.IDLE)
        doneBtn.isEnabled = false
        statusView.text = getString(R.string.error_prefix, message)
        textView.text = getString(R.string.sr_setup_hint)
        partialView.text = ""
        partialView.visibility = View.GONE
    }

    private fun postUi(action: () -> Unit) {
        ui.post {
            if (!isDestroyed && !isFinishing) {
                action()
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        finishing = true
        listening = false
        cleanupSessionOnly()
    }

    companion object {
        private const val TAG = "tinyasr"
        private const val REQ_MIC = 2001
    }
}
