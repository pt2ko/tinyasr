package dev.tinyasr.app

import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.OvershootInterpolator

/**
 * Tactile spring-like press feedback and haptics tuned for 120 Hz One UI 7 panels.
 */
object UiMotion {

    private val springOut = OvershootInterpolator(1.6f)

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
}
