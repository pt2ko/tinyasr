package dev.tinyasr.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View

/**
 * Razor-sharp 2.5dp animated spectral light ribbon beneath the header.
 * Shifts color palette and sweep cadence smoothly by recorder state:
 * - IDLE: subtle cyan -> sapphire -> violet breathing sheen.
 * - RECORD: warm vermilion -> coral -> amber traveling sweep.
 * - LIVE: crisp emerald -> mint -> cyan active pulse.
 * - PROGRESS: brisk cyan -> sapphire -> violet pipeline sweep.
 *
 * Zero per-frame allocations (reuses cached LinearGradient + Matrix).
 */
class SpectralBarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class Mode { IDLE, RECORD, LIVE, PROGRESS }

    private var mode = Mode.IDLE
    private var shader: LinearGradient? = null
    private val shaderMatrix = Matrix()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private var phase = 0f
    private var lastFrameMs = SystemClock.uptimeMillis()
    private var animating = false

    private val idleColors = intArrayOf(
        0x1422D3EE,
        0xAA22D3EE.toInt(),
        0xCC4F8CFF.toInt(),
        0xAA8B5CF6.toInt(),
        0x148B5CF6
    )
    private val recColors = intArrayOf(
        0x18FF3B30,
        0xDDFF3B30.toInt(),
        0xFFFF6B3D.toInt(),
        0xDDFFAE42.toInt(),
        0x18FF3B30
    )
    private val liveColors = intArrayOf(
        0x1822E58B,
        0xDD22E58B.toInt(),
        0xFF18C6D8.toInt(),
        0xDD22D3EE.toInt(),
        0x1822E58B
    )
    private val progColors = intArrayOf(
        0x2222D3EE,
        0xFF22D3EE.toInt(),
        0xFF4F8CFF.toInt(),
        0xFF8B5CF6.toInt(),
        0x228B5CF6
    )
    private val stops = floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f)

    private val tick = object : Runnable {
        override fun run() {
            if (!isShown) {
                animating = false
                return
            }
            val now = SystemClock.uptimeMillis()
            val dt = ((now - lastFrameMs).coerceIn(1L, 64L)) / 1000f
            lastFrameMs = now
            val speed = when (mode) {
                Mode.IDLE -> 0.14f
                Mode.RECORD -> 0.42f
                Mode.LIVE -> 0.36f
                Mode.PROGRESS -> 0.68f
            }
            phase = (phase + dt * speed) % 1f
            invalidate()
            postOnAnimation(this)
        }
    }

    fun setMode(newMode: Mode) {
        if (mode == newMode) return
        mode = newMode
        rebuildShader(width)
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildShader(w)
    }

    private fun rebuildShader(w: Int) {
        if (w <= 0) return
        val colors = when (mode) {
            Mode.IDLE -> idleColors
            Mode.RECORD -> recColors
            Mode.LIVE -> liveColors
            Mode.PROGRESS -> progColors
        }
        shader = LinearGradient(0f, 0f, w.toFloat(), 0f, colors, stops, Shader.TileMode.MIRROR)
        paint.shader = shader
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
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val s = shader ?: return
        shaderMatrix.setTranslate(phase * w * 2f, 0f)
        s.setLocalMatrix(shaderMatrix)
        paint.alpha = if (mode == Mode.IDLE) 185 else 255
        canvas.drawRoundRect(0f, 0f, w, h, h / 2f, h / 2f, paint)
    }
}
