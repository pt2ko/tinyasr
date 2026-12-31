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
import kotlin.math.cos
import kotlin.math.sin

/**
 * Ultra-lightweight 120 Hz-friendly AMOLED aurora backdrop: draws 3 soft,
 * slow-drifting translucent radial orbs over pure `#000000` black.
 * Zero per-frame allocations; pauses automatically when hidden or detached.
 */
class AmbientAuroraView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var primaryColor = context.getColor(R.color.brand)
    private var secondaryColor = context.getColor(R.color.accent_live)
    private var activeBoost = false
    private var startMs = SystemClock.uptimeMillis()

    private val orb1Paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val orb2Paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val orb3Paint = Paint(Paint.ANTI_ALIAS_FLAG)

    private var unitRadius = 1f
    private var animRunning = false

    private val tick = object : Runnable {
        override fun run() {
            if (!animRunning || !isShown) {
                animRunning = false
                return
            }
            invalidate()
            postOnAnimation(this)
        }
    }

    fun setPalette(primary: Int, secondary: Int, boosted: Boolean) {
        if (primaryColor == primary && secondaryColor == secondary && activeBoost == boosted) return
        primaryColor = primary
        secondaryColor = secondary
        activeBoost = boosted
        rebuildShaders()
        if (isShown) invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        unitRadius = (minOf(w, h).coerceAtLeast(1) * 0.62f)
        rebuildShaders()
    }

    private fun rebuildShaders() {
        val r = unitRadius
        if (r <= 1f) return
        val a1 = if (activeBoost) 72 else 46
        val a2 = if (activeBoost) 54 else 32
        val a3 = if (activeBoost) 40 else 22

        orb1Paint.shader = makeRadial(r, primaryColor, a1)
        orb2Paint.shader = makeRadial(r * 0.85f, secondaryColor, a2)
        orb3Paint.shader = makeRadial(r * 0.7f, primaryColor, a3)
    }

    private fun makeRadial(radius: Float, color: Int, alpha: Int): Shader {
        val cr = Color.red(color)
        val cg = Color.green(color)
        val cb = Color.blue(color)
        return RadialGradient(
            0f, 0f, radius,
            intArrayOf(
                Color.argb(alpha, cr, cg, cb),
                Color.argb(alpha / 3, cr, cg, cb),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    private fun startAnim() {
        if (animRunning || !isShown) return
        animRunning = true
        removeCallbacks(tick)
        postOnAnimation(tick)
    }

    private fun stopAnim() {
        animRunning = false
        removeCallbacks(tick)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startAnim()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE) {
            startAnim()
        } else {
            stopAnim()
        }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus && isShown) {
            startAnim()
        } else {
            stopAnim()
        }
    }

    override fun onDetachedFromWindow() {
        stopAnim()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val r = unitRadius
        if (w <= 0f || h <= 0f || r <= 1f) return

        val speed = if (activeBoost) 1.55 else 0.75
        val t = ((SystemClock.uptimeMillis() - startMs) / 1000.0) * speed

        // Orb 1: top-left sweeping gently rightward
        val x1 = w * (0.24f + 0.14f * sin(t * 0.42).toFloat())
        val y1 = h * (0.14f + 0.08f * cos(t * 0.35).toFloat())
        canvas.save()
        canvas.translate(x1, y1)
        canvas.drawCircle(0f, 0f, r, orb1Paint)
        canvas.restore()

        // Orb 2: top-right counter-drift
        val x2 = w * (0.78f + 0.12f * cos(t * 0.38).toFloat())
        val y2 = h * (0.20f + 0.10f * sin(t * 0.31).toFloat())
        canvas.save()
        canvas.translate(x2, y2)
        canvas.drawCircle(0f, 0f, r * 0.85f, orb2Paint)
        canvas.restore()

        // Orb 3: soft lower horizon shimmer
        val x3 = w * (0.50f + 0.18f * sin(t * 0.25 + 1.4).toFloat())
        val y3 = h * (0.48f + 0.08f * cos(t * 0.29 + 0.6).toFloat())
        canvas.save()
        canvas.translate(x3, y3)
        canvas.drawCircle(0f, 0f, r * 0.7f, orb3Paint)
        canvas.restore()
    }
}
