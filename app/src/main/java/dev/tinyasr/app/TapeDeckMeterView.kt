package dev.tinyasr.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs

/**
 * Field-recorder audio tape deck view:
 * - IDLE: calibrated hairline dB ruler + calm resting playhead (zero animation cost).
 * - RECORD / LIVE: real-time scrolling waveform tape driven by microphone RMS levels.
 * - PROGRESS: smooth horizontal scrub bar with millimeter tick marks and percent readout.
 *
 * Zero per-frame allocations.
 */
class TapeDeckMeterView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class Mode { IDLE, RECORD, LIVE, PROGRESS }

    private val density = context.resources.displayMetrics.density
    private val scaledDensity = context.resources.displayMetrics.scaledDensity

    private val historySize = 72
    private val history = FloatArray(historySize)
    private var head = 0
    private var pendingPeak = 0f
    private var smoothedLevel = 0f
    private var lastSampleMs = 0L

    private var mode = Mode.IDLE
    private var targetProgress = 0f
    private var displayProgress = 0f
    private var indeterminate = true
    private var startMs = SystemClock.uptimeMillis()

    private val recColor = context.getColor(R.color.accent_record)
    private val liveColor = context.getColor(R.color.accent_live)
    private val progressColor = context.getColor(R.color.brand)
    private val ruleColor = context.getColor(R.color.outline_strong)
    private val inkMuted = context.getColor(R.color.on_surface_muted)
    private val inkPrimary = context.getColor(R.color.on_surface)

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }
    private val headPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("monospace", Typeface.NORMAL)
        textSize = 10.5f * scaledDensity
        color = inkMuted
    }
    private val barRect = RectF()
    private val trackRect = RectF()
    private var animating = false

    private val tick = object : Runnable {
        override fun run() {
            if (!isShown || mode == Mode.IDLE) {
                animating = false
                return
            }
            val now = SystemClock.uptimeMillis()
            if (mode == Mode.RECORD || mode == Mode.LIVE) {
                // Push a new tape column ~22 times per second for crisp scrolling.
                if (now - lastSampleMs >= 45L) {
                    lastSampleMs = now
                    smoothedLevel = if (pendingPeak > smoothedLevel) {
                        smoothedLevel + (pendingPeak - smoothedLevel) * 0.72f
                    } else {
                        smoothedLevel + (pendingPeak - smoothedLevel) * 0.40f
                    }
                    history[head] = smoothedLevel.coerceIn(0.03f, 1f)
                    head = (head + 1) % historySize
                    pendingPeak = 0f
                }
            } else if (mode == Mode.PROGRESS && !indeterminate) {
                val diff = targetProgress - displayProgress
                if (abs(diff) > 0.002f) {
                    displayProgress += diff * 0.22f
                } else {
                    displayProgress = targetProgress
                }
            }
            invalidate()
            postOnAnimation(this)
        }
    }

    fun setMode(newMode: Mode) {
        if (mode == newMode) return
        mode = newMode
        startMs = SystemClock.uptimeMillis()
        when (newMode) {
            Mode.IDLE -> {
                history.fill(0f)
                pendingPeak = 0f
                smoothedLevel = 0f
                stopAnim()
                invalidate()
            }
            Mode.RECORD, Mode.LIVE -> {
                history.fill(0f)
                head = 0
                pendingPeak = 0f
                smoothedLevel = 0f
                lastSampleMs = SystemClock.uptimeMillis()
                startAnim()
            }
            Mode.PROGRESS -> {
                displayProgress = 0f
                targetProgress = 0f
                indeterminate = true
                startAnim()
            }
        }
    }

    fun pushLevel(rawLevel: Float) {
        val clamped = rawLevel.coerceIn(0f, 1f)
        if (clamped > pendingPeak) pendingPeak = clamped
    }

    fun setProgress(pct: Int) {
        indeterminate = false
        targetProgress = (pct.coerceIn(0, 100)) / 100f
        if (!animating && mode == Mode.PROGRESS && isShown) {
            startAnim()
        }
    }

    fun setIndeterminate() {
        indeterminate = true
        if (!animating && mode == Mode.PROGRESS && isShown) {
            startAnim()
        }
    }

    private fun startAnim() {
        if (animating || !isShown) return
        animating = true
        removeCallbacks(tick)
        postOnAnimation(tick)
    }

    private fun stopAnim() {
        animating = false
        removeCallbacks(tick)
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE) {
            stopAnim()
        } else if (mode != Mode.IDLE) {
            startAnim()
        }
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
        val w = right - left
        val h = bottom - top
        if (w <= 0f || h <= 0f) return

        val rulerBottom = top + 16f * density
        drawRuler(canvas, left, right, top, rulerBottom)

        val meterTop = rulerBottom + 6f * density
        val meterBottom = bottom - 4f * density
        val cy = (meterTop + meterBottom) / 2f
        val meterH = (meterBottom - meterTop).coerceAtLeast(8f * density)

        when (mode) {
            Mode.IDLE -> drawIdle(canvas, left, right, cy, meterTop, meterBottom)
            Mode.RECORD -> drawTape(canvas, left, right, cy, meterH, recColor)
            Mode.LIVE -> drawTape(canvas, left, right, cy, meterH, liveColor)
            Mode.PROGRESS -> drawProgress(canvas, left, right, cy, meterH)
        }
    }

    private fun drawRuler(canvas: Canvas, left: Float, right: Float, top: Float, bottom: Float) {
        val w = right - left
        val majorCount = 6
        tickPaint.color = ruleColor
        tickPaint.alpha = 200
        canvas.drawLine(left, bottom, right, bottom, tickPaint)

        val totalTicks = majorCount * 4
        for (i in 0..totalTicks) {
            val x = left + (w * i / totalTicks)
            val isMajor = i % 4 == 0
            val tickTop = if (isMajor) bottom - 8f * density else bottom - 4f * density
            tickPaint.alpha = if (isMajor) 230 else 110
            canvas.drawLine(x, tickTop, x, bottom, tickPaint)
        }

        textPaint.color = inkMuted
        textPaint.textAlign = Paint.Align.LEFT
        canvas.drawText(if (mode == Mode.PROGRESS) "FILE" else "16 kHz · MONO", left, top + 9f * density, textPaint)
        textPaint.textAlign = Paint.Align.RIGHT
        val tag = when (mode) {
            Mode.IDLE -> "STANDBY"
            Mode.RECORD -> "REC"
            Mode.LIVE -> "LIVE"
            Mode.PROGRESS -> if (indeterminate) "…" else "${(displayProgress * 100f).toInt()}%"
        }
        textPaint.color = when (mode) {
            Mode.RECORD -> recColor
            Mode.LIVE -> liveColor
            Mode.PROGRESS -> inkPrimary
            Mode.IDLE -> inkMuted
        }
        canvas.drawText(tag, right, top + 9f * density, textPaint)
    }

    private fun drawIdle(
        canvas: Canvas,
        left: Float,
        right: Float,
        cy: Float,
        top: Float,
        bottom: Float
    ) {
        // Subtle dashed centerline + crisp standby marker
        tickPaint.color = ruleColor
        tickPaint.alpha = 140
        canvas.drawLine(left, cy, right, cy, tickPaint)

        val slot = (right - left) / 36f
        val barW = 2f * density
        barPaint.color = ruleColor
        barPaint.alpha = 120
        for (i in 0 until 36) {
            val x = left + i * slot + (slot - barW) / 2f
            val h = if (i % 6 == 0) 10f * density else 4f * density
            barRect.set(x, cy - h / 2f, x + barW, cy + h / 2f)
            canvas.drawRoundRect(barRect, barW / 2f, barW / 2f, barPaint)
        }

        // Playhead resting line on right edge
        val playX = right - 18f * density
        headPaint.color = inkMuted
        headPaint.alpha = 110
        canvas.drawLine(playX, top + 4f * density, playX, bottom - 4f * density, headPaint)
    }

    private fun drawTape(
        canvas: Canvas,
        left: Float,
        right: Float,
        cy: Float,
        meterH: Float,
        accent: Int
    ) {
        val playX = right - 18f * density
        val tapeW = playX - left
        val slot = tapeW / historySize
        val barW = (slot * 0.60f).coerceAtLeast(1.8f * density).coerceAtMost(3.5f * density)
        val radius = barW / 2f
        val minBar = 3f * density

        // Subtle centerline
        tickPaint.color = ruleColor
        tickPaint.alpha = 100
        canvas.drawLine(left, cy, right, cy, tickPaint)

        for (i in 0 until historySize) {
            val idx = (head + i) % historySize
            val amp = history[idx]
            val fade = (i.toFloat() / historySize).coerceIn(0.22f, 1f)
            val barH = minBar + (meterH - minBar) * amp
            val x = left + i * slot + (slot - barW) / 2f
            barRect.set(x, cy - barH / 2f, x + barW, cy + barH / 2f)
            barPaint.color = if (amp > 0.04f) accent else ruleColor
            barPaint.alpha = if (amp > 0.04f) (fade * 255f).toInt().coerceIn(50, 255) else 90
            canvas.drawRoundRect(barRect, radius, radius, barPaint)
        }

        // Sharp moving-tape playhead indicator
        headPaint.color = inkPrimary
        headPaint.alpha = 240
        canvas.drawLine(playX, cy - meterH / 2f, playX, cy + meterH / 2f, headPaint)
        barPaint.color = accent
        barPaint.alpha = 255
        canvas.drawCircle(playX, cy - meterH / 2f, 2.5f * density, barPaint)
    }

    private fun drawProgress(
        canvas: Canvas,
        left: Float,
        right: Float,
        cy: Float,
        meterH: Float
    ) {
        val barH = 8f * density
        val r = barH / 2f
        trackRect.set(left, cy - r, right, cy + r)
        barPaint.color = ruleColor
        barPaint.alpha = 120
        canvas.drawRoundRect(trackRect, r, r, barPaint)

        barPaint.color = progressColor
        barPaint.alpha = 255
        if (indeterminate) {
            val w = right - left
            val segW = w * 0.28f
            val period = 1100f
            val phase = ((SystemClock.uptimeMillis() - startMs) % period.toLong()) / period
            val sx = left - segW + (w + segW * 2f) * phase
            barRect.set(sx.coerceAtLeast(left), cy - r, (sx + segW).coerceAtMost(right), cy + r)
            if (barRect.right > barRect.left) {
                canvas.drawRoundRect(barRect, r, r, barPaint)
            }
        } else {
            val endX = left + (right - left) * displayProgress.coerceIn(0f, 1f)
            if (endX > left + 1f) {
                barRect.set(left, cy - r, endX, cy + r)
                canvas.drawRoundRect(barRect, r, r, barPaint)
                // Crisp playhead marker
                headPaint.color = progressColor
                headPaint.alpha = 240
                canvas.drawLine(endX, cy - meterH * 0.35f, endX, cy + meterH * 0.35f, headPaint)
            }
        }
    }
}
