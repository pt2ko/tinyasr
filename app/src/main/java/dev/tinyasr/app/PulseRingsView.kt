package dev.tinyasr.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View

/**
 * Lightweight 120 Hz-friendly concentric radial halo rings with a soft inner
 * glow core for OLED studio views. Zero per-frame allocations; pauses
 * automatically when idle or hidden.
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
        strokeWidth = 1.8f * context.resources.displayMetrics.density
    }
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private var coreShader: Shader? = null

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
        rebuildCoreShader()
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

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildCoreShader()
    }

    private fun rebuildCoreShader() {
        val cx = width / 2f
        val cy = height / 2f
        val r = minOf(cx, cy)
        if (r <= 1f) {
            coreShader = null
            return
        }
        coreShader = RadialGradient(
            cx, cy, r,
            intArrayOf(
                Color.argb(90, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        corePaint.shader = coreShader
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
        val minR = maxR * 0.50f
        if (maxR <= minR) return

        if (coreShader != null) {
            canvas.drawCircle(cx, cy, maxR * 0.92f, corePaint)
        }

        val periodMs = 1650f
        val elapsed = (SystemClock.uptimeMillis() - startMs).coerceAtLeast(0L).toFloat()

        ringPaint.color = accentColor
        for (i in 0 until 3) {
            val phase = ((elapsed / periodMs) + i / 3f) % 1f
            val eased = 1f - (1f - phase) * (1f - phase)
            val radius = minR + (maxR - minR) * eased
            val alpha = ((1f - phase) * 165f).toInt().coerceIn(0, 165)
            ringPaint.alpha = alpha
            canvas.drawCircle(cx, cy, radius, ringPaint)
        }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(tick)
        super.onDetachedFromWindow()
    }
}
