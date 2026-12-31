package dev.tinyasr.app

import android.animation.ObjectAnimator
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.ProgressBar

/**
 * Tactile spring-like press feedback, smooth visibility transitions, gliding
 * progress animation, and haptics tuned for 120 Hz One UI 7 panels.
 */
object UiMotion {

    private val springOut = OvershootInterpolator(1.6f)
    private val smoothOut = DecelerateInterpolator(1.8f)

    fun attachPressScale(view: View, pressedScale: Float = 0.96f) {
        view.setOnTouchListener { v, event ->
            if (!v.isEnabled) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate()
                        .scaleX(pressedScale)
                        .scaleY(pressedScale)
                        .setDuration(90L)
                        .start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setInterpolator(springOut)
                        .setDuration(220L)
                        .start()
                }
            }
            false
        }
    }

    fun haptic(view: View) {
        try {
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        } catch (_: Throwable) {
            // Ignore device-specific haptic quirks.
        }
    }

    /** Crisp micro-bounce confirmation on Copy / Save / Share / tuning pills. */
    fun pop(view: View) {
        view.animate().cancel()
        view.scaleX = 0.92f
        view.scaleY = 0.92f
        view.animate()
            .scaleX(1f)
            .scaleY(1f)
            .setInterpolator(springOut)
            .setDuration(220L)
            .start()
    }

    /** Gentle opacity fade-in when fresh text settles in the transcript well. */
    fun fadeIn(view: View, fromAlpha: Float = 0.55f, durationMs: Long = 190L) {
        view.animate().cancel()
        view.alpha = fromAlpha
        view.animate()
            .alpha(1f)
            .setInterpolator(smoothOut)
            .setDuration(durationMs)
            .start()
    }

    /** Smoothly reveals a hidden stage view (waveform, timer, progress bar). */
    fun showAnimated(view: View, durationMs: Long = 200L) {
        if (view.visibility == View.VISIBLE && view.alpha >= 0.99f) return
        view.animate().cancel()
        if (view.visibility != View.VISIBLE) {
            view.alpha = 0f
            view.scaleY = 0.92f
            view.visibility = View.VISIBLE
        }
        view.animate()
            .alpha(1f)
            .scaleY(1f)
            .setInterpolator(smoothOut)
            .setDuration(durationMs)
            .start()
    }

    /** Smoothly hides a stage view without triggering ScrollView layout thrash. */
    fun hideAnimated(view: View, durationMs: Long = 140L) {
        if (view.visibility != View.VISIBLE) return
        view.animate().cancel()
        view.animate()
            .alpha(0f)
            .scaleY(0.92f)
            .setDuration(durationMs)
            .withEndAction {
                view.visibility = View.GONE
                view.alpha = 1f
                view.scaleY = 1f
            }
            .start()
    }

    /** Glides a determinate ProgressBar smoothly between steps. */
    fun animateProgress(bar: ProgressBar, target: Int) {
        val current = bar.progress
        val clamped = target.coerceIn(0, bar.max)
        if (clamped == current) return
        ObjectAnimator.ofInt(bar, "progress", current, clamped).apply {
            duration = 160L
            interpolator = smoothOut
            start()
        }
    }
}
