package dev.tinyasr.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sin

/**
 * Showstopping studio acoustic visualizer and precision progress scrub bar:
 * - IDLE: calm breathing dual-harmonic spectral sine ribbon with calibrated ticks.
 * - RECORD: vibrant vermilion -> coral -> amber gradient waveform bars, glowing
 *   peak-envelope wash, gravity peak-hold caps, scrolling grid, live dBFS + clip LED.
 * - LIVE: luminous emerald -> mint -> cyan gradient waveform with identical polish.
 * - PROGRESS: cyan -> sapphire -> violet gradient scrub track with specular shimmer
 *   sweep, millimeter ticks, and crisp leading playhead cursor.
 *
 * All shaders, paths, and rects are pre-allocated and cached on resize (zero GC churn).
 */
class TapeDeckMeterView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class Mode { IDLE, RECORD, LIVE, PROGRESS }

    private val density = context.resources.displayMetrics.density
    private val scaledDensity = context.resources.displayMetrics.scaledDensity

    private val historySize = 68
    private val history = FloatArray(historySize)
    private val peakHold = FloatArray(historySize)
    private var head = 0
    private var pendingPeak = 0f
    private var smoothedLevel = 0f
    private var lastSampleMs = 0L
    private var tapeScrollOffset = 0f
    private var lastFrameMs = 0L
    private var idlePhase = 0f

    private var currentDb = -60f
    private var clipHoldUntilMs = 0L

    private var mode = Mode.IDLE
    private var targetProgress = 0f
    private var displayProgress = 0f
    private var indeterminate = true
    private var startMs = SystemClock.uptimeMillis()

    private val recColor = context.getColor(R.color.accent_record)
    private val recEndColor = context.getColor(R.color.accent_record_end)
    private val liveColor = context.getColor(R.color.accent_live)
    private val liveEndColor = context.getColor(R.color.accent_live_end)
    private val cyanColor = context.getColor(R.color.spectral_cyan)
    private val blueColor = context.getColor(R.color.spectral_blue)
    private val violetColor = context.getColor(R.color.spectral_violet)
    private val warnColor = context.getColor(R.color.accent_warn)
    private val ruleColor = context.getColor(R.color.outline_strong)
    private val inkMuted = context.getColor(R.color.on_surface_muted)
    private val inkPrimary = context.getColor(R.color.on_surface)

    // Pre-allocated shaders cached on size changes
    private var idleLineShader: LinearGradient? = null
    private var idleLineAltShader: LinearGradient? = null
    private var recBarShader: LinearGradient? = null
    private var liveBarShader: LinearGradient? = null
    private var recFillShader: LinearGradient? = null
    private var liveFillShader: LinearGradient? = null
    private var progressShader: LinearGradient? = null
    private var shimmerShader: LinearGradient? = null

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val envFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val envStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.4f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.7f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val capPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.85f * density
    }
    private val headPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.7f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("monospace", Typeface.NORMAL)
        textSize = 10f * scaledDensity
        color = inkMuted
    }
    private val barRect = RectF()
    private val trackRect = RectF()
    private val wavePath = Path()
    private val waveAltPath = Path()
    private val envTopPath = Path()
    private val envAreaPath = Path()
    private val dbBuilder = StringBuilder(12)
    private var animating = false

    private val tick = object : Runnable {
        override fun run() {
            if (!isShown) {
                animating = false
                return
            }
            val now = SystemClock.uptimeMillis()
            val dt = ((now - lastFrameMs).coerceIn(1L, 64L)) / 1000f
            lastFrameMs = now

            when (mode) {
                Mode.IDLE -> {
                    idlePhase = (idlePhase + dt * 1.45f) % (Math.PI.toFloat() * 2f)
                }
                Mode.RECORD, Mode.LIVE -> {
                    tapeScrollOffset = (tapeScrollOffset + dt * 44f * density) % (18f * density)
                    for (i in 0 until historySize) {
                        val p = peakHold[i]
                        if (p > 0f) {
                            peakHold[i] = max(0f, p - dt * 0.44f)
                        }
                    }
                    if (now - lastSampleMs >= 42L) {
                        lastSampleMs = now
                        val target = pendingPeak
                        smoothedLevel = if (target > smoothedLevel) {
                            smoothedLevel + (target - smoothedLevel) * 0.78f
                        } else {
                            smoothedLevel + (target - smoothedLevel) * 0.34f
                        }
                        val v = smoothedLevel.coerceIn(0.03f, 1f)
                        history[head] = v
                        peakHold[head] = max(peakHold[head], v)
                        head = (head + 1) % historySize

                        val dbTarget = if (target < 0.002f) -60f
                        else (20.0 * log10(target.toDouble())).toFloat().coerceIn(-60f, 0f)
                        currentDb += (dbTarget - currentDb) * 0.45f
                        if (target >= 0.88f) clipHoldUntilMs = now + 480L
                        pendingPeak = 0f
                    }
                }
                Mode.PROGRESS -> {
                    if (!indeterminate) {
                        val diff = targetProgress - displayProgress
                        if (abs(diff) > 0.0015f) {
                            displayProgress += diff * (dt * 9.5f).coerceIn(0.08f, 0.35f)
                        } else {
                            displayProgress = targetProgress
                        }
                    }
                }
            }
            invalidate()
            postOnAnimation(this)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        val left = paddingLeft.toFloat()
        val right = (w - paddingRight).toFloat()
        val top = paddingTop.toFloat() + 25f * density
        val bottom = (h - paddingBottom).toFloat() - 3f * density
        val cy = (top + bottom) / 2f

        idleLineShader = LinearGradient(
            left, 0f, right, 0f,
            intArrayOf(0x0022D3EE, 0xCC22D3EE.toInt(), 0xEE4F8CFF.toInt(), 0xCC8B5CF6.toInt(), 0x008B5CF6),
            floatArrayOf(0f, 0.22f, 0.50f, 0.78f, 1f),
            Shader.TileMode.CLAMP
        )
        idleLineAltShader = LinearGradient(
            left, 0f, right, 0f,
            intArrayOf(0x008B5CF6, 0x668B5CF6, 0x884F8CFF.toInt(), 0x6622D3EE, 0x0022D3EE),
            floatArrayOf(0f, 0.25f, 0.50f, 0.75f, 1f),
            Shader.TileMode.CLAMP
        )
        recBarShader = LinearGradient(
            0f, top, 0f, bottom,
            intArrayOf(recEndColor, recColor, recEndColor),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
        liveBarShader = LinearGradient(
            0f, top, 0f, bottom,
            intArrayOf(cyanColor, liveColor, cyanColor),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
        recFillShader = LinearGradient(
            0f, top, 0f, cy,
            0x36FF6B4A, 0x00FF3B30,
            Shader.TileMode.CLAMP
        )
        liveFillShader = LinearGradient(
            0f, top, 0f, cy,
            0x3622E58B, 0x0018C6D8,
            Shader.TileMode.CLAMP
        )
        progressShader = LinearGradient(
            left, 0f, right, 0f,
            intArrayOf(cyanColor, blueColor, violetColor),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        shimmerShader = LinearGradient(
            0f, 0f, 72f * density, 0f,
            intArrayOf(0x00FFFFFF, 0x66FFFFFF, 0x00FFFFFF),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    fun setMode(newMode: Mode) {
        if (mode == newMode) return
        mode = newMode
        val now = SystemClock.uptimeMillis()
        startMs = now
        lastFrameMs = now
        when (newMode) {
            Mode.IDLE -> {
                history.fill(0f)
                peakHold.fill(0f)
                pendingPeak = 0f
                smoothedLevel = 0f
                currentDb = -60f
                clipHoldUntilMs = 0L
            }
            Mode.RECORD, Mode.LIVE -> {
                history.fill(0f)
                peakHold.fill(0f)
                head = 0
                pendingPeak = 0f
                smoothedLevel = 0f
                currentDb = -60f
                clipHoldUntilMs = 0L
                lastSampleMs = now
            }
            Mode.PROGRESS -> {
                displayProgress = 0f
                targetProgress = 0f
                indeterminate = true
            }
        }
        startAnim()
        invalidate()
    }

    fun pushLevel(rawLevel: Float) {
        val clamped = rawLevel.coerceIn(0f, 1f)
        if (clamped > pendingPeak) pendingPeak = clamped
    }

    fun setProgress(pct: Int) {
        indeterminate = false
        targetProgress = (pct.coerceIn(0, 100)) / 100f
        if (!animating && mode == Mode.PROGRESS && isShown) startAnim()
    }

    fun setIndeterminate() {
        indeterminate = true
        if (!animating && mode == Mode.PROGRESS && isShown) startAnim()
    }

    private fun startAnim() {
        if (animating || !isShown) return
        animating = true
        lastFrameMs = SystemClock.uptimeMillis()
        removeCallbacks(tick)
        postOnAnimation(tick)
    }

    private fun stopAnim() {
        animating = false
        removeCallbacks(tick)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startAnim()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE) startAnim() else stopAnim()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) startAnim() else stopAnim()
    }

    override fun onDetachedFromWindow() {
        stopAnim()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val left = paddingLeft.toFloat()
        val top = paddingTop.toFloat()
        val right = (width - paddingRight).toFloat()
        val bottom = (height - paddingBottom).toFloat()
        if (right - left <= 0f || bottom - top <= 0f) return

        val rulerBottom = top + 18f * density
        drawRuler(canvas, left, right, top, rulerBottom)

        val meterTop = rulerBottom + 7f * density
        val meterBottom = bottom - 3f * density
        val cy = (meterTop + meterBottom) / 2f
        val meterH = (meterBottom - meterTop).coerceAtLeast(12f * density)

        when (mode) {
            Mode.IDLE -> drawIdleWave(canvas, left, right, cy, meterTop, meterBottom, meterH)
            Mode.RECORD -> drawTape(
                canvas, left, right, cy, meterTop, meterBottom, meterH,
                recColor, recBarShader, recFillShader
            )
            Mode.LIVE -> drawTape(
                canvas, left, right, cy, meterTop, meterBottom, meterH,
                liveColor, liveBarShader, liveFillShader
            )
            Mode.PROGRESS -> drawProgress(canvas, left, right, cy, meterH)
        }
    }

    private fun formatDb(db: Float): CharSequence {
        dbBuilder.setLength(0)
        if (db <= -55f) {
            dbBuilder.append("-∞ dB")
        } else {
            dbBuilder.append(db.toInt())
            dbBuilder.append(" dB")
        }
        return dbBuilder
    }

    private fun drawRuler(canvas: Canvas, left: Float, right: Float, top: Float, bottom: Float) {
        val w = right - left
        val textY = top + 9.5f * density

        tickPaint.color = ruleColor
        tickPaint.alpha = 180
        canvas.drawLine(left, bottom, right, bottom, tickPaint)

        val totalTicks = 24
        for (i in 0..totalTicks) {
            val x = left + (w * i / totalTicks)
            val isMajor = i % 4 == 0
            val tickTop = if (isMajor) bottom - 6.5f * density else bottom - 3.2f * density
            tickPaint.alpha = if (isMajor) 220 else 95
            canvas.drawLine(x, tickTop, x, bottom, tickPaint)
        }

        textPaint.color = inkMuted
        textPaint.textAlign = Paint.Align.LEFT
        canvas.drawText(if (mode == Mode.PROGRESS) "FILE · 16 kHz" else "16 kHz · MONO", left, textY, textPaint)

        textPaint.textAlign = Paint.Align.RIGHT
        when (mode) {
            Mode.IDLE -> {
                textPaint.color = cyanColor
                canvas.drawText("READY", right, textY, textPaint)
            }
            Mode.RECORD, Mode.LIVE -> {
                val accent = if (mode == Mode.RECORD) recColor else liveColor
                val modeTag = if (mode == Mode.RECORD) "REC" else "LIVE"
                val now = SystemClock.uptimeMillis()
                val clipping = now < clipHoldUntilMs
                val blink = 0.72f + 0.28f * sin(now / 220.0).toFloat()

                val ledR = 2.8f * density
                val ledX = right - ledR - 1f * density
                val ledY = textY - 3.3f * density

                // Crisp micro halo around live LED
                glowPaint.color = if (clipping) recColor else accent
                glowPaint.alpha = if (clipping) 115 else (75f * blink).toInt()
                canvas.drawCircle(ledX, ledY, ledR * 2.1f, glowPaint)

                glowPaint.alpha = if (clipping) 255 else (215f + 40f * blink).toInt().coerceAtMost(255)
                canvas.drawCircle(ledX, ledY, ledR, glowPaint)

                val tagRight = ledX - 8f * density
                textPaint.color = accent
                canvas.drawText(modeTag, tagRight, textY, textPaint)

                val modeW = textPaint.measureText(modeTag)
                textPaint.color = if (clipping) warnColor else inkMuted
                val dbSeq = formatDb(currentDb)
                canvas.drawText(dbSeq, 0, dbSeq.length, tagRight - modeW - 10f * density, textY, textPaint)
            }
            Mode.PROGRESS -> {
                textPaint.color = cyanColor
                val label = if (indeterminate) "PREP" else "${(displayProgress * 100f).toInt()}%"
                canvas.drawText(label, right, textY, textPaint)
            }
        }
    }

    private fun drawIdleWave(
        canvas: Canvas,
        left: Float,
        right: Float,
        cy: Float,
        top: Float,
        bottom: Float,
        meterH: Float
    ) {
        val w = right - left
        // Subtle datum ticks
        tickPaint.color = ruleColor
        tickPaint.alpha = 85
        canvas.drawLine(left, cy, right, cy, tickPaint)

        // Breathing dual-harmonic spectral sine waves — serene, vibrant, zero clutter
        wavePath.reset()
        waveAltPath.reset()
        val steps = 48
        val ampPrimary = meterH * 0.16f
        val ampSecondary = meterH * 0.11f
        for (i in 0..steps) {
            val t = i.toFloat() / steps
            val x = left + w * t
            val envelope = sin(t * Math.PI).toFloat() // smooth taper at both edges
            val y1 = cy + sin(t * 9.5f - idlePhase) * ampPrimary * envelope
            val y2 = cy + sin(t * 6.8f + idlePhase * 0.72f + 1.2f) * ampSecondary * envelope
            if (i == 0) {
                wavePath.moveTo(x, y1)
                waveAltPath.moveTo(x, y2)
            } else {
                wavePath.lineTo(x, y1)
                waveAltPath.lineTo(x, y2)
            }
        }

        // Secondary soft violet/cyan harmonic
        wavePaint.shader = idleLineAltShader
        wavePaint.strokeWidth = 1.4f * density
        wavePaint.alpha = 180
        canvas.drawPath(waveAltPath, wavePaint)

        // Primary crisp cyan -> sapphire -> violet harmonic
        wavePaint.shader = idleLineShader
        wavePaint.strokeWidth = 2.0f * density
        wavePaint.alpha = 235
        canvas.drawPath(wavePath, wavePaint)

        // Soft glowing center beacon dot gliding gently along standby line
        val playX = right - 18f * density
        headPaint.color = ruleColor
        headPaint.alpha = 135
        canvas.drawLine(playX, top + 3f * density, playX, bottom - 3f * density, headPaint)
        glowPaint.color = cyanColor
        glowPaint.alpha = 65
        canvas.drawCircle(playX, cy, 6.5f * density, glowPaint)
        glowPaint.color = inkPrimary
        glowPaint.alpha = 220
        canvas.drawCircle(playX, cy, 2.2f * density, glowPaint)
    }

    private fun drawTape(
        canvas: Canvas,
        left: Float,
        right: Float,
        cy: Float,
        top: Float,
        bottom: Float,
        meterH: Float,
        accent: Int,
        barShader: LinearGradient?,
        fillShader: LinearGradient?
    ) {
        val playX = right - 18f * density
        val tapeW = playX - left

        // Scrolling faint vertical time grid
        val spacing = 18f * density
        gridPaint.color = ruleColor
        gridPaint.alpha = 48
        var gx = playX - tapeScrollOffset
        while (gx >= left) {
            canvas.drawLine(gx, top, gx, bottom, gridPaint)
            gx -= spacing
        }

        // Reference +/- horizontal hairlines
        tickPaint.color = ruleColor
        tickPaint.alpha = 46
        canvas.drawLine(left, cy - meterH * 0.34f, right, cy - meterH * 0.34f, tickPaint)
        canvas.drawLine(left, cy + meterH * 0.34f, right, cy + meterH * 0.34f, tickPaint)
        tickPaint.alpha = 105
        canvas.drawLine(left, cy, right, cy, tickPaint)

        val slot = tapeW / historySize
        val barW = (slot * 0.60f).coerceIn(1.7f * density, 3.4f * density)
        val radius = barW / 2f
        val minBar = 2.8f * density
        val capH = 1.7f * density
        val maxHalf = (meterH - 6f * density) / 2f

        // Build smooth upper envelope area + stroke behind bars
        envTopPath.reset()
        envAreaPath.reset()
        envAreaPath.moveTo(left, cy)
        for (i in 0 until historySize) {
            val idx = (head + i) % historySize
            val amp = history[idx]
            val half = (minBar / 2f) + (maxHalf - minBar / 2f) * amp
            val cx = left + i * slot + slot / 2f
            val py = cy - half
            if (i == 0) envTopPath.moveTo(cx, py) else envTopPath.lineTo(cx, py)
            envAreaPath.lineTo(cx, py)
        }
        envAreaPath.lineTo(playX, cy)
        envAreaPath.close()

        envFillPaint.shader = fillShader
        canvas.drawPath(envAreaPath, envFillPaint)

        envStrokePaint.color = accent
        envStrokePaint.alpha = 90
        canvas.drawPath(envTopPath, envStrokePaint)

        // Draw vibrant gradient mirrored waveform bars + bright peak caps
        barPaint.shader = barShader
        for (i in 0 until historySize) {
            val idx = (head + i) % historySize
            val amp = history[idx]
            val peak = peakHold[idx]
            val age = i.toFloat() / historySize
            val fade = (0.20f + age * 0.80f).coerceIn(0.20f, 1f)
            val x = left + i * slot + (slot - barW) / 2f

            val half = (minBar / 2f) + (maxHalf - minBar / 2f) * amp
            barRect.set(x, cy - half, x + barW, cy + half)
            if (amp > 0.04f) {
                barPaint.shader = if (amp >= 0.88f) null else barShader
                barPaint.color = if (amp >= 0.88f) warnColor else accent
                barPaint.alpha = (fade * 255f).toInt().coerceIn(50, 255)
            } else {
                barPaint.shader = null
                barPaint.color = ruleColor
                barPaint.alpha = (fade * 110f).toInt().coerceIn(30, 110)
            }
            canvas.drawRoundRect(barRect, radius, radius, barPaint)

            if (peak > amp + 0.04f && peak > 0.10f) {
                val pHalf = (minBar / 2f) + (maxHalf - minBar / 2f) * peak
                val capTopY = (cy - pHalf - 2.4f * density).coerceAtLeast(top)
                capPaint.color = inkPrimary
                capPaint.alpha = (fade * 195f).toInt().coerceIn(35, 195)
                barRect.set(x, capTopY, x + barW, capTopY + capH)
                canvas.drawRoundRect(barRect, capH / 2f, capH / 2f, capPaint)
            }
        }
        barPaint.shader = null

        // Crisp luminous playhead needle
        headPaint.color = inkPrimary
        headPaint.alpha = 245
        canvas.drawLine(playX, top + 1f * density, playX, bottom - 1f * density, headPaint)
        glowPaint.color = accent
        glowPaint.alpha = 95
        canvas.drawCircle(playX, top + 2.5f * density, 6f * density, glowPaint)
        glowPaint.alpha = 255
        canvas.drawCircle(playX, top + 2.5f * density, 2.7f * density, glowPaint)
    }

    private fun drawProgress(
        canvas: Canvas,
        left: Float,
        right: Float,
        cy: Float,
        meterH: Float
    ) {
        val w = right - left
        val barH = 7f * density
        val r = barH / 2f

        trackRect.set(left, cy - r, right, cy + r)
        barPaint.shader = null
        barPaint.color = ruleColor
        barPaint.alpha = 115
        canvas.drawRoundRect(trackRect, r, r, barPaint)

        // Millimeter calibration ticks underneath track
        tickPaint.color = ruleColor
        tickPaint.alpha = 90
        val tickY = cy + r + 6f * density
        for (i in 0..20) {
            val tx = left + w * i / 20
            val th = if (i % 5 == 0) 6.5f * density else 3.2f * density
            canvas.drawLine(tx, tickY, tx, tickY + th, tickPaint)
        }

        val now = SystemClock.uptimeMillis()
        if (indeterminate) {
            val segW = w * 0.28f
            val period = 1050f
            val phase = ((now - startMs) % period.toLong()) / period
            val eased = 0.5f - 0.5f * cos(phase * Math.PI * 2.0).toFloat()
            val sx = left + (w - segW) * eased
            barRect.set(sx, cy - r, sx + segW, cy + r)
            barPaint.shader = progressShader
            barPaint.alpha = 255
            canvas.drawRoundRect(barRect, r, r, barPaint)
            barPaint.shader = null
        } else {
            val endX = left + w * displayProgress.coerceIn(0f, 1f)
            if (endX > left + 1f) {
                barRect.set(left, cy - r, endX, cy + r)
                barPaint.shader = progressShader
                barPaint.alpha = 255
                canvas.drawRoundRect(barRect, r, r, barPaint)
                barPaint.shader = null

                // Soft glowing leading playhead spark
                glowPaint.color = cyanColor
                glowPaint.alpha = 95
                canvas.drawCircle(endX, cy, 8f * density, glowPaint)

                headPaint.color = inkPrimary
                headPaint.alpha = 255
                canvas.drawLine(endX, cy - meterH * 0.32f, endX, cy + meterH * 0.32f, headPaint)
                glowPaint.color = inkPrimary
                glowPaint.alpha = 255
                canvas.drawCircle(endX, cy - meterH * 0.32f, 2.2f * density, glowPaint)

                // Shimmer highlight hint traveling softly along active fill
                val shimmerSpan = (endX - left).coerceAtLeast(1f)
                if (shimmerSpan > 24f * density && shimmerShader != null) {
                    val phase = ((now - startMs) % 1400L) / 1400f
                    val sx = left + shimmerSpan * phase - 36f * density
                    canvas.save()
                    canvas.clipRect(left, cy - r, endX, cy + r)
                    canvas.translate(sx, 0f)
                    barPaint.shader = shimmerShader
                    canvas.drawRect(0f, cy - r, 72f * density, cy + r, barPaint)
                    barPaint.shader = null
                    canvas.restore()
                }
            }
        }
    }
}
