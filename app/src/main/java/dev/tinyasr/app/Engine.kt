package dev.tinyasr.app

import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue

/**
 * Serialises every native tinyasr call onto a single dedicated daemon thread.
 *
 * The C API is not thread-safe per models object: all calls for a loaded pack,
 * its streaming sessions, and its file decoders must happen on one thread.
 */
class Engine private constructor() {

    fun interface Job {
        @Throws(Exception::class)
        fun run(handle: Handle)
    }

    interface Handle {
        val models: Long
        val langs: Array<String>
    }

    fun interface Callback {
        fun done(error: String?)
    }

    private val thread = WorkThread("tinyasr-engine").apply { start() }
    private val lock = Any()

    @Volatile
    private var models: Long = 0L

    @Volatile
    private var loadedPath: String? = null

    @Volatile
    private var langs: Array<String> = emptyArray()

    /**
     * Ensures [packPath] is loaded (or keeps the currently loaded pack when
     * [packPath] is `null`, as used by live audio chunks and session finish),
     * then executes [job] on the engine thread.
     */
    fun submit(packPath: String?, job: Job, callback: Callback? = null) {
        thread.post {
            var error: String? = null
            try {
                ensure(packPath)
                val current = models
                if (current == 0L) {
                    val label = packPath?.let(::shortName) ?: loadedPath?.let(::shortName) ?: "model"
                    throw IllegalStateException("Engine could not load $label")
                }
                val handle = object : Handle {
                    override val models: Long = current
                    override val langs: Array<String> = this@Engine.langs
                }
                job.run(handle)
            } catch (t: Throwable) {
                error = t.message?.takeIf { it.isNotEmpty() } ?: t::class.java.simpleName
            }
            callback?.done(error)
        }
    }

    /** Frees the resident pack on the engine thread (no-op if none is loaded). */
    fun unload(after: Runnable? = null) {
        thread.post {
            freeCurrent()
            after?.run()
        }
    }

    private fun ensure(packPath: String?) {
        // Live chunks and session finish pass null to reuse the active resident pack.
        if (packPath == null) return
        if (models != 0L && packPath == loadedPath) return

        freeCurrent()

        if (!TinyAsr.isAvailable) {
            throw IllegalStateException(
                TinyAsr.unavailableReason ?: "Native tinyasr_jni engine unavailable"
            )
        }

        val packFile = File(packPath)
        val packVer = ModelStore.tzfVersion(packFile)
        val engineVer = TinyAsr.versionOrZero()
        if (packVer > 0 && engineVer > 0 && packVer > engineVer) {
            throw IllegalStateException(
                "${packFile.name} uses TZF$packVer, but this native engine (v$engineVer) supports up to TZF$engineVer. " +
                    "Use a TZF1–TZF$engineVer pack or update third_party/tinyasr."
            )
        }

        val vadPath = ModelStore.vadFile().absolutePath
        synchronized(lock) {
            val handle = TinyAsr.load(packPath, vadPath)
            if (handle == 0L) {
                val reason = TinyAsr.lastErrorOrNull()
                if (!reason.isNullOrEmpty()) {
                    throw IllegalStateException("Could not load ${packFile.name}: $reason")
                }
                return
            }
            val count = TinyAsr.nativeLangCount(handle)
            val codes = Array(count) { i -> TinyAsr.nativeLang(handle, i) ?: "" }
                .filter { it.isNotEmpty() }
                .toTypedArray()
            models = handle
            loadedPath = packPath
            langs = codes
        }
    }

    private fun freeCurrent() {
        val current = models
        if (current != 0L) {
            try {
                TinyAsr.nativeFree(current)
            } catch (t: Throwable) {
                Log.w(TAG, "nativeFree failed", t)
            }
            models = 0L
            loadedPath = null
            langs = emptyArray()
        }
    }

    private class WorkThread(name: String) : Thread(name) {
        private val queue = LinkedBlockingQueue<Runnable>()

        init {
            isDaemon = true
        }

        fun post(task: Runnable) {
            queue.add(task)
        }

        override fun run() {
            while (true) {
                try {
                    queue.take().run()
                } catch (_: InterruptedException) {
                    return
                } catch (t: Throwable) {
                    Log.e(TAG, "engine job failed", t)
                }
            }
        }
    }

    companion object {
        private const val TAG = "tinyasr"
        const val CHUNK_SAMPLES = 1600 // 100 ms at 16 kHz

        @Volatile
        private var instance: Engine? = null

        fun get(): Engine = instance ?: synchronized(this) {
            instance ?: Engine().also { instance = it }
        }

        /** Converts PCM16LE bytes to normalized float samples in [-1, 1]. */
        fun pcm16ToFloat(pcm16: ByteArray, length: Int): FloatArray {
            val samples = length / 2
            val out = FloatArray(samples)
            val buffer = ByteBuffer.wrap(pcm16, 0, samples * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until samples) {
                out[i] = buffer.short / 32768f
            }
            return out
        }

        private fun shortName(path: String): String {
            val slash = path.lastIndexOf('/')
            return if (slash >= 0) path.substring(slash + 1) else path
        }
    }
}
