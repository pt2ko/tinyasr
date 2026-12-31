package dev.tinyasr.app

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * Records finite 16 kHz mono PCM16 WAV files for full-context transcription.
 */
class WavRecorder {

    @Volatile
    private var record: AudioRecord? = null

    private var thread: Thread? = null

    @Volatile
    private var running: Boolean = false

    private var file: File? = null

    @Volatile
    private var dataBytes: Long = 0L

    val isRecording: Boolean
        get() = running

    @SuppressLint("MissingPermission")
    @Throws(IOException::class)
    fun start(out: File, onLevel: ((Float) -> Unit)? = null) {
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
            maxOf(min, 32768)
        )
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            throw IllegalStateException("Microphone unavailable")
        }

        RandomAccessFile(out, "rw").use { raf ->
            raf.setLength(0)
            raf.write(ByteArray(44)) // Placeholder header patched in stop().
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

        file = out
        dataBytes = 0L
        record = rec
        running = true

        thread = Thread({
            val buf = ByteArray(3200) // 100 ms at 16 kHz mono PCM16
            var consecutiveErrors = 0
            try {
                RandomAccessFile(out, "rw").use { raf ->
                    raf.seek(44)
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
                        if (n > 0) {
                            consecutiveErrors = 0
                            raf.write(buf, 0, n)
                            dataBytes += n
                            onLevel?.invoke(MicCapture.computeLevel(buf, n))
                        }
                    }
                }
            } catch (e: IOException) {
                Log.e(TAG, "recording failed", e)
            }
        }, "tinyasr-rec").apply { start() }
    }

    /** Stops recording, patches the RIFF/WAVE header, and returns the completed file. */
    fun stop(): File? {
        running = false
        thread?.let { worker ->
            try {
                worker.join(3000)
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
        val target = file ?: return null
        file = null
        try {
            RandomAccessFile(target, "rw").use { raf ->
                raf.seek(0)
                raf.write(wavHeader(dataBytes))
            }
        } catch (e: IOException) {
            Log.e(TAG, "could not patch wav header", e)
        }
        return target
    }

    companion object {
        private const val TAG = "tinyasr"
        private const val RATE = 16000

        private fun wavHeader(dataLen: Long): ByteArray {
            val data = minOf(dataLen, 0x7ffff000L).toInt()
            val riff = 36 + data
            val byteRate = RATE * 2
            return ByteArray(44).also { h ->
                putAscii(h, 0, "RIFF")
                putInt(h, 4, riff)
                putAscii(h, 8, "WAVE")
                putAscii(h, 12, "fmt ")
                putInt(h, 16, 16)
                putShort(h, 20, 1) // PCM
                putShort(h, 22, 1) // mono
                putInt(h, 24, RATE)
                putInt(h, 28, byteRate)
                putShort(h, 32, 2) // block align
                putShort(h, 34, 16) // bits per sample
                putAscii(h, 36, "data")
                putInt(h, 40, data)
            }
        }

        private fun putAscii(b: ByteArray, off: Int, s: String) {
            for (i in s.indices) b[off + i] = s[i].code.toByte()
        }

        private fun putInt(b: ByteArray, off: Int, v: Int) {
            b[off] = v.toByte()
            b[off + 1] = (v ushr 8).toByte()
            b[off + 2] = (v ushr 16).toByte()
            b[off + 3] = (v ushr 24).toByte()
        }

        private fun putShort(b: ByteArray, off: Int, v: Int) {
            b[off] = v.toByte()
            b[off + 1] = (v ushr 8).toByte()
        }
    }
}
