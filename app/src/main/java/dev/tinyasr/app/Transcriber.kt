package dev.tinyasr.app

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import android.util.Log
import org.json.JSONArray
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException

/**
 * Streaming whole-file transcription engine:
 *
 * Decodes WAV (8/16/24/32-bit PCM & 32-bit float) and any platform-supported
 * container (`m4a`, `mp3`, `ogg`, `flac`, `opus`, etc.) incrementally in small
 * fixed-size chunks straight into `TinyAsr.nativeFilePush()`.
 *
 * Peak Java heap stays under ~2 MB even for 30-minute stereo recordings,
 * preventing OutOfMemoryError crashes, GC freezes, and device hangs while
 * overlapping decode + neural inference for faster time-to-first-text.
 *
 * Must be called on the engine thread with a resident model pack.
 */
object Transcriber {

    private const val TAG = "tinyasr"
    private const val RATE = 16000
    private const val MAX_SECONDS = 30 * 60
    private const val MAX_SAMPLES = MAX_SECONDS.toLong() * RATE
    private const val MAX_IDLE_LOOPS = 500
    private const val PUSH_BLOCK = RATE * 4 // 4 s blocks keep native buffers tiny & UI progress crisp

    data class Result(
        val text: String,
        val detectedLang: String?,
        val audioMs: Long,
        val decodeMs: Long,
        val runMs: Long,
        val beam: Int
    ) {
        val totalMs: Long get() = decodeMs + runMs
        val realTimeFactor: Float
            get() = if (totalMs > 0L && audioMs > 0L) audioMs.toFloat() / totalMs.toFloat() else 0f
    }

    @Throws(Exception::class)
    fun transcribe(
        models: Long,
        audio: File,
        lang: String,
        beam: Int = Prefs.DEFAULT_BEAM,
        isCancelled: () -> Boolean = { false },
        onProgress: ((pct: Int, partialText: String) -> Unit)? = null
    ): Result {
        if (!audio.isFile || audio.length() == 0L) {
            throw IllegalStateException("Audio file is empty or unreadable")
        }

        TinyAsr.nativePinFast()

        val fh = TinyAsr.nativeFileNew(models, lang, beam)
        if (fh == 0L) {
            val reason = TinyAsr.lastErrorOrNull() ?: "The engine rejected language '$lang'"
            throw IllegalStateException(reason)
        }

        val sb = StringBuilder()
        var lastPct = -1
        var lastEmitMs = 0L
        var lastEmittedLen = 0
        var decodeNanos = 0L
        var pushNanos = 0L
        var totalSamples = 0L
        var estimatedDurationMs = 0L
        var sawAnySample = false

        val pushBuf = FloatArray(PUSH_BLOCK)
        var pushFill = 0

        fun drainChunks() {
            while (true) {
                val chunk = TinyAsr.nativeFileNext(fh) ?: break
                appendChunk(sb, chunk)
            }
        }

        fun emitProgress(force: Boolean = false) {
            val cb = onProgress ?: return
            val nativePct = try {
                TinyAsr.nativeFileProgress(fh)
            } catch (_: Throwable) {
                -1f
            }
            val frac = when {
                nativePct in 0f..1f -> nativePct
                estimatedDurationMs > 0L ->
                    ((totalSamples * 1000.0) / RATE / estimatedDurationMs).toFloat().coerceIn(0f, 0.99f)
                else -> -1f
            }
            val pct = if (frac >= 0f) (frac * 100f).toInt().coerceIn(0, 100) else -1
            val now = SystemClock.elapsedRealtime()
            val textChanged = sb.length != lastEmittedLen
            if (force || pct != lastPct || (textChanged && now - lastEmitMs > 180L)) {
                lastPct = pct
                lastEmitMs = now
                lastEmittedLen = sb.length
                cb(pct.coerceAtLeast(0), sb.toString())
            }
        }

        fun flushPushBuffer() {
            if (pushFill <= 0) return
            if (isCancelled()) throw CancellationException("Transcription cancelled")
            val tPush0 = System.nanoTime()
            TinyAsr.nativeFilePush(fh, pushBuf, 0, pushFill)
            drainChunks()
            pushNanos += System.nanoTime() - tPush0
            pushFill = 0
            emitProgress()
        }

        fun acceptSamples(samples: FloatArray, count: Int) {
            if (count <= 0) return
            sawAnySample = true
            totalSamples += count
            if (totalSamples > MAX_SAMPLES) {
                throw IllegalStateException("Audio is longer than 30 minutes — split it first")
            }
            var off = 0
            while (off < count) {
                val take = minOf(PUSH_BLOCK - pushFill, count - off)
                System.arraycopy(samples, off, pushBuf, pushFill, take)
                pushFill += take
                off += take
                if (pushFill == PUSH_BLOCK) {
                    flushPushBuffer()
                }
            }
        }

        return try {
            val isRiff = hasRiffHeader(audio)
            val usedWav = if (isRiff) {
                streamWav(
                    audio = audio,
                    isCancelled = isCancelled,
                    onDuration = { estimatedDurationMs = it },
                    onDecodeNanos = { decodeNanos += it },
                    onSamples = ::acceptSamples
                )
            } else {
                false
            }
            if (!usedWav) {
                // Reset counters if a quirky RIFF container fell back to MediaCodec.
                if (sawAnySample) {
                    throw IllegalStateException("Malformed WAV container in ${audio.name}")
                }
                streamWithPlatform(
                    audio = audio,
                    isCancelled = isCancelled,
                    onDuration = { estimatedDurationMs = it },
                    onDecodeNanos = { decodeNanos += it },
                    onSamples = ::acceptSamples
                )
            }

            if (totalSamples == 0L) {
                throw IllegalStateException("Could not decode ${audio.name}")
            }

            flushPushBuffer()
            if (isCancelled()) throw CancellationException("Transcription cancelled")

            val tFinish0 = System.nanoTime()
            TinyAsr.nativeFileFinish(fh)
            drainChunks()
            pushNanos += System.nanoTime() - tFinish0

            lastPct = 100
            onProgress?.invoke(100, sb.toString())

            val detected = TinyAsr.nativeFileLang(fh)
            val audioMs = (totalSamples * 1000L) / RATE
            val decodeMs = decodeNanos / 1_000_000L
            val runMs = pushNanos / 1_000_000L
            Result(sb.toString(), detected, audioMs, decodeMs, runMs, beam)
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

    private fun hasRiffHeader(audio: File): Boolean = try {
        FileInputStream(audio).use { input ->
            val head = ByteArray(12)
            val n = input.read(head)
            n >= 12 &&
                head[0] == 'R'.code.toByte() &&
                head[1] == 'I'.code.toByte() &&
                head[2] == 'F'.code.toByte() &&
                head[3] == 'F'.code.toByte() &&
                head[8] == 'W'.code.toByte() &&
                head[9] == 'A'.code.toByte() &&
                head[10] == 'V'.code.toByte() &&
                head[11] == 'E'.code.toByte()
        }
    } catch (_: Throwable) {
        false
    }

    /**
     * Streams uncompressed PCM/float WAV directly from disk without buffering
     * the whole file into heap. Supports 8, 16, 24, and 32-bit integer PCM plus
     * 32-bit IEEE float, any channel count, and any sample rate.
     */
    private fun streamWav(
        audio: File,
        isCancelled: () -> Boolean,
        onDuration: (Long) -> Unit,
        onDecodeNanos: (Long) -> Unit,
        onSamples: (FloatArray, Int) -> Unit
    ): Boolean {
        val t0 = System.nanoTime()
        BufferedInputStream(FileInputStream(audio), 64 * 1024).use { input ->
            val riffHead = ByteArray(12)
            if (!readFully(input, riffHead, 12)) return false

            var channels = 0
            var bits = 0
            var rate = 0
            var isFloat = false
            var dataBytes = -1L
            val chunkHead = ByteArray(8)
            var foundData = false

            while (readFully(input, chunkHead, 8)) {
                val id = fourcc(chunkHead, 0)
                val sizeUnsigned = le32u(chunkHead, 4)
                if (id == fourcc("fmt ")) {
                    if (sizeUnsigned < 16L || sizeUnsigned > 1024L * 1024L) return false
                    val fmtBuf = ByteArray(sizeUnsigned.toInt())
                    if (!readFully(input, fmtBuf, fmtBuf.size)) return false
                    val fmt = le16(fmtBuf, 0)
                    channels = le16(fmtBuf, 2)
                    rate = le32(fmtBuf, 4)
                    bits = le16(fmtBuf, 14)
                    isFloat = fmt == 3
                    if (fmt == 0xFFFE && fmtBuf.size >= 26) {
                        // WAVE_FORMAT_EXTENSIBLE: check first 2 bytes of SubFormat GUID (1=PCM, 3=float).
                        val subFmt = le16(fmtBuf, 24)
                        isFloat = subFmt == 3
                        if (subFmt != 1 && subFmt != 3) return false
                    } else if (!isFloat && fmt != 1) {
                        return false // compressed WAV -> fall back to MediaCodec
                    }
                    if ((sizeUnsigned and 1L) != 0L) skipQuietly(input, 1L)
                } else if (id == fourcc("data")) {
                    dataBytes = sizeUnsigned
                    foundData = true
                    break
                } else {
                    val toSkip = sizeUnsigned + (sizeUnsigned and 1L)
                    if (!skipQuietly(input, toSkip)) return false
                }
            }

            val bytesPerSample = bits / 8
            val bytesPerFrame = bytesPerSample * channels
            if (!foundData || channels < 1 || rate <= 0 || bytesPerFrame < 1 ||
                (bits != 8 && bits != 16 && bits != 24 && bits != 32)
            ) {
                return false
            }

            val estTotal = if (dataBytes > 0L) dataBytes else (audio.length() - 44L).coerceAtLeast(0L)
            onDuration(((estTotal / bytesPerFrame) * 1000L) / rate)

            val resampler = StreamingResampler(rate, RATE)
            val framesPerRead = 4096
            val rawBuf = ByteArray(framesPerRead * bytesPerFrame)
            var monoBuf = FloatArray(framesPerRead)
            var remaining = if (dataBytes in 1L..0x7ffffff0L) dataBytes else Long.MAX_VALUE
            var carry = 0
            onDecodeNanos(System.nanoTime() - t0)

            while (remaining > 0L) {
                if (isCancelled()) throw CancellationException("Transcription cancelled")
                val td0 = System.nanoTime()
                val want = minOf(rawBuf.size - carry, remaining.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                val n = input.read(rawBuf, carry, want)
                if (n <= 0) break
                remaining -= n
                val avail = carry + n
                val frames = avail / bytesPerFrame
                val usedBytes = frames * bytesPerFrame
                carry = avail - usedBytes
                if (frames == 0) {
                    onDecodeNanos(System.nanoTime() - td0)
                    continue
                }
                if (monoBuf.size < frames) monoBuf = FloatArray(frames)

                var p = 0
                val invCh = 1f / channels
                for (i in 0 until frames) {
                    var sum = 0f
                    for (c in 0 until channels) {
                        val s = when (bits) {
                            16 -> {
                                val lo = rawBuf[p].toInt() and 0xff
                                val hi = rawBuf[p + 1].toInt()
                                p += 2
                                ((hi shl 8) or lo).toShort() / 32768f
                            }
                            24 -> {
                                val b0 = rawBuf[p].toInt() and 0xff
                                val b1 = rawBuf[p + 1].toInt() and 0xff
                                val b2 = rawBuf[p + 2].toInt()
                                p += 3
                                ((b2 shl 16) or (b1 shl 8) or b0) / 8388608f
                            }
                            32 -> {
                                val v = le32(rawBuf, p)
                                p += 4
                                if (isFloat) java.lang.Float.intBitsToFloat(v) else v / 2147483648f
                            }
                            else -> {
                                val v = rawBuf[p].toInt() and 0xff
                                p += 1
                                (v - 128) / 128f
                            }
                        }
                        sum += s
                    }
                    monoBuf[i] = sum * invCh
                }

                if (carry > 0) {
                    System.arraycopy(rawBuf, usedBytes, rawBuf, 0, carry)
                }
                val out = resampler.process(monoBuf, frames)
                onDecodeNanos(System.nanoTime() - td0)
                if (out.second > 0) {
                    onSamples(out.first, out.second)
                }
            }
            return true
        }
    }

    /**
     * Streams encoded audio (`m4a`, `mp3`, `ogg`, `flac`, `opus`, etc.) through
     * `MediaExtractor` + `MediaCodec` directly into the resampler & native engine
     * without allocating a growing PCM buffer.
     */
    @Throws(Exception::class)
    private fun streamWithPlatform(
        audio: File,
        isCancelled: () -> Boolean,
        onDuration: (Long) -> Unit,
        onDecodeNanos: (Long) -> Unit,
        onSamples: (FloatArray, Int) -> Unit
    ) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(audio.absolutePath)
            var track = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = mimeOf(f)
                if (mime != null && mime.startsWith("audio/")) {
                    track = i
                    format = f
                    break
                }
            }
            if (track < 0 || format == null) {
                throw IllegalStateException("No audio track in ${audio.name}")
            }
            val mime = mimeOf(format)
                ?: throw IllegalStateException("Missing audio MIME type in ${audio.name}")
            val durationUs = try {
                format.getLong(MediaFormat.KEY_DURATION)
            } catch (_: Throwable) {
                0L
            }
            if (durationUs > 0L) onDuration(durationUs / 1000L)
            extractor.selectTrack(track)

            val codec = MediaCodec.createDecoderByType(mime)
            try {
                try {
                    codec.configure(format, null, null, 0)
                } catch (e: MediaCodec.CodecException) {
                    throw IllegalStateException("Cannot decode ${audio.name} (${e.message})")
                }
                codec.start()

                val info = MediaCodec.BufferInfo()
                var currentFormat: MediaFormat = format
                var resampler = StreamingResampler(sampleRate(currentFormat), RATE)
                var scratchBytes = ByteArray(16 * 1024)
                var monoBuf = FloatArray(4096)
                var inputDone = false
                var outputDone = false
                var idleLoops = 0

                while (!outputDone && idleLoops < MAX_IDLE_LOOPS) {
                    if (isCancelled()) throw CancellationException("Transcription cancelled")
                    val td0 = System.nanoTime()
                    var progressed = false

                    if (!inputDone) {
                        val inIndex = try {
                            codec.dequeueInputBuffer(10_000)
                        } catch (e: MediaCodec.CodecException) {
                            throw IllegalStateException("Audio decoder error: ${e.message}")
                        }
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

                    val outIndex = try {
                        codec.dequeueOutputBuffer(info, 10_000)
                    } catch (e: MediaCodec.CodecException) {
                        throw IllegalStateException("Audio decoder error: ${e.message}")
                    }

                    var outChunk: Pair<FloatArray, Int>? = null
                    when {
                        outIndex >= 0 -> {
                            progressed = true
                            val outBuf = codec.getOutputBuffer(outIndex)
                            if (outBuf != null && info.size > 0) {
                                if (scratchBytes.size < info.size) {
                                    scratchBytes = ByteArray(info.size)
                                }
                                val saved = outBuf.position()
                                outBuf.position(info.offset)
                                outBuf.get(scratchBytes, 0, info.size)
                                outBuf.position(saved)

                                val isFloat = mimeOf(currentFormat)?.contains("float") == true
                                val channels = channelCount(currentFormat)
                                val sampleBytes = if (isFloat) 4 else 2
                                val frameBytes = sampleBytes * channels
                                val frames = info.size / frameBytes
                                if (frames > 0) {
                                    if (monoBuf.size < frames) monoBuf = FloatArray(frames)
                                    val bb = ByteBuffer.wrap(scratchBytes, 0, frames * frameBytes)
                                        .order(ByteOrder.LITTLE_ENDIAN)
                                    val invCh = 1f / channels
                                    for (i in 0 until frames) {
                                        var sum = 0f
                                        for (c in 0 until channels) {
                                            sum += if (isFloat) bb.float else bb.short / 32768f
                                        }
                                        monoBuf[i] = sum * invCh
                                    }
                                    outChunk = resampler.process(monoBuf, frames)
                                }
                            }
                            codec.releaseOutputBuffer(outIndex, false)
                            if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputDone = true
                            }
                        }
                        outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            progressed = true
                            codec.outputFormat?.let {
                                currentFormat = it
                                resampler = StreamingResampler(sampleRate(it), RATE)
                            }
                        }
                    }

                    onDecodeNanos(System.nanoTime() - td0)
                    if (outChunk != null && outChunk.second > 0) {
                        onSamples(outChunk.first, outChunk.second)
                    }
                    idleLoops = if (progressed) 0 else idleLoops + 1
                }
            } finally {
                try { codec.stop() } catch (_: Exception) {}
                try { codec.release() } catch (_: Exception) {}
            }
        } finally {
            try { extractor.release() } catch (_: Exception) {}
        }
    }

    /** Stateful streaming linear resampler for constant-memory chunked audio decoding. */
    private class StreamingResampler(fromRate: Int, toRate: Int) {
        private val passthrough = fromRate <= 0 || fromRate == toRate
        private val step = if (passthrough) 1.0 else fromRate.toDouble() / toRate.toDouble()
        private var pos = 0.0
        private var prevSample = 0f
        private var hasPrev = false
        private var outBuf = FloatArray(4096)

        fun process(input: FloatArray, count: Int): Pair<FloatArray, Int> {
            if (count <= 0) return outBuf to 0
            if (passthrough) return input to count

            val maxOut = ((count.toDouble() + 2.0) / step).toInt() + 4
            if (outBuf.size < maxOut) outBuf = FloatArray(maxOut)

            var outIdx = 0
            val startOffset = if (hasPrev) -1.0 else 0.0
            while (pos < count - 1) {
                val i0 = Math.floor(pos).toInt()
                val frac = (pos - i0).toFloat()
                val s0 = if (i0 < 0) prevSample else input[i0]
                val s1 = input[(i0 + 1).coerceIn(0, count - 1)]
                outBuf[outIdx++] = s0 + (s1 - s0) * frac
                pos += step
                if (pos < startOffset) pos = startOffset
            }
            pos -= count
            prevSample = input[count - 1]
            hasPrev = true
            return outBuf to outIdx
        }
    }

    private fun readFully(input: InputStream, buf: ByteArray, len: Int): Boolean {
        var off = 0
        while (off < len) {
            val n = input.read(buf, off, len - off)
            if (n <= 0) return false
            off += n
        }
        return true
    }

    private fun skipQuietly(input: InputStream, bytes: Long): Boolean {
        var left = bytes
        while (left > 0L) {
            val s = input.skip(left)
            if (s > 0L) {
                left -= s
            } else {
                if (input.read() < 0) return false
                left--
            }
        }
        return true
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

    private fun le32u(b: ByteArray, off: Int): Long = le32(b, off).toLong() and 0xffffffffL
}
