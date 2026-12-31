package dev.tinyasr.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View

/**
 * Lightweight 120 Hz-friendly concentric radial halo rings for OLED studio views.
 * Zero per-frame allocations; pauses automatically when idle or hidden.
 */
class PulseRingsView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var accentColor = context.getColor(R.color.brand_bright)
    private var active = false
    private var startMs = 0L

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.75f * context.resources.displayMetrics.density
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!active || !isShown) return
            invalidate()
            postOnAnimation(this)
        }
    }

    fun setAccentColor(color: Int) {
        if (accentColor == color) return
        accentColor = color
        if (isShown) invalidate()
    }

    fun setActive(isActive: Boolean) {
        if (active == isActive) return
        active = isActive
        removeCallbacks(tick)
        if (isActive) {
            startMs = SystemClock.uptimeMillis()
            if (isShown) {
                postOnAnimation(tick)
            }
        } else {
            invalidate()
        }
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
        if (!active) return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val cx = w / 2f
        val cy = h / 2f
        val maxR = minOf(cx, cy) - ringPaint.strokeWidth
        val minR = maxR * 0.56f
        if (maxR <= minR) return

        val periodMs = 1500f
        val elapsed = (SystemClock.uptimeMillis() - startMs).coerceAtLeast(0L).toFloat()

        ringPaint.color = accentColor
        for (i in 0 until 2) {
            val phase = ((elapsed / periodMs) + i * 0.5f) % 1f
            // Smooth ease-out expansion with clean fade to transparent at rim
            val eased = 1f - (1f - phase) * (1f - phase)
            val radius = minR + (maxR - minR) * eased
            val alpha = ((1f - phase) * 145f).toInt().coerceIn(0, 145)
            ringPaint.alpha = alpha
            canvas.drawCircle(cx, cy, radius, ringPaint)
        }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(tick)
        super.onDetachedFromWindow()
    }
}
