package dev.tinyasr.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs

/**
 * Lightweight 120 Hz-friendly AMOLED audio waveform visualizer backed by real
 * microphone RMS levels. Zero per-frame allocations.
 */
class WaveformView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val barCount = 28
    private val levels = FloatArray(barCount)
    private val targetLevels = FloatArray(barCount)
    private var barColor = context.getColor(R.color.accent_live)
    private var idleColor = context.getColor(R.color.outline_strong)
    private var active = false

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val rect = RectF()
    private val density = context.resources.displayMetrics.density

    private val tick = object : Runnable {
        override fun run() {
            if (!isShown) {
                return
            }
            var moving = false
            for (i in 0 until barCount) {
                val cur = levels[i]
                val tgt = targetLevels[i]
                val next = if (tgt > cur) {
                    cur + (tgt - cur) * 0.42f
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
        barColor = color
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

        val slot = w / barCount
        val barWidth = (slot * 0.54f).coerceAtLeast(2f * density).coerceAtMost(slot - 1.5f * density)
        val radius = barWidth / 2f
        val minBar = 3f * density
        val cy = paddingTop + h / 2f

        for (i in 0 until barCount) {
            val energy = levels[i].coerceIn(0f, 1f)
            val barH = minBar + (h - minBar) * energy
            val left = paddingLeft + i * slot + (slot - barWidth) / 2f
            rect.set(left, cy - barH / 2f, left + barWidth, cy + barH / 2f)
            paint.color = if (energy > 0.04f) barColor else idleColor
            paint.alpha = if (energy > 0.04f) (135 + (energy * 120).toInt()).coerceIn(0, 255) else 120
            canvas.drawRoundRect(rect, radius, radius, paint)
        }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(tick)
        super.onDetachedFromWindow()
    }
}
