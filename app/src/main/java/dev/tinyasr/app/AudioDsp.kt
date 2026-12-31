package dev.tinyasr.app

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure Kotlin, zero-allocation-per-sample speech DSP utilities designed to
 * improve ASR accuracy dramatically on real-world phone recordings:
 *
 * - [DcBlocker]: removes microphone DC offset and sub-bass rumble (~15-35 Hz).
 * - [AntiAliasingResampler]: Blackman-windowed sinc low-pass FIR downsampler
 *   preventing aliasing fold-back of sibilants (`s`, `sh`, `t`, `k`, etc.) when
 *   converting 44.1 / 48 kHz audio down to 16 kHz for Zipformer / Zapformer.
 * - [SoftGainNormalizer]: gentle, clipping-safe speech level enhancer for quiet
 *   or distant voice memos while leaving silence/noise floors untouched.
 */
object AudioDsp {

    /** 320 ms of trailing silence helps transducer lookahead emit final syllables cleanly. */
    const val FILE_TAIL_SILENCE_SAMPLES = 5120 // 320 ms at 16 kHz

    /** 240 ms of trailing silence for streaming Live & system dictation sessions. */
    const val LIVE_TAIL_SILENCE_SAMPLES = 3840 // 240 ms at 16 kHz

    /**
     * Single-pole DC blocking high-pass filter: `y[n] = x[n] - x[n-1] + R * y[n-1]`.
     * Keeps speech frequencies flat while stripping DC bias and rumble.
     */
    class DcBlocker(sampleRate: Int = 16000) {
        private val r = when {
            sampleRate >= 44100 -> 0.996f
            sampleRate >= 24000 -> 0.994f
            else -> 0.991f
        }
        private var prevX = 0f
        private var prevY = 0f

        fun processInPlace(samples: FloatArray, count: Int) {
            var x1 = prevX
            var y1 = prevY
            val coeff = r
            for (i in 0 until count) {
                val x = samples[i]
                val y = x - x1 + coeff * y1
                samples[i] = y
                x1 = x
                y1 = y
            }
            prevX = x1
            prevY = y1
        }
    }

    /**
     * Streaming anti-aliased resampler to 16 kHz.
     *
     * When downsampling (`fromRate > toRate`), applies a Blackman-windowed sinc
     * low-pass FIR kernel centered around the fractional input position with
     * cutoff slightly below the target Nyquist (`0.45 * toRate`). This removes
     * harsh high-frequency aliasing that degrades mel-filterbank features.
     *
     * When upsampling (`fromRate < toRate`), uses smooth linear interpolation.
     */
    class AntiAliasingResampler(fromRate: Int, toRate: Int = 16000) {
        private val passthrough = fromRate <= 0 || fromRate == toRate
        private val downsampling = fromRate > toRate
        private val ratio = if (passthrough) 1.0 else fromRate.toDouble() / toRate.toDouble()

        // Half-width of FIR kernel in input samples (~13-19 taps total at 44.1/48 kHz).
        private val halfTaps: Int = if (downsampling) {
            min(24, max(8, (ratio * 4.0).toInt()))
        } else {
            1
        }
        // Cutoff normalized to input sample rate (slightly below target Nyquist).
        private val cutoffNorm: Double = if (downsampling) {
            (0.45 * toRate.toDouble()) / fromRate.toDouble()
        } else {
            0.45
        }
        // Precomputed Blackman window weights indexed by fractional phase table.
        private val phaseSteps = 64
        private val kernelSize = halfTaps * 2 + 1
        private val kernelTable: Array<FloatArray> = if (downsampling) {
            Array(phaseSteps) { p ->
                val frac = p.toDouble() / phaseSteps.toDouble()
                val k = FloatArray(kernelSize)
                var sum = 0.0
                val invSpan = 1.0 / (halfTaps + 1.0)
                for (j in 0 until kernelSize) {
                    val m = (j - halfTaps) - frac
                    val wArg = ((m * invSpan) + 1.0) * 0.5 // 0..1 across window
                    val w = if (wArg <= 0.0 || wArg >= 1.0) {
                        0.0
                    } else {
                        0.42 - 0.5 * cos(2.0 * PI * wArg) + 0.08 * cos(4.0 * PI * wArg)
                    }
                    val x = 2.0 * PI * cutoffNorm * m
                    val sinc = if (kotlin.math.abs(x) < 1e-9) {
                        2.0 * cutoffNorm
                    } else {
                        sin(x) / (PI * m)
                    }
                    val valD = sinc * w
                    k[j] = valD.toFloat()
                    sum += valD
                }
                if (sum > 1e-9) {
                    val inv = (1.0 / sum).toFloat()
                    for (j in 0 until kernelSize) k[j] *= inv
                }
                k
            }
        } else {
            emptyArray()
        }

        // Small sliding history tail carrying overlap samples across chunk boundaries.
        private val history = FloatArray(kernelSize + 4)
        private var historyLen = 0
        private var combined = FloatArray(8192)
        private var outBuf = FloatArray(4096)
        private var pos = if (downsampling) halfTaps.toDouble() else 0.0

        fun process(input: FloatArray, count: Int): Pair<FloatArray, Int> {
            if (count <= 0) return outBuf to 0
            if (passthrough) return input to count

            val total = historyLen + count
            if (combined.size < total) {
                combined = FloatArray(max(total, combined.size * 2))
            }
            if (historyLen > 0) {
                System.arraycopy(history, 0, combined, 0, historyLen)
            }
            System.arraycopy(input, 0, combined, historyLen, count)

            val maxOut = ((total.toDouble() + 4.0) / ratio).toInt() + 8
            if (outBuf.size < maxOut) {
                outBuf = FloatArray(max(maxOut, outBuf.size * 2))
            }

            var outIdx = 0
            if (downsampling) {
                val limit = total - halfTaps - 1
                while (pos < limit) {
                    val center = pos.toInt()
                    val frac = pos - center
                    val phase = (frac * phaseSteps).toInt().coerceIn(0, phaseSteps - 1)
                    val kernel = kernelTable[phase]
                    val start = center - halfTaps
                    var acc = 0f
                    if (start >= 0 && start + kernelSize <= total) {
                        for (j in 0 until kernelSize) {
                            acc += combined[start + j] * kernel[j]
                        }
                    } else {
                        for (j in 0 until kernelSize) {
                            val idx = (start + j).coerceIn(0, total - 1)
                            acc += combined[idx] * kernel[j]
                        }
                    }
                    outBuf[outIdx++] = acc.coerceIn(-1f, 1f)
                    pos += ratio
                }
                val keep = min(total, halfTaps * 2 + 2)
                val drop = total - keep
                System.arraycopy(combined, drop, history, 0, keep)
                historyLen = keep
                pos -= drop
            } else {
                val limit = total - 1
                while (pos < limit) {
                    val i0 = pos.toInt()
                    val frac = (pos - i0).toFloat()
                    val s0 = combined[i0]
                    val s1 = combined[min(i0 + 1, total - 1)]
                    outBuf[outIdx++] = (s0 + (s1 - s0) * frac).coerceIn(-1f, 1f)
                    pos += ratio
                }
                val keep = min(total, 2)
                val drop = total - keep
                System.arraycopy(combined, drop, history, 0, keep)
                historyLen = keep
                pos -= drop
            }

            return outBuf to outIdx
        }

        /** Flushes remaining buffered tail samples padded with zeros at EOS. */
        fun flush(): Pair<FloatArray, Int> {
            if (passthrough || historyLen == 0) return outBuf to 0
            val pad = FloatArray(halfTaps + 2)
            return process(pad, pad.size)
        }
    }

    /**
     * Gentle adaptive speech normalizer:
     * - Leaves already well-leveled audio untouched (~1.0× gain).
     * - Smoothly boosts quiet recordings (target speech RMS ~0.12, max gain 3.5×).
     * - Ignores silence / faint room tone (RMS < 0.004) so noise isn't pumped up.
     * - Soft-clips peaks below `0.95` to prevent distortion.
     */
    class SoftGainNormalizer {
        private var currentGain = 1.0f

        fun processInPlace(samples: FloatArray, count: Int) {
            if (count <= 0) return
            var sumSq = 0.0
            var peak = 0f
            for (i in 0 until count) {
                val v = samples[i]
                sumSq += v * v
                val a = if (v < 0f) -v else v
                if (a > peak) peak = a
            }
            val rms = sqrt(sumSq / count).toFloat()
            val desired = when {
                rms < 0.004f -> currentGain // silence/noise floor: hold gain
                peak > 0.85f -> min(1.0f, 0.90f / peak) // already loud: gently protect headroom
                else -> {
                    val target = (0.12f / rms).coerceIn(0.85f, 3.5f)
                    val peakSafe = if (peak > 1e-4f) 0.90f / peak else target
                    min(target, peakSafe)
                }
            }
            // Smooth attack / slower release so loudness stays natural across sentences.
            val targetGain = desired.coerceIn(0.6f, 3.5f)
            val step = if (targetGain < currentGain) 0.45f else 0.18f
            val g0 = currentGain
            val g1 = g0 + (targetGain - g0) * step
            val dg = (g1 - g0) / count
            var g = g0
            for (i in 0 until count) {
                val v = samples[i] * g
                samples[i] = when {
                    v > 0.95f -> 0.95f
                    v < -0.95f -> -0.95f
                    else -> v
                }
                g += dg
            }
            currentGain = g1
        }
    }
}
