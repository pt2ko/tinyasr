package dev.tinyasr.app

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Process
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Live 16 kHz mono microphone capture delivering 100 ms PCM16LE chunks with
 * normalized level `[0, 1]`.
 */
class MicCapture {

    fun interface Sink {
        fun onChunk(pcm: ByteArray, length: Int, level: Float)
    }

    @Volatile
    private var record: AudioRecord? = null

    private var thread: Thread? = null

    @Volatile
    private var running: Boolean = false

    val isRunning: Boolean
        get() = running

    @SuppressLint("MissingPermission")
    fun start(sink: Sink) {
        if (running) return
        var min = AudioRecord.getMinBufferSize(
            RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (min <= 0) min = 16384

        val rec = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(min, RATE * 2 * 2) // 2 s cushion
        )
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            throw IllegalStateException("Microphone unavailable")
        }
        try {
            rec.startRecording()
            if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                rec.release()
                throw IllegalStateException("Microphone is busy in another app")
            }
        } catch (t: Throwable) {
            try { rec.release() } catch (_: Throwable) {}
            throw IllegalStateException(t.message?.takeIf { it.isNotEmpty() } ?: "Could not start microphone", t)
        }

        record = rec
        running = true
        thread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val buf = ByteArray(Engine.CHUNK_SAMPLES * 2)
            var consecutiveErrors = 0
            while (running) {
                val active = record ?: break
                val n = active.read(buf, 0, buf.size)
                if (n == AudioRecord.ERROR_DEAD_OBJECT || n == AudioRecord.ERROR_INVALID_OPERATION) {
                    break
                }
                if (n < 0) {
                    consecutiveErrors++
                    if (consecutiveErrors >= 10) break
                    continue
                }
                if (n == 0) continue
                consecutiveErrors = 0
                sink.onChunk(buf, n, computeLevel(buf, n))
            }
        }, "tinyasr-mic").apply { start() }
    }

    fun stop() {
        running = false
        thread?.let { worker ->
            try {
                worker.join(2000)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            thread = null
        }
        record?.let { rec ->
            try {
                rec.stop()
            } catch (_: IllegalStateException) {
                // Already stopped.
            }
            rec.release()
            record = null
        }
    }

    companion object {
        private const val RATE = 16000

        internal fun computeLevel(pcm16: ByteArray, length: Int): Float {
            val samples = length / 2
            if (samples == 0) return 0f
            var sum = 0.0
            for (i in 0 until samples) {
                val lo = pcm16[2 * i].toInt() and 0xff
                val hi = pcm16[2 * i + 1].toInt()
                val sample = ((hi shl 8) or lo).toShort() / 32768.0
                sum += sample * sample
            }
            val rms = sqrt(sum / samples)
            val db = 20.0 * log10(rms + 1e-7)
            return ((db + 50.0) / 40.0).coerceIn(0.0, 1.0).toFloat()
        }
    }
}
