package dev.tinyasr.app

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.speech.RecognizerIntent
import android.text.Html
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : Activity() {

    private val io = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())
    private val recorder = WavRecorder()
    private val mic = MicCapture()
    private val packFiles = ArrayList<File>()
    private val langCodes = ArrayList<String>()

    private lateinit var ambientAurora: AmbientAuroraView
    private lateinit var rootScroll: View
    private lateinit var contentColumn: ViewGroup
    private lateinit var adaptiveTopRow: LinearLayout
    private lateinit var adaptiveBottomRow: LinearLayout
    private lateinit var studioCard: View
    private lateinit var resultCard: View
    private lateinit var modelsCard: View
    private lateinit var moreCard: View
    private lateinit var headerPulseRings: PulseRingsView
    private lateinit var statusDot: View
    private lateinit var crashCard: View
    private lateinit var crashSummary: TextView
    private lateinit var copyCrashBtn: Button
    private lateinit var dismissCrashBtn: Button
    private lateinit var engineBadge: TextView
    private lateinit var vadBadge: TextView
    private lateinit var packBadge: TextView
    private lateinit var lidBadge: TextView
    private lateinit var parBadge: TextView
    private lateinit var timerBadge: TextView
    private lateinit var wordCountView: TextView
    private lateinit var clearBtn: TextView
    private lateinit var packView: Spinner
    private lateinit var langView: Spinner
    private lateinit var beamFastBtn: TextView
    private lateinit var beamBalancedBtn: TextView
    private lateinit var beamAccurateBtn: TextView
    private lateinit var beamHint: TextView
    private lateinit var threadsAutoBtn: TextView
    private lateinit var threads2Btn: TextView
    private lateinit var threads4Btn: TextView
    private lateinit var threads6Btn: TextView
    private lateinit var threadsHint: TextView
    private lateinit var enhanceToggleBtn: TextView
    private lateinit var enhanceHint: TextView
    private lateinit var pickView: Button
    private lateinit var recView: Button
    private lateinit var liveView: Button
    private lateinit var importView: Button
    private lateinit var managePacksBtn: Button
    private lateinit var getModelsBtn: TextView
    private lateinit var saveView: Button
    private lateinit var shareView: Button
    private lateinit var copyView: Button
    private lateinit var sttView: Button
    private lateinit var logView: Button
    private lateinit var aboutBtn: Button
    private lateinit var enableView: Button
    private lateinit var waveform: WaveformView
    private lateinit var progressRow: View
    private lateinit var progress: ProgressBar
    private lateinit var cancelBtn: TextView
    private lateinit var statusView: TextView
    private lateinit var outView: TextView
    private lateinit var partialView: TextView
    private lateinit var metaView: TextView

    @Volatile
    private var live = false

    @Volatile
    private var liveSession = 0L

    @Volatile
    private var transcribingFile = false

    private var uiBusy = false

    private val liveCommitted = StringBuilder()
    private val liveQueue = ConcurrentLinkedQueue<FloatArray>()
    private val liveDraining = AtomicBoolean(false)
    private var liveDcBlocker = AudioDsp.DcBlocker(16000)
    private var liveEnhance = false

    private lateinit var prefs: Prefs
    private var lastCrashTrace: String? = null
    private var sessionStartMs = 0L
    private var dotPulse: ObjectAnimator? = null
    private var lastDotColor = 0
    private var lastDotPulsing = false
    private var lastWordCount = -1
    private var activePackName: String? = null

    private val timerTick = object : Runnable {
        override fun run() {
            if (isDestroyed || isFinishing || (!recorder.isRecording && !live)) {
                timerBadge.visibility = View.GONE
                return
            }
            val elapsedSec = ((SystemClock.elapsedRealtime() - sessionStartMs) / 1000L).coerceAtLeast(0L)
            timerBadge.text = String.format(Locale.US, "%02d:%02d", elapsedSec / 60L, elapsedSec % 60L)
            ui.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Always set content BEFORE touching WindowInsetsController on Android 15 / One UI 7.
        setContentView(R.layout.activity_main)
        configureAmoledEdgeToEdge()

        prefs = Prefs(this)
        Engine.get().setThreads(prefs.threadCount())

        bindViews()
        applySystemInsets()
        applyAdaptiveLayout(resources.configuration)
        showLastCrashIfPresent()

        val last = prefs.lastText()
        outView.text = last.ifEmpty { getString(R.string.empty_state) }
        metaView.text = prefs.lastMeta()
        updateWordCount()

        prefs.takeInflight()?.let { inflight ->
            val crashes = prefs.bumpCrash(inflight)
            prefs.setSafeMode(crashes >= 2)
            ModelStore.log(this, "previous run died during: $inflight")
        }

        wireActions()
        updateBeamSegments(prefs.beamMode())
        updateThreadSegments(prefs.threadCount())
        updateEnhanceToggle(prefs.audioEnhance())

        when {
            prefs.safeMode() -> {
                statusView.setText(R.string.safe_mode_status)
                enableView.visibility = View.VISIBLE
            }
            prefs.lastCrash() != null -> {
                statusView.text = getString(R.string.crashed_before, prefs.lastCrash())
            }
        }

        animateCardsEntrance()

        updateButtons()
        io.execute {
            try {
                ModelStore.installBundled(this)
            } catch (t: Throwable) {
                Log.e(TAG, "bundled model install failed", t)
            }
            postUi(::refreshModels)
        }
        handleShareIntent(intent)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyAdaptiveLayout(newConfig)
        window?.decorView?.let { applyDarkBarIcons(it) }
        rootScroll.requestApplyInsets()
    }

    private fun applyAdaptiveLayout(config: Configuration) {
        val density = resources.displayMetrics.density
        val gapPx = (12f * density).toInt()
        val isWide = config.orientation == Configuration.ORIENTATION_LANDSCAPE ||
            config.screenWidthDp >= 600

        if (isWide) {
            adaptiveTopRow.orientation = LinearLayout.HORIZONTAL
            studioCard.layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1.0f
            )
            resultCard.layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1.12f
            ).apply { marginStart = gapPx }

            adaptiveBottomRow.orientation = LinearLayout.HORIZONTAL
            modelsCard.layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1.15f
            )
            moreCard.layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                0.85f
            ).apply { marginStart = gapPx }
        } else {
            adaptiveTopRow.orientation = LinearLayout.VERTICAL
            studioCard.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            resultCard.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = gapPx }

            adaptiveBottomRow.orientation = LinearLayout.VERTICAL
            modelsCard.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            moreCard.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = gapPx }
        }
    }

    private fun bindViews() {
        ambientAurora = findViewById(R.id.ambientAurora)
        rootScroll = findViewById(R.id.rootScroll)
        contentColumn = findViewById(R.id.contentColumn)
        adaptiveTopRow = findViewById(R.id.adaptiveTopRow)
        adaptiveBottomRow = findViewById(R.id.adaptiveBottomRow)
        studioCard = findViewById(R.id.studioCard)
        resultCard = findViewById(R.id.resultCard)
        modelsCard = findViewById(R.id.modelsCard)
        moreCard = findViewById(R.id.moreCard)
        headerPulseRings = findViewById(R.id.headerPulseRings)
        statusDot = findViewById(R.id.statusDot)
        crashCard = findViewById(R.id.crashCard)
        crashSummary = findViewById(R.id.crashSummary)
        copyCrashBtn = findViewById(R.id.copyCrashBtn)
        dismissCrashBtn = findViewById(R.id.dismissCrashBtn)
        engineBadge = findViewById(R.id.engineBadge)
        vadBadge = findViewById(R.id.vadBadge)
        packBadge = findViewById(R.id.packBadge)
        lidBadge = findViewById(R.id.lidBadge)
        parBadge = findViewById(R.id.parBadge)
        timerBadge = findViewById(R.id.timerBadge)
        wordCountView = findViewById(R.id.wordCount)
        clearBtn = findViewById(R.id.clearBtn)
        packView = findViewById(R.id.pack)
        langView = findViewById(R.id.lang)
        beamFastBtn = findViewById(R.id.beamFastBtn)
        beamBalancedBtn = findViewById(R.id.beamBalancedBtn)
        beamAccurateBtn = findViewById(R.id.beamAccurateBtn)
        beamHint = findViewById(R.id.beamHint)
        threadsAutoBtn = findViewById(R.id.threadsAutoBtn)
        threads2Btn = findViewById(R.id.threads2Btn)
        threads4Btn = findViewById(R.id.threads4Btn)
        threads6Btn = findViewById(R.id.threads6Btn)
        threadsHint = findViewById(R.id.threadsHint)
        enhanceToggleBtn = findViewById(R.id.enhanceToggleBtn)
        enhanceHint = findViewById(R.id.enhanceHint)
        pickView = findViewById(R.id.pick)
        recView = findViewById(R.id.rec)
        liveView = findViewById(R.id.live)
        importView = findViewById(R.id.importBtn)
        managePacksBtn = findViewById(R.id.managePacksBtn)
        getModelsBtn = findViewById(R.id.getModelsBtn)
        saveView = findViewById(R.id.saveBtn)
        shareView = findViewById(R.id.shareBtn)
        copyView = findViewById(R.id.copy)
        sttView = findViewById(R.id.sttBtn)
        logView = findViewById(R.id.logBtn)
        aboutBtn = findViewById(R.id.aboutBtn)
        enableView = findViewById(R.id.enableBtn)
        waveform = findViewById(R.id.waveform)
        progressRow = findViewById(R.id.progressRow)
        progress = findViewById(R.id.prog)
        cancelBtn = findViewById(R.id.cancelBtn)
        statusView = findViewById(R.id.status)
        outView = findViewById(R.id.out)
        partialView = findViewById(R.id.partial)
        metaView = findViewById(R.id.meta)
    }

    private fun wireActions() {
        listOf(pickView, recView, liveView, importView, managePacksBtn, copyView, saveView, shareView)
            .forEach { UiMotion.attachPressScale(it) }

        pickView.setOnClickListener { UiMotion.haptic(it); pickAudio() }
        recView.setOnClickListener { UiMotion.haptic(it); toggleRecording() }
        liveView.setOnClickListener { UiMotion.haptic(it); toggleLive() }
        importView.setOnClickListener { UiMotion.haptic(it); importModels() }
        managePacksBtn.setOnClickListener { UiMotion.haptic(it); showManageModelsDialog() }
        getModelsBtn.setOnClickListener { openModelsPage() }
        saveView.setOnClickListener { UiMotion.haptic(it); UiMotion.pop(it); saveText() }
        shareView.setOnClickListener { UiMotion.haptic(it); UiMotion.pop(it); shareText() }
        copyView.setOnClickListener { UiMotion.haptic(it); UiMotion.pop(it); copyResult() }
        clearBtn.setOnClickListener { UiMotion.haptic(it); clearTranscript() }
        cancelBtn.setOnClickListener {
            UiMotion.haptic(it)
            cancelBtn.isEnabled = false
            statusView.setText(R.string.cancelling)
            Engine.get().cancelFileTranscription()
        }
        logView.setOnClickListener { UiMotion.haptic(it); copyLog() }
        aboutBtn.setOnClickListener { showAboutDialog() }
        enableView.setOnClickListener { UiMotion.haptic(it); enableModels() }
        sttView.setOnClickListener { openSttSettings() }
        copyCrashBtn.setOnClickListener { copyCrashTrace() }
        dismissCrashBtn.setOnClickListener {
            TinyAsrApp.clearLastCrash(this)
            lastCrashTrace = null
            crashCard.visibility = View.GONE
        }

        // Decoding mode (beam search accuracy)
        beamFastBtn.setOnClickListener { selectBeam(it, 0) }
        beamBalancedBtn.setOnClickListener { selectBeam(it, 4) }
        beamAccurateBtn.setOnClickListener { selectBeam(it, 8) }

        // CPU thread scaling (applied immediately to resident engine)
        threadsAutoBtn.setOnClickListener { selectThreads(it, 0) }
        threads2Btn.setOnClickListener { selectThreads(it, 2) }
        threads4Btn.setOnClickListener { selectThreads(it, 4) }
        threads6Btn.setOnClickListener { selectThreads(it, 6) }

        enhanceToggleBtn.setOnClickListener {
            UiMotion.haptic(it)
            UiMotion.pop(it)
            val next = !prefs.audioEnhance()
            prefs.setAudioEnhance(next)
            updateEnhanceToggle(next)
        }

        packView.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (position in packFiles.indices) {
                    val chosen = packFiles[position]
                    if (chosen.name == activePackName && langCodes.isNotEmpty()) return
                    activePackName = chosen.name
                    prefs.setLastPack(chosen.name)
                    showLanguagesFor(chosen)
                    updateCompatibilityStatus(chosen)
                }
            }
        }
    }

    private fun selectBeam(view: View, beam: Int) {
        UiMotion.haptic(view)
        UiMotion.pop(view)
        prefs.setBeamMode(beam)
        updateBeamSegments(beam)
    }

    private fun selectThreads(view: View, threads: Int) {
        UiMotion.haptic(view)
        UiMotion.pop(view)
        prefs.setThreadCount(threads)
        Engine.get().setThreads(threads)
        updateThreadSegments(threads)
    }

    private fun updateBeamSegments(beam: Int) {
        styleSegment(beamFastBtn, beam == 0)
        styleSegment(beamBalancedBtn, beam == 4)
        styleSegment(beamAccurateBtn, beam == 8)
        beamHint.setText(
            when (beam) {
                0 -> R.string.beam_hint_fast
                8 -> R.string.beam_hint_accurate
                else -> R.string.beam_hint_balanced
            }
        )
    }

    private fun updateThreadSegments(threads: Int) {
        styleSegment(threadsAutoBtn, threads == 0)
        styleSegment(threads2Btn, threads == 2)
        styleSegment(threads4Btn, threads == 4)
        styleSegment(threads6Btn, threads == 6)
        threadsHint.text = if (threads == 0) {
            getString(R.string.threads_hint_auto)
        } else {
            getString(R.string.threads_hint_fixed, threads)
        }
    }

    private fun styleSegment(view: TextView, selected: Boolean) {
        view.setBackgroundResource(if (selected) R.drawable.bg_segment_active else R.drawable.bg_segment_idle)
        view.setTextColor(getColor(if (selected) R.color.on_brand else R.color.on_surface_muted))
    }

    private fun updateEnhanceToggle(enabled: Boolean) {
        enhanceToggleBtn.setBackgroundResource(if (enabled) R.drawable.bg_enhance_on else R.drawable.bg_enhance_off)
        enhanceToggleBtn.setText(if (enabled) R.string.enhance_on else R.string.enhance_off)
        enhanceToggleBtn.setTextColor(getColor(if (enabled) R.color.accent_live else R.color.on_surface_muted))
        enhanceHint.setText(if (enabled) R.string.enhance_hint_on else R.string.enhance_hint_off)
    }

    private fun beamLabel(beam: Int): String = when (beam) {
        0 -> "greedy"
        else -> "beam $beam"
    }

    private fun configureAmoledEdgeToEdge() {
        try {
            val win = window ?: return
            win.setDecorFitsSystemWindows(false)
            val decor = win.decorView
            applyDarkBarIcons(decor)
            decor.post {
                if (!isDestroyed) applyDarkBarIcons(decor)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "edge-to-edge setup skipped", t)
        }
    }

    private fun applyDarkBarIcons(decor: View) {
        try {
            decor.windowInsetsController?.setSystemBarsAppearance(
                0,
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            )
        } catch (_: Throwable) {
            // Guard against vendor WindowInsetsController quirks.
        }
    }

    private fun applySystemInsets() {
        val baseLeft = contentColumn.paddingLeft
        val baseTop = contentColumn.paddingTop
        val baseRight = contentColumn.paddingRight
        val baseBottom = contentColumn.paddingBottom

        rootScroll.setOnApplyWindowInsetsListener { _, windowInsets ->
            val insets = windowInsets.getInsets(
                WindowInsets.Type.systemBars() or
                    WindowInsets.Type.displayCutout() or
                    WindowInsets.Type.ime()
            )
            contentColumn.setPadding(
                baseLeft + insets.left,
                baseTop + insets.top,
                baseRight + insets.right,
                baseBottom + insets.bottom
            )
            WindowInsets.CONSUMED
        }
        rootScroll.requestApplyInsets()
    }

    private fun showLastCrashIfPresent() {
        val trace = TinyAsrApp.readLastCrash(this)?.trim()
        lastCrashTrace = trace
        if (!trace.isNullOrEmpty()) {
            crashSummary.text = trace
            crashCard.visibility = View.VISIBLE
        } else {
            crashCard.visibility = View.GONE
        }
    }

    private fun copyCrashTrace() {
        val trace = lastCrashTrace ?: return
        if (trace.isNotEmpty() && copyToClipboard("tinyasr crash", trace)) {
            toast(R.string.crash_copied)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
    }

    // --- model management ---

    private fun refreshModels() {
        val previousName = selectedPack()?.name ?: prefs.lastPack()
        val packs = ModelStore.packs(this)
        packFiles.clear()
        packFiles.addAll(packs)

        val labels = packs.map { f ->
            val ver = ModelStore.tzfVersion(f)
            val tag = if (ver > 0) "TZF$ver · " else ""
            String.format(Locale.US, "%s  (%s%s)", f.name, tag, formatSize(f.length()))
        }
        val restoreIndex = packs.indexOfFirst { it.name == previousName }.coerceAtLeast(0)

        activePackName = if (packs.isNotEmpty()) packs[restoreIndex].name else null
        packView.adapter = makeSpinnerAdapter(labels)
        if (packs.isNotEmpty()) {
            packView.setSelection(restoreIndex)
        }

        val engineReady = TinyAsr.isAvailable
        val vadReady = ModelStore.hasVad(this)
        val lidReady = ModelStore.hasLid(this)
        val parReady = ModelStore.hasPar(this)
        updateStatusBadges(engineReady, vadReady, packs.size, lidReady, parReady)

        if (packs.isEmpty()) {
            langCodes.clear()
            langView.adapter = makeSpinnerAdapter(emptyList())
            statusView.setText(if (vadReady) R.string.status_no_packs else R.string.status_no_models)
            updateButtons()
            return
        }

        val activePack = packs[restoreIndex]
        prefs.setLastPack(activePack.name)
        showLanguagesFor(activePack)
        updateCompatibilityStatus(activePack)
        updateButtons()
    }

    private fun updateCompatibilityStatus(pack: File) {
        if (live || recorder.isRecording || uiBusy) return
        val engineReady = TinyAsr.isAvailable
        val vadReady = ModelStore.hasVad(this)
        val packVer = ModelStore.tzfVersion(pack)
        val engVer = TinyAsr.versionOrZero()

        statusView.text = when {
            !vadReady -> getString(R.string.status_no_vad)
            !engineReady -> getString(R.string.status_engine_missing)
            packVer > 0 && engVer > 0 && packVer > engVer ->
                getString(R.string.status_tzf_mismatch, pack.name, packVer, engVer)
            else -> getString(R.string.status_ready, pack.name)
        }
    }

    private fun updateStatusBadges(
        engineReady: Boolean,
        vadReady: Boolean,
        packCount: Int,
        lidReady: Boolean,
        parReady: Boolean
    ) {
        if (engineReady) {
            val engVer = TinyAsr.versionOrZero()
            engineBadge.text = if (engVer > 0) getString(R.string.badge_engine_ok, engVer) else "Engine ready"
        } else {
            engineBadge.setText(R.string.badge_engine_missing)
        }
        engineBadge.setBackgroundResource(if (engineReady) R.drawable.bg_pill_ok else R.drawable.bg_pill_warn)
        engineBadge.setTextColor(getColor(if (engineReady) R.color.accent_live else R.color.accent_warn))

        vadBadge.setText(if (vadReady) R.string.badge_vad_ok else R.string.badge_vad_missing)
        vadBadge.setBackgroundResource(if (vadReady) R.drawable.bg_pill_ok else R.drawable.bg_pill_warn)
        vadBadge.setTextColor(getColor(if (vadReady) R.color.accent_live else R.color.accent_warn))

        if (packCount == 0) {
            packBadge.setText(R.string.badge_packs_none)
            packBadge.setBackgroundResource(R.drawable.bg_pill_neutral)
            packBadge.setTextColor(getColor(R.color.on_surface_muted))
        } else {
            packBadge.text = resources.getQuantityString(R.plurals.badge_packs_count, packCount, packCount)
            packBadge.setBackgroundResource(R.drawable.bg_pill_brand)
            packBadge.setTextColor(getColor(R.color.brand_bright))
        }

        lidBadge.visibility = if (lidReady) View.VISIBLE else View.GONE
        parBadge.visibility = if (parReady) View.VISIBLE else View.GONE

        val dotColor = when {
            recorder.isRecording -> getColor(R.color.accent_record)
            transcribingFile -> getColor(R.color.brand_bright)
            live || (engineReady && vadReady && packCount > 0) -> getColor(R.color.accent_live)
            else -> getColor(R.color.accent_warn)
        }
        if (dotColor != lastDotColor) {
            lastDotColor = dotColor
            statusDot.backgroundTintList = ColorStateList.valueOf(dotColor)
        }
        val isBusySession = recorder.isRecording || live || transcribingFile
        updateDotPulse(isBusySession)
        headerPulseRings.setAccentColor(dotColor)
        headerPulseRings.setActive(isBusySession)
        when {
            recorder.isRecording -> ambientAurora.setPalette(
                getColor(R.color.accent_record),
                getColor(R.color.brand),
                boosted = true
            )
            live -> ambientAurora.setPalette(
                getColor(R.color.accent_live),
                getColor(R.color.brand),
                boosted = true
            )
            transcribingFile -> ambientAurora.setPalette(
                getColor(R.color.brand_bright),
                getColor(R.color.brand_deep),
                boosted = true
            )
            else -> ambientAurora.setPalette(
                getColor(R.color.brand),
                getColor(R.color.accent_live),
                boosted = false
            )
        }
    }

    private fun animateCardsEntrance() {
        val slidePx = 14f * resources.displayMetrics.density
        val interp = DecelerateInterpolator(1.8f)
        val count = contentColumn.childCount
        for (i in 0 until count) {
            val child = contentColumn.getChildAt(i)
            if (child.visibility != View.VISIBLE) continue
            child.alpha = 0f
            child.translationY = slidePx
            child.animate()
                .alpha(1f)
                .translationY(0f)
                .setStartDelay((i * 35L).coerceAtMost(210L))
                .setDuration(240L)
                .setInterpolator(interp)
                .start()
        }
    }

    private fun updateDotPulse(active: Boolean) {
        if (active == lastDotPulsing) return
        lastDotPulsing = active
        if (active) {
            dotPulse = ObjectAnimator.ofFloat(statusDot, View.ALPHA, 1f, 0.30f).apply {
                duration = 700L
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                start()
            }
        } else {
            dotPulse?.cancel()
            dotPulse = null
            statusDot.alpha = 1f
        }
    }

    private fun updateWordCount() {
        val raw = outView.text
        val empty = raw.isEmpty() || (raw.length < 60 && raw.toString().trim() == getString(R.string.empty_state))
        val count = if (empty) 0 else Transcript.countWords(raw)
        if (count == lastWordCount) return
        lastWordCount = count
        if (count == 0) {
            wordCountView.visibility = View.GONE
            clearBtn.visibility = View.GONE
        } else {
            wordCountView.text = resources.getQuantityString(R.plurals.word_count, count, count)
            wordCountView.visibility = View.VISIBLE
            clearBtn.visibility = View.VISIBLE
        }
    }

    private fun clearTranscript() {
        outView.text = getString(R.string.empty_state)
        partialView.text = ""
        metaView.text = ""
        prefs.setLastResult("", "")
        updateWordCount()
        updateButtons()
        toast(R.string.cleared)
    }

    private fun makeSpinnerAdapter(items: List<String>): ArrayAdapter<String> =
        ArrayAdapter(this, R.layout.item_spinner, items).apply {
            setDropDownViewResource(R.layout.item_spinner_dropdown)
        }

    private fun showLanguagesFor(pack: File) {
        val codes = ArrayList<String>()
        val cached = prefs.langsFor(pack)
        if (cached.isNotEmpty()) {
            cached.split(',').forEach { raw ->
                val c = raw.trim()
                if (c.isNotEmpty() && !c.equals("auto", ignoreCase = true) && c !in codes) {
                    codes.add(c)
                }
            }
        }
        if (codes.isEmpty()) {
            ModelStore.readLanguages(pack).forEach { c ->
                if (c.isNotEmpty() && c !in codes) codes.add(c)
            }
        }
        if (codes.isEmpty()) {
            val stem = pack.name.substringBeforeLast('.')
            stem.split('-', ',', '.').forEach { token ->
                val t = token.trim().lowercase(Locale.ROOT)
                if (t.length in 2..12 && t.matches(Regex("[a-z_]+")) && t !in codes) {
                    codes.add(t)
                }
            }
        }
        if (codes.isEmpty()) {
            codes.add("en")
        }

        langCodes.clear()
        langCodes.addAll(codes)
        langView.adapter = makeSpinnerAdapter(langCodes.map(::formatLangLabel))

        val saved = prefs.choiceFor(pack)
        if (saved != null) {
            val idx = langCodes.indexOfFirst { it.equals(saved, ignoreCase = true) }
            if (idx >= 0) {
                langView.setSelection(idx)
                return
            }
        }
        langView.setSelection(0)
    }

    private fun formatLangLabel(code: String): String {
        val parts = code.split('_', '-').filter { it.isNotEmpty() }
        val base = parts.firstOrNull() ?: return code
        val display = try {
            Locale.forLanguageTag(base).getDisplayLanguage(Locale.ENGLISH)
        } catch (_: Throwable) {
            ""
        }
        val qualifier = if (parts.size > 1) {
            parts.drop(1).joinToString(" ") { p ->
                p.replaceFirstChar { ch -> if (ch.isLowerCase()) ch.titlecase(Locale.ENGLISH) else ch.toString() }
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

    /**
     * Opens the per-file model manager dialog. Strictly one-by-one deletion:
     * each installed pack and companion file has its own delete button and
     * confirmation prompt with zero bulk-delete action.
     */
    private fun showManageModelsDialog() {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_manage_models, null)
        val subtitle = view.findViewById<TextView>(R.id.manageSubtitle)
        val emptyView = view.findViewById<TextView>(R.id.manageEmpty)
        val listContainer = view.findViewById<LinearLayout>(R.id.manageList)

        val dialog = AlertDialog.Builder(this)
            .setTitle(getString(R.string.manage_packs_title, formatSize(ModelStore.totalBytes(this))))
            .setView(view)
            .setNegativeButton(R.string.close, null)
            .create()

        fun populateList() {
            val files = ModelStore.installedFiles(this)
            dialog.setTitle(getString(R.string.manage_packs_title, formatSize(ModelStore.totalBytes(this))))
            listContainer.removeAllViews()
            if (files.isEmpty()) {
                subtitle.visibility = View.GONE
                emptyView.visibility = View.VISIBLE
                return
            }
            subtitle.visibility = View.VISIBLE
            emptyView.visibility = View.GONE
            val inflater = LayoutInflater.from(this)
            for (file in files) {
                val row = inflater.inflate(R.layout.item_installed_model, listContainer, false)
                row.findViewById<TextView>(R.id.modelName).text = file.name
                row.findViewById<TextView>(R.id.modelMeta).text = describeModelFile(file)
                row.findViewById<ImageButton>(R.id.modelDeleteBtn).setOnClickListener {
                    confirmDeleteSingleFile(file) {
                        populateList()
                        refreshModels()
                    }
                }
                listContainer.addView(row)
            }
        }

        populateList()
        dialog.show()
    }

    private fun describeModelFile(file: File): String {
        val size = formatSize(file.length())
        val lower = file.name.lowercase(Locale.ROOT)
        return when {
            lower == ModelStore.VAD -> "${getString(R.string.model_role_vad)} · $size"
            lower == ModelStore.LID -> "${getString(R.string.model_role_lid)} · $size"
            lower == ModelStore.PAR -> "${getString(R.string.model_role_par)} · $size"
            else -> {
                val ver = ModelStore.tzfVersion(file)
                val verTag = if (ver > 0) "TZF$ver · " else ""
                val langs = ModelStore.readLanguages(file).ifEmpty {
                    prefs.langsFor(file).split(',').map { it.trim() }.filter { it.isNotEmpty() }
                }
                val langTag = if (langs.isNotEmpty()) " · ${langs.joinToString(", ")}" else ""
                "$verTag$size$langTag"
            }
        }
    }

    private fun confirmDeleteSingleFile(file: File, onDeleted: () -> Unit) {
        val size = formatSize(file.length())
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.delete_pack_confirm, file.name))
            .setMessage(getString(R.string.delete_pack_message, file.name, size))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.remove) { _, _ ->
                Engine.get().unload()
                if (ModelStore.deleteFile(this, file)) {
                    prefs.clearPack(file.name)
                    if (activePackName == file.name) {
                        activePackName = null
                    }
                    Toast.makeText(
                        this,
                        getString(R.string.pack_deleted, file.name),
                        Toast.LENGTH_SHORT
                    ).show()
                    onDeleted()
                }
            }
            .show()
    }

    private fun showAboutDialog() {
        val body = Html.fromHtml(getString(R.string.about_text), Html.FROM_HTML_MODE_COMPACT)
        AlertDialog.Builder(this)
            .setTitle(R.string.how_it_works)
            .setMessage(body)
            .setPositiveButton(R.string.close, null)
            .show()
    }

    private fun openModelsPage() {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(HF_MODELS_URL)))
        } catch (_: Throwable) {
            toast(R.string.browser_unavailable)
        }
    }

    private fun formatSize(bytes: Long): String = when {
        bytes >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
        bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    private fun formatDuration(ms: Long): String = when {
        ms >= 60_000L -> {
            val sec = ms / 1000L
            String.format(Locale.US, "%d:%02d", sec / 60L, sec % 60L)
        }
        else -> String.format(Locale.US, "%.1fs", ms / 1000.0)
    }

    private fun enableModels() {
        prefs.clearCrashState()
        enableView.visibility = View.GONE
        statusView.setText(R.string.models_enabled)
        updateButtons()
    }

    private fun importModels() {
        try {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivityForResult(intent, REQ_IMPORT)
        } catch (t: Throwable) {
            fail(messageOf(t))
        }
    }

    private fun importUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        setBusy(true, getString(R.string.importing, uris.size), cancellable = false)
        io.execute {
            var ok = 0
            var lastName: String? = null
            var error: String? = null
            for (uri in uris) {
                try {
                    val file = ModelStore.importUri(this, uri)
                    lastName = file.name
                    ModelStore.log(this, "imported ${file.name} ${file.length()}")
                    ok++
                } catch (t: Throwable) {
                    Log.e(TAG, "import failed: $uri", t)
                    error = messageOf(t)
                    ModelStore.log(this, "import failed: $error")
                }
            }
            val imported = ok
            val name = lastName
            val err = error
            postUi {
                refreshModels()
                val summary = when {
                    imported > 0 && err == null -> {
                        getString(R.string.imported, imported) +
                            if (imported == 1 && name != null) " · $name" else ""
                    }
                    imported > 0 -> "${getString(R.string.imported, imported)} · $err"
                    else -> getString(R.string.error_prefix, err ?: "import failed")
                }
                setBusy(false, summary)
                Toast.makeText(
                    this,
                    summary,
                    if (err != null) Toast.LENGTH_LONG else Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    // --- audio input ---

    private fun pickAudio() {
        try {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "audio/*"
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivityForResult(intent, REQ_PICK)
        } catch (t: Throwable) {
            fail(messageOf(t))
        }
    }

    private fun toggleRecording() {
        if (recorder.isRecording) {
            stopTimer()
            setWaveformActive(false)
            setKeepScreenOn(false)
            val wav = recorder.stop()
            updateButtons()
            if (wav != null && wav.length() > 44L) {
                transcribe(wav)
            } else {
                setBusy(false, getString(R.string.recording_empty))
            }
            return
        }
        if (!hasMic()) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
            return
        }
        startRecording()
    }

    private fun startRecording() {
        try {
            recorder.start(File(cacheDir, "rec.wav")) { level ->
                waveform.pushLevel(level)
            }
            setKeepScreenOn(true)
            waveform.setAccentColor(getColor(R.color.accent_record))
            setWaveformActive(true)
            startTimer()
            outView.text = ""
            partialView.text = ""
            metaView.text = ""
            updateWordCount()
            statusView.setText(R.string.recording)
            updateButtons()
        } catch (t: Throwable) {
            Log.e(TAG, "record failed", t)
            stopTimer()
            setWaveformActive(false)
            setKeepScreenOn(false)
            fail(messageOf(t))
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
        when (requestCode) {
            REQ_MIC_LIVE -> if (granted) startLive() else fail(getString(R.string.mic_denied))
            REQ_MIC -> if (granted) startRecording() else fail(getString(R.string.mic_denied))
        }
    }

    // --- live streaming ---

    private fun toggleLive() {
        if (live) {
            stopLive(updateUi = true)
            return
        }
        if (!hasMic()) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC_LIVE)
            return
        }
        startLive()
    }

    private fun startLive() {
        if (!TinyAsr.isAvailable) {
            fail(TinyAsr.unavailableReason ?: getString(R.string.status_engine_missing))
            return
        }
        val pack = selectedPack()
        if (pack == null || prefs.safeMode()) {
            fail(getString(if (prefs.safeMode()) R.string.err_safe_mode else R.string.err_no_pack))
            return
        }

        outView.text = ""
        partialView.text = ""
        metaView.text = ""
        updateWordCount()
        liveCommitted.setLength(0)
        liveQueue.clear()
        liveDraining.set(false)
        liveDcBlocker = AudioDsp.DcBlocker(16000)
        liveEnhance = prefs.audioEnhance()
        live = true
        setKeepScreenOn(true)
        waveform.setAccentColor(getColor(R.color.accent_live))
        setWaveformActive(true)
        setBusy(true, getString(R.string.live_starting), cancellable = false)
        val wanted = selectedLang()
        val liveBeam = 0 // Greedy decode keeps real-time live captions instant & lag-free

        Engine.get().setThreads(prefs.threadCount())
        Engine.get().submit(
            packPath = pack.absolutePath,
            job = { handle ->
                if (!live) return@submit
                val chosenLang = resolveLang(wanted, handle.langs)
                persistLang(pack, chosenLang, handle.langs)
                TinyAsr.nativePinFast()
                val session = TinyAsr.nativeSessionNew(handle.models, chosenLang, liveBeam)
                if (session == 0L) {
                    live = false
                    val reason = TinyAsr.lastErrorOrNull() ?: getString(R.string.err_session)
                    throw IllegalStateException(reason)
                }
                if (!live) {
                    TinyAsr.nativeSessionFree(session)
                    liveSession = 0L
                    return@submit
                }
                liveSession = session
                postUi {
                    if (!live) return@postUi
                    statusView.text = getString(R.string.live_running, chosenLang)
                    updateLiveText()
                    try {
                        mic.start(::onLiveChunk)
                        startTimer()
                    } catch (t: Throwable) {
                        Log.e(TAG, "mic failed", t)
                        fail(messageOf(t))
                        stopLive(updateUi = true)
                    }
                    updateButtons()
                }
            },
            callback = { error ->
                if (error != null && live) {
                    live = false
                    liveSession = 0L
                    postUi {
                        stopTimer()
                        setWaveformActive(false)
                        setKeepScreenOn(false)
                        fail(error)
                    }
                }
            }
        )
        updateButtons()
    }

    private fun onLiveChunk(pcm: ByteArray, length: Int, level: Float) {
        val session = liveSession
        if (!live || session == 0L) return

        waveform.pushLevel(level)

        val samples = Engine.pcm16ToFloat(pcm, length)
        if (liveEnhance) {
            liveDcBlocker.processInPlace(samples, samples.size)
        }
        // Zero-drop coalescing queue (bounded safely to ~4 s max emergency cap).
        if (liveQueue.size < 40) {
            liveQueue.add(samples)
        }
        scheduleLiveDrain(session)
    }

    private fun scheduleLiveDrain(session: Long) {
        if (!liveDraining.compareAndSet(false, true)) return
        Engine.get().submit(
            packPath = null,
            job = {
                try {
                    val batch = ArrayList<FloatArray>(5)
                    while (live && liveSession == session) {
                        batch.clear()
                        var totalLen = 0
                        while (batch.size < 5) {
                            val next = liveQueue.poll() ?: break
                            batch.add(next)
                            totalLen += next.size
                        }
                        if (totalLen == 0) break
                        val merged = if (batch.size == 1) {
                            batch[0]
                        } else {
                            FloatArray(totalLen).also { dst ->
                                var off = 0
                                for (arr in batch) {
                                    System.arraycopy(arr, 0, dst, off, arr.size)
                                    off += arr.size
                                }
                            }
                        }
                        val json = TinyAsr.nativeSessionPush(session, merged, merged.size)
                        if (json != null && json.length > 2) {
                            handleEvents(json)
                        }
                    }
                } finally {
                    liveDraining.set(false)
                    if (live && liveSession == session && liveQueue.isNotEmpty()) {
                        scheduleLiveDrain(session)
                    }
                }
            }
        )
    }

    private fun stopLive(updateUi: Boolean) {
        val session = liveSession
        val beam = 0
        live = false
        liveSession = 0L
        mic.stop()
        if (updateUi) {
            stopTimer()
            setWaveformActive(false)
            setKeepScreenOn(false)
        }

        if (session != 0L) {
            Engine.get().submit(
                packPath = null,
                job = {
                    try {
                        // Drain any final spoken chunks captured just before Stop.
                        while (true) {
                            val rem = liveQueue.poll() ?: break
                            val j = TinyAsr.nativeSessionPush(session, rem, rem.size)
                            if (j != null && j.length > 2) handleEvents(j)
                        }
                        // Pad brief trailing silence so transducer emits the last word cleanly.
                        val pad = FloatArray(AudioDsp.LIVE_TAIL_SILENCE_SAMPLES)
                        val pj = TinyAsr.nativeSessionPush(session, pad, pad.size)
                        if (pj != null && pj.length > 2) handleEvents(pj)

                        val json = TinyAsr.nativeSessionFinish(session)
                        if (json != null && json.length > 2) {
                            handleEvents(json)
                        }
                    } finally {
                        liveQueue.clear()
                        TinyAsr.nativeSessionFree(session)
                    }
                },
                callback = {
                    liveSession = 0L
                    if (updateUi) {
                        postUi {
                            partialView.text = ""
                            onResult(
                                liveCommitted.toString().trim(),
                                getString(R.string.meta_live, beamLabel(beam))
                            )
                        }
                    }
                }
            )
        } else if (updateUi) {
            liveQueue.clear()
            partialView.text = ""
            onResult(
                liveCommitted.toString().trim(),
                getString(R.string.meta_live, beamLabel(beam))
            )
        }
        if (updateUi) {
            updateButtons()
        }
    }

    private fun handleEvents(json: String) {
        try {
            var tail: String? = null
            var changed = false
            Transcript.dispatch(
                json,
                object : Transcript.Sink {
                    override fun commit(text: String) {
                        Transcript.appendToken(liveCommitted, text)
                        changed = true
                    }

                    override fun partial(text: String) {
                        tail = text
                    }

                    override fun language(lang: String) = Unit
                }
            )
            val committed = liveCommitted.toString()
            val preview = tail
            if (changed || preview != null) {
                postUi {
                    outView.text = committed.ifEmpty { getString(R.string.empty_state) }
                    partialView.text = preview ?: ""
                    updateWordCount()
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "bad events: $json", e)
        }
    }

    private fun updateLiveText() {
        outView.text = if (liveCommitted.isEmpty()) getString(R.string.empty_state) else liveCommitted.toString()
        updateWordCount()
        if (liveCommitted.isEmpty()) {
            statusView.setText(R.string.live_silent)
        }
    }

    // --- transcription ---

    private fun selectedPack(): File? {
        if (packFiles.isEmpty()) return null
        val pos = packView.selectedItemPosition.coerceIn(0, packFiles.lastIndex)
        return packFiles[pos]
    }

    private fun selectedLang(): String {
        val pos = langView.selectedItemPosition
        if (pos in langCodes.indices) {
            return langCodes[pos]
        }
        return langCodes.firstOrNull() ?: "en"
    }

    private fun resolveLang(wanted: String, available: Array<String>): String {
        val match = available.firstOrNull { it.equals(wanted, ignoreCase = true) }
        return match ?: available.firstOrNull() ?: wanted
    }

    private fun transcribe(audio: File) {
        if (!TinyAsr.isAvailable) {
            fail(TinyAsr.unavailableReason ?: getString(R.string.status_engine_missing))
            return
        }
        if (prefs.safeMode()) {
            fail(getString(R.string.err_safe_mode))
            return
        }
        val pack = selectedPack()
        if (pack == null) {
            fail(getString(R.string.err_no_pack))
            return
        }
        val wanted = selectedLang()
        val beam = prefs.beamMode()
        val threads = prefs.threadCount()
        val enhance = prefs.audioEnhance()
        val engine = Engine.get()
        engine.cancelFileFlag.set(false)
        engine.setThreads(threads)
        transcribingFile = true
        setKeepScreenOn(true)
        setBusy(true, getString(R.string.loading_pack, pack.name), cancellable = true)

        engine.submit(
            packPath = pack.absolutePath,
            job = { handle ->
                val chosenLang = resolveLang(wanted, handle.langs)
                persistLang(pack, chosenLang, handle.langs)
                postUi {
                    if (transcribingFile) {
                        statusView.setText(R.string.transcribing)
                    }
                }
                prefs.markInflight("transcribe ${audio.name}")
                try {
                    val result = Transcriber.transcribe(
                        models = handle.models,
                        audio = audio,
                        lang = chosenLang,
                        beam = beam,
                        enhanceAudio = enhance,
                        isCancelled = { engine.cancelFileFlag.get() },
                        onProgress = { pct, partialText ->
                            postUi {
                                if (transcribingFile && uiBusy) {
                                    progress.isIndeterminate = false
                                    progress.max = 100
                                    UiMotion.animateProgress(progress, pct)
                                    statusView.text = getString(R.string.transcribing_pct, pct)
                                    if (partialText.isNotEmpty()) {
                                        outView.text = partialText
                                        updateWordCount()
                                    }
                                }
                            }
                        }
                    )
                    val shown = result.detectedLang?.takeIf { it.isNotEmpty() } ?: chosenLang
                    val rtf = result.realTimeFactor
                    val meta = if (rtf > 0.05f) {
                        getString(
                            R.string.meta_file_fast,
                            shown,
                            formatDuration(result.audioMs),
                            rtf,
                            result.totalMs,
                            beamLabel(result.beam)
                        )
                    } else {
                        getString(
                            R.string.meta_file,
                            shown,
                            result.decodeMs,
                            result.runMs,
                            beamLabel(result.beam)
                        )
                    }
                    postUi { onResult(result.text, meta) }
                } catch (_: CancellationException) {
                    postUi {
                        transcribingFile = false
                        setKeepScreenOn(false)
                        setBusy(false, getString(R.string.cancelled))
                        toast(R.string.cancelled)
                    }
                } finally {
                    prefs.clearInflight()
                    cleanupCacheAudio(audio)
                }
            },
            callback = { error ->
                postUi {
                    transcribingFile = false
                    setKeepScreenOn(false)
                    if (error != null) {
                        ModelStore.log(this, "transcribe failed: $error")
                        fail(error)
                    } else {
                        setBusy(false, null)
                    }
                }
            }
        )
    }

    private fun persistLang(pack: File, wanted: String, langs: Array<String>) {
        prefs.setChoice(pack, wanted)
        if (langs.isNotEmpty()) {
            prefs.setLangs(pack, langs.joinToString(","))
        }
    }

    private fun onResult(text: String?, meta: String) {
        transcribingFile = false
        setKeepScreenOn(false)
        val empty = text.isNullOrBlank()
        outView.text = if (empty) getString(R.string.empty_state) else text
        partialView.text = ""
        metaView.text = meta
        statusView.setText(if (empty) R.string.status_nothing else R.string.status_done)
        updateWordCount()
        if (!empty) UiMotion.fadeIn(outView)
        prefs.setLastResult(outView.text.toString(), meta)
        prefs.clearCrashState()
        setBusy(false, null)
    }

    // --- share / view intake ---

    private fun handleShareIntent(intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_SEND && action != Intent.ACTION_VIEW) return

        val uri = try {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } catch (t: Throwable) {
            Log.w(TAG, "ignoring invalid EXTRA_STREAM", t)
            null
        } ?: intent.data ?: return

        if (ModelStore.looksLikeModel(this, uri, intent.type)) {
            importUris(listOf(uri))
            return
        }

        setBusy(true, getString(R.string.copying_audio), cancellable = false)
        io.execute {
            try {
                val audio = copyToCache(uri, "shared.dat")
                postUi { transcribe(audio) }
            } catch (t: Throwable) {
                Log.e(TAG, "shared audio failed", t)
                postUi { fail(messageOf(t)) }
            }
        }
    }

    // --- activity results ---

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null) return

        when (requestCode) {
            REQ_PICK -> {
                val uri = data.data ?: return
                setBusy(true, getString(R.string.copying_audio), cancellable = false)
                io.execute {
                    try {
                        val local = copyToCache(uri, "input.dat")
                        postUi { transcribe(local) }
                    } catch (t: Throwable) {
                        Log.e(TAG, "audio import failed", t)
                        postUi { fail(messageOf(t)) }
                    }
                }
            }
            REQ_IMPORT -> {
                val uris = ArrayList<Uri>()
                try {
                    val clip = data.clipData
                    if (clip != null) {
                        for (i in 0 until clip.itemCount) {
                            clip.getItemAt(i).uri?.let(uris::add)
                        }
                    } else {
                        data.data?.let(uris::add)
                    }
                } catch (t: Throwable) {
                    fail(messageOf(t))
                    return
                }
                importUris(uris)
            }
            REQ_SAVE -> {
                val uri = data.data ?: return
                val text = outView.text.toString()
                io.execute {
                    try {
                        val os = contentResolver.openOutputStream(uri)
                            ?: throw IOException("Cannot write $uri")
                        os.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                        postUi { toast(R.string.saved) }
                    } catch (t: Throwable) {
                        Log.e(TAG, "save failed", t)
                        postUi { fail(messageOf(t)) }
                    }
                }
            }
            REQ_SPEECH_TEST -> {
                val results = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                val heard = results?.firstOrNull()?.trim().orEmpty()
                if (heard.isNotEmpty()) {
                    onResult(heard, getString(R.string.meta_voice_dialog))
                }
            }
        }
    }

    private fun saveText() {
        if (hasNoResult()) {
            toast(R.string.nothing_to_save)
            return
        }
        try {
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "text/plain"
                putExtra(Intent.EXTRA_TITLE, "transcript.txt")
            }
            startActivityForResult(intent, REQ_SAVE)
        } catch (t: Throwable) {
            fail(messageOf(t))
        }
    }

    private fun shareText() {
        if (hasNoResult()) {
            toast(R.string.nothing_to_share)
            return
        }
        val text = outView.text.toString()
        io.execute {
            try {
                val file = ShareFiles.newTranscript(this, text)
                val uri = ShareFiles.shareUri(this, file)
                postUi {
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, text)
                        if (uri != null) {
                            putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                    }
                    startActivity(Intent.createChooser(send, getString(R.string.share_transcript)))
                }
            } catch (t: Throwable) {
                Log.e(TAG, "share failed", t)
                postUi { fail(messageOf(t)) }
            }
        }
    }

    private fun copyResult() {
        if (hasNoResult()) return
        if (copyToClipboard("transcript", outView.text)) {
            toast(R.string.copied)
        }
    }

    private fun copyLog() {
        val log = ModelStore.readLog(this)
        if (copyToClipboard("tinyasr log", log.ifEmpty { "(empty)" })) {
            toast(R.string.log_copied)
        }
    }

    private fun copyToClipboard(label: String, text: CharSequence): Boolean {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        return true
    }

    private fun openSttSettings() {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_voice_input, null)
        val statusText = view.findViewById<TextView>(R.id.voiceCurrentStatus)
        val testPickerBtn = view.findViewById<Button>(R.id.voiceTestPickerBtn)
        val openSettingsBtn = view.findViewById<Button>(R.id.voiceOpenSettingsBtn)

        val currentService = try {
            Settings.Secure.getString(contentResolver, "voice_recognition_service")
        } catch (_: Throwable) {
            null
        }
        statusText.text = when {
            currentService.isNullOrBlank() -> getString(R.string.voice_status_unknown)
            currentService.startsWith(packageName) -> getString(R.string.voice_status_active)
            else -> getString(R.string.voice_status_other, currentService.substringAfterLast('/'))
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.voice_dialog_title)
            .setView(view)
            .setNegativeButton(R.string.close, null)
            .create()

        UiMotion.attachPressScale(testPickerBtn)
        UiMotion.attachPressScale(openSettingsBtn)

        testPickerBtn.setOnClickListener {
            UiMotion.haptic(it)
            dialog.dismiss()
            try {
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(
                        RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                        RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                    )
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, selectedLang())
                    putExtra(RecognizerIntent.EXTRA_PROMPT, getString(R.string.sr_default_prompt))
                }
                startActivityForResult(intent, REQ_SPEECH_TEST)
            } catch (_: ActivityNotFoundException) {
                toast(R.string.voice_picker_unavailable)
            } catch (t: Throwable) {
                fail(messageOf(t))
            }
        }

        openSettingsBtn.setOnClickListener {
            UiMotion.haptic(it)
            dialog.dismiss()
            try {
                startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))
                toast(R.string.stt_hint)
            } catch (_: ActivityNotFoundException) {
                try {
                    startActivity(Intent(Settings.ACTION_SETTINGS))
                    toast(R.string.stt_hint)
                } catch (_: Throwable) {
                    fail(getString(R.string.stt_manual))
                }
            }
        }

        dialog.show()
    }

    // --- helpers ---

    private fun postUi(action: () -> Unit) {
        ui.post {
            if (!isDestroyed && !isFinishing) {
                action()
            }
        }
    }

    private fun hasNoResult(): Boolean {
        val s = outView.text.toString().trim()
        return s.isEmpty() || s == getString(R.string.empty_state)
    }

    @Throws(IOException::class)
    private fun copyToCache(uri: Uri, name: String): File {
        val local = File(cacheDir, name)
        val input = contentResolver.openInputStream(uri)
            ?: throw IOException("Cannot open $uri")
        try {
            input.use { src ->
                FileOutputStream(local).use { dst ->
                    val buf = ByteArray(1 shl 16)
                    while (true) {
                        val n = src.read(buf)
                        if (n <= 0) break
                        dst.write(buf, 0, n)
                    }
                }
            }
            return local
        } catch (t: Throwable) {
            cleanupCacheAudio(local)
            throw t
        }
    }

    private fun messageOf(t: Throwable): String =
        t.message?.takeIf { it.isNotEmpty() } ?: t::class.java.simpleName

    private fun hasMic(): Boolean =
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun cleanupCacheAudio(audio: File) {
        try {
            if (audio.canonicalPath.startsWith(cacheDir.canonicalPath + File.separator)) {
                audio.delete()
            }
        } catch (_: Throwable) {
            // Best-effort cache cleanup.
        }
    }

    private fun setWaveformActive(active: Boolean) {
        if (active) {
            UiMotion.showAnimated(waveform)
        } else {
            UiMotion.hideAnimated(waveform)
        }
        waveform.setActive(active)
    }

    private fun setKeepScreenOn(on: Boolean) {
        try {
            if (on) {
                window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        } catch (_: Throwable) {
            // Ignore window state quirks.
        }
    }

    private fun startTimer() {
        ui.removeCallbacks(timerTick)
        sessionStartMs = SystemClock.elapsedRealtime()
        timerBadge.text = "00:00"
        UiMotion.showAnimated(timerBadge)
        ui.postDelayed(timerTick, 1000L)
    }

    private fun stopTimer() {
        ui.removeCallbacks(timerTick)
        UiMotion.hideAnimated(timerBadge)
    }

    private fun setBusy(isBusy: Boolean, status: String?, cancellable: Boolean = false) {
        uiBusy = isBusy
        if (isBusy) {
            progress.isIndeterminate = true
            UiMotion.showAnimated(progressRow)
            cancelBtn.visibility = if (cancellable) View.VISIBLE else View.GONE
            cancelBtn.isEnabled = cancellable
        } else {
            UiMotion.hideAnimated(progressRow)
            cancelBtn.visibility = View.GONE
            progress.isIndeterminate = true
        }
        importView.isEnabled = !isBusy
        managePacksBtn.isEnabled = !isBusy
        val hasText = !isBusy && !hasNoResult()
        saveView.isEnabled = hasText
        shareView.isEnabled = hasText
        copyView.isEnabled = hasText
        clearBtn.isEnabled = hasText
        logView.isEnabled = !isBusy
        sttView.isEnabled = !isBusy
        aboutBtn.isEnabled = !isBusy
        if (status != null) {
            statusView.text = status
        }
        updateButtons()
    }

    private fun updateButtons() {
        val engineReady = TinyAsr.isAvailable
        val vadReady = ModelStore.hasVad(this)
        val lidReady = ModelStore.hasLid(this)
        val parReady = ModelStore.hasPar(this)
        val isRecording = recorder.isRecording
        val busy = uiBusy
        val canStart = engineReady && !prefs.safeMode() && packFiles.isNotEmpty() &&
            vadReady && !isRecording && !live && !busy

        pickView.isEnabled = canStart

        recView.isEnabled = canStart || isRecording
        recView.setText(if (isRecording) R.string.stop_recording else R.string.record)
        recView.setBackgroundResource(
            if (isRecording) R.drawable.bg_btn_danger else R.drawable.bg_tile_rec
        )

        liveView.isEnabled = live || canStart
        liveView.setText(if (live) R.string.stop_live else R.string.live)
        liveView.setBackgroundResource(
            if (live) R.drawable.bg_btn_live_active else R.drawable.bg_tile_live
        )

        enableView.visibility = if (prefs.safeMode()) View.VISIBLE else View.GONE
        updateStatusBadges(engineReady, vadReady, packFiles.size, lidReady, parReady)
    }

    private fun fail(message: String) {
        transcribingFile = false
        if (!live && !recorder.isRecording) {
            stopTimer()
            setWaveformActive(false)
            setKeepScreenOn(false)
        }
        setBusy(false, getString(R.string.error_prefix, message))
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun toast(res: Int) {
        Toast.makeText(this, res, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopTimer()
        dotPulse?.cancel()
        headerPulseRings.setActive(false)
        setWaveformActive(false)
        setKeepScreenOn(false)
        if (recorder.isRecording) recorder.stop()
        if (live) stopLive(updateUi = false)
        Engine.get().unload()
        io.shutdownNow()
    }

    companion object {
        private const val TAG = "tinyasr"
        private const val REQ_PICK = 1001
        private const val REQ_MIC = 1002
        private const val REQ_MIC_LIVE = 1005
        private const val REQ_IMPORT = 1003
        private const val REQ_SAVE = 1004
        private const val REQ_SPEECH_TEST = 1006
        private const val HF_MODELS_URL = "https://huggingface.co/TelegramMessenger/TinyASR/tree/main/models"
    }
}
