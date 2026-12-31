package dev.tinyasr.app

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import org.json.JSONArray
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Whole-file transcription: decodes any platform-supported audio container to
 * 16 kHz mono float PCM, then runs the engine's full-context pass piece by piece.
 *
 * Must be called on the engine thread with a resident model pack.
 */
object Transcriber {

    private const val TAG = "tinyasr"
    private const val RATE = 16000
    private const val MAX_SECONDS = 30 * 60
    private const val MAX_IDLE_LOOPS = 400

    data class Result(
        val text: String,
        val detectedLang: String?,
        val decodeMs: Long,
        val runMs: Long
    )

    @Throws(Exception::class)
    fun transcribe(
        models: Long,
        audio: File,
        lang: String,
        onProgress: ((Int) -> Unit)? = null
    ): Result {
        val t0 = System.currentTimeMillis()
        val pcm = decode(audio)
        val t1 = System.currentTimeMillis()
        if (pcm.isEmpty()) {
            throw IllegalStateException("Could not decode ${audio.name}")
        }
        if (pcm.size.toLong() > MAX_SECONDS.toLong() * RATE) {
            throw IllegalStateException("Audio is longer than 30 minutes — split it first")
        }

        TinyAsr.nativePinFast()

        val fh = TinyAsr.nativeFileNew(models, lang, 0)
        if (fh == 0L) {
            val reason = TinyAsr.lastErrorOrNull() ?: "The engine rejected language '$lang'"
            throw IllegalStateException(reason)
        }

        val sb = StringBuilder()
        var lastPct = -1
        fun reportProgress(fallbackFraction: Float) {
            val cb = onProgress ?: return
            val nativePct = try {
                TinyAsr.nativeFileProgress(fh)
            } catch (_: Throwable) {
                -1f
            }
            val frac = if (nativePct in 0f..1f) nativePct else fallbackFraction
            val pct = (frac * 100f).toInt().coerceIn(0, 100)
            if (pct != lastPct) {
                lastPct = pct
                cb(pct)
            }
        }

        return try {
            val step = RATE * 10 // 10-second chunks keep native memory bounded
            var offset = 0
            while (offset < pcm.size) {
                val count = minOf(step, pcm.size - offset)
                TinyAsr.nativeFilePush(fh, pcm, offset, count)
                offset += count
                while (true) {
                    val chunk = TinyAsr.nativeFileNext(fh) ?: break
                    appendChunk(sb, chunk)
                }
                reportProgress(offset.toFloat() / pcm.size.toFloat())
            }
            TinyAsr.nativeFileFinish(fh)
            while (true) {
                val chunk = TinyAsr.nativeFileNext(fh) ?: break
                appendChunk(sb, chunk)
            }
            reportProgress(1f)
            val detected = TinyAsr.nativeFileLang(fh)
            Result(sb.toString(), detected, t1 - t0, System.currentTimeMillis() - t1)
        } finally {
            TinyAsr.nativeFileFree(fh)
        }
    }

    internal fun appendChunk(sb: StringBuilder, json: String) {
        try {
            val arr = JSONArray(json)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val text = obj.optString("text", "")
                if (text.isEmpty()) continue
                if (sb.isNotEmpty() && !obj.optBoolean("join", false)) {
                    sb.append(' ')
                }
                sb.append(text)
            }
        } catch (e: Exception) {
            Log.w(TAG, "unparsable chunk: $json", e)
        }
    }

    @Throws(Exception::class)
    fun decode(audio: File): FloatArray {
        val head = ByteArray(12)
        FileInputStream(audio).use { input ->
            val n = input.read(head)
            if (n >= 4 &&
                head[0] == 'R'.code.toByte() &&
                head[1] == 'I'.code.toByte() &&
                head[2] == 'F'.code.toByte() &&
                head[3] == 'F'.code.toByte()
            ) {
                return readWav(audio)
            }
        }
        return decodeWithPlatform(audio)
    }

    @Throws(Exception::class)
    private fun readWav(audio: File): FloatArray {
        FileInputStream(audio).use { input ->
            val size = minOf(audio.length(), (1 shl 30).toLong()).toInt()
            val all = ByteArray(size)
            var off = 0
            while (off < all.size) {
                val n = input.read(all, off, all.size - off)
                if (n < 0) break
                off += n
            }
            var p = 12
            var dataOff = -1
            var dataLen = 0
            var channels = 1
            var bits = 16
            var rate = RATE
            var isFloat = false

            while (p + 8 <= off) {
                val id = fourcc(all, p)
                val chunk = le32(all, p + 4)
                if (chunk < 0) break
                if (id == fourcc("fmt ")) {
                    if (p + 24 > off) return decodeWithPlatform(audio)
                    val fmt = le16(all, p + 8)
                    channels = le16(all, p + 10)
                    rate = le32(all, p + 12)
                    bits = le16(all, p + 22)
                    isFloat = fmt == 3
                    if (!isFloat && fmt != 1) {
                        return decodeWithPlatform(audio) // compressed WAV
                    }
                } else if (id == fourcc("data")) {
                    dataOff = p + 8
                    dataLen = minOf(chunk, off - dataOff)
                }
                val next = p.toLong() + 8L + chunk.toLong() + (chunk and 1).toLong()
                if (next <= p || next > off) break
                p = next.toInt()
            }

            val bytesPerSample = bits / 8
            val bytesPerFrame = bytesPerSample * channels
            if (dataOff < 0 || channels < 1 || bytesPerSample < 1 || bytesPerFrame < 1 || dataLen < bytesPerFrame) {
                return decodeWithPlatform(audio)
            }

            val frames = dataLen / bytesPerFrame
            val mono = FloatArray(frames)
            val bb = ByteBuffer.wrap(all, dataOff, frames * bytesPerFrame).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until frames) {
                var sum = 0f
                for (c in 0 until channels) {
                    sum += when (bits) {
                        16 -> bb.short / 32768f
                        32 -> if (isFloat) bb.float else bb.int / 2147483648f
                        8 -> ((bb.get().toInt() and 0xff) - 128) / 128f
                        else -> return decodeWithPlatform(audio)
                    }
                }
                mono[i] = sum / channels
            }
            return resampleLinear(mono, rate, RATE)
        }
    }

    @Throws(Exception::class)
    private fun decodeWithPlatform(audio: File): FloatArray {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(audio.absolutePath)
            var track = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME)
                if (mime != null && mime.startsWith("audio/")) {
                    track = i
                    format = f
                    break
                }
            }
            if (track < 0 || format == null) {
                throw IllegalStateException("No audio track in ${audio.name}")
            }
            val mime = format.getString(MediaFormat.KEY_MIME)
                ?: throw IllegalStateException("Missing audio MIME type in ${audio.name}")
            extractor.selectTrack(track)

            val codec = MediaCodec.createDecoderByType(mime)
            try {
                try {
                    codec.configure(format, null, null, 0)
                } catch (e: MediaCodec.CodecException) {
                    throw IllegalStateException("Cannot decode ${audio.name} (${e.message})")
                }
                codec.start()

                val sink = ByteArraySink()
                val info = MediaCodec.BufferInfo()
                var currentFormat: MediaFormat = format
                var inputDone = false
                var outputDone = false
                var idleLoops = 0

                while (!outputDone && idleLoops < MAX_IDLE_LOOPS) {
                    var progressed = false
                    if (!inputDone) {
                        val inIndex = codec.dequeueInputBuffer(10_000)
                        if (inIndex >= 0) {
                            progressed = true
                            val buf = codec.getInputBuffer(inIndex)
                            val size = buf?.let { extractor.readSampleData(it, 0) } ?: -1
                            if (size < 0) {
                                codec.queueInputBuffer(
                                    inIndex, 0, 0, 0,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                )
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }

                    val outIndex = codec.dequeueOutputBuffer(info, 10_000)
                    when {
                        outIndex >= 0 -> {
                            progressed = true
                            val out = codec.getOutputBuffer(outIndex)
                            if (out != null && info.size > 0) {
                                sink.write(out, info.offset, info.size)
                            }
                            codec.releaseOutputBuffer(outIndex, false)
                            if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputDone = true
                            }
                        }
                        outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            progressed = true
                            codec.outputFormat?.let { currentFormat = it }
                        }
                    }

                    idleLoops = if (progressed) 0 else idleLoops + 1
                }
                return resamplePcm(sink.bytes, sink.length, currentFormat)
            } finally {
                try {
                    codec.stop()
                } catch (_: Exception) {
                    // ignore
                }
                codec.release()
            }
        } finally {
            extractor.release()
        }
    }

    private fun sampleRate(format: MediaFormat): Int = try {
        format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
    } catch (_: Exception) {
        RATE
    }

    private fun mimeOf(format: MediaFormat): String? = try {
        format.getString(MediaFormat.KEY_MIME)
    } catch (_: Exception) {
        null
    }

    private fun channelCount(format: MediaFormat): Int = try {
        maxOf(1, format.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
    } catch (_: Exception) {
        1
    }

    private fun resamplePcm(bytes: ByteArray, length: Int, format: MediaFormat): FloatArray {
        val isFloat = mimeOf(format)?.contains("float") == true
        val channels = channelCount(format)
        val sampleBytes = if (isFloat) 4 else 2
        val frameBytes = sampleBytes * channels
        if (length < frameBytes) return FloatArray(0)

        val frames = length / frameBytes
        val mono = FloatArray(frames)
        val bb = ByteBuffer.wrap(bytes, 0, frames * frameBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            var sum = 0f
            for (c in 0 until channels) {
                sum += if (isFloat) bb.float else bb.short / 32768f
            }
            mono[i] = sum / channels
        }
        return resampleLinear(mono, sampleRate(format), RATE)
    }

    private fun resampleLinear(input: FloatArray, from: Int, to: Int): FloatArray {
        if (from == to || from <= 0 || input.isEmpty()) return input
        val outLen = (input.size.toLong() * to / from).toInt()
        val out = FloatArray(outLen)
        for (i in 0 until outLen) {
            val pos = i.toDouble() * from / to
            val i0 = pos.toInt()
            val i1 = minOf(i0 + 1, input.lastIndex)
            val frac = pos - i0
            out[i] = (input[i0] * (1.0 - frac) + input[i1] * frac).toFloat()
        }
        return out
    }

    private fun fourcc(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xff) or
            ((b[off + 1].toInt() and 0xff) shl 8) or
            ((b[off + 2].toInt() and 0xff) shl 16) or
            ((b[off + 3].toInt() and 0xff) shl 24)

    private fun fourcc(s: String): Int =
        (s[0].code and 0xff) or
            ((s[1].code and 0xff) shl 8) or
            ((s[2].code and 0xff) shl 16) or
            ((s[3].code and 0xff) shl 24)

    private fun le16(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xff) or ((b[off + 1].toInt() and 0xff) shl 8)

    private fun le32(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xff) or
            ((b[off + 1].toInt() and 0xff) shl 8) or
            ((b[off + 2].toInt() and 0xff) shl 16) or
            ((b[off + 3].toInt() and 0xff) shl 24)

    private class ByteArraySink {
        var bytes = ByteArray(1 shl 16)
            private set
        var length = 0
            private set

        fun write(src: ByteBuffer, offset: Int, size: Int) {
            if (length + size > bytes.size) {
                bytes = bytes.copyOf(maxOf(bytes.size * 2, length + size))
            }
            val savedPos = src.position()
            src.position(offset)
            src.get(bytes, length, size)
            src.position(savedPos)
            length += size
        }
    }
}
