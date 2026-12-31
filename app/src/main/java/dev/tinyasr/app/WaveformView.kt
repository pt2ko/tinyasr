package dev.tinyasr.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs

/**
 * Lightweight 120 Hz-friendly AMOLED audio waveform visualizer backed by real
 * microphone RMS levels, with a cached vertical gradient shader, soft OLED
 * glow halo, and subtle center baseline. Zero per-frame allocations.
 */
class WaveformView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val barCount = 30
    private val levels = FloatArray(barCount)
    private val targetLevels = FloatArray(barCount)
    private var barColor = context.getColor(R.color.accent_live)
    private var idleColor = context.getColor(R.color.outline_strong)
    private var active = false

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * context.resources.displayMetrics.density
    }
    private val rect = RectF()
    private val glowRect = RectF()
    private val density = context.resources.displayMetrics.density
    private var cachedShader: Shader? = null

    private val tick = object : Runnable {
        override fun run() {
            if (!isShown) return
            var moving = false
            for (i in 0 until barCount) {
                val cur = levels[i]
                val tgt = targetLevels[i]
                val next = if (tgt > cur) {
                    cur + (tgt - cur) * 0.45f
                } else {
                    cur + (tgt - cur) * 0.16f
                }
                levels[i] = next
                if (abs(next - tgt) > 0.006f) moving = true
            }
            invalidate()
            if (active || moving) {
                postOnAnimation(this)
            }
        }
    }

    fun setAccentColor(color: Int) {
        if (barColor == color) return
        barColor = color
        rebuildShader(height)
        if (isShown) invalidate()
    }

    fun setActive(isActive: Boolean) {
        if (active == isActive) return
        active = isActive
        if (!isActive) {
            targetLevels.fill(0f)
            levels.fill(0f)
        }
        removeCallbacks(tick)
        if (isActive && isShown) {
            postOnAnimation(tick)
        } else {
            invalidate()
        }
    }

    /** Pushes a real normalized microphone RMS level in [0, 1]. */
    fun pushLevel(rawLevel: Float) {
        val clamped = rawLevel.coerceIn(0f, 1f)
        val mid = barCount / 2
        for (i in 0 until mid - 1) {
            targetLevels[i] = targetLevels[i + 1] * 0.94f
        }
        for (i in barCount - 1 downTo mid + 1) {
            targetLevels[i] = targetLevels[i - 1] * 0.94f
        }
        val shaped = clamped.coerceAtLeast(if (active) 0.08f else 0f)
        targetLevels[mid - 1] = shaped * 0.92f
        targetLevels[mid] = shaped
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildShader(h)
    }

    private fun rebuildShader(h: Int) {
        if (h <= 0) {
            cachedShader = null
            return
        }
        val peak = blendTowardWhite(barColor, 0.40f)
        cachedShader = LinearGradient(
            0f, paddingTop.toFloat(),
            0f, (h - paddingBottom).toFloat(),
            intArrayOf(peak, barColor, peak),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    private fun blendTowardWhite(color: Int, factor: Float): Int {
        val r = (Color.red(color) + (255 - Color.red(color)) * factor).toInt().coerceIn(0, 255)
        val g = (Color.green(color) + (255 - Color.green(color)) * factor).toInt().coerceIn(0, 255)
        val b = (Color.blue(color) + (255 - Color.blue(color)) * factor).toInt().coerceIn(0, 255)
        return Color.rgb(r, g, b)
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE) {
            removeCallbacks(tick)
        } else if (active) {
            removeCallbacks(tick)
            postOnAnimation(tick)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat() - paddingLeft - paddingRight
        val h = height.toFloat() - paddingTop - paddingBottom
        if (w <= 0f || h <= 0f) return

        val cy = paddingTop + h / 2f
        linePaint.color = if (active) barColor else idleColor
        linePaint.alpha = if (active) 46 else 36
        canvas.drawLine(paddingLeft.toFloat(), cy, (width - paddingRight).toFloat(), cy, linePaint)

        val slot = w / barCount
        val barWidth = (slot * 0.52f).coerceAtLeast(2f * density).coerceAtMost(slot - 1.5f * density)
        val radius = barWidth / 2f
        val minBar = 3f * density
        val glowPad = 1.8f * density

        for (i in 0 until barCount) {
            val energy = levels[i].coerceIn(0f, 1f)
            val barH = minBar + (h - minBar) * energy
            val left = paddingLeft + i * slot + (slot - barWidth) / 2f
            val top = cy - barH / 2f
            val bottom = cy + barH / 2f

            if (energy > 0.12f) {
                glowRect.set(left - glowPad, top - glowPad, left + barWidth + glowPad, bottom + glowPad)
                glowPaint.color = barColor
                glowPaint.alpha = (energy * 62f).toInt().coerceIn(0, 62)
                canvas.drawRoundRect(glowRect, radius + glowPad, radius + glowPad, glowPaint)
            }

            rect.set(left, top, left + barWidth, bottom)
            if (energy > 0.04f) {
                paint.shader = cachedShader
                paint.color = barColor
                paint.alpha = (155 + (energy * 100f).toInt()).coerceIn(0, 255)
            } else {
                paint.shader = null
                paint.color = idleColor
                paint.alpha = 115
            }
            canvas.drawRoundRect(rect, radius, radius, paint)
        }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(tick)
        super.onDetachedFromWindow()
    }
}
