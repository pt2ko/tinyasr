package dev.tinyasr.app

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.OvershootInterpolator
import kotlin.math.abs

/**
 * Tactile single-view segmented switch supporting tap and finger drag-scrubbing,
 * spring settle physics, smooth ink crossfade, and a subtle vibrant bottom sheen.
 */
class SegmentedSwitchView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = context.resources.displayMetrics.density
    private val scaledDensity = context.resources.displayMetrics.scaledDensity

    private var labels: List<String> = emptyList()
    private var selectedIndex = 0
    private var thumbPos = 0f
    private var dragging = false
    private var dragHoverIndex = -1
    private var slideAnim: ValueAnimator? = null
    private var onSelectedListener: ((Int) -> Unit)? = null

    private val argb = ArgbEvaluator()
    private val trackColor = context.getColor(R.color.surface_well)
    private val trackStroke = context.getColor(R.color.outline_strong)
    private val textActive = context.getColor(R.color.on_brand)
    private val textIdle = context.getColor(R.color.on_surface_muted)
    private val cyanColor = context.getColor(R.color.spectral_cyan)
    private val violetColor = context.getColor(R.color.spectral_violet)

    private var thumbShader: LinearGradient? = null

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = trackColor
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = trackStroke
    }
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = context.getColor(R.color.brand)
    }
    private val accentEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = 0x66FFFFFF
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 12.5f * scaledDensity
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private val trackRect = RectF()
    private val thumbRect = RectF()
    private val springInterp = OvershootInterpolator(0.85f)

    init {
        isClickable = true
        isFocusable = true
        minimumHeight = (48f * density).toInt()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        thumbShader = LinearGradient(
            0f, 0f, w.toFloat(), 0f,
            intArrayOf(cyanColor, context.getColor(R.color.spectral_blue), violetColor),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    fun setOptions(items: List<String>, initialIndex: Int = 0, onSelected: (Int) -> Unit) {
        labels = items
        selectedIndex = initialIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0))
        thumbPos = selectedIndex.toFloat()
        onSelectedListener = onSelected
        invalidate()
    }

    fun setSelectedIndex(index: Int, animated: Boolean = true) {
        if (labels.isEmpty()) return
        val clamped = index.coerceIn(0, labels.lastIndex)
        if (clamped == selectedIndex && !animated && abs(thumbPos - clamped) < 0.01f) return
        selectedIndex = clamped
        slideAnim?.cancel()
        if (animated && isShown) {
            slideAnim = ValueAnimator.ofFloat(thumbPos, clamped.toFloat()).apply {
                duration = 230L
                interpolator = springInterp
                addUpdateListener {
                    thumbPos = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        } else {
            thumbPos = clamped.toFloat()
            invalidate()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredH = (48f * density).toInt()
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), resolveSize(desiredH, heightMeasureSpec))
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled || labels.isEmpty()) return super.onTouchEvent(event)
        val count = labels.size
        val usableW = (width - paddingLeft - paddingRight).coerceAtLeast(1).toFloat()
        val relX = (event.x - paddingLeft).coerceIn(0f, usableW)
        val frac = (relX / usableW) * count - 0.5f
        val idx = ((relX / usableW) * count).toInt().coerceIn(0, labels.lastIndex)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                slideAnim?.cancel()
                dragging = true
                dragHoverIndex = idx
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragging) {
                    thumbPos = frac.coerceIn(0f, labels.lastIndex.toFloat())
                    if (idx != dragHoverIndex) {
                        dragHoverIndex = idx
                        tickHaptic()
                    }
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                dragging = false
                dragHoverIndex = -1
                val changed = idx != selectedIndex
                if (changed) tickHaptic()
                setSelectedIndex(idx, animated = true)
                if (changed) onSelectedListener?.invoke(idx)
                performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                dragging = false
                dragHoverIndex = -1
                setSelectedIndex(selectedIndex, animated = true)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun tickHaptic() {
        try {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        } catch (_: Throwable) {
        }
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onDetachedFromWindow() {
        slideAnim?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val count = labels.size
        if (count == 0) return

        val pad = 4f * density
        val left = paddingLeft.toFloat() + 1f * density
        val top = paddingTop.toFloat() + 4f * density
        val right = (width - paddingRight).toFloat() - 1f * density
        val bottom = (height - paddingBottom).toFloat() - 4f * density
        val radius = 12f * density

        trackRect.set(left, top, right, bottom)
        canvas.drawRoundRect(trackRect, radius, radius, trackPaint)
        canvas.drawRoundRect(trackRect, radius, radius, strokePaint)

        val segW = (right - left - pad * 2f) / count
        val clampedPos = thumbPos.coerceIn(-0.08f, labels.lastIndex + 0.08f)
        val tLeft = left + pad + segW * clampedPos
        val thumbR = 8.5f * density
        thumbRect.set(tLeft, top + pad, tLeft + segW, bottom - pad)
        canvas.drawRoundRect(thumbRect, thumbR, thumbR, thumbPaint)

        // Crisp top specular highlight + subtle spectral bottom accent line
        canvas.drawLine(
            thumbRect.left + thumbR,
            thumbRect.top + 1.2f * density,
            thumbRect.right - thumbR,
            thumbRect.top + 1.2f * density,
            sheenPaint
        )
        accentEdgePaint.shader = thumbShader
        canvas.drawLine(
            thumbRect.left + thumbR * 1.1f,
            thumbRect.bottom - 1.8f * density,
            thumbRect.right - thumbR * 1.1f,
            thumbRect.bottom - 1.8f * density,
            accentEdgePaint
        )

        val fm = textPaint.fontMetrics
        val baseline = (top + bottom) / 2f - (fm.ascent + fm.descent) / 2f
        for (i in 0 until count) {
            val cx = left + pad + segW * (i + 0.5f)
            val closeness = (1f - abs(i - thumbPos)).coerceIn(0f, 1f)
            textPaint.color = argb.evaluate(closeness, textIdle, textActive) as Int
            canvas.drawText(labels[i], cx, baseline, textPaint)
        }
    }
}
