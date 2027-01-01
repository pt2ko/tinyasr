package dev.tinyasr.app

import android.animation.ObjectAnimator
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.Button
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView

/**
 * Tactile spring-like press feedback, smooth text crossfades, inline action
 * confirmations, and haptics tuned for 120 Hz OLED panels.
 */
object UiMotion {

    private val springOut = OvershootInterpolator(1.6f)
    private val smoothOut = DecelerateInterpolator(2.0f)

    fun attachPressScale(view: View, pressedScale: Float = 0.96f) {
        view.setOnTouchListener { v, event ->
            if (!v.isEnabled) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate()
                        .scaleX(pressedScale)
                        .scaleY(pressedScale)
                        .setDuration(80L)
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

    /** Crisp micro-bounce confirmation on Copy / Save / Share / toggles. */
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
    fun fadeIn(view: View, fromAlpha: Float = 0.45f, durationMs: Long = 200L) {
        view.animate().cancel()
        view.alpha = fromAlpha
        view.animate()
            .alpha(1f)
            .setInterpolator(smoothOut)
            .setDuration(durationMs)
            .start()
    }

    /** Smoothly swaps a status line with a subtle slide + fade if changed. */
    fun swapText(view: TextView, newText: CharSequence) {
        if (view.text.toString() == newText.toString()) return
        view.animate().cancel()
        val shiftPx = 3.5f * view.resources.displayMetrics.density
        view.animate()
            .alpha(0.35f)
            .translationY(-shiftPx)
            .setDuration(75L)
            .withEndAction {
                view.text = newText
                view.translationY = shiftPx
                view.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setInterpolator(smoothOut)
                    .setDuration(140L)
                    .start()
            }
            .start()
    }

    /** Inline checkmark confirmation on a button (e.g., Copy -> Copied -> Copy). */
    fun flashButtonCheck(button: Button, tempLabel: Int, restoreLabel: Int, restoreStartDrawable: Int) {
        val pending = button.getTag(R.id.copy) as? Runnable
        if (pending != null) button.removeCallbacks(pending)
        val savedTint = button.compoundDrawableTintList

        button.setText(tempLabel)
        button.compoundDrawableTintList = null
        button.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_check, 0, 0, 0)
        pop(button)

        val restore = Runnable {
            button.setTag(R.id.copy, null)
            if (!button.isAttachedToWindow) return@Runnable
            button.setText(restoreLabel)
            button.setCompoundDrawablesWithIntrinsicBounds(restoreStartDrawable, 0, 0, 0)
            button.compoundDrawableTintList = savedTint
            fadeIn(button, fromAlpha = 0.72f, durationMs = 150L)
        }
        button.setTag(R.id.copy, restore)
        button.postDelayed(restore, 1400L)
    }

    /** Cancels any pending checkmark restore runnable to avoid leaking the Activity. */
    fun cancelFlash(button: Button) {
        val pending = button.getTag(R.id.copy) as? Runnable ?: return
        button.removeCallbacks(pending)
        button.setTag(R.id.copy, null)
    }

    /** Smoothly reveals a stage view. */
    fun showAnimated(view: View, durationMs: Long = 200L) {
        if (view.visibility == View.VISIBLE && view.alpha >= 0.99f) return
        view.animate().cancel()
        if (view.visibility != View.VISIBLE) {
            view.alpha = 0f
            view.scaleY = 0.94f
            view.visibility = View.VISIBLE
        }
        view.animate()
            .alpha(1f)
            .scaleY(1f)
            .setInterpolator(smoothOut)
            .setDuration(durationMs)
            .start()
    }

    /** Smoothly hides a stage view without triggering layout thrash. */
    fun hideAnimated(view: View, durationMs: Long = 140L) {
        if (view.visibility != View.VISIBLE) return
        view.animate().cancel()
        view.animate()
            .alpha(0f)
            .scaleY(0.94f)
            .setDuration(durationMs)
            .withEndAction {
                view.visibility = View.GONE
                view.alpha = 1f
                view.scaleY = 1f
            }
            .start()
    }

    /** Smoothly scrolls a ScrollView down only if the user is already near the bottom. */
    fun maybeScrollToBottom(scrollView: ScrollView?) {
        val sv = scrollView ?: return
        val child = sv.getChildAt(0) ?: return
        val bottomDist = child.height - (sv.scrollY + sv.height)
        if (bottomDist in 1..220) {
            sv.post {
                sv.smoothScrollBy(0, bottomDist)
            }
        }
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
