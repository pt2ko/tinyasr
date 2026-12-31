package dev.tinyasr.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator

/**
 * Clean, single-view segmented control with a smoothly sliding chalk-white
 * thumb. Replaces cluttered multi-View pill rows with crisp hardware motion.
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
    private var slideAnim: ValueAnimator? = null
    private var onSelectedListener: ((Int) -> Unit)? = null

    private val trackColor = context.getColor(R.color.surface_well)
    private val trackStroke = context.getColor(R.color.outline)
    private val thumbColor = context.getColor(R.color.brand)
    private val textActive = context.getColor(R.color.on_brand)
    private val textIdle = context.getColor(R.color.on_surface_muted)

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
        color = thumbColor
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 12.5f * scaledDensity
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private val trackRect = RectF()
    private val thumbRect = RectF()
    private val slideInterp = DecelerateInterpolator(2.0f)

    init {
        isClickable = true
        isFocusable = true
        minimumHeight = (48f * density).toInt()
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
        if (clamped == selectedIndex && !animated) return
        selectedIndex = clamped
        slideAnim?.cancel()
        if (animated && isShown) {
            slideAnim = ValueAnimator.ofFloat(thumbPos, clamped.toFloat()).apply {
                duration = 190L
                interpolator = slideInterp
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
        val h = resolveSize(desiredH, heightMeasureSpec)
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, h)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled || labels.isEmpty()) return super.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            val usableW = (width - paddingLeft - paddingRight).coerceAtLeast(1)
            val idx = (((event.x - paddingLeft) / usableW) * labels.size)
                .toInt()
                .coerceIn(0, labels.lastIndex)
            if (idx != selectedIndex) {
                try {
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                } catch (_: Throwable) {
                }
                setSelectedIndex(idx, animated = true)
                onSelectedListener?.invoke(idx)
            }
            performClick()
            return true
        }
        return true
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
        val radius = 11f * density

        trackRect.set(left, top, right, bottom)
        canvas.drawRoundRect(trackRect, radius, radius, trackPaint)
        canvas.drawRoundRect(trackRect, radius, radius, strokePaint)

        val segW = (right - left - pad * 2f) / count
        val tLeft = left + pad + segW * thumbPos
        thumbRect.set(tLeft, top + pad, tLeft + segW, bottom - pad)
        canvas.drawRoundRect(thumbRect, 8f * density, 8f * density, thumbPaint)

        val fm = textPaint.fontMetrics
        val baseline = (top + bottom) / 2f - (fm.ascent + fm.descent) / 2f
        for (i in 0 until count) {
            val cx = left + pad + segW * (i + 0.5f)
            val dist = kotlin.math.abs(i - thumbPos).coerceIn(0f, 1f)
            textPaint.color = if (dist < 0.5f) textActive else textIdle
            canvas.drawText(labels[i], cx, baseline, textPaint)
        }
    }
}
