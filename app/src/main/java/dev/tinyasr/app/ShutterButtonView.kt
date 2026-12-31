package dev.tinyasr.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.OvershootInterpolator

/**
 * Tactile hardware Record / Stop shutter button:
 * - Outer machined ring in crisp chalk-white (muted when disabled).
 * - Inner vermilion disc smoothly morphs into a rounded stop square when active.
 * - Subtle expanding hairline ring ticks gently only while recording.
 */
class ShutterButtonView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = context.resources.displayMetrics.density
    private val recColor = context.getColor(R.color.accent_record)
    private val ringColor = context.getColor(R.color.on_surface)
    private val disabledColor = context.getColor(R.color.on_disabled)

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
    }
    private val pulsePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        color = recColor
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val shapeRect = RectF()

    private var recording = false
    private var morph = 0f // 0 = circle (Record), 1 = rounded square (Stop)
    private var pulsePhase = 0f
    private var morphAnim: ValueAnimator? = null
    private var pulseAnim: ValueAnimator? = null
    private val spring = OvershootInterpolator(1.5f)

    init {
        isClickable = true
        isFocusable = true
        contentDescription = context.getString(R.string.record)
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
                duration = 240L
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

        if (isRecording) {
            startPulse()
        } else {
            stopPulse()
        }
    }

    private fun startPulse() {
        pulseAnim?.cancel()
        pulseAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1250L
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener {
                pulsePhase = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun stopPulse() {
        pulseAnim?.cancel()
        pulseAnim = null
        pulsePhase = 0f
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                animate().scaleX(0.92f).scaleY(0.92f).setDuration(80L).start()
            }
            MotionEvent.ACTION_UP -> {
                animate().scaleX(1f).scaleY(1f).setInterpolator(spring).setDuration(220L).start()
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

    override fun onDetachedFromWindow() {
        morphAnim?.cancel()
        pulseAnim?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val outerR = minOf(cx, cy) - 6f * density
        if (outerR <= 4f) return

        // Crisp hairline pulse ring while recording
        if (recording && pulsePhase > 0f) {
            val pr = outerR + 5.5f * density * pulsePhase
            pulsePaint.alpha = ((1f - pulsePhase) * 180f).toInt().coerceIn(0, 180)
            canvas.drawCircle(cx, cy, pr, pulsePaint)
        }

        // Machined outer bezel ring
        ringPaint.color = when {
            !isEnabled -> disabledColor
            recording -> recColor
            else -> ringColor
        }
        ringPaint.alpha = if (isEnabled) 240 else 110
        canvas.drawCircle(cx, cy, outerR, ringPaint)

        // Morphing inner circle <-> rounded square
        val circleHalf = outerR - 6.5f * density
        val squareHalf = outerR * 0.44f
        val half = circleHalf + (squareHalf - circleHalf) * morph
        val corner = circleHalf + (6.5f * density - circleHalf) * morph

        shapeRect.set(cx - half, cy - half, cx + half, cy + half)
        fillPaint.color = if (isEnabled) recColor else disabledColor
        fillPaint.alpha = if (isEnabled) 255 else 110
        canvas.drawRoundRect(shapeRect, corner, corner, fillPaint)
    }
}
