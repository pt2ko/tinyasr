package dev.tinyasr.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.OvershootInterpolator
import kotlin.math.cos
import kotlin.math.sin

/**
 * Tactile Record / Stop shutter button with vibrant dome gradient:
 * - Vermilion -> coral -> amber gradient inner cap with crisp specular rim.
 * - Outer machined bezel + recessed inner ring + 24 radial compass detent ticks.
 * - Voice-reactive glowing concentric halo driven live by microphone RMS.
 * - Smooth spring-physics morph between Record circle and Stop rounded square.
 */
class ShutterButtonView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = context.resources.displayMetrics.density
    private val recColor = context.getColor(R.color.accent_record)
    private val recEndColor = context.getColor(R.color.accent_record_end)
    private val ringColor = context.getColor(R.color.on_surface)
    private val innerRingColor = context.getColor(R.color.outline_strong)
    private val disabledColor = context.getColor(R.color.on_disabled)

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.4f * density
    }
    private val groovePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = innerRingColor
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * density
        color = recColor
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = recColor
    }
    private val specPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * density
        color = 0x50FFFFFF
    }
    private val shapeRect = RectF()
    private var domeShader: LinearGradient? = null

    private var recording = false
    private var morph = 0f
    private var pulsePhase = 0f
    private var reactiveLevel = 0f
    private var pendingLevel = 0f
    private var morphAnim: ValueAnimator? = null
    private var pulseAnim: ValueAnimator? = null
    private val spring = OvershootInterpolator(1.6f)

    init {
        isClickable = true
        isFocusable = true
        contentDescription = context.getString(R.string.record)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        domeShader = LinearGradient(
            w * 0.22f, h * 0.18f, w * 0.78f, h * 0.82f,
            intArrayOf(recEndColor, recColor, 0xFFE11D48.toInt()),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    fun pushLevel(rawLevel: Float) {
        if (!recording) return
        val clamped = rawLevel.coerceIn(0f, 1f)
        if (clamped > pendingLevel) pendingLevel = clamped
    }

    fun setRecording(isRecording: Boolean, animated: Boolean = true) {
        if (recording == isRecording) return
        recording = isRecording
        contentDescription = context.getString(
            if (isRecording) R.string.stop_recording else R.string.record
        )
        morphAnim?.cancel()
        val target = if (isRecording) 1f else 0f
        if (animated && isShown) {
            morphAnim = ValueAnimator.ofFloat(morph, target).apply {
                duration = 250L
                interpolator = spring
                addUpdateListener {
                    morph = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        } else {
            morph = target
            invalidate()
        }
        if (isRecording) startPulse() else stopPulse()
    }

    private fun startPulse() {
        pulseAnim?.cancel()
        pulseAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1280L
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener {
                pulsePhase = it.animatedValue as Float
                reactiveLevel += (pendingLevel - reactiveLevel) * 0.28f
                pendingLevel *= 0.86f
                invalidate()
            }
            start()
        }
    }

    private fun stopPulse() {
        pulseAnim?.cancel()
        pulseAnim = null
        pulsePhase = 0f
        reactiveLevel = 0f
        pendingLevel = 0f
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                animate().scaleX(0.90f).scaleY(0.90f).setDuration(75L).start()
            }
            MotionEvent.ACTION_UP -> {
                animate().scaleX(1f).scaleY(1f).setInterpolator(spring).setDuration(240L).start()
                try {
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                } catch (_: Throwable) {
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                animate().scaleX(1f).scaleY(1f).setInterpolator(spring).setDuration(200L).start()
            }
        }
        return super.onTouchEvent(event)
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        invalidate()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE) {
            pulseAnim?.cancel()
        } else if (recording && pulseAnim?.isRunning != true) {
            startPulse()
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) {
            pulseAnim?.cancel()
        } else if (recording && pulseAnim?.isRunning != true) {
            startPulse()
        }
    }

    override fun onDetachedFromWindow() {
        morphAnim?.cancel()
        pulseAnim?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val outerR = minOf(cx, cy) - 9f * density
        if (outerR <= 6f) return

        // Soft warm ambient halo under active shutter button
        if (isEnabled) {
            glowPaint.alpha = if (recording) (48f + reactiveLevel * 42f).toInt().coerceIn(48, 95) else 22
            canvas.drawCircle(cx, cy, outerR + (if (recording) 6.5f else 2f) * density, glowPaint)
        }

        // Voice-reactive expanding concentric ripples while recording
        if (recording) {
            val basePulse = 4.6f * density * pulsePhase
            val voiceBoost = 6.2f * density * reactiveLevel
            haloPaint.color = recEndColor
            haloPaint.alpha = (((1f - pulsePhase) * 185f) + reactiveLevel * 40f).toInt().coerceIn(0, 220)
            canvas.drawCircle(cx, cy, outerR + basePulse + voiceBoost * 0.45f, haloPaint)

            if (reactiveLevel > 0.04f) {
                haloPaint.color = recColor
                haloPaint.alpha = (reactiveLevel * 155f).toInt().coerceIn(24, 155)
                canvas.drawCircle(cx, cy, outerR + 1.8f * density + voiceBoost * 0.65f, haloPaint)
            }
        }

        // 24 radial compass detent ticks with gentle traveling sweep while recording
        val tickCount = 24
        val tIn = outerR + 2.4f * density
        val tOutMajor = outerR + 5.2f * density
        val tOutMinor = outerR + 3.8f * density
        val sweepIdx = (pulsePhase * tickCount)
        for (i in 0 until tickCount) {
            val isMajor = i % 6 == 0
            val angle = (i * (360.0 / tickCount) - 90.0) * Math.PI / 180.0
            val cosA = cos(angle).toFloat()
            val sinA = sin(angle).toFloat()
            val r2 = if (isMajor) tOutMajor else tOutMinor
            if (recording) {
                val dist = minOf(
                    kotlin.math.abs(i - sweepIdx),
                    tickCount - kotlin.math.abs(i - sweepIdx)
                )
                val lit = (1f - (dist / 4f)).coerceIn(0f, 1f)
                tickPaint.color = if (lit > 0.35f) recEndColor else recColor
                tickPaint.alpha = (85 + lit * 165).toInt().coerceIn(85, 250)
            } else {
                tickPaint.color = innerRingColor
                tickPaint.alpha = if (!isEnabled) 45 else if (isMajor) 165 else 75
            }
            canvas.drawLine(cx + cosA * tIn, cy + sinA * tIn, cx + cosA * r2, cy + sinA * r2, tickPaint)
        }

        // Outer bezel ring + inner recessed groove
        ringPaint.color = when {
            !isEnabled -> disabledColor
            recording -> recEndColor
            else -> ringColor
        }
        ringPaint.alpha = if (isEnabled) 248 else 110
        canvas.drawCircle(cx, cy, outerR, ringPaint)

        groovePaint.alpha = if (isEnabled) 130 else 55
        canvas.drawCircle(cx, cy, outerR - 3.6f * density, groovePaint)

        // Morphing inner vermilion-coral-amber dome <-> rounded stop square
        val circleHalf = outerR - 6.8f * density
        val squareHalf = outerR * 0.43f
        val half = circleHalf + (squareHalf - circleHalf) * morph
        val corner = circleHalf + (7f * density - circleHalf) * morph

        shapeRect.set(cx - half, cy - half, cx + half, cy + half)
        if (isEnabled && domeShader != null) {
            fillPaint.shader = domeShader
            fillPaint.alpha = 255
        } else {
            fillPaint.shader = null
            fillPaint.color = if (isEnabled) recColor else disabledColor
            fillPaint.alpha = if (isEnabled) 255 else 105
        }
        canvas.drawRoundRect(shapeRect, corner, corner, fillPaint)
        fillPaint.shader = null

        // Crisp inner specular rim for rich physical dome depth
        if (isEnabled) {
            val inset = 1.4f * density
            shapeRect.set(cx - half + inset, cy - half + inset, cx + half - inset, cy + half - inset)
            specPaint.alpha = 68
            canvas.drawRoundRect(
                shapeRect,
                (corner - inset).coerceAtLeast(2f),
                (corner - inset).coerceAtLeast(2f),
                specPaint
            )
        }
    }
}
