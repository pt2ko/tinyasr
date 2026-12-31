package dev.tinyasr.app

/**
 * JNI bindings for the upstream tinyasr C API
 * (https://github.com/dkaraush/tinyasr, GPL-3.0-or-later, v10+).
 *
 * `@JvmStatic external fun` inside `object TinyAsr` emits exact
 * `Java_dev_tinyasr_app_TinyAsr_native*` static symbols matching
 * `app/src/main/cpp/tinyasr_jni.c`.
 *
 * Every call for a single models pointer must run on the same thread while a
 * session or file handle belonging to it is active.
 */
object TinyAsr {

    val isAvailable: Boolean
    val unavailableReason: String?

    init {
        var loaded = false
        var err: String? = null
        try {
            System.loadLibrary("tinyasr_jni")
            loaded = true
        } catch (t: Throwable) {
            val msg = t.message
            err = buildString {
                append("Native tinyasr_jni engine unavailable")
                if (!msg.isNullOrEmpty()) {
                    append(" (")
                    append(msg)
                    append(')')
                }
            }
        }
        isAvailable = loaded
        unavailableReason = err
    }

    /** Safe engine version query; returns 0 when the native library is unavailable. */
    fun versionOrZero(): Int {
        if (!isAvailable) return 0
        return try {
            nativeVersion()
        } catch (_: Throwable) {
            0
        }
    }

    /** Exact reason recorded by the last failed native call on this thread. */
    fun lastErrorOrNull(): String? {
        if (!isAvailable) return unavailableReason
        return try {
            nativeLastError()?.takeIf { it.isNotBlank() }
        } catch (_: Throwable) {
            null
        }
    }

    /** Convenience loader streaming a pack + Silero VAD directly from disk. */
    fun load(modelPath: String, vadPath: String, threads: Int = 0): Long {
        if (!isAvailable) return 0L
        return nativeLoadPaths(modelPath, vadPath, threads)
    }

    /** The library's API/model-format version (v10+ supports Zapformer, Zipformer2, TZF1–TZF7+). */
    @JvmStatic
    external fun nativeVersion(): Int

    /** Thread-local error detail from the most recent failed load/session/file call. */
    @JvmStatic
    external fun nativeLastError(): String?

    /** Streams [modelPath] (.tzf) and [vadPath] (silero_vad.onnx) from disk; returns 0 on failure. */
    @JvmStatic
    external fun nativeLoadPaths(modelPath: String, vadPath: String, threads: Int): Long

    @JvmStatic
    external fun nativeFree(models: Long)

    @JvmStatic
    external fun nativeChunkMs(models: Long): Int

    @JvmStatic
    external fun nativeLangCount(models: Long): Int

    @JvmStatic
    external fun nativeLang(models: Long, index: Int): String?

    /** Pins the calling thread to the prime + performance cores; returns their count (0: unknown). */
    @JvmStatic
    external fun nativePinFast(): Int

    @JvmStatic
    external fun nativeSetThreads(models: Long, threads: Int)

    // --- streaming ---

    /** Creates a streaming session for a single language code. */
    @JvmStatic
    external fun nativeSessionNew(models: Long, lang: String?, beam: Int): Long

    /** Events as a UTF-8 JSON array. */
    @JvmStatic
    external fun nativeSessionPush(session: Long, pcm: FloatArray, n: Int): String?

    @JvmStatic
    external fun nativeSessionFinish(session: Long): String?

    @JvmStatic
    external fun nativeSessionLang(session: Long): String?

    @JvmStatic
    external fun nativeSessionFree(session: Long)

    // --- whole file (chunked sliding window) ---

    /** Creates a chunked file transcription handle for a single language code. */
    @JvmStatic
    external fun nativeFileNew(models: Long, lang: String?, beam: Int): Long

    @JvmStatic
    external fun nativeFilePush(file: Long, pcm: FloatArray, offset: Int, count: Int)

    @JvmStatic
    external fun nativeFileFinish(file: Long)

    /** Next piece of final words as a JSON array, or null when more audio/end is reached. */
    @JvmStatic
    external fun nativeFileNext(file: Long): String?

    @JvmStatic
    external fun nativeFileLang(file: Long): String?

    /** 0..1, or -1. */
    @JvmStatic
    external fun nativeFileProgress(file: Long): Float

    @JvmStatic
    external fun nativeFileFree(file: Long)
}
